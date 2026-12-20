package com.kilon.agentvscreen.cmd

import android.graphics.Rect
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.core.BackgroundOperation.ActionError
import com.kilon.agentvscreen.core.Clock
import com.kilon.agentvscreen.core.VScreenOcr
import com.kilon.agentvscreen.tr
import org.json.JSONObject
import java.util.UUID
import kotlin.math.abs

/** A selector has no coordinates, element numbers, pictures or previous result. Both anchors must
 * remain visible. A new candidate must prove its identity from the current page on every read.
 * [between] counts the standalone lines (section headings) between the page marker and the label when
 * the field was chosen; a heading that appears between them later means the label now belongs to
 * another section. Rules saved by 2.1.0 alphas did not record it (null). */
internal enum class FieldLayout(val key: String) {
    BESIDE("beside"),
    BELOW("below"),
    ABOVE("above");

    companion object {
        fun of(key: String): FieldLayout = entries.single { it.key == key }
    }
}

internal data class FieldRule(
    val activity: String, val page: String, val label: String, val numeric: Boolean, val unit: String,
    val between: Int? = null,
    val layout: FieldLayout = FieldLayout.BESIDE,
)

internal class FieldValue private constructor(val raw: String, val number: Double?, val unit: String) {
    companion object {
        // Deliberately narrow. A date, range, room number, localized decimal or ambiguous grouping
        // stays text. Never strip arbitrary characters to turn an error message into a number.
        private val suffixDecimal = Regex("""([+-]?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?)\s*([\p{L}%℃°](?:[\p{L}%℃°/·]{0,7})?)?""")
        private val prefixCurrency = Regex("""([¥$€£])\s*([+-]?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?)""")
        fun parse(text: String): FieldValue {
            prefixCurrency.matchEntire(text)?.let { parts ->
                val (_, cur, literal) = parts.groupValues
                val number = literal.toDoubleOrNull()
                if (literal.count(Char::isDigit) <= 15 && number != null && number.isFinite())
                    return FieldValue(text, number, cur)
            }
            val parts = suffixDecimal.matchEntire(text)
            if (parts != null) {
                val literal = parts.groupValues[1]
                val unit = parts.groupValues[2]
                val number = literal.toDoubleOrNull()
                if (unit.length <= 8 && !unit.startsWith('/') && !unit.endsWith('/') &&
                    literal.count(Char::isDigit) <= 15 && number != null && number.isFinite())
                    return FieldValue(text, number, unit)
            }
            return FieldValue(text, null, "")
        }
    }
}

internal data class FieldMatch(
    val rule: FieldRule, val value: El, val label: El, val page: El,
    val frameVersion: Long, val checkedAt: Long,
) {
    /** The Send tap applies to exactly the reviewed rule and value. A refresh is never consent. */
    fun confirms(reviewed: FieldMatch): Boolean = rule == reviewed.rule && value.text == reviewed.value.text

    /** The three boxes whose pixels must stay exactly as reviewed. */
    val anchors: List<Rect> get() = listOf(value.box, label.box, page.box)

    // Page marker and activity stay local. Only the approved label and value leave this reader.
    fun result(id: String): JSONObject {
        val parsed = FieldValue.parse(value.text)
        return JSONObject().put("id", id).put("label", rule.label).put("value", parsed.raw)
            .put("type", if (rule.numeric) "number" else "text")
            .put("source", if (value.fromA11y) "accessibility" else "ocr")
            .put("frame_version", frameVersion).put("checked_at_ms", checkedAt).apply {
                if (parsed.number != null) put("number", parsed.number).put("unit", parsed.unit)
            }
    }
}

/**
 * Independent cells only. The general tap-target merger deliberately uses fuzzy word containment
 * ("8" in "18", "Room" in "Rooms") and may absorb whole rows. Neither is proof of the same field.
 * Identical visual/tree words at one place count once. A tree cell must also be drawn: words the
 * picture does not show (a stale or hidden label) are not a field. When the drawn words and the
 * tree disagree, neither is trusted and the place is excluded, so a read fails rather than guess.
 * Never split a single visual line into cells. Clickable containers that take their words from
 * the plain text inside them ([El.textBoxes]) pass through for routing only.
 */
private val El.privateField: Boolean
    get() = fieldExcluded || password || editable || search || kind == ElKind.LINK

private fun fieldMask(b: Rect) = El(0, "", Rect(b), true, kind = ElKind.NO_TEXT, fieldExcluded = true)

private val DECORATIVE_EDGE = Regex("""^[:：·•›>‹<\-|]+|[:：·•›>‹<\-|]+$""")

/**
 * Agreement between a tree node and OCR words at the same box:
 * - Numeric cells (any digit in either text) require exact agreement after whitespace removal so a lagging
 *   accessibility number, sign, or unit never overrides what is actually drawn.
 * - Pure text labels tolerate case and edge punctuation differences (e.g. "存储 >" or "电量:") so real UI
 *   labels are not needlessly masked out.
 */
internal fun fieldWordKey(text: String): String {
    val clean = ScreenText.clean(text, maxLen = 0).filterNot(Char::isWhitespace)
    if (clean.any(Char::isDigit)) return clean
    return DECORATIVE_EDGE.replace(clean, "").lowercase(java.util.Locale.ROOT).ifEmpty { clean }
}

internal fun fieldWordsAgree(treeText: String, drawnText: String): Boolean =
    fieldWordKey(treeText).let { it.isNotEmpty() && it == fieldWordKey(drawnText) }

internal fun fieldElements(height: Int, nodes: List<El>, ocr: List<VScreenOcr.Item>?, pkg: String? = null): List<El> {
    // Without the drawn words nothing can be cross-checked; never fall back to the tree alone.
    if (ocr == null) throw ActionError("OCR_DOWN", VScreenOcr.downLine(null) ?: tr(S.field_unavailable))
    // Another app's window (a system dialog, a floating bubble) is never part of the page.
    val masks = nodes.filter { it.privateField || (pkg != null && it.pkg != null && it.pkg != pkg) }
    fun allowed(b: Rect) = !b.isEmpty && b.top >= 0 && b.bottom <= height &&
        masks.none { Rect.intersects(it.box, b) }
    val ocrItems = ocr.filter { allowed(it.box) && !VScreenOcr.isJunk(it) }
    val words = ocrItems.map {
        val (kind, text) = tidy(it.text)
        El(0, if (kind == ElKind.TEXT) text else "", Rect(it.box), false, kind = kind)
    }
    val consumed = HashSet<Int>()
    val disputed = ArrayList<Rect>()
    val tree = nodes.filter { node ->
        node !in masks && !node.placeholder && !node.scrollable && !node.iconButton &&
            !node.detected && allowed(node.box) && node.text.isNotBlank()
    }
    val routes = tree.filter { it.textBoxes.isNotEmpty() && it.clickable }
    val own = tree.filter { it.textBoxes.isEmpty() }
    val cand = own.filter { node ->
        val b = node.box
        // A labelled container is not an extra column, nor an alternative stable page marker.
        own.none { it !== node && b != it.box && b.contains(it.box) }
    }
    val preAccepted = HashSet<Int>()
    // 2.1.0-beta2: one OCR line often merges an adjacent label and value (e.g. "靠窗区 8个") into a single box.
    // Prove the covered nodes together (or via per-glyph boxes) instead of falsely disputing both.
    fun boxArea(r: Rect) = r.width().toLong() * r.height()
    val glyphHits = Array(cand.size) { ArrayList<Pair<Rect, String>>() }
    ocrItems.forEachIndexed { wi, item ->
        val glyphs = item.glyphs.filter { it.ch.isNotBlank() && !it.box.isEmpty }
        if (glyphs.isNotEmpty() && glyphs.joinToString("") { it.ch }.filterNot(Char::isWhitespace) == item.text.filterNot(Char::isWhitespace)) {
            var anyOwned = false
            var unownedValueGlyph = false
            val itemOwners = HashSet<Int>()
            for (g in glyphs) {
                val owners = cand.indices.filter { cand[it].box.contains(g.box.centerX(), g.box.centerY()) }
                val least = owners.minOfOrNull { boxArea(cand[it].box) }
                if (least == null) {
                    if (g.ch.any { it.isDigit() || it in "-+−¥\$€£%.,℃°/" }) unownedValueGlyph = true
                    continue
                }
                anyOwned = true
                owners.filter { boxArea(cand[it].box) == least }.forEach {
                    itemOwners += it
                    glyphHits[it] += Rect(g.box) to g.ch
                }
            }
            // Never accept truncated digits when an OCR line also drew an unowned sign, currency, or numeric glyph
            // outside the tree node's bounds (e.g. "-100" where the tree box only wraps "100").
            if (anyOwned && unownedValueGlyph) {
                itemOwners.forEach { glyphHits[it].clear(); disputed += Rect(cand[it].box) }
                consumed += wi
                return@forEachIndexed
            }
            if (anyOwned) consumed += wi
            return@forEachIndexed
        }
        val covered = cand.indices.filter { item.box.contains(cand[it].box.centerX(), cand[it].box.centerY()) }
        if (covered.size >= 2) {
            val ordered = covered.sortedWith(compareBy<Int>({ cand[it].box.centerY() / 16 }, { cand[it].box.left }))
            val combined = ordered.joinToString("") { cand[it].text }
            if (fieldWordsAgree(combined, words[wi].text)) {
                preAccepted += ordered
                consumed += wi
            }
        }
    }
    val accepted = cand.indices.mapNotNull { idx ->
        val node = cand[idx]
        if (idx in preAccepted) return@mapNotNull node
        val b = node.box
        val byGlyph = glyphHits[idx]
        if (byGlyph.isNotEmpty()) {
            val visual = byGlyph.sortedWith(compareBy<Pair<Rect, String>>({ it.first.centerY() / 12 }, { it.first.left }))
                .joinToString("") { it.second }
            if (fieldWordsAgree(node.text, visual)) {
                val vbox = Rect(byGlyph.first().first).also { r -> byGlyph.forEach { r.union(it.first) } }
                return@mapNotNull node.copy(visualBox = vbox)
            }
            disputed += Rect(b)
            return@mapNotNull null
        }
        val drawnIdx = words.indices.filter { wi ->
            val wb = words[wi].box
            b.contains(wb.centerX(), wb.centerY()) || wb.contains(b.centerX(), b.centerY())
        }
        if (drawnIdx.isEmpty()) return@mapNotNull null
        val visual = drawnIdx.sortedBy { words[it].box.left }.joinToString("") { words[it].text }
        val same = fieldWordsAgree(node.text, visual)
        consumed += drawnIdx
        // Mask only the disagreeing node's own box so neighboring cells remain readable.
        if (!same) disputed += Rect(b)
        if (same) {
            val vbox = Rect(words[drawnIdx.first()].box).also { r -> drawnIdx.forEach { r.union(words[it].box) } }
            node.copy(visualBox = vbox)
        } else null
    }
    val leftoverWords = words.indices.filterNot { it in consumed }.map { words[it] }
    // Only rectangles and the exclusion flag survive for private inputs; never keep their content.
    return accepted + routes + leftoverWords +
        masks.map { fieldMask(it.box).copy(password = it.password, editable = it.editable, search = it.search) } +
        disputed.map(::fieldMask)
}

/** True when the first strong character of [text] reads right to left (Arabic, Hebrew, …). */
internal fun rightToLeft(text: String): Boolean {
    for (c in text) when (Character.getDirectionality(c)) {
        Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return true
        Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return false
    }
    return false
}

private fun sameRow(a: Rect, b: Rect): Boolean {
    val minH = minOf(a.height(), b.height())
    if (minH <= 0) return false
    val overlap = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
    return overlap * 2 >= minH || abs(b.centerY() - a.centerY()) * 2 <= minH
}

private fun edgePad(a: Rect, b: Rect): Int = minOf(6, minOf(a.height(), b.height()) / 6).coerceAtLeast(0)

private fun sameColumn(a: Rect, b: Rect): Boolean {
    val overlap = minOf(a.right, b.right) - maxOf(a.left, b.left)
    return overlap > 0 && (overlap * 10 >= minOf(a.width(), b.width()) * 3 ||
        a.centerX() in b.left until b.right || b.centerX() in a.left until a.right)
}

private fun boxDistanceSq(r: Rect, x: Int, y: Int): Long {
    val dx = when { x < r.left -> (r.left - x).toLong(); x > r.right -> (x - r.right).toLong(); else -> 0L }
    val dy = when { y < r.top -> (r.top - y).toLong(); y > r.bottom -> (y - r.bottom).toLong(); else -> 0L }
    return dx * dx + dy * dy
}

/** A single immutable observation. The picker and later reads run exactly the same resolver. */
internal class FieldPage(
    val activity: String, elements: List<El>, val version: Long, val checkedAt: Long,
) {
    private val excluded = elements.filter { el ->
        el.privateField || el.text.length > 80 || el.text.endsWith("…") || el.text.endsWith("...") ||
            ShotStore.REF in ScreenText.clean(el.text, maxLen = 0)
    }.map { Rect(it.box) }
    private fun usable(el: El) = !el.placeholder && !el.iconButton && !el.detected && !el.scrollable && !el.box.isEmpty &&
        el.text.isNotBlank() && excluded.none { Rect.intersects(it, el.box) }
    private val cells = elements.filter { it.textBoxes.isEmpty() && usable(it) }
        .map { it.copy(text = ScreenText.clean(it.text), box = Rect(it.box)) }.filter { it.text.isNotBlank() }
    /** Clickable rows and cards named by the plain words inside them. Never a field or a marker. */
    private val containers = elements.filter { it.textBoxes.isNotEmpty() && it.clickable && it.fromA11y && usable(it) }
        .map { it.copy(box = Rect(it.box)) }

    private fun unique(matches: List<El>): El = when (matches.size) {
        0 -> throw ActionError("NOT_FOUND", tr(S.field_missing))
        1 -> matches.single()
        else -> throw ActionError("AMBIGUOUS", tr(S.field_ambiguous))
    }

    /** Routing pages are stricter than result pages: both anchors must be independent of input
     * masks, and the button must be a node. An OCR-only result is fine; an OCR-only tap is not. */
    internal fun routeTarget(step: QueryTap): El {
        if (activity != step.activity) throw ActionError("NOT_AT_START", tr(S.local_query_wrong_page))
        val marker = unique(cells.filter { fieldWordsAgree(it.text, step.marker) })
        val target = unique(routeTargets().filter { fieldWordsAgree(it.text, step.target) })
        if (!marker.fromA11y || !marker.plain || !target.fromA11y || !target.clickable ||
            target.checked != null || target.privateField || Rect.intersects(marker.box, target.box) ||
            excluded.any { Rect.intersects(it, target.box) } || (target.textBoxes.isNotEmpty() && !innerShown(target)))
            throw QueryRefusal("UNSAFE_STEP", tr(S.local_query_not_a_button))
        return target
    }

    /** Every word a container is named by is its own, drawn and cross-checked cell. */
    internal fun innerShown(container: El): Boolean {
        val inner = container.textBoxes.map { b -> cells.singleOrNull { it.box == b && it.fromA11y && it.plain } ?: return false }
        return containerWords(inner.map { it.text }) == container.text
    }

    internal fun routeContext(): List<El> = cells
    // A named row owns its plain inner word for routing only. Keep unrelated namesakes as competitors.
    internal fun routeTargets(): List<El> = cells.filterNot { cell ->
        cell.plain && cell.fromA11y && containers.any { row ->
            cell.box in row.textBoxes && fieldWordsAgree(cell.text, row.text) && innerShown(row)
        }
    } + containers
    internal fun containsMarker(text: String): Boolean = cells.any { fieldWordsAgree(it.text, text) }
    /** The page a route step or a result is on: the same activity and its marker. */
    internal fun shows(activity: String, marker: String): Boolean = this.activity == activity && containsMarker(marker)

    fun pick(bounds: Rect): El {
        if (bounds.width() == 1 && bounds.height() == 1) {
            val x = bounds.left; val y = bounds.top
            val inside = cells.filter { it.box.contains(x, y) }
            if (inside.isNotEmpty()) {
                return inside.minBy { it.box.width().toLong() * it.box.height() }
            }
            // Gentle finger-slop snap (<= 24 px) only when one cell is clearly closest.
            val nearby = cells.map { it to boxDistanceSq(it.box, x, y) }
                .filter { it.second <= 24L * 24L }
                .sortedBy { it.second }
            if (nearby.size == 1 || (nearby.size >= 2 && nearby[0].second * 4 < nearby[1].second)) {
                return nearby.first().first
            }
            throw ActionError("NOT_FOUND", tr(S.field_pick_empty))
        }
        val hits = cells.filter { bounds.contains(it.box.centerX(), it.box.centerY()) }
        if (hits.size == 1) return hits.single()
        if (hits.size > 1) throw ActionError("AMBIGUOUS", tr(S.field_pick_multiple))
        // Fallback for full-width accessibility title/header nodes whose drawn text sits on one side:
        // only use the tight OCR visual bounds proven for that cell, so dragging across blank padding never matches.
        val visualHits = cells.filter { cell ->
            val vb = cell.visualBox ?: return@filter false
            bounds.contains(vb.centerX(), vb.centerY())
        }
        return when (visualHits.size) {
            0 -> throw ActionError("NOT_FOUND", tr(S.field_pick_empty))
            1 -> visualHits.single()
            else -> throw ActionError("AMBIGUOUS", tr(S.field_pick_multiple))
        }
    }

    private fun detectLayout(label: El, value: El): FieldLayout? {
        val a = label.box; val b = value.box
        val pad = edgePad(a, b)
        val rtl = rightToLeft(label.text)
        if (sameRow(a, b)) {
            val onValueSide = if (rtl) b.right <= a.left + pad && b.centerX() < a.centerX()
                else b.left >= a.right - pad && b.centerX() > a.centerX()
            return if (onValueSide) FieldLayout.BESIDE else null
        }
        if (sameColumn(a, b)) {
            val maxGap = minOf(a.height(), b.height()) * 5 / 2
            val belowGap = b.top - a.bottom
            if (belowGap in -pad..maxGap && b.centerY() > a.centerY()) return FieldLayout.BELOW
            val aboveGap = a.top - b.bottom
            if (aboveGap in -pad..maxGap && b.centerY() < a.centerY()) return FieldLayout.ABOVE
        }
        return null
    }

    private fun inferLayout(label: El, value: El): FieldLayout = detectLayout(label, value) ?: FieldLayout.BESIDE

    /**
     * Immediate step-2 picker validation on a frozen capture so invalid pairs never trap the user at step 3 with
     * misleading "page changed" messages.
     */
    internal fun validateStep2(value: El, label: El) {
        if (label == value || label.box == value.box) {
            throw ActionError("INVALID_ARGS", tr(S.field_pick_same_cell))
        }
        if (cells.count { fieldWordsAgree(it.text, label.text) } > 1) {
            throw ActionError("AMBIGUOUS", tr(S.field_label_duplicate, label.text))
        }
        val layout = detectLayout(label, value)
        if (layout == null) {
            val rtl = rightToLeft(label.text)
            val pad = edgePad(label.box, value.box)
            val reversedRow = sameRow(label.box, value.box) && (
                if (rtl) value.box.left >= label.box.right - pad && value.box.centerX() > label.box.centerX()
                else value.box.right <= label.box.left + pad && value.box.centerX() < label.box.centerX()
            )
            if (reversedRow) {
                throw ActionError("INVALID_ARGS", tr(S.field_pick_order_reversed, label.text, value.text))
            }
            throw ActionError("INVALID_ARGS", tr(S.field_pick_bad_relation, value.text, label.text))
        }
        if (layout == FieldLayout.BESIDE) {
            if (excluded.any { slotMatches(label, FieldLayout.BESIDE, it) }) {
                throw ActionError("NOT_FOUND", tr(S.field_missing))
            }
            val matches = cells.filter { it !== label && slotMatches(label, FieldLayout.BESIDE, it.box) }
            if (matches.size > 1) throw ActionError("AMBIGUOUS", tr(S.field_ambiguous))
            if (matches.singleOrNull() != value) throw ActionError("NOT_FOUND", tr(S.field_missing))
        } else {
            val below = layout == FieldLayout.BELOW
            fun gap(b: Rect) = if (below) b.top - label.box.bottom else label.box.top - b.bottom
            val column = cells.filter { it !== label && gap(it.box) >= -edgePad(label.box, it.box) && sameColumn(label.box, it.box) &&
                (if (below) it.box.centerY() > label.box.centerY() else it.box.centerY() < label.box.centerY()) }
            val first = column.minByOrNull { gap(it.box) }
            if (first != value) throw ActionError("NOT_FOUND", tr(S.field_missing))
            val parsed = FieldValue.parse(value.text)
            val numeric = parsed.number != null
            val firstGap = gap(first.box).coerceAtLeast(0)
            val farEdge = firstGap + first.box.height()
            if (excluded.any { sameColumn(label.box, it) && gap(it) in -edgePad(label.box, it)..farEdge }) {
                throw ActionError("NOT_FOUND", tr(S.field_missing))
            }
            if (below) {
                val localEnd = if (numeric) farEdge + minOf(label.box.height(), first.box.height())
                    else farEdge + minOf(label.box.height(), first.box.height()) / 2
                if (column.any { other ->
                    other !== first && (sameRow(first.box, other.box) ||
                        ((gap(other.box) <= localEnd || (numeric && slotMatches(label, layout, other.box))) &&
                            FieldValue.parse(other.text).let { (it.number != null) == numeric && it.unit == parsed.unit }))
                }) throw ActionError("AMBIGUOUS", tr(S.field_ambiguous))
            }
        }
    }

    /** Result of 1-tap smart selection on a frozen [FieldPage]. */
    internal sealed interface SmartPick {
        data class Matched(val match: FieldMatch) : SmartPick
        data class NeedLabel(val value: El) : SmartPick
        data class NeedPage(val value: El, val label: El) : SmartPick
    }

    /** Rank unique stable text markers strictly above [topY], preferring toolbar titles, headings, and top large text. */
    private fun rankedPageMarkers(topY: Int, exclude: Set<El>): List<El> =
        cells.filter { c ->
            c !in exclude &&
                c.box.bottom <= topY + edgePad(c.box, c.box) &&
                LocalQueries.text(c.text) &&
                FieldValue.parse(c.text).number == null &&
                cells.count { fieldWordsAgree(it.text, c.text) } == 1
        }.sortedWith(
            compareByDescending<El> { it.toolbarTitle }
                .thenByDescending { it.heading }
                .thenByDescending { it.fromA11y && it.plain }
                .thenBy { it.box.top / 160 }
                .thenByDescending { it.box.height() }
                .thenBy { it.box.top }
        )

    /** Auto-complete the best unique page marker above an already-validated ([value], [label]) pair. */
    internal fun autoCompletePage(value: El, label: El): FieldMatch? {
        val topY = minOf(value.box.top, label.box.top)
        for (marker in rankedPageMarkers(topY, setOf(value, label))) {
            val m = runCatching { select(value, label, marker) }.getOrNull() ?: continue
            if (m.value == value && m.label == label && m.page == marker) return m
        }
        return null
    }

    /**
     * 1-tap smart field inference: from a single user tap/box on either a value ("已关闭", "72%") or its row label
     * ("WLAN", "电量"), automatically infer the unique paired anchor and top page title, verified through the exact
     * same strict [select] / [resolve] rules. Falls back cleanly to [SmartPick.NeedLabel] or [SmartPick.NeedPage]
     * only when the page genuinely lacks an unambiguous neighbor or header.
     */
    internal fun smartSelect(tapped: El): SmartPick {
        var fallbackNeedPage: SmartPick.NeedPage? = null
        fun tryPair(value: El, label: El): SmartPick.Matched? {
            if (label == value || !LocalQueries.text(label.text)) return null
            if (cells.count { fieldWordsAgree(it.text, label.text) } != 1) return null
            if (runCatching { validateStep2(value, label) }.isFailure) return null
            val matched = autoCompletePage(value, label)
            if (matched != null) return SmartPick.Matched(matched)
            if (fallbackNeedPage == null) fallbackNeedPage = SmartPick.NeedPage(value, label)
            return null
        }

        // 1) Tapped cell is the value to the right (or LTR/RTL value side) of a unique label on the same row.
        val besideLabels = cells.filter { lbl -> lbl != tapped && detectLayout(lbl, tapped) == FieldLayout.BESIDE }
            .sortedWith(
                compareBy<El> { FieldValue.parse(it.text).number != null }
                    .thenBy { abs(tapped.box.left - it.box.right).coerceAtMost(abs(it.box.left - tapped.box.right)) }
            )
        for (lbl in besideLabels) tryPair(value = tapped, label = lbl)?.let { return it }

        // 2) Tapped cell is the label of a unique value on the same row (e.g. user tapped "WLAN" on "WLAN | 已关闭").
        if (LocalQueries.text(tapped.text) && cells.count { fieldWordsAgree(it.text, tapped.text) } == 1) {
            val besideValues = cells.filter { v -> v != tapped && detectLayout(tapped, v) == FieldLayout.BESIDE }
            if (besideValues.size == 1) {
                tryPair(value = besideValues.single(), label = tapped)?.let { return it }
            }
        }

        // 3) Tapped cell is a vertical value under/above a label (numeric KPI card or tightly stacked subtitle).
        // For text-over-text cards (e.g. title "kilon" over subtitle "荣耀账号"), the top item is the label (Tier 4),
        // so only match ABOVE here when the tapped top item is numeric (e.g. hero "72%" above caption "当前电量").
        val tappedIsNumeric = FieldValue.parse(tapped.text).number != null
        val verticalLabels = cells.mapNotNull { lbl ->
            if (lbl == tapped) return@mapNotNull null
            val lay = detectLayout(lbl, tapped) ?: return@mapNotNull null
            if (lay != FieldLayout.BELOW && lay != FieldLayout.ABOVE) return@mapNotNull null
            if (lay == FieldLayout.ABOVE && !tappedIsNumeric) return@mapNotNull null
            if (FieldValue.parse(lbl.text).number != null && !tappedIsNumeric) return@mapNotNull null
            val gap = (if (lay == FieldLayout.BELOW) tapped.box.top - lbl.box.bottom else lbl.box.top - tapped.box.bottom).coerceAtLeast(0)
            val minH = minOf(lbl.box.height(), tapped.box.height())
            if (!tappedIsNumeric && gap > minH * 4 / 3) return@mapNotNull null
            Triple(lbl, lay, gap)
        }.sortedWith(
            compareBy<Triple<El, FieldLayout, Int>> { FieldValue.parse(it.first.text).number != null }
                .thenBy { it.second != FieldLayout.BELOW }
                .thenBy { it.third }
        )
        for ((lbl, _, _) in verticalLabels) tryPair(value = tapped, label = lbl)?.let { return it }

        // 4) Tapped cell is the label above/below a tight vertical value (e.g. "电量" over "72%", "kilon" over subtitle).
        if (LocalQueries.text(tapped.text) && cells.count { fieldWordsAgree(it.text, tapped.text) } == 1) {
            val verticalValues = cells.mapNotNull { v ->
                if (v == tapped) return@mapNotNull null
                val lay = detectLayout(tapped, v) ?: return@mapNotNull null
                if (lay != FieldLayout.BELOW && lay != FieldLayout.ABOVE) return@mapNotNull null
                val vNumeric = FieldValue.parse(v.text).number != null
                if (lay == FieldLayout.ABOVE && !vNumeric) return@mapNotNull null
                val gap = (if (lay == FieldLayout.BELOW) v.box.top - tapped.box.bottom else tapped.box.top - v.box.bottom).coerceAtLeast(0)
                val minH = minOf(tapped.box.height(), v.box.height())
                if (!vNumeric && gap > minH) return@mapNotNull null
                Triple(v, lay, gap)
            }.sortedWith(
                compareBy<Triple<El, FieldLayout, Int>> { it.second != FieldLayout.BELOW }
                    .thenBy { it.third }
            )
            verticalValues.firstOrNull()?.let { (v, _, _) ->
                tryPair(value = v, label = tapped)?.let { return it }
            }
        }

        return fallbackNeedPage ?: SmartPick.NeedLabel(tapped)
    }

    /**
     * Step-3 picker validation + selection on a frozen capture: gives explicit geometric reasons instead of
     * misreporting user tap errors as STALE_ELEMENT ("page changed").
     */
    internal fun validateAndSelect(value: El, label: El, page: El): FieldMatch {
        val topAnchor = if (value.box.top < label.box.top) value else label
        if (page == value || page == label || page.box == value.box || page.box == label.box ||
            page.box.bottom > topAnchor.box.top + edgePad(page.box, topAnchor.box)) {
            throw ActionError("INVALID_ARGS", tr(S.field_pick_page_above, topAnchor.text))
        }
        if (cells.count { fieldWordsAgree(it.text, page.text) } > 1) {
            throw ActionError("AMBIGUOUS", tr(S.field_page_duplicate, page.text))
        }
        validateStep2(value, label)
        return select(value, label, page)
    }

    fun select(value: El, label: El, page: El): FieldMatch {
        val parsed = FieldValue.parse(value.text)
        val layout = inferLayout(label, value)
        val rule = FieldRule(activity, page.text, label.text, parsed.number != null, parsed.unit,
            between(page, label, value), layout)
        val match = resolve(rule)
        if (match.value != value || match.label != label || match.page != page) fieldChanged()
        return match
    }

    /** Lines alone on their row (headings) between the marker and the label/value pair, over their columns. */
    private fun between(page: El, label: El, value: El): Int {
        val left = minOf(label.box.left, value.box.left)
        val right = maxOf(label.box.right, value.box.right)
        val targetTop = minOf(label.box.top, value.box.top)
        return cells.count { c ->
            c !== page && c !== label && c !== value && c.box.top >= page.box.bottom && c.box.bottom <= targetTop &&
                c.box.right > left && c.box.left < right && cells.none { it !== c && sameRow(it.box, c.box) }
        }
    }

    private fun slotMatches(label: El, layout: FieldLayout, b: Rect): Boolean {
        val a = label.box
        val pad = edgePad(a, b)
        return when (layout) {
            FieldLayout.BESIDE -> {
                val rtl = rightToLeft(label.text)
                (if (rtl) b.right <= a.left + pad && b.centerX() < a.centerX()
                    else b.left >= a.right - pad && b.centerX() > a.centerX()) && sameRow(a, b)
            }
            FieldLayout.BELOW, FieldLayout.ABOVE -> {
                val below = layout == FieldLayout.BELOW
                val gap = if (below) b.top - a.bottom else a.top - b.bottom
                // A headline-sized number must not extend the reach across several cards.
                gap in -pad..(minOf(a.height(), b.height()) * 5 / 2) && sameColumn(a, b) &&
                    (if (below) b.centerY() > a.centerY() else b.centerY() < a.centerY())
            }
        }
    }

    fun resolve(rule: FieldRule): FieldMatch {
        if (activity != rule.activity) fieldChanged()
        val page = unique(cells.filter { fieldWordsAgree(it.text, rule.page) })
        val label = unique(cells.filter { fieldWordsAgree(it.text, rule.label) })
        if (page.box.bottom > label.box.top + edgePad(page.box, label.box)) fieldChanged()
        // Never skip a nearer cell to find a compatible value.
        val value = when (rule.layout) {
            FieldLayout.BESIDE -> {
                if (excluded.any { slotMatches(label, FieldLayout.BESIDE, it) }) throw ActionError("NOT_FOUND", tr(S.field_missing))
                unique(cells.filter { it !== label && it !== page && slotMatches(label, FieldLayout.BESIDE, it.box) })
            }
            FieldLayout.BELOW, FieldLayout.ABOVE -> {
                val below = rule.layout == FieldLayout.BELOW
                fun gap(b: Rect) = if (below) b.top - label.box.bottom else label.box.top - b.bottom
                val column = cells.filter { it !== label && it !== page && it.box.top + edgePad(page.box, it.box) >= page.box.bottom &&
                    gap(it.box) >= -edgePad(label.box, it.box) && sameColumn(label.box, it.box) &&
                    (if (below) it.box.centerY() > label.box.centerY() else it.box.centerY() < label.box.centerY()) }
                val first = column.minByOrNull { gap(it.box) }
                    ?.takeIf { slotMatches(label, rule.layout, it.box) }
                    ?: throw ActionError("NOT_FOUND", tr(S.field_missing))
                val farEdge = gap(first.box).coerceAtLeast(0) + first.box.height()
                if (excluded.any { sameColumn(label.box, it) && gap(it) in -edgePad(label.box, it)..farEdge })
                    throw ActionError("NOT_FOUND", tr(S.field_missing))
                // An inserted numeric reading may push the previous one just outside the normal slot.
                // For vertical text values (e.g. Settings list subtitles), only treat a tightly stacked
                // sibling inside the same item as a competitor, never an evenly spaced next list row.
                val localEnd = if (rule.numeric) farEdge + minOf(label.box.height(), first.box.height())
                    else farEdge + minOf(label.box.height(), first.box.height()) / 2
                if (column.any { other ->
                    other !== first && (sameRow(first.box, other.box) ||
                        ((gap(other.box) <= localEnd || (rule.numeric && slotMatches(label, rule.layout, other.box))) &&
                            FieldValue.parse(other.text).let { (it.number != null) == rule.numeric && it.unit == rule.unit }))
                }) throw ActionError("AMBIGUOUS", tr(S.field_ambiguous))
                first
            }
        }
        if (rule.between != null && between(page, label, value) != rule.between)
            throw ActionError("NOT_FOUND", tr(S.field_page_section))
        val parsed = FieldValue.parse(value.text)
        if ((parsed.number != null) != rule.numeric || parsed.unit != rule.unit) fieldChanged()
        return FieldMatch(rule, value, label, page, version, checkedAt)
    }
}

internal fun fieldChanged(): Nothing = throw ActionError("STALE_ELEMENT", tr(S.field_changed))

/** Lives only with the answered question. The random suffix also prevents collisions after restart.
 * The expiry is absolute on the monotonic clock. Reading cannot renew it. */
internal class FieldTicket(
    askId: Int, private val owner: String, private val token: String, private val session: String,
    private val generation: Long, private val rule: FieldRule,
) {
    val id = "f$askId-" + UUID.randomUUID()
    private val issued = Clock.monoMs()
    fun requireRule(key: String, caller: Call, sid: String, currentGeneration: Long): FieldRule {
        if (key != id || caller.runOwner != owner || caller.tokenId != token || caller.session != session ||
            sid != session || generation != currentGeneration || Clock.monoMs() - issued !in 0L until TTL_MS)
            fieldChanged()
        return rule
    }

    companion object {
        const val TTL_MS = 10 * 60_000L
    }
}

// ── Local taught queries (2.1 alpha 2) ─────────────────────────────────
//
// This is deliberately not a VScreenMap segment. Shared notes, KeptPack, remote use/teach,
// tools/list and run history never see these records. The on-phone user reviews one typed
// route before using it. No command source, coordinates, bitmap, token or previous value
// is required to find the result.

internal data class QueryTap(val activity: String, val marker: String, val target: String)
/** [appVersion]: the app's versionCode when the route was taught or repaired (0 = not recorded by an alpha). */
internal data class QueryRevision(
    val number: Int, val taps: List<QueryTap>, val outputs: List<FieldRule>, val parent: Int = 0, val appVersion: Long = 0L,
)
internal data class LocalQuery(
    val id: String,
    val name: String,
    val pkg: String,
    val signer: String,
    val serial: Long,
    val active: Int,
    val revisions: List<QueryRevision>,
) {
    val current: QueryRevision get() = revisions.single { it.number == active }
}

internal object LocalQueries {
    const val MAX_TAPS = 4
    const val MAX_OUTPUTS = 3
    const val MAX_REVISIONS = 8
    private const val MAX_QUERIES = 16
    private const val MAX_BYTES = 512 * 1024
    private const val SCHEMA = 3
    private val unitPattern = Regex("[\\p{L}%℃°¥\$€£/·]{0,8}")
    private val signerPattern = Regex("[a-f0-9]{64}(?::[a-f0-9]{64}){0,3}")
    private val uuidPattern = Regex("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")

    /**
     * Entries the last read could not use, moved aside into vscreen-local-queries.broken.json (never shown,
     * never sent). The page says how many; the rest keep working. Reset when the page has shown it.
     */
    @Volatile var setAside: Int = 0
        private set
    fun seenSetAside() { setAside = 0 }

    internal fun text(s: String, max: Int = 64): Boolean = s.length in 1..max &&
        s == ScreenText.clean(s, maxLen = 0).trim() &&
        s.none { Character.isISOControl(it) } && !s.endsWith("…") && !s.endsWith("...") && ShotStore.REF !in s

    internal fun activity(pkg: String, a: String): Boolean =
        com.kilon.agentvscreen.core.PackageNames.isValid(pkg) && a.substringBefore('/') == pkg &&
            a.length <= 255 && a.substringAfter('/', "").matches(Regex("[A-Za-z0-9_.$]+"))

    internal fun verify(pkg: String, taps: List<QueryTap>, outputs: List<FieldRule>) {
        require(taps.size <= MAX_TAPS && outputs.size in 1..MAX_OUTPUTS)
        val first = outputs.first()
        require(outputs.all { o ->
            activity(pkg, o.activity) && text(o.page) && text(o.label) && !fieldWordsAgree(o.page, o.label) &&
                o.activity == first.activity && o.page == first.page &&
                o.numeric == first.numeric && o.unit == first.unit && (o.between ?: 0) in 0..64 &&
                if (o.numeric) unitPattern.matches(o.unit) else o.unit.isEmpty()
        })
        require(outputs.map { fieldWordKey(it.label) }.distinct().size == outputs.size)
        taps.forEachIndexed { i, step ->
            require(activity(pkg, step.activity) && text(step.marker) && text(step.target) && !fieldWordsAgree(step.marker, step.target))
            val (nextActivity, nextMarker) = taps.getOrNull(i + 1)?.let { it.activity to it.marker } ?: (first.activity to first.page)
            // A successful readback must witness a different approved page, not just the presence
            // of the same button after it was touched. A no-op cannot count as navigation.
            require(step.activity != nextActivity || !fieldWordsAgree(step.marker, nextMarker))
        }
    }

    internal fun signer(ctx: android.content.Context, pkg: String): String? = runCatching {
        @Suppress("DEPRECATION")
        val list = ctx.packageManager.getPackageInfo(pkg, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
            .signingInfo?.apkContentsSigners.orEmpty()
        list.map { cert ->
            java.security.MessageDigest.getInstance("SHA-256").digest(cert.toByteArray())
                .joinToString("") { "%02x".format(it.toInt() and 255) }
        }.distinct().sorted().joinToString(":").takeIf(signerPattern::matches)
    }.getOrNull()

    /** The installed versionCode of [pkg]; 0 when it cannot be read. */
    internal fun appVersion(ctx: android.content.Context, pkg: String): Long =
        runCatching { ctx.packageManager.getPackageInfo(pkg, 0).longVersionCode }.getOrDefault(0L)

    /** The app was updated since this revision was taught or repaired: a stop is likelier a changed page. */
    internal fun appUpdated(ctx: android.content.Context, item: LocalQuery): Boolean =
        item.current.appVersion > 0L && appVersion(ctx, item.pkg).let { it > 0L && it != item.current.appVersion }

    private fun store(ctx: android.content.Context) =
        android.util.AtomicFile(java.io.File(ctx.noBackupFilesDir, "vscreen-local-queries.json"))

    private fun bytesOf(source: java.io.InputStream): ByteArray = source.use {
        val data = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = it.read(buf)
            if (n < 0) break
            check(n > 0 && data.size() + n <= MAX_BYTES)
            data.write(buf, 0, n)
        }
        data.toByteArray()
    }

    /**
     * A missing file is an empty list. A write that never finished (only the ".new" file) never replaced
     * anything, so it is dropped. A file or an entry that cannot be read is moved aside, not overwritten in
     * place and not fatal for the others: the rest stay usable and the page says how many were set aside.
     */
    private fun read(file: android.util.AtomicFile): List<LocalQuery> {
        val base = file.baseFile
        val source = try { file.openRead() } catch (e: java.io.FileNotFoundException) {
            val pending = java.io.File(base.path + ".new")
            if (base.exists() || java.io.File(base.path + ".bak").exists()) throw e
            if (pending.exists()) pending.delete()
            return emptyList()
        }
        val bytes = runCatching { bytesOf(source) }.getOrNull()
        val (items, bad) = bytes?.let { runCatching { decodeLenient(JSONObject(it.toString(Charsets.UTF_8))) }.getOrNull() }
            ?: (emptyList<LocalQuery>() to -1)
        if (bad != 0) {
            // Keep the unreadable original for a later fix, then store only what could be read.
            // If even that copy fails, nothing is replaced: the list stays unavailable, as before.
            base.copyTo(java.io.File(base.parentFile, "vscreen-local-queries.broken.json"), overwrite = true)
            write(file, items, verifyAfter = false)
            setAside = if (bad < 0) maxOf(1, setAside) else setAside + bad
        }
        return items
    }

    private fun write(file: android.util.AtomicFile, ls: List<LocalQuery>, verifyAfter: Boolean = true) {
        val json = encode(ls)
        val expected = decode(json) // enforce all bounds before replacing the previous file
        require(expected == ls)
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        check(bytes.size <= MAX_BYTES)
        val out = file.startWrite()
        try {
            out.write(bytes)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
        if (verifyAfter) check(read(file) == expected)
    }

    @Synchronized fun list(ctx: android.content.Context): List<LocalQuery> = read(store(ctx))

    @Synchronized fun create(
        ctx: android.content.Context, name: String, pkg: String, signer: String,
        taps: List<QueryTap>, outputs: List<FieldRule>,
    ): LocalQuery {
        val file = store(ctx)
        val ls = read(file)
        require(text(name, 40) && signerPattern.matches(signer))
        // The two refusals a user can fix get their own words on the save card.
        if (ls.any { it.pkg == pkg && it.name == name }) throw QueryRefusal("NAME_TAKEN", tr(S.local_query_name_taken, name))
        if (ls.size >= MAX_QUERIES) throw QueryRefusal("FULL", tr(S.local_query_full, MAX_QUERIES))
        verify(pkg, taps, outputs)
        val item = LocalQuery(UUID.randomUUID().toString(), name, pkg, signer, 1L, 1,
            listOf(QueryRevision(1, taps.toList(), outputs.toList(), 0, appVersion(ctx, pkg))))
        write(file, ls + item)
        return item
    }

    /** Build precisely one changed step. The result carries the original revision for comparison. */
    internal fun repairPlan(item: LocalQuery, step: Int, replacement: QueryTap, appVersion: Long = 0L): QueryRevision {
        val before = item.current
        require(step in before.taps.indices && replacement != before.taps[step])
        require(replacement.activity == before.taps[step].activity)
        val taps = before.taps.toMutableList().also { it[step] = replacement }.toList()
        verify(item.pkg, taps, before.outputs)
        return before.copy(number = item.revisions.last().number + 1, taps = taps, parent = before.number, appVersion = appVersion)
    }

    /** Full history: the oldest revision that is not in use and not the parent of the new one makes room. */
    internal fun keep(revisions: List<QueryRevision>, active: Int): List<QueryRevision> {
        if (revisions.size <= MAX_REVISIONS) return revisions
        val parent = revisions.last().parent
        val drop = revisions.first { it.number != active && it.number != parent && it !== revisions.last() }
        return keep(revisions - drop, active)
    }

    @Synchronized fun repair(ctx: android.content.Context, expected: LocalQuery, step: Int, replacement: QueryTap): LocalQuery =
        change(ctx, expected) { current ->
            val next = repairPlan(current, step, replacement, appVersion(ctx, current.pkg))
            current.copy(serial = current.serial + 1, active = next.number, revisions = keep(current.revisions + next, next.number))
        }!!

    @Synchronized fun activate(ctx: android.content.Context, expected: LocalQuery, revision: Int): LocalQuery =
        change(ctx, expected) { current ->
            require(current.revisions.any { it.number == revision })
            if (revision == current.active) current else current.copy(serial = current.serial + 1, active = revision)
        }!!

    @Synchronized fun delete(ctx: android.content.Context, expected: LocalQuery) { change(ctx, expected) { null } }

    internal fun sameRevision(ctx: android.content.Context, item: LocalQuery): Boolean =
        list(ctx).firstOrNull { it.id == item.id } == item

    private fun change(ctx: android.content.Context, expected: LocalQuery, action: (LocalQuery) -> LocalQuery?): LocalQuery? {
        val file = store(ctx)
        val ls = read(file).toMutableList()
        val at = ls.indexOfFirst { it.id == expected.id && it.serial == expected.serial }
        check(at >= 0 && ls[at] == expected)
        val next = action(ls[at])
        if (next != null) ls[at] = next else ls.removeAt(at)
        write(file, ls)
        return next
    }

    internal fun encode(ls: List<LocalQuery>): JSONObject =
        JSONObject().put("schema", SCHEMA).put("queries", org.json.JSONArray(ls.map { it.json() }))

    private fun LocalQuery.json() = JSONObject().put("id", id).put("name", name).put("package", pkg)
        .put("signer", signer).put("serial", serial).put("active", active)
        .put("revisions", org.json.JSONArray(revisions.map { r ->
            JSONObject().put("number", r.number).put("parent", r.parent).put("app_version", r.appVersion)
                .put("taps", org.json.JSONArray(r.taps.map { tap ->
                    JSONObject().put("activity", tap.activity).put("marker", tap.marker).put("target", tap.target)
                }))
                .put("outputs", org.json.JSONArray(r.outputs.map { rule ->
                    JSONObject().put("activity", rule.activity).put("page", rule.page).put("label", rule.label)
                        .put("numeric", rule.numeric).put("unit", rule.unit)
                        .apply {
                            rule.between?.let { put("between", it) }
                            if (rule.layout != FieldLayout.BESIDE) put("layout", rule.layout.key)
                        }
                }))
        }))

    /** Strict: every entry must be valid (used before each write). */
    internal fun decode(o: JSONObject): List<LocalQuery> =
        decodeLenient(o).also { (_, bad) -> require(bad == 0) }.first

    /** The entries that are valid, and how many were not. The file's frame itself must be valid. */
    internal fun decodeLenient(o: JSONObject): Pair<List<LocalQuery>, Int> {
        fun JSONObject.str(k: String): String = get(k) as? String ?: error(k)
        fun JSONObject.int(k: String): Int = get(k) as? Int ?: error(k)
        fun JSONObject.long(k: String): Long = get(k).let { if (it is Int || it is Long) (it as Number).toLong() else error(k) }
        fun JSONObject.seq(k: String, max: Int): List<JSONObject> = getJSONArray(k).let { a ->
            require(a.length() <= max)
            List(a.length()) { a.getJSONObject(it) }
        }
        fun JSONObject.only(required: Set<String>, optional: Set<String> = emptySet()) {
            val keys = this.keys().asSequence().toSet()
            require(keys.containsAll(required) && (required + optional).containsAll(keys))
        }
        o.only(setOf("schema", "queries"))
        val schema = o.int("schema")
        require(schema in 1..SCHEMA)
        val entries = o.getJSONArray("queries")
        require(entries.length() <= MAX_QUERIES)
        var bad = 0
        val out = ArrayList<LocalQuery>()
        for (n in 0 until entries.length()) {
            val item = runCatching {
                val q = entries.getJSONObject(n)
                q.only(setOf("id", "name", "package", "signer", "serial", "active", "revisions"))
                val pkg = q.str("package")
                val revs = q.seq("revisions", MAX_REVISIONS).map { r ->
                    r.only(setOf("number", "parent", "taps", "outputs"), if (schema >= 2) setOf("app_version") else emptySet())
                    val taps = r.seq("taps", MAX_TAPS).map {
                        it.only(setOf("activity", "marker", "target"))
                        QueryTap(it.str("activity"), it.str("marker"), it.str("target"))
                    }
                    val outputs = r.seq("outputs", MAX_OUTPUTS).map {
                        val optOut = when {
                            schema >= 3 -> setOf("between", "layout")
                            schema >= 2 -> setOf("between")
                            else -> emptySet()
                        }
                        it.only(setOf("activity", "page", "label", "numeric", "unit"), optOut)
                        val layout = if (it.has("layout")) FieldLayout.of(it.str("layout")) else FieldLayout.BESIDE
                        FieldRule(it.str("activity"), it.str("page"), it.str("label"), it.get("numeric") as? Boolean ?: error("numeric"),
                            it.str("unit"), if (it.has("between")) it.int("between") else null, layout)
                    }
                    verify(pkg, taps, outputs)
                    QueryRevision(r.int("number"), taps, outputs, r.int("parent"), if (r.has("app_version")) r.long("app_version") else 0L)
                        .also { require(it.appVersion >= 0L) }
                }
                // Numbers only grow; older revisions may have been pruned, so a parent can be gone.
                require(revs.isNotEmpty() && revs.zipWithNext().all { (a, b) -> a.number < b.number } && revs.first().number >= 1)
                for (rev in revs) {
                    require(rev.parent in 0 until rev.number)
                    val base = revs.firstOrNull { it.number == rev.parent } ?: continue
                    require(base.outputs == rev.outputs && base.taps.size == rev.taps.size)
                    val delta = base.taps.zip(rev.taps).filter { (a, b) -> a != b }
                    require(delta.size == 1 && delta.single().let { (a, b) -> a.activity == b.activity })
                }
                val serial = q.long("serial")
                LocalQuery(q.str("id"), q.str("name"), pkg, q.str("signer"), serial, q.int("active"), revs).also {
                    require(uuidPattern.matches(it.id) && text(it.name, 40) && signerPattern.matches(it.signer) &&
                        serial in 1L until Long.MAX_VALUE && revs.any { r -> r.number == it.active })
                }
            }.getOrNull()
            if (item == null || out.any { it.id == item.id || (it.pkg == item.pkg && it.name == item.name) }) bad++
            else out += item
        }
        return out to bad
    }
}

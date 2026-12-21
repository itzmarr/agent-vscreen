package com.kilon.agentvscreen.ui

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.api.PrivateRunState
import com.kilon.agentvscreen.cmd.FieldMatch
import com.kilon.agentvscreen.cmd.FieldRule
import com.kilon.agentvscreen.cmd.LocalQueries
import com.kilon.agentvscreen.cmd.QueryRefusal
import com.kilon.agentvscreen.cmd.Teach
import com.kilon.agentvscreen.cmd.TeachLine
import com.kilon.agentvscreen.cmd.saveLocalQueryFromLesson
import com.kilon.agentvscreen.core.BackgroundOperation.ActionError
import com.kilon.agentvscreen.core.Control
import com.kilon.agentvscreen.core.ManualScreen
import com.kilon.agentvscreen.core.VScreenMap
import com.kilon.agentvscreen.core.VScreenOwnership
import com.kilon.agentvscreen.host.UserAsk
import com.kilon.agentvscreen.steps
import com.kilon.agentvscreen.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * 1.3 示教: what the user just showed, as the steps an agent will run. Untick a step that was a slip, choose whether
 * typed words are kept as they were or become a blank the agent fills ({1}), name it, save. Saved, it is a segment of
 * the app (`use 名字`); when an agent asked for the lesson, the agent gets the steps as the answer.
 * 1.4.0-beta11: the REVIEW pane of the one screen page (was its own page, TeachActivity).
 */
private fun defaultName(r: Teach.Result): String = (r.name ?: r.purpose?.take(16) ?: tr(S.teach_review_routine) + "-" +
    java.text.SimpleDateFormat("HHmm", java.util.Locale.ROOT).format(java.util.Date())).trim().replace(Regex("\\s+"), "-")

private enum class ReviewSaveMode { ROUTINE, QUERY }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReviewPane(
    r: Teach.Result,
    screenGone: Boolean,
    protection: WindowProtectionHandle,
    onProtectionDemand: (ProtectionDemand) -> Unit,
    onLeave: () -> Unit,
    onAgain: () -> Unit,
) {
    val ctx = LocalContext.current
    val cs = MiuixTheme.colorScheme
    val ask = r.ask ?: r.askId?.let { UserAsk.byId(it) }
    val appLabel = remember(r.app) { r.app?.let { VScreenOwnership.label(ctx, it) } ?: tr(S.teach_review_app_not_recognised) }
    val initialDefaultName = remember(r) { defaultName(r) }
    var name by remember(r) { mutableStateOf(initialDefaultName) }
    var nameEdited by remember(r) { mutableStateOf(false) }
    var keep by remember(r) { mutableStateOf(r.lines.indices.toSet()) }
    var literal by remember(r) { mutableStateOf(emptySet<Int>()) }
    var checks by remember(r) { mutableStateOf(r.lines.withIndex().mapNotNull { (i, l) -> l.check?.let { i to it } }.toMap()) }
    val (steps, params) = Teach.build(r.lines, keep, literal, checks)
    var sure by remember { mutableStateOf(false) }

    val queryGroup = r.query
    val canQuery = !screenGone && ask == null && ManualScreen.isManual(r.session) && queryGroup != null
    // Default to Local Query when user recorded 0 steps (direct readout), otherwise default to Routine.
    var saveMode by remember(r, canQuery) {
        mutableStateOf(if (canQuery && r.lines.isEmpty()) ReviewSaveMode.QUERY else ReviewSaveMode.ROUTINE)
    }

    var pickingOutput by remember(r) { mutableStateOf(false) }
    var queryOutputs by remember(r) { mutableStateOf(emptyList<FieldRule>()) }
    var queryStatus by remember(r) { mutableStateOf<String?>(null) }
    var queryRequest by remember(r) { mutableStateOf<QuerySave?>(null) }
    var adjustStepMarkers by remember(r) { mutableStateOf(false) }
    // Auto-select the first recognized marker per step so 95% of users never have to pick page markers manually.
    val markers = remember(r) {
        mutableStateListOf<String?>().apply { queryGroup?.taps?.forEach { add(it.markers.firstOrNull()) } }
    }
    val savingQuery = queryRequest != null

    BackHandler(enabled = pickingOutput) { pickingOutput = false }
    if (pickingOutput && queryGroup != null && !screenGone) {
        LocalFieldSelectPane(
            session = r.session,
            generation = queryGroup.generation,
            onlyActivity = queryGroup.activity,
            protection = protection,
            onProtectionDemand = onProtectionDemand,
            onPicked = { result ->
                val more = queryOutputs + result.rule
                val first = more.first()
                if (more.map { com.kilon.agentvscreen.cmd.fieldWordKey(it.label) }.distinct().size != more.size || result.rule.activity != first.activity ||
                    result.rule.page != first.page || result.rule.numeric != first.numeric || result.rule.unit != first.unit) {
                    queryStatus = tr(S.local_query_option_conflict)
                } else {
                    queryOutputs = more
                    queryStatus = null
                    // Replace the generic timestamp name with a clear "App-Label" name unless user already typed one.
                    if (!nameEdited && queryOutputs.size == 1) {
                        val autoName = "$appLabel-${result.rule.label}".replace(Regex("\\s+"), "-").take(32)
                        if (LocalQueries.text(autoName, 40)) name = autoName
                    }
                }
                pickingOutput = false
            },
            onClose = { pickingOutput = false },
        )
        return
    }
    LaunchedEffect(savingQuery) {
        onProtectionDemand(if (savingQuery) ProtectionDemand.CAPTURE_NEUTRAL else ProtectionDemand.LIVE_OPEN)
    }
    LaunchedEffect(queryRequest) {
        val req = queryRequest ?: return@LaunchedEffect
        val job = currentCoroutineContext()[Job]
        try {
            val ready = withTimeoutOrNull(2_000L) { protection.neutralCaptureReady.first { it } } == true
            if (!ready) {
                queryStatus = tr(S.field_unavailable)
                return@LaunchedEffect
            }
            withContext(Dispatchers.IO) {
                saveLocalQueryFromLesson(ctx, r, req.name, req.markers, req.outputs, req.epoch) { job?.isActive == false }
            }
            Toast.makeText(ctx, tr(S.local_query_saved), Toast.LENGTH_SHORT).show()
            Teach.clearResult(ctx)
            onLeave()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            queryStatus = querySaveProblem(e)
        } finally {
            queryRequest = null
        }
    }

    val selectedMarkers = markers.filterNotNull()
    val queryValid = queryGroup != null && selectedMarkers.size == queryGroup.taps.size && queryOutputs.isNotEmpty() && runCatching {
        LocalQueries.verify(checkNotNull(r.app), queryGroup.reviewed(selectedMarkers), queryOutputs)
    }.isSuccess

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // 1. Clean header card with friendly app name + clear 1-line description.
            Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(24.dp)).padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(tr(S.teach_review_save_this_routine), fontSize = 21.sp, fontWeight = FontWeight.Bold, color = cs.onSurface)
                ask?.let { Text(tr(S.teach_review_asked_you_to_show, it.tokenName, it.title), fontSize = 14.sp, color = cs.primary) }
                Text("$appLabel · ${steps(r.lines.size)}", fontSize = 13.sp, color = cs.onSurfaceVariantSummary)
                if (ask == null) {
                    Text(
                        tr(if (saveMode == ReviewSaveMode.QUERY) S.local_query_draft_hint else S.teach_review_no_agent_is_waiting_for),
                        fontSize = 12.5.sp, lineHeight = 18.sp, color = cs.onSurfaceVariantSummary,
                    )
                }
            }

            // 2. Explicit 2-mode pill switch (ONLY when manual & eligible for local query — one clear goal at a time).
            if (canQuery) {
                Row(
                    Modifier.fillMaxWidth().glass(RoundedCornerShape(50), lift = false).padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    GlassPill(tr(S.teach_review_mode_routine), primary = saveMode == ReviewSaveMode.ROUTINE, modifier = Modifier.weight(1f)) {
                        if (!savingQuery) saveMode = ReviewSaveMode.ROUTINE
                    }
                    GlassPill(tr(S.teach_review_mode_query), primary = saveMode == ReviewSaveMode.QUERY, modifier = Modifier.weight(1f)) {
                        if (!savingQuery) saveMode = ReviewSaveMode.QUERY
                    }
                }
            }

            // 3. Clean name input (no CLI "use" syntax jargon).
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.replace(Regex("\\s+"), "-").take(32); nameEdited = true },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(tr(S.teach_review_name_agents_call_it_with)) },
                shape = RoundedCornerShape(18.dp),
            )

            // 4. Mode-specific content: either recorded routine steps OR local query output selection.
            if (saveMode == ReviewSaveMode.QUERY && queryGroup != null) {
                Column(
                    Modifier.fillMaxWidth().glass(RoundedCornerShape(22.dp), lift = false).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(tr(S.local_query_title), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                    if (queryOutputs.isEmpty()) {
                        PrimaryButton(
                            onClick = { pickingOutput = true },
                            enabled = !savingQuery,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(tr(S.local_query_pick_output), fontWeight = FontWeight.SemiBold)
                        }
                    } else {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            queryOutputs.forEachIndexed { i, rule ->
                                Row(
                                    Modifier.clip(RoundedCornerShape(50))
                                        .background(cs.primaryContainer)
                                        .border(1.dp, cs.primary.copy(alpha = 0.3f), RoundedCornerShape(50))
                                        .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        rule.label + if (rule.unit.isNotEmpty()) " (${rule.unit})" else "",
                                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = cs.primary,
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Box(
                                        Modifier.size(22.dp).clip(CircleShape).clickable(enabled = !savingQuery) {
                                            queryOutputs = queryOutputs.filterIndexed { n, _ -> n != i }
                                            queryStatus = null
                                        },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(Icons.Filled.Close, tr(S.automation_delete), tint = cs.primary, modifier = Modifier.size(14.dp))
                                    }
                                }
                            }
                        }
                        if (queryOutputs.size < LocalQueries.MAX_OUTPUTS) {
                            SoftButton(onClick = { pickingOutput = true }, enabled = !savingQuery, compact = true) {
                                Text(tr(S.local_query_add_option))
                            }
                        }
                    }

                    // Show navigation steps compactly; only offer marker chips when a user explicitly opens adjustment.
                    if (queryGroup.taps.isNotEmpty()) {
                        val hasAlternatives = queryGroup.taps.any { it.markers.size > 1 }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                tr(S.teach_review_query_steps_auto, queryGroup.taps.size),
                                fontSize = 12.5.sp, color = cs.onSurfaceVariantSummary, modifier = Modifier.weight(1f),
                            )
                            if (hasAlternatives) {
                                Text(
                                    tr(S.teach_review_query_adjust_steps),
                                    fontSize = 12.5.sp, color = cs.primary, fontWeight = FontWeight.Medium,
                                    modifier = Modifier.clip(RoundedCornerShape(50)).clickable { adjustStepMarkers = !adjustStepMarkers }.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                        if (adjustStepMarkers) {
                            queryGroup.taps.forEachIndexed { i, step ->
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(tr(S.local_query_step, i + 1, step.target), fontSize = 13.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        step.markers.forEach { choice ->
                                            val picked = markers[i] == choice
                                            GlassPill(choice, primary = picked) { if (!savingQuery) markers[i] = choice }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    queryStatus?.let {
                        Text(it, fontSize = 12.5.sp, color = Palette.stopped)
                    }
                }
            } else {
                if (r.lines.isEmpty()) {
                    Column(
                        Modifier.fillMaxWidth().glass(RoundedCornerShape(22.dp), lift = false).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(tr(S.teach_review_nothing_was_recorded), fontSize = 14.sp, lineHeight = 20.sp, color = cs.onSurfaceVariantSummary)
                    }
                }
                r.lines.forEachIndexed { i, l -> StepRow(i, l, i in keep, i in literal, params = paramOf(r.lines, keep, literal, i),
                    onKeep = { keep = if (i in keep) keep - i else keep + i }, onLiteral = { literal = if (i in literal) literal - i else literal + i },
                    check = checks[i], onCheck = { v -> checks = if (v == null) checks - i else checks + (i to v.take(80)) }) }
                if (keep.isNotEmpty()) Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(18.dp), lift = false).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(tr(S.teach_review_how_an_agent_runs_it), fontSize = 12.sp, color = cs.onSurfaceVariantSummary)
                    Text("act \"use $name" + (1..params).joinToString("") { " <$it>" } + "\"", fontSize = 13.sp, fontFamily = FontFamily.Monospace, color = cs.onSurface)
                }
            }
        }

        // 5. ONE clear bottom action bar (no competing duplicate save buttons!).
        Row(Modifier.fillMaxWidth().glassSheet(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LinkButton(enabled = !savingQuery, onClick = { if (sure) { discard(ctx, r); onLeave() } else sure = true }, compact = true) {
                Text(if (sure) tr(S.asks_discard_for_sure) else tr(S.asks_discard), color = if (sure) Palette.stopped else cs.onSurfaceVariantSummary)
            }
            Spacer(Modifier.weight(1f))
            SoftButton(enabled = !screenGone && !savingQuery, onClick = onAgain, compact = true) {
                Text(if (screenGone) tr(S.fullscreen_activity_background_screen_closed_cannot_record) else tr(S.teach_review_record_again))
            }
            if (saveMode == ReviewSaveMode.QUERY && queryGroup != null) {
                if (queryOutputs.isEmpty()) {
                    PrimaryButton(enabled = !savingQuery, onClick = { pickingOutput = true }, compact = true) {
                        Text(tr(S.local_query_pick_output), fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    PrimaryButton(
                        enabled = !savingQuery && queryValid && LocalQueries.text(name, 40),
                        onClick = { queryRequest = QuerySave(name, selectedMarkers, queryOutputs, Control.epoch) },
                        compact = true,
                    ) {
                        Text(tr(S.local_query_save), fontWeight = FontWeight.SemiBold)
                    }
                }
            } else {
                PrimaryButton(
                    enabled = !savingQuery && name.isNotBlank() && keep.isNotEmpty() && r.app != null,
                    onClick = { save(ctx, r, name, steps, params, keep); onLeave() },
                    compact = true,
                ) {
                    Text(tr(S.teach_review_save_routine), fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

/** The blank number this typing line gets, or 0. */
private fun paramOf(lines: List<TeachLine>, keep: Set<Int>, literal: Set<Int>, i: Int): Int {
    fun blank(j: Int) = (lines[j].kind == "type" || (lines[j].kind == "value" && lines[j].typed != null)) && j in keep && !(j in literal && !lines[j].secret)
    if (!blank(i)) return 0
    return (0..i).count { blank(it) }
}

@Composable
private fun StepRow(i: Int, l: TeachLine, kept: Boolean, lit: Boolean, params: Int, onKeep: () -> Unit, onLiteral: () -> Unit,
                    check: String? = null, onCheck: (String?) -> Unit = {}) {
    val shown = when {
        l.kind == "value" && l.typed != null && !lit -> l.head + " until " + l.until.orEmpty().replaceFirst("text:${l.typed} in ", "text:{$params} in ")
        l.kind != "type" -> l.head + (l.until?.let { " until $it" } ?: "")
        lit && !l.secret -> "type ${l.typed}"
        else -> "type {$params}"
    }
    Row(Modifier.fillMaxWidth().glass(RoundedCornerShape(18.dp), lift = false).clickable(onClick = onKeep).padding(start = 4.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.Top) {
        Checkbox(kept, { onKeep() })
        Column(Modifier.weight(1f).padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(20.dp).clip(CircleShape).background(Glass.accent), contentAlignment = Alignment.Center) {
                    Text("${i + 1}", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(8.dp))
                Text(shown, fontSize = 13.sp, fontFamily = FontFamily.Monospace, color = if (kept) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
            }
            Text(l.why, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            l.warn?.let { Text(it, fontSize = 12.sp, color = Palette.stopped) }
            // 1.4.0-beta11: a check after this step: the run stops here and the agent looks (or puts it right) first.
            if (kept) {
                if (check == null) Text(tr(S.teach_review_add_a_checkpoint_agent_verifies), fontSize = 12.sp, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { onCheck(Teach.CHECK_DEFAULT) }.padding(vertical = 2.dp))
                else Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    OutlinedTextField(check, { onCheck(it) }, Modifier.fillMaxWidth(), singleLine = true, textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp),
                        label = { Text(tr(S.teach_review_checkpoint)) }, shape = RoundedCornerShape(14.dp))
                    Text(tr(S.teach_review_remove_this_check), fontSize = 12.sp, color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { onCheck(null) }.padding(vertical = 2.dp))
                }
            }
            if (l.kind == "value" && l.typed != null && kept) Text(if (lit) tr(S.teach_review_fixed_to_tap_to_let, l.typed)
                else tr(S.teach_review_filled_in_by_the_agent, params, l.typed),
                fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onLiteral).padding(vertical = 2.dp))
            if (l.kind == "type" && kept) {
                if (l.secret) Text(tr(S.teach_review_the_password_is_not_saved), fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                else Text(if (lit) tr(S.teach_review_always_types_this_text_tap)
                    else tr(S.teach_review_filled_by_the_agent_each, params),
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onLiteral).padding(vertical = 2.dp))
            }
        }
    }
}

private fun save(ctx: Context, r: Teach.Result, name: String, steps: String, params: Int, keep: Set<Int>) {
    val app = r.app ?: return
    VScreenMap.saveSegment(app, name, steps, r.start, com.kilon.agentvscreen.api.Agents.ofSession(r.session), taught = true,
        asked = (r.ask ?: r.askId?.let { UserAsk.byId(it) })?.key?.let { Teach.askedOf(it) }
            ?: r.purpose?.trim()?.takeIf { it.isNotEmpty() }?.let { "$it:${r.name.orEmpty()}" })
    Teach.sheet(r, keep)?.let { VScreenMap.savePicture(app, name, it); it.recycle() } ?: VScreenMap.pictureFile(app, name)?.delete()
    if (r.askId != null || r.ask != null) {
        val lines = JSONArray(r.lines.withIndex().filter { it.index in keep }.map { it.value.why })
        Teach.deliver(ctx, r, JSONObject().put("kind", "teach").put("name", name).put("app", app).put("steps", steps)
            .put("params", params).put("described", lines))
    }
    Toast.makeText(ctx, tr(S.teach_review_saved_as, name), Toast.LENGTH_SHORT).show()
    Teach.clearResult(ctx)
}

private fun discard(ctx: Context, r: Teach.Result) {
    r.askId?.let { UserAsk.answer(ctx, it, false) }
    Teach.clearResult(ctx)
}

/**
 * In-pane field selection for saving a local query from [ReviewPane], styled in the same backdrop + glass card +
 * framed screenshot + glassSheet bottom bar look as [AskActivity].
 */
@Composable
private fun LocalFieldSelectPane(
    session: String,
    generation: Long,
    onlyActivity: String,
    protection: WindowProtectionHandle,
    onProtectionDemand: (ProtectionDemand) -> Unit,
    onPicked: (FieldMatch) -> Unit,
    onClose: () -> Unit,
) {
    val selection = remember(session, generation, onlyActivity) { FieldMarkState().apply { reset(0) } }
    val picked = selection.picked
    val match = selection.match
    val loading = selection.loading
    val revealProtected = protection.phase.showSensitiveContent && !loading

    // Coordinate FLAG_SECURE through the single host window controller: neutral capture during reads, protected review when showing pixels/values.
    LaunchedEffect(loading) {
        onProtectionDemand(if (loading) ProtectionDemand.CAPTURE_NEUTRAL else ProtectionDemand.REVIEW_SECURE)
    }
    DisposableEffect(Unit) {
        onDispose { onProtectionDemand(ProtectionDemand.LIVE_OPEN) }
    }

    FieldSelectionRead(
        state = selection,
        session = session,
        generation = generation,
        onlyActivity = onlyActivity,
        captureReady = protection.phase.captureReady,
        confirm = onPicked,
    )

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            AskMark(28f)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(tr(S.local_query_pick_output), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(tr(S.field_local), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = { selection.requestRead() }, enabled = !loading && revealProtected) {
                Icon(Icons.Filled.Refresh, tr(S.field_read))
            }
            IconButton(onClick = { selection.clearPicks(); onClose() }) { Icon(Icons.Filled.Close, tr(S.ask_activity_close)) }
        }

        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).glass(RoundedCornerShape(22.dp)).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!revealProtected) {
                Text(tr(S.live_frame_loading), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                val res = match
                if (res != null) {
                    Text(res.value.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text(tr(S.field_preview, res.page.text, res.label.text), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text(selection.hint(), fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }
                selection.problem?.let { Text(it, fontSize = 12.5.sp, color = Palette.stopped) }
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            if (revealProtected) {
                selection.capture?.frame?.let { bitmap ->
                    val shape = RoundedCornerShape(20.dp)
                    FieldSelectionFrame(selection, Modifier.shadow(16.dp, shape).clip(shape)
                        .border(1.dp, Color(0x33FFFFFF), shape).aspectRatio(bitmap.width.toFloat() / bitmap.height))
                }
            } else {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            }
        }

        Row(Modifier.fillMaxWidth().glassSheet(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (revealProtected && match != null && !selection.manualMode) {
                SoftButton(onClick = selection::enterManualMode, compact = true) {
                    Text(tr(S.field_manual_adjust))
                }
            } else {
                LinkButton(onClick = selection::undoPick, enabled = revealProtected && picked.isNotEmpty(), compact = true) {
                    Text(tr(S.field_undo_pick))
                }
            }
            if (revealProtected && (picked.size > 1 || selection.manualMode)) {
                LinkButton(onClick = selection::exitManualMode, compact = true) {
                    Text(tr(S.field_reset))
                }
            }
            Spacer(Modifier.weight(1f))
            PrimaryButton(enabled = revealProtected && match != null, onClick = { selection.requestRead(sendAfter = true) }) {
                Text(tr(S.local_query_keep_output), fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

private data class QuerySave(val name: String, val markers: List<String>, val outputs: List<FieldRule>, val epoch: Long)

// ── Shared pure formatting helpers for saved & private queries across pages ──

internal fun querySaveProblem(e: Exception): String = when (e) {
    is QueryRefusal -> e.message?.takeIf { it.isNotBlank() } ?: tr(S.local_query_save_failed)
    is ActionError -> e.message?.takeIf { it.isNotBlank() } ?: tr(S.local_query_save_failed)
    else -> tr(S.local_query_save_failed)
}

internal fun queryHaltReason(code: String): String = tr(when (code) {
    "NOT_AT_START" -> S.local_query_not_at_start
    "PAGE_NOT_REACHED" -> S.local_query_page_not_reached
    "APP_CHANGED" -> S.local_query_wrong_page
    "NOT_FOUND" -> S.field_missing
    "AMBIGUOUS" -> S.field_ambiguous
    "UNSAFE_STEP" -> S.local_query_not_a_button
    "CANCELLED", "USER_STOPPED" -> S.local_query_cancelled
    "STALE_QUERY", "STALE_ELEMENT" -> S.local_query_stale
    "CONTROL_CHANGED" -> S.local_query_own_screen
    "SIGNER_CHANGED" -> S.local_query_signer_changed
    "QUERY_TIMEOUT" -> S.local_query_timeout
    "CONFIRM_PENDING", "SCOPE_DENIED" -> S.local_query_needs_manual
    "INPUT_FAILED" -> S.local_query_unknown_effect
    "APP_PARKED" -> S.field_screen_asleep
    "OCR_DOWN", "NO_FRAME" -> S.field_unavailable
    else -> S.local_query_failed
})

internal fun queryWhenText(@Suppress("UNUSED_PARAMETER") ctx: Context, at: Long): String {
    val fmt = if (!com.kilon.agentvscreen.I18n.en) java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.ROOT)
        else java.text.SimpleDateFormat("MMM d, HH:mm", java.util.Locale.ENGLISH)
    return fmt.format(java.util.Date(at))
}

internal fun privateRunLabel(s: PrivateRunState): String = tr(when (s) {
    PrivateRunState.QUEUED -> S.private_state_queued
    PrivateRunState.NOT_RUN -> S.private_state_not_run
    PrivateRunState.ATTEMPTED -> S.private_state_attempted
    PrivateRunState.CHECKED -> S.private_state_checked
    PrivateRunState.UNKNOWN -> S.private_state_unknown
})

/** The number as people write it: no "1.0E7", no trailing ".0". */
internal fun plainNumber(n: Double): String =
    runCatching { java.math.BigDecimal(n.toString()).stripTrailingZeros().toPlainString() }.getOrDefault(n.toString())

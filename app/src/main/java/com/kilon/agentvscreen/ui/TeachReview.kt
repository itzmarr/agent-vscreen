package com.kilon.agentvscreen.ui

import android.app.Activity
import android.content.Context
import android.graphics.Rect
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.api.PrivateRunState
import com.kilon.agentvscreen.cmd.El
import com.kilon.agentvscreen.cmd.FieldCapture
import com.kilon.agentvscreen.cmd.FieldMatch
import com.kilon.agentvscreen.cmd.FieldRule
import com.kilon.agentvscreen.cmd.LocalQueries
import com.kilon.agentvscreen.cmd.QueryRefusal
import com.kilon.agentvscreen.cmd.Teach
import com.kilon.agentvscreen.cmd.TeachLine
import com.kilon.agentvscreen.cmd.VScreenOffloadHandler
import com.kilon.agentvscreen.cmd.captureField
import com.kilon.agentvscreen.cmd.saveLocalQueryFromLesson
import com.kilon.agentvscreen.core.BackgroundOperation.ActionError
import com.kilon.agentvscreen.core.Control
import com.kilon.agentvscreen.core.ManualScreen
import com.kilon.agentvscreen.core.VScreenMap
import com.kilon.agentvscreen.host.UserAsk
import com.kilon.agentvscreen.steps
import com.kilon.agentvscreen.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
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

@Composable
internal fun ReviewPane(r: Teach.Result, screenGone: Boolean, onLeave: () -> Unit, onAgain: () -> Unit) {
    var name by remember { mutableStateOf(defaultName(r)) }
    var keep by remember { mutableStateOf(r.lines.indices.toSet()) }
    var literal by remember { mutableStateOf(emptySet<Int>()) }
    // 1.4.0-beta11: after which steps the agent checks (marked while recording, or added here), and what it looks at.
    var checks by remember { mutableStateOf(r.lines.withIndex().mapNotNull { (i, l) -> l.check?.let { i to it } }.toMap()) }
    val (steps, params) = Teach.build(r.lines, keep, literal, checks)
    val ask = r.ask ?: r.askId?.let { UserAsk.byId(it) }
    val ctx = LocalContext.current
    var sure by remember { mutableStateOf(false) }

    // Inline field selection for saving a local query (uses the same glass/backdrop look as AskActivity & ReviewPane).
    var pickingOutput by remember(r) { mutableStateOf(false) }
    var queryOutputs by remember(r) { mutableStateOf(emptyList<FieldRule>()) }
    var queryStatus by remember(r) { mutableStateOf<String?>(null) }

    val queryGroup = r.query
    if (pickingOutput && queryGroup != null && !screenGone) {
        LocalFieldSelectPane(
            session = r.session,
            generation = queryGroup.generation,
            onlyActivity = queryGroup.activity,
            onPicked = { result ->
                val more = queryOutputs + result.rule
                val first = more.first()
                if (more.map { it.label }.distinct().size != more.size || result.rule.activity != first.activity ||
                    result.rule.page != first.page || result.rule.numeric != first.numeric || result.rule.unit != first.unit) {
                    queryStatus = tr(S.local_query_option_conflict)
                } else {
                    queryOutputs = more
                    queryStatus = null
                }
                pickingOutput = false
            },
            onClose = { pickingOutput = false },
        )
        return
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(24.dp)).padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(tr(S.teach_review_save_this_routine), fontSize = 21.sp, fontWeight = FontWeight.Bold)
                ask?.let { Text(tr(S.teach_review_asked_you_to_show, it.tokenName, it.title), fontSize = 14.sp, color = MaterialTheme.colorScheme.primary) }
                Text((r.app ?: tr(S.teach_review_app_not_recognised)) + " · " + steps(r.lines.size),
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                // 1.4.0-beta11: nobody waits for it (no request, or the request ended while recording): say where it goes.
                if (ask == null) Text(tr(S.teach_review_no_agent_is_waiting_for),
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedTextField(name, { name = it.replace(Regex("\\s+"), "-").take(32) }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(tr(S.teach_review_name_agents_call_it_with)) }, shape = RoundedCornerShape(18.dp))
            if (r.lines.isEmpty()) Text(tr(S.teach_review_nothing_was_recorded), fontSize = 15.sp)
            r.lines.forEachIndexed { i, l -> StepRow(i, l, i in keep, i in literal, params = paramOf(r.lines, keep, literal, i),
                onKeep = { keep = if (i in keep) keep - i else keep + i }, onLiteral = { literal = if (i in literal) literal - i else literal + i },
                check = checks[i], onCheck = { v -> checks = if (v == null) checks - i else checks + (i to v.take(80)) }) }
            if (!screenGone && ManualScreen.isManual(r.session)) {
                if (queryGroup != null) {
                    QueryDraftCard(
                        lesson = r,
                        name = name,
                        canKeep = keep.size == r.lines.size && checks.isEmpty(),
                        outputs = queryOutputs,
                        status = queryStatus,
                        onPickOutput = { pickingOutput = true },
                        onRemoveOutput = { idx -> queryOutputs = queryOutputs.filterIndexed { n, _ -> n != idx }; queryStatus = null },
                        onStatus = { queryStatus = it },
                    )
                } else {
                    Text(tr(S.local_query_ineligible), fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp))
                }
            }
            if (keep.isNotEmpty()) Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(18.dp), lift = false).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(tr(S.teach_review_how_an_agent_runs_it), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("act \"use $name" + (1..params).joinToString("") { " <$it>" } + "\"", fontSize = 13.sp, fontFamily = FontFamily.Monospace)
            }
        }
        Row(Modifier.fillMaxWidth().glassSheet(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // 1.4.0-beta11: discarding asks once more (it cannot be undone).
            TextButton(onClick = { if (sure) { discard(ctx, r); onLeave() } else sure = true }) {
                Text(if (sure) tr(S.asks_discard_for_sure) else tr(S.asks_discard), color = if (sure) Palette.stopped else Color.Unspecified)
            }
            Spacer(Modifier.weight(1f))
            // 1.4.0-beta11: 重录 stays on this page (the live pane); without the screen it is off and says why.
            OutlinedButton(enabled = !screenGone, onClick = onAgain, modifier = Modifier.height(48.dp)) {
                Text(if (screenGone) tr(S.fullscreen_activity_background_screen_closed_cannot_record) else tr(S.teach_review_record_again))
            }
            Button(enabled = name.isNotBlank() && keep.isNotEmpty() && r.app != null, onClick = { save(ctx, r, name, steps, params, keep); onLeave() }, modifier = Modifier.height(48.dp)) {
                Text(tr(S.automation_save), fontWeight = FontWeight.SemiBold)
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QueryDraftCard(
    lesson: Teach.Result,
    name: String,
    canKeep: Boolean,
    outputs: List<FieldRule>,
    status: String?,
    onPickOutput: () -> Unit,
    onRemoveOutput: (Int) -> Unit,
    onStatus: (String?) -> Unit,
) {
    val group = lesson.query ?: return
    val ctx = LocalContext.current
    // Pre-select the sole marker when a page only offers one unique marker; otherwise let the user tap a chip.
    val markers = remember(lesson) {
        mutableStateListOf<String?>().also { list ->
            group.taps.forEach { step -> list.add(step.markers.singleOrNull()) }
        }
    }
    var saved by remember(lesson) { mutableStateOf(false) }
    var request by remember(lesson) { mutableStateOf<QuerySave?>(null) }

    LaunchedEffect(request) {
        val save = request ?: return@LaunchedEffect
        val job = currentCoroutineContext()[Job]
        try {
            withContext(Dispatchers.IO) {
                saveLocalQueryFromLesson(ctx, lesson, save.name, save.markers, save.outputs, save.epoch) { job?.isActive == false }
            }
            saved = true
            onStatus(tr(S.local_query_saved))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onStatus(querySaveProblem(e))
        } finally { request = null }
    }

    Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(22.dp), lift = false).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(tr(S.local_query_title), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Text(tr(S.local_query_draft_hint), fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 18.sp)
        if (!canKeep) Text(tr(S.local_query_full_lesson), fontSize = 12.5.sp, color = Palette.stopped)
        if (canKeep && !saved) {
            group.taps.forEachIndexed { i, step ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(tr(S.local_query_step, i + 1, step.target), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        step.markers.take(10).forEach { choice ->
                            val picked = markers[i] == choice
                            val shape = RoundedCornerShape(50)
                            Box(
                                Modifier.clip(shape)
                                    .background(if (picked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f))
                                    .border(1.dp, if (picked) MaterialTheme.colorScheme.primary else Color.Transparent, shape)
                                    .clickable { markers[i] = choice }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text(choice, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    color = if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal)
                            }
                        }
                    }
                }
            }
            if (outputs.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    outputs.forEachIndexed { i, rule ->
                        Row(
                            Modifier.clip(RoundedCornerShape(50))
                                .background(MaterialTheme.colorScheme.primaryContainer)
                                .padding(start = 12.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(rule.label + if (rule.unit.isNotEmpty()) " (${rule.unit})" else "",
                                fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(4.dp))
                            Box(Modifier.size(22.dp).clip(CircleShape).clickable(enabled = request == null) { onRemoveOutput(i) },
                                contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.Close, tr(S.automation_delete), tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
                            }
                        }
                    }
                }
            }
            val selected = markers.filterNotNull()
            val valid = selected.size == group.taps.size && outputs.isNotEmpty() && runCatching {
                LocalQueries.verify(checkNotNull(lesson.app), group.reviewed(selected), outputs)
            }.isSuccess
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = onPickOutput, enabled = outputs.size < LocalQueries.MAX_OUTPUTS && request == null) {
                    Text(tr(if (outputs.isEmpty()) S.local_query_pick_output else S.local_query_add_option))
                }
                Button(enabled = valid && LocalQueries.text(name, 40) && request == null,
                    onClick = { request = QuerySave(name, selected, outputs, Control.epoch) }) {
                    Text(tr(S.local_query_save), fontWeight = FontWeight.SemiBold)
                }
            }
        }
        status?.let {
            Text(it, fontSize = 12.5.sp, color = if (saved) Palette.takeover else Palette.stopped)
        }
    }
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
    onPicked: (FieldMatch) -> Unit,
    onClose: () -> Unit,
) {
    val ctx = LocalContext.current
    val handler = remember { VScreenOffloadHandler(ctx.applicationContext) }
    var captured by remember { mutableStateOf<FieldCapture?>(null) }
    var picked by remember { mutableStateOf<List<El>>(emptyList()) }
    var match by remember { mutableStateOf<FieldMatch?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var nonce by remember { mutableStateOf(1) }
    var confirmAfterRead by remember { mutableStateOf(false) }

    // Keep FLAG_SECURE active while selecting a result from the frozen page.
    DisposableEffect(ctx) {
        val win = (ctx as? Activity)?.window
        win?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { win?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }

    LaunchedEffect(nonce) {
        if (nonce == 0) return@LaunchedEffect
        loading = true
        val earlier = match
        val shouldConfirm = confirmAfterRead
        confirmAfterRead = false
        problem = null
        try {
            val (fresh, current) = withContext(Dispatchers.IO) {
                val fresh = handler.captureField(session, generation, onlyActivity.substringBefore('/'))
                if (onlyActivity != fresh.page.activity)
                    throw ActionError("NOT_AT_START", tr(S.local_query_wrong_page))
                val current = earlier?.let { fresh.page.resolve(it.rule) }
                if (current != null) fresh.verify(session, current)
                fresh to current
            }
            captured = fresh
            if (earlier == null) { picked = emptyList(); match = null }
            if (current != null && earlier != null) {
                picked = listOf(current.value, current.label, current.page)
                match = current
                if (!current.confirms(earlier)) problem = tr(S.field_new_value)
                else if (shouldConfirm) onPicked(current)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            captured = null; picked = emptyList(); match = null
            problem = (e as? ActionError)?.message ?: (e as? QueryRefusal)?.message ?: tr(S.field_unavailable)
        } finally {
            loading = false
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            AskMark(28f)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(tr(S.local_query_pick_output), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(tr(S.field_local), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = { if (!loading) { confirmAfterRead = false; nonce++ } }) {
                Icon(Icons.Filled.Refresh, tr(S.field_read))
            }
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, tr(S.ask_activity_close)) }
        }

        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).glass(RoundedCornerShape(22.dp)).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val res = match
            if (res != null) {
                Text(res.value.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Text(tr(S.field_preview, res.page.text, res.label.text), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                val hint = when (picked.size) {
                    0 -> tr(S.field_value)
                    1 -> tr(S.field_label, picked[0].text)
                    else -> tr(S.field_page, picked[1].text)
                }
                Text(hint, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
            problem?.let { Text(it, fontSize = 12.5.sp, color = Palette.stopped) }
        }

        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            val image = captured
            if (image != null) {
                FramedFieldCanvas(image, picked, enabled = !loading && match == null) { bounds ->
                    try {
                        val cell = image.page.pick(bounds)
                        if (picked.size == 2) match = image.page.select(picked[0], picked[1], cell)
                        picked = picked + cell
                        problem = null
                    } catch (e: ActionError) {
                        problem = e.message
                    }
                }
            }
            if (loading) CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        }

        Row(Modifier.fillMaxWidth().glassSheet(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { picked = picked.dropLast(1); match = null; problem = null }, enabled = !loading && picked.isNotEmpty()) {
                Text(tr(S.field_undo_pick))
            }
            if (picked.size > 1) {
                TextButton(onClick = { picked = emptyList(); match = null; problem = null }, enabled = !loading) {
                    Text(tr(S.field_reset))
                }
            }
            Spacer(Modifier.weight(1f))
            Button(enabled = !loading && match != null, onClick = { confirmAfterRead = true; nonce++ }, modifier = Modifier.height(48.dp)) {
                Text(tr(S.local_query_keep_output), fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun FramedFieldCanvas(capture: FieldCapture, picked: List<El>, enabled: Boolean, onPick: (Rect) -> Unit) {
    val bitmap = capture.frame
    val callback by rememberUpdatedState(onPick)
    var drag by remember(capture) { mutableStateOf<Rect?>(null) }
    Box(
        Modifier
            .shadow(16.dp, RoundedCornerShape(20.dp))
            .clip(RoundedCornerShape(20.dp))
            .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(20.dp))
            .aspectRatio(bitmap.width.toFloat() / bitmap.height)
            .pointerInput(capture, enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val start = down.position
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.singleOrNull()?.takeIf { it.id == down.id } ?: break
                            val end = change.position
                            val tap = (end - start).getDistance() < viewConfiguration.touchSlop
                            val bounds = fieldBounds(start, if (tap) start else end, size.width, size.height, bitmap.width, bitmap.height)
                            change.consume()
                            if (!change.pressed) { callback(bounds); break }
                            if (!tap) drag = bounds
                        }
                    } finally { drag = null }
                }
            },
    ) {
        Image(bitmap.asImageBitmap(), tr(S.field_pick), Modifier.matchParentSize(), contentScale = ContentScale.FillBounds)
        Canvas(Modifier.matchParentSize()) {
            val sx = size.width / bitmap.width
            val sy = size.height / bitmap.height
            fun mark(box: Rect, color: Color) {
                val origin = Offset(box.left * sx, box.top * sy)
                val extent = Size(box.width() * sx, box.height() * sy)
                drawRect(color.copy(alpha = 0.20f), origin, extent)
                drawRect(color, origin, extent, style = Stroke(2.5.dp.toPx()))
            }
            picked.forEachIndexed { i, cell -> mark(cell.box, fieldInk[i % fieldInk.size]) }
            drag?.let { mark(it, fieldInk[picked.size.coerceAtMost(2)]) }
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
    "STALE_QUERY", "CONTROL_CHANGED", "FIELD_CHANGED" -> S.local_query_stale
    "SIGNER_CHANGED" -> S.local_query_signer_changed
    "STALE_ELEMENT", "TIMEOUT" -> S.local_query_timeout
    "SECURE_SCREEN" -> S.field_secure_screen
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

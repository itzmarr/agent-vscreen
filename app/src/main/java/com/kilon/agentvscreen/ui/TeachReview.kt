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
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.api.PrivateRunState
import com.kilon.agentvscreen.cmd.FieldRule
import com.kilon.agentvscreen.cmd.LocalQueries
import com.kilon.agentvscreen.cmd.LocalQuery
import com.kilon.agentvscreen.cmd.QueryLesson
import com.kilon.agentvscreen.cmd.QueryRefusal
import com.kilon.agentvscreen.cmd.Teach
import com.kilon.agentvscreen.cmd.TeachLine
import com.kilon.agentvscreen.cmd.fieldWordKey
import com.kilon.agentvscreen.cmd.saveLocalQueryFromLesson
import com.kilon.agentvscreen.cmd.saveLocalQueryFromScreen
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
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 1.3 示教 & 2.1 本机查询: pure native Miuix review and direct single-page query creation.
 * - [DirectQueryCreatePane]: opened directly from [FullscreenQuerySheet]'s `+` button; shows the frozen interactive
 *   screen inline with a calm bottom sheet (1 tap on the value -> 1 tap on Save, zero extra page jumps).
 * - [ReviewPane]: pure Miuix review for a recorded lesson; saves as a reusable routine or (when eligible on a manual
 *   screen) switches inline to the same single-page query creator.
 */
private fun defaultName(r: Teach.Result): String = (r.name ?: r.purpose?.take(16) ?: tr(S.teach_review_routine) + "-" +
    java.text.SimpleDateFormat("HHmm", java.util.Locale.ROOT).format(java.util.Date())).trim().replace(Regex("\\s+"), "-")

private enum class ReviewSaveMode { ROUTINE, QUERY }

/** Merge a newly matched rule into [existing] while enforcing [LocalQueries] compatibility rules. */
internal fun mergeQueryOutput(existing: List<FieldRule>, candidate: FieldRule): Pair<List<FieldRule>, String?> {
    if (existing.any { it == candidate }) return existing to null
    val more = existing + candidate
    if (more.size > LocalQueries.MAX_OUTPUTS) return existing to tr(S.local_query_option_conflict)
    val first = more.first()
    val conflict = more.map { fieldWordKey(it.label) }.distinct().size != more.size ||
        candidate.activity != first.activity ||
        candidate.page != first.page ||
        candidate.numeric != first.numeric ||
        candidate.unit != first.unit
    return if (conflict) existing to tr(S.local_query_option_conflict) else more to null
}

/**
 * Direct single-page local query creation launched from [FullscreenQuerySheet]'s `+` button:
 * no dummy 0-step recording, no second page jump, pure native Miuix chrome over the live screen snapshot.
 */
@Composable
internal fun DirectQueryCreatePane(
    session: String,
    generation: Long,
    protection: WindowProtectionHandle,
    onProtectionDemand: (ProtectionDemand) -> Unit,
    onSaved: (LocalQuery) -> Unit,
    onClose: () -> Unit,
) {
    val ctx = LocalContext.current
    val cs = MiuixTheme.colorScheme
    val selection = remember(session, generation) { FieldMarkState().apply { reset(0) } }
    var savedOutputs by remember(session, generation) { mutableStateOf<List<FieldRule>>(emptyList()) }
    var name by remember(session, generation) { mutableStateOf("") }
    var nameEdited by remember(session, generation) { mutableStateOf(false) }
    var saveError by remember(session, generation) { mutableStateOf<String?>(null) }
    var pendingSave by remember(session, generation) { mutableStateOf<DirectQuerySave?>(null) }
    val saving = pendingSave != null

    val capturedPkg = selection.capture?.page?.activity?.substringBefore('/')
    val appLabel = remember(capturedPkg) { capturedPkg?.let { VScreenOwnership.label(ctx, it) } }

    LaunchedEffect(appLabel, selection.match?.rule?.label, savedOutputs.firstOrNull()?.label, nameEdited) {
        if (!nameEdited) {
            val firstLabel = savedOutputs.firstOrNull()?.label ?: selection.match?.rule?.label
            if (!firstLabel.isNullOrBlank()) {
                val base = if (!appLabel.isNullOrBlank()) "$appLabel-$firstLabel" else firstLabel
                val autoName = base.replace(Regex("\\s+"), "-").take(32)
                if (LocalQueries.text(autoName, 40)) name = autoName
            }
        }
    }

    val needCapture = selection.loading || saving
    LaunchedEffect(needCapture) {
        onProtectionDemand(if (needCapture) ProtectionDemand.CAPTURE_NEUTRAL else ProtectionDemand.REVIEW_SECURE)
    }
    DisposableEffect(Unit) {
        onDispose { onProtectionDemand(ProtectionDemand.LIVE_OPEN) }
    }

    FieldSelectionRead(
        state = selection,
        session = session,
        generation = generation,
        captureReady = protection.phase.captureReady,
        confirm = {},
    )

    LaunchedEffect(pendingSave) {
        val req = pendingSave ?: return@LaunchedEffect
        val job = currentCoroutineContext()[Job]
        try {
            val ready = withTimeoutOrNull(2_000L) { protection.neutralCaptureReady.first { it } } == true
            if (!ready) {
                saveError = tr(S.field_unavailable)
                return@LaunchedEffect
            }
            val created = withContext(Dispatchers.IO) {
                saveLocalQueryFromScreen(ctx, generation, req.pkg, req.name, req.outputs, req.epoch) { job?.isActive == false }
            }
            Toast.makeText(ctx, tr(S.local_query_saved), Toast.LENGTH_SHORT).show()
            onSaved(created)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            saveError = querySaveProblem(e)
        } finally {
            pendingSave = null
        }
    }

    BackHandler(enabled = !saving) {
        selection.clearPicks()
        onClose()
    }

    val revealProtected = protection.phase.showSensitiveContent && !needCapture
    Column(Modifier.fillMaxSize().background(cs.surface).statusBarsPadding().imePadding()) {
        PureTopBar(
            title = tr(S.local_query_new),
            subtitle = appLabel ?: tr(S.local_query_current_page),
            onClose = { if (!saving) { selection.clearPicks(); onClose() } },
            trailing = {
                MiuixTopIconButton(
                    icon = Icons.Filled.Refresh,
                    contentDescription = tr(S.field_read),
                    enabled = revealProtected && !saving,
                    onClick = { saveError = null; selection.requestRead() },
                )
            },
        )
        InlineQueryStage(
            selection = selection,
            revealProtected = revealProtected,
            busy = saving,
            savedOutputs = savedOutputs,
            name = name,
            onNameChange = { name = it.replace(Regex("\\s+"), "-").take(32); nameEdited = true; saveError = null },
            onCommitMatch = {
                val matched = selection.match?.rule ?: return@InlineQueryStage
                val (merged, err) = mergeQueryOutput(savedOutputs, matched)
                if (err != null) {
                    saveError = err
                } else {
                    savedOutputs = merged
                    saveError = null
                    selection.clearPicks()
                }
            },
            onRemoveOutput = { idx ->
                savedOutputs = savedOutputs.filterIndexed { i, _ -> i != idx }
                saveError = null
            },
            errorMessage = saveError ?: selection.problem,
            saveEnabled = !saving && capturedPkg != null && LocalQueries.text(name, 40) &&
                (savedOutputs.isNotEmpty() || selection.match != null),
            onSave = {
                val pkg = capturedPkg ?: return@InlineQueryStage
                val currentMatch = selection.match?.rule
                val (finalOutputs, err) = if (currentMatch != null) mergeQueryOutput(savedOutputs, currentMatch)
                else savedOutputs to null
                if (err != null) {
                    saveError = err
                } else if (finalOutputs.isNotEmpty()) {
                    saveError = null
                    pendingSave = DirectQuerySave(pkg, name, finalOutputs, Control.epoch)
                }
            },
            modifier = Modifier.weight(1f),
        )
    }
}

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
    val (stepsText, params) = Teach.build(r.lines, keep, literal, checks)
    var confirmDiscard by remember { mutableStateOf(false) }

    val queryGroup = r.query
    val canQuery = !screenGone && ask == null && ManualScreen.isManual(r.session) && queryGroup != null
    // Zero recorded steps on a live manual screen goes straight into single-page local query creation without an unsaveable empty-routine toggle.
    val queryOnly = canQuery && r.lines.isEmpty()
    var saveMode by remember(r, canQuery) {
        mutableStateOf(if (queryOnly) ReviewSaveMode.QUERY else ReviewSaveMode.ROUTINE)
    }
    val inQueryMode = saveMode == ReviewSaveMode.QUERY && queryGroup != null && !screenGone

    val selection = remember(r, queryGroup?.generation, queryGroup?.activity) { FieldMarkState() }
    LaunchedEffect(inQueryMode, queryGroup) {
        if (inQueryMode && queryGroup != null && selection.capture == null && !selection.loading) {
            selection.reset(0)
        }
    }

    var savedOutputs by remember(r) { mutableStateOf<List<FieldRule>>(emptyList()) }
    var queryStatus by remember(r) { mutableStateOf<String?>(null) }
    var queryRequest by remember(r) { mutableStateOf<QuerySave?>(null) }
    var adjustStepMarkers by remember(r) { mutableStateOf(false) }
    val markers = remember(r) {
        mutableStateListOf<String?>().apply { queryGroup?.taps?.forEach { add(it.markers.firstOrNull()) } }
    }
    val savingQuery = queryRequest != null

    LaunchedEffect(inQueryMode, appLabel, selection.match?.rule?.label, savedOutputs.firstOrNull()?.label, nameEdited) {
        if (inQueryMode && !nameEdited) {
            val firstLabel = savedOutputs.firstOrNull()?.label ?: selection.match?.rule?.label
            if (!firstLabel.isNullOrBlank()) {
                val autoName = "$appLabel-$firstLabel".replace(Regex("\\s+"), "-").take(32)
                if (LocalQueries.text(autoName, 40)) name = autoName
            }
        }
    }

    val demand = when {
        savingQuery -> ProtectionDemand.CAPTURE_NEUTRAL
        inQueryMode -> if (selection.loading) ProtectionDemand.CAPTURE_NEUTRAL else ProtectionDemand.REVIEW_SECURE
        else -> ProtectionDemand.LIVE_OPEN
    }
    LaunchedEffect(demand) { onProtectionDemand(demand) }
    DisposableEffect(Unit) { onDispose { onProtectionDemand(ProtectionDemand.LIVE_OPEN) } }

    if (inQueryMode && queryGroup != null) {
        FieldSelectionRead(
            state = selection,
            session = r.session,
            generation = queryGroup.generation,
            onlyActivity = queryGroup.activity,
            captureReady = protection.phase.captureReady,
            confirm = {},
        )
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

    if (confirmDiscard) {
        GlassDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { DialogTitle(tr(S.asks_discard_for_sure)) },
            text = { Text(tr(S.teach_review_save_this_routine) + " · $appLabel (${steps(r.lines.size)})", fontSize = 14.sp, color = cs.onSurfaceVariantSummary) },
            confirmButton = {
                LinkButton(onClick = { confirmDiscard = false; discard(ctx, r); onLeave() }) {
                    Text(tr(S.asks_discard), color = Palette.stopped, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                LinkButton(onClick = { confirmDiscard = false }) { Text(tr(S.app_picker_cancel)) }
            },
        )
    }

    val revealProtected = protection.phase.showSensitiveContent && !selection.loading && !savingQuery
    val selectedMarkers = markers.filterNotNull()

    Column(Modifier.fillMaxSize().background(cs.surface).statusBarsPadding().imePadding()) {
        PureTopBar(
            title = if (queryOnly) tr(S.local_query_new) else tr(S.teach_review_save_this_routine),
            subtitle = if (queryOnly) appLabel else "$appLabel · ${steps(r.lines.size)}",
            onClose = {
                if (!savingQuery) {
                    if (r.lines.isEmpty() && ask == null) { discard(ctx, r); onLeave() }
                    else confirmDiscard = true
                }
            },
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (inQueryMode) {
                        MiuixTopIconButton(
                            icon = Icons.Filled.Refresh,
                            contentDescription = tr(S.field_read),
                            enabled = revealProtected && !savingQuery,
                            onClick = { queryStatus = null; selection.requestRead() },
                        )
                    }
                    if (!screenGone) {
                        Text(
                            tr(S.teach_review_record_again),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (savingQuery) cs.onSurfaceVariantSummary else cs.primary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .clickable(enabled = !savingQuery, onClick = onAgain)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
            },
        )

        // Flat native Miuix mode switch ONLY when both Routine and Query are valid choices.
        if (canQuery && !queryOnly) {
            MiuixModeToggle(
                firstLabel = tr(S.teach_review_mode_routine),
                secondLabel = tr(S.teach_review_mode_query),
                secondSelected = saveMode == ReviewSaveMode.QUERY,
                enabled = !savingQuery,
                onSelect = { second -> saveMode = if (second) ReviewSaveMode.QUERY else ReviewSaveMode.ROUTINE },
                modifier = Modifier.padding(horizontal = Edge.card, vertical = 4.dp),
            )
        }

        val activeQueryGroup = queryGroup?.takeIf { inQueryMode }
        if (activeQueryGroup != null) {
            InlineQueryStage(
                selection = selection,
                revealProtected = revealProtected,
                busy = savingQuery,
                savedOutputs = savedOutputs,
                name = name,
                onNameChange = { name = it.replace(Regex("\\s+"), "-").take(32); nameEdited = true; queryStatus = null },
                onCommitMatch = {
                    val matched = selection.match?.rule ?: return@InlineQueryStage
                    val (merged, err) = mergeQueryOutput(savedOutputs, matched)
                    if (err != null) {
                        queryStatus = err
                    } else {
                        savedOutputs = merged
                        queryStatus = null
                        selection.clearPicks()
                    }
                },
                onRemoveOutput = { idx ->
                    savedOutputs = savedOutputs.filterIndexed { i, _ -> i != idx }
                    queryStatus = null
                },
                errorMessage = queryStatus ?: selection.problem,
                saveEnabled = !savingQuery && selectedMarkers.size == activeQueryGroup.taps.size &&
                    LocalQueries.text(name, 40) && (savedOutputs.isNotEmpty() || selection.match != null),
                onSave = {
                    val currentMatch = selection.match?.rule
                    val (finalOutputs, err) = if (currentMatch != null) mergeQueryOutput(savedOutputs, currentMatch)
                    else savedOutputs to null
                    if (err != null) {
                        queryStatus = err
                        return@InlineQueryStage
                    }
                    val ok = finalOutputs.isNotEmpty() && runCatching {
                        LocalQueries.verify(checkNotNull(r.app), activeQueryGroup.reviewed(selectedMarkers), finalOutputs)
                    }.isSuccess
                    if (!ok) {
                        queryStatus = tr(S.local_query_option_conflict)
                    } else {
                        queryStatus = null
                        queryRequest = QuerySave(name, selectedMarkers, finalOutputs, Control.epoch)
                    }
                },
                extraStepContent = if (activeQueryGroup.taps.isNotEmpty()) {
                    {
                        QueryStepsAdjuster(
                            queryGroup = activeQueryGroup,
                            markers = markers,
                            expanded = adjustStepMarkers,
                            enabled = !savingQuery,
                            onToggle = { adjustStepMarkers = !adjustStepMarkers },
                            onSelectMarker = { idx, choice -> markers[idx] = choice },
                        )
                    }
                } else null,
                modifier = Modifier.weight(1f),
            )
        } else {
            RoutineReviewBody(
                r = r,
                ask = ask,
                name = name,
                onNameChange = { name = it.replace(Regex("\\s+"), "-").take(32); nameEdited = true },
                keep = keep,
                onToggleKeep = { i -> keep = if (i in keep) keep - i else keep + i },
                literal = literal,
                onToggleLiteral = { i -> literal = if (i in literal) literal - i else literal + i },
                checks = checks,
                onChangeCheck = { i, v -> checks = if (v == null) checks - i else checks + (i to v.take(80)) },
                params = params,
                screenGone = screenGone,
                canSave = !savingQuery && name.isNotBlank() && keep.isNotEmpty() && r.app != null,
                onSave = { save(ctx, r, name, stepsText, params, keep); onLeave() },
                onAgain = onAgain,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * Shared single-page interactive screenshot stage + calm adaptive bottom sheet used by both
 * [DirectQueryCreatePane] and [ReviewPane]'s Local Query mode.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun InlineQueryStage(
    selection: FieldMarkState,
    revealProtected: Boolean,
    busy: Boolean,
    savedOutputs: List<FieldRule>,
    name: String,
    onNameChange: (String) -> Unit,
    onCommitMatch: () -> Unit,
    onRemoveOutput: (Int) -> Unit,
    errorMessage: String?,
    saveEnabled: Boolean,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
    extraStepContent: (@Composable () -> Unit)? = null,
) {
    val cs = MiuixTheme.colorScheme
    val match = selection.match
    val picked = selection.picked
    val hasSelection = match != null || savedOutputs.isNotEmpty()

    Column(modifier.fillMaxWidth()) {
        // Hero frozen screenshot stage (~60-75% of screen height).
        Box(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            val bitmap = selection.capture?.frame
            if (revealProtected && bitmap != null && !bitmap.isRecycled) {
                val shape = RoundedCornerShape(20.dp)
                FieldSelectionFrame(
                    selection,
                    Modifier
                        .shadow(10.dp, shape, ambientColor = Color(0x18000000), spotColor = Color(0x18000000))
                        .clip(shape)
                        .border(1.dp, cs.dividerLine, shape)
                        .aspectRatio(bitmap.width.toFloat() / bitmap.height),
                )
            } else {
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    insideMargin = PaddingValues(vertical = 32.dp, horizontal = 20.dp),
                ) {
                    Column(
                        Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(color = cs.primary, modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                        Text(
                            tr(if (busy) S.local_query_running else S.live_frame_loading),
                            fontSize = 13.5.sp,
                            color = cs.onSurfaceVariantSummary,
                        )
                    }
                }
            }
        }

        // Calm native Miuix bottom sheet: compact 1-line guide before tap, focused save tray once picked.
        val sheetShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
        Column(
            Modifier
                .fillMaxWidth()
                .clip(sheetShape)
                .background(cs.surfaceContainer)
                .border(0.5.dp, cs.dividerLine, sheetShape)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!hasSelection) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        if (!revealProtected) tr(S.live_frame_loading) else selection.hint(),
                        fontSize = 13.5.sp,
                        lineHeight = 19.sp,
                        color = cs.onSurfaceVariantSummary,
                        modifier = Modifier.weight(1f),
                    )
                    if (revealProtected && picked.isNotEmpty()) {
                        QuietTextChip(tr(S.field_undo_pick), onClick = selection::undoPick)
                    }
                    if (revealProtected && (picked.size > 1 || selection.manualMode)) {
                        QuietTextChip(tr(S.field_reset), onClick = selection::exitManualMode)
                    }
                }
                if (revealProtected && !errorMessage.isNullOrBlank()) {
                    Text(errorMessage, fontSize = 12.5.sp, color = Palette.stopped)
                }
            } else {
                // 1. Compact matched item summary (single row for 1-item fast path, clean removable chips for multi-item).
                if (savedOutputs.isEmpty() && match != null) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    match.label.text,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = cs.onSurfaceVariantSummary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Text(
                                    match.value.text,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = cs.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (!selection.manualMode) {
                            QuietTextChip(tr(S.field_manual_adjust), enabled = !busy, onClick = selection::enterManualMode)
                        } else {
                            QuietTextChip(tr(S.field_reset), enabled = !busy, onClick = selection::exitManualMode)
                        }
                        QuietIconTextChip(
                            icon = Icons.Filled.Add,
                            label = tr(S.local_query_add_option),
                            enabled = !busy,
                            onClick = onCommitMatch,
                        )
                    }
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        savedOutputs.forEachIndexed { idx, rule ->
                            Row(
                                Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(cs.primaryContainer)
                                    .padding(start = 11.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    rule.label + if (rule.unit.isNotEmpty()) " (${rule.unit})" else "",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = cs.primary,
                                )
                                Spacer(Modifier.width(4.dp))
                                Box(
                                    Modifier.size(20.dp).clip(CircleShape).clickable(enabled = !busy) { onRemoveOutput(idx) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Filled.Close, tr(S.automation_delete), tint = cs.primary, modifier = Modifier.size(13.dp))
                                }
                            }
                        }
                        if (match != null && savedOutputs.size < LocalQueries.MAX_OUTPUTS) {
                            QuietIconTextChip(
                                icon = Icons.Filled.Add,
                                label = "${tr(S.local_query_keep_output)} · ${match.label.text}",
                                enabled = !busy,
                                onClick = onCommitMatch,
                            )
                        } else if (match == null && savedOutputs.size < LocalQueries.MAX_OUTPUTS && revealProtected) {
                            Text(
                                selection.hint(),
                                fontSize = 12.5.sp,
                                color = cs.onSurfaceVariantSummary,
                                modifier = Modifier.align(Alignment.CenterVertically),
                            )
                        }
                    }
                }

                // 2. Optional compact navigation-step marker adjuster (only in multi-step ReviewPane).
                extraStepContent?.invoke()

                // 3. Auto-filled borderless Miuix name field.
                AvsField(
                    value = name,
                    onValueChange = onNameChange,
                    placeholder = tr(S.teach_review_name_agents_call_it_with),
                    singleLine = true,
                )

                if (!errorMessage.isNullOrBlank()) {
                    Text(errorMessage, fontSize = 12.5.sp, color = Palette.stopped)
                }

                // 4. ONE single clear full-width purple action button.
                PrimaryButton(
                    onClick = onSave,
                    enabled = revealProtected && saveEnabled,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(tr(S.local_query_save), fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
internal fun RoutineReviewBody(
    r: Teach.Result,
    ask: UserAsk.Ask?,
    name: String,
    onNameChange: (String) -> Unit,
    keep: Set<Int>,
    onToggleKeep: (Int) -> Unit,
    literal: Set<Int>,
    onToggleLiteral: (Int) -> Unit,
    checks: Map<Int, String>,
    onChangeCheck: (Int, String?) -> Unit,
    params: Int,
    screenGone: Boolean,
    canSave: Boolean,
    onSave: () -> Unit,
    onAgain: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MiuixTheme.colorScheme
    Column(modifier.fillMaxWidth()) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (ask != null) {
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = Edge.card, vertical = 6.dp),
                    insideMargin = PaddingValues(14.dp),
                ) {
                    Text(
                        tr(S.teach_review_asked_you_to_show, ask.tokenName, ask.title),
                        fontSize = 13.5.sp,
                        lineHeight = 19.sp,
                        color = cs.primary,
                        fontWeight = FontWeight.Medium,
                    )
                }
            } else {
                Text(
                    tr(S.teach_review_no_agent_is_waiting_for),
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    color = cs.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = Edge.text, vertical = 6.dp),
                )
            }

            SmallTitle(tr(S.teach_review_name_agents_call_it_with))
            Card(
                Modifier.fillMaxWidth().padding(horizontal = Edge.card),
                insideMargin = PaddingValues(12.dp),
            ) {
                AvsField(
                    value = name,
                    onValueChange = onNameChange,
                    placeholder = tr(S.teach_review_name_agents_call_it_with),
                    singleLine = true,
                )
            }

            SmallTitle("${tr(S.teach_review_routine).replaceFirstChar { it.titlecase() }} · ${steps(r.lines.size)}")
            if (r.lines.isEmpty()) {
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = Edge.card),
                    insideMargin = PaddingValues(16.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            tr(S.teach_review_nothing_was_recorded),
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            color = cs.onSurfaceVariantSummary,
                        )
                        if (!screenGone) {
                            SoftButton(onClick = onAgain, modifier = Modifier.fillMaxWidth()) {
                                Text(tr(S.teach_review_record_again), fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            } else {
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = Edge.card),
                    insideMargin = PaddingValues(0.dp),
                ) {
                    r.lines.forEachIndexed { i, line ->
                        if (i > 0) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 52.dp, end = 16.dp),
                                thickness = 0.5.dp,
                                color = cs.dividerLine,
                            )
                        }
                        StepRow(
                            i = i,
                            l = line,
                            kept = i in keep,
                            lit = i in literal,
                            params = paramOf(r.lines, keep, literal, i),
                            onKeep = { onToggleKeep(i) },
                            onLiteral = { onToggleLiteral(i) },
                            check = checks[i],
                            onCheck = { v -> onChangeCheck(i, v) },
                        )
                    }
                }
            }

            if (keep.isNotEmpty()) {
                SmallTitle(tr(S.teach_review_how_an_agent_runs_it))
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = Edge.card),
                    insideMargin = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Text(
                        "act \"use $name" + (1..params).joinToString("") { " <$it>" } + "\"",
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        color = cs.onSurface,
                    )
                }
            }
        }

        // Single calm native Miuix bottom action bar.
        Column(
            Modifier
                .fillMaxWidth()
                .background(cs.surfaceContainer)
                .navigationBarsPadding(),
        ) {
            HorizontalDivider(thickness = 0.5.dp, color = cs.dividerLine)
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                PrimaryButton(
                    enabled = canSave,
                    onClick = onSave,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(tr(S.teach_review_save_routine), fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QueryStepsAdjuster(
    queryGroup: QueryLesson,
    markers: List<String?>,
    expanded: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
    onSelectMarker: (Int, String) -> Unit,
) {
    val cs = MiuixTheme.colorScheme
    val hasAlternatives = queryGroup.taps.any { it.markers.size > 1 }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                tr(S.teach_review_query_steps_auto, queryGroup.taps.size),
                fontSize = 12.5.sp,
                color = cs.onSurfaceVariantSummary,
                modifier = Modifier.weight(1f),
            )
            if (hasAlternatives) {
                QuietTextChip(tr(S.teach_review_query_adjust_steps), enabled = enabled, onClick = onToggle)
            }
        }
        if (expanded) {
            queryGroup.taps.forEachIndexed { i, step ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(tr(S.local_query_step, i + 1, step.target), fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        step.markers.forEach { choice ->
                            GlassPill(choice, primary = markers.getOrNull(i) == choice) {
                                if (enabled) onSelectMarker(i, choice)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PureTopBar(
    title: String,
    subtitle: String?,
    onClose: () -> Unit,
    trailing: @Composable () -> Unit = {},
) {
    val cs = MiuixTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        MiuixTopIconButton(icon = Icons.Filled.Close, contentDescription = tr(S.ask_activity_close), onClick = onClose)
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, fontSize = 12.sp, color = cs.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        trailing()
    }
}

@Composable
private fun MiuixTopIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val cs = MiuixTheme.colorScheme
    Box(
        Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(cs.secondaryContainer)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription,
            tint = if (enabled) cs.onSurface else cs.onSurfaceVariantSummary.copy(alpha = 0.45f),
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
internal fun MiuixModeToggle(
    firstLabel: String,
    secondLabel: String,
    secondSelected: Boolean,
    enabled: Boolean,
    onSelect: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MiuixTheme.colorScheme
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(cs.secondaryContainer)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        listOf(false to firstLabel, true to secondLabel).forEach { (isSecond, label) ->
            val selected = isSecond == secondSelected
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (selected) cs.primary else Color.Transparent)
                    .clickable(enabled = enabled) { onSelect(isSecond) }
                    .padding(vertical = 8.dp, horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    fontSize = 13.5.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) cs.onPrimary else cs.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun QuietTextChip(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val cs = MiuixTheme.colorScheme
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(cs.secondaryContainer)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = if (enabled) cs.primary else cs.onSurfaceVariantSummary,
            maxLines = 1,
        )
    }
}

@Composable
private fun QuietIconTextChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val cs = MiuixTheme.colorScheme
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(cs.primaryContainer)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(icon, null, tint = cs.primary, modifier = Modifier.size(14.dp))
        Text(
            label,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = cs.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The blank number this typing line gets, or 0. */
private fun paramOf(lines: List<TeachLine>, keep: Set<Int>, literal: Set<Int>, i: Int): Int {
    fun blank(j: Int) = (lines[j].kind == "type" || (lines[j].kind == "value" && lines[j].typed != null)) && j in keep && !(j in literal && !lines[j].secret)
    if (!blank(i)) return 0
    return (0..i).count { blank(it) }
}

@Composable
private fun StepRow(
    i: Int,
    l: TeachLine,
    kept: Boolean,
    lit: Boolean,
    params: Int,
    onKeep: () -> Unit,
    onLiteral: () -> Unit,
    check: String? = null,
    onCheck: (String?) -> Unit = {},
) {
    val cs = MiuixTheme.colorScheme
    val shown = when {
        l.kind == "value" && l.typed != null && !lit -> l.head + " until " + l.until.orEmpty().replaceFirst("text:${l.typed} in ", "text:{$params} in ")
        l.kind != "type" -> l.head + (l.until?.let { " until $it" } ?: "")
        lit && !l.secret -> "type ${l.typed}"
        else -> "type {$params}"
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onKeep)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.padding(top = 2.dp)) {
            Checkbox(state = ToggleableState(kept), onClick = onKeep)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    Modifier.size(20.dp).clip(CircleShape).background(if (kept) cs.primary else cs.secondaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "${i + 1}",
                        color = if (kept) cs.onPrimary else cs.onSurfaceVariantSummary,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Text(
                    l.why.ifBlank { shown },
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (kept) cs.onSurface else cs.onSurfaceVariantSummary,
                )
            }
            Text(
                shown,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                color = cs.onSurfaceVariantSummary,
            )
            l.warn?.let { Text(it, fontSize = 12.sp, color = Palette.stopped) }
            if (kept) {
                if (check == null) {
                    Text(
                        tr(S.teach_review_add_a_checkpoint_agent_verifies),
                        fontSize = 12.sp,
                        color = cs.primary,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { onCheck(Teach.CHECK_DEFAULT) }.padding(vertical = 2.dp),
                    )
                } else {
                    Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        AvsField(
                            value = check,
                            onValueChange = onCheck,
                            placeholder = tr(S.teach_review_checkpoint),
                            title = tr(S.teach_review_checkpoint),
                            singleLine = true,
                        )
                        Text(
                            tr(S.teach_review_remove_this_check),
                            fontSize = 12.sp,
                            color = cs.onSurfaceVariantSummary,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { onCheck(null) }.padding(vertical = 2.dp),
                        )
                    }
                }
                if (l.kind == "value" && l.typed != null) {
                    Text(
                        if (lit) tr(S.teach_review_fixed_to_tap_to_let, l.typed)
                        else tr(S.teach_review_filled_in_by_the_agent, params, l.typed),
                        fontSize = 12.sp,
                        color = cs.primary,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onLiteral).padding(vertical = 2.dp),
                    )
                }
                if (l.kind == "type") {
                    if (l.secret) {
                        Text(tr(S.teach_review_the_password_is_not_saved), fontSize = 12.sp, color = cs.primary)
                    } else {
                        Text(
                            if (lit) tr(S.teach_review_always_types_this_text_tap)
                            else tr(S.teach_review_filled_by_the_agent_each, params),
                            fontSize = 12.sp,
                            color = cs.primary,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onLiteral).padding(vertical = 2.dp),
                        )
                    }
                }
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

private data class QuerySave(val name: String, val markers: List<String>, val outputs: List<FieldRule>, val epoch: Long)
private data class DirectQuerySave(val pkg: String, val name: String, val outputs: List<FieldRule>, val epoch: Long)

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

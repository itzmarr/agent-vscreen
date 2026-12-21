package com.kilon.agentvscreen.ui

import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.tr

import android.app.KeyguardManager
import android.content.Context
import android.view.Display
import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kilon.agentvscreen.api.PrivatePhoneState
import com.kilon.agentvscreen.api.PrivateQueries
import com.kilon.agentvscreen.api.PrivateRunState
import com.kilon.agentvscreen.api.Tokens
import com.kilon.agentvscreen.cmd.LocalQueries
import com.kilon.agentvscreen.cmd.LocalQuery
import com.kilon.agentvscreen.cmd.QueryReading
import com.kilon.agentvscreen.cmd.QueryRepairChoices
import com.kilon.agentvscreen.cmd.QueryRun
import com.kilon.agentvscreen.cmd.previewQueryRepair
import com.kilon.agentvscreen.cmd.runLocalQuery
import com.kilon.agentvscreen.cmd.saveQueryRepair
import com.kilon.agentvscreen.core.Control
import com.kilon.agentvscreen.core.ManualScreen
import com.kilon.agentvscreen.core.VScreenOwnership
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.draw.alpha
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.core.VScreenShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Both entry points must check the live display, not the last app recorded by the UI. */
internal suspend fun openQueryScreen(ctx: Context, targetPkg: String, queryId: String? = null): Result<Unit> {
    val ready = withContext(Dispatchers.IO) {
        runCatching {
            val state = BackgroundOperation.state.value
            val id = state.displayId
            val reuse = id != null && id > 0 && ManualScreen.isManual(state.ownerSessionId) &&
                BackgroundOperation.manualQueryReady(state, state.generation, Control.epoch, held = true) &&
                runCatching { VScreenShell.topPackage(id) }.getOrNull() == targetPkg
            if (!reuse) ManualScreen.open(ctx.applicationContext, targetPkg).getOrThrow()
        }
    }
    return ready.mapCatching {
        val intent = android.content.Intent(ctx, FullscreenActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (queryId == null) intent.putExtra(FullscreenActivity.EXTRA_PRIVATE_QUERIES, true)
        else intent.putExtra(FullscreenActivity.EXTRA_QUERY_ID, queryId)
        MainDisplay.start(ctx, intent)
    }
}

/** Each revision replaces the previous one-shot timer. Expiry itself bumps the revision. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@Composable
internal fun ObservePrivateQueries(broker: com.kilon.agentvscreen.api.PrivateQueryBroker?, refresh: suspend () -> Unit) {
    if (broker == null) return
    val changes = remember(broker) {
        broker.revision.transformLatest {
            emit(Unit)
            val wait = withContext(Dispatchers.IO) { broker.nextDeadlineMs() } ?: return@transformLatest
            delay(wait + 50L)
            emit(Unit)
        }
    }
    ObserveUiUpdates(broker, fallbackMs = null, sources = listOf(changes), refresh = refresh)
}

internal data class QueryResultKey(val queryId: String, val serial: Long, val option: Int, val generation: Long)

private data class LiveQueryFacts(val signerChanged: Boolean, val appUpdated: Boolean)
private data class LiveQueryRun(val item: LocalQuery, val option: Int, val epoch: Long, val cancel: AtomicBoolean = AtomicBoolean())
private data class LiveQueryFix(val item: LocalQuery, val step: Int, val epoch: Long, val choices: QueryRepairChoices)

/**
 * Translucent dark-glass overlay sheet anchored over the live background screen: keeps the live app visible above
 * while refreshing saved queries, repairing a broken step, or reviewing/running/sharing a pending private query
 * request. Managing pairings & full history lives on the native Miuix Agent and Lessons pages.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FullscreenQuerySheet(
    generation: Long,
    initialQueryId: String?,
    startPrivate: Boolean,
    protection: WindowProtectionHandle,
    onCaptureBusyChanged: (Boolean) -> Unit,
    onSnapshotUpdated: (android.graphics.Bitmap?) -> Unit,
    onCreateQuery: (() -> Unit)? = null,
    onClose: () -> Unit,
) {
    val ctx = LocalContext.current
    val actx = ctx.applicationContext
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val life = LocalLifecycleOwner.current.lifecycle
    val keyguard = remember(actx) { actx.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager }
    var load by remember { mutableIntStateOf(0) }
    var tabPrivate by remember(startPrivate) { mutableStateOf(startPrivate) }
    var items by remember { mutableStateOf<List<LocalQuery>?>(null) }
    var facts by remember { mutableStateOf<Map<String, LiveQueryFacts>>(emptyMap()) }
    var selected by remember(initialQueryId) { mutableStateOf(initialQueryId) }
    var option by remember { mutableIntStateOf(0) }
    var launch by remember { mutableStateOf<LiveQueryRun?>(null) }
    val outcomes = remember(generation) { androidx.compose.runtime.mutableStateMapOf<QueryResultKey, QueryRun>() }
    val readings = remember(generation) { androidx.compose.runtime.mutableStateMapOf<QueryResultKey, QueryReading>() }
    var problem by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf(false) }
    var repair by remember { mutableStateOf<LiveQueryFix?>(null) }
    val pendingRun by rememberUpdatedState(launch)

    // Private query foreground & lifecycle guards.
    val focused = remember { AtomicBoolean(view.hasWindowFocus()) }
    val resumed = remember { AtomicBoolean(life.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    val primary = remember { AtomicBoolean(view.display?.displayId == Display.DEFAULT_DISPLAY) }
    var isResumed by remember { mutableStateOf(resumed.get()) }
    val tokens by Tokens.list.collectAsState()
    val peers = remember(tokens) { tokens.filter { it.privateQueriesOnly && !it.revoked && !it.expired } }
    val broker by produceState<com.kilon.agentvscreen.api.PrivateQueryBroker?>(null, actx) {
        value = withContext(Dispatchers.IO) { runCatching { PrivateQueries.broker(actx) }.getOrNull() }
    }
    var privateState by remember { mutableStateOf<PrivatePhoneState?>(null) }
    var privateReviewId by remember { mutableStateOf<String?>(null) }
    var privateCancel by remember { mutableStateOf<AtomicBoolean?>(null) }
    var privateBusy by remember { mutableStateOf(false) }
    var privateErr by remember { mutableStateOf(false) }

    fun foreground() = resumed.get() && focused.get() && primary.get() && keyguard?.isDeviceLocked == false
    fun privateReady() = foreground() && BackgroundOperation.manualQueryReady(BackgroundOperation.state.value, generation, Control.epoch, held = true)
    fun captureBackdrop() {
        val frame = BackgroundOperation.previewDisplayFor(ManualScreen.SESSION)
            ?.takeIf { !it.latestAllZero }
            ?.latestFrame()
            ?.takeIf { !it.isRecycled }
        if (frame != null) onSnapshotUpdated(frame)
    }

    val captureBusy = launch != null || privateCancel != null || editing
    LaunchedEffect(captureBusy) { onCaptureBusyChanged(captureBusy) }
    DisposableEffect(Unit) { onDispose { onCaptureBusyChanged(false) } }

    DisposableEffect(view, life) {
        val beforeFilter = view.filterTouchesWhenObscured
        view.filterTouchesWhenObscured = true
        val focusListen = ViewTreeObserver.OnWindowFocusChangeListener {
            focused.set(it)
            primary.set(view.display?.displayId == Display.DEFAULT_DISPLAY)
        }
        val lifeListen = LifecycleEventObserver { _, event ->
            val ok = life.currentState.isAtLeast(Lifecycle.State.RESUMED) && event != Lifecycle.Event.ON_PAUSE
            resumed.set(ok); isResumed = ok
            if (!ok) { pendingRun?.cancel?.set(true); privateCancel?.set(true) }
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(focusListen)
        life.addObserver(lifeListen)
        onDispose {
            pendingRun?.cancel?.set(true)
            privateCancel?.set(true)
            resumed.set(false); focused.set(false); primary.set(false)
            view.filterTouchesWhenObscured = beforeFilter
            view.viewTreeObserver.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(focusListen)
            life.removeObserver(lifeListen)
        }
    }

    LaunchedEffect(load) {
        try {
            val (list, known) = withContext(Dispatchers.IO) {
                val list = LocalQueries.list(ctx)
                list to list.associate { q ->
                    q.id to LiveQueryFacts(LocalQueries.signer(ctx, q.pkg) != q.signer, LocalQueries.appUpdated(ctx, q))
                }
            }
            items = list; facts = known
            if (selected != null && list.none { it.id == selected }) selected = null
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            com.kilon.agentvscreen.host.AppLogger.error("FullscreenQuerySheet", "load queries failed", e)
            items = emptyList()
            problem = tr(S.local_query_save_failed)
        }
    }

    suspend fun refreshPrivate() {
        val b = broker ?: return
        try { privateState = withContext(Dispatchers.IO) { b.phone() } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { privateState = null; privateErr = true }
    }
    ObservePrivateQueries(broker) { refreshPrivate() }

    LaunchedEffect(launch) {
        val go = launch ?: return@LaunchedEffect
        try {
            val ready = withTimeoutOrNull(2_000L) { protection.neutralCaptureReady.first { it } } == true
            if (!ready) {
                problem = tr(S.field_unavailable)
                return@LaunchedEffect
            }
            if (go.cancel.get() || !foreground()) return@LaunchedEffect
            val result = withContext(NonCancellable + Dispatchers.IO) {
                runLocalQuery(ctx, go.item, go.option, generation, go.epoch) { go.cancel.get() || !foreground() }
            }
            captureBackdrop()
            val key = QueryResultKey(go.item.id, go.item.serial, go.option, generation)
            outcomes[key] = result
            (result as? QueryRun.Read)?.let { readings[key] = it.value }
        } finally { launch = null }
    }

    fun <T> updateQuery(action: () -> T, done: (T) -> Unit) {
        editing = true; problem = null
        scope.launch {
            try {
                val ready = withTimeoutOrNull(2_000L) { protection.neutralCaptureReady.first { it } } == true
                if (!ready) { problem = tr(S.field_unavailable); return@launch }
                val res = withContext(Dispatchers.IO) { action() }
                captureBackdrop()
                done(res)
            }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { problem = querySaveProblem(e) }
            finally { editing = false }
        }
    }

    fun mutatePrivate(op: (com.kilon.agentvscreen.api.PrivateQueryBroker) -> Boolean) {
        val b = broker ?: return
        if (!foreground() || privateBusy) return
        privateBusy = true; privateErr = false
        scope.launch {
            try {
                if (!withContext(Dispatchers.IO) { foreground() && op(b) }) privateErr = true
                refreshPrivate()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { privateErr = true }
            finally { privateBusy = false }
        }
    }

    fun executePrivate(id: String) {
        val b = broker ?: return
        if (privateBusy) return
        if (!privateReady()) {
            privateErr = true
            return
        }
        privateBusy = true; privateErr = false
        val ep = Control.epoch
        val stop = AtomicBoolean()
        privateCancel = stop
        scope.launch {
            try {
                val ready = withTimeoutOrNull(2_000L) { protection.neutralCaptureReady.first { it } } == true
                if (!ready || stop.get() || !privateReady()) {
                    if (!stop.get()) privateErr = true
                    return@launch
                }
                val ok = withContext(NonCancellable + Dispatchers.IO) {
                    if (!privateReady() || ep != Control.epoch || stop.get()) return@withContext false
                    val plan = b.begin(id) ?: return@withContext false
                    try {
                        val outcome = runLocalQuery(actx, plan.item, plan.output, generation, ep) {
                            !foreground() || stop.get() || !b.canProceed(id)
                        }
                        if (foreground() && !stop.get()) b.finish(id, outcome) else b.deny(id)
                    } catch (e: Exception) {
                        runCatching { b.deny(id) }
                        throw e
                    }
                    true
                }
                captureBackdrop()
                if (!ok) privateErr = true
                refreshPrivate()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { privateErr = true }
            finally { privateCancel = null; privateBusy = false }
        }
    }

    val pendingPrivate = privateState?.pending.orEmpty()
    val loadedItems = items
    val item = loadedItems?.firstOrNull { it.id == selected }
    val cur = item?.current
    val itemFacts = item?.let { facts[it.id] }
    val shape = RoundedCornerShape(24.dp)
    val cs = MiuixTheme.colorScheme

    Column(
        Modifier.fillMaxWidth().heightIn(max = 430.dp).eatTouches().glassSheet(shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Header row: title / tab switch + close. Never reveal query details or Run/Share while not in PROTECTED_REVIEW.
        val revealProtected = protection.phase.showSensitiveContent && !captureBusy
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val stop = launch?.cancel ?: privateCancel
            if (stop != null) {
                Text(tr(S.local_query_running), color = cs.onSurface, fontSize = 13.sp, modifier = Modifier.weight(1f))
                GlassPill(tr(S.automation_cancel), primary = false) { stop.set(true) }
            } else if (!revealProtected) {
                Text(tr(if (editing) S.local_query_running else S.live_frame_loading), color = cs.onSurface, fontSize = 13.sp, modifier = Modifier.weight(1f))
            } else {
                GlassPill(tr(S.local_query_title), primary = !tabPrivate) { if (!privateBusy) tabPrivate = false }
                if (pendingPrivate.isNotEmpty() || startPrivate || tabPrivate) {
                    val label = if (pendingPrivate.isNotEmpty()) "${tr(S.private_phone_title)} (${pendingPrivate.size})" else tr(S.private_phone_title)
                    GlassPill(label, primary = tabPrivate) { if (!editing) tabPrivate = true }
                }
                Spacer(Modifier.weight(1f))
                if (!tabPrivate && onCreateQuery != null && !editing && !privateBusy) {
                    Box(Modifier.size(36.dp).clip(CircleShape).background(cs.primaryContainer).clickable(onClick = onCreateQuery), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.Add, tr(S.local_query_new), tint = cs.primary, modifier = Modifier.size(18.dp))
                    }
                }
            }
            Box(Modifier.size(36.dp).clip(CircleShape).background(cs.secondaryContainer).border(1.dp, cs.dividerLine, CircleShape).clickable(enabled = !editing) {
                if (stop != null) stop.set(true) else onClose()
            }, contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Close, tr(if (stop != null) S.automation_cancel else S.ask_activity_close), tint = cs.onSurface, modifier = Modifier.size(16.dp))
            }
        }
        if (!revealProtected) return@Column

        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (tabPrivate) {
                if (privateErr) Text(tr(S.private_phone_unavailable), color = Palette.stopped, fontSize = 12.5.sp)
                if (pendingPrivate.isEmpty() && privateCancel == null) {
                    Text(tr(S.private_phone_no_pending), color = cs.onSurfaceVariantSummary, fontSize = 13.sp)
                }
                pendingPrivate.forEach { waiting ->
                    val record = waiting.record
                    val field = waiting.item.current.outputs[waiting.output]
                    val who = peers.firstOrNull { it.id == record.peer }?.name ?: tr(S.settings_unknown)
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(cs.surfaceContainerHigh)
                        .border(1.dp, cs.primary.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                        .padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(tr(S.private_phone_requested, who, waiting.item.name, field.label), color = cs.onSurface, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(queryWhenText(ctx, record.createdAt) + " · " + privateRunLabel(record.state), color = cs.onSurfaceVariantSummary, fontSize = 11.5.sp)
                        if (record.state == PrivateRunState.QUEUED && !privateBusy) {
                            if (privateReviewId == record.id) {
                                Text(VScreenOwnership.label(ctx, waiting.item.pkg) + " · " + tr(S.local_query_version, waiting.item.active), color = cs.onSurface, fontSize = 12.sp)
                                waiting.item.current.taps.forEachIndexed { i, step ->
                                    Text(tr(S.local_query_step, i + 1, step.target) + " · " + step.marker, color = cs.onSurfaceVariantSummary, fontSize = 12.sp)
                                }
                                Text(tr(S.private_phone_execute_hint), color = cs.onSurfaceVariantSummary, fontSize = 11.5.sp)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    GlassPill(tr(S.private_phone_execute), primary = true, modifier = Modifier.weight(1f)) {
                                        privateReviewId = null; executePrivate(record.id)
                                    }
                                    GlassPill(tr(S.ask_activity_deny), primary = false) {
                                        privateReviewId = null; mutatePrivate { b -> b.deny(record.id); true }
                                    }
                                }
                            } else {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    GlassPill(tr(S.private_phone_review), primary = true, modifier = Modifier.weight(1f)) { privateReviewId = record.id }
                                    GlassPill(tr(S.ask_activity_deny), primary = false) { mutatePrivate { b -> b.deny(record.id); true } }
                                }
                            }
                        }
                        val value = waiting.preview
                        if (value != null && !privateBusy) {
                            Text(tr(S.private_phone_verify, plainNumber(value.number), value.unit), color = cs.primary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                GlassPill(tr(S.private_phone_share), primary = true, modifier = Modifier.weight(1f)) {
                                    mutatePrivate { b ->
                                        b.publish(record.id, value).also {
                                            if (it) com.kilon.agentvscreen.host.Audit.security("private_query_share", "$who ${waiting.item.name}")
                                        }
                                    }
                                }
                                GlassPill(tr(S.ask_activity_deny), primary = false) { mutatePrivate { b -> b.deny(record.id); true } }
                            }
                        }
                    }
                }
            } else {
                problem?.let { Text(it, color = Palette.stopped, fontSize = 12.5.sp) }
                if (loadedItems == null) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = cs.primary, modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                    }
                } else if (item == null || cur == null) {
                    if (loadedItems.isEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(tr(S.local_query_empty), color = cs.onSurfaceVariantSummary, fontSize = 13.sp)
                            if (onCreateQuery != null) {
                                GlassPill(tr(S.local_query_new), primary = true, modifier = Modifier.fillMaxWidth(), onClick = onCreateQuery)
                            }
                        }
                    }
                    loadedItems.forEach { q ->
                        val appName = remember(q.pkg) { VScreenOwnership.label(ctx, q.pkg) }
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(cs.surfaceContainerHigh).border(1.dp, cs.dividerLine, RoundedCornerShape(14.dp))
                                .clickable { problem = null; repair = null; selected = q.id; option = 0 }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(q.name, color = cs.onSurface, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(appName + " · " + tr(S.local_query_version, q.active), color = cs.onSurfaceVariantSummary, fontSize = 11.5.sp)
                            }
                        }
                    }
                } else {
                    val appName = remember(item.pkg) { VScreenOwnership.label(ctx, item.pkg) }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(item.name, color = cs.onSurface, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(appName + " · " + tr(S.local_query_version, cur.number), color = cs.onSurfaceVariantSummary, fontSize = 11.5.sp)
                        if (loadedItems.size > 1 && launch == null && !editing) {
                            Text(tr(S.local_query_all), color = cs.primary, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                                modifier = Modifier.clip(RoundedCornerShape(50)).clickable { selected = null; repair = null; problem = null }.padding(horizontal = 6.dp, vertical = 3.dp))
                        }
                    }
                    if (itemFacts?.signerChanged == true) Text(tr(S.local_query_signer_changed), color = Palette.stopped, fontSize = 12.sp)
                    else if (itemFacts?.appUpdated == true) Text(tr(S.local_query_app_updated), color = cs.primary, fontSize = 12.sp)
                    if (cur.outputs.size > 1 && launch == null && !editing) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            cur.outputs.forEachIndexed { idx, out ->
                                GlassPill(out.label, primary = idx == option) { option = idx; problem = null; repair = null }
                            }
                        }
                    }
                    cur.taps.forEachIndexed { index, step ->
                        Text("[${index + 1}] " + tr(S.local_query_step_tap, step.target) + " · " + step.marker,
                            color = cs.onSurfaceVariantSummary, fontSize = 12.5.sp)
                    }
                    val key = QueryResultKey(item.id, item.serial, option, generation)
                    val outcome = outcomes[key]
                    readings[key]?.let { value ->
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(cs.primaryContainer.copy(alpha = 0.55f))
                            .border(1.dp, cs.primary.copy(alpha = 0.3f), RoundedCornerShape(14.dp)).padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(value.label + "  " + value.value, color = cs.primary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            Text(tr(if (outcome is QueryRun.Read) S.local_query_checked else S.local_query_last_checked,
                                queryWhenText(ctx, value.checkedAt),
                                tr(if (value.source == "ocr") S.local_query_source_ocr else S.local_query_source_tree)),
                                color = cs.onSurfaceVariantSummary, fontSize = 11.5.sp)
                        }
                    }
                    val active = launch
                    val fail = outcome as? QueryRun.Halt
                    if (fail != null && active == null) {
                        Text(queryHaltReason(fail.code), color = Palette.stopped, fontSize = 12.5.sp)
                        if (fail.step != null || fail.dispatched > 0)
                            Text(tr(S.local_query_halt_at, (fail.step ?: (cur.taps.size - 1)) + 1, fail.dispatched), color = cs.onSurfaceVariantSummary, fontSize = 11.5.sp)
                        if (fail.canRepair && fail.step != null && repair == null && !editing && itemFacts?.signerChanged != true) {
                            GlassPill(tr(S.local_query_repair_step, fail.step + 1), primary = false) {
                                val n = fail.step; val e = Control.epoch
                                updateQuery({ previewQueryRepair(ctx, item, n, generation, e) }) { repair = LiveQueryFix(item, n, e, it) }
                            }
                        }
                    }
                    repair?.let { fix ->
                        val old = fix.item.current.taps[fix.step]
                        var mark by remember(fix) { mutableStateOf(old.marker.takeIf { it in fix.choices.markers } ?: fix.choices.markers.singleOrNull()) }
                        var next by remember(fix) { mutableStateOf(old.target.takeIf { it in fix.choices.targets }) }
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(cs.surfaceContainerHigh)
                            .border(1.dp, cs.dividerLine, RoundedCornerShape(14.dp)).padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(tr(S.local_query_fix_hint, old.target), color = cs.onSurface, fontSize = 12.5.sp)
                            Text(tr(S.local_query_marker), color = cs.onSurfaceVariantSummary, fontSize = 11.5.sp)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                fix.choices.markers.forEach { m -> GlassPill(m, primary = mark == m) { mark = m } }
                            }
                            Text(tr(S.local_query_target), color = cs.onSurfaceVariantSummary, fontSize = 11.5.sp)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                fix.choices.targets.forEach { t -> GlassPill(t, primary = next == t) { next = t } }
                            }
                            val revised = mark?.let { p -> next?.let { t -> old.copy(marker = p, target = t) } }
                            val valid = revised != null && runCatching { LocalQueries.repairPlan(item, fix.step, revised) }.isSuccess
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                GlassPill(tr(S.local_query_save_revision), primary = valid && !editing, modifier = Modifier.weight(1f)) {
                                    if (!valid || editing) return@GlassPill
                                    val step = revised
                                    updateQuery({ saveQueryRepair(ctx, fix.item, fix.step, step, generation, fix.epoch) }) {
                                        repair = null; outcomes.remove(key); readings.remove(key); load++; problem = tr(S.local_query_repaired, it.active)
                                    }
                                }
                                GlassPill(tr(S.automation_cancel), primary = false) { repair = null }
                            }
                        }
                    }
                    if (active == null && repair == null && !editing && itemFacts?.signerChanged != true) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val runLabel = if (cur.taps.isEmpty()) tr(S.local_query_run) else tr(S.local_query_run_steps, cur.taps.size)
                            GlassPill(runLabel, primary = isResumed, modifier = Modifier.weight(1f)) {
                                if (!isResumed || launch != null || privateBusy) return@GlassPill
                                problem = null; outcomes.remove(key)
                                launch = LiveQueryRun(item, option, Control.epoch)
                            }
                        }
                    }
                }
            }
        }
    }
}

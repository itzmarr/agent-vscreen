package com.kilon.agentvscreen.host

import android.app.ActivityManager
import android.content.Context
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.tr
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Single source of truth for Issue #145 (`excludeFromRecents`) and every close / dismiss entry point:
 * - Recents task swipe ([RecentsClose])
 * - Notification close button ([NotificationClose])
 * - Floating window `×` ([OverlayClose])
 * - Fullscreen screen `×` ([FullscreenClose])
 *
 * Every entry point resolves cleanly against the active [ServiceControl.State] (`ON`, `HIDDEN`, `BLOCKED`)
 * and dispatches one of five well-defined lifecycle verbs ([EffectiveAction]) so On-Demand mode never gets
 * bricked into `BLOCKED`, booked windows ([Wake]) stay armed unless the user explicitly chose [SHUTDOWN],
 * and closing the floating window ends the run cleanly instead of silently hiding AI in the background unless
 * the user asked for [HIDE_WINDOW].
 */
object CloseBehavior {
    /** Concrete lifecycle verb executed after resolving an entry point + current service mode. */
    enum class EffectiveAction {
        /** Leave background service and active screen untouched (Recents swipe only removes UI card). */
        KEEP_RUNNING,
        /** Hide only the floating preview while the AI keeps working in the background. */
        HIDE_WINDOW,
        /** Stop and release the current screen/run; in On-Demand mode also sleep immediately while keeping Gate & Wake alarms alive. */
        END_RUN,
        /** Stop current run and switch mode to On-Demand standby (clears persistent notification, keeps Gate & Wake alarms alive). */
        SLEEP_ON_DEMAND,
        /** Turn everything off (`BLOCKED`): stops service, Gate, Tailscale/public access, watches, and booked alarms until manually turned on. */
        SHUTDOWN,
    }

    enum class RecentsClose(val key: String) {
        /** Always-On -> KEEP_RUNNING; On-Demand -> END_RUN (stop current run & sleep while keeping wake/bookings). */
        AUTO("auto"),
        KEEP_RUNNING("keep"),
        END_RUN("end_run"),
        SHUTDOWN("shutdown");

        companion object {
            fun of(raw: String?): RecentsClose = entries.firstOrNull { it.key == raw } ?: AUTO
        }
    }

    enum class NotificationClose(val key: String) {
        /** On-Demand -> END_RUN; Always-On -> SLEEP_ON_DEMAND (clears notification without bricking wake/bookings). */
        AUTO("auto"),
        END_RUN("end_run"),
        SLEEP_ON_DEMAND("sleep"),
        SHUTDOWN("shutdown");

        companion object {
            fun of(raw: String?): NotificationClose = entries.firstOrNull { it.key == raw } ?: AUTO
        }
    }

    enum class OverlayClose(val key: String) {
        /** Default: stop current screen/run (and sleep immediately in On-Demand) without silently hiding or revoking permissions. */
        END_RUN("end_run"),
        /** Legacy tray-like behavior: hide preview while AI keeps working; closes screen when idle/manual. */
        HIDE_WINDOW("hide"),
        SHUTDOWN("shutdown");

        companion object {
            fun of(raw: String?): OverlayClose = entries.firstOrNull { it.key == raw } ?: END_RUN
        }
    }

    enum class FullscreenClose(val key: String) {
        /** Default: close the virtual screen and (in On-Demand mode) sleep immediately while preserving wake/bookings. */
        END_RUN("end_run"),
        /** Close only the virtual screen and wait for normal idle sleep. */
        RELEASE_ONLY("release_only"),
        SHUTDOWN("shutdown");

        companion object {
            fun of(raw: String?): FullscreenClose = entries.firstOrNull { it.key == raw } ?: END_RUN
        }
    }

    data class Snapshot(
        val excludeFromRecents: Boolean = false,
        val recents: RecentsClose = RecentsClose.AUTO,
        val notification: NotificationClose = NotificationClose.AUTO,
        val overlay: OverlayClose = OverlayClose.END_RUN,
        val fullscreen: FullscreenClose = FullscreenClose.END_RUN,
    )

    private const val PREF_FILE = "agent_vscreen"
    private const val K_EXCLUDE_RECENTS = "exclude_from_recents"
    private const val K_RECENTS = "close_recents"
    private const val K_NOTIFICATION = "close_notification"
    private const val K_OVERLAY = "close_overlay"
    private const val K_FULLSCREEN = "close_fullscreen"

    private val _snapshot = MutableStateFlow(Snapshot())
    val snapshot: StateFlow<Snapshot> = _snapshot.asStateFlow()

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)

    fun load(ctx: Context): Snapshot {
        val p = prefs(ctx)
        val snap = Snapshot(
            excludeFromRecents = p.getBoolean(K_EXCLUDE_RECENTS, false),
            recents = RecentsClose.of(p.getString(K_RECENTS, null)),
            notification = NotificationClose.of(p.getString(K_NOTIFICATION, null)),
            overlay = OverlayClose.of(p.getString(K_OVERLAY, null)),
            fullscreen = FullscreenClose.of(p.getString(K_FULLSCREEN, null)),
        )
        _snapshot.value = snap
        return snap
    }

    fun excludeFromRecents(ctx: Context): Boolean = load(ctx).excludeFromRecents

    fun setExcludeFromRecents(ctx: Context, exclude: Boolean) {
        prefs(ctx).edit().putBoolean(K_EXCLUDE_RECENTS, exclude).apply()
        load(ctx)
        applyExcludeFromRecents(ctx, exclude)
    }

    fun setRecentsClose(ctx: Context, v: RecentsClose) {
        prefs(ctx).edit().putString(K_RECENTS, v.key).apply()
        load(ctx)
    }

    fun setNotificationClose(ctx: Context, v: NotificationClose) {
        prefs(ctx).edit().putString(K_NOTIFICATION, v.key).apply()
        load(ctx)
        HostService.refreshNotification(ctx)
    }

    fun setOverlayClose(ctx: Context, v: OverlayClose) {
        prefs(ctx).edit().putString(K_OVERLAY, v.key).apply()
        load(ctx)
    }

    fun setFullscreenClose(ctx: Context, v: FullscreenClose) {
        prefs(ctx).edit().putString(K_FULLSCREEN, v.key).apply()
        load(ctx)
    }

    /** Apply Issue #145 `excludeFromRecents` dynamically to every active app task without killing the service. */
    fun applyExcludeFromRecents(ctx: Context, exclude: Boolean = excludeFromRecents(ctx)) {
        runCatching {
            ctx.getSystemService(ActivityManager::class.java)?.appTasks?.forEach { task ->
                runCatching { task.setExcludeFromRecents(exclude) }
            }
        }
    }

    // ── Pure resolution (mode × policy -> concrete verb) ──

    fun resolveRecents(mode: ServiceControl.State, pref: RecentsClose): EffectiveAction = when (pref) {
        RecentsClose.AUTO -> when (mode) {
            ServiceControl.State.ON -> EffectiveAction.KEEP_RUNNING
            ServiceControl.State.HIDDEN -> EffectiveAction.END_RUN
            ServiceControl.State.BLOCKED -> EffectiveAction.SHUTDOWN
        }
        RecentsClose.KEEP_RUNNING -> EffectiveAction.KEEP_RUNNING
        RecentsClose.END_RUN -> EffectiveAction.END_RUN
        RecentsClose.SHUTDOWN -> EffectiveAction.SHUTDOWN
    }

    fun resolveNotification(mode: ServiceControl.State, pref: NotificationClose): EffectiveAction = when (pref) {
        NotificationClose.AUTO -> when (mode) {
            ServiceControl.State.HIDDEN -> EffectiveAction.END_RUN
            ServiceControl.State.ON -> EffectiveAction.SLEEP_ON_DEMAND
            ServiceControl.State.BLOCKED -> EffectiveAction.SHUTDOWN
        }
        NotificationClose.END_RUN -> EffectiveAction.END_RUN
        NotificationClose.SLEEP_ON_DEMAND -> EffectiveAction.SLEEP_ON_DEMAND
        NotificationClose.SHUTDOWN -> EffectiveAction.SHUTDOWN
    }

    fun resolveOverlay(pref: OverlayClose): EffectiveAction = when (pref) {
        OverlayClose.END_RUN -> EffectiveAction.END_RUN
        OverlayClose.HIDE_WINDOW -> EffectiveAction.HIDE_WINDOW
        OverlayClose.SHUTDOWN -> EffectiveAction.SHUTDOWN
    }

    fun resolveFullscreen(pref: FullscreenClose): EffectiveAction = when (pref) {
        FullscreenClose.END_RUN -> EffectiveAction.END_RUN
        FullscreenClose.RELEASE_ONLY -> EffectiveAction.KEEP_RUNNING
        FullscreenClose.SHUTDOWN -> EffectiveAction.SHUTDOWN
    }

    // ── Unified executors ──

    fun onRecentsSwiped(ctx: Context) {
        val app = ctx.applicationContext
        val mode = ServiceControl.now(app)
        val snap = load(app)
        val action = resolveRecents(mode, snap.recents)
        AppLogger.info("CloseBehavior", "recents swiped (mode=$mode, pref=${snap.recents} -> $action)")
        when (action) {
            EffectiveAction.KEEP_RUNNING, EffectiveAction.HIDE_WINDOW -> Unit
            EffectiveAction.END_RUN -> ServiceControl.endRun(app, "recents swipe")
            EffectiveAction.SLEEP_ON_DEMAND -> ServiceControl.hide(app, "recents swipe")
            EffectiveAction.SHUTDOWN -> ServiceControl.block(app, "recents swipe")
        }
    }

    fun onNotificationClose(ctx: Context) {
        val app = ctx.applicationContext
        val mode = ServiceControl.now(app)
        val snap = load(app)
        val action = resolveNotification(mode, snap.notification)
        AppLogger.info("CloseBehavior", "notification close (mode=$mode, pref=${snap.notification} -> $action)")
        when (action) {
            EffectiveAction.END_RUN -> ServiceControl.endRun(app, "notification")
            EffectiveAction.SLEEP_ON_DEMAND -> ServiceControl.hide(app, "notification")
            EffectiveAction.SHUTDOWN -> ServiceControl.block(app, "notification")
            EffectiveAction.KEEP_RUNNING, EffectiveAction.HIDE_WINDOW -> Unit
        }
    }

    /** Execute floating-window `×` tap and return a short localized Toast message. */
    fun onOverlayClose(ctx: Context): String {
        val app = ctx.applicationContext
        val snap = load(app)
        val action = resolveOverlay(snap.overlay)
        AppLogger.info("CloseBehavior", "overlay close (mode=${ServiceControl.now(app)}, pref=${snap.overlay} -> $action)")
        return when (action) {
            EffectiveAction.HIDE_WINDOW -> BackgroundOperation.closeWindow()
            EffectiveAction.END_RUN -> {
                val sleeping = ServiceControl.now(app) == ServiceControl.State.HIDDEN
                ServiceControl.endRun(app, "overlay close")
                tr(if (sleeping) S.close_behavior_toast_ended_and_sleeping else S.close_behavior_toast_run_ended)
            }
            EffectiveAction.SHUTDOWN -> {
                ServiceControl.block(app, "overlay close")
                tr(S.close_behavior_toast_service_off)
            }
            EffectiveAction.SLEEP_ON_DEMAND -> {
                ServiceControl.hide(app, "overlay close")
                tr(S.close_behavior_toast_ended_and_sleeping)
            }
            EffectiveAction.KEEP_RUNNING -> tr(S.background_operation_screen_closed)
        }
    }

    /** Execute fullscreen top-right `×` tap for [session]. */
    fun onFullscreenClose(ctx: Context, session: String) {
        val app = ctx.applicationContext
        val snap = load(app)
        val action = resolveFullscreen(snap.fullscreen)
        AppLogger.info("CloseBehavior", "fullscreen close (mode=${ServiceControl.now(app)}, pref=${snap.fullscreen} -> $action)")
        when (action) {
            EffectiveAction.END_RUN -> ServiceControl.endRun(app, "fullscreen close")
            EffectiveAction.SHUTDOWN -> ServiceControl.block(app, "fullscreen close")
            EffectiveAction.SLEEP_ON_DEMAND -> ServiceControl.hide(app, "fullscreen close")
            EffectiveAction.KEEP_RUNNING, EffectiveAction.HIDE_WINDOW -> BackgroundOperation.userRelease(session)
        }
    }

    /** Localized label for the notification's close action button, matching what tapping it will actually do. */
    fun notificationActionLabel(ctx: Context, remoteBuiltin: Boolean): String {
        val mode = ServiceControl.now(ctx)
        val action = resolveNotification(mode, load(ctx).notification)
        return when (action) {
            EffectiveAction.END_RUN -> tr(S.close_behavior_note_btn_end_run)
            EffectiveAction.SLEEP_ON_DEMAND -> if (remoteBuiltin) tr(S.close_behavior_note_btn_sleep_remote) else tr(S.close_behavior_note_btn_sleep)
            EffectiveAction.SHUTDOWN -> if (remoteBuiltin) tr(S.host_service_off_remote_goes_offline) else tr(S.overview_off)
            EffectiveAction.KEEP_RUNNING, EffectiveAction.HIDE_WINDOW -> tr(S.overview_off)
        }
    }

    fun verbLabel(a: EffectiveAction): String = when (a) {
        EffectiveAction.KEEP_RUNNING -> tr(S.close_behavior_verb_keep_running)
        EffectiveAction.HIDE_WINDOW -> tr(S.close_behavior_verb_hide_window)
        EffectiveAction.END_RUN -> tr(S.close_behavior_verb_end_run)
        EffectiveAction.SLEEP_ON_DEMAND -> tr(S.close_behavior_verb_sleep_on_demand)
        EffectiveAction.SHUTDOWN -> tr(S.close_behavior_verb_shutdown)
    }
}

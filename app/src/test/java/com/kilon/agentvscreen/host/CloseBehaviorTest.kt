package com.kilon.agentvscreen.host

import android.content.Intent
import com.kilon.agentvscreen.host.CloseBehavior.EffectiveAction
import com.kilon.agentvscreen.host.CloseBehavior.FullscreenClose
import com.kilon.agentvscreen.host.CloseBehavior.NotificationClose
import com.kilon.agentvscreen.host.CloseBehavior.OverlayClose
import com.kilon.agentvscreen.host.CloseBehavior.RecentsClose
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CloseBehaviorTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun setUp() {
        AppLogger.init(app)
        Prefs.setBlocked(app, false)
        Prefs.setServiceOn(app, true)
        CloseBehavior.setExcludeFromRecents(app, false)
        CloseBehavior.setRecentsClose(app, RecentsClose.AUTO)
        CloseBehavior.setNotificationClose(app, NotificationClose.AUTO)
        CloseBehavior.setOverlayClose(app, OverlayClose.END_RUN)
        CloseBehavior.setFullscreenClose(app, FullscreenClose.END_RUN)
    }

    @Test fun issue145ExcludeFromRecentsPersistsCleanly() {
        assertFalse(CloseBehavior.excludeFromRecents(app))
        CloseBehavior.setExcludeFromRecents(app, true)
        assertTrue(CloseBehavior.excludeFromRecents(app))
        assertTrue(CloseBehavior.snapshot.value.excludeFromRecents)
        CloseBehavior.setExcludeFromRecents(app, false)
        assertFalse(CloseBehavior.excludeFromRecents(app))
    }

    @Test fun modeAwareDefaultsMatchUserExpectationsAcrossAllEntryPoints() {
        // On-Demand (HIDDEN): recents swipe, notification close, overlay ×, fullscreen × ALL end the current run
        // cleanly and sleep without bricking the app into BLOCKED.
        assertEquals(EffectiveAction.END_RUN, CloseBehavior.resolveRecents(ServiceControl.State.HIDDEN, RecentsClose.AUTO))
        assertEquals(EffectiveAction.END_RUN, CloseBehavior.resolveNotification(ServiceControl.State.HIDDEN, NotificationClose.AUTO))
        assertEquals(EffectiveAction.END_RUN, CloseBehavior.resolveOverlay(OverlayClose.END_RUN))
        assertEquals(EffectiveAction.END_RUN, CloseBehavior.resolveFullscreen(FullscreenClose.END_RUN))

        // Always-On (ON): recents swipe keeps running (anti-accidental swipe), notification close sleeps on demand
        // (clears persistent notification while preserving wake & bookings!), overlay × ends current run.
        assertEquals(EffectiveAction.KEEP_RUNNING, CloseBehavior.resolveRecents(ServiceControl.State.ON, RecentsClose.AUTO))
        assertEquals(EffectiveAction.SLEEP_ON_DEMAND, CloseBehavior.resolveNotification(ServiceControl.State.ON, NotificationClose.AUTO))
    }

    @Test fun onDemandCloseActionsPreserveWakeAndNeverBrickIntoBlocked() {
        Prefs.setServiceOn(app, false)
        Prefs.setBlocked(app, false)
        assertEquals(ServiceControl.State.HIDDEN, ServiceControl.now(app))

        // Recents swipe in On-Demand -> stays HIDDEN and wakeable!
        CloseBehavior.onRecentsSwiped(app)
        assertEquals(ServiceControl.State.HIDDEN, ServiceControl.now(app))
        assertFalse(Prefs.blocked(app))
        assertTrue(ServiceControl.wake(app, "after recents swipe"))

        // Notification ACTION_STOP via NoteActions in On-Demand -> stays HIDDEN and wakeable!
        NoteActions().onReceive(app, Intent(app, NoteActions::class.java).setAction(HostService.ACTION_STOP))
        assertEquals(ServiceControl.State.HIDDEN, ServiceControl.now(app))
        assertFalse(Prefs.blocked(app))
        assertTrue(ServiceControl.wake(app, "after notification close"))

        // Overlay × in On-Demand -> stays HIDDEN and wakeable!
        val msg = CloseBehavior.onOverlayClose(app)
        assertTrue(msg.isNotBlank())
        assertEquals(ServiceControl.State.HIDDEN, ServiceControl.now(app))
        assertFalse(Prefs.blocked(app))
        assertTrue(ServiceControl.wake(app, "after overlay close"))
    }

    @Test fun alwaysOnNotificationDefaultSleepsToOnDemandAndExplicitShutdownBlocks() {
        Prefs.setServiceOn(app, true)
        Prefs.setBlocked(app, false)
        assertEquals(ServiceControl.State.ON, ServiceControl.now(app))

        // Always-On + default NotificationClose.AUTO -> SLEEP_ON_DEMAND (HIDDEN, still wakeable!).
        CloseBehavior.onNotificationClose(app)
        assertEquals(ServiceControl.State.HIDDEN, ServiceControl.now(app))
        assertFalse(Prefs.blocked(app))
        assertTrue(ServiceControl.wake(app, "after sleep on demand"))

        // Explicit SHUTDOWN -> transitions to BLOCKED and refuses wake.
        CloseBehavior.setNotificationClose(app, NotificationClose.SHUTDOWN)
        CloseBehavior.onNotificationClose(app)
        assertEquals(ServiceControl.State.BLOCKED, ServiceControl.now(app))
        assertTrue(Prefs.blocked(app))
        assertFalse(ServiceControl.wake(app, "blocked"))
    }
}

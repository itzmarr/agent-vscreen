package com.kilon.agentvscreen.ui

import android.graphics.Bitmap
import android.graphics.Rect
import com.kilon.agentvscreen.cmd.El
import com.kilon.agentvscreen.cmd.FieldCapture
import com.kilon.agentvscreen.cmd.FieldPage
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class FieldSelectionTest {
    private val cells = listOf(El(0, "72%", Rect(80, 60, 120, 80), true),
        El(0, "Battery", Rect(10, 60, 70, 80), true), El(0, "Settings", Rect(10, 0, 80, 20), true))
    private val frame = FieldCapture(Bitmap.createBitmap(140, 100, Bitmap.Config.ARGB_8888),
        FieldPage("app/.Main", cells, 1, 1), 1)

    private fun sending(): FieldMarkState = FieldMarkState().apply {
        reset(42)
        accept(checkNotNull(pending), frame, null) { fail("initial load cannot send") }
        cells.forEach { onBounds(it.box) }
        assertNotNull(match)
        requestRead(sendAfter = true)
    }

    @Test fun undoResetFindingOrAnotherAskInvalidatesInFlightSendAndLateFailure() {
        val changes = listOf<(FieldMarkState) -> Unit>({ it.undoPick() }, { it.clearPicks() },
            { it.find(true); it.find(false) }, { it.reset(43) }, { it.reset(42) })
        for (change in changes) {
            val state = sending()
            val old = checkNotNull(state.pending)
            change(state)
            val picks = state.picked
            val pending = state.pending
            assertTrue(state.selectionRevision > old.revision)
            state.accept(old, frame, old.earlier) { fail("obsolete send") }
            state.fail(old, IllegalStateException())
            assertNull(state.match)
            assertNull(state.problem)
            assertEquals(picks, state.picked)
            assertSame(pending, state.pending)
        }
    }

    @Test fun latestReadOnlyConfirmsOnceAndChangedValueNeedsAnotherTap() {
        val state = sending()
        val first = checkNotNull(state.pending)
        val changed = checkNotNull(first.earlier).copy(value = cells.first().copy(text = "73%"))
        state.accept(first, frame, changed) { fail("changed value") }
        assertEquals(changed, state.match)
        state.requestRead(sendAfter = true)
        val second = checkNotNull(state.pending)
        var calls = 0
        repeat(2) { state.accept(second, frame, changed) { calls++ } }
        assertEquals(1, calls)
    }

    @Test fun resultsAreBoundToTheQueryRevisionOptionAndScreen() {
        val key = QueryResultKey("q", 1, 0, 7)
        val readings = mapOf(key to "72%")
        for (other in listOf(key.copy(queryId = "other"), key.copy(serial = 2), key.copy(option = 1), key.copy(generation = 8)))
            assertNull(readings[other])
    }

    @Test fun noteHeadlineSplitsTitleAndPreviewCleanly() {
        assertEquals(
            "浇水补记④" to "西侧沿广场外路往南，过圆叶顶和方草顶屋",
            noteHeadline("浇水补记④：西侧沿广场外路往南，过圆叶顶和方草顶屋"),
        )
        assertEquals(
            "Quick guide" to "Line 2 body",
            noteHeadline("Quick guide\nLine 2 body"),
        )
        assertEquals(
            "纯长段落没有标题冒号时保持整段预览，不会在奇怪位置截断。" to null,
            noteHeadline("纯长段落没有标题冒号时保持整段预览，不会在奇怪位置截断。"),
        )
    }

    @Test fun stagedPickerValidationRejectsBadStep2AndStep3WithoutMisleadingStaleErrors() {
        val title = El(0, "设置", Rect(80, 100, 260, 160), true)
        val wlan = El(0, "WLAN", Rect(80, 300, 240, 350), true)
        val wlanVal = El(0, "已关闭", Rect(600, 300, 740, 350), true)
        val bt = El(0, "蓝牙", Rect(80, 460, 200, 510), true)
        val btVal = El(0, "已开启", Rect(600, 460, 740, 510), true)
        val mobile = El(0, "移动网络", Rect(80, 620, 260, 670), true)
        val cap = FieldCapture(
            Bitmap.createBitmap(800, 800, Bitmap.Config.ARGB_8888),
            FieldPage("settings/.Main", listOf(title, wlan, wlanVal, bt, btVal, mobile), 1, 1),
            1,
        )
        fun freshState() = FieldMarkState().apply {
            reset(1)
            accept(checkNotNull(pending), cap, null) { fail("initial load cannot send") }
        }

        // 1) Reversed horizontal pick (WLAN first, 已关闭 second) rejected IMMEDIATELY at step 2.
        val s1 = freshState()
        s1.onBounds(wlan.box)
        assertEquals(1, s1.picked.size)
        s1.onBounds(wlanVal.box)
        assertEquals("reversed horizontal pair must stay at step 1", 1, s1.picked.size)
        assertNotNull(s1.problem)

        // 2) Diagonal unrelated pair (已关闭 + 蓝牙) rejected IMMEDIATELY at step 2.
        val s2 = freshState()
        s2.onBounds(wlanVal.box)
        s2.onBounds(bt.box)
        assertEquals("diagonal pair must stay at step 1", 1, s2.picked.size)
        assertNotNull(s2.problem)

        // 3) Step 3 tapped BELOW label (移动网络) gives explicit positioning error (not STALE) and preserves steps 1-2.
        val s3 = freshState()
        s3.onBounds(wlanVal.box)
        s3.onBounds(wlan.box)
        assertEquals(2, s3.picked.size)
        s3.onBounds(mobile.box)
        assertEquals("invalid step 3 must keep steps 1-2 intact", 2, s3.picked.size)
        assertNotNull(s3.problem)
        assertFalse("frozen selection error must not blame page change", s3.problem!!.contains("过期"))
        // Now tapping valid title above immediately completes selection!
        s3.onBounds(title.box)
        assertEquals(3, s3.picked.size)
        assertNotNull(s3.match)
        assertEquals("已关闭", s3.match!!.value.text)
    }
}

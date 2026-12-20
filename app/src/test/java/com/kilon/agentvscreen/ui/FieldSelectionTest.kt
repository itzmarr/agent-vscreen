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
}

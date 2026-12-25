package kr.forgewar.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RosterScannerTest {
    @Test
    fun requiresGreenPixelsForOnlineMarker() {
        val scanner = RosterScanner.createForTests()
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.DKGRAY)
        val onlineLine = RosterScanner.RosterLine("온라인", 20, 20, 80, 44)
        val paint = Paint().apply { color = Color.rgb(20, 230, 30) }
        canvas.drawRect(20f, 20f, 80f, 44f, paint)
        assertTrue(scanner.greenMarkerMatches(bitmap, onlineLine))
        canvas.drawColor(Color.DKGRAY)
        assertFalse(scanner.greenMarkerMatches(bitmap, onlineLine))
        bitmap.recycle()
        scanner.close()
    }

    @Test
    fun confirmsRowsAcrossFramesAndRequiresManualOverlapForCompletion() {
        val scanner = RosterScanner.createForTests()
        scanner.start("Opponent Guild", "Our Guild")
        val width = 709
        val height = 1536
        val all = (0 until 50).map { "SyntheticMember%02d".format(it) }
        var progress = submit(scanner, frame(all.take(3), 0), width, height)
        assertEquals(RosterScanner.State.WAITING_FOR_CONFIRMATION, progress.state)
        progress = submit(scanner, frame(all.take(3), 0), width, height)
        assertEquals(0, progress.seen)
        progress = submit(scanner, frame(all.take(3), 0), width, height)
        assertEquals(3, progress.seen)
        assertEquals(1, progress.online)
        assertEquals(RosterScanner.State.CONTINUE_MANUAL_SCROLL, progress.state)

        for (start in 1 until 48) {
            val visible = all.subList(start - 1, minOf(start + 3, all.size))
            progress = submit(scanner, frame(visible, -1), width, height)
        }
        assertEquals(49, progress.seen)
        progress = submit(scanner, frame(all.takeLast(4), -1), width, height)
        assertEquals(50, progress.seen)
        assertEquals(RosterScanner.State.VERIFY_COMPLETE, progress.state)
        progress = submit(scanner, frame(all.takeLast(4), -1), width, height)
        assertEquals(50, progress.seen)
        assertEquals(RosterScanner.State.COMPLETE, progress.state)
        assertFalse(progress.message.contains("SyntheticMember"))
        scanner.close()
    }

    @Test
    fun rejectsWrongGuildAndViewportWithoutOverlap() {
        val scanner = RosterScanner.createForTests()
        scanner.start("Opponent Guild", "Our Guild")
        val wrong = frame(listOf("SyntheticMember01"), -1).map {
            if (it.text == "Opponent Guild") it.copy(text = "Our Guild") else it
        }
        var progress = submit(scanner, wrong, 709, 1536)
        assertEquals(RosterScanner.State.WAITING_FOR_OPPONENT, progress.state)
        assertEquals(0, progress.seen)

        val first = frame(listOf("SyntheticMember01", "SyntheticMember02", "SyntheticMember03"), -1)
        submit(scanner, first, 709, 1536)
        submit(scanner, first, 709, 1536)
        submit(scanner, first, 709, 1536)
        val jumped = frame(listOf("SyntheticMember20", "SyntheticMember21", "SyntheticMember22"), -1)
        progress = submit(scanner, jumped, 709, 1536)
        assertEquals(RosterScanner.State.RECHECK_OVERLAP, progress.state)
        assertEquals(3, progress.seen)
        scanner.close()
    }

    @Test
    fun currentMembershipIsNotCapacityAndCannotChangeMidSurvey() {
        val scanner = RosterScanner.createForTests()
        fun group(n: Int) = frame(listOf("Alpha", "Bravo", "Charlie"), 1).map {
            if (it.text.contains("50/50")) it.copy(text = "회원 $n/50") else it
        }
        scanner.start("Opponent Guild", "Our Guild")
        repeat(4) { submit(scanner,group(3),709,1536) }
        assertEquals(RosterScanner.State.COMPLETE,scanner.progress().state)
        assertEquals(3,scanner.progress().seen)
        assertEquals(1,scanner.progress().online)
        scanner.start("Opponent Guild", "Our Guild")
        repeat(4) { submit(scanner,group(4),709,1536) }
        assertFalse(scanner.progress().state==RosterScanner.State.COMPLETE)
        assertEquals(RosterScanner.State.RESTART_REQUIRED,submit(scanner,group(3),709,1536).state)
        scanner.stop()
        assertEquals(0,submit(scanner,group(3),709,1536).seen)
        scanner.close()
    }

    private fun submit(scanner: RosterScanner, lines: List<RosterScanner.RosterLine>, width: Int, height: Int) =
        scanner.ingestLines(lines, width, height) { line -> line.text == "온라인" }

    private fun frame(names: List<String>, onlineIndex: Int): List<RosterScanner.RosterLine> {
        val lines = mutableListOf(
            RosterScanner.RosterLine("Opponent Guild", 200, 305, 400, 330),
            RosterScanner.RosterLine("Members: 50/50", 200, 360, 400, 382)
        )
        for ((index, name) in names.withIndex()) {
            val top = 500 + index * 44
            lines.add(RosterScanner.RosterLine(name, 190, top, 400, top + 24))
            val statusTop = top + 26
            val status = if (index == onlineIndex) "온라인" else "8시간 전"
            lines.add(RosterScanner.RosterLine(status, 190, statusTop, 250, statusTop + 14))
        }
        return lines
    }
}

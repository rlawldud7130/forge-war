package kr.forgewar.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RosterScannerTest {
    private val own = "[KRE] ELITE KOR"
    private val header = listOf("yomp'd [YOMP]", "회원: 50/50")

    @Test fun countsEveryMemberOnceWhileScrolling() {
        val scanner = RosterScanner.createForTests()
        repeat(2) { scanner.header(header, own) }
        val end = 50 * 113 - 799 + 20
        var y = 0
        while (true) {
            val screen = list(minOf(y, end))
            val panel = RosterScanner.findPanel(screen)
            assertNotNull(panel)
            // Two frames confirm the last cards and one more confirms that the count is complete.
            repeat(if (y >= end) 3 else 2) { scanner.process(screen, panel!!, own) }
            screen.recycle()
            if (y >= end) break
            y += 170
        }
        assertEquals(RosterScanner.Progress(RosterScanner.State.COMPLETE, 50, 50, 10), scanner.progress())
        scanner.close()
    }

    /** The count under the guild name is tiny. A full list is shared even when it was never read. */
    @Test fun countsAFullGuildWithoutItsHeader() {
        val scanner = RosterScanner.createForTests()
        repeat(2) { scanner.header(listOf("yomp'd [YOMP]", "회원:"), own) }
        val card = { n: Int -> RosterScanner.Card(listOf(FloatArray(96 * 18) { if (it / 30 == n) 255f else 0f }), n < 21) }
        for (n in 0 until 49) repeat(2) { scanner.count(listOf(card(n))) }
        assertEquals(RosterScanner.State.READING, scanner.progress().state)
        // A 51st pattern is a card that changed while it was read. The count still ends at 50.
        for (n in 49 until 51) repeat(2) { scanner.count(listOf(card(n))) }
        assertEquals(RosterScanner.State.COMPLETE, scanner.progress().state)
        assertEquals(50, scanner.progress().total)
        assertEquals(50, scanner.progress().seen)
        scanner.reset()
        // Nothing but digits was read, so it could be our own list.
        repeat(2) { scanner.header(listOf("등급-S++", "총 전력: 26.6q", "회원: 50/50"), own, 50) }
        for (n in 0 until 50) repeat(2) { scanner.count(listOf(card(n))) }
        assertEquals(RosterScanner.State.READING, scanner.progress().state)
        repeat(2) { scanner.header(listOf("yomp'd [YOMP]", "회원: S0/S0"), own, 50) }
        repeat(2) { scanner.count(listOf(card(0))) }
        assertEquals(RosterScanner.State.COMPLETE, scanner.progress().state)
        scanner.close()
    }

    @Test fun skipsOurOwnListAndCoveredCards() {
        val scanner = RosterScanner.createForTests()
        // At the very top the seventh card touches the edge of the list, so it would count as cut.
        val screen = list(5)
        val panel = requireNotNull(RosterScanner.findPanel(screen))
        assertEquals(7, RosterScanner.readCards(screen, panel).size)
        assertEquals(6, RosterScanner.readCards(screen, panel, listOf(intArrayOf(300, 600, 500, 620))).size)
        scanner.header(listOf("[KRE] ELITE KOR", "회원: 49/50"), own)
        repeat(3) { scanner.process(screen, panel, own) }
        assertEquals(RosterScanner.State.OWN_GUILD, scanner.progress().state)
        assertEquals(0, scanner.progress().seen)
        screen.recycle()
        val other = Bitmap.createBitmap(709, 1536, Bitmap.Config.ARGB_8888)
        Canvas(other).drawColor(Color.WHITE)
        assertNull(RosterScanner.findPanel(other))
        other.recycle()
        scanner.close()
    }

    private fun list(scroll: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(709, 1536, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        fun box(l: Int, t: Int, r: Int, b: Int, color: Int) {
            paint.color = color
            canvas.drawRect(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat(), paint)
        }
        box(64, 419, 645, 1218, Color.rgb(253, 253, 253))
        for (i in 0 until 50) {
            val top = 419 + 20 + i * 113 - scroll
            box(90, top, 619, top + 100, Color.rgb(232, 232, 232))
            paint.color = Color.BLACK
            paint.textSize = 24f
            canvas.drawText("Member%02d".format(i), 191f, top + 34f, paint)
            canvas.drawText("${100 + i * 17}t", 226f, top + 62f, paint)
            paint.textSize = 16f
            paint.color = if (i % 5 == 0) Color.rgb(20, 190, 30) else Color.GRAY
            canvas.drawText(if (i % 5 == 0) "온라인" else "${i}분 전", 191f, top + 82f, paint)
        }
        box(0, 0, 709, 258, Color.rgb(33, 59, 71))
        box(64, 258, 645, 419, Color.rgb(67, 73, 94))
        box(64, 1218, 645, 1284, Color.rgb(69, 73, 89))
        box(0, 1284, 709, 1536, Color.rgb(16, 17, 24))
        return bitmap
    }
}

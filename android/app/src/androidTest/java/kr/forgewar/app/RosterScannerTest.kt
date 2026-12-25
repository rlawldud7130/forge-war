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
            repeat(2) { scanner.process(screen, panel!!, own) }
            screen.recycle()
            if (y >= end) break
            y += 170
        }
        assertEquals(RosterScanner.Progress(RosterScanner.State.COMPLETE, 50, 50, 10), scanner.progress())
        scanner.close()
    }

    @Test fun skipsOurOwnListAndCoveredCards() {
        val scanner = RosterScanner.createForTests()
        val screen = list(0)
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

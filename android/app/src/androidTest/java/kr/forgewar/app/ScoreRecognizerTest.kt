package kr.forgewar.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.json.JSONArray
import org.json.JSONObject
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScoreRecognizerTest {
    @Test
    fun recognizesSyntheticScoreAndRejectsBlankScreen() {
        val bitmap = syntheticWarFrame()
        val recognizer = ScoreRecognizer(JSONObject())
        assertEquals(null, recognizer.process(bitmap))
        val result = recognizer.process(bitmap)
        assertNotNull(result)
        assertEquals(46_353_673L, result!!.left)
        assertEquals(50_165_517L, result.right)
        assertTrue(result.screenDetected)
        assertTrue(result.changed)
        assertTrue(result.confidence >= 0.80f)
        assertEquals(2, recognizer.cacheDiagnostics().first)
        assertTrue(recognizer.cacheDiagnostics().second > 0)

        val unchanged = recognizer.process(bitmap)
        assertNotNull(unchanged)
        assertFalse(unchanged!!.changed)

        val wrongFrame = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        Canvas(wrongFrame).drawColor(Color.DKGRAY)
        recognizer.reset()
        assertEquals(null, recognizer.process(wrongFrame))
        bitmap.recycle()
        wrongFrame.recycle()
    }

    @Test
    fun recognizesDimmedOverlayScoresWithSampledEightAndNineTemplates() {
        val bitmap = syntheticDimmedFrame()
        val config = JSONObject()
            .put("left", JSONArray(listOf(0.194, 0.143, 0.235, 0.022)))
            .put("right", JSONArray(listOf(0.583, 0.143, 0.231, 0.022)))
            .put("confidence", 0.80)
            .put("stableFrames", 2)
            .put("threshold", 205)
            .put("invert", true)
            .put("markers", JSONArray().put(JSONObject().put("color","#FFFFFF").put("x",0).put("y",0)))
        val recognizer = ScoreRecognizer(config)
        assertEquals(null, recognizer.process(bitmap))
        val result = recognizer.process(bitmap)
        assertNotNull(result)
        assertEquals(59_047_496L, result!!.left)
        assertEquals(59_189_956L, result.right)
        assertTrue(result.confidence >= 0.80f)
        bitmap.recycle()
    }

    @Test fun acceptsScoresWithoutSurroundingsAndResetsAfterMissingSide() {
        val recognizer = ScoreRecognizer(JSONObject())
        val score = syntheticDimmedFrame()
        val incomplete = score.copy(Bitmap.Config.ARGB_8888, true)
        Canvas(incomplete).drawRect(400f, 190f, 709f, 280f, Paint().apply { color = Color.BLACK })
        assertEquals(null, recognizer.process(score))
        assertTrue(recognizer.confirmingDigits)
        repeat(3) { assertEquals(null, recognizer.process(incomplete)) }
        assertFalse(recognizer.confirmingDigits)
        assertEquals(null, recognizer.process(score))
        assertEquals(59_047_496L, recognizer.process(score)?.left)
        assertFalse(recognizer.confirmingDigits)
        score.recycle()
        incomplete.recycle()
    }

    private fun syntheticWarFrame(): Bitmap {
        val bitmap = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(111, 171, 205))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(213, 103, 102) }
        canvas.drawRect(540f, 0f, 1080f, 680f, paint)
        paint.color = Color.WHITE
        canvas.drawRect(594f, 164f, 608f, 177f, paint)
        drawScore(canvas, "46,353,673", 210, 335, 253, Color.WHITE, scale = 3)
        drawScore(canvas, "50,165,517", 630, 335, 249, Color.WHITE, scale = 3)
        return bitmap
    }

    private fun syntheticDimmedFrame(): Bitmap {
        val bitmap = Bitmap.createBitmap(709, 1536, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(40, 40, 40))
        drawScore(canvas, "59,047,496", 137, 219, 166, Color.rgb(90, 90, 90), scale = 2)
        drawScore(canvas, "59,189,956", 413, 219, 164, Color.rgb(90, 90, 90), scale = 2)
        return bitmap
    }

    private fun drawScore(canvas: Canvas, text: String, x: Int, y: Int, regionWidth: Int, inkColor: Int, scale: Int) {
        val patterns = listOf(
            "01110111101101111011110111111101110",
            "01111111110001100011000110001100011",
            "01110100010000100010001000100011111",
            "01110111110001101110000111101101110",
            "00110001100111011010111111111100010",
            "11111111101100011111000111001111110",
            "01110111101100011111110111111101110",
            "11111111110001100110001100111001100",
            "01110110110101001110110011101101110",
            "01110011111100111011011110000101110"
        )
        val digitWidth = scale * 5
        val digitHeight = scale * 7
        val gap = maxOf(2, scale)
        val commaWidth = maxOf(3, scale + 1)
        val commaHeight = maxOf(4, scale + 2)
        val totalWidth = text.sumOf { if (it == ',') commaWidth + gap else digitWidth + gap }
        var cursor = x + (regionWidth - totalWidth) / 2
        val paint = Paint().apply { color = inkColor; style = Paint.Style.FILL }
        for (char in text) {
            if (char == ',') {
                canvas.drawRect(cursor.toFloat(), (y + digitHeight - commaHeight).toFloat(),
                    (cursor + commaWidth).toFloat(), (y + digitHeight).toFloat(), paint)
                cursor += commaWidth + gap
            } else {
                val pattern = patterns[char - '0']
                for (row in 0 until 7) for (column in 0 until 5) {
                    if (pattern[row * 5 + column] == '1') {
                        val left = cursor + column * scale
                        val top = y + row * scale
                        canvas.drawRect(left.toFloat(), top.toFloat(), (left + scale).toFloat(),
                            (top + scale).toFloat(), paint)
                    }
                }
                cursor += digitWidth + gap
            }
        }
    }
}

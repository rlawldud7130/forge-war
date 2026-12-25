package kr.forgewar.app

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * On-device score-only recognizer. It reads two configurable normalized rectangles and
 * never persists or exports pixels. Recognition is deliberately conservative: both values
 * must parse, pass the confidence threshold, and remain stable for the configured frames.
 *
 * The bundled 5x7 templates are a bootstrap. Configure rectangles
 * against the actual game capture before relying on this recognizer in a live war.
 */
class ScoreRecognizer(private var config: JSONObject) {
    data class ScoreResult(
        val left: Long,
        val right: Long,
        val confidence: Float,
        val screenDetected: Boolean,
        val changed: Boolean,
        val processingMs: Long
    )

    private data class RectN(val x: Double, val y: Double, val w: Double, val h: Double)
    private data class DigitRead(val value: Long, val confidence: Float)
    private data class GlyphTemplate(val digit: Int, val bits: BooleanArray)
    private data class RegionCache(val rect: RectN, val signature: Long, val result: DigitRead)

    private var previousAccepted: Pair<Long, Long>? = null
    private var pending: Pair<Long, Long>? = null
    private var pendingCount = 0
    @Volatile var confirmingDigits = false
        private set

    private fun missingDigits(): ScoreResult? {
        pending = null
        pendingCount = 0
        confirmingDigits = false
        return null
    }
    private var leftCache: RegionCache? = null
    private var rightCache: RegionCache? = null
    private var regionCacheHits = 0
    private val glyphCache = LinkedHashMap<String, Pair<Int, Double>>(64, 0.75f, true)

    @Synchronized
    fun updateConfig(next: JSONObject) {
        config = JSONObject(next.toString())
        missingDigits()
        leftCache = null
        rightCache = null
        regionCacheHits = 0
    }

    @Synchronized
    fun reset() {
        previousAccepted = null
        missingDigits()
        leftCache = null
        rightCache = null
        regionCacheHits = 0
        glyphCache.clear()
    }

    @Synchronized
    fun process(bitmap: Bitmap): ScoreResult? {
        confirmingDigits = false
        val started = SystemClock.elapsedRealtime()
        if (bitmap.isRecycled || bitmap.width < 16 || bitmap.height < 16) return missingDigits()
        val leftRect = readRect(config.optJSONArray("left"), RectN(0.194, 0.143, 0.235, 0.022))
        val rightRect = readRect(config.optJSONArray("right"), RectN(0.583, 0.143, 0.231, 0.022))

        // The bar moves on phones with another aspect ratio. Follow it when it is visible.
        val band = scoreBand(bitmap)
        val left = readCached(bitmap, band?.let { leftRect.copy(y = it.first, h = it.second) } ?: leftRect, leftCache)
        leftCache = left
        val right = readCached(bitmap, band?.let { rightRect.copy(y = it.first, h = it.second) } ?: rightRect, rightCache)
        rightCache = right
        if (left == null || right == null) return missingDigits()
        val confidence = min(left.result.confidence, right.result.confidence)
        if (confidence < config.optDouble("confidence", 0.80).toFloat()) return missingDigits()

        val candidate = left.result.value to right.result.value
        val stableFrames = config.optInt("stableFrames", 2).coerceIn(1, 10)
        if (candidate == pending) pendingCount++ else {
            pending = candidate
            pendingCount = 1
        }
        val maxJump = config.optLong("maxJump", 50_000L).coerceAtLeast(0L)
        val previous = previousAccepted
        val jumpNeedsExtraCheck = previous != null && maxJump > 0L &&
            (abs(candidate.first - previous.first) > maxJump || abs(candidate.second - previous.second) > maxJump)
        val requiredFrames = (stableFrames + if (jumpNeedsExtraCheck) 2 else 0).coerceAtMost(10)
        if (pendingCount < requiredFrames) {
            confirmingDigits = true
            return null
        }

        val changed = candidate != previousAccepted
        previousAccepted = candidate
        return ScoreResult(
            left = candidate.first,
            right = candidate.second,
            confidence = confidence.coerceIn(0f, 1f),
            screenDetected = true,
            changed = changed,
            processingMs = (SystemClock.elapsedRealtime() - started).coerceAtLeast(0L)
        )
    }

    private fun readRect(a: JSONArray?, fallback: RectN): RectN {
        if (a == null || a.length() != 4) return fallback
        val x = a.optDouble(0, fallback.x).coerceIn(0.0, 1.0)
        val y = a.optDouble(1, fallback.y).coerceIn(0.0, 1.0)
        val w = a.optDouble(2, fallback.w).coerceIn(0.02, 1.0)
        val h = a.optDouble(3, fallback.h).coerceIn(0.02, 1.0)
        return RectN(x, y, min(w, 1.0 - x), min(h, 1.0 - y))
    }

    /** Blue and red bar rows beside the digits, dimmed or not. Returns normalized top and height. */
    private fun scoreBand(bitmap: Bitmap): Pair<Double, Double>? {
        val w = bitmap.width
        val h = bitmap.height
        val leftX = (w * .182).toInt()
        val rightX = (w * .825).toInt()
        val wanted = (w * .045).toInt()..(w * .085).toInt()
        var start = -1
        for (y in (h * .04).toInt()..(h * .40).toInt()) {
            val a = bitmap.getPixel(leftX, y)
            val b = bitmap.getPixel(rightX, y)
            val bar = Color.blue(a) >= 45 && Color.red(a) * 3 <= Color.blue(a) &&
                Color.red(b) >= 55 && Color.green(b) * 100 <= Color.red(b) * 36
            if (bar && start < 0) start = y
            if (!bar && start >= 0) {
                val size = y - start
                if (size in wanted) return (start + size * .08) / h to size * .84 / h
                start = -1
            }
        }
        return null
    }

    /** An exact ROI fingerprint avoids repeating segmentation on unchanged score pixels. */
    private fun readCached(bitmap: Bitmap, rect: RectN, cache: RegionCache?): RegionCache? {
        val signature = regionSignature(bitmap, rect)
        if (cache != null && cache.rect == rect && cache.signature == signature) {
            regionCacheHits++
            return cache
        }
        val result = readNumber(bitmap, rect) ?: return null
        return RegionCache(rect, signature, result)
    }

    private fun regionSignature(bitmap: Bitmap, rect: RectN): Long {
        val x0 = (rect.x * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
        val y0 = (rect.y * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
        val x1 = max(x0 + 1, ((rect.x + rect.w) * bitmap.width).toInt()).coerceAtMost(bitmap.width)
        val y1 = max(y0 + 1, ((rect.y + rect.h) * bitmap.height).toInt()).coerceAtMost(bitmap.height)
        var hash = -0x340d631b7bdddcdbL
        for (y in y0 until y1) for (x in x0 until x1) {
            val color = bitmap.getPixel(x, y)
            hash = (hash xor color.toLong()) * 0x100000001b3L
        }
        return hash
    }

    private fun readNumber(bitmap: Bitmap, rect: RectN): DigitRead? {
        val x0 = (rect.x * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
        val y0 = (rect.y * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
        val x1 = max(x0 + 1, ((rect.x + rect.w) * bitmap.width).toInt()).coerceAtMost(bitmap.width)
        val y1 = max(y0 + 1, ((rect.y + rect.h) * bitmap.height).toInt()).coerceAtMost(bitmap.height)
        val w = x1 - x0
        val h = y1 - y0
        if (w < 8 || h < 8) return null

        val gray = IntArray(w * h)
        val histogram = IntArray(256)

        for (y in 0 until h) for (x in 0 until w) {
            val c = bitmap.getPixel(x0 + x, y0 + y)
            val g = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
            gray[y * w + x] = g
            histogram[g]++

        }
        // A roster or another popup can dim the entire game. Sample only these digits.
        val invert = config.optBoolean("invert", true)
        val limit = config.optInt("threshold", 205).takeIf { it in 1..254 }
        var bright = 255
        var remaining = max(1, gray.size * 3 / 100)
        while (bright > 0 && remaining > histogram[bright]) remaining -= histogram[bright--]
        val threshold = when {
            !invert -> limit ?: otsu(histogram, gray.size) + 1
            bright < 12 -> return null
            else -> min(limit ?: 255, (bright * 88 + 50) / 100)
        }
        val active = BooleanArray(gray.size) { i -> if (invert) gray[i] >= threshold else gray[i] < threshold }

        // Remove isolated noise with a 3-of-4 local support check, preserving narrow strokes.
        val cleaned = BooleanArray(active.size)
        for (y in 0 until h) for (x in 0 until w) {
            val idx = y * w + x
            if (!active[idx]) continue
            var neighbors = 0
            for (dy in -1..1) for (dx in -1..1) {
                if (dx == 0 && dy == 0) continue
                val xx = x + dx
                val yy = y + dy
                if (xx in 0 until w && yy in 0 until h && active[yy * w + xx]) neighbors++
            }
            cleaned[idx] = neighbors >= 2
        }

        val activeColumns = BooleanArray(w)
        val minColumnPixels = max(1, h / 40)
        for (x in 0 until w) {
            var count = 0
            for (y in 0 until h) if (cleaned[y * w + x]) count++
            activeColumns[x] = count >= minColumnPixels
        }

        val spans = ArrayList<IntRange>()
        var x = 0
        while (x < w) {
            while (x < w && !activeColumns[x]) x++
            if (x >= w) break
            val start = x
            while (x < w && activeColumns[x]) x++
            spans.add(start until x)
        }
        if (spans.isEmpty() || spans.size > 16) return null
        // The score font outlines comma separators as short marks. Keep digit-height components.
        val componentHeights = spans.mapNotNull { span ->
            var top = h
            var bottom = -1
            for (gx in span) for (gy in 0 until h) if (cleaned[gy * w + gx]) {
                top = min(top, gy)
                bottom = max(bottom, gy)
            }
            if (bottom >= top) bottom - top + 1 else null
        }
        if (componentHeights.isEmpty()) return null
        val fullHeight = componentHeights.sorted()[componentHeights.size / 2]
        val digitSpans = spans.filter { span ->
            var top = h
            var bottom = -1
            for (gx in span) for (gy in 0 until h) if (cleaned[gy * w + gx]) {
                top = min(top, gy)
                bottom = max(bottom, gy)
            }
            bottom - top + 1 >= fullHeight * 0.60
        }
        if (digitSpans.isEmpty() || digitSpans.size > 10) return null

        val values = StringBuilder()
        var confidenceSum = 0.0
        for (span in digitSpans) {
            var top = h
            var bottom = -1
            for (gx in span) for (gy in 0 until h) if (cleaned[gy * w + gx]) {
                top = min(top, gy)
                bottom = max(bottom, gy)
            }
            if (bottom < top) return null
            val shape = matchShape(gray, w, span, top, bottom)
            if (shape != null) {
                values.append(('0'.code + shape.first).toChar())
                confidenceSum += shape.second
                continue
            }
            val glyph = BooleanArray(35)
            for (gy in 0 until 7) for (gx in 0 until 5) {
                val sx0 = span.first + (gx * span.count() / 5)
                val sx1 = span.first + max(gx + 1, ((gx + 1) * span.count() / 5))
                val sy0 = top + gy * (bottom - top + 1) / 7
                val sy1 = top + max(gy + 1, (gy + 1) * (bottom - top + 1) / 7)
                var count = 0
                var total = 0
                for (sy in sy0 until min(bottom + 1, max(sy0 + 1, sy1))) {
                    for (sx in sx0 until min(span.last + 1, max(sx0 + 1, sx1))) {
                        total++
                        if (cleaned[sy * w + sx]) count++
                    }
                }
                glyph[gy * 5 + gx] = total > 0 && count * 2 >= total
            }
            // Small 6s, 8s and 9s can collapse to similar 5x7 grids. Check enclosed
            // counters in the original pixels before accepting a one-loop digit.
            val guess = matchDigit(glyph) ?: return null
            val match = if ((guess.first == 6 || guess.first == 9 || guess.first == 0) &&
                twoLoops(cleaned, w, span, top, bottom)) 8 to guess.second else guess
            if (match.second < 0.82) return null
            values.append(('0'.code + match.first).toChar())
            confidenceSum += match.second
        }
        val parsed = values.toString().toLongOrNull() ?: return null
        if (parsed > 9_999_999_999L) return null
        return DigitRead(parsed, (confidenceSum / digitSpans.size).toFloat())
    }

    /** Compares brightness with the game font. Unknown shapes continue to the coarse templates. */
    private fun matchShape(gray: IntArray, stride: Int, span: IntRange, top: Int, bottom: Int): Pair<Int, Double>? {
        val width = span.last - span.first + 1
        val height = bottom - top + 1
        val cells = DoubleArray(SHAPE_W * SHAPE_H)
        for (cy in 0 until SHAPE_H) for (cx in 0 until SHAPE_W) {
            // Exact area averages keep small phones and large phones comparable.
            val x0 = cx * width.toDouble() / SHAPE_W; val x1 = (cx + 1) * width.toDouble() / SHAPE_W
            val y0 = cy * height.toDouble() / SHAPE_H; val y1 = (cy + 1) * height.toDouble() / SHAPE_H
            var sum = 0.0
            for (y in y0.toInt()..min(height - 1, y1.toInt())) for (x in x0.toInt()..min(width - 1, x1.toInt())) {
                val area = (min(x1, x + 1.0) - max(x0, x.toDouble())) * (min(y1, y + 1.0) - max(y0, y.toDouble()))
                if (area > 0) sum += area * gray[(top + y) * stride + span.first + x]
            }
            cells[cy * SHAPE_W + cx] = sum / ((x1 - x0) * (y1 - y0))
        }
        if (!normalize(cells)) return null
        var best = -1; var first = -1.0; var second = -1.0
        for ((digit, shape) in shapes.withIndex()) {
            var c = 0.0
            for (i in cells.indices) c += cells[i] * shape[i]
            if (c > first) { second = first; first = c; best = digit } else if (c > second) second = c
        }
        return if (first >= .84 && first - second >= .035) best to min(.99, .45 + first * .55) else null
    }

    private fun twoLoops(mask: BooleanArray, stride: Int, span: IntRange, top: Int, bottom: Int): Boolean {
        val width = span.last - span.first + 1
        val height = bottom - top + 1
        val seen = BooleanArray(width * height)
        val queue = IntArray(seen.size)
        val minArea = max(2, seen.size / 45)
        var upper = false
        var lower = false
        for (start in seen.indices) {
            var head = 0
            var tail = 0
            var edge = false
            var sumY = 0
            fun visit(i: Int) {
                if (seen[i]) return
                seen[i] = true
                if (!mask[(top + i / width) * stride + span.first + i % width]) queue[tail++] = i
            }
            visit(start)
            while (head < tail) {
                val i = queue[head++]
                val x = i % width
                val y = i / width
                sumY += y
                if (x == 0 || y == 0 || x == width-1 || y == height-1) edge = true
                if (x > 0) visit(i-1)
                if (x+1 < width) visit(i+1)
                if (y > 0) visit(i-width)
                if (y+1 < height) visit(i+width)
            }
            if (!edge && tail >= minArea) {
                if (sumY*2 < tail*height) upper = true else lower = true
                if (upper && lower) return true
            }
        }
        return false
    }

    private fun otsu(histogram: IntArray, count: Int): Int {
        var total = 0.0
        for (i in histogram.indices) total += i * histogram[i]
        var backgroundWeight = 0
        var backgroundSum = 0.0
        var bestVariance = -1.0
        var best = 127
        for (threshold in 0..254) {
            backgroundWeight += histogram[threshold]
            if (backgroundWeight == 0) continue
            val foregroundWeight = count - backgroundWeight
            if (foregroundWeight == 0) break
            backgroundSum += threshold * histogram[threshold]
            val meanBackground = backgroundSum / backgroundWeight
            val meanForeground = (total - backgroundSum) / foregroundWeight
            val difference = meanBackground - meanForeground
            val variance = backgroundWeight.toDouble() * foregroundWeight * difference * difference
            if (variance > bestVariance) {
                bestVariance = variance
                best = threshold
            }
        }
        return best.coerceIn(1, 254)
    }

    private fun matchDigit(glyph: BooleanArray): Pair<Int, Double>? {
        val key = buildString(glyph.size) { for (bit in glyph) append(if (bit) '1' else '0') }
        glyphCache[key]?.let { return it }
        val classDistances = IntArray(10) { 36 }
        for (template in templates) {
            var distance = 0
            for (i in glyph.indices) if (glyph[i] != template.bits[i]) distance++
            classDistances[template.digit] = min(classDistances[template.digit], distance)
        }
        val bestDigit = classDistances.indices.minByOrNull { classDistances[it] } ?: return null
        val bestDistance = classDistances[bestDigit]
        val secondDistance = classDistances.indices.filter { it != bestDigit }.minOfOrNull { classDistances[it] } ?: 35
        if (bestDistance >= 36) return null
        val similarity = 1.0 - bestDistance / 35.0
        val margin = ((secondDistance - bestDistance).coerceAtLeast(0) / 12.0).coerceIn(0.0, 1.0)
        val match = bestDigit to (similarity * (0.88 + 0.12 * margin))
        glyphCache[key] = match
        while (glyphCache.size > 256) glyphCache.remove(glyphCache.entries.first().key)
        return match
    }

    internal fun cacheDiagnostics(): Pair<Int, Int> = regionCacheHits to glyphCache.size

    companion object {
        private const val SHAPE_W = 10
        private const val SHAPE_H = 14

        private fun normalize(v: DoubleArray): Boolean {
            val mean = v.average()
            var power = 0.0
            for (i in v.indices) { v[i] -= mean; power += v[i] * v[i] }
            if (power < 1e-6) return false
            val scale = 1 / kotlin.math.sqrt(power)
            for (i in v.indices) v[i] *= scale
            return true
        }

        // Digits 0-9 of the game font, 10x14 brightness cells in base 36, from supplied captures.
        private val shapes: List<DoubleArray> = listOf(
            "38nwxywm825qxxyzxym5jxxwnpwywhtxxl13kywpxyv521bwxwxyu3426wxxwyu2644wxxwyv3653wxyxzv3336wxxxyva10eyxtqxyo35qzxogxyyuvzzxa4myxyyzyk326irxxrh42",
            "5djrwyyyworyzzyyyxxwxyxxyyyxywtvsqswyyyx5621jvyxyx3112lwxxyxca22kvxxyxeb21juxxyxc911lwxxyxa911lwxxyx8910lwxxyx7810lwyxyy8810kvxxyxdc30bqxxyx",
            "1ivxxwtj60gzzzzzyyt9kzxvvyzyyq8ma56gxyyx002825tyyxlhmb2hyyyuup71bxyyygg32cxyyyl012hxyyxl303myyyvg211pzzzs82122xzzztqrqqqxyyyyyyzzypxxxxxxyyw",
            "7mvxxwuk71qzzzzzzzu6pxtstxzzzn59000bxzzs100007xzzp35rrsvzzwa2bzzzzzyf029xyyzzzvb31abbhwzzt100000ozzyni401avzzxyzxvvyzzzruzzzzzzzu86itvwvqg41",
            "fe62lwyr33fa1dvwxx81e44qxyyy8171jxwtxx711avyqixx733oyxehxx72fwxo3hyy70qzwe2hxya2vxvnmrxwpkxxxxxxxwxwruvvvwyxvu5abaapyxh701100myx9088871jxx82",
            "hwyyyyyyzkqzyyyyyyzktzyuqqqqpcuyyk434331vyxi675311vyxuvywse2vyxxyxyywgqxxutwyyyt9gha7fuxxw110004oxyyjf622bsyyxxwsppsxyysvyxxxxyytfisvxxwvqf4",
            "52esxxxwn63hyyyyyyzdbwzzvppqt8kyyua11162uyxk7dd911wyxsvxxwk3yxyyzzyyxlyyxwppvyyvxyyk21hyyyvyyh00axzzryyq62kyyxhwyytsxyzr5nyyyyyyuc35jtxwvpb2",
            "vyyxyxxyzuyzzyyyyzzxrtssstxxyx33333cvxyt67612qyyxggf90ayzyt5ge31pzzzi1da09xyyw71a51myyzo13619wyxxd0831nyyyr33c18vyzxf0ad0cxyys62dc27tyyj06fb",
            "3guyyyyvi3ewxxxzwyxesyyuhkuxzquxwk10myzvsxxo46qyyrmwyxqrzyue8ryxxxxyo3atyxwtxyveszxrcbrxyuzyxd00gxzyyvye23fwyywxxtlnvzyvkvxxwwxyyj4kuwxyvtj3",
            "5ivzxyysa2hwxyyyyyq6syyrkmwxxhvywd23kyytxxu900fwxxxyxi65kxyxtyyxrqvyxxiyyxwzyxyx4isvtrpxxx128bb7hyxv47334bqxyogupoqvyxvakzxxyyyxi3bqwyxvsj32"
        ).map { text -> DoubleArray(text.length) { Character.digit(text[it], 36).toDouble() }.also { normalize(it) } }

        private val templates: List<GlyphTemplate> = listOf(
            0 to "01110111101101111011110111111101110",
            1 to "01111111110001100011000110001100011",
            2 to "01110100010000100010001000100011111",
            3 to "01110111110001101110000111101101110",
            3 to "01110111110001101110000111111111110",
            4 to "00110001100111011010111111111100010",
            5 to "11111111101100011111000111001111110",
            5 to "11111111101101011111000111111111110",
            5 to "01111111101100011111000110001111110",
            6 to "01110111101100011111110111111101110",
            6 to "00110011101100011111110111101101110",
            6 to "00110011101100011111110111111101110",
            7 to "11111111110001100110001100111001100",
            7 to "11111011110001000110001100110001100",
            // Dimmed 8s with different subpixel alignment and compression.
            8 to "01110111111101101111110011100111111",
            8 to "01110110111100111110110111101111111",
            // Additional font samples from the dimmed overlay frame.
            5 to "01111111101100011110000110000111110",
            9 to "01110011111100111011011110000101110",
            0 to "01110111111000110001100011101101110",
            4 to "00110001100111001010111111111100010",
            7 to "11111111110001100010001100111001100",
            9 to "01110111111001111111000110001101110",
            6 to "00111011101100011111110011100101111",
            5 to "11110111001100011110000111001111110",
            9 to "01110110111100111011000110001101110",
            1 to "01111111111001100011000110001100011",
            8 to "01110110110101001110110011101101110",
            9 to "01110011111100111011011110000101110",
            9 to "01110110111101111011000110001111110",
            9 to "01110110111101111011000110001101110",
            5 to "11111111111100011111000110001111111",
            6 to "00111011101100011110110010100100110",
            9 to "01110110111100111011000110001101110",
            9 to "01110110111101111011000110001111110",
            9 to "01110110111101111011000110001101110",
            8 to "01110100011000101110100011000101110",
            9 to "01110100011000101111000010000101110"
        ).mapNotNull { (digit, bits) ->
            if (bits.length != 35) null else GlyphTemplate(digit, bits.map { it == '1' }.toBooleanArray())
        }
    }
}

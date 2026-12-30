package kr.forgewar.app

import android.graphics.Bitmap
import android.graphics.Color
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.Closeable
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Counts online opponents while the user scrolls the opponent list. Nothing is tapped or scrolled
 * for the user. Member cards are told apart by a small brightness pattern held in memory until the
 * list closes. Member names are never converted to text, logged, stored or sent. Only the header
 * (guild name and member count) goes through text recognition on the device.
 * All distances are relative to the screen width because the game scales its panels that way.
 */
class RosterScanner private constructor(
    private val latin: TextRecognizer?,
    private val korean: TextRecognizer?
) : Closeable {
    enum class State { IDLE, READING, OWN_GUILD, COUNTING, COMPLETE }

    data class Progress(val state: State, val total: Int, val seen: Int, val online: Int)

    /** Pixel rows of an open list. */
    internal data class Panel(val top: Int, val listTop: Int, val listBottom: Int)

    /** Brightness patterns of one card, taken at a few vertical offsets. The middle one is unshifted. */
    internal class Card(val patterns: List<FloatArray>, val online: Boolean)

    private class Member(val pattern: FloatArray, var online: Boolean) { var sightings = 1 }

    private val readingHeader = AtomicBoolean(false)
    private var generation = 0
    private val members = ArrayList<Member>()
    private var total = 0
    private var candidateTotal = 0
    private var headerFrames = 0
    private var namedFrames = 0
    private var ownList = false
    private var completeFrames = 0
    private var current = Progress(State.IDLE, 0, 0, 0)

    @Synchronized fun progress(): Progress = current

    @Synchronized
    fun reset() {
        generation++
        members.clear()
        total = 0
        candidateTotal = 0
        headerFrames = 0
        namedFrames = 0
        completeFrames = 0
        ownList = false
        current = Progress(State.IDLE, 0, 0, 0)
    }

    /** Synchronous, except that the header is copied and recognized in the background. */
    internal fun process(bitmap: Bitmap, panel: Panel, ownGuild: String, covered: List<IntArray> = emptyList()): Progress {
        if (synchronized(this) { headerFrames < 2 }) readHeader(bitmap, panel, ownGuild)
        return if (synchronized(this) { ownList }) progress() else count(readCards(bitmap, panel, covered))
    }

    private fun readHeader(bitmap: Bitmap, panel: Panel, ownGuild: String) {
        if (latin == null || !readingHeader.compareAndSet(false, true)) return
        val session = synchronized(this) { generation }
        val shape = headerCount(bitmap, panel)
        val small = Bitmap.createBitmap(bitmap, (bitmap.width * .262).toInt(), panel.top,
            (bitmap.width * .60).toInt(), max(1, panel.listTop - panel.top))
        // The lines are tiny. Recognition is far more reliable on an enlarged copy.
        val crop = Bitmap.createScaledBitmap(small, small.width * 2, small.height * 2, true)
        if (crop !== small) small.recycle()
        val image = InputImage.fromBitmap(crop, 0)
        val tasks = listOfNotNull(latin.process(image), korean?.process(image))
        Tasks.whenAllComplete(tasks).addOnCompleteListener(worker) {
            try {
                val lines = tasks.filter { it.isSuccessful }.flatMap { task ->
                    task.result?.textBlocks.orEmpty().flatMap { block -> block.lines.map { it.text } }
                }
                synchronized(this) { if (session == generation) header(lines, ownGuild, shape) }
            } finally {
                crop.recycle()
                readingHeader.set(false)
            }
        }
    }

    /**
     * Two equal readings are needed. Our own list is never counted as the opponent. [shape] is the
     * member count read from the game's digits, which is preferred over text recognition.
     */
    @Synchronized
    internal fun header(lines: List<String>, ownGuild: String, shape: Int? = null) {
        if (lines.any { isOwn(it, ownGuild) }) {
            ownList = true
            headerFrames = 2
            members.clear()
            publish()
            return
        }
        // Without any other text the guild's name was not seen, so this could be our own list.
        if (lines.none { line -> LABELS.none { it in line } && memberCount(line) == null && line.count(Char::isLetter) >= 2 }) return
        // The guild's tag stands in brackets. Only a list whose tag was seen may be shared without its member count.
        if (lines.any { TAG.containsMatchIn(it) }) namedFrames++
        val count = shape ?: lines.firstNotNullOfOrNull(::memberCount) ?: return
        headerFrames = if (count == candidateTotal) headerFrames + 1 else 1
        candidateTotal = count
        if (headerFrames >= 2) total = count
        publish()
    }

    @Synchronized
    internal fun count(cards: List<Card>): Progress {
        if (ownList) return current
        val used = HashSet<Member>()
        for (card in cards) {
            var best: Member? = null
            var score = SAME
            for (member in members) if (member !in used) for (pattern in card.patterns) {
                val value = difference(member.pattern, pattern)
                if (value < score) { score = value; best = member }
            }
            val known = best ?: Member(card.patterns[card.patterns.size / 2], card.online).also { members.add(it); it.sightings = 0 }
            used.add(known)
            known.sightings++
            known.online = card.online
        }
        // A full guild needs no header: nobody can have more members than this.
        if (total == 0 && namedFrames >= 2 && members.count { it.sightings >= 2 } >= FULL) total = FULL
        // A card caught while the screen was changing is rare. Never exceed the size in the header.
        if (total > 0) while (members.count { it.sightings >= 2 } > total)
            members.remove(members.filter { it.sightings >= 2 && it !in used }.minByOrNull { it.sightings } ?: break)
        completeFrames = if (total > 0 && members.count { it.sightings >= 2 } >= total) completeFrames + 1 else 0
        return publish()
    }

    private fun publish(): Progress {
        val sure = members.filter { it.sightings >= 2 }
        val state = when {
            ownList -> State.OWN_GUILD
            total == 0 -> State.READING
            completeFrames >= 2 -> State.COMPLETE
            else -> State.COUNTING
        }
        current = Progress(state, total, if (total > 0) min(total, sure.size) else sure.size, sure.count { it.online })
        return current
    }

    /** Mean of the largest cell differences, so one changed letter is enough to tell cards apart. */
    private fun difference(a: FloatArray, b: FloatArray): Float {
        val top = FloatArray(12)
        for (i in a.indices) {
            val value = abs(a[i] - b[i])
            if (value <= top[0]) continue
            // `top` is ascending. Drop its smallest entry and insert this one.
            var at = 0
            while (at + 1 < top.size && top[at + 1] < value) { top[at] = top[at + 1]; at++ }
            top[at] = value
        }
        return top.average().toFloat()
    }

    private fun memberCount(value: String): Int? {
        // The outlined digits are sometimes read as similar letters.
        val match = Regex("(?<![0-9A-Za-z])([0-9OoIl|]{1,3})\\s*[/／]\\s*([0-9OoIl|]{1,3})(?![0-9A-Za-z])").find(value) ?: return null
        if (match.value.none { it.isDigit() }) return null
        fun number(text: String) = text.map { when (it) { 'O', 'o' -> '0'; 'I', 'l', '|' -> '1'; else -> it } }.joinToString("").toInt()
        val now = number(match.groupValues[1])
        return now.takeIf { it in 1..number(match.groupValues[2]) }
    }

    /** Letters that the recognizers confuse are folded before names are compared. */
    private fun clean(value: String): String = buildString {
        for (c in value.lowercase(Locale.ROOT)) if (c.isLetterOrDigit()) append(when (c) {
            '0' -> 'o'; '1', 'i', '|' -> 'l'; '5' -> 's'; '8' -> 'b'; else -> c
        })
    }

    private fun isOwn(line: String, guild: String): Boolean {
        val tag = clean(guild.substringAfter('[', "").substringBefore(']'))
        val name = clean(guild.replace(Regex("\\[.*?]"), ""))
        val shown = Regex("[\\[({]\\s*([^\\])}]+)[\\])}]").find(line)?.groupValues?.get(1)?.let(::clean).orEmpty()
        if (tag.length >= 2 && shown == tag) return true
        val text = clean(line)
        return name.length >= 3 && (text.contains(name) || similarity(text, name) >= .8 || similarity(text, clean(guild)) >= .8)
    }

    private fun similarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        var row = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val next = IntArray(b.length + 1)
            next[0] = i
            for (j in 1..b.length) next[j] = min(min(next[j-1], row[j]) + 1, row[j-1] + if (a[i-1] == b[j-1]) 0 else 1)
            row = next
        }
        return 1.0 - row[b.length].toDouble() / max(a.length, b.length)
    }

    @Synchronized
    override fun close() {
        reset()
        latin?.close()
        korean?.close()
    }

    companion object {
        /** The same card differs by at most about 40 between frames, another card by 80 or more. */
        private const val SAME = 60f
        /** The most members a guild can have. */
        private const val FULL = 50
        /** Lines under the guild's name. */
        private val LABELS = listOf("등급", "전력", "기술", "회원")
        private val TAG = Regex("[\\[({]\\s*[\\p{L}\\d]{2,}")
        private const val COLUMNS = 96
        private const val ROWS = 18

        internal val worker = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
            Thread({
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                task.run()
            }, "roster-analysis").apply { isDaemon = true }
        }

        internal fun createForTests() = RosterScanner(null, null)

        fun create() = RosterScanner(
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS),
            TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
        )

        private fun slate(c: Int): Boolean {
            val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
            return r in 48..88 && g in 54..92 && b in 76..116 && b - r in 12..42 && g - r in -2..16
        }
        private fun light(c: Int) = min(Color.red(c), min(Color.green(c), Color.blue(c))) >= 195

        /** Cheap check on two pixel columns: slate header, light list, slate footer. */
        internal fun findPanel(bitmap: Bitmap): Panel? {
            val w = bitmap.width
            val h = bitmap.height
            val columns = intArrayOf((w * .118).toInt(), (w * .835).toInt())
            fun both(y: Int, test: (Int) -> Boolean) = columns.all { test(bitmap.getPixel(it, y)) }
            var y = (h * .05).toInt()
            val end = (h * .60).toInt()
            while (y < end) {
                if (!both(y, ::slate)) { y++; continue }
                val top = y
                while (y < h && both(y, ::slate)) y++
                if ((y - top).toDouble() / w !in .12.. .36) continue
                val listTop = y
                var bright = 0
                var footer = -1
                val limit = min(h - 1, listTop + (w * 1.6).toInt())
                var run = 0
                for (row in listTop..limit) {
                    if (both(row, ::light)) bright++
                    run = if (both(row, ::slate)) run + 1 else 0
                    if (run >= w * .04) { footer = row - run + 1; break }
                }
                if (footer < 0) footer = min(h - 1, listTop + (w * 1.12).toInt())
                if (footer - listTop >= w * .35 && bright >= (footer - listTop) * .5) return Panel(top, listTop, footer)
            }
            return null
        }

        /** The last header line, `회원: 50/50`, sits at a fixed distance above the list. */
        private fun headerCount(bitmap: Bitmap, panel: Panel): Int? {
            val w = bitmap.width
            val top = panel.listTop - (w * .064).toInt()
            val height = (w * .040).toInt()
            if (top < 0) return null
            val pixels = IntArray(w * height)
            bitmap.getPixels(pixels, 0, w, 0, top, w, height)
            return ResourceReader.fraction(ResourceReader.Pixels(w, height, pixels), .262, .60, 0 until height)?.first
        }

        private fun paper(c: Int): Boolean {
            val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
            return r in 218..244 && abs(r - g) <= 8 && abs(g - b) <= 8
        }

        /** Finds complete cards by their gray margins. `covered` holds overlay windows as left, top, right, bottom. */
        internal fun readCards(bitmap: Bitmap, panel: Panel, covered: List<IntArray> = emptyList()): List<Card> {
            val w = bitmap.width
            val left = (w * .1355).toInt()
            val right = (w * .860).toInt()
            val result = ArrayList<Card>()
            var y = panel.listTop
            while (y < panel.listBottom) {
                if (!paper(bitmap.getPixel(left, y)) || !paper(bitmap.getPixel(right, y))) { y++; continue }
                val top = y
                while (y < panel.listBottom && paper(bitmap.getPixel(left, y)) && paper(bitmap.getPixel(right, y))) y++
                val size = (y - top).toDouble() / w
                // Cut cards touch the edge of the list.
                if (size !in .1335.. .150 || top <= panel.listTop + 1 || y >= panel.listBottom - 1) continue
                if (covered.any { it[0] < w * .88 && it[2] > w * .12 && it[1] < y && it[3] > top }) continue
                result.add(Card((-3..3).map { pattern(bitmap, (top + y) / 2 + Math.round(it * w / 709f)) }, green(bitmap, (top + y) / 2)))
            }
            return result
        }

        /** Name and power without the avatar, the last visit or the rank. */
        private fun pattern(bitmap: Bitmap, middle: Int): FloatArray {
            val w = bitmap.width
            val x0 = (w * .264).toInt()
            val y0 = max(0, middle - (w * .068).toInt())
            val width = (w * .40).toInt()
            val height = min((w * .086).toInt(), bitmap.height - y0)
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, x0, y0, width, height)
            val sums = FloatArray(COLUMNS * ROWS)
            val counts = IntArray(COLUMNS * ROWS)
            for (y in 0 until height) for (x in 0 until width) {
                val c = pixels[y * width + x]
                val cell = y * ROWS / height * COLUMNS + x * COLUMNS / width
                sums[cell] += Color.red(c) * .30f + Color.green(c) * .59f + Color.blue(c) * .11f
                counts[cell]++
            }
            for (i in sums.indices) if (counts[i] > 0) sums[i] /= counts[i].toFloat()
            return sums
        }

        /** Green lettering in the place of the last visit. */
        private fun green(bitmap: Bitmap, middle: Int): Boolean {
            val w = bitmap.width
            val width = (w * .085).toInt()
            val y0 = middle + (w * .014).toInt()
            val height = (w * .042).toInt()
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, (w * .265).toInt(), y0, width, height)
            var count = 0
            for (c in pixels) {
                val g = Color.green(c)
                if (g >= 80 && g > Color.red(c) * 1.45 && g > Color.blue(c) * 1.35) count++
            }
            return count >= pixels.size * .035
        }
    }
}

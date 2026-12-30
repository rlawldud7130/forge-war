package kr.forgewar.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Reads resource counts from the game's own screens. It works on a plain pixel array, so the same
 * code runs in tests without a phone. Screens are told apart by their panels and tabs, and every
 * distance is relative to the screen width because the game scales its panels that way.
 */
internal object ResourceReader {
    class Pixels(val w: Int, val h: Int, val data: IntArray) {
        operator fun get(x: Int, y: Int) = data[y * w + x]
    }

    enum class Screen { SKILL, PET, TECH, MOUNT, PET_MERGE, MOUNT_MERGE, BONUS, HOME }

    /**
     * [values] is empty when the screen is open but the number on it cannot be used yet. [complete] is
     * false while something is missing that the screen always shows, and [covered] is true when that lies
     * under the progress window.
     */
    data class Reading(val screen: Screen, val values: Map<String, Long>, val rank: Rank? = null,
        val complete: Boolean = false, val covered: Boolean = false)

    /**
     * The progress window in the picture. It is never hidden, so no number is read from under it.
     * [colors] are its plain backgrounds. What shines through must not make one look like another.
     */
    data class Cover(val box: Box, val colors: List<Int>, val alpha: Double)

    /** Summon level and ascension stars beside a summon button. The game shows no number at the highest level, so [level] is null there. */
    data class Rank(val level: Int?, val stars: Int) {
        /** Levels end at 100. The third ascension raises that to 150 and is the last one. */
        val waiting get() = stars < 3 && (level == null || level >= 100)
    }

    private fun r(c: Int) = c shr 16 and 255
    private fun g(c: Int) = c shr 8 and 255
    private fun b(c: Int) = c and 255
    private fun near(c: Int, r: Int, g: Int, b: Int, d: Int = 14) = abs(r(c) - r) <= d && abs(g(c) - g) <= d && abs(b(c) - b) <= d
    private fun white(c: Int) = min(r(c), min(g(c), b(c))) >= 248
    private fun blue(c: Int) = near(c, 0, 162, 255)
    private fun slate(c: Int) = near(c, 61, 76, 99, 8)
    private fun pill(c: Int) = near(c, 103, 103, 103, 12)
    private fun box(c: Int) = near(c, 220, 220, 220, 5)
    private fun button(c: Int) = blue(c) || near(c, 210, 210, 210, 8)

    /** Vertical stretches of one column that pass [test], as first and last row. */
    private fun runs(p: Pixels, x: Int, y0: Int, y1: Int, shortest: Int, test: (Int) -> Boolean): List<IntRange> {
        val found = ArrayList<IntRange>()
        var start = -1
        for (y in y0..min(y1, p.h)) {
            val on = y < min(y1, p.h) && test(p[x, y])
            if (on && start < 0) start = y
            if (!on && start >= 0) {
                if (y - start >= shortest) found.add(start until y)
                start = -1
            }
        }
        return found
    }

    fun read(p: Pixels, cover: Cover? = null): Reading? {
        if (p.w < 320 || p.h < p.w * 1.5) return null
        val window = cover?.box
        return tabs(p, window) ?: merge(p, cover) ?: mount(p, window) ?: bonus(p)
            ?: name(p)?.let { Reading(Screen.HOME, emptyMap(), complete = true, covered = it.under(window)) }
    }

    private fun Box.under(window: Box?) = window != null && touches(window)

    private fun Pixels.x(f: Double) = (w * f).toInt().coerceIn(0, w - 1)
    private fun Pixels.size(f: Double) = (w * f).toInt()

    /** Skill, pet and tech tree share a row of three tabs. A popup dims it, so it no longer matches. */
    private fun tabs(p: Pixels, window: Box?): Reading? {
        val columns = intArrayOf(p.x(.0926), p.x(.398), p.x(.833))
        for (y in (p.h * .6).toInt() until (p.h * .97).toInt() step 6) {
            val on = columns.indices.filter { blue(p[columns[it], y]) }
            if (on.size != 1 || columns.indices.any { it != on[0] && !slate(p[columns[it], y]) }) continue
            // The game draws these tabs on a light strip. Other apps with similar colors have none.
            if ((y..min(p.h - 1, y + p.size(.12))).none { near(p[columns[0], it], 215, 215, 215, 6) }) continue
            val pills = pills(p, p.x(.2278), 0, (p.h * .25).toInt())
            val first = pills.firstOrNull()
            // The search for the amount starts at the top of the screen, so the way down to it counts too.
            fun hides(at: IntRange?) = Box(p.x(.08), 0, p.x(.24), (at?.last ?: p.size(.3)) + 1).under(window)
            fun amount(at: IntRange?) = at?.takeIf { !hides(it) }?.let { number(p, p.x(.10), p.x(.2278), it) }
            return when (on[0]) {
                0 -> {
                    val at = runs(p, p.x(.36), y - p.size(.45), y, p.size(.11), ::button).lastOrNull()
                    val cost = at?.let { cost(p, it, .345, .655, window) }
                    val have = amount(first)
                    // The button sells one or five at a time. The table keeps the price of one.
                    Reading(Screen.SKILL, if (have != null && cost != null)
                        mapOf("skillTicket" to have, "skillCost" to cost.first, "skillCount" to cost.second) else emptyMap(), at?.let { rank(p, it, window) },
                        have != null && cost != null, hides(first) || cost == null && Box(p.x(.33), y - p.size(.45), p.x(.67), y).under(window))
                }
                1 -> {
                    val values = LinkedHashMap<String, Long>()
                    amount(first)?.let { values["eggShell"] = it }
                    // The summon button sits between the pets and the nests, well above the tabs.
                    val at = runs(p, p.x(.36), y - p.size(.9), y - p.size(.4), p.size(.11), ::button).lastOrNull()
                    at?.let { cost(p, it, .345, .655, window) }
                        ?.let { values["eggCost"] = it.first; values["eggCount"] = it.second }
                    Reading(Screen.PET, if ("eggShell" in values) values else emptyMap(), at?.let { rank(p, it, window) },
                        "eggShell" in values && "eggCost" in values,
                        hides(first) || "eggCost" !in values && Box(p.x(.33), y - p.size(.9), p.x(.67), y - p.size(.4)).under(window))
                }
                else -> {
                    val have = amount(pills.getOrNull(1))
                    Reading(Screen.TECH, have?.let { mapOf("greenPotion" to it) }.orEmpty(), null, have != null, hides(pills.getOrNull(1)))
                }
            }
        }
        return null
    }

    private fun pills(p: Pixels, x: Int, y0: Int, y1: Int) =
        runs(p, x, y0, y1, p.size(.027), ::pill).filter { it.count() <= p.size(.06) }

    private fun mount(p: Pixels, window: Box?): Reading? {
        // The progress window may cover a part of one edge, so the longer edge counts.
        val (side, panel) = listOf(.0556, .944).mapNotNull { f -> runs(p, p.x(f), 0, p.h, p.size(.9), ::white).firstOrNull()?.let { f to it } }
            .maxByOrNull { it.second.count() } ?: return null
        // Dimmed surroundings tell the popup from an ordinary white page.
        if (panel.first < 20 || dark(p, p.x(side), panel.first - p.size(.02)) == null ||
            (1..8).none { white(p[p.x(1 - side), panel.first + panel.count() * it / 9]) }) return null
        val pill = pills(p, p.x(.574), panel.first, panel.first + p.size(.45)).firstOrNull()
            ?: return if (Box(p.x(.574), panel.first, p.x(.574) + 1, panel.first + p.size(.45)).under(window)) Reading(Screen.MOUNT, emptyMap(), covered = true) else null
        val hidden = Box(p.x(.44), panel.first, p.x(.59), pill.last + 1).under(window)
        val have = if (hidden) null else number(p, p.x(.455), p.x(.574), pill)
        val at = runs(p, p.x(.36), pill.last, panel.last, p.size(.11), ::button).lastOrNull()
        val cost = at?.let { cost(p, it, .35, .665, window) }
        return Reading(Screen.MOUNT, if (have != null && cost != null)
            mapOf("mountKey" to have, "mountCost" to cost.first, "mountCount" to cost.second) else emptyMap(), at?.let { rank(p, it, window) },
            have != null && cost != null, hidden || cost == null && Box(p.x(.33), pill.last, p.x(.68), panel.last).under(window))
    }

    /** `Lv. 78`, a progress bar and the stars stand in one column to the right of the button [at]. */
    private fun rank(p: Pixels, at: IntRange, window: Box?): Rank? {
        val rows = at.first + p.size(.064)..at.first + p.size(.089)
        if (at.first + p.size(.165) >= p.h) return null
        if (Box(p.x(.70), at.first, p.x(.87), at.first + p.size(.165) + 1).under(window)) return null
        val text = glyphs(p, p.x(.725), p.x(.85), rows, Ink.BLACK)
        if (text.isEmpty()) return null
        // The word for the highest level replaces the number, and the bar below it is gone.
        val bar = (0..8).any { !white(p[p.x(.75 + it * .0075), at.first + p.size(.115)]) }
        val level = if (bar) tail(text)?.toInt()?.takeIf { it in 1..150 } ?: return null else null
        var left = p.w
        var right = -1
        for (y in at.first + p.size(.125)..at.first + p.size(.155)) for (x in p.x(.735)..p.x(.86)) {
            val c = p[x, y]
            if (r(c) < 220 || g(c) !in 140..225 || b(c) > 90) continue
            left = min(left, x)
            right = max(right, x)
        }
        if (right < 0) return Rank(level, 0)
        // Neighbouring stars overlap, so their number follows from the width of the row.
        val count = ((right - left + 1).toDouble() / p.w - .0222) / .0144 + 1
        val stars = Math.round(count).toInt()
        return if (stars in 1..3 && abs(count - stars) <= .35) Rank(level, stars) else null
    }

    private fun dark(p: Pixels, x: Int, y: Int): Int? = p[x, y.coerceAtLeast(0)].takeIf { max(r(it), max(g(it), b(it))) <= 110 }

    private fun merge(p: Pixels, cover: Cover?): Reading? {
        val head = listOf(.0833, .9167).mapNotNull { runs(p, p.x(it), 0, (p.h * .6).toInt(), p.size(.36), ::box).firstOrNull() }
            .maxByOrNull { it.count() } ?: return null
        if (head.count() > p.size(.55)) return null
        // The pet page behind is dimmed once and stays gray. Behind mounts two popups leave almost black.
        // The progress window can cover one side. It is brighter than either.
        val outside = listOf(.02, .98).map { p[p.x(it), (head.first - p.size(.08)).coerceAtLeast(0)] }.minBy { max(r(it), max(g(it), b(it))) }
        if (max(r(outside), max(g(outside), b(outside))) > 70) return null
        val pet = r(outside) >= 12 && abs(r(outside) - b(outside)) <= 6
        val screen = if (pet) Screen.PET_MERGE else Screen.MOUNT_MERGE
        val key = if (pet) "petMerge" else "mountMerge"
        val line = head.last - p.size(.095)..head.last - p.size(.028)
        if (Box(p.x(.09), line.first, p.x(.43), line.last + 1).under(cover?.box)) return Reading(screen, emptyMap(), covered = true)
        val text = glyphs(p, p.x(.10), p.x(.42), line, Ink.BLACK)
        var value = 0L
        var digits = 0
        for (one in text) {
            val digit = one.char?.digitToIntOrNull() ?: break
            value = value * 10 + digit
            digits++
        }
        if (digits in 1..5 && value > 0) return Reading(screen, mapOf(key to value), null, true)
        // Nothing selected. Only an empty list really means zero.
        return when (empty(p, head.last, cover)) {
            true -> Reading(screen, mapOf(key to 0L), null, true)
            false -> Reading(screen, emptyMap(), null, true)
            null -> Reading(screen, emptyMap(), covered = true)
        }
    }

    /**
     * Whether nothing is in a merge list that starts below the row [head], or null when that cannot be
     * told. The progress window lets a little of the list shine through its plain background. That is far
     * too little for digits, but enough to tell white paper from items.
     */
    private fun empty(p: Pixels, head: Int, cover: Cover?): Boolean? {
        val top = head + p.size(.20)
        val end = min(p.h, top + p.size(.5))
        // Items fill the list from the left, so the place of the first one has to be seen.
        val first = Box(p.x(.12), top + p.size(.07), p.x(.25), top + p.size(.19))
        val window = cover?.box
        val backs = cover?.let { c -> c.colors.map { color -> DoubleArray(3) { (color shr (16 - 8 * it) and 255) * c.alpha } } }
        val rim = p.size(.012)
        var white = 0
        var other = 0
        var places = 0
        var seen = 0
        for (y in top until end step 4) for (x in p.x(.10)..p.x(.45) step 4) {
            val start = x in first.left until first.right && y in first.top until first.bottom
            if (start) places++
            if (window == null || backs == null || x !in window.left until window.right || y !in window.top until window.bottom) {
                if (!white(p[x, y])) return false
                if (start) seen++
                continue
            }
            if (x - window.left < rim || window.right - x <= rim || y - window.top < rim || window.bottom - y <= rim) continue
            // Letters and edges are not flat. Only the plain background tells what is behind it.
            val c = p[x, y]
            if (!near(p[x - 2, y], r(c), g(c), b(c), 2) || !near(p[x + 2, y], r(c), g(c), b(c), 2)) continue
            val glow = 255 * (1 - cover.alpha)
            val rest = backs.map { doubleArrayOf(r(c) - it[0], g(c) - it[1], b(c) - it[2]) }
                .firstOrNull { rest -> rest.all { it >= -2.5 && it <= glow + 2.5 } } ?: continue
            if (rest.all { it > glow - 3.5 }) { white++; if (start) seen++ } else other++
        }
        return when {
            other > (white + other) * .02 -> false
            places == 0 || seen < places * .3 -> null
            else -> true
        }
    }

    /**
     * A white popup over a dimmed page. Either edge may lie under the progress window, and the list is
     * shorter for some players, so this is generous. The text decides whether it is a total bonus list.
     */
    private fun bonus(p: Pixels): Reading? {
        val panel = listOf(.12, .88).mapNotNull { runs(p, p.x(it), 0, p.h, p.size(.4), ::white).firstOrNull() }.maxByOrNull { it.count() } ?: return null
        for (f in listOf(.04, .96)) {
            val lit = (1..7).count { i ->
                val c = p[p.x(f), panel.first + panel.count() * i / 8]
                max(r(c), max(g(c), b(c))) > 130
            }
            if (lit > 2) return null
        }
        return Reading(Screen.BONUS, emptyMap(), complete = true)
    }

    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun touches(other: Box) = left < other.right && other.left < right && top < other.bottom && other.top < bottom
    }

    /** The nickname on the main screen: the upper half of the black-edged plate beside the portrait. */
    fun name(p: Pixels): Box? {
        val x = p.x(.407)
        fun black(c: Int) = max(r(c), max(g(c), b(c))) <= 32
        val edge = p.size(.0035).coerceAtLeast(2)
        for (inside in runs(p, x, 0, (p.h * .2).toInt(), p.size(.06)) { !black(it) }) {
            if (inside.count() > p.size(.1) || inside.first < edge) continue
            val middle = p[x, (inside.first + inside.last) / 2]
            if ((inside.first + 2..inside.last - 2).any { !near(p[x, it], r(middle), g(middle), b(middle), 10) }) continue
            if ((1..edge).any { !black(p[x, inside.first - it]) || !black(p[x, inside.last + it]) }) continue
            val row = (inside.first + inside.last) / 2
            // The portrait's frame closes the plate on the left and its own edge on the right.
            if ((p.x(.135)..p.x(.165)).none { black(p[it, row]) } || (p.x(.41)..p.x(.44)).none { black(p[it, row]) }) continue
            val box = Box(p.x(.165), inside.first, p.x(.405), inside.first + inside.count() * 46 / 100)
            // Behind a popup the letters are gray.
            val ink = (box.top until box.bottom).sumOf { y -> (box.left until box.right).count { white(p[it, y]) } }
            if (ink >= p.size(.02)) return box
        }
        return null
    }

    /** Price and number of draws on a summon button, for example `소환 x5` above `160`. */
    private fun cost(p: Pixels, at: IntRange, from: Double, to: Double, window: Box?): Pair<Long, Long>? {
        if (Box(p.x(from) - p.size(.015), at.first, p.x(to) + p.size(.015), at.first + p.size(.165) + 1).under(window)) return null
        val middle = at.first + p.size(.071)
        val price = tail(glyphs(p, p.x(from), p.x(to), middle..min(at.last, at.first + p.size(.142)), Ink.WHITE))
            ?: tail(glyphs(p, p.x(from), p.x(to), middle..min(at.last, at.first + p.size(.142)), Ink.RED))
        val top = glyphs(p, p.x(from), p.x(to), at.first + p.size(.008)..middle, Ink.WHITE)
        val count = if (top.any { it.char == 'x' }) tail(top) else null
        return if (price != null && price > 0 && count != null && count > 0) price to count else null
    }

    /** Digits at the right end. Whatever precedes them, such as an icon, ends the number. */
    private fun tail(all: List<Glyph>): Long? {
        val digits = ArrayDeque<Int>()
        var previous: Glyph? = null
        for (one in all.asReversed()) {
            val digit = one.char?.digitToIntOrNull() ?: break
            if (previous != null && previous.left - one.right > one.height * .6) break
            digits.addFirst(digit)
            previous = one
        }
        return if (digits.size in 1..6) digits.fold(0L) { sum, d -> sum * 10 + d } else null
    }

    /** `26.1k` becomes 26100. The game hides the rest, so such values are rounded down. */
    private fun number(p: Pixels, x0: Int, x1: Int, rows: IntRange): Long? {
        val shapes = glyphs(p, x0, x1, rows, Ink.WHITE)
        // Shine on the icon is far from the digits. An unknown shape next to a digit spoils the number.
        val cut = (shapes.size - 1 downTo 1).firstOrNull { shapes[it].left - shapes[it - 1].right > shapes.maxOf { s -> s.height } * .75 } ?: 0
        val all = shapes.drop(cut)
        if (all.isEmpty() || all.any { it.char == null }) return null
        val text = String(CharArray(all.size) { all[it].char!! })
        val match = Regex("(\\d{1,4})(?:\\.(\\d{1,2}))?([km]?)").matchEntire(text) ?: return null
        val (whole, part, unit) = match.destructured
        if (part.isNotEmpty() && unit.isEmpty()) return null
        val scale = when (unit) { "k" -> 1_000L; "m" -> 1_000_000L; else -> 1L }
        return whole.toLong() * scale + (if (part.isEmpty()) 0 else part.toLong() * scale / if (part.length == 1) 10 else 100)
    }

    /** `50/50` at the end of one line of white text. The slash is whatever thin shape stands between the digits. */
    fun fraction(p: Pixels, x0: Double, x1: Double, rows: IntRange): Pair<Int, Int>? {
        val all = glyphs(p, p.x(x0), p.x(x1), rows, Ink.WHITE)
        // The slash leans, so it may resemble a digit. Try each place that leaves one to three digits on both sides.
        fun digits(part: List<Glyph>): Int? = part.takeIf { it.size in 1..3 }?.fold(0 as Int?) { sum, one ->
            one.char?.digitToIntOrNull()?.let { d -> sum?.let { it * 10 + d } }
        }
        val found = LinkedHashSet<Pair<Int, Int>>()
        for (slash in 1 until all.size - 1) {
            if (all[slash].char?.isDigit() == true) continue
            val right = digits(all.drop(slash + 1)) ?: continue
            var start = slash
            while (start > 0 && all[start - 1].char?.isDigit() == true && all[start].left - all[start - 1].right <= all[slash].height * .5) start--
            val left = digits(all.subList(start, slash)) ?: continue
            if (left in 1..right) found.add(left to right)
        }
        return found.singleOrNull()
    }

    private enum class Ink { WHITE, RED, BLACK }
    internal class Glyph(val left: Int, val right: Int, val height: Int, val char: Char?, val cells: DoubleArray?)

    /** Connected shapes from left to right. The game outlines its letters, so neighbours never touch. */
    private fun glyphs(p: Pixels, x0: Int, x1: Int, rows: IntRange, ink: Ink): List<Glyph> {
        val y0 = rows.first.coerceIn(0, p.h - 1)
        val w = x1 - x0
        val h = min(rows.last, p.h - 1) - y0 + 1
        if (w < 4 || h < 8) return emptyList()
        val level = IntArray(w * h) { i ->
            val c = p[x0 + i % w, y0 + i / w]
            when (ink) {
                Ink.WHITE -> min(r(c), min(g(c), b(c)))
                Ink.RED -> ((r(c) - max(g(c), b(c))) * 255 / 155).coerceIn(0, 255)
                Ink.BLACK -> ((220 - max(r(c), max(g(c), b(c)))) * 255 / 220).coerceIn(0, 255)
            }
        }
        val limit = if (ink == Ink.WHITE) 225 else 128
        val seen = BooleanArray(level.size)
        val stack = IntArray(level.size)
        class Part(val l: Int, val t: Int, val r: Int, val b: Int)
        val parts = ArrayList<Part>()
        for (start in level.indices) {
            if (seen[start] || level[start] < limit) continue
            var size = 1
            stack[0] = start
            seen[start] = true
            var l = w; var t = h; var rr = 0; var bb = 0; var area = 0
            while (size > 0) {
                val i = stack[--size]
                val x = i % w; val y = i / w
                area++
                l = min(l, x); rr = max(rr, x); t = min(t, y); bb = max(bb, y)
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx; val ny = y + dy
                    if (nx !in 0 until w || ny !in 0 until h) continue
                    val n = ny * w + nx
                    if (!seen[n] && level[n] >= limit) { seen[n] = true; stack[size++] = n }
                }
            }
            if (area >= 6) parts.add(Part(l, t, rr, bb))
        }
        if (parts.isEmpty()) return emptyList()
        val full = parts.maxOf { it.b - it.t + 1 }
        if (full < p.w * .012) return emptyList()
        val base = parts.filter { it.b - it.t + 1 >= full * .8 }.maxOf { it.b }
        return parts.sortedBy { it.l }.mapNotNull { one ->
            val height = one.b - one.t + 1
            val width = one.r - one.l + 1
            if (height < full * .45) {
                // A decimal point sits on the baseline. Other specks are ignored.
                return@mapNotNull if (height >= full * .12 && width <= height * 1.7 && base - one.b <= full * .12)
                    Glyph(x0 + one.l, x0 + one.r, height, '.', null) else null
            }
            val cells = cells(level, w, one.l, one.t, width, height)
            Glyph(x0 + one.l, x0 + one.r, height, cells?.let { match(it, width.toDouble() / height) }, cells)
        }
    }

    private const val COLUMNS = 10
    private const val ROWS = 14

    private fun cells(level: IntArray, stride: Int, left: Int, top: Int, width: Int, height: Int): DoubleArray? {
        val out = DoubleArray(COLUMNS * ROWS)
        for (cy in 0 until ROWS) for (cx in 0 until COLUMNS) {
            val x0 = cx * width.toDouble() / COLUMNS; val x1 = (cx + 1) * width.toDouble() / COLUMNS
            val y0 = cy * height.toDouble() / ROWS; val y1 = (cy + 1) * height.toDouble() / ROWS
            var sum = 0.0
            for (y in y0.toInt()..min(height - 1, y1.toInt())) for (x in x0.toInt()..min(width - 1, x1.toInt())) {
                val area = (min(x1, x + 1.0) - max(x0, x.toDouble())) * (min(y1, y + 1.0) - max(y0, y.toDouble()))
                if (area > 0) sum += area * level[(top + y) * stride + left + x]
            }
            out[cy * COLUMNS + cx] = sum / ((x1 - x0) * (y1 - y0))
        }
        return if (normalize(out)) out else null
    }

    private fun normalize(v: DoubleArray): Boolean {
        val mean = v.average()
        var power = 0.0
        for (i in v.indices) { v[i] -= mean; power += v[i] * v[i] }
        if (power < 1e-6) return false
        val scale = 1 / sqrt(power)
        for (i in v.indices) v[i] *= scale
        return true
    }

    private fun match(cells: DoubleArray, aspect: Double): Char? {
        var best: Char? = null
        var first = -1.0
        var second = -1.0
        for ((char, shape) in shapes) {
            var c = 0.0
            for (i in cells.indices) c += cells[i] * shape[i]
            if (c > first) {
                if (char != best) second = first
                first = c
                best = char
            } else if (c > second && char != best) second = c
        }
        if (aspect > 1.9) return null
        return best.takeIf { first >= .80 && first - second >= .03 }
    }

    internal val shapes: List<Pair<Char, DoubleArray>> = SHAPES.lines().filter { it.isNotBlank() }.map { line ->
        line[0] to DoubleArray(COLUMNS * ROWS) { Character.digit(line[it + 2], 36).toDouble() }.also { normalize(it) }
    }

    /** For building the table of letter shapes from captures. */
    internal fun shapesAt(p: Pixels, x0: Double, x1: Double, y0: Int, y1: Int, ink: String) = glyphs(p, p.x(x0), p.x(x1), y0..y1, Ink.valueOf(ink))
}

/** Brightness cells of the game font in base 36, taken from supplied captures. */
private const val SHAPES = """
0 38nwxywm825qxxyzxym5jxxwnpwywhtxxl13kywpxyv521bwxwxyu3426wxxwyu2644wxxwyv3653wxyxzv3336wxxxyva10eyxtqxyo35qzxogxyyuvzzxa4myxyyzyk326irxxrh42
1 5djrwyyyworyzzyyyxxwxyxxyyyxywtvsqswyyyx5621jvyxyx3112lwxxyxca22kvxxyxeb21juxxyxc911lwxxyxa911lwxxyx8910lwxxyx7810lwyxyy8810kvxxyxdc30bqxxyx
2 1ivxxwtj60gzzzzzyyt9kzxvvyzyyq8ma56gxyyx002825tyyxlhmb2hyyyuup71bxyyygg32cxyyyl012hxyyxl303myyyvg211pzzzs82122xzzztqrqqqxyyyyyyzzypxxxxxxyyw
3 7mvxxwuk71qzzzzzzzu6pxtstxzzzn59000bxzzs100007xzzp35rrsvzzwa2bzzzzzyf029xyyzzzvb31abbhwzzt100000ozzyni401avzzxyzxvvyzzzruzzzzzzzu86itvwvqg41
4 fe62lwyr33fa1dvwxx81e44qxyyy8171jxwtxx711avyqixx733oyxehxx72fwxo3hyy70qzwe2hxya2vxvnmrxwpkxxxxxxxwxwruvvvwyxvu5abaapyxh701100myx9088871jxx82
5 hwyyyyyyzkqzyyyyyyzktzyuqqqqpcuyyk434331vyxi675311vyxuvywse2vyxxyxyywgqxxutwyyyt9gha7fuxxw110004oxyyjf622bsyyxxwsppsxyysvyxxxxyytfisvxxwvqf4
6 52esxxxwn63hyyyyyyzdbwzzvppqt8kyyua11162uyxk7dd911wyxsvxxwk3yxyyzzyyxlyyxwppvyyvxyyk21hyyyvyyh00axzzryyq62kyyxhwyytsxyzr5nyyyyyyuc35jtxwvpb2
7 vyyxyxxyzuyzzyyyyzzxrtssstxxyx33333cvxyt67612qyyxggf90ayzyt5ge31pzzzi1da09xyyw71a51myyzo13619wyxxd0831nyyyr33c18vyzxf0ad0cxyys62dc27tyyj06fb
8 3guyyyyvi3ewxxxzwyxesyyuhkuxzquxwk10myzvsxxo46qyyrmwyxqrzyue8ryxxxxyo3atyxwtxyveszxrcbrxyuzyxd00gxzyyvye23fwyywxxtlnvzyvkvxxwwxyyj4kuwxyvtj3
9 5ivzxyysa2hwxyyyyyq6syyrkmwxxhvywd23kyytxxu900fwxxxyxi65kxyxtyyxrqvyxxiyyxwzyxyx4isvtrpxxx128bb7hyxv47334bqxyogupoqvyxvakzxxyyyxi3bqwyxvsj32
k uwvb09eeeexzzk08dccdxzzl063003xzzl001cc0xzzl01jyypxzzl1iyzyvxzzmjyyzwdxzzwyyzva0xzzyyzv705xzzyyzyn21xzzprzzyo2xzzl5tzyyqxzzl0axzyynwwj00auwl
k xywd0aeeeeyyyo08cbbcyyzo063001yyyo011dd5zyzo01hwytyyyo0fxyyyyyypfxyyxmyyyvyyywi2yyyyyyxf01yyzyyyyl31yyysuyyyn3yyyo9xyyypyyyo0hxyyyxyyo00hxyx
m 5rxwigwxp2pyzzxxzzyeyyyyzzyyzryyouyypuywzx3fzy3ezxyx09zx09yxyx09zx09yxzx09zx09yxyx09yx09yxyx09yx09yxyx09yx09yxyx09yx09yxzx09zx09yxyx08yx08yx
x bvv4000kwltyyq105xzyuyyyb0myyyaxyytdyzyt0jyyyxyyx904uyyyyyk010cyyyyu4000fyyyyq1006wyyyyye01qyyyyyyt2eyyynmyyykuyyx87xyyxwyyn00lyyykyx4003vyv
"""

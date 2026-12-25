package kr.forgewar.app

import android.graphics.Bitmap
import android.os.SystemClock
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import java.io.Closeable
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

/** On-device roster counter. Names exist only transiently for salted in-memory de-duplication. */
class RosterScanner private constructor(
    private val latin: TextRecognizer?,
    private val korean: TextRecognizer?,
    private val maxDurationMs: Long
) : Closeable {
    enum class State {
        DISABLED, WAITING_FOR_OPPONENT, WAITING_FOR_CONFIRMATION, RECHECK_NO_ROWS,
        RECHECK_DUPLICATES, RECHECK_OVERLAP, CONTINUE_MANUAL_SCROLL, VERIFY_COMPLETE,
        COUNT_MISMATCH, RESTART_REQUIRED, COMPLETE, TIMED_OUT
    }

    data class Progress(
        val state: State, val total: Int?, val seen: Int, val online: Int,
        val frameRows: Int, val added: Int, val processingMs: Long, val message: String
    )

    internal data class RosterLine(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int)

    private val busy = AtomicBoolean(false)
    private val random = SecureRandom()
    private var salt = ByteArray(32).also(random::nextBytes)
    @Volatile private var enabled = false
    @Volatile private var generation = 0L
    private var opponent = ""
    private var own = ""
    private var startedAt = 0L
    private var headerStreak = 0
    private var totalExpected: Int? = null
    private var completeStreak = 0
    private val seenTokens = HashSet<String>()
    private val onlineTokens = HashSet<String>()
    private val pendingSightings = HashMap<String, Int>()
    private val pendingOnline = HashSet<String>()
    private var previousViewport = emptySet<String>()
    private var current = Progress(State.DISABLED, null, 0, 0, 0, 0, 0, "명단 검사를 시작하세요.")

    @Synchronized
    fun start(opponentGuild: String, ownGuild: String): Progress {
        clearState()
        opponent = canonical(opponentGuild)
        own = canonical(ownGuild)
        if (opponent.isEmpty() || own.isEmpty() || opponent == own) {
            current = Progress(State.WAITING_FOR_OPPONENT, null, 0, 0, 0, 0, 0, "상대 길드 이름을 확인할 수 없어 명단을 세지 않습니다.")
            return current
        }
        enabled = true
        startedAt = SystemClock.elapsedRealtime()
        current = Progress(State.WAITING_FOR_OPPONENT, null, 0, 0, 0, 0, 0, "상대 명단 맨 위에서 잠시 멈춰 주세요.")
        return current
    }

    @Synchronized
    fun stop(): Progress {
        clearState()
        current = Progress(State.DISABLED, null, 0, 0, 0, 0, 0, "명단 검사를 중지했습니다.")
        return current
    }

    /** Both bundled models execute locally. The caller must keep the bitmap alive until callback. */
    fun process(bitmap: Bitmap, onProgress: (Progress) -> Unit) {
        if (!enabled) {
            onProgress(progress())
            return
        }
        if (bitmap.isRecycled) {
            onProgress(setProgress(State.RECHECK_NO_ROWS, totalExpected, "캡처 화면을 읽을 수 없습니다. 다시 확인해 주세요."))
            return
        }
        if (!busy.compareAndSet(false, true)) {
            onProgress(progress())
            return
        }
        val session = generation
        val started = SystemClock.elapsedRealtime()
        if (started - startedAt >= maxDurationMs) {
            busy.set(false)
            onProgress(timeout(started - startedAt))
            return
        }
        // Keep avatars, other game text and rank badges outside the name column.
        val originX = (bitmap.width * .262).toInt()
        val originY = (bitmap.height * .18).toInt()
        val column=Bitmap.createBitmap(bitmap,originX,originY,(bitmap.width*.50).toInt().coerceAtLeast(1),
            (bitmap.height*.615).toInt().coerceAtLeast(1))
        val image = InputImage.fromBitmap(column, 0)
        val tasks = listOfNotNull(latin?.process(image), korean?.process(image))
        if (tasks.isEmpty()) {
            column.recycle()
            busy.set(false)
            onProgress(setProgress(State.RECHECK_NO_ROWS, totalExpected, "기기 OCR을 사용할 수 없습니다. 명단을 다시 열어 주세요."))
            return
        }
        Tasks.whenAllComplete(tasks).addOnCompleteListener(worker) {
            try {
                val lines = ArrayList<RosterLine>()
                // Online lettering can be misread. Its green band is a stronger visual cue.
                lines.addAll(greenBands(bitmap))
                for (task in tasks) {
                    if (!task.isSuccessful) continue
                    val recognized = task.result ?: continue
                    appendLines(recognized, bitmap.width, bitmap.height, lines, originX, originY)
                }
                val progress = synchronized(this) {
                    if (session != generation) current else
                        ingestLines(lines, bitmap.width, bitmap.height, SystemClock.elapsedRealtime() - started) { line ->
                            hasGreenPixels(bitmap, line)
                        }
                }
                busy.set(false)
                onProgress(progress)
            } finally {
                column.recycle()
            }
        }
    }

    @Synchronized
    internal fun ingestLines(
        rawLines: List<RosterLine>, width: Int, height: Int, processingMs: Long = 0,
        greenValidator: ((RosterLine) -> Boolean)? = null
    ): Progress {
        if (!enabled) return current
        val elapsed = SystemClock.elapsedRealtime() - startedAt
        if (elapsed >= maxDurationMs) return timeout(elapsed)
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val lines = coalesceLines(rawLines)
        val header = rawLines.filter { ((it.top + it.bottom) / 2.0 / h) in 0.18..0.272 }
        val hasOpponent = header.any { canonical(it.text) == opponent } &&
            header.none { canonical(it.text) == own }
        val memberCount = header.mapNotNull { parseMemberCount(it.text) }.distinct().singleOrNull()
        if (!hasOpponent || memberCount == null) {
            headerStreak = 0
            completeStreak = 0
            return setProgress(State.WAITING_FOR_OPPONENT, totalExpected,
                "상대 길드 이름과 회원 수가 모두 보여야 합니다.", processingMs = processingMs)
        }
        // The first number is current membership. The second is capacity.
        val total = memberCount.first
        val capacity = memberCount.second
        if (total < 1 || total > capacity) {
            headerStreak = 0
            completeStreak = 0
            return setProgress(State.WAITING_FOR_CONFIRMATION, totalExpected, "회원 수를 다시 확인 중입니다.", processingMs = processingMs)
        }
        if (totalExpected != null && totalExpected != total && (seenTokens.isNotEmpty() || previousViewport.isNotEmpty())) {
            enabled = false
            return setProgress(State.RESTART_REQUIRED, totalExpected,
                "총원 표시가 바뀌었습니다. 이전 결과를 이어 세지 않도록 검사를 다시 시작해 주세요.", processingMs = processingMs)
        }
        if (totalExpected != total) headerStreak = 0
        totalExpected = total
        headerStreak++
        if (headerStreak < 2) return setProgress(State.WAITING_FOR_CONFIRMATION, total,
            "상대 길드와 총원 ${total}명을 확인 중입니다.", processingMs = processingMs)

        val candidates = lines.filter { line ->
            val cy = (line.top + line.bottom) / 2.0 / h
            val top = line.top.toDouble() / h
            val bottom = line.bottom.toDouble() / h
            val left = line.left.toDouble() / w
            val right = line.right.toDouble() / w
            cy in 0.285..0.785 && top >= 0.29 && bottom <= 0.78 && left in 0.22..0.32 && right <= 0.77 && isNameCandidate(line.text) &&
                hasRowStatus(line, lines, w, h, greenValidator)
        }.sortedBy { it.top }
        if (candidates.isEmpty()) {
            completeStreak = 0
            return setProgress(State.RECHECK_NO_ROWS, total,
                "명단 행이 선명하게 읽히지 않았습니다. 잠시 멈춰 화면을 다시 확인해 주세요.", processingMs = processingMs)
        }

        val viewport = LinkedHashMap<String, Boolean>()
        for (line in candidates) {
            val normalized = canonical(line.text)
            if (normalized == opponent || normalized == own) continue
            val token = tokenFor(normalized)
            val status = lines.filter { item -> nearRow(item, line, w, h) &&
                (isOnlineLine(item) || isOfflineLine(canonical(item.text))) }.minByOrNull { it.top } ?: continue
            val online = isOnlineLine(status)
            if (online && greenValidator?.invoke(status) != true) continue
            viewport[token] = (viewport[token] == true) || online
        }
        if (viewport.isEmpty()) {
            completeStreak = 0
            return setProgress(State.RECHECK_NO_ROWS, total, "명단 행 상태를 확인할 수 없습니다. 잠시 멈춰 다시 확인해 주세요.", processingMs = processingMs)
        }
        val viewportTokens = viewport.keys
        val overlap = previousViewport.intersect(viewportTokens.toSet()).isNotEmpty()
        if (previousViewport.isNotEmpty() && !overlap) {
            completeStreak = 0
            return setProgress(State.RECHECK_OVERLAP, total,
                "앞 화면과 겹치는 행이 없습니다. 아래로 더 이동하지 말고 직전 위치로 돌아가 행이 겹치게 확인해 주세요.",
                viewport.size, 0, processingMs)
        }
        previousViewport = viewportTokens.toSet()

        var added = 0
        for ((token, online) in viewport) {
            pendingSightings[token] = (pendingSightings[token] ?: 0) + 1
            if (online) pendingOnline.add(token)
            if ((pendingSightings[token] ?: 0) >= 2) {
                if (seenTokens.add(token)) added++
                if (token in pendingOnline) onlineTokens.add(token)
            }
        }
        if (seenTokens.size > total) {
            enabled = false
            return setProgress(State.COUNT_MISMATCH, total,
                "읽은 행이 표시된 총원보다 많습니다. 잘못 읽은 행이 있어 완료로 처리하지 않았습니다. 검사를 다시 시작해 주세요.",
                viewport.size, added, processingMs)
        }
        val reachedTotal = seenTokens.size == total && viewportTokens.all { it in seenTokens }
        if (reachedTotal && viewport.isNotEmpty()) completeStreak++ else completeStreak = 0
        if (reachedTotal && completeStreak >= 2) return setProgress(State.COMPLETE, total,
                "상대 길드 ${total}/${total}명 확인을 완료했습니다.", viewport.size, added, processingMs)
        if (reachedTotal) return setProgress(State.VERIFY_COMPLETE, total,
            "${total}명을 찾았습니다. 현재 명단 화면을 한 번 더 확인해 완료 여부를 검증합니다.", viewport.size, added, processingMs)
        if (added == 0 && viewport.keys.any { (pendingSightings[it] ?: 0) < 2 }) {
            return setProgress(State.WAITING_FOR_CONFIRMATION, total,
                "같은 행을 두 번 확인 중입니다. 화면을 잠시 그대로 두어 주세요.", viewport.size, 0, processingMs)
        }
        if (added == 0) return setProgress(State.RECHECK_DUPLICATES, total,
            "겹치는 행만 보입니다. 현재 위치를 확인한 뒤 직접 천천히 아래로 이동해 주세요.", viewport.size, added, processingMs)
        return setProgress(State.CONTINUE_MANUAL_SCROLL, total,
            "${seenTokens.size}/${total}명, 온라인 ${onlineTokens.size}명 확인. 누락 방지를 위해 행이 겹치도록 천천히 아래로 이동해 주세요.",
            viewport.size, added, processingMs)
    }

    @Synchronized
    fun progress(): Progress = current

    internal fun greenMarkerMatches(bitmap: Bitmap, line: RosterLine): Boolean =
        canonical(line.text).contains("온라인") && hasGreenPixels(bitmap, line)

    private fun appendLines(text: Text, width: Int, height: Int, destination: MutableList<RosterLine>, x: Int, y: Int) {
        for (block in text.textBlocks) for (line in block.lines) {
            val box = line.boundingBox ?: continue
            val left = (box.left+x).coerceIn(0, width)
            val right = (box.right+x).coerceIn(left, width)
            val top = (box.top+y).coerceIn(0, height)
            val bottom = (box.bottom+y).coerceIn(top, height)
            if (right > left && bottom > top) destination.add(RosterLine(line.text, left, top, right, bottom))
        }
    }

    private fun isNameCandidate(value: String): Boolean {
        val line = canonical(value)
        if (line.length !in 2..40) return false
        if (listOf("온라인", "시간 전", "분 전", "초 전", "회원", "전쟁 진행").any(line::contains)) return false
        if (line.matches(Regex("(?i)^r\\s*\\d+.*"))) return false
        if (line.matches(Regex(".*\\d+(?:[.,]\\d+)?\\s*[tq]$", RegexOption.IGNORE_CASE))) return false
        return line.count { it.isLetter() } >= 2
    }

    private fun hasRowStatus(
        row: RosterLine, lines: List<RosterLine>, width: Int, height: Int,
        greenValidator: ((RosterLine) -> Boolean)?
    ): Boolean = lines.any { status ->
        if (!nearRow(status, row, width, height)) return@any false
        val text = canonical(status.text)
        if (isOnlineLine(status)) greenValidator?.invoke(status) == true else isOfflineLine(text)
    }

    private fun nearRow(status: RosterLine, row: RosterLine, width: Int, height: Int): Boolean {
        val centerY = (status.top + status.bottom) / 2
        val x = status.left.toDouble() / width.coerceAtLeast(1)
        val delta = (centerY - row.bottom).toDouble() / height
        return status.top >= row.bottom - 3 && delta in 0.004..0.036 && x in 0.22..0.36
    }

    private fun isOnlineLine(line: RosterLine): Boolean = canonical(line.text).contains("온라인")

    private fun isOfflineLine(text: String): Boolean =
        Regex("\\d+\\s*(?:초|분|시간|일)\\s*전").containsMatchIn(text) ||
            Regex("\\d+\\s*(?:s|m|h|d)\\s*ago", RegexOption.IGNORE_CASE).containsMatchIn(text)

    private fun greenBands(bitmap: Bitmap): List<RosterLine> {
        val w=bitmap.width
        val h=bitmap.height
        val x=(w*.265).toInt()
        val width=(w*.085).toInt().coerceAtLeast(1)
        val y=(h*.28).toInt()
        val height=(h*.51).toInt().coerceAtLeast(1)
        val pixels=IntArray(width*height)
        bitmap.getPixels(pixels,0,width,x,y,width,height)
        val found=mutableListOf<RosterLine>()
        var start=-1
        var last=-1
        var mass=0
        for (i in 0..height) {
            var count=0
            if (i<height) for (j in 0 until width) {
                val c=pixels[i*width+j]
                val g=c ushr 8 and 255
                if (g>=80 && g>(c ushr 16 and 255)*1.45 && g>(c and 255)*1.35) count++
            }
            if (count>=max(2,width/15)) {
                if (start<0) start=i
                last=i
                mass+=count
            }
            if (start>=0 && (i==height || i-last>max(1,h/650))) {
                val bandHeight=last-start+1
                if (bandHeight.toDouble()/h in .003..0.019 && mass>width*bandHeight*.07)
                    found.add(RosterLine("온라인",x,y+start,x+width,y+last+1))
                start=-1
                mass=0
            }
        }
        return found
    }

    private fun hasGreenPixels(bitmap: Bitmap, line: RosterLine): Boolean {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return false
        val left = line.left.coerceIn(0, bitmap.width - 1)
        val right = line.right.coerceIn(left + 1, bitmap.width)
        val top = line.top.coerceIn(0, bitmap.height - 1)
        val bottom = line.bottom.coerceIn(top + 1, bitmap.height)
        var samples = 0
        var green = 0
        for (y in top until bottom step 2) for (x in left until right step 2) {
            val color = bitmap.getPixel(x, y)
            val r = android.graphics.Color.red(color)
            val g = android.graphics.Color.green(color)
            val b = android.graphics.Color.blue(color)
            samples++
            if (g >= 45 && g > r * 1.20 && g > b * 1.05) green++
        }
        return samples > 0 && green >= max(1, samples / 100)
    }

    private fun coalesceLines(raw: List<RosterLine>): List<RosterLine> {
        val result = ArrayList<RosterLine>()
        for (line in raw) {
            val index = result.indexOfFirst { overlapRatio(it, line) >= 0.55 }
            if (index < 0) result.add(line)
            else if (lineQuality(line) > lineQuality(result[index])) result[index] = line
        }
        return result
    }

    private fun overlapRatio(a: RosterLine, b: RosterLine): Double {
        val width = (min(a.right, b.right) - max(a.left, b.left)).coerceAtLeast(0)
        val height = (min(a.bottom, b.bottom) - max(a.top, b.top)).coerceAtLeast(0)
        val intersection = width.toDouble() * height
        val areaA = (a.right - a.left).coerceAtLeast(1).toDouble() * (a.bottom - a.top).coerceAtLeast(1)
        val areaB = (b.right - b.left).coerceAtLeast(1).toDouble() * (b.bottom - b.top).coerceAtLeast(1)
        return intersection / min(areaA, areaB)
    }

    private fun lineQuality(line: RosterLine): Int {
        val value = canonical(line.text)
        val statusBoost = if (value.contains("온라인") || isOfflineLine(value)) 100 else 0
        return statusBoost + value.count { it.isLetterOrDigit() }
    }

    private fun parseMemberCount(value: String): Pair<Int, Int>? {
        val match = Regex("(?<!\\d)(\\d{1,3})\\s*/\\s*(\\d{1,3})(?!\\d)").find(value) ?: return null
        val count = match.groupValues[1].toIntOrNull() ?: return null
        val total = match.groupValues[2].toIntOrNull() ?: return null
        return if (total in 1..999 && count in 0..total) count to total else null
    }

    private fun tokenFor(name: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(salt)
        return digest.digest(name.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    private fun canonical(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFC)
        .trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")

    private fun setProgress(
        state: State, total: Int?, message: String, frameRows: Int = 0, added: Int = 0, processingMs: Long = 0
    ): Progress {
        current = Progress(state, total, seenTokens.size, onlineTokens.size,
            frameRows, added, processingMs, message)
        return current
    }

    private fun timeout(elapsed: Long): Progress =
        setProgress(State.TIMED_OUT, totalExpected, "3분 제한에 도달했습니다. 현재 ${seenTokens.size}명까지 확인했습니다. 재검사로 이어가세요.", processingMs = elapsed)

    private fun clearState() {
        enabled = false
        generation++
        seenTokens.clear()
        onlineTokens.clear()
        pendingSightings.clear()
        pendingOnline.clear()
        previousViewport = emptySet()
        opponent = ""
        own = ""
        totalExpected = null
        headerStreak = 0
        completeStreak = 0
        salt.fill(0)
        salt = ByteArray(32).also(random::nextBytes)
    }

    @Synchronized
    override fun close() {
        stop()
        latin?.close()
        korean?.close()
    }

    companion object {
        internal val worker = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
            Thread({
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                task.run()
            },"roster-analysis").apply { isDaemon=true }
        }

        internal fun createForTests(maxDurationMs: Long = 180_000L): RosterScanner =
            RosterScanner(null, null, max(1_000L, maxDurationMs))

        fun create(maxDurationMs: Long = 180_000L): RosterScanner = RosterScanner(
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS),
            TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()),
            max(1_000L, maxDurationMs)
        )
    }
}

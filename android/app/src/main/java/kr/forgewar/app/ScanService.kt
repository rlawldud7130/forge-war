package kr.forgewar.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import java.util.Locale

/**
 * Reads resource counts while the user opens the game's screens one after another. It never taps or
 * scrolls. Pictures stay in memory, and only the numbers are kept.
 */
class ScanService : Service() {
    companion object {
        const val STOP = "kr.forgewar.SCAN_STOP"
        private const val CHANNEL = "forge-scan"
        private const val NOTIFY = 403
        private const val WIDTH = .54f
        /** These screens show their amount at the top left, where the window may have been dragged. Their tabs are at the bottom and stay visible. */
        private val COVERED = setOf(ResourceReader.Screen.SKILL, ResourceReader.Screen.PET, ResourceReader.Screen.TECH)
        private const val HIDE_MS = 2500L
        @Volatile var running = false
            private set
    }

    /** In the order the screens follow each other in the game: over the main screen, then the tabs from left to right. */
    private enum class Step(val label: String, val screen: ResourceReader.Screen, val hint: String = "읽는 중") {
        NAME("닉네임", ResourceReader.Screen.HOME),
        MOUNT("탈것 소환", ResourceReader.Screen.MOUNT),
        MOUNT_MERGE("탈것 합성", ResourceReader.Screen.MOUNT_MERGE, "모두 선택"),
        SKILL("스킬", ResourceReader.Screen.SKILL),
        PET("펫", ResourceReader.Screen.PET),
        PET_MERGE("펫 합성", ResourceReader.Screen.PET_MERGE, "모두 선택"),
        TECH("기술 트리", ResourceReader.Screen.TECH),
        MOUNT_BONUS("추가 탈것", ResourceReader.Screen.BONUS, "아래로"),
        EGG_BONUS("추가 알", ResourceReader.Screen.BONUS, "아래로"),
        SKILL_BONUS("스킬 소환", ResourceReader.Screen.BONUS, "아래로")
    }

    private val handler = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("resource-scan").apply { start() }
    private val worker = Handler(thread.looper)
    private val windows by lazy { getSystemService(WINDOW_SERVICE) as WindowManager }
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var korean: TextRecognizer? = null
    @Volatile private var destroyed = false
    @Volatile private var recognizing = false

    // Used on the worker thread only.
    private var buffer: Bitmap? = null
    private var pixels = IntArray(0)
    private var reading: ResourceReader.Reading? = null
    private var since = 0L
    private var saved: ResourceReader.Reading? = null
    private var nextText = 0L
    private var lastText: Any? = null

    private var overlay: LinearLayout? = null
    private lateinit var title: TextView
    private val rows = HashMap<Step, TextView>()
    /** The nickname is read once. While one is saved it is not part of the scan. */
    private val steps by lazy { Step.entries.filter { it != Step.NAME || Resources.name(this).isEmpty() } }
    private val done = HashMap<Step, String>()
    private var open: ResourceReader.Screen? = null
    private var place: (() -> Unit)? = null
    private var visit: ResourceReader.Screen? = null
    private val showAgain = Runnable { overlay?.visibility = View.VISIBLE }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "재화 스캔", NotificationManager.IMPORTANCE_LOW))
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFY, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(NOTIFY, notification())
        if (projection != null) return START_NOT_STICKY
        try {
            @Suppress("DEPRECATION") val data = requireNotNull(intent.getParcelableExtra<Intent>("projectionData"))
            begin(intent.getIntExtra("projectionCode", Activity.RESULT_CANCELED), data)
            running = true
            showOverlay()
        } catch (_: Exception) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun notification() = Notification.Builder(this, CHANNEL)
        .setContentTitle("재화 스캔 중")
        .setContentText("게임에서 화면을 하나씩 열어 주세요")
        .setSmallIcon(R.drawable.ic_score)
        .setOngoing(true)
        .addAction(Notification.Action.Builder(null, "끝내기", PendingIntent.getService(this, 1,
            Intent(this, ScanService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)).build())
        .build()

    private fun begin(code: Int, data: Intent) {
        val active = requireNotNull((getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).getMediaProjection(code, data))
        projection = active
        active.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { handler.post { if (!destroyed) stopSelf() } }
        }, worker)
        val (w, h) = if (Build.VERSION.SDK_INT >= 30) windows.maximumWindowMetrics.bounds.let { it.width() to it.height() }
        else android.util.DisplayMetrics().also { @Suppress("DEPRECATION") windows.defaultDisplay.getRealMetrics(it) }.let { it.widthPixels to it.heightPixels }
        val images = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        reader = images
        display = active.createVirtualDisplay("ForgeResourceScan", w, h, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, images.surface, null, worker)
        worker.post(loop)
    }

    private val loop = object : Runnable {
        override fun run() {
            if (destroyed) return
            runCatching { tick() }
            worker.postDelayed(this, 200)
        }
    }

    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        reader?.acquireLatestImage()?.use { image ->
            val plane = image.planes[0]
            val stride = plane.rowStride / plane.pixelStride
            val bitmap = buffer?.takeIf { it.width == stride && it.height == image.height }
                ?: Bitmap.createBitmap(stride, image.height, Bitmap.Config.ARGB_8888).also { buffer = it }
            bitmap.copyPixelsFromBuffer(plane.buffer)
            if (pixels.size != image.width * image.height) pixels = IntArray(image.width * image.height)
            bitmap.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
            val next = ResourceReader.read(ResourceReader.Pixels(image.width, image.height, pixels))
            if (next != reading) {
                reading = next
                since = now
            }
        }
        // An unchanged screen sends no new frame, so the last reading simply keeps ageing.
        val current = reading
        handler.post { show(current?.screen) }
        if (current == null || now - since < 400) return
        val step = Step.entries.first { it.screen == current.screen }
        if (current.screen == ResourceReader.Screen.BONUS) readBonus(now)
        else if (current.screen == ResourceReader.Screen.HOME) readName(now)
        else if (current != saved && (current.values.isNotEmpty() || current.rank != null)) {
            saved = current
            // Level and stars are read along the way. They are not a step of the list.
            current.rank?.let { Resources.addRank(this, current.screen, it) }
            if (current.values.isEmpty()) return
            val found = Resources.convert(current.values)
            Resources.add(this, found)
            mark(step, String.format(Locale.US, "%,d", found.values.first()))
            handler.post(showAgain)
        }
    }

    private fun mark(step: Step, text: String) = handler.post {
        done[step] = text
        show(open)
    }

    /** Text recognition for the few places that need it. It runs on the phone. Two equal results in a row count. */
    private fun <T : Any> recognize(now: Long, picture: Bitmap, parse: (List<Text.Line>) -> T?, use: (T) -> Unit) {
        nextText = now + 600
        recognizing = true
        val recognizer = korean ?: TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()).also { korean = it }
        recognizer.process(InputImage.fromBitmap(picture, 0)).addOnCompleteListener(RosterScanner.worker) { task ->
            val found = if (task.isSuccessful) parse(task.result?.textBlocks.orEmpty().flatMap { it.lines }) else null
            picture.recycle()
            if (found != null && found == lastText && !destroyed) use(found)
            lastText = found
            recognizing = false
        }
    }

    private fun readBonus(now: Long) {
        val source = buffer
        if (recognizing || now < nextText || source == null) return
        recognize(now, source.copy(Bitmap.Config.ARGB_8888, false), { Resources.bonuses(rows(it)).ifEmpty { null } }) { found ->
            Resources.add(this, found)
            val all = Resources.values(this)
            fun put(step: Step, extra: Resources.Field?, save: Resources.Field?) {
                if (found.keys.none { it == extra || it == save }) return
                mark(step, listOfNotNull(all[extra]?.let { "+$it%" }, all[save]?.let { "-$it%" }).joinToString("/"))
            }
            put(Step.MOUNT_BONUS, Resources.Field.MOUNT_EXTRA, Resources.Field.MOUNT_SAVE)
            put(Step.EGG_BONUS, Resources.Field.EGG_EXTRA, null)
            put(Step.SKILL_BONUS, null, Resources.Field.SKILL_SAVE)
        }
    }

    /** A label and its percentage can come back as separate lines, so lines at one height are joined. */
    private fun rows(lines: List<Text.Line>): List<String> {
        val rows = ArrayList<ArrayList<Pair<android.graphics.Rect, String>>>()
        for (line in lines) {
            val box = line.boundingBox ?: continue
            val row = rows.firstOrNull { kotlin.math.abs(it[0].first.centerY() - box.centerY()) < box.height() * .5 }
                ?: ArrayList<Pair<android.graphics.Rect, String>>().also { rows.add(it) }
            row.add(box to line.text)
        }
        return rows.map { row -> row.sortedBy { it.first.left }.joinToString(" ") { it.second } }
    }

    private fun readName(now: Long) {
        val source = buffer
        val image = reader
        if (Step.NAME !in steps || Step.NAME in done || recognizing || now < nextText || source == null || image == null) return
        val box = ResourceReader.name(ResourceReader.Pixels(image.width, image.height, pixels)) ?: return
        val part = Bitmap.createBitmap(source, box.left, box.top, box.right - box.left, box.bottom - box.top)
        // Small letters are read far better when enlarged.
        val large = Bitmap.createScaledBitmap(part, part.width * 3, part.height * 3, true)
        if (large !== part) part.recycle()
        recognize(now, large, { lines -> Resources.nickname(lines.map { it.text }) }) { found ->
            Resources.foundName(this, found)
            mark(Step.NAME, found)
        }
    }

    private fun showOverlay() {
        val c = this
        val box = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.panel(c, Ui.SLATE, 12f, 2f)
            setPadding(Ui.dp(c, 8f), Ui.dp(c, 6f), Ui.dp(c, 8f), Ui.dp(c, 8f))
        }
        title = OutlineText(c).apply { textSize = 14f; gravity = Gravity.CENTER; setPadding(0, Ui.dp(c, 4f), 0, Ui.dp(c, 4f)) }
        val part = { LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) }
        val head = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(title, part())
        head.addView(Ui.button(c, "끝내기") {
            startActivity(Intent(c, MainActivity::class.java).putExtra("tab", MainActivity.SCAN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            stopSelf()
        }.apply { textSize = 13f; minHeight = Ui.dp(c, 36f); minimumHeight = minHeight; setPadding(Ui.dp(c, 10f), 0, Ui.dp(c, 10f), Ui.dp(c, 4f)) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        box.addView(head, Ui.row())
        // The left column goes down to the pets. The tech tree and what is inside it fill the right one.
        val lists = LinearLayout(c)
        for (column in steps.partition { it < Step.TECH }.toList()) lists.addView(LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            for (step in column) addView(Ui.text(c, "", 11f, -1).also {
                it.setSingleLine()
                it.ellipsize = TextUtils.TruncateAt.END
                rows[step] = it
            }, Ui.row(top = Ui.dp(c, 1f)))
        }, part())
        box.addView(lists, Ui.row())
        val params = WindowManager.LayoutParams((resources.displayMetrics.widthPixels * WIDTH).toInt(), WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT)
        params.alpha = .92f
        place = OverlayOptions.draggable(box, title, params, windows, "scanMiddle")
        windows.addView(box, params)
        overlay = box
        show(null)
    }

    private fun show(screen: ResourceReader.Screen?) {
        val box = overlay ?: return
        // A bonus list runs under a window that was dragged down, so it waits at the top until everything there is read.
        val bonus = screen == ResourceReader.Screen.BONUS && steps.any { it.screen == screen && it !in done }
        val tag = when {
            bonus -> OverlayOptions.TOP
            // A window that was dragged to the top would cover the nickname, so it stays in the middle until that is known.
            Step.NAME in steps && Step.NAME !in done -> OverlayOptions.MIDDLE
            else -> null
        }
        if (tag != box.tag) {
            box.tag = tag
            place?.invoke()
        }
        if (screen != visit) {
            visit = screen
            handler.removeCallbacks(showAgain)
            // Out of the way for a moment at every visit, until the amount has been read.
            if (screen in COVERED && covers(box, screen)) {
                box.visibility = View.INVISIBLE
                handler.postDelayed(showAgain, HIDE_MS)
            } else showAgain.run()
        }
        open = screen
        val head = "재화 스캔 ${done.size}/${steps.size}"
        if (title.text.toString() != head) title.text = head
        for ((one, view) in rows) {
            val value = done[one]
            val text = when {
                value != null -> "✓ ${one.label} $value"
                one.screen == screen -> "▸ ${one.label} · ${one.hint}"
                else -> "· ${one.label}"
            }
            if (view.text.toString() != text) {
                view.text = text
                view.setTextColor(if (value != null) 0xff8df0a4.toInt() else if (one.screen == screen) Ui.GOLD else -1)
            }
        }
    }

    private fun covers(box: View, screen: ResourceReader.Screen?): Boolean {
        val at = IntArray(2).also(box::getLocationOnScreen)
        val width = resources.displayMetrics.widthPixels
        // The price of a pet is on a button in the middle of the screen, under the usual place of the window.
        return at[0] < width * .3f && (at[1] < width * .4f || screen == ResourceReader.Screen.PET)
    }

    override fun onDestroy() {
        destroyed = true
        handler.removeCallbacks(showAgain)
        running = false
        overlay?.let { runCatching { windows.removeView(it) } }
        overlay = null
        if (done.isNotEmpty()) {
            val app = applicationContext
            Thread { Resources.upload(app) { text -> handler.post { Toast.makeText(app, text, Toast.LENGTH_LONG).show() } } }.start()
        }
        display?.release()
        projection?.stop()
        worker.removeCallbacks(loop)
        worker.post {
            reader?.close()
            korean?.close()
            thread.quitSafely()
        }
        super.onDestroy()
    }
}

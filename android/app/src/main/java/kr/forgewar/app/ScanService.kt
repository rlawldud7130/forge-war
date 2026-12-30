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
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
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
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Reads resource counts while the user opens the game's screens one after another. It never taps or
 * scrolls. Pictures stay in memory, and only the numbers are kept.
 */
class ScanService : Service() {
    companion object {
        const val STOP = "kr.forgewar.SCAN_STOP"
        private const val CHANNEL = "forge-scan"
        private const val NOTIFY = 403
        /** Narrow enough to leave the summon buttons free, which begin at a third of the screen. */
        private const val WIDTH = .325f
        private const val ALPHA = .92f
        private const val DONE = 0xff7df09a.toInt()
        private const val FAILED = 0xffff9a9e.toInt()
        /** Backgrounds of a step: still to come, read, and on the open screen. */
        private const val WAITING = 0xff1b2436.toInt()
        private const val READ = 0xff147a32.toInt()
        private val BACKS = listOf(Ui.SLATE, WAITING, READ, Ui.GOLD)
        private val MOUNT_FIELDS = setOf(Resources.Field.MOUNT_EXTRA, Resources.Field.MOUNT_SAVE)
        private val SKILL_FIELDS = setOf(Resources.Field.EGG_EXTRA, Resources.Field.SKILL_SAVE)
        @Volatile var running = false
            private set
    }

    /** In the order the screens follow each other in the game: over the main screen, then the tabs from left to right. */
    private enum class Step(val label: String, val screen: ResourceReader.Screen, val icon: Int, val hint: String = label) {
        NAME("닉네임", ResourceReader.Screen.HOME, R.drawable.g_table),
        MOUNT("탈것 소환", ResourceReader.Screen.MOUNT, R.drawable.g_mount),
        MOUNT_MERGE("탈것 합성", ResourceReader.Screen.MOUNT_MERGE, R.drawable.g_shoe, "모두 선택"),
        SKILL("스킬", ResourceReader.Screen.SKILL, R.drawable.g_ticket),
        PET("펫", ResourceReader.Screen.PET, R.drawable.g_egg),
        PET_MERGE("펫 합성", ResourceReader.Screen.PET_MERGE, R.drawable.g_pet, "모두 선택"),
        TECH("녹색 물약", ResourceReader.Screen.TECH, R.drawable.g_potion),
        MOUNT_BONUS("추가 탈것", ResourceReader.Screen.BONUS, R.drawable.g_mount),
        EGG_BONUS("추가 알", ResourceReader.Screen.BONUS, R.drawable.g_egg),
        SKILL_BONUS("스킬 소환", ResourceReader.Screen.BONUS, R.drawable.g_ticket)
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
    private var cover: ResourceReader.Cover? = null
    private var image: ResourceReader.Pixels? = null

    private var overlay: LinearLayout? = null
    private val headings = ArrayList<TextView>()
    private val rows = HashMap<Step, TextView>()
    /** The nickname is read once. While one is saved it is not part of the scan. */
    private val steps by lazy { Step.entries.filter { it != Step.NAME || Resources.name(this).isEmpty() } }
    private val done: MutableMap<Step, String> = ConcurrentHashMap()
    private var open: ResourceReader.Screen? = null
    private var openCovered = false
    /** What the last ticks saw. The window's text follows only when that stays the same for a while. */
    private var seen: Pair<ResourceReader.Screen?, Boolean> = null to false
    private var seenAt = 0L
    private enum class Sent { SENDING, DONE, FAILED }
    private var sent: Sent? = null
    private var sentValues: Map<Resources.Field, Long>? = null
    private var tries = 0
    @Volatile private var frame: ResourceReader.Box? = null
    @Volatile private var held = false
    /** What the open bonus list has shown so far. */
    private val listed = Collections.synchronizedSet(HashSet<Resources.Field>())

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
        var fresh = false
        reader?.acquireLatestImage()?.use { image ->
            val plane = image.planes[0]
            val stride = plane.rowStride / plane.pixelStride
            val bitmap = buffer?.takeIf { it.width == stride && it.height == image.height }
                ?: Bitmap.createBitmap(stride, image.height, Bitmap.Config.ARGB_8888).also { buffer = it }
            bitmap.copyPixelsFromBuffer(plane.buffer)
            if (pixels.size != image.width * image.height) pixels = IntArray(image.width * image.height)
            bitmap.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
            this.image = ResourceReader.Pixels(image.width, image.height, pixels)
            fresh = true
        }
        val window = frame?.let { ResourceReader.Cover(it, BACKS, ALPHA.toDouble()) }
        val moved = window != cover
        cover = window
        // A moved window changes what may be read, also when no new picture follows.
        if (fresh || moved) {
            val next = image?.let { ResourceReader.read(it, window) }
            if (next != reading || moved) {
                reading = next
                since = now
            }
        }
        // An unchanged screen sends no new frame, so the last reading simply keeps ageing.
        val current = reading
        if (current?.screen != ResourceReader.Screen.BONUS) listed.clear()
        handler.post { look(current?.screen, current?.covered == true) }
        // Until its place is known, a number under the window could be misread.
        if (current == null || held || window == null) return
        // What is still missing may only be on its way. Zero has to stay a little longer than a number.
        val settle = if (current.complete && current.values.values.none { it == 0L }) 400 else 1200
        if (now - since < settle) return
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
            // The price of an egg hardly changes. The last known one will do when the window covers it.
            if (!current.complete && current.covered && Resources.Field.EGG_COST !in Resources.values(this)) return
            mark(step, String.format(Locale.US, "%,d", found.values.first()))
        }
    }

    private fun mark(step: Step, text: String) = handler.post {
        done[step] = text
        show()
        register()
    }

    /**
     * With both columns done the numbers go to the table by themselves, and the scan ends after that.
     * With only one of them done the user ends it, which sends what was read and leaves the rest alone.
     */
    private fun register() {
        if (destroyed || steps.any { it !in done } || Resources.values(this) == sentValues) return
        tries = 0
        handler.removeCallbacks(send)
        handler.removeCallbacks(finish)
        // Items may still be getting selected in a merge list.
        val merging = open == ResourceReader.Screen.PET_MERGE || open == ResourceReader.Screen.MOUNT_MERGE
        handler.postDelayed(send, if (merging) 4000 else 1500)
    }

    private val send = Runnable { send() }
    private val finish = Runnable { if (!destroyed) stopSelf() }

    private fun send() {
        if (destroyed || sent == Sent.SENDING) return
        val values = Resources.values(this)
        val app = applicationContext
        sent = Sent.SENDING
        show()
        Thread {
            var message = ""
            val fine = Resources.upload(app) { message = it }
            handler.post {
                if (message.isNotEmpty()) Toast.makeText(app, message, Toast.LENGTH_LONG).show()
                if (destroyed) return@post
                sent = if (fine) Sent.DONE else Sent.FAILED
                if (fine) {
                    sentValues = values
                    // A number changed meanwhile goes up first.
                    if (Resources.values(this) == values) handler.postDelayed(finish, 2000) else register()
                } else if (++tries < 3) handler.postDelayed(send, 10_000)
                show()
            }
        }.start()
    }

    /** Text recognition for the few places that need it. It runs on the phone. Two equal results in a row count. */
    private fun <T : Any> recognize(now: Long, picture: Bitmap, parse: (List<Text.Line>) -> T?, use: (T) -> Unit) {
        nextText = now + 350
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
        // Everything this list has was read.
        if (listed.containsAll(MOUNT_FIELDS) || listed.containsAll(SKILL_FIELDS)) return
        if (recognizing || now < nextText || source == null) return
        val window = cover?.box
        recognize(now, source.copy(Bitmap.Config.ARGB_8888, false), { Resources.bonuses(rows(it, window)).ifEmpty { null } }) { found ->
            Resources.add(this, found)
            listed.addAll(found.keys)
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

    /**
     * A label and its percentage can come back as separate lines, so lines at one height are joined.
     * Whatever touches the progress window is its own text or may be cut off, so it does not count.
     */
    private fun rows(lines: List<Text.Line>, window: ResourceReader.Box?): List<String> {
        val gap = (image?.w ?: 0) / 50
        val rows = ArrayList<ArrayList<Pair<android.graphics.Rect, String>>>()
        for (line in lines) {
            val box = line.boundingBox ?: continue
            if (window?.touches(ResourceReader.Box(box.left - gap, box.top - gap, box.right + gap, box.bottom + gap)) == true) continue
            val row = rows.firstOrNull { kotlin.math.abs(it[0].first.centerY() - box.centerY()) < box.height() * .5 }
                ?: ArrayList<Pair<android.graphics.Rect, String>>().also { rows.add(it) }
            row.add(box to line.text)
        }
        return rows.map { row -> row.sortedBy { it.first.left }.joinToString(" ") { it.second } }
    }

    private fun readName(now: Long) {
        val source = buffer
        val image = image
        if (reading?.covered == true || Step.NAME !in steps || Step.NAME in done || recognizing || now < nextText || source == null || image == null) return
        val box = ResourceReader.name(image) ?: return
        val part = Bitmap.createBitmap(source, box.left, box.top, box.right - box.left, box.bottom - box.top)
        // Small letters are read far better when enlarged.
        val large = Bitmap.createScaledBitmap(part, part.width * 3, part.height * 3, true)
        if (large !== part) part.recycle()
        recognize(now, large, { lines -> Resources.nickname(lines.map { it.text }) }) { found ->
            Resources.foundName(this, found)
            mark(Step.NAME, found)
        }
    }

    /** A sign from another font would otherwise make its line higher, and the whole window with it. */
    private fun steady(view: TextView) { if (Build.VERSION.SDK_INT >= 28) view.isFallbackLineSpacing = false }

    /** One narrow strip with both groups below each other. All sizes follow its width, not the font setting. */
    private fun showOverlay() {
        val c = this
        val metrics = resources.displayMetrics
        val width = minOf(Ui.dp(c, 117f), (metrics.widthPixels * WIDTH).toInt())
        val unit = width / 117f
        fun size(n: Float) = (n * unit + .5f).toInt()
        fun text(view: TextView, n: Float) {
            view.setSingleLine()
            view.includeFontPadding = false
            steady(view)
            view.setTextSize(TypedValue.COMPLEX_UNIT_PX, n * unit)
        }
        val box = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.panel(c, Ui.SLATE, 13f, 2.5f)
            setPadding(size(7f), size(6f), size(7f), size(7f))
        }
        val (goods, tech) = steps.partition { it < Step.TECH }
        for ((name, group) in listOf("재화 등록" to goods, "기술 등록" to tech)) {
            box.addView(OutlineText(c).apply {
                text = name
                outline = 2.4f
                text(this, 12.5f)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(size(2f), 0, 0, 0)
                headings.add(this)
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, size(17f)))
            for (step in group) {
                val row = FrameLayout(c)
                val label = Ui.text(c, "", 10f, Color.WHITE).apply {
                    text(this, 10.5f)
                    ellipsize = TextUtils.TruncateAt.END
                    background = GradientDrawable().apply { cornerRadius = size(7f).toFloat() }
                    setPadding(size(13f), 0, size(6f), 0)
                }
                row.addView(label, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, size(14.5f), Gravity.CENTER_VERTICAL).apply { leftMargin = size(8f) })
                row.addView(Ui.icon(c, step.icon, 18f), FrameLayout.LayoutParams(size(17f), size(17f), Gravity.CENTER_VERTICAL))
                rows[step] = label
                box.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, size(18f)))
            }
        }
        box.addView(Ui.button(c, "끝내기", Ui.RED) {
            startActivity(Intent(c, MainActivity::class.java).putExtra("tab", MainActivity.SCAN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            stopSelf()
        }.apply { text(this, 12.5f); gravity = Gravity.CENTER; minHeight = 0; minimumHeight = 0; setPadding(0, 0, 0, size(3f)) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, size(27f)).apply { topMargin = size(3f) })
        val params = WindowManager.LayoutParams(width, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT)
        params.alpha = ALPHA
        OverlayOptions.draggable(box, box, params, windows, "scanStrip")
        windows.addView(box, params)
        overlay = box
        show()
    }

    /** Runs with every tick. A screen that is only passing by does not change the window. */
    private fun look(screen: ResourceReader.Screen?, covered: Boolean) {
        val box = overlay ?: return
        val at = IntArray(2).also(box::getLocationOnScreen)
        frame = if (box.width > 0) ResourceReader.Box(at[0], at[1], at[0] + box.width, at[1] + box.height) else null
        held = box.tag == OverlayOptions.HELD
        val now = SystemClock.elapsedRealtime()
        val next = screen to covered
        if (next != seen) {
            seen = next
            seenAt = now
        }
        if (now - seenAt < if (screen == null) 2000 else 500) return
        if (open == screen && openCovered == covered) return
        open = screen
        openCovered = covered
        show()
    }

    /** Only words and colors change here. The window stays visible, in its place and at its size. */
    private fun show() {
        if (overlay == null) return
        // Green headings mean that the table has the numbers, red ones that it failed.
        val color = when (sent) { Sent.DONE -> DONE; Sent.FAILED -> FAILED; else -> Color.WHITE }
        for (one in headings) if (one.currentTextColor != color) one.setTextColor(color)
        for ((one, view) in rows) {
            val value = done[one]
            val here = one.screen == open
            val text = value ?: if (here && openCovered) "창 옮기기" else if (here) one.hint else one.label
            val back = if (value != null) READ else if (here) Ui.GOLD else WAITING
            if (view.text.toString() == text && view.tag == back) continue
            view.tag = back
            view.text = text
            view.contentDescription = "${one.label} $text"
            view.gravity = Gravity.CENTER_VERTICAL or if (value != null) Gravity.END else Gravity.START
            view.setTextColor(if (value != null) Color.WHITE else if (here) Ui.INK else 0xffc3cddb.toInt())
            (view.background as GradientDrawable).setColor(back)
        }
    }

    override fun onDestroy() {
        destroyed = true
        running = false
        handler.removeCallbacks(send)
        handler.removeCallbacks(finish)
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

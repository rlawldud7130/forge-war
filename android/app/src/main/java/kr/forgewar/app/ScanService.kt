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
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.google.mlkit.vision.common.InputImage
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
        @Volatile var running = false
            private set
    }

    private enum class Step(val label: String, val screen: ResourceReader.Screen, val hint: String = "읽는 중") {
        SKILL("스킬", ResourceReader.Screen.SKILL),
        PET("펫", ResourceReader.Screen.PET),
        TECH("기술 트리", ResourceReader.Screen.TECH),
        BONUS("힘 총 보너스", ResourceReader.Screen.BONUS, "맨 아래로"),
        MOUNT("탈것 소환", ResourceReader.Screen.MOUNT),
        PET_MERGE("펫 합성", ResourceReader.Screen.PET_MERGE, "모두 선택"),
        MOUNT_MERGE("탈것 합성", ResourceReader.Screen.MOUNT_MERGE, "모두 선택")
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

    private var overlay: LinearLayout? = null
    private lateinit var title: TextView
    private val rows = HashMap<Step, TextView>()
    private val done = HashMap<Step, String>()
    private var open: Step? = null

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
        val step = Step.entries.firstOrNull { it.screen == current?.screen }
        handler.post { show(step) }
        if (current == null || step == null || now - since < 400) return
        if (step == Step.BONUS) {
            readBonus(now)
        } else if (current != saved && current.values.isNotEmpty()) {
            saved = current
            keep(step, Resources.convert(current.values))
        }
    }

    private fun keep(step: Step, found: Map<Resources.Field, Long>) {
        Resources.add(this, found)
        val text = String.format(Locale.US, "%,d", found.values.first())
        handler.post {
            done[step] = text + if (step == Step.BONUS) "%" else ""
            show(open)
        }
    }

    /** Only this list needs real text recognition. It runs on the phone. */
    private fun readBonus(now: Long) {
        if (recognizing || now < nextText) return
        val source = buffer ?: return
        nextText = now + 700
        recognizing = true
        val copy = source.copy(Bitmap.Config.ARGB_8888, false)
        val recognizer = korean ?: TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()).also { korean = it }
        recognizer.process(InputImage.fromBitmap(copy, 0)).addOnCompleteListener(RosterScanner.worker) { task ->
            val lines = if (task.isSuccessful) task.result?.textBlocks.orEmpty().flatMap { block -> block.lines.map { it.text } } else emptyList()
            copy.recycle()
            recognizing = false
            Resources.mountExtra(lines)?.let { if (!destroyed) keep(Step.BONUS, mapOf(Resources.Field.MOUNT_EXTRA to it)) }
        }
    }

    private fun showOverlay() {
        val c = this
        val box = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.panel(c, Ui.SLATE, 12f, 2f)
            setPadding(Ui.dp(c, 8f), Ui.dp(c, 6f), Ui.dp(c, 8f), Ui.dp(c, 8f))
        }
        title = OutlineText(c).apply { textSize = 14f; gravity = Gravity.CENTER; setPadding(0, Ui.dp(c, 4f), 0, Ui.dp(c, 6f)) }
        box.addView(title, Ui.row())
        for (step in Step.entries) box.addView(Ui.text(c, "", 12f, -1).also { rows[step] = it }, Ui.row(top = Ui.dp(c, 2f)))
        box.addView(Ui.button(c, "끝내기") {
            startActivity(Intent(c, MainActivity::class.java).putExtra("tab", MainActivity.SCAN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            stopSelf()
        }.apply { textSize = 14f; minHeight = Ui.dp(c, 44f) }, Ui.row(top = Ui.dp(c, 8f)))
        val params = WindowManager.LayoutParams(Ui.dp(c, 126f), WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT)
        params.alpha = .92f
        OverlayOptions.draggable(box, title, params, windows, "scan")
        windows.addView(box, params)
        overlay = box
        show(null)
    }

    private fun show(step: Step?) {
        if (overlay == null) return
        open = step
        val head = "재화 스캔 ${done.size}/${Step.entries.size}"
        if (title.text.toString() != head) title.text = head
        for ((one, view) in rows) {
            val value = done[one]
            val text = when {
                value != null -> "✓ ${one.label} $value"
                one == step -> "▸ ${one.label} · ${one.hint}"
                else -> "· ${one.label}"
            }
            if (view.text.toString() != text) {
                view.text = text
                view.setTextColor(if (value != null) 0xff8df0a4.toInt() else if (one == step) Ui.GOLD else -1)
            }
        }
    }

    override fun onDestroy() {
        destroyed = true
        running = false
        overlay?.let { runCatching { windows.removeView(it) } }
        overlay = null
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

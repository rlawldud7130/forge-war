package kr.forgewar.app

import android.content.Context
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.View
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.roundToInt

/** Position is relative to the usable display. Only a completed drag is persisted. */
object OverlayOptions {
    /** Set as a window's tag to keep it at the top edge until the tag is removed. */
    const val TOP = "top"
    /** The same for the top right corner. */
    const val RIGHT = "right"
    private fun prefs(c: Context) = c.getSharedPreferences("overlay", Context.MODE_PRIVATE)
    private fun Context.dp(n: Int) = (resources.displayMetrics.density * n).roundToInt()
    /** The result puts the window back in its place, for example after its tag has changed. */
    @Suppress("ClickableViewAccessibility")
    fun draggable(window: View, handle: View, params: WindowManager.LayoutParams, wm: WindowManager, key: String): () -> Unit {
        val c = window.context
        val p = prefs(c)
        val slop = ViewConfiguration.get(c).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var initialX = 0
        var initialY = 0
        var pointer = -1
        var moving = false
        val xKey = key + "DragX"
        val yKey = key + "DragY"

        // LayoutParams uses the available frame when FLAG_LAYOUT_IN_SCREEN is absent.
        @Suppress("RtlHardcoded")
        params.gravity = Gravity.TOP or Gravity.LEFT
        params.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        fun limits(): Pair<Int,Int> {
            if (Build.VERSION.SDK_INT >= 30) {
                val metrics = wm.currentWindowMetrics
                val safe = metrics.windowInsets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                return (metrics.bounds.width() - safe.left - safe.right - window.width).coerceAtLeast(0) to
                    (metrics.bounds.height() - safe.top - safe.bottom - window.height).coerceAtLeast(0)
            }
            val screen = c.resources.displayMetrics
            return (screen.widthPixels - window.width).coerceAtLeast(0) to
                (screen.heightPixels - window.height).coerceAtLeast(0)
        }
        fun move(x: Int, y: Int, bounds: Pair<Int,Int>) {
            val nx = x.coerceIn(0,bounds.first)
            val ny = y.coerceIn(0,bounds.second)
            if (nx == params.x && ny == params.y) return
            params.x = nx
            params.y = ny
            if (window.isAttachedToWindow) wm.updateViewLayout(window, params)
        }
        fun restore() {
            val bounds = limits()
            val x = if (window.tag == RIGHT) bounds.first
                else (bounds.first * p.getFloat(xKey,when(key) { "status" -> 0f
                    // On a short screen the merge windows reach up to the left corner.
                    "scanLeft" -> c.resources.displayMetrics.let { if (it.heightPixels < it.widthPixels * 1.95f) 1f else 0f }
                    "score" -> 1f; else -> .5f })).roundToInt()
            val y = when {
                window.tag == TOP || window.tag == RIGHT -> 0
                p.contains(yKey) -> (bounds.second * p.getFloat(yKey,0f)).roundToInt()
                // Above the score digits, which must stay readable for the capture.
                key == "command" -> (bounds.second * .96f).roundToInt()
                else -> 0
            }
            move(x, y, bounds)
        }
        restore()
        window.addOnLayoutChangeListener { _, l,t,r,b,oldL,oldT,oldR,oldB ->
            if (pointer == -1 && (r-l != oldR-oldL || b-t != oldB-oldT)) restore()
        }
        handle.setOnTouchListener { _, e ->
            when(e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pointer = e.getPointerId(0)
                    downX = e.rawX
                    downY = e.rawY
                    initialX = params.x
                    initialY = params.y
                    moving = false
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                    pointer = -1
                    moving = false
                    restore()
                }
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                    if (pointer < 0 || e.getPointerId(0) != pointer) return@setOnTouchListener true
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (dx*dx + dy*dy > slop*slop) moving = true
                    if (moving) {
                        val bounds = limits()
                        move(initialX + dx.roundToInt(), initialY + dy.roundToInt(), bounds)
                        if (e.actionMasked == MotionEvent.ACTION_UP) {
                            val edit = p.edit()
                            if (bounds.first > 0) edit.putFloat(xKey, params.x.toFloat()/bounds.first)
                            if (bounds.second > 0) edit.putFloat(yKey, params.y.toFloat()/bounds.second)
                            edit.apply()
                        }
                    }
                    if (e.actionMasked == MotionEvent.ACTION_UP) {
                        pointer = -1
                        moving = false
                        restore()
                    }
                }
            }
            true
        }
        return ::restore
    }

    fun opacity(c: Context) = prefs(c).getInt("opacity", 78).coerceIn(25, 78) / 100f

    fun scoreWidth(c: Context): Int {
        val p = prefs(c)
        val wanted = if (p.getBoolean("compact", false)) 160 else p.getInt("size", 14) * 15
        return c.dp(wanted).coerceAtMost(c.resources.displayMetrics.widthPixels - c.dp(6))
    }

    internal fun score(c: Context, params: WindowManager.LayoutParams, view: ScoreOverlay) {
        val p = prefs(c)
        params.alpha = opacity(c)
        params.width = scoreWidth(c)
        view.scale(p.getInt("size", 14).toFloat(), p.getBoolean("compact", false))
    }

    fun command(c: Context, params: WindowManager.LayoutParams) {
        val screen = c.resources.displayMetrics
        params.width = (screen.widthPixels * .85f).roundToInt().coerceAtMost(c.dp(400))
    }

    fun controls(c: Context, apply: () -> Unit): View {
        val p = prefs(c)
        val root = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        val section = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(c.dp(6),0,c.dp(6),c.dp(8))
        }
        root.addView(Ui.button(c, "수신 창 모양 ▾", Ui.SLATE_LIGHT) {}.apply {
            setOnClickListener {
                val opening = section.visibility != View.VISIBLE
                section.visibility = if (opening) View.VISIBLE else View.GONE
                text = if (opening) "수신 창 모양 ▴" else "수신 창 모양 ▾"
            }
        })
        root.addView(section)
        section.addView(CheckBox(c).apply {
            text = "점수판 축소"
            setTextColor(Ui.INK)
            typeface = Ui.font(c)
            isChecked = p.getBoolean("compact", false)
            setOnCheckedChangeListener { _, checked ->
                p.edit().putBoolean("compact", checked).apply()
                apply()
            }
        })
        fun slider(key: String, title: String, low: Int, high: Int, initial: Int, unit: String = "%") {
            val caption = TextView(c).apply { textSize = 14f; setTextColor(Ui.INK); typeface = Ui.font(c) }
            val bar = SeekBar(c)
            fun show(v: Int) {
                val value = "$v$unit"
                caption.text = "$title   $value"
                bar.contentDescription = title
            }
            bar.max = high - low
            bar.progress = p.getInt(key, initial).coerceIn(low, high) - low
            bar.minimumHeight = c.dp(36)
            show(bar.progress + low)
            bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seek: SeekBar, value: Int, user: Boolean) {
                    show(value + low)
                    if (user) p.edit().putInt(key, value + low).apply()
                }
                override fun onStartTrackingTouch(seek: SeekBar) {}
                override fun onStopTrackingTouch(seek: SeekBar) { apply() }
            })
            section.addView(caption)
            section.addView(bar)
        }
        slider("size","글자 크기",12,24,14," sp")
        slider("opacity","불투명도",25,78,78)
        section.addView(Ui.button(c, "창 위치 초기화", Ui.SLATE_LIGHT) {
                p.edit().remove("statusDragX").remove("statusDragY").remove("scoreDragX").remove("scoreDragY")
                    .remove("commandDragX").remove("commandDragY").remove("scanLeftDragX").remove("scanLeftDragY").apply()
                apply()
        })
        return root
    }
}

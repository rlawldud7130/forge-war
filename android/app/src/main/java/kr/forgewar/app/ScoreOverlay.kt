package kr.forgewar.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sqrt

/** Receiver window. The whole window turns yellow or red while an order is active. */
internal class ScoreOverlay(c: Context) : LinearLayout(c) {
    enum class Order {
        NONE, HOLD, FIRE;

        companion object {
            fun of(command: JSONObject?) = when (command?.optString("action")) {
                "fire" -> FIRE
                "hold" -> HOLD
                else -> NONE
            }
        }
    }

    private val density = resources.displayMetrics.density
    private fun dp(n: Float) = (density * n).toInt()
    private val command = TextView(c).apply {
        gravity = Gravity.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        includeFontPadding = false
        setSingleLine(true)
    }
    private val enemy = TextView(c).apply { gravity = Gravity.CENTER; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD); includeFontPadding = false; maxLines = 2 }
    /** The order and the opponent count share one row, so the window stays short. */
    private val headline = LinearLayout(c).apply {
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        addView(command, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(enemy, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(4f); rightMargin = dp(4f) })
    }
    private val author = TextView(c).apply { gravity = Gravity.CENTER; textSize = 11f; includeFontPadding = false; setSingleLine(true); visibility = View.GONE }
    private val bar = WarBar(c)
    private val stats = TextView(c).apply { gravity = Gravity.CENTER; includeFontPadding = false; setTextColor(0xffc6d3e2.toInt()); text = "연결 중" }
    /** The game's own icon, shown only while the game is not on the screen. */
    private val game = ImageView(c).apply {
        visibility = View.GONE
        contentDescription = "포지마스터 열기"
        setPadding(dp(3f), dp(3f), dp(3f), dp(3f))
    }
    private val footer = LinearLayout(c).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(game, LayoutParams(dp(46f), dp(46f)))
        addView(stats, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
    }
    private var fontSize = 14f
    var order = Order.NONE
        private set

    init {
        orientation = VERTICAL
        setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
        setBackgroundColor(IDLE)
        val full = { height: Int -> LayoutParams(LayoutParams.MATCH_PARENT, height) }
        addView(headline, full(LayoutParams.WRAP_CONTENT))
        addView(author, full(LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(3f) })
        addView(bar, full(dp(30f)))
        addView(footer, full(LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3f) })
    }

    fun offerGame(icon: Drawable?, open: () -> Unit) {
        game.setImageDrawable(icon)
        game.visibility = if (icon == null) View.GONE else View.VISIBLE
        game.setOnClickListener { open() }
    }

    fun scale(size: Float, compact: Boolean) {
        fontSize = size
        command.textSize = if (compact) 20f else size * 2.05f
        enemy.textSize = if (compact) 11f else size * .95f
        stats.textSize = if (compact) 9f else size * .75f
        bar.layoutParams = bar.layoutParams.apply { height = dp(if (compact) 24f else size * 2.1f) }
    }

    /** [tight] keeps the window above the game's score digits while this phone is also sending. */
    fun show(state: JSONObject, connected: Boolean, serverNow: Long, tight: Boolean) {
        val order = state.optJSONObject("command")
        this.order = if (connected) Order.of(order) else Order.NONE
        val active = this.order != Order.NONE
        val ink = if (this.order == Order.HOLD) 0xff17120a.toInt() else -1
        setBackgroundColor(when (this.order) { Order.FIRE -> 0xffe01b2d.toInt(); Order.HOLD -> 0xffffc400.toInt(); else -> IDLE })
        headline.visibility = if (active) View.VISIBLE else View.GONE
        val online = state.optJSONObject("online")
        enemy.text = "적 온라인\n" + if (online != null) "${online.optInt("online")}/${online.optInt("total")}" else "미확인"
        enemy.setTextColor(ink)
        command.text = if (this.order == Order.FIRE) "발사!" else "발사 대기"
        command.setTextColor(ink)
        author.visibility = if (active && !tight) View.VISIBLE else View.GONE
        if (active && order != null) author.text = "${order.optString("by", "간부")} · ${ago(serverNow - order.optLong("at"))}"
        author.setTextColor(ink)

        val score = state.optJSONObject("score")
        bar.set(score?.optLong("left") ?: -1, score?.optLong("right") ?: -1)
        val lines = ArrayList<String>()
        if (!connected) lines.add("연결 끊김 · 다시 연결 중")
        if (score != null && connected && !state.optBoolean("live")) lines.add("마지막 점수 · ${ago(serverNow - state.optLong("lastSeen"))}")
        if (connected) lines.add("송신자 ${state.optInt("active")} · ${score?.optLong("delayMs") ?: 0}ms")
        lines.add(PresenceTrend.summary().ifEmpty { "적 온라인 미확인" })
        stats.text = lines.joinToString("\n")
        stats.setTextColor(if (active) ink else 0xffc6d3e2.toInt())
        stats.visibility = if (active && tight) View.GONE else View.VISIBLE
    }

    private fun ago(ms: Long): String {
        val seconds = (ms / 1000).coerceAtLeast(0)
        return if (seconds < 2) "방금" else if (seconds < 60) "${seconds}초 전" else if (seconds < 3600) "${seconds / 60}분 전" else "${seconds / 3600}시간 전"
    }

    companion object {
        private const val IDLE = 0xff09111e.toInt()

        /** Same rule as the web board: a small lead leans visibly, while the printed numbers stay exact. */
        fun share(left: Long, right: Long): Float {
            val sum = (left + right).toDouble()
            val lead = (left - right).toDouble()
            if (sum <= 0 || lead == 0.0) return .5f
            return ((50 + sign(lead) * min(36.0, 6 + 50 * sqrt(abs(lead) / sum))) / 100).toFloat()
        }
    }
}

/** Blue and red shares with both scores and the gap between them. */
private class WarBar(c: Context) : View(c) {
    private val density = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
    private val box = RectF()
    private var left = -1L
    private var right = -1L

    fun set(l: Long, r: Long) {
        if (l == left && r == right) return
        left = l
        right = r
        contentDescription = if (l < 0) "점수 없음" else "아군 $l, 적 $r, 격차 ${abs(l - r)}"
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val known = left >= 0 && right >= 0
        val lead = if (known) left.compareTo(right) else 0
        val split = w * if (known) ScoreOverlay.share(left, right) else .5f
        fill.color = if (lead > 0) 0xff7c2830.toInt() else if (lead < 0) 0xffe43a4a.toInt() else 0xffc93644.toInt()
        canvas.drawRect(0f, 0f, w, h, fill)
        fill.color = if (lead > 0) 0xff0d83ee.toInt() else if (lead < 0) 0xff164a7c.toInt() else 0xff1273cc.toInt()
        canvas.drawRect(0f, 0f, split, h, fill)
        fill.color = 0xff080d14.toInt()
        canvas.drawRect(split - density, 0f, split + density, h, fill)

        val a = if (known) format(left) else "—"
        val b = if (known) format(right) else "—"
        val gap = if (known) format(abs(left - right)) else "—"
        val pad = 5 * density
        text.textSize = h * .56f
        // Digits get smaller together until everything fits on a narrow window.
        val needed = 2 * maxOf(text.measureText(a), text.measureText(b)) + text.measureText(gap) * .86f + pad * 5
        if (needed > w) text.textSize *= w / needed
        val size = text.textSize
        text.textSize = size * .86f
        val chip = text.measureText(gap) + pad * 1.6f
        box.set((w - chip) / 2, h * .17f, (w + chip) / 2, h * .83f)
        canvas.drawRoundRect(box, 4 * density, 4 * density, fill)
        text.color = if (lead > 0) 0xff63b5ff.toInt() else if (lead < 0) 0xffff7d88.toInt() else -1
        line(canvas, gap, w / 2, h)
        text.textSize = size
        text.color = -1
        text.setShadowLayer(2 * density, 0f, density, 0xaa000000.toInt())
        line(canvas, a, (w - chip) / 4, h)
        line(canvas, b, w - (w - chip) / 4, h)
        text.clearShadowLayer()
    }

    private fun line(canvas: Canvas, value: String, x: Float, h: Float) =
        canvas.drawText(value, x, h / 2 - (text.ascent() + text.descent()) / 2, text)

    private fun format(value: Long) = String.format(Locale.US, "%,d", value)
}

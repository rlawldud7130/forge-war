package kr.forgewar.app

import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Shared look of the app: thick dark outlines, flat colors, raised buttons and a rounded font. */
internal object Ui {
    const val INK = 0xff0b0f14.toInt()
    const val TEAL = 0xff1fa3ad.toInt()
    const val SLATE = 0xff3d4c63.toInt()
    const val SLATE_LIGHT = 0xff7183a0.toInt()
    const val BLUE = 0xff00a2ff.toInt()
    const val RED = 0xfffa595f.toInt()
    const val GOLD = 0xffffc21a.toInt()
    const val MUTED = 0xff5b6675.toInt()
    const val GREEN = 0xff14803a.toInt()
    const val DANGER = 0xffb3141f.toInt()

    private var face: Typeface? = null

    fun font(c: Context): Typeface = face ?: (runCatching { c.resources.getFont(R.font.jua) }.getOrNull()
        ?: Typeface.create(Typeface.DEFAULT, Typeface.BOLD)).also { face = it }

    fun dp(c: Context, n: Float) = (c.resources.displayMetrics.density * n + .5f).toInt()

    fun panel(c: Context, color: Int, radius: Float = 14f, stroke: Float = 3f) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(c, radius).toFloat()
        if (stroke > 0) setStroke(dp(c, stroke), INK)
    }

    private fun shade(color: Int) = Color.rgb(Color.red(color) * 62 / 100, Color.green(color) * 62 / 100, Color.blue(color) * 62 / 100)

    /** A dark base with a brighter top, so the button looks raised. */
    private fun raised(c: Context, color: Int, depth: Float): Drawable = LayerDrawable(arrayOf(
        panel(c, shade(color)), panel(c, color, 11f, 0f)
    )).apply { setLayerInset(1, dp(c, 3f), dp(c, 3f), dp(c, 3f), dp(c, 3f + depth)) }

    fun buttonBackground(c: Context, color: Int): Drawable = StateListDrawable().apply {
        addState(intArrayOf(-android.R.attr.state_enabled), raised(c, 0xffaab2bd.toInt(), 5f))
        addState(intArrayOf(android.R.attr.state_pressed), raised(c, color, 1f))
        addState(intArrayOf(android.R.attr.state_focused), raised(c, GOLD, 5f))
        addState(intArrayOf(), raised(c, color, 5f))
    }

    fun button(c: Context, label: String, color: Int = BLUE, click: () -> Unit) = GameButton(c).apply {
        text = label
        paint(color)
        setOnClickListener { click() }
    }

    fun text(c: Context, value: String, size: Float = 15f, color: Int = INK) = TextView(c).apply {
        text = value
        textSize = size
        setTextColor(color)
        typeface = font(c)
    }

    fun icon(c: Context, drawable: Int, size: Float) = ImageView(c).apply {
        setImageResource(drawable)
        layoutParams = LinearLayout.LayoutParams(dp(c, size), dp(c, size))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun input(c: Context, label: String) = EditText(c).apply {
        hint = label
        setHintTextColor(MUTED)
        setTextColor(INK)
        typeface = font(c)
        textSize = 17f
        setSingleLine(true)
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        background = panel(c, 0xfff1f4f7.toInt(), 10f, 2f)
        minimumHeight = dp(c, 46f)
        setPadding(dp(c, 12f), dp(c, 6f), dp(c, 12f), dp(c, 6f))
    }

    fun card(c: Context) = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        background = LayerDrawable(arrayOf(panel(c, INK), panel(c, Color.WHITE))).apply { setLayerInset(1, 0, 0, 0, dp(c, 4f)) }
        setPadding(dp(c, 14f), dp(c, 12f), dp(c, 14f), dp(c, 16f))
    }

    fun row(width: Int = ViewGroup.LayoutParams.MATCH_PARENT, top: Int = 0) =
        LinearLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = top }

    class Choice(val label: String, val color: Int = BLUE, val run: () -> Unit = {})

    /** The last choice is the way out and takes the plain color. */
    fun dialog(c: Context, title: String, message: String? = null, content: View? = null, vararg choices: Choice): Dialog {
        val dialog = Dialog(c)
        val box = card(c).apply { setPadding(dp(c, 18f), dp(c, 16f), dp(c, 18f), dp(c, 20f)) }
        box.addView(text(c, title, 21f).apply { gravity = Gravity.CENTER }, row())
        if (message != null) box.addView(text(c, message, 15f, MUTED).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.15f) }, row(top = dp(c, 10f)))
        if (content != null) box.addView(content, row(top = dp(c, 12f)))
        for (choice in choices) box.addView(button(c, choice.label, choice.color) {
            dialog.dismiss()
            choice.run()
        }, row(top = dp(c, 10f)))
        dialog.setContentView(ScrollView(c).apply { addView(box) })
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout((c.resources.displayMetrics.widthPixels * .9f).toInt().coerceAtMost(dp(c, 440f)), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog.show()
        return dialog
    }
}

/** Text with a dark outline around every letter. */
internal open class OutlineText(c: Context) : TextView(c) {
    var outline = 3f
    private var drawing = false

    init {
        typeface = Ui.font(c)
        setTextColor(Color.WHITE)
    }

    // Changing the color while drawing must not start another drawing pass.
    override fun invalidate() { if (!drawing) super.invalidate() }

    override fun onDraw(canvas: Canvas) {
        val fill = currentTextColor
        drawing = true
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = outline * resources.displayMetrics.density
        paint.strokeJoin = Paint.Join.ROUND
        setTextColor(Ui.INK)
        super.onDraw(canvas)
        paint.style = Paint.Style.FILL
        setTextColor(fill)
        super.onDraw(canvas)
        drawing = false
    }
}

internal class GameButton(c: Context) : OutlineText(c) {
    private var color = 0

    init {
        textSize = 17f
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        minHeight = Ui.dp(c, 52f)
        setPadding(Ui.dp(c, 14f), Ui.dp(c, 8f), Ui.dp(c, 14f), Ui.dp(c, 13f))
    }

    fun paint(value: Int) {
        if (value == color) return
        color = value
        background = Ui.buttonBackground(context, value)
        setPadding(Ui.dp(context, 14f), Ui.dp(context, 8f), Ui.dp(context, 14f), Ui.dp(context, 13f))
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Button"
    }
}

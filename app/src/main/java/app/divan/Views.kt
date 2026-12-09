package app.divan

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.webkit.WebView
import android.widget.ImageView
import android.widget.TextView

const val ACCENT = 0xFFD7FF3F.toInt()
const val ALERT = 0xFFFF8A5C.toInt()
const val INK = 0xFF0D0E10.toInt()
const val PAPER = 0xFFF2F2EE.toInt()
const val MUTED = 0xFF8C919A.toInt()
const val TEXT2 = 0xFFA3A7AE.toInt()
const val SURFACE = 0xFF141518.toInt()
const val CARD = 0xFF17191C.toInt()
const val RAISED = 0xFF202328.toInt()
const val LINE = 0xFF2A2D33.toInt()
const val GLASS = 0xEB0D0E10.toInt() // rgba(13,14,16,.92)
private const val HALO = 0xCC0D0E10.toInt()

fun Context.font(display: Boolean, weight: Int): Typeface =
    Typeface.create(resources.getFont(if (display) R.font.unbounded else R.font.manrope), weight, false)

fun Context.label(sp: Float, weight: Int = 500, color: Int = PAPER, display: Boolean = false) = TextView(this).apply {
    textSize = sp
    setTextColor(color)
    weight(weight, display)
}

/** Manrope and Unbounded are variable fonts: the weight has to be set on their axis, not just asked for. */
fun TextView.weight(w: Int, display: Boolean = false) {
    typeface = context.font(display, w)
    fontVariationSettings = null // the same string again would be skipped and the new typeface left at its default
    fontVariationSettings = "'wght' $w"
}

fun Context.dp(v: Float) = (v * resources.displayMetrics.density).toInt()

fun rounded(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = radius
    if (stroke > 0) setStroke(stroke, strokeColor)
}

/** A shape of [fill] with room for a lime focus ring around it ([gap] dp away); the ring shows when [focused]. */
fun Context.ringed(fill: Int, radius: Float, focused: Boolean, gap: Float = 3f): Drawable {
    val g = dp(gap + 2f)
    return LayerDrawable(arrayOf(
        rounded(0, dp(radius + gap + 2f).toFloat(), dp(2f), if (focused) ACCENT else 0),
        rounded(fill, dp(radius).toFloat()),
    )).apply { setLayerInset(1, g, g, g, g) }
}

fun Context.icon(res: Int, color: Int = PAPER) = ImageView(this).apply {
    setImageResource(res)
    imageTintList = ColorStateList.valueOf(color)
}

/**
 * Text normally comes from the phone, so the TV's own on-screen keyboard pops up only when [keyboard] allows it
 * (the "TV keyboard" setting).
 */
class TvWebView(ctx: Context) : WebView(ctx) {
    var keyboard: () -> Boolean = { false }
    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? =
        if (keyboard()) super.onCreateInputConnection(outAttrs) else null
    override fun onCheckIsTextEditor() = keyboard() && super.onCheckIsTextEditor()
}

/** The ring the phone moves around. Fades out after 4 s of rest. */
class CursorView(ctx: Context) : View(ctx) {
    var cx = 0f
        private set
    var cy = 0f
        private set
    private var placed = false
    private val d = resources.displayMetrics.density
    private var r = 15f * d
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * d; color = ACCENT }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 5.5f * d; color = HALO }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ACCENT }
    private val dotHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = HALO }
    private val fade = Runnable { animate().alpha(0f).setDuration(400) }

    init {
        alpha = 0f
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (!placed) {
            cx = w / 2f; cy = h / 2f; placed = true
        }
    }

    fun moveBy(dx: Float, dy: Float) {
        cx = (cx + dx).coerceIn(0f, width - 1f)
        cy = (cy + dy).coerceIn(0f, height - 1f)
        wake()
        invalidate()
    }

    fun pulse() {
        r = 11f * d
        invalidate()
        postDelayed({ r = 15f * d; invalidate() }, 120)
        wake()
    }

    fun hide() {
        removeCallbacks(fade)
        animate().cancel()
        alpha = 0f
    }

    private fun wake() {
        animate().cancel()
        alpha = 1f
        removeCallbacks(fade)
        postDelayed(fade, 4000)
    }

    override fun onDraw(c: Canvas) {
        c.drawCircle(cx, cy, r, halo)
        c.drawCircle(cx, cy, r, ring)
        c.drawCircle(cx, cy, 3.5f * d, dotHalo)
        c.drawCircle(cx, cy, 2.5f * d, dot)
    }
}

/** Thin lime line along the top of the TV while a page loads. */
class LoadBar(ctx: Context) : View(ctx) {
    private var f = 0f
    private val paint = Paint().apply { color = ACCENT }

    init {
        alpha = 0f
    }

    fun progress(p: Int) {
        animate().cancel()
        f = p.coerceIn(0, 100) / 100f
        invalidate()
        if (p >= 100) animate().alpha(0f).setStartDelay(200).setDuration(300) else alpha = 1f
    }

    override fun onDraw(c: Canvas) = c.drawRect(0f, 0f, width * f, height.toFloat(), paint)
}

fun clock(seconds: Double): String {
    val s = seconds.toLong().coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

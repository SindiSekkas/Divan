package app.divan

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.webkit.WebView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject

const val ACCENT = 0xFFD7FF3F.toInt()
const val INK = 0xFF0D0E10.toInt()
const val PAPER = 0xFFF2F2EE.toInt()
const val MUTED = 0xFF8C919A.toInt()
private const val HALO = 0xCC0D0E10.toInt()

fun Context.font(display: Boolean, weight: Int): Typeface =
    Typeface.create(resources.getFont(if (display) R.font.unbounded else R.font.manrope), weight, false)

fun Context.label(sp: Float, weight: Int = 500, color: Int = PAPER, display: Boolean = false) = TextView(this).apply {
    textSize = sp
    setTextColor(color)
    typeface = font(display, weight)
}

fun Context.dp(v: Float) = (v * resources.displayMetrics.density).toInt()

fun rounded(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = radius
    if (stroke > 0) setStroke(stroke, strokeColor)
}

/** Text comes from the phone, so the TV's own on-screen keyboard never pops up over the page. */
class TvWebView(ctx: Context) : WebView(ctx) {
    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? = null
    override fun onCheckIsTextEditor() = false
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

/** "Open the video full screen?" card at the bottom of the screen. */
class PromptView(ctx: Context) : LinearLayout(ctx) {
    var shown = false
        private set
    private val autoHide = Runnable { hide() }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(0xFF17191C.toInt(), ctx.dp(20f).toFloat(), ctx.dp(0.5f), 0xFF2A2D33.toInt())
        setPadding(ctx.dp(16f), ctx.dp(14f), ctx.dp(28f), ctx.dp(14f))
        addView(ctx.label(15f, 600, INK, display = true).apply {
            text = "OK"
            gravity = Gravity.CENTER
            background = rounded(ACCENT, ctx.dp(14f).toFloat())
        }, LayoutParams(ctx.dp(48f), ctx.dp(48f)))
        addView(LinearLayout(ctx).apply {
            orientation = VERTICAL
            addView(ctx.label(16f, 700).apply { text = "Открыть видео во весь экран?" })
            addView(ctx.label(11f, 500, MUTED).apply { text = "OK — да   ·   Назад — нет" })
        }, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = ctx.dp(16f) })
        alpha = 0f
    }

    fun show() {
        shown = true
        animate().alpha(1f).setDuration(200)
        removeCallbacks(autoHide)
        postDelayed(autoHide, 8000)
    }

    fun hide() {
        shown = false
        removeCallbacks(autoHide)
        animate().alpha(0f).setDuration(200)
    }
}

/** Title, progress and time over a full-screen video; stays while paused, fades 3 s after a command otherwise. */
class Hud(ctx: Context) : LinearLayout(ctx) {
    private val title = ctx.label(18f, 500, display = true)
    private val time = ctx.label(11f, 600, 0xFFC9CCD1.toInt())
    private val bar = Bar(ctx)
    private val fade = Runnable { animate().alpha(0f).setDuration(300) }

    init {
        orientation = VERTICAL
        setPadding(ctx.dp(56f), ctx.dp(80f), ctx.dp(56f), ctx.dp(36f))
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0, 0xEB0D0E10.toInt()))
        addView(title)
        addView(bar, LayoutParams(MATCH_PARENT, ctx.dp(4f)).apply { topMargin = ctx.dp(16f) })
        addView(time, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = ctx.dp(8f) })
        alpha = 0f
    }

    fun flash(v: JSONObject?) {
        update(v)
        animate().cancel()
        alpha = 1f
        removeCallbacks(fade)
        if (v?.optBoolean("playing") != false) postDelayed(fade, 3000)
    }

    fun update(v: JSONObject?) {
        v ?: return
        val t = v.optDouble("time", 0.0)
        val dur = v.optDouble("dur", 0.0)
        title.text = v.optString("title").ifBlank { android.net.Uri.parse(v.optString("src")).host ?: "" }
        bar.f = if (dur > 0) (t / dur).toFloat() else 0f
        time.text = buildString {
            append(clock(t)).append(" / ").append(if (dur > 0) clock(dur) else "эфир")
            if (!v.optBoolean("playing")) append("   ·   пауза")
            val rate = v.optDouble("rate", 1.0)
            if (rate != 1.0) append("   ·   ").append(rate.toString().removeSuffix(".0").replace('.', ',')).append("×")
        }
        if (!v.optBoolean("playing")) {
            removeCallbacks(fade)
            alpha = 1f
        }
    }

    fun hide() {
        removeCallbacks(fade)
        animate().cancel()
        alpha = 0f
    }

    private class Bar(ctx: Context) : View(ctx) {
        var f = 0f
            set(v) { field = v.coerceIn(0f, 1f); invalidate() }
        private val track = Paint().apply { color = Color.argb(70, 255, 255, 255) }
        private val played = Paint().apply { color = ACCENT }
        override fun onDraw(c: Canvas) {
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), track)
            c.drawRect(0f, 0f, width * f, height.toFloat(), played)
        }
    }
}

fun clock(seconds: Double): String {
    val s = seconds.toLong().coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

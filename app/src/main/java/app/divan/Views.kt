package app.divan

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.webkit.WebView

private const val ACCENT = 0xFFD7FF3F.toInt()
private const val HALO = 0xCC0D0E10.toInt()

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

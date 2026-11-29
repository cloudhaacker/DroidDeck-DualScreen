package com.droiddeck.launcher.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import com.droiddeck.launcher.R

// DroidDeck's own game volume panel on the Thor (see input/OwnVolumeKeys): right edge, one step per level,
// speaker waves at the bottom, red crossed speaker when muted or at 0, "Max" at the top level.
class GameVolumeView(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val panelW = 46 * d
    private val pad = 8 * d
    private val badge = 26 * d
    private val stepH = 4 * d
    private val stepGap = 2.5f * d
    private val iconH = 24 * d
    private val accentW = 3 * d

    private var level = 0
    private var maximum = 15
    private var muted = false

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val logo = ContextCompat.getDrawable(context, R.drawable.ic_stat_session)?.mutate()
    private val rect = RectF()
    private val path = Path()

    fun set(level: Int, maximum: Int, muted: Boolean) {
        this.level = level
        this.maximum = maximum.coerceAtLeast(1)
        this.muted = muted
        requestLayout()
        invalidate()
    }

    private fun stepsHeight() = maximum * stepH + (maximum - 1) * stepGap

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = pad + badge + pad + stepsHeight() + pad + iconH + pad
        setMeasuredDimension(panelW.toInt(), h.toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val p = Themes.current(context)
        val accent = p.primary.toArgb()
        val red = p.error.toArgb()
        val silent = muted || level == 0
        val w = width.toFloat()
        val cx = (w - accentW) / 2f

        fill.color = p.surfaceVariant.toArgb()
        fill.alpha = 235
        rect.set(0f, 0f, w, height.toFloat())
        canvas.drawRoundRect(rect, 14 * d, 14 * d, fill)
        fill.alpha = 255
        fill.color = if (silent) red else accent
        canvas.save()
        canvas.clipRect(w - accentW, 0f, w, height.toFloat())
        canvas.drawRoundRect(rect, 14 * d, 14 * d, fill)
        canvas.restore()

        var y = pad
        fill.color = if (silent) red else accent
        canvas.drawCircle(cx, y + badge / 2f, badge / 2f, fill)
        logo?.let {
            val s = (badge * 0.62f).toInt()
            val left = (cx - s / 2f).toInt()
            val top = (y + (badge - s) / 2f).toInt()
            it.setBounds(left, top, left + s, top + s)
            it.setTint(p.onPrimary.toArgb())
            it.draw(canvas)
        }
        y += badge + pad

        val stepW = 16 * d
        for (i in maximum downTo 1) {
            fill.color = if (!silent && i <= level) accent else p.line2.toArgb()
            rect.set(cx - stepW / 2f, y, cx + stepW / 2f, y + stepH)
            canvas.drawRoundRect(rect, 1.5f * d, 1.5f * d, fill)
            y += stepH + stepGap
        }
        y += pad - stepGap

        val iconCy = y + iconH / 2f
        if (!silent && level >= maximum) {
            text.color = accent
            text.textSize = 12 * d
            canvas.drawText("Max", cx, iconCy - (text.descent() + text.ascent()) / 2f, text)
        } else {
            drawSpeaker(canvas, cx, iconCy, if (silent) red else p.onBackground.toArgb(), silent)
        }
    }

    private fun drawSpeaker(canvas: Canvas, cx: Float, cy: Float, color: Int, silent: Boolean) {
        val u = 1.6f * d
        val left = cx - 6.5f * u
        fill.color = color
        path.reset()
        path.moveTo(left, cy - 2 * u)
        path.lineTo(left + 2.5f * u, cy - 2 * u)
        path.lineTo(left + 5.5f * u, cy - 5 * u)
        path.lineTo(left + 5.5f * u, cy + 5 * u)
        path.lineTo(left + 2.5f * u, cy + 2 * u)
        path.lineTo(left, cy + 2 * u)
        path.close()
        canvas.drawPath(path, fill)
        stroke.color = color
        stroke.strokeWidth = 1.5f * d
        val ax = left + 6.5f * u
        if (silent) {
            canvas.drawLine(ax + u, cy - 2.5f * u, ax + 6 * u, cy + 2.5f * u, stroke)
            canvas.drawLine(ax + 6 * u, cy - 2.5f * u, ax + u, cy + 2.5f * u, stroke)
            return
        }
        val waves = when {
            level * 3 <= maximum -> 1
            level * 3 <= maximum * 2 -> 2
            else -> 3
        }
        for (k in 1..waves) {
            val r = (1.2f + 2.2f * k) * u
            rect.set(ax - r, cy - r, ax + r, cy + r)
            canvas.drawArc(rect, -45f, 90f, false, stroke)
        }
    }
}

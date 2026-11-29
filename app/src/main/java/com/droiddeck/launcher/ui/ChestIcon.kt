package com.droiddeck.launcher.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path

/**
 * The live map's chest marker, drawn rather than taken from the game (it has no chest icon in its menu art).
 * Closed: a wooden chest with gold bands and lock. Opened: the lid up, in grey, faded.
 * [badge] puts the chest in a navy, gold-rimmed tile like the town map's shop icons.
 * Drawn in a 32-unit box centred on (x, y); [size] is that box on screen.
 */
internal object ChestIcon {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()

    private val wood = Color.rgb(138, 90, 43)
    private val lid = Color.rgb(160, 105, 47)
    private val outline = Color.rgb(59, 36, 16)
    private val gold = Color.rgb(217, 174, 66)
    private val lock = Color.rgb(240, 207, 99)
    private val greyBody = Color.rgb(136, 135, 128)
    private val greyLid = Color.rgb(92, 90, 85)
    private val greyBand = Color.rgb(180, 178, 169)
    private val greyDark = Color.rgb(44, 44, 42)
    private val navy = Color.rgb(31, 42, 92)
    private val greyTile = Color.rgb(68, 68, 63)

    fun draw(canvas: Canvas, x: Float, y: Float, size: Float, opened: Boolean, badge: Boolean) {
        val layer = if (opened) canvas.saveLayerAlpha(x - size, y - size, x + size, y + size, 150) else canvas.save()
        canvas.translate(x, y)
        canvas.scale(size / 32f, size / 32f)
        if (badge) {
            fill.color = if (opened) greyTile else navy
            canvas.drawRoundRect(-16f, -16f, 16f, 16f, 4f, 4f, fill)
            line.color = if (opened) greyBody else gold
            line.strokeWidth = 2.2f
            canvas.drawRoundRect(-16f, -16f, 16f, 16f, 4f, 4f, line)
            canvas.translate(0f, 1.5f)
            canvas.scale(0.66f, 0.66f)
        }
        if (opened) drawOpen(canvas) else drawClosed(canvas)
        canvas.restoreToCount(layer)
    }

    private fun box(canvas: Canvas, l: Float, t: Float, r: Float, b: Float, color: Int, edge: Int, width: Float) {
        fill.color = color
        canvas.drawRect(l, t, r, b, fill)
        line.color = edge
        line.strokeWidth = width
        canvas.drawRect(l, t, r, b, line)
    }

    private fun drawClosed(canvas: Canvas) {
        path.reset()
        path.moveTo(-14f, -2f); path.lineTo(-14f, -8f); path.quadTo(0f, -17f, 14f, -8f); path.lineTo(14f, -2f); path.close()
        fill.color = lid
        canvas.drawPath(path, fill)
        line.color = outline; line.strokeWidth = 1.2f
        canvas.drawPath(path, line)
        box(canvas, -14f, -2f, 14f, 12f, wood, outline, 1.2f)
        box(canvas, -14f, -3.5f, 14f, -0.5f, gold, outline, 0.6f)
        box(canvas, -10f, -12f, -7f, 12f, gold, outline, 0.5f)
        box(canvas, 7f, -12f, 10f, 12f, gold, outline, 0.5f)
        box(canvas, -3f, -5f, 3f, 2f, lock, outline, 0.8f)
    }

    private fun drawOpen(canvas: Canvas) {
        path.reset()
        path.moveTo(-14f, -2f); path.lineTo(-12f, -15f); path.quadTo(0f, -20f, 12f, -15f); path.lineTo(14f, -2f); path.close()
        fill.color = greyLid
        canvas.drawPath(path, fill)
        line.color = greyDark; line.strokeWidth = 1.2f
        canvas.drawPath(path, line)
        path.reset()
        path.moveTo(-12f, -3f); path.lineTo(-10.5f, -12f); path.quadTo(0f, -16f, 10.5f, -12f); path.lineTo(12f, -3f); path.close()
        fill.color = greyDark
        canvas.drawPath(path, fill)
        box(canvas, -14f, -2f, 14f, 12f, greyBody, greyDark, 1.2f)
        box(canvas, -14f, -2f, 14f, 1f, greyBand, greyDark, 0.6f)
        box(canvas, -10f, -2f, -7f, 12f, greyBand, greyDark, 0.5f)
        box(canvas, 7f, -2f, 10f, 12f, greyBand, greyDark, 0.5f)
    }
}

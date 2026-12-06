package com.droiddeck.launcher.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.droiddeck.launcher.R
import com.droiddeck.launcher.session.MapFeed

internal class SessionMapView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = dp(14).toFloat()
    }
    private val dimPaint = Paint().apply { color = Color.BLACK }
    private val placePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val creditPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(140, 148, 160)
        textSize = dp(13).toFloat()
    }
    private val gridPaint = Paint().apply {
        color = Color.rgb(40, 48, 58)
        strokeWidth = 1f
    }
    private val dest = RectF()

    private fun dp(value: Int): Int = (value * density + 0.5f).toInt()

    // Touch: drag pans, pinch zooms, double tap goes back to the start view. The game side does the work and sends a new picture.
    private var pendingZoom = 1f
    private var pendingDx = 0f
    private var pendingDy = 0f
    private var lastSent = 0L

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (live()) {
                val scale = liveScale()
                panX += distanceX / scale
                panY += distanceY / scale
                invalidate()
                return true
            }
            if (dest.width() > 0f && dest.height() > 0f) {
                pendingDx -= distanceX / dest.width()
                pendingDy -= distanceY / dest.height()
                flush(false)
            }
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (live()) {
                panX = 0f
                panY = 0f
                if (MapFeed.liveTown != null) MapFeed.townZoom = 1f else MapFeed.liveZoom = 1f
                invalidate()
                return true
            }
            MapFeed.sendCommand("view:reset")
            return true
        }
    })

    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            if (live()) {
                // Field: 0.08 shows the whole 7168-pixel sheet. Towns: 0.5 shows a little more than the whole map.
                if (MapFeed.liveTown != null) MapFeed.townZoom = (MapFeed.townZoom * detector.scaleFactor).coerceIn(0.5f, 5f)
                else MapFeed.liveZoom = (MapFeed.liveZoom * detector.scaleFactor).coerceIn(0.08f, 5f)
                invalidate()
                return true
            }
            pendingZoom *= detector.scaleFactor
            flush(false)
            return true
        }
    })

    private fun flush(force: Boolean) {
        val now = android.os.SystemClock.uptimeMillis()
        if (!force && now - lastSent < 70) return
        lastSent = now
        if (pendingZoom != 1f) {
            MapFeed.sendCommand(String.format(java.util.Locale.US, "zoom:%.3f", pendingZoom))
            pendingZoom = 1f
        }
        if (pendingDx != 0f || pendingDy != 0f) {
            MapFeed.sendCommand(String.format(java.util.Locale.US, "pan:%.4f,%.4f", pendingDx, pendingDy))
            pendingDx = 0f
            pendingDy = 0f
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!live() && (MapFeed.bitmap == null || MapFeed.idle)) return false
        scaler.onTouchEvent(event)
        if (!scaler.isInProgress) gestures.onTouchEvent(event)
        if (!live() && (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL)) flush(true)
        return true
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        if (live()) {
            drawLive(canvas)
            return
        }
        if (MapFeed.idle && MapFeed.connected) {
            drawIdle(canvas)
            return
        }
        val bitmap = MapFeed.bitmap
        if (bitmap == null) {
            drawWaiting(canvas)
            return
        }
        val scale = minOf(width.toFloat() / bitmap.width, height.toFloat() / bitmap.height)
        val w = bitmap.width * scale
        val h = bitmap.height * scale
        dest.set((width - w) / 2f, (height - h) / 2f, (width + w) / 2f, (height + h) / 2f)
        canvas.drawBitmap(bitmap, null, dest, bitmapPaint)
    }

    // Live field map: the app draws the tiles it keeps on the device and glides the game's arrow between the mod's updates.
    private var panX = 0f
    private var panY = 0f
    private var shownX = Float.NaN
    private var shownY = 0f
    private var shownFacing = Float.NaN
    private var lastFrame = 0L
    private val tileRect = RectF()
    private val seaPaint = Paint().apply { color = Color.rgb(46, 74, 66) }
    private val missingPaint = Paint().apply { color = Color.rgb(36, 52, 50) }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(220, 40, 40) }
    private val arrowPath = android.graphics.Path()

    private fun live(): Boolean = MapFeed.liveMap && MapFeed.liveAreaView && (MapFeed.liveField || MapFeed.liveTown != null) && MapFeed.connected

    // Screen pixels per sheet pixel. Field: the start view shows about 700 sheet pixels (two thirds of a tile) across.
    // Town or dungeon: two thirds of the map's width.
    private fun liveScale(): Float {
        val town = MapFeed.liveTown ?: return width / 700f * MapFeed.liveZoom
        val art = MapFeed.townArt(town, 0)
        return width * 1.5f / (art?.width ?: 1024) * MapFeed.townZoom
    }
    private var shownSheet: String? = null

    private fun drawLive(canvas: Canvas) {
        val now = android.os.SystemClock.uptimeMillis()
        val dt = if (lastFrame == 0L) 0f else ((now - lastFrame) / 1000f).coerceAtMost(0.1f)
        lastFrame = now
        val tx = MapFeed.heroX
        val ty = MapFeed.heroY
        val town = MapFeed.liveTown
        val sheet = town ?: "field"
        if (sheet != shownSheet) {
            shownSheet = sheet
            shownX = Float.NaN
            panX = 0f
            panY = 0f
        }
        if (shownX.isNaN() || Math.hypot((tx - shownX).toDouble(), (ty - shownY).toDouble()) > 1500.0) {
            shownX = tx
            shownY = ty
        } else {
            val k = (dt * 10f).coerceAtMost(1f)
            shownX += (tx - shownX) * k
            shownY += (ty - shownY) * k
        }
        // Turn the arrow the short way round, eased like the movement, instead of snapping between the mod's updates.
        val turn = ((MapFeed.heroFacing - shownFacing) % 360f + 540f) % 360f - 180f
        shownFacing = if (shownFacing.isNaN()) MapFeed.heroFacing else shownFacing + turn * (dt * 12f).coerceAtMost(1f)
        val scale = liveScale()
        val cx = shownX + panX
        val cy = shownY + panY
        if (town != null) {
            drawTown(canvas, town, cx, cy, scale)
        } else drawField(canvas, cx, cy, scale)
        drawChests(canvas, town ?: "field", cx, cy, scale)
        val sx = (shownX - cx) * scale + width / 2f
        val sy = (shownY - cy) * scale + height / 2f
        val star = if (town != null && MapFeed.heroStar) MapFeed.mark(2) else null
        if (star != null) {
            // The mod draws the star at the arrow picture's scale, so it keeps its in-game size next to the 40 dp arrow.
            val cursor = MapFeed.loadCursor()
            val w = dp(40).toFloat() * (if (cursor != null) star.width.toFloat() / cursor.width else 1f)
            val h = w * star.height / star.width
            tileRect.set(sx - w / 2f, sy - h / 2f, sx + w / 2f, sy + h / 2f)
            canvas.drawBitmap(star, null, tileRect, bitmapPaint)
        } else drawArrow(canvas, sx, sy)
        if (Math.abs(tx - shownX) > 0.3f || Math.abs(ty - shownY) > 0.3f || Math.abs(turn) > 0.5f) postInvalidateOnAnimation() else lastFrame = 0L
    }

    private fun drawChests(canvas: Canvas, sheet: String, cx: Float, cy: Float, scale: Float) {
        if (MapFeed.chestSheet != sheet) return
        val base = if (MapFeed.chestBadge) 7 else 5
        val shut = MapFeed.mark(base) ?: return
        val open = MapFeed.mark(base + 1) ?: shut
        // 44 dp picture: the chest inside fills about 36 dp, close to the 40 dp arrow (32 dp looked small next to it on the Thor).
        val size = dp(44).toFloat()
        for (chest in MapFeed.chests) {
            val px = (chest.x - cx) * scale + width / 2f
            val py = (chest.y - cy) * scale + height / 2f
            if (px < -size || px > width + size || py < -size || py > height + size) continue
            tileRect.set(px - size / 2f, py - size / 2f, px + size / 2f, py + size / 2f)
            canvas.drawBitmap(if (chest.opened) open else shut, null, tileRect, bitmapPaint)
        }
    }

    private fun drawTown(canvas: Canvas, town: String, cx: Float, cy: Float, scale: Float) {
        val art = MapFeed.townArt(town, if (MapFeed.iconsHidden) 1 else 0) ?: MapFeed.townArt(town, 0) ?: return
        val left = -cx * scale + width / 2f
        val top = -cy * scale + height / 2f
        tileRect.set(left, top, left + art.width * scale, top + art.height * scale)
        canvas.drawBitmap(art, null, tileRect, bitmapPaint)
    }

    private fun drawField(canvas: Canvas, cx: Float, cy: Float, scale: Float) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), seaPaint)
        for (row in 0 until MapFeed.TILE_ROWS) {
            for (col in 0 until MapFeed.TILE_COLUMNS) {
                val left = (col * MapFeed.TILE_W - cx) * scale + width / 2f
                val top = (row * MapFeed.TILE_H - cy) * scale + height / 2f
                tileRect.set(left, top, left + MapFeed.TILE_W * scale, top + MapFeed.TILE_H * scale)
                if (tileRect.right < 0f || tileRect.left > width || tileRect.bottom < 0f || tileRect.top > height) continue
                // Quarter-size copies are enough once a tile is under about 400 pixels wide on screen.
                val bitmap = MapFeed.tile(row * MapFeed.TILE_COLUMNS + col, full = MapFeed.TILE_W * scale > 400f)
                if (bitmap != null) canvas.drawBitmap(bitmap, null, tileRect, bitmapPaint)
                else canvas.drawRect(tileRect, missingPaint)
            }
        }
        if (!MapFeed.iconsHidden) {
            val seen = MapFeed.seen
            for (place in MapFeed.places) {
                if (place.mapNo !in seen) continue
                val mark = MapFeed.mark(place.kind) ?: continue
                val px = (place.x - cx) * scale + width / 2f
                val py = (place.y - cy) * scale + height / 2f
                val w = dp(20).toFloat()
                val h = w * mark.height / mark.width
                if (px < -w || px > width + w || py < -h || py > height + h) continue
                tileRect.set(px - w / 2f, py - h / 2f, px + w / 2f, py + h / 2f)
                canvas.drawBitmap(mark, null, tileRect, bitmapPaint)
            }
        }
    }

    private fun drawArrow(canvas: Canvas, sx: Float, sy: Float) {
        canvas.save()
        // The game turns its arrow by Euler z = facing (counter-clockwise with y up); the canvas turns clockwise with y down.
        canvas.rotate(-shownFacing, sx, sy)
        val cursor = MapFeed.loadCursor()
        if (cursor != null) {
            val w = dp(40).toFloat()
            val h = w * cursor.height / cursor.width
            tileRect.set(sx - w / 2f, sy - h, sx + w / 2f, sy)
            canvas.drawBitmap(cursor, null, tileRect, bitmapPaint)
        } else {
            val s = dp(14).toFloat()
            arrowPath.reset()
            arrowPath.moveTo(sx, sy - s * 2f)
            arrowPath.lineTo(sx - s, sy)
            arrowPath.lineTo(sx + s, sy)
            arrowPath.close()
            canvas.drawPath(arrowPath, arrowPaint)
        }
        canvas.restore()
    }

    private fun drawIdle(canvas: Canvas) {
        canvas.drawColor(Color.rgb(20, 23, 28))
        val centre = height / 2f
        if (MapFeed.boot) {
            placePaint.clearShadowLayer()
            placePaint.textSize = dp(26).toFloat()
            val credit = context.getString(R.string.second_idle_credit)
            canvas.drawText(credit, (width - placePaint.measureText(credit)) / 2f, centre, placePaint)
            val name = context.getString(R.string.second_idle_mod)
            canvas.drawText(name, (width - creditPaint.measureText(name)) / 2f, centre + dp(30).toFloat(), creditPaint)
            return
        }
        val place = MapFeed.place
        val backdrop = MapFeed.backdrop
        if (backdrop != null) {
            val scale = maxOf(width.toFloat() / backdrop.width, height.toFloat() / backdrop.height)
            val w = backdrop.width * scale
            val h = backdrop.height * scale
            dest.set((width - w) / 2f, (height - h) / 2f, (width + w) / 2f, (height + h) / 2f)
            canvas.drawBitmap(backdrop, null, dest, bitmapPaint)
            dimPaint.alpha = if (place.isEmpty()) 90 else 140
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
        }
        if (place.isEmpty()) return
        placePaint.setShadowLayer(dp(4).toFloat(), 0f, dp(2).toFloat(), Color.BLACK)
        placePaint.textSize = dp(30).toFloat()
        val room = width * 0.88f
        val measured = placePaint.measureText(place)
        if (measured > room) placePaint.textSize = maxOf(dp(14).toFloat(), placePaint.textSize * room / measured)
        canvas.drawText(place, (width - placePaint.measureText(place)) / 2f, centre, placePaint)
    }

    private fun drawWaiting(canvas: Canvas) {
        val step = dp(48).toFloat()
        var x = 0f
        while (x <= width) {
            canvas.drawLine(x, 0f, x, height.toFloat(), gridPaint)
            x += step
        }
        var y = 0f
        while (y <= height) {
            canvas.drawLine(0f, y, width.toFloat(), y, gridPaint)
            y += step
        }
        val lines = listOf(
            context.getString(R.string.second_mode_game_map),
            context.getString(R.string.second_map_waiting),
            "$width×$height",
        )
        var baseline = height / 2f - dp(20)
        for (line in lines) {
            canvas.drawText(line, (width - textPaint.measureText(line)) / 2f, baseline, textPaint)
            baseline += dp(24)
        }
    }
}

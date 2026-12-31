package com.delukz.projectsketch

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Draws the chosen picture semi-transparent over the camera preview.
 * One finger drags, two fingers pinch-resize + rotate. When [locked], touches are ignored
 * so a hand resting on the screen while tracing cannot move the picture.
 */
class OverlayView(context: Context) : View(context) {

    var bitmap: Bitmap? = null
        set(value) { field = value; invalidate() }
    var opacity: Float = 0.55f
        set(value) { field = value.coerceIn(0.05f, 1f); invalidate() }
    var locked: Boolean = false
    var showGrid: Boolean = false
        set(value) { field = value; invalidate() }

    // Transform state (persisted by the activity)
    var centerX: Float = -1f   // -1 = not placed yet, centre on first draw
    var centerY: Float = -1f
    var scale: Float = 1f      // multiplier on fit-to-width size
    var rotationDeg: Float = 0f
    var flipH: Boolean = false
    var flipV: Boolean = false
    var onTransformChanged: (() -> Unit)? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val gridPaint = Paint().apply {
        color = Color.argb(140, 255, 255, 255); strokeWidth = 2f; style = Paint.Style.STROKE
    }
    private val matrix = Matrix()

    private var lastX = 0f; private var lastY = 0f
    private var lastAngle = 0f; private var rotating = false

    private val scaleDetector = ScaleGestureDetector(context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                scale = (scale * d.scaleFactor).coerceIn(0.05f, 12f)
                invalidate(); onTransformChanged?.invoke()
                return true
            }
        })

    fun resetTransform() {
        centerX = -1f; centerY = -1f; scale = 1f; rotationDeg = 0f
        flipH = false; flipV = false
        invalidate(); onTransformChanged?.invoke()
    }

    private fun ensurePlaced() {
        if (centerX < 0f && width > 0) { centerX = width / 2f; centerY = height / 2f }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = bitmap
        if (bmp != null && width > 0) {
            ensurePlaced()
            val fit = width.toFloat() / bmp.width  // fit screen width at scale 1
            val s = fit * scale
            matrix.reset()
            matrix.postTranslate(-bmp.width / 2f, -bmp.height / 2f)
            matrix.postScale(if (flipH) -s else s, if (flipV) -s else s)
            matrix.postRotate(rotationDeg)
            matrix.postTranslate(centerX, centerY)
            paint.alpha = (opacity * 255).toInt().coerceIn(0, 255)
            canvas.drawBitmap(bmp, matrix, paint)
        }
        if (showGrid && width > 0) {
            val cols = 4; val rows = 6
            for (i in 1 until cols) {
                val x = width * i / cols.toFloat()
                canvas.drawLine(x, 0f, x, height.toFloat(), gridPaint)
            }
            for (i in 1 until rows) {
                val y = height * i / rows.toFloat()
                canvas.drawLine(0f, y, width.toFloat(), y, gridPaint)
            }
            canvas.drawRect(1f, 1f, width - 1f, height - 1f, gridPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (locked || bitmap == null) return false
        scaleDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x; lastY = event.y; rotating = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2) {
                    lastAngle = angleBetween(event); rotating = true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2 && rotating) {
                    val a = angleBetween(event)
                    var delta = a - lastAngle
                    if (delta > 180f) delta -= 360f
                    if (delta < -180f) delta += 360f
                    rotationDeg = (rotationDeg + delta) % 360f
                    lastAngle = a
                    // also follow the midpoint so pinch+drag feels natural
                    centerX += (midX(event) - lastX); centerY += (midY(event) - lastY)
                    lastX = midX(event); lastY = midY(event)
                } else if (event.pointerCount == 1) {
                    centerX += event.x - lastX; centerY += event.y - lastY
                    lastX = event.x; lastY = event.y
                }
                invalidate(); onTransformChanged?.invoke()
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                rotating = false
                if (event.pointerCount >= 1) { lastX = event.getX(0); lastY = event.getY(0) }
            }
        }
        return true
    }

    private fun midX(e: MotionEvent) = (e.getX(0) + e.getX(1)) / 2f
    private fun midY(e: MotionEvent) = (e.getY(0) + e.getY(1)) / 2f
    private fun angleBetween(e: MotionEvent): Float {
        val dx = e.getX(1) - e.getX(0); val dy = e.getY(1) - e.getY(0)
        if (hypot(dx, dy) < 1f) return lastAngle
        return Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
    }
}

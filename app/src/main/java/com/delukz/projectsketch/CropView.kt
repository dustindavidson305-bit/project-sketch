package com.delukz.projectsketch

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/**
 * Full-screen crop: picture fitted to screen, draggable crop box (corners + edges + move inside).
 * [cropFractions] returns left/top/right/bottom as 0..1 of the picture.
 */
class CropView(context: Context, private val bmp: Bitmap) : View(context) {

    private val imgRect = RectF()
    private val crop = RectF()          // in view coordinates, inside imgRect
    private var placed = false
    private var dragMode = 0            // bitmask: 1 left, 2 top, 4 right, 8 bottom, 16 move
    private var lastX = 0f; private var lastY = 0f
    private val touchSlop = 64f * resources.displayMetrics.density / 2f

    private val dimPaint = Paint().apply { color = Color.argb(170, 0, 0, 0) }
    private val boxPaint = Paint().apply {
        color = Color.WHITE; strokeWidth = 4f; style = Paint.Style.STROKE
    }
    private val handlePaint = Paint().apply { color = Color.WHITE; style = Paint.Style.FILL }
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w == 0 || h == 0) return
        val s = minOf(w.toFloat() / bmp.width, h.toFloat() / bmp.height)
        val dw = bmp.width * s; val dh = bmp.height * s
        imgRect.set((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f)
        if (!placed) {
            val insetX = dw * 0.08f; val insetY = dh * 0.08f
            crop.set(imgRect.left + insetX, imgRect.top + insetY,
                imgRect.right - insetX, imgRect.bottom - insetY)
            placed = true
        }
    }

    fun cropFractions(): FloatArray = floatArrayOf(
        ((crop.left - imgRect.left) / imgRect.width()).coerceIn(0f, 1f),
        ((crop.top - imgRect.top) / imgRect.height()).coerceIn(0f, 1f),
        ((crop.right - imgRect.left) / imgRect.width()).coerceIn(0f, 1f),
        ((crop.bottom - imgRect.top) / imgRect.height()).coerceIn(0f, 1f)
    )

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.BLACK)
        canvas.drawBitmap(bmp, null, imgRect, bmpPaint)
        // dim outside crop
        canvas.drawRect(imgRect.left, imgRect.top, imgRect.right, crop.top, dimPaint)
        canvas.drawRect(imgRect.left, crop.bottom, imgRect.right, imgRect.bottom, dimPaint)
        canvas.drawRect(imgRect.left, crop.top, crop.left, crop.bottom, dimPaint)
        canvas.drawRect(crop.right, crop.top, imgRect.right, crop.bottom, dimPaint)
        canvas.drawRect(crop, boxPaint)
        val r = 14f
        for ((cx, cy) in listOf(
            crop.left to crop.top, crop.right to crop.top,
            crop.left to crop.bottom, crop.right to crop.bottom,
            crop.centerX() to crop.top, crop.centerX() to crop.bottom,
            crop.left to crop.centerY(), crop.right to crop.centerY()
        )) canvas.drawCircle(cx, cy, r, handlePaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x; lastY = event.y
                dragMode = 0
                if (abs(event.x - crop.left) < touchSlop) dragMode = dragMode or 1
                if (abs(event.x - crop.right) < touchSlop) dragMode = dragMode or 4
                if (abs(event.y - crop.top) < touchSlop) dragMode = dragMode or 2
                if (abs(event.y - crop.bottom) < touchSlop) dragMode = dragMode or 8
                if (dragMode == 0 && crop.contains(event.x, event.y)) dragMode = 16
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastX; val dy = event.y - lastY
                lastX = event.x; lastY = event.y
                val minSize = 60f
                if (dragMode and 16 != 0) {
                    val w = crop.width(); val h = crop.height()
                    crop.left = (crop.left + dx).coerceIn(imgRect.left, imgRect.right - w)
                    crop.top = (crop.top + dy).coerceIn(imgRect.top, imgRect.bottom - h)
                    crop.right = crop.left + w; crop.bottom = crop.top + h
                } else {
                    if (dragMode and 1 != 0) crop.left = (crop.left + dx).coerceIn(imgRect.left, crop.right - minSize)
                    if (dragMode and 4 != 0) crop.right = (crop.right + dx).coerceIn(crop.left + minSize, imgRect.right)
                    if (dragMode and 2 != 0) crop.top = (crop.top + dy).coerceIn(imgRect.top, crop.bottom - minSize)
                    if (dragMode and 8 != 0) crop.bottom = (crop.bottom + dy).coerceIn(crop.top + minSize, imgRect.bottom)
                }
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragMode = 0
        }
        return true
    }
}

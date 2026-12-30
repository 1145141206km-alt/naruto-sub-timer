package com.example.narutosubtimer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.ImageView
import kotlin.math.max
import kotlin.math.min

/** 显示游戏截图并支持手指拖拽框选查克拉区域。 */
class BoxSelectImageView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : ImageView(context, attrs) {

    var boxLeft: FloatArray? = null
    var boxRight: FloatArray? = null
    /** 0 = 框选左查克拉，1 = 框选右查克拉，-1 = 不框选 */
    var selectSide = -1
    var onBoxSelected: ((Int, FloatArray) -> Unit)? = null

    private var startX = 0f
    private var startY = 0f
    private var curX = 0f
    private var curY = 0f
    private var dragging = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 3f; style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private fun imageRect(): Rect {
        val d = drawable ?: return Rect(0, 0, width, height)
        val iw = d.intrinsicWidth
        val ih = d.intrinsicHeight
        if (iw <= 0 || ih <= 0 || width <= 0 || height <= 0) return Rect(0, 0, width, height)
        val scale = min(width.toFloat() / iw, height.toFloat() / ih)
        val w = (iw * scale).toInt()
        val h = (ih * scale).toInt()
        val l = (width - w) / 2
        val t = (height - h) / 2
        return Rect(l, t, l + w, t + h)
    }

    private fun toNorm(x: Float, y: Float, r: Rect): Pair<Float, Float> {
        val nx = ((x - r.left) / max(1, r.width())).coerceIn(0f, 1f)
        val ny = ((y - r.top) / max(1, r.height())).coerceIn(0f, 1f)
        return nx to ny
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (selectSide < 0 || drawable == null) return super.onTouchEvent(event)
        val r = imageRect()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                startX = event.x.coerceIn(r.left.toFloat(), r.right.toFloat())
                startY = event.y.coerceIn(r.top.toFloat(), r.bottom.toFloat())
                curX = startX
                curY = startY
                dragging = true
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging) {
                    curX = event.x.coerceIn(r.left.toFloat(), r.right.toFloat())
                    curY = event.y.coerceIn(r.top.toFloat(), r.bottom.toFloat())
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    dragging = false
                    val x0 = min(startX, curX)
                    val x1 = max(startX, curX)
                    val y0 = min(startY, curY)
                    val y1 = max(startY, curY)
                    if (x1 - x0 >= r.width() * 0.015f && y1 - y0 >= r.height() * 0.01f) {
                        val a = toNorm(x0, y0, r)
                        val b = toNorm(x1, y1, r)
                        val norm = floatArrayOf(a.first, a.second, b.first, b.second)
                        if (selectSide == 0) boxLeft = norm else boxRight = norm
                        onBoxSelected?.invoke(selectSide, norm)
                    }
                    selectSide = -1
                    invalidate()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = imageRect()
        if (r.isEmpty) return
        drawBox(canvas, r, boxLeft, Color.CYAN)
        drawBox(canvas, r, boxRight, Color.rgb(255, 165, 0))
        if (dragging) {
            val x0 = min(startX, curX); val x1 = max(startX, curX)
            val y0 = min(startY, curY); val y1 = max(startY, curY)
            fill.color = Color.argb(60, 255, 255, 255)
            canvas.drawRect(x0, y0, x1, y1, fill)
            paint.color = Color.WHITE
            canvas.drawRect(x0, y0, x1, y1, paint)
        }
    }

    private fun drawBox(canvas: Canvas, r: Rect, norm: FloatArray?, color: Int) {
        if (norm == null || norm.size < 4) return
        val x0 = r.left + norm[0] * r.width()
        val y0 = r.top + norm[1] * r.height()
        val x1 = r.left + norm[2] * r.width()
        val y1 = r.top + norm[3] * r.height()
        fill.color = Color.argb(50, Color.red(color), Color.green(color), Color.blue(color))
        canvas.drawRect(x0, y0, x1, y1, fill)
        paint.color = color
        canvas.drawRect(x0, y0, x1, y1, paint)
    }

    override fun setImageBitmap(bm: Bitmap?) {
        super.setImageBitmap(bm)
        invalidate()
    }
}

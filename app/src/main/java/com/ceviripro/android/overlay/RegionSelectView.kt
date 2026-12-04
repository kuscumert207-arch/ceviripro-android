package com.ceviripro.android.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Kullanıcının ekran üzerinde parmağıyla bir fotoğraf veya metin alanını sürükleyip seçmesini sağlar.
 */
class RegionSelectView(
    context: Context,
    private val onRegionSelected: (Rect) -> Unit,
    private val onCancel: () -> Unit
) : View(context) {

    private val dimPaint = Paint().apply { color = Color.parseColor("#88020617") }
    private val clearBoxFill = Paint().apply { color = Color.parseColor("#2638BDF8") }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38BDF8")
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }
    private val bannerBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#EB0F172A") }
    private val bannerText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 38f
        textAlign = Paint.Align.CENTER
    }
    private val cancelBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#CCEF4444") }

    private var startX = 0f
    private var startY = 0f
    private var curX = 0f
    private var curY = 0f
    private var dragging = false
    private val cancelRect = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)

        // Üst bilgilendirme şeridi
        val bannerTop = 110f
        val bannerRect = RectF(40f, bannerTop, width - 40f, bannerTop + 110f)
        canvas.drawRoundRect(bannerRect, 28f, 28f, bannerBg)
        canvas.drawText(
            "Çevirmek istediğiniz alanı parmağınızla çizin",
            width / 2f,
            bannerTop + 68f,
            bannerText
        )

        // İptal düğmesi (alt ortada)
        cancelRect.set(width / 2f - 160f, height - 210f, width / 2f + 160f, height - 120f)
        canvas.drawRoundRect(cancelRect, 40f, 40f, cancelBg)
        canvas.drawText("✕ İptal", width / 2f, cancelRect.centerY() + 13f, bannerText)

        if (dragging) {
            val left = min(startX, curX)
            val top = min(startY, curY)
            val right = max(startX, curX)
            val bottom = max(startY, curY)
            canvas.drawRect(left, top, right, bottom, clearBoxFill)
            canvas.drawRect(left, top, right, bottom, borderPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (cancelRect.contains(event.x, event.y)) {
                    onCancel()
                    return true
                }
                startX = event.x
                startY = event.y
                curX = event.x
                curY = event.y
                dragging = true
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging) {
                    curX = event.x
                    curY = event.y
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging) return true
                dragging = false
                val w = abs(curX - startX)
                val h = abs(curY - startY)
                if (w > 40f && h > 40f) {
                    val rect = Rect(
                        min(startX, curX).toInt().coerceAtLeast(0),
                        min(startY, curY).toInt().coerceAtLeast(0),
                        max(startX, curX).toInt().coerceAtMost(width),
                        max(startY, curY).toInt().coerceAtMost(height)
                    )
                    onRegionSelected(rect)
                } else {
                    invalidate()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}

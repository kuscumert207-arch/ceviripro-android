package com.ceviripro.android.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.AttributeSet
import android.view.View
import com.ceviripro.android.engine.OcrTranslatedBlock

/**
 * Çevrilen Türkçe metin bloklarını orijinal ekran/fotoğraf koordinatlarının tam üzerine
 * okunaklı ve otomatik boyutlanan koyu cam kutular halinde çizer.
 */
class ScreenTranslationOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var blocks: List<OcrTranslatedBlock> = emptyList()
    private var boundsRect: RectF? = null
    private var showBoxes: Boolean = true

    private val boxBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EA0F172A")
        style = Paint.Style.FILL
    }
    private val boxBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#9938BDF8")
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        isFakeBoldText = false
    }

    fun setData(blocks: List<OcrTranslatedBlock>, containerBounds: RectF? = null) {
        this.blocks = blocks
        this.boundsRect = containerBounds
        this.showBoxes = true
        invalidate()
    }

    fun setOverlayVisible(visible: Boolean) {
        this.showBoxes = visible
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!showBoxes || blocks.isEmpty()) return

        val area = boundsRect ?: RectF(0f, 0f, width.toFloat(), height.toFloat())
        val pad = 10f

        for (block in blocks) {
            if (block.translated.isBlank()) continue

            val left = (area.left + block.boxNorm.left * area.width() - pad).coerceAtLeast(8f)
            val top = (area.top + block.boxNorm.top * area.height() - pad * 0.6f).coerceAtLeast(8f)
            val right = (area.left + block.boxNorm.right * area.width() + pad).coerceAtMost(width - 8f)
            val bottom = (area.top + block.boxNorm.bottom * area.height() + pad * 0.6f).coerceAtMost(height - 8f)

            val boxW = (right - left).coerceAtLeast(80f)
            val boxH = (bottom - top).coerceAtLeast(36f)
            val availW = (boxW - pad * 2).toInt().coerceAtLeast(48)

            // Kutunun boyutuna sığacak en ideal yazı boyutunu otomatik bul
            var fontSize = (boxH * 0.45f).coerceIn(22f, 44f)
            var layout: StaticLayout
            while (true) {
                textPaint.textSize = fontSize
                layout = StaticLayout.Builder
                    .obtain(block.translated, 0, block.translated.length, textPaint, availW)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setLineSpacing(2f, 1.05f)
                    .setIncludePad(false)
                    .build()
                if (layout.height <= boxH * 1.35f || fontSize <= 20f) break
                fontSize -= 3f
            }

            val finalBottom = maxOf(bottom, top + layout.height + pad * 1.4f).coerceAtMost(height - 8f)
            val drawRect = RectF(left, top, left + boxW, finalBottom)

            canvas.drawRoundRect(drawRect, 14f, 14f, boxBgPaint)
            canvas.drawRoundRect(drawRect, 14f, 14f, boxBorderPaint)

            canvas.save()
            canvas.clipRect(drawRect)
            canvas.translate(drawRect.left + pad, drawRect.top + pad * 0.65f)
            layout.draw(canvas)
            canvas.restore()
        }
    }
}

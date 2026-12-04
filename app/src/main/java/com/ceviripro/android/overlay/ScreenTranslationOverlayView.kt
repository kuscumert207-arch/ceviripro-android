package com.ceviripro.android.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.AttributeSet
import android.view.View
import com.ceviripro.android.engine.OcrTranslatedBlock

/**
 * Çevrilen Türkçe metin bloklarını, sayfanın kendi gerçek arka plan rengiyle birebir uyumlu,
 * çerçevesiz, doğal ve üst üste binmeyen (Google Lens / Samsung Circle-to-Search tarzı)
 * pürüzsüz bir görünümle orijinal metnin tam üzerine yerleştirir.
 */
class ScreenTranslationOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var blocks: List<OcrTranslatedBlock> = emptyList()
    private var boundsRect: RectF? = null
    private var showBoxes: Boolean = true

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }

    fun setData(blocks: List<OcrTranslatedBlock>, containerBounds: RectF? = null) {
        // Üstten alta sırala ki kutu çakışmalarını temizce önleyelim
        this.blocks = blocks.sortedBy { it.boxNorm.top }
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
        val padH = 6f
        val padV = 4f
        val drawnRects = mutableListOf<RectF>()

        for (i in blocks.indices) {
            val block = blocks[i]
            if (block.translated.isBlank()) continue

            val origLeft = area.left + block.boxNorm.left * area.width()
            val origTop = area.top + block.boxNorm.top * area.height()
            val origRight = area.left + block.boxNorm.right * area.width()
            val origBottom = area.top + block.boxNorm.bottom * area.height()

            val left = (origLeft - padH).coerceAtLeast(4f)
            val top = (origTop - padV).coerceAtLeast(4f)
            val right = (origRight + padH).coerceAtMost(width - 4f)
            val origH = (origBottom - origTop).coerceAtLeast(24f)

            // Alttaki bir sonraki yatay olarak örtüşen bloğun üstüne taşmamak için maksimum yükseklik hesapla
            var maxAllowedBottom = (origBottom + padV * 2.5f).coerceAtMost(height - 6f)
            for (j in (i + 1) until blocks.size) {
                val next = blocks[j]
                val nextLeft = area.left + next.boxNorm.left * area.width()
                val nextRight = area.left + next.boxNorm.right * area.width()
                val nextTop = area.top + next.boxNorm.top * area.height()
                val horizOverlap = minOf(right, nextRight) - maxOf(left, nextLeft)
                if (horizOverlap > 12f && nextTop > top + 8f) {
                    maxAllowedBottom = minOf(maxAllowedBottom, nextTop - 4f)
                    break
                }
            }

            // Üstteki çizilmiş kutularla çakışma varsa hafifçe aşağı kaydır veya sığdır
            var adjustedTop = top
            for (prev in drawnRects) {
                val hOverlap = minOf(right, prev.right) - maxOf(left, prev.left)
                if (hOverlap > 12f && adjustedTop < prev.bottom + 2f && origBottom > prev.top) {
                    adjustedTop = maxOf(adjustedTop, prev.bottom + 2f)
                }
            }

            val boxW = (right - left).coerceAtLeast(48f)
            val availW = (boxW - padH * 2).toInt().coerceAtLeast(36)
            val maxH = (maxAllowedBottom - adjustedTop).coerceAtLeast(origH * 0.9f)

            // Orijinal satır yüksekliğinden doğal başlangıç yazı boyutunu hesapla
            val estLineH = origH / block.lineCount.coerceAtLeast(1)
            var fontSize = (estLineH * 0.78f).coerceIn(22f, 52f)
            var layout: StaticLayout

            while (true) {
                textPaint.textSize = fontSize
                textPaint.color = block.textColor
                layout = StaticLayout.Builder
                    .obtain(block.translated, 0, block.translated.length, textPaint, availW)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setLineSpacing(1.5f, 1.04f)
                    .setIncludePad(false)
                    .build()
                if (layout.height <= maxH - padV * 2 || fontSize <= 18f) break
                fontSize -= 2.5f
            }

            val finalBottom = maxOf(origBottom + padV, adjustedTop + layout.height + padV * 2)
                .coerceAtMost(maxOf(maxAllowedBottom, adjustedTop + 26f))
            val drawRect = RectF(left, adjustedTop, left + boxW, finalBottom)
            drawnRects.add(drawRect)

            // %100 opak, sayfanın gerçek arka plan rengiyle birebir uyumlu temiz kaplama (çirkin çerçeve yok!)
            bgPaint.color = block.bgColor
            canvas.drawRoundRect(drawRect, 8f, 8f, bgPaint)

            canvas.save()
            canvas.clipRect(drawRect)
            canvas.translate(drawRect.left + padH, drawRect.top + padV)
            layout.draw(canvas)
            canvas.restore()
        }
    }
}

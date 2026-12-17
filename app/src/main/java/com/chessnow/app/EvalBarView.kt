package com.chessnow.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/** Vertical eval bar: white advantage from the bottom. */
class EvalBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var whiteChance = 0.5f
    private var label = "0.0"
    private val whitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F0F0F0") }
    private val blackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2A2A2A") }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#888888")
        textAlign = Paint.Align.CENTER
        textSize = 28f
    }

    fun setEvalCp(cp: Int?, mate: Int?, whiteToMove: Boolean) {
        whiteChance = when {
            mate != null -> {
                val m = if (whiteToMove) mate else -mate
                if (m > 0) 0.98f else 0.02f
            }
            cp != null -> {
                val v = if (whiteToMove) cp else -cp
                val x = (v / 400.0).coerceIn(-4.0, 4.0)
                (1.0 / (1.0 + Math.exp(-x))).toFloat()
            }
            else -> 0.5f
        }
        invalidate()
    }

    fun setLabel(text: String) {
        label = text
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val h = height.toFloat()
        val w = width.toFloat()
        val whiteH = h * whiteChance
        canvas.drawRect(0f, h - whiteH, w, h, whitePaint)
        canvas.drawRect(0f, 0f, w, h - whiteH, blackPaint)
        canvas.drawText(label, w / 2f, h / 2f + textPaint.textSize / 3, textPaint)
    }
}

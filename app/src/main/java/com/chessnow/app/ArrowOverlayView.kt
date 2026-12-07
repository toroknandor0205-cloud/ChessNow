package com.chessnow.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class ArrowHint(
    val fromSq: Int,
    val toSq: Int,
    val percent: Int,
    val primary: Boolean
)

/**
 * Full-screen transparent view that draws move arrows + % labels on the detected board.
 */
class ArrowOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var boardRect: Rect? = null
    var flipped: Boolean = false
    var arrows: List<ArrowHint> = emptyList()
        set(value) {
            field = value
            invalidate()
        }

    private val paintArrow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val paintFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val paintText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val paintBadge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val paintSquare = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val board = boardRect ?: return
        if (arrows.isEmpty()) return

        // Highlight destination squares
        for ((i, a) in arrows.withIndex()) {
            val (_, to) = endpoints(board, a)
            val cell = cellSize(board)
            val color = if (a.primary) 0x664CAF50 else 0x66FFC107
            paintSquare.color = color
            canvas.drawRect(
                to.first - cell * 0.45f,
                to.second - cell * 0.45f,
                to.first + cell * 0.45f,
                to.second + cell * 0.45f,
                paintSquare
            )
        }

        for (a in arrows) {
            val (from, to) = endpoints(board, a)
            val primary = a.primary
            paintArrow.color = if (primary) 0xFF4CAF50.toInt() else 0xFF26C6DA.toInt()
            paintArrow.strokeWidth = if (primary) cellSize(board) * 0.12f else cellSize(board) * 0.08f
            paintFill.color = paintArrow.color

            drawArrow(canvas, from.first, from.second, to.first, to.second, paintArrow.strokeWidth)

            // % badge near destination
            val label = "${a.percent}%"
            paintText.textSize = cellSize(board) * 0.22f
            val tw = paintText.measureText(label)
            val th = paintText.textSize
            val bx = to.first
            val by = to.second - cellSize(board) * 0.35f
            paintBadge.color = 0xCC212121.toInt()
            canvas.drawRoundRect(
                RectF(bx - tw / 2 - 10, by - th, bx + tw / 2 + 10, by + 8),
                12f, 12f, paintBadge
            )
            canvas.drawText(label, bx, by, paintText)
        }
    }

    private fun cellSize(board: Rect): Float = board.width() / 8f

    private fun endpoints(board: Rect, a: ArrowHint): Pair<Pair<Float, Float>, Pair<Float, Float>> {
        val from = BoardVision.squareToScreen(board, a.fromSq, flipped)
        val to = BoardVision.squareToScreen(board, a.toSq, flipped)
        return from to to
    }

    private fun drawArrow(
        canvas: Canvas,
        x0: Float, y0: Float,
        x1: Float, y1: Float,
        width: Float
    ) {
        val dx = x1 - x0
        val dy = y1 - y0
        val len = sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
        val ux = dx / len
        val uy = dy / len

        // shorten so head sits inside target square
        val shorten = cellSize(boardRect!!) * 0.25f
        val sx = x0 + ux * shorten * 0.5f
        val sy = y0 + uy * shorten * 0.5f
        val ex = x1 - ux * shorten
        val ey = y1 - uy * shorten

        canvas.drawLine(sx, sy, ex, ey, paintArrow)

        // arrow head
        val head = width * 2.2f
        val angle = atan2(dy, dx)
        val path = Path()
        path.moveTo(ex, ey)
        path.lineTo(
            (ex - head * cos(angle - 0.45)).toFloat(),
            (ey - head * sin(angle - 0.45)).toFloat()
        )
        path.lineTo(
            (ex - head * cos(angle + 0.45)).toFloat(),
            (ey - head * sin(angle + 0.45)).toFloat()
        )
        path.close()
        canvas.drawPath(path, paintFill)
    }
}

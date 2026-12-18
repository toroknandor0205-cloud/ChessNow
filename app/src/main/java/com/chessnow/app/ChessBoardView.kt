package com.chessnow.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Interactive board — geometric pieces with soft shadow (phone + tablet identical). */
class ChessBoardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    data class Arrow(val from: Int, val to: Int, val rank: Int)

    interface Listener {
        fun onPositionChanged(fen: String, lastSan: String?)
        fun onSelectionChanged()
    }

    var listener: Listener? = null

    private var board: ChessEngine.Board = ChessEngine.Board.fromFen(START_FEN)
    private var selected: Int? = null
    private var legalTargets: Set<Int> = emptySet()
    private var lastFrom: Int? = null
    private var lastTo: Int? = null
    private var flipped = false
    private var arrows: List<Arrow> = emptyList()

    private val lightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#D4DCC0") }
    private val darkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#5F8A52") }
    private val selectPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E8D44D") }
    private val lastPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#A8C45A") }
    private val targetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1B1B1B"); style = Paint.Style.FILL; alpha = 110
    }
    private val captureRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1B1B1B"); style = Paint.Style.STROKE; alpha = 170
    }

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#40000000"); style = Paint.Style.FILL
    }
    private val whiteFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F7F6F2"); style = Paint.Style.FILL
    }
    private val blackFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#222226"); style = Paint.Style.FILL
    }
    private val whiteStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1A1A1A"); style = Paint.Style.STROKE; strokeWidth = 2.4f
    }
    private val blackStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0A0A0A"); style = Paint.Style.STROKE; strokeWidth = 2.4f
    }
    private val whiteDetail = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#3A3A3A"); style = Paint.Style.STROKE; strokeWidth = 1.8f
    }
    private val blackDetail = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#C8C8C8"); style = Paint.Style.STROKE; strokeWidth = 1.8f
    }

    private val arrowStroke = arrayOf(
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#22C55E"); style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND; alpha = 210
        },
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#3B82F6"); style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND; alpha = 190
        },
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F59E0B"); style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND; alpha = 170
        }
    )
    private val arrowFill = arrayOf(
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#22C55E"); alpha = 210 },
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#3B82F6"); alpha = 190 },
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F59E0B"); alpha = 170 }
    )

    fun getFen(): String = board.toFen()
    fun isFlipped(): Boolean = flipped

    fun setEngineArrows(moves: List<Arrow>) {
        arrows = moves.take(3)
        invalidate()
    }

    fun clearArrows() {
        arrows = emptyList()
        invalidate()
    }

    fun setFen(fen: String) {
        try {
            board = ChessEngine.Board.fromFen(normalizeFen(fen))
            selected = null
            legalTargets = emptySet()
            lastFrom = null
            lastTo = null
            arrows = emptyList()
            invalidate()
            listener?.onPositionChanged(board.toFen(), null)
        } catch (_: Exception) {
        }
    }

    fun resetStart() = setFen(START_FEN)

    fun flipBoard() {
        flipped = !flipped
        invalidate()
    }

    fun flipSideToMove() {
        board.whiteToMove = !board.whiteToMove
        selected = null
        legalTargets = emptySet()
        arrows = emptyList()
        invalidate()
        listener?.onPositionChanged(board.toFen(), null)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val size = when {
            MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED -> h
            MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED -> w
            else -> min(w, h)
        }.coerceAtLeast(200)
        setMeasuredDimension(size, size)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = min(width, height).toFloat()
        val sq = size / 8f

        for (rank in 0..7) {
            for (file in 0..7) {
                val dRank = if (flipped) rank else 7 - rank
                val dFile = if (flipped) 7 - file else file
                val idx = dFile + dRank * 8
                val left = file * sq
                val top = rank * sq
                val isLight = (file + rank) % 2 == 0
                val paint = when {
                    selected == idx -> selectPaint
                    lastFrom == idx || lastTo == idx -> lastPaint
                    isLight -> lightPaint
                    else -> darkPaint
                }
                canvas.drawRect(left, top, left + sq, top + sq, paint)

                if (idx in legalTargets) {
                    if (board.pieceAt(idx) == null) {
                        canvas.drawCircle(left + sq / 2, top + sq / 2, sq * 0.14f, targetPaint)
                    } else {
                        captureRing.strokeWidth = sq * 0.06f
                        canvas.drawCircle(left + sq / 2, top + sq / 2, sq * 0.42f, captureRing)
                    }
                }
            }
        }

        for (rank in 0..7) {
            for (file in 0..7) {
                val dRank = if (flipped) rank else 7 - rank
                val dFile = if (flipped) 7 - file else file
                val idx = dFile + dRank * 8
                val piece = board.pieceAt(idx) ?: continue
                drawPiece(canvas, piece, file * sq, rank * sq, sq)
            }
        }

        arrows.forEachIndexed { i, a ->
            drawArrow(canvas, a.from, a.to, sq, i.coerceAtMost(2))
        }
    }

    private fun drawPiece(canvas: Canvas, p: Char, left: Float, top: Float, sq: Float) {
        val white = p.isUpperCase()
        val fill = if (white) whiteFill else blackFill
        val stroke = if (white) whiteStroke else blackStroke
        val detail = if (white) whiteDetail else blackDetail
        stroke.strokeWidth = sq * 0.05f
        detail.strokeWidth = sq * 0.034f

        val cx = left + sq / 2f
        val cy = top + sq / 2f
        val s = sq * 0.82f
        val path = Path()

        when (p.lowercaseChar()) {
            'p' -> {
                path.addRoundRect(RectF(cx - s * 0.30f, cy + s * 0.24f, cx + s * 0.30f, cy + s * 0.40f), s * 0.08f, s * 0.08f, Path.Direction.CW)
                path.addRoundRect(RectF(cx - s * 0.12f, cy - s * 0.02f, cx + s * 0.12f, cy + s * 0.26f), s * 0.04f, s * 0.04f, Path.Direction.CW)
                path.addCircle(cx, cy - s * 0.20f, s * 0.20f, Path.Direction.CW)
            }
            'r' -> {
                path.addRoundRect(RectF(cx - s * 0.32f, cy + s * 0.20f, cx + s * 0.32f, cy + s * 0.40f), s * 0.05f, s * 0.05f, Path.Direction.CW)
                path.addRect(cx - s * 0.24f, cy - s * 0.06f, cx + s * 0.24f, cy + s * 0.22f, Path.Direction.CW)
                val bw = s * 0.13f
                val gap = s * 0.05f
                var x = cx - s * 0.28f
                repeat(3) {
                    path.addRect(x, cy - s * 0.34f, x + bw, cy - s * 0.06f, Path.Direction.CW)
                    x += bw + gap
                }
            }
            'n' -> {
                path.moveTo(cx - s * 0.30f, cy + s * 0.38f)
                path.lineTo(cx + s * 0.30f, cy + s * 0.38f)
                path.lineTo(cx + s * 0.20f, cy + s * 0.12f)
                path.lineTo(cx + s * 0.32f, cy - s * 0.02f)
                path.lineTo(cx + s * 0.14f, cy - s * 0.20f)
                path.lineTo(cx + s * 0.26f, cy - s * 0.36f)
                path.lineTo(cx + s * 0.02f, cy - s * 0.30f)
                path.lineTo(cx - s * 0.16f, cy - s * 0.14f)
                path.lineTo(cx - s * 0.34f, cy - s * 0.02f)
                path.lineTo(cx - s * 0.24f, cy + s * 0.14f)
                path.close()
            }
            'b' -> {
                path.addRoundRect(RectF(cx - s * 0.30f, cy + s * 0.24f, cx + s * 0.30f, cy + s * 0.40f), s * 0.06f, s * 0.06f, Path.Direction.CW)
                path.moveTo(cx - s * 0.20f, cy + s * 0.24f)
                path.quadTo(cx - s * 0.30f, cy - s * 0.02f, cx, cy - s * 0.34f)
                path.quadTo(cx + s * 0.30f, cy - s * 0.02f, cx + s * 0.20f, cy + s * 0.24f)
                path.close()
                path.addCircle(cx, cy - s * 0.38f, s * 0.08f, Path.Direction.CW)
            }
            'q' -> {
                path.addRoundRect(RectF(cx - s * 0.32f, cy + s * 0.24f, cx + s * 0.32f, cy + s * 0.40f), s * 0.06f, s * 0.06f, Path.Direction.CW)
                path.addOval(RectF(cx - s * 0.26f, cy - s * 0.06f, cx + s * 0.26f, cy + s * 0.26f), Path.Direction.CW)
                val pts = floatArrayOf(-0.30f, -0.08f, 0f, -0.38f, 0.30f, -0.08f, -0.15f, -0.28f, 0.15f, -0.28f)
                for (i in 0 until pts.size step 2) {
                    path.addCircle(cx + pts[i] * s, cy + pts[i + 1] * s, s * 0.06f, Path.Direction.CW)
                }
            }
            'k' -> {
                path.addRoundRect(RectF(cx - s * 0.32f, cy + s * 0.24f, cx + s * 0.32f, cy + s * 0.40f), s * 0.06f, s * 0.06f, Path.Direction.CW)
                path.addOval(RectF(cx - s * 0.24f, cy - s * 0.08f, cx + s * 0.24f, cy + s * 0.26f), Path.Direction.CW)
                path.addRect(cx - s * 0.055f, cy - s * 0.40f, cx + s * 0.055f, cy - s * 0.10f, Path.Direction.CW)
                path.addRect(cx - s * 0.16f, cy - s * 0.32f, cx + s * 0.16f, cy - s * 0.22f, Path.Direction.CW)
            }
            else -> path.addCircle(cx, cy, s * 0.28f, Path.Direction.CW)
        }

        // Soft shadow
        canvas.save()
        canvas.translate(sq * 0.03f, sq * 0.04f)
        canvas.drawPath(path, shadowPaint)
        canvas.restore()

        canvas.drawPath(path, fill)
        canvas.drawPath(path, stroke)

        if (p.lowercaseChar() == 'b') {
            canvas.drawLine(cx, cy - s * 0.22f, cx, cy + s * 0.10f, detail)
        }
        if (p.lowercaseChar() == 'n') {
            canvas.drawCircle(cx + s * 0.06f, cy - s * 0.18f, s * 0.035f, detail)
        }
    }

    private fun squareCenter(sqIndex: Int, sq: Float): Pair<Float, Float> {
        val file = sqIndex % 8
        val rank = sqIndex / 8
        val f = if (flipped) 7 - file else file
        val r = if (flipped) rank else 7 - rank
        return (f + 0.5f) * sq to (r + 0.5f) * sq
    }

    private fun drawArrow(canvas: Canvas, from: Int, to: Int, sq: Float, rank: Int) {
        val (x1, y1) = squareCenter(from, sq)
        val (x2, y2) = squareCenter(to, sq)
        val stroke = arrowStroke[rank]
        val fill = arrowFill[rank]
        stroke.strokeWidth = sq * (0.18f - rank * 0.03f)

        val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
        val sx = x1 + cos(angle).toFloat() * sq * 0.18f
        val sy = y1 + sin(angle).toFloat() * sq * 0.18f
        val ex = x2 - cos(angle).toFloat() * sq * 0.22f
        val ey = y2 - sin(angle).toFloat() * sq * 0.22f
        canvas.drawLine(sx, sy, ex, ey, stroke)

        val head = sq * 0.30f
        val path = Path()
        val tipX = x2 - cos(angle).toFloat() * sq * 0.08f
        val tipY = y2 - sin(angle).toFloat() * sq * 0.08f
        path.moveTo(tipX, tipY)
        path.lineTo(
            (ex - head * cos(angle - 0.55)).toFloat(),
            (ey - head * sin(angle - 0.55)).toFloat()
        )
        path.lineTo(
            (ex - head * cos(angle + 0.55)).toFloat(),
            (ey - head * sin(angle + 0.55)).toFloat()
        )
        path.close()
        canvas.drawPath(path, fill)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_DOWN) return true
        val size = min(width, height).toFloat()
        val sq = size / 8f
        val file = (event.x / sq).toInt().coerceIn(0, 7)
        val rank = (event.y / sq).toInt().coerceIn(0, 7)
        val dRank = if (flipped) rank else 7 - rank
        val dFile = if (flipped) 7 - file else file
        onSquareTapped(dFile + dRank * 8)
        return true
    }

    private fun onSquareTapped(idx: Int) {
        val sel = selected
        if (sel == null) {
            val p = board.pieceAt(idx) ?: return
            if (p.isUpperCase() != board.whiteToMove) return
            selected = idx
            legalTargets = board.generateLegalMoves().filter { it.from == idx }.map { it.to }.toSet()
            invalidate()
            listener?.onSelectionChanged()
            return
        }
        if (sel == idx) {
            selected = null
            legalTargets = emptySet()
            invalidate()
            return
        }
        val move = board.generateLegalMoves().find { it.from == sel && it.to == idx }
        if (move == null) {
            val p = board.pieceAt(idx)
            if (p != null && p.isUpperCase() == board.whiteToMove) {
                selected = idx
                legalTargets = board.generateLegalMoves().filter { it.from == idx }.map { it.to }.toSet()
            } else {
                selected = null
                legalTargets = emptySet()
            }
            invalidate()
            return
        }
        val san = move.toSanApprox(board)
        board.makeMove(move)
        lastFrom = move.from
        lastTo = move.to
        selected = null
        legalTargets = emptySet()
        arrows = emptyList()
        invalidate()
        listener?.onPositionChanged(board.toFen(), san)
    }

    companion object {
        const val START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
        fun normalizeFen(fen: String): String {
            val t = fen.trim()
            val parts = t.split("\\s+".toRegex())
            return if (parts.size == 1 && t.contains('/')) "$t w - - 0 1" else t
        }
    }
}

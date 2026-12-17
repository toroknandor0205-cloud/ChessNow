package com.chessnow.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.min

/**
 * Interactive chess board: tap a piece, tap a destination.
 * Mirrors Chessigma-style play-through analysis.
 */
class ChessBoardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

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

    private val lightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E8EDD5") }
    private val darkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#769656") }
    private val selectPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F6F669") }
    private val lastPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#CDD26A") }
    private val targetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#444444")
        style = Paint.Style.FILL
        alpha = 90
    }
    private val captureRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#222222")
        style = Paint.Style.STROKE
        strokeWidth = 4f
        alpha = 140
    }
    private val piecePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
        isFakeBoldText = true
    }

    fun getFen(): String = board.toFen()
    fun isFlipped(): Boolean = flipped
    fun getBoard(): ChessEngine.Board = board

    fun setFen(fen: String) {
        try {
            board = ChessEngine.Board.fromFen(normalizeFen(fen))
            selected = null
            legalTargets = emptySet()
            lastFrom = null
            lastTo = null
            invalidate()
            listener?.onPositionChanged(board.toFen(), null)
        } catch (_: Exception) {
        }
    }

    fun resetStart() {
        setFen(START_FEN)
    }

    fun flipBoard() {
        flipped = !flipped
        invalidate()
    }

    fun flipSideToMove() {
        board.whiteToMove = !board.whiteToMove
        selected = null
        legalTargets = emptySet()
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
        piecePaint.textSize = sq * 0.72f

        for (rank in 0..7) {
            for (file in 0..7) {
                val displayRank = if (flipped) rank else 7 - rank
                val displayFile = if (flipped) 7 - file else file
                val sqIndex = displayFile + displayRank * 8

                val left = file * sq
                val top = rank * sq
                val rect = RectF(left, top, left + sq, top + sq)

                val isLight = (file + rank) % 2 == 0
                val paint = when {
                    selected == sqIndex -> selectPaint
                    lastFrom == sqIndex || lastTo == sqIndex -> lastPaint
                    isLight -> lightPaint
                    else -> darkPaint
                }
                canvas.drawRect(rect, paint)

                if (sqIndex in legalTargets) {
                    val piece = board.pieceAt(sqIndex)
                    if (piece == null) {
                        canvas.drawCircle(left + sq / 2, top + sq / 2, sq * 0.15f, targetPaint)
                    } else {
                        canvas.drawCircle(left + sq / 2, top + sq / 2, sq * 0.42f, captureRing)
                    }
                }

                val piece = board.pieceAt(sqIndex)
                if (piece != null) {
                    val glyph = glyph(piece)
                    val y = top + sq / 2f - (piecePaint.descent() + piecePaint.ascent()) / 2f
                    piecePaint.color = if (piece.isUpperCase()) Color.WHITE else Color.BLACK
                    if (piece.isUpperCase()) {
                        piecePaint.setShadowLayer(2f, 1f, 1f, Color.DKGRAY)
                    } else {
                        piecePaint.clearShadowLayer()
                    }
                    canvas.drawText(glyph, left + sq / 2f, y, piecePaint)
                    piecePaint.clearShadowLayer()
                }
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_DOWN) return true
        val size = min(width, height).toFloat()
        val sq = size / 8f
        val file = (event.x / sq).toInt().coerceIn(0, 7)
        val rank = (event.y / sq).toInt().coerceIn(0, 7)
        val displayRank = if (flipped) rank else 7 - rank
        val displayFile = if (flipped) 7 - file else file
        val idx = displayFile + displayRank * 8
        onSquareTapped(idx)
        return true
    }

    private fun onSquareTapped(idx: Int) {
        val sel = selected
        if (sel == null) {
            val p = board.pieceAt(idx) ?: return
            val isWhite = p.isUpperCase()
            if (isWhite != board.whiteToMove) return
            selected = idx
            legalTargets = board.generateLegalMoves()
                .filter { it.from == idx }
                .map { it.to }
                .toSet()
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
                invalidate()
            } else {
                selected = null
                legalTargets = emptySet()
                invalidate()
            }
            return
        }

        val san = move.toSanApprox(board)
        board.makeMove(move)
        lastFrom = move.from
        lastTo = move.to
        selected = null
        legalTargets = emptySet()
        invalidate()
        listener?.onPositionChanged(board.toFen(), san)
    }

    private fun glyph(p: Char): String = when (p) {
        'K' -> "♔"; 'Q' -> "♕"; 'R' -> "♖"; 'B' -> "♗"; 'N' -> "♘"; 'P' -> "♙"
        'k' -> "♚"; 'q' -> "♛"; 'r' -> "♜"; 'b' -> "♝"; 'n' -> "♞"; 'p' -> "♟"
        else -> p.toString()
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

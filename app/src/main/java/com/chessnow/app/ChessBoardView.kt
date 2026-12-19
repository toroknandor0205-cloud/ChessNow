package com.chessnow.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Interactive board — Cburnett pieces, a-h/1-8, themes, long-press arrows. */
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
    private var engineArrows: List<Arrow> = emptyList()
    private var userArrows: MutableList<Arrow> = mutableListOf()
    private var showCoordinates = true

    private var arrowDrawFrom: Int? = null
    private var longPressArmed = false

    private val lightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val darkPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val selectPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F6F669") }
    private val lastPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#CDD26A") }
    private val targetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1B1B1B"); style = Paint.Style.FILL; alpha = 110
    }
    private val captureRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1B1B1B"); style = Paint.Style.STROKE; alpha = 170
    }

    private val coordOnLight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }
    private val coordOnDark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }

    private val pieceDrawables: Map<Char, Drawable?> = mapOf(
        'K' to ContextCompat.getDrawable(context, R.drawable.piece_wk),
        'Q' to ContextCompat.getDrawable(context, R.drawable.piece_wq),
        'R' to ContextCompat.getDrawable(context, R.drawable.piece_wr),
        'B' to ContextCompat.getDrawable(context, R.drawable.piece_wb),
        'N' to ContextCompat.getDrawable(context, R.drawable.piece_wn),
        'P' to ContextCompat.getDrawable(context, R.drawable.piece_wp),
        'k' to ContextCompat.getDrawable(context, R.drawable.piece_bk),
        'q' to ContextCompat.getDrawable(context, R.drawable.piece_bq),
        'r' to ContextCompat.getDrawable(context, R.drawable.piece_br),
        'b' to ContextCompat.getDrawable(context, R.drawable.piece_bb),
        'n' to ContextCompat.getDrawable(context, R.drawable.piece_bn),
        'p' to ContextCompat.getDrawable(context, R.drawable.piece_bp)
    )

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
        },
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#EF4444"); style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND; alpha = 200
        }
    )
    private val arrowFill = arrayOf(
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#22C55E"); alpha = 210 },
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#3B82F6"); alpha = 190 },
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F59E0B"); alpha = 170 },
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#EF4444"); alpha = 200 }
    )

    private val longPressRunnable = Runnable {
        longPressArmed = true
        arrowDrawFrom = selected ?: squareAtLastDown
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
    }
    private var squareAtLastDown: Int? = null

    init {
        applyTheme(AppPrefs.boardTheme(context))
    }

    fun applyTheme(theme: AppPrefs.BoardTheme) {
        lightPaint.color = Color.parseColor(theme.light)
        darkPaint.color = Color.parseColor(theme.dark)
        coordOnLight.color = Color.parseColor(theme.dark)
        coordOnDark.color = Color.parseColor(theme.light)
        invalidate()
    }

    fun getFen(): String = board.toFen()
    fun isFlipped(): Boolean = flipped

    fun setShowCoordinates(show: Boolean) {
        showCoordinates = show
        invalidate()
    }

    fun setEngineArrows(moves: List<Arrow>) {
        engineArrows = moves.take(3)
        invalidate()
    }

    fun clearArrows() {
        engineArrows = emptyList()
        invalidate()
    }

    fun clearUserArrows() {
        userArrows.clear()
        invalidate()
    }

    fun setFen(fen: String) {
        try {
            board = ChessEngine.Board.fromFen(normalizeFen(fen))
            selected = null
            legalTargets = emptySet()
            lastFrom = null
            lastTo = null
            engineArrows = emptyList()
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

    fun setFlipped(value: Boolean) {
        if (flipped != value) {
            flipped = value
            invalidate()
        }
    }

    fun flipSideToMove() {
        board.whiteToMove = !board.whiteToMove
        selected = null
        legalTargets = emptySet()
        engineArrows = emptyList()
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

        coordOnLight.textSize = sq * 0.18f
        coordOnDark.textSize = sq * 0.18f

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

                if (showCoordinates) {
                    val labelPaint = if (isLight) coordOnLight else coordOnDark
                    if (file == 0) {
                        canvas.drawText((dRank + 1).toString(), left + sq * 0.06f, top + sq * 0.22f, labelPaint)
                    }
                    if (rank == 7) {
                        val fileLabel = ('a' + dFile).toString()
                        val tw = labelPaint.measureText(fileLabel)
                        canvas.drawText(fileLabel, left + sq - tw - sq * 0.06f, top + sq - sq * 0.08f, labelPaint)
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
                drawPieceAsset(canvas, piece, file * sq, rank * sq, sq)
            }
        }

        engineArrows.forEachIndexed { i, a -> drawArrow(canvas, a.from, a.to, sq, i.coerceAtMost(2)) }
        userArrows.forEach { a -> drawArrow(canvas, a.from, a.to, sq, 3) }
    }

    private fun drawPieceAsset(canvas: Canvas, p: Char, left: Float, top: Float, sq: Float) {
        val d = pieceDrawables[p] ?: return
        val pad = sq * 0.06f
        d.setBounds((left + pad).toInt(), (top + pad).toInt(), (left + sq - pad).toInt(), (top + sq - pad).toInt())
        d.draw(canvas)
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
        val ri = rank.coerceIn(0, arrowStroke.lastIndex)
        val stroke = arrowStroke[ri]
        val fill = arrowFill[ri]
        stroke.strokeWidth = sq * (0.18f - min(ri, 2) * 0.03f)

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
        path.lineTo((ex - head * cos(angle - 0.55)).toFloat(), (ey - head * sin(angle - 0.55)).toFloat())
        path.lineTo((ex - head * cos(angle + 0.55)).toFloat(), (ey - head * sin(angle + 0.55)).toFloat())
        path.close()
        canvas.drawPath(path, fill)
    }

    private fun squareFromTouch(x: Float, y: Float): Int {
        val size = min(width, height).toFloat()
        val sq = size / 8f
        val file = (x / sq).toInt().coerceIn(0, 7)
        val rank = (y / sq).toInt().coerceIn(0, 7)
        val dRank = if (flipped) rank else 7 - rank
        val dFile = if (flipped) 7 - file else file
        return dFile + dRank * 8
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                squareAtLastDown = squareFromTouch(event.x, event.y)
                longPressArmed = false
                arrowDrawFrom = null
                removeCallbacks(longPressRunnable)
                postDelayed(longPressRunnable, 450L)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                // cancel long-press if moved far
                val from = squareAtLastDown ?: return true
                val cur = squareFromTouch(event.x, event.y)
                if (cur != from && !longPressArmed) {
                    removeCallbacks(longPressRunnable)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
                val from = arrowDrawFrom
                val to = squareFromTouch(event.x, event.y)
                if (longPressArmed && from != null && from != to) {
                    // toggle user arrow
                    val existing = userArrows.indexOfFirst { it.from == from && it.to == to }
                    if (existing >= 0) userArrows.removeAt(existing)
                    else userArrows.add(Arrow(from, to, 3))
                    invalidate()
                } else if (!longPressArmed && event.action == MotionEvent.ACTION_UP) {
                    onSquareTapped(to)
                }
                longPressArmed = false
                arrowDrawFrom = null
                return true
            }
        }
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
        engineArrows = emptyList()
        userArrows.clear()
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

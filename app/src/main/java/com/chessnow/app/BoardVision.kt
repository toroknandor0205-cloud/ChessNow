package com.chessnow.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Learn on START → lock FEN.
 * Track by matching screen occupancy to legal positions (1–2 plies).
 * Calibrated empty-square thresholds at Learn for chess.com greens.
 */
object BoardVision {

    data class BoardRegion(val bounds: Rect, val flipped: Boolean = false)

    data class VisionResult(
        val fen: String,
        val board: BoardRegion,
        val confidence: Float
    )

    private const val START_FEN =
        "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

    private var learned = false
    private var currentFen: String = START_FEN
    private var boardBounds: Rect? = null
    private var flippedState = false

    // Calibrated at Learn: mean variance for empty light/dark squares
    private var emptyVarLight = 40.0
    private var emptyVarDark = 40.0
    private var pieceVarThreshold = 140.0

    fun isLearned(): Boolean = learned
    fun currentPosition(): String = currentFen

    fun resetLearn() {
        learned = false
        currentFen = START_FEN
        boardBounds = null
    }

    fun learnFromStart(bitmap: Bitmap, flipped: Boolean): Boolean {
        val region = findBoard(bitmap) ?: fallbackBoard(bitmap)
        flippedState = flipped
        boardBounds = Rect(region.bounds)
        currentFen = START_FEN
        calibrateEmpty(bitmap, region.bounds)
        learned = true
        return true
    }

    fun analyzeScreenshot(bitmap: Bitmap, preferFlipped: Boolean = false): VisionResult? {
        val region = findBoard(bitmap)
            ?: boardBounds?.let { BoardRegion(it) }
            ?: fallbackBoard(bitmap)

        val board = region.bounds
        boardBounds = Rect(board)
        val occ = readOccupancy(bitmap, board)

        if (!learned) {
            if (isStartLike(occ)) {
                currentFen = START_FEN
                flippedState = preferFlipped
                calibrateEmpty(bitmap, board)
                learned = true
                return VisionResult(START_FEN, region.copy(flipped = preferFlipped), 0.7f)
            }
            return VisionResult(currentFen, region.copy(flipped = preferFlipped), 0.3f)
        }

        val flipped = flippedState

        val expected = try {
            occupancyFromFen(ChessEngine.Board.fromFen(currentFen), flipped)
        } catch (_: Exception) {
            null
        }

        if (expected != null) {
            val (_, diff) = scoreOcc(expected, occ)
            if (diff <= 1) {
                return VisionResult(currentFen, region.copy(flipped = flipped), 0.98f)
            }
        }

        val matched = matchByOccupancy(currentFen, occ, flipped)
        if (matched != null) {
            currentFen = matched.first
            return VisionResult(matched.first, region.copy(flipped = flipped), matched.second)
        }

        return VisionResult(currentFen, region.copy(flipped = flipped), 0.4f)
    }

    private fun matchByOccupancy(
        fen: String,
        observed: Array<BooleanArray>,
        flipped: Boolean
    ): Pair<String, Float>? {
        return try {
            val board = ChessEngine.Board.fromFen(fen)
            val moves = board.generateLegalMoves()
            if (moves.isEmpty()) return null

            var bestFen: String? = null
            var bestScore = -1
            var bestDiff = 64

            fun consider(b: ChessEngine.Board) {
                val exp = occupancyFromFen(b, flipped)
                val (score, diff) = scoreOcc(exp, observed)
                if (score > bestScore || (score == bestScore && diff < bestDiff)) {
                    bestScore = score
                    bestDiff = diff
                    bestFen = fenAfter(b)
                }
            }

            for (m in moves) {
                val copy = board.copy()
                copy.makeMove(m)
                consider(copy)
            }

            // Opponent already moved: search 2 plies
            if (bestDiff > 1) {
                for (m1 in moves) {
                    val mid = board.copy()
                    mid.makeMove(m1)
                    for (m2 in mid.generateLegalMoves()) {
                        val end = mid.copy()
                        end.makeMove(m2)
                        consider(end)
                    }
                }
            }

            // Accept if almost all squares agree
            if (bestFen != null && bestScore >= 60 && bestDiff <= 4) {
                val conf = when {
                    bestDiff == 0 -> 0.98f
                    bestDiff <= 1 -> 0.92f
                    bestDiff <= 2 -> 0.85f
                    else -> 0.7f
                }
                return bestFen to conf
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun scoreOcc(expected: Array<BooleanArray>, observed: Array<BooleanArray>): Pair<Int, Int> {
        var match = 0
        var diff = 0
        for (r in 0 until 8) for (f in 0 until 8) {
            if (expected[r][f] == observed[r][f]) match++ else diff++
        }
        return match to diff
    }

    private fun occupancyFromFen(b: ChessEngine.Board, flipped: Boolean): Array<BooleanArray> {
        val grid = Array(8) { BooleanArray(8) }
        for (sq in 0 until 64) {
            if (b.pieceAt(sq) == null) continue
            val engFile = sq % 8
            val engRank = sq / 8
            val screenFile = if (flipped) 7 - engFile else engFile
            val screenRank = if (flipped) engRank else 7 - engRank
            grid[screenRank][screenFile] = true
        }
        return grid
    }

    private fun fenAfter(b: ChessEngine.Board): String {
        val sb = StringBuilder()
        for (rank in 7 downTo 0) {
            var empty = 0
            for (file in 0..7) {
                val p = b.pieceAt(file + rank * 8)
                if (p == null) empty++
                else {
                    if (empty > 0) { sb.append(empty); empty = 0 }
                    sb.append(p)
                }
            }
            if (empty > 0) sb.append(empty)
            if (rank > 0) sb.append('/')
        }
        val side = if (b.whiteToMove) "w" else "b"
        val castle = if (b.castling.isBlank()) "-" else b.castling
        val ep = if (b.epSquare == null) "-" else {
            val sq = b.epSquare!!
            "${'a' + sq % 8}${1 + sq / 8}"
        }
        return "$sb $side $castle $ep 0 1"
    }

    /** At START: ranks 2–5 empty → calibrate empty variance for light/dark. */
    private fun calibrateEmpty(bmp: Bitmap, board: Rect) {
        val light = mutableListOf<Double>()
        val dark = mutableListOf<Double>()
        val piece = mutableListOf<Double>()
        for (rank in 0 until 8) {
            for (file in 0 until 8) {
                val cell = cellRect(board, file, rank)
                val v = cellVariance(bmp, cell)
                val isLight = (file + rank) % 2 == 0
                // START: ranks 2–5 empty (screen ranks if white at bottom: 2,3,4,5)
                val emptyRank = rank in 2..5
                if (emptyRank) {
                    if (isLight) light += v else dark += v
                } else {
                    piece += v
                }
            }
        }
        emptyVarLight = light.average().takeIf { !it.isNaN() } ?: 40.0
        emptyVarDark = dark.average().takeIf { !it.isNaN() } ?: 40.0
        val pieceMean = piece.average().takeIf { !it.isNaN() } ?: 200.0
        val emptyMean = (emptyVarLight + emptyVarDark) / 2.0
        // Threshold midway, biased toward catching pieces
        pieceVarThreshold = (emptyMean + pieceMean) / 2.0
        if (pieceVarThreshold < emptyMean + 25) {
            pieceVarThreshold = emptyMean + 35
        }
    }

    fun findBoard(bitmap: Bitmap): BoardRegion? {
        val w = bitmap.width
        val h = bitmap.height
        var best: Rect? = null
        var bestScore = 0.0

        // chess.com board is large and near center / upper-middle
        val minSize = min(w, h) * 2 / 5
        val maxSize = min(w, h)

        var size = maxSize
        while (size >= minSize) {
            val step = (size / 10).coerceAtLeast(6)
            val topMax = h - size
            val leftMax = w - size
            var top = 0
            while (top <= topMax) {
                var left = 0
                while (left <= leftMax) {
                    val r = Rect(left, top, left + size, top + size)
                    val s = boardScore(bitmap, r)
                    if (s > bestScore) {
                        bestScore = s
                        best = Rect(r)
                    }
                    left += step
                }
                top += step
            }
            size = (size * 0.88).toInt()
        }

        return if (best != null && bestScore > 0.42) BoardRegion(best) else null
    }

    private fun fallbackBoard(bitmap: Bitmap): BoardRegion {
        val w = bitmap.width
        val h = bitmap.height
        // Prefer square in upper 70% of screen (chess.com layout)
        val size = min(w, (h * 0.72).toInt())
        val left = (w - size) / 2
        val top = (h * 0.06).toInt().coerceAtMost(h - size)
        return BoardRegion(Rect(left, top, left + size, top + size))
    }

    private fun boardScore(bmp: Bitmap, r: Rect): Double {
        val cw = r.width() / 8f
        val ch = r.height() / 8f
        var alt = 0
        var total = 0
        var greenish = 0
        for (rank in 0 until 8) {
            for (file in 0 until 8) {
                val cx = (r.left + (file + 0.5f) * cw).toInt()
                val cy = (r.top + (rank + 0.5f) * ch).toInt()
                val c = bmp.getPixel(cx.coerceIn(0, bmp.width - 1), cy.coerceIn(0, bmp.height - 1))
                val red = Color.red(c)
                val g = Color.green(c)
                val b = Color.blue(c)
                val lum = (0.299 * red + 0.587 * g + 0.114 * b).toInt()
                val expectLight = (file + rank) % 2 == 0
                val isLight = lum > 95
                if (isLight == expectLight) alt++
                // chess.com green bias
                if (g > red + 8 && g > b + 5) greenish++
                total++
            }
        }
        val pattern = alt.toDouble() / total
        val green = greenish.toDouble() / total
        val checker = if (pattern < 0.5) pattern else 1.0 - abs(pattern - 0.5) * 0.3
        // Strong checkerboard + green board → high score
        return checker * 0.65 + green * 0.35
    }

    private fun luminance(bmp: Bitmap, x: Int, y: Int): Int {
        val xx = x.coerceIn(0, bmp.width - 1)
        val yy = y.coerceIn(0, bmp.height - 1)
        val c = bmp.getPixel(xx, yy)
        return (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)).toInt()
    }

    private fun cellVariance(bmp: Bitmap, cell: Rect): Double {
        val samples = mutableListOf<Double>()
        val g = 6
        for (i in 1 until g) {
            for (j in 1 until g) {
                val x = (cell.left + i * cell.width() / g.toFloat()).toInt()
                val y = (cell.top + j * cell.height() / g.toFloat()).toInt()
                samples.add(luminance(bmp, x, y).toDouble())
            }
        }
        if (samples.isEmpty()) return 0.0
        val avg = samples.average()
        return samples.map { val d = it - avg; d * d }.average()
    }

    private fun readOccupancy(bmp: Bitmap, board: Rect): Array<BooleanArray> {
        val grid = Array(8) { BooleanArray(8) }
        for (rank in 0 until 8) {
            for (file in 0 until 8) {
                grid[rank][file] = isOccupied(bmp, cellRect(board, file, rank), file, rank)
            }
        }
        return grid
    }

    private fun isOccupied(bmp: Bitmap, cell: Rect, file: Int, rank: Int): Boolean {
        val v = cellVariance(bmp, cell)
        val isLight = (file + rank) % 2 == 0
        val emptyBase = if (isLight) emptyVarLight else emptyVarDark
        // Piece if variance clearly above empty baseline
        val thresh = maxOf(pieceVarThreshold, emptyBase + 40.0)
        return v > thresh
    }

    private fun isStartLike(occ: Array<BooleanArray>): Boolean {
        var top = 0; var bot = 0; var mid = 0
        for (f in 0 until 8) {
            if (occ[0][f]) top++
            if (occ[1][f]) top++
            if (occ[6][f]) bot++
            if (occ[7][f]) bot++
            for (r in 2..5) if (occ[r][f]) mid++
        }
        return top >= 10 && bot >= 10 && mid <= 6
    }

    private fun cellRect(board: Rect, file: Int, rank: Int): Rect {
        val cw = board.width() / 8f
        val ch = board.height() / 8f
        val l = (board.left + file * cw).toInt()
        val t = (board.top + rank * ch).toInt()
        val r = (board.left + (file + 1) * cw).toInt()
        val b = (board.top + (rank + 1) * ch).toInt()
        // Shrink more — avoid move-highlight rings on edges
        val ix = ((r - l) * 0.26f).toInt()
        val iy = ((b - t) * 0.26f).toInt()
        return Rect(l + ix, t + iy, r - ix, b - iy)
    }

    fun squareToScreen(board: Rect, square: Int, flipped: Boolean): Pair<Float, Float> {
        val file = square % 8
        val rank = square / 8
        val screenFile = if (flipped) 7 - file else file
        val screenRank = if (flipped) rank else 7 - rank
        val cx = board.left + (screenFile + 0.5f) * board.width() / 8f
        val cy = board.top + (screenRank + 0.5f) * board.height() / 8f
        return cx to cy
    }
}

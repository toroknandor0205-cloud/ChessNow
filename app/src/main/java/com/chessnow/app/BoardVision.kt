package com.chessnow.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.min

/**
 * Learn on START locks known FEN.
 * Later frames: match observed occupancy to legal moves (1–2 plies).
 * Never stays on start after real moves if occupancy differs.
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
    private var lastOcc: Array<BooleanArray>? = null
    private var boardBounds: Rect? = null
    private var flippedState = false

    fun isLearned(): Boolean = learned

    fun currentPosition(): String = currentFen

    fun resetLearn() {
        learned = false
        currentFen = START_FEN
        lastOcc = null
        boardBounds = null
    }

    fun learnFromStart(bitmap: Bitmap, flipped: Boolean): Boolean {
        val region = findBoard(bitmap) ?: fallbackBoard(bitmap)
        flippedState = flipped
        boardBounds = Rect(region.bounds)
        // Always start from standard start — user must put START then Learn
        currentFen = START_FEN
        lastOcc = readOccupancy(bitmap, region.bounds)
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
                lastOcc = occ
                flippedState = preferFlipped
                learned = true
                return VisionResult(START_FEN, region.copy(flipped = preferFlipped), 0.7f)
            }
            return VisionResult(currentFen, region.copy(flipped = preferFlipped), 0.3f)
        }

        val flipped = flippedState

        // Expected occupancy from current FEN
        val expected = try {
            occupancyFromFen(ChessEngine.Board.fromFen(currentFen), flipped)
        } catch (_: Exception) {
            null
        }

        if (expected != null && occEqual(expected, occ)) {
            lastOcc = occ
            return VisionResult(currentFen, region.copy(flipped = flipped), 0.98f)
        }

        // Find legal move(s) whose resulting occupancy best matches screen
        val matched = matchByOccupancy(currentFen, occ, flipped)
        if (matched != null) {
            currentFen = matched.first
            lastOcc = occ
            return VisionResult(matched.first, region.copy(flipped = flipped), matched.second)
        }

        // Soft update occupancy grid but keep FEN if no confident match
        lastOcc = occ
        return VisionResult(currentFen, region.copy(flipped = flipped), 0.45f)
    }

    /**
     * Score legal 1-ply and 2-ply positions against observed occupancy.
     * Returns (newFen, confidence) or null.
     */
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

            for (m in moves) {
                val copy = board.copy()
                copy.makeMove(m)
                val exp = occupancyFromFen(copy, flipped)
                val (score, diff) = scoreOcc(exp, observed)
                if (score > bestScore || (score == bestScore && diff < bestDiff)) {
                    bestScore = score
                    bestDiff = diff
                    bestFen = fenAfter(copy)
                }
            }

            // If 1-ply is imperfect (e.g. opponent already replied), try 2 plies
            if (bestDiff > 2) {
                for (m1 in moves) {
                    val mid = board.copy()
                    mid.makeMove(m1)
                    val replies = mid.generateLegalMoves()
                    for (m2 in replies) {
                        val end = mid.copy()
                        end.makeMove(m2)
                        val exp = occupancyFromFen(end, flipped)
                        val (score, diff) = scoreOcc(exp, observed)
                        if (score > bestScore || (score == bestScore && diff < bestDiff)) {
                            bestScore = score
                            bestDiff = diff
                            bestFen = fenAfter(end)
                        }
                    }
                }
            }

            // Need strong agreement: at least 60 matching squares and few mismatches
            if (bestFen != null && bestScore >= 58 && bestDiff <= 6) {
                val conf = when {
                    bestDiff == 0 -> 0.98f
                    bestDiff <= 2 -> 0.9f
                    bestDiff <= 4 -> 0.75f
                    else -> 0.6f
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

    private fun occEqual(a: Array<BooleanArray>, b: Array<BooleanArray>): Boolean {
        for (r in 0 until 8) for (f in 0 until 8) {
            if (a[r][f] != b[r][f]) return false
        }
        return true
    }

    /** Screen-rank occupancy from engine board (rank0 = top of screen). */
    private fun occupancyFromFen(b: ChessEngine.Board, flipped: Boolean): Array<BooleanArray> {
        val grid = Array(8) { BooleanArray(8) }
        for (sq in 0 until 64) {
            if (b.pieceAt(sq) == null) continue
            val engFile = sq % 8
            val engRank = sq / 8 // 0 = white rank 1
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

    fun findBoard(bitmap: Bitmap): BoardRegion? {
        val w = bitmap.width
        val h = bitmap.height
        var best: Rect? = null
        var bestScore = 0.0

        val minSize = min(w, h) / 3
        val maxSize = min(w, h)

        var size = maxSize
        while (size >= minSize) {
            val step = (size / 8).coerceAtLeast(8)
            var top = 0
            while (top + size <= h) {
                var left = 0
                while (left + size <= w) {
                    val r = Rect(left, top, left + size, top + size)
                    val s = boardScore(bitmap, r)
                    if (s > bestScore) {
                        bestScore = s
                        best = r
                    }
                    left += step
                }
                top += step
            }
            size = (size * 0.85).toInt()
        }

        return if (best != null && bestScore > 0.35) BoardRegion(best) else null
    }

    private fun fallbackBoard(bitmap: Bitmap): BoardRegion {
        val w = bitmap.width
        val h = bitmap.height
        val size = min(w, h) * 9 / 10
        val left = (w - size) / 2
        val top = (h - size) / 2
        return BoardRegion(Rect(left, top, left + size, top + size))
    }

    private fun boardScore(bmp: Bitmap, r: Rect): Double {
        val cw = r.width() / 8f
        val ch = r.height() / 8f
        var alt = 0
        var total = 0
        for (rank in 0 until 8) {
            for (file in 0 until 8) {
                val cx = (r.left + (file + 0.5f) * cw).toInt()
                val cy = (r.top + (rank + 0.5f) * ch).toInt()
                val lum = luminance(bmp, cx, cy)
                val expectLight = (file + rank) % 2 == 0
                // chess.com often dark green / light green
                val isLight = lum > 90
                if (isLight == expectLight) alt++
                total++
            }
        }
        val pattern = alt.toDouble() / total
        // Prefer boards that are neither all-dark nor all-light
        return if (pattern < 0.35) 1.0 - pattern else pattern
    }

    private fun luminance(bmp: Bitmap, x: Int, y: Int): Int {
        val xx = x.coerceIn(0, bmp.width - 1)
        val yy = y.coerceIn(0, bmp.height - 1)
        val c = bmp.getPixel(xx, yy)
        return (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)).toInt()
    }

    private fun readOccupancy(bmp: Bitmap, board: Rect): Array<BooleanArray> {
        val grid = Array(8) { BooleanArray(8) }
        for (rank in 0 until 8) {
            for (file in 0 until 8) {
                grid[rank][file] = isOccupied(bmp, cellRect(board, file, rank))
            }
        }
        return grid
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

    private fun isOccupied(bmp: Bitmap, cell: Rect): Boolean {
        val samples = mutableListOf<Double>()
        val g = 7
        // Sample center more densely; ignore edges (highlight rings)
        for (i in 1 until g) {
            for (j in 1 until g) {
                val x = (cell.left + i * cell.width() / g.toFloat()).toInt()
                val y = (cell.top + j * cell.height() / g.toFloat()).toInt()
                samples.add(luminance(bmp, x, y).toDouble())
            }
        }
        if (samples.isEmpty()) return false
        val avg = samples.average()
        val variance = samples.map { val d = it - avg; d * d }.average()
        // Piece sprites create local contrast vs flat green squares
        return variance > 90
    }

    private fun cellRect(board: Rect, file: Int, rank: Int): Rect {
        val cw = board.width() / 8f
        val ch = board.height() / 8f
        val l = (board.left + file * cw).toInt()
        val t = (board.top + rank * ch).toInt()
        val r = (board.left + (file + 1) * cw).toInt()
        val b = (board.top + (rank + 1) * ch).toInt()
        val ix = ((r - l) * 0.22f).toInt()
        val iy = ((b - t) * 0.22f).toInt()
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

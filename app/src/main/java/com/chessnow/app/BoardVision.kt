package com.chessnow.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.min

/**
 * Chess Reviewer style:
 * Learn on START locks known FEN (no piece guessing).
 * Later frames track occupancy deltas → legal moves only.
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

    fun resetLearn() {
        learned = false
        currentFen = START_FEN
        lastOcc = null
        boardBounds = null
    }

    /**
     * ALWAYS locks START FEN if any board-like region is found.
     * Does not require perfect occupancy — user is on start position.
     */
    fun learnFromStart(bitmap: Bitmap, flipped: Boolean): Boolean {
        val region = findBoard(bitmap) ?: fallbackBoard(bitmap)
        flippedState = flipped
        boardBounds = Rect(region.bounds)
        currentFen = START_FEN.replace(" w ", if (flipped) " b " else " w ")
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
            // Auto-lock start if looks like start
            if (isStartLike(occ)) {
                val side = if (preferFlipped) "b" else "w"
                val fen = START_FEN.replace(" w ", " $side ")
                currentFen = fen
                lastOcc = occ
                flippedState = preferFlipped
                learned = true
                return VisionResult(fen, region.copy(flipped = preferFlipped), 0.7f)
            }
            return VisionResult(currentFen, region.copy(flipped = preferFlipped), 0.3f)
        }

        val prevOcc = lastOcc
        if (prevOcc == null) {
            lastOcc = occ
            return VisionResult(currentFen, region.copy(flipped = flippedState), 0.9f)
        }

        val changes = diffOcc(prevOcc, occ)
        if (changes.isEmpty()) {
            return VisionResult(currentFen, region.copy(flipped = flippedState), 0.95f)
        }

        val matched = matchLegalMove(currentFen, changes, flippedState)
        if (matched != null) {
            currentFen = matched
            lastOcc = occ
            return VisionResult(matched, region.copy(flipped = flippedState), 0.95f)
        }

        // Ignore noise (highlights / animation)
        if (changes.size <= 3) {
            return VisionResult(currentFen, region.copy(flipped = flippedState), 0.6f)
        }

        // Too many changes — keep FEN, soft-refresh occupancy
        lastOcc = occ
        return VisionResult(currentFen, region.copy(flipped = flippedState), 0.4f)
    }

    private data class Change(val file: Int, val rank: Int, val occupiedNow: Boolean)

    private fun diffOcc(a: Array<BooleanArray>, b: Array<BooleanArray>): List<Change> {
        val out = mutableListOf<Change>()
        for (r in 0 until 8) for (f in 0 until 8) {
            if (a[r][f] != b[r][f]) out.add(Change(f, r, b[r][f]))
        }
        return out
    }

    private fun screenToSquare(file: Int, rank: Int, flipped: Boolean): Int {
        val engFile = if (flipped) 7 - file else file
        val engRank = if (flipped) rank else 7 - rank
        return engFile + engRank * 8
    }

    private fun matchLegalMove(
        fen: String,
        changes: List<Change>,
        flipped: Boolean
    ): String? {
        return try {
            val board = ChessEngine.Board.fromFen(fen)
            val moves = board.generateLegalMoves()
            val becameEmpty = changes.filter { !it.occupiedNow }
                .map { screenToSquare(it.file, it.rank, flipped) }.toSet()
            val becameFull = changes.filter { it.occupiedNow }
                .map { screenToSquare(it.file, it.rank, flipped) }.toSet()

            for (m in moves) {
                if (m.isCastle) {
                    if (m.from in becameEmpty && m.to in becameFull) {
                        val copy = board.copy()
                        copy.makeMove(m)
                        return fenAfter(copy)
                    }
                    continue
                }
                val fromEmpty = m.from in becameEmpty
                if (!fromEmpty) continue

                // Quiet move or capture
                if (m.to in becameFull) {
                    val copy = board.copy()
                    copy.makeMove(m)
                    return fenAfter(copy)
                }
                // Capture: destination stayed occupied
                if (board.pieceAt(m.to) != null && becameFull.isEmpty()) {
                    val copy = board.copy()
                    copy.makeMove(m)
                    return fenAfter(copy)
                }
            }
            null
        } catch (_: Exception) {
            null
        }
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
        val castle = b.castling.ifEmpty { "-" }
        return "$sb $side $castle - 0 1"
    }

    fun findBoard(bitmap: Bitmap): BoardRegion? {
        val w = bitmap.width
        val h = bitmap.height
        val minSide = min(w, h)

        var bestRect: Rect? = null
        var bestScore = -1.0

        // chess.com mobile: board is nearly full width, sits mid-upper
        val sizeFactors = listOf(0.99f, 0.96f, 0.93f, 0.90f, 0.86f, 0.82f, 0.75f)
        val yOffsets = listOf(
            0.06f, 0.08f, 0.10f, 0.12f, 0.14f, 0.16f, 0.18f, 0.20f, 0.22f, 0.25f, 0.28f
        )

        for (sf in sizeFactors) {
            val side = (minSide * sf).toInt()
            if (side < 180) continue
            val left = ((w - side) / 2).coerceAtLeast(0)
            for (yo in yOffsets) {
                val top = (h * yo).toInt()
                if (top + side > h - 40) continue
                val r = Rect(left, top, left + side, top + side)
                val score = boardScore(bitmap, r)
                if (score > bestScore) {
                    bestScore = score
                    bestRect = Rect(r)
                }
            }
            // Also try full-width square
            val sideW = (w * sf).toInt().coerceAtMost(h - 80)
            if (sideW >= 180) {
                for (yo in yOffsets) {
                    val top = (h * yo).toInt()
                    if (top + sideW > h - 40) continue
                    val left2 = ((w - sideW) / 2).coerceAtLeast(0)
                    val r = Rect(left2, top, left2 + sideW, top + sideW)
                    val score = boardScore(bitmap, r)
                    if (score > bestScore) {
                        bestScore = score
                        bestRect = Rect(r)
                    }
                }
            }
        }

        // Accept even weak board pattern — better than nothing
        if (bestRect == null || bestScore < 0.25) {
            return fallbackBoard(bitmap)
        }

        // Keep board above bottom chrome
        val maxBottom = (h * 0.72f).toInt()
        if (bestRect.bottom > maxBottom) {
            val side = bestRect.width()
            val top = (bestRect.top - (bestRect.bottom - maxBottom))
                .coerceAtLeast((h * 0.05f).toInt())
            bestRect = Rect(bestRect.left, top, bestRect.left + side, top + side)
        }

        val inset = (bestRect.width() * 0.008f).toInt().coerceAtLeast(1)
        bestRect.inset(inset, inset)
        return BoardRegion(bestRect)
    }

    private fun fallbackBoard(bitmap: Bitmap): BoardRegion {
        val w = bitmap.width
        val h = bitmap.height
        val side = (min(w, h) * 0.92f).toInt()
        val left = ((w - side) / 2).coerceAtLeast(0)
        val top = (h * 0.14f).toInt()
        val bottom = min(top + side, (h * 0.70f).toInt())
        val actualSide = bottom - top
        val left2 = ((w - actualSide) / 2).coerceAtLeast(0)
        return BoardRegion(Rect(left2, top, left2 + actualSide, bottom))
    }

    private fun boardScore(bmp: Bitmap, r: Rect): Double {
        val lums = Array(8) { DoubleArray(8) }
        for (rank in 0 until 8) {
            for (file in 0 until 8) {
                val cx = r.left + (file + 0.5) * r.width() / 8.0
                val cy = r.top + (rank + 0.5) * r.height() / 8.0
                lums[rank][file] = luminance(
                    bmp,
                    cx.toInt().coerceIn(0, bmp.width - 1),
                    cy.toInt().coerceIn(0, bmp.height - 1)
                ).toDouble()
            }
        }
        var good = 0
        var total = 0
        // Checkerboard: adjacent squares should differ
        for (rank in 0 until 8) {
            for (file in 0 until 7) {
                if (abs(lums[rank][file] - lums[rank][file + 1]) > 12) good++
                total++
            }
        }
        for (file in 0 until 8) {
            for (rank in 0 until 7) {
                if (abs(lums[rank][file] - lums[rank + 1][file]) > 12) good++
                total++
            }
        }
        return good.toDouble() / total.coerceAtLeast(1)
    }

    private fun luminance(bmp: Bitmap, x: Int, y: Int): Int {
        val c = bmp.getPixel(x.coerceIn(0, bmp.width - 1), y.coerceIn(0, bmp.height - 1))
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
        val g = 6
        for (i in 0 until g) {
            for (j in 0 until g) {
                val x = (cell.left + (i + 0.5) * cell.width() / g).toInt()
                val y = (cell.top + (j + 0.5) * cell.height() / g).toInt()
                samples.add(luminance(bmp, x, y).toDouble())
            }
        }
        if (samples.isEmpty()) return false
        val avg = samples.average()
        val variance = samples.map { val d = it - avg; d * d }.average()
        // Lower threshold — cartoon pieces on green board still vary
        return variance > 120
    }

    private fun cellRect(board: Rect, file: Int, rank: Int): Rect {
        val cw = board.width() / 8f
        val ch = board.height() / 8f
        val l = (board.left + file * cw).toInt()
        val t = (board.top + rank * ch).toInt()
        val r = (board.left + (file + 1) * cw).toInt()
        val b = (board.top + (rank + 1) * ch).toInt()
        val ix = ((r - l) * 0.20f).toInt()
        val iy = ((b - t) * 0.20f).toInt()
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

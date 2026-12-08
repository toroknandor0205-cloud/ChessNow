package com.chessnow.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.min

/**
 * Reliable board tracking (Chess Reviewer style):
 * - Learn on START locks the known starting FEN (no guessing pieces).
 * - Later frames only look at which squares changed occupancy.
 * - Those changes are matched to a legal move from the current FEN.
 * Never invents pieces mid-game.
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
 * START position only. Locks FEN to the standard start — does not classify pieces.
     */
    fun learnFromStart(bitmap: Bitmap, flipped: Boolean): Boolean {
        val region = findBoard(bitmap) ?: return false
        val occ = readOccupancy(bitmap, region.bounds)
        if (!isStartLike(occ)) {
            // Still lock if user insists, but prefer start-like
            // Reject if middle ranks full of "pieces" (bad board crop)
            var mid = 0
            for (r in 2..5) for (f in 0 until 8) if (occ[r][f]) mid++
            if (mid > 6) return false
        }
        flippedState = flipped
        boardBounds = Rect(region.bounds)
        currentFen = START_FEN.replace(" w ", if (flipped) " b " else " w ")
        lastOcc = occ
        learned = true
        return true
    }

    fun analyzeScreenshot(bitmap: Bitmap, preferFlipped: Boolean = false): VisionResult? {
        val region = findBoard(bitmap) ?: boardBounds?.let { BoardRegion(it) } ?: return null
        val board = region.bounds
        boardBounds = Rect(board)
        val occ = readOccupancy(bitmap, board)

        if (!learned) {
            if (isStartLike(occ)) {
                val side = if (preferFlipped) "b" else "w"
                val fen = START_FEN.replace(" w ", " $side ")
                return VisionResult(fen, region.copy(flipped = preferFlipped), 0.5f)
            }
            return null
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

        // Match occupancy change to a legal move
        val matched = matchLegalMove(currentFen, changes, flippedState)
        if (matched != null) {
            currentFen = matched
            lastOcc = occ
            return VisionResult(matched, region.copy(flipped = flippedState), 0.95f)
        }

        // Could not explain — keep previous FEN (do NOT invent pieces)
        // Soft-update occupancy if noise
        if (changes.size <= 2) {
            // likely animation / highlight — ignore
            return VisionResult(currentFen, region.copy(flipped = flippedState), 0.7f)
        }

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

    /**
     * Map screen (file,rank) with rank0=top to engine square 0=a1.
     */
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

            // Normal move: one origin emptied, one destination filled
            // Capture: origin emptied, dest may stay occupied
            // Castle: two empties, two fills
            for (m in moves) {
                val from = m.from
                val to = m.to
                val fromEmpty = from in becameEmpty
                val toFilled = to in becameFull || (board.pieceAt(to) != null && fromEmpty)

                if (m.isCastle) {
                    // rough: king from/to in change set
                    if (from in becameEmpty && to in becameFull) {
                        val copy = board.copy()
                        copy.makeMove(m)
                        return fenAfter(copy)
                    }
                } else if (fromEmpty && (to in becameFull || becameFull.isEmpty() && board.pieceAt(to) != null)) {
                    // capture: dest was occupied, stays occupied — only from emptied, maybe nothing new filled
                    if (board.pieceAt(to) != null && becameFull.isEmpty() && becameEmpty.size in 1..2) {
                        val copy = board.copy()
                        copy.makeMove(m)
                        return fenAfter(copy)
                    }
                    if (fromEmpty && to in becameFull) {
                        val copy = board.copy()
                        copy.makeMove(m)
                        return fenAfter(copy)
                    }
                }
            }

            // Fallback: any legal move whose from is emptied and to is among filled
            for (m in moves) {
                if (m.from in becameEmpty && (m.to in becameFull || board.pieceAt(m.to) != null)) {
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

        val sizeFactors = listOf(0.98f, 0.94f, 0.90f, 0.86f, 0.80f)
        val yOffsets = listOf(0.10f, 0.13f, 0.16f, 0.19f, 0.22f, 0.26f)

        for (sf in sizeFactors) {
            val side = (minSide * sf).toInt()
            if (side < 220) continue
            val left = ((w - side) / 2).coerceAtLeast(0)
            for (yo in yOffsets) {
                val top = (h * yo).toInt()
                if (top + side > h) continue
                val r = Rect(left, top, left + side, top + side)
                val score = boardScore(bitmap, r)
                if (score > bestScore) {
                    bestScore = score
                    bestRect = Rect(r)
                }
            }
        }

        val sideW = (w * 0.96f).toInt()
        if (sideW in 1..h) {
            for (yo in yOffsets) {
                val top = (h * yo).toInt()
                if (top + sideW > h) continue
                val left = ((w - sideW) / 2).coerceAtLeast(0)
                val r = Rect(left, top, left + sideW, top + sideW)
                val score = boardScore(bitmap, r)
                if (score > bestScore) {
                    bestScore = score
                    bestRect = Rect(r)
                }
            }
        }

        if (bestRect == null) {
            val side = (minSide * 0.88f).toInt()
            val left = (w - side) / 2
            val top = (h * 0.14f).toInt()
            bestRect = Rect(left, top, left + side, min(top + side, h))
        }

        // Board is above bottom chrome
        val maxBottom = (h * 0.70f).toInt()
        if (bestRect.bottom > maxBottom) {
            val side = bestRect.width()
            val top = (bestRect.top - (bestRect.bottom - maxBottom)).coerceAtLeast((h * 0.08f).toInt())
            bestRect = Rect(bestRect.left, top, bestRect.left + side, top + side)
        }

        val inset = (bestRect.width() * 0.01f).toInt().coerceAtLeast(2)
        bestRect.inset(inset, inset)
        return BoardRegion(bestRect)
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
        for (rank in 0 until 8) {
            for (file in 0 until 7) {
                if (abs(lums[rank][file] - lums[rank][file + 1]) > 20) good++
                total++
            }
        }
        for (file in 0 until 8) {
            for (rank in 0 until 7) {
                if (abs(lums[rank][file] - lums[rank + 1][file]) > 20) good++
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
        return top >= 12 && bot >= 12 && mid <= 4
    }

    private fun isOccupied(bmp: Bitmap, cell: Rect): Boolean {
        val samples = mutableListOf<Double>()
        val g = 8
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
        // Pieces have higher local contrast than empty green/cream squares
        return variance > 280
    }

    private fun cellRect(board: Rect, file: Int, rank: Int): Rect {
        val cw = board.width() / 8f
        val ch = board.height() / 8f
        val l = (board.left + file * cw).toInt()
        val t = (board.top + rank * ch).toInt()
        val r = (board.left + (file + 1) * cw).toInt()
        val b = (board.top + (rank + 1) * ch).toInt()
        val ix = ((r - l) * 0.18f).toInt()
        val iy = ((b - t) * 0.18f).toInt()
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

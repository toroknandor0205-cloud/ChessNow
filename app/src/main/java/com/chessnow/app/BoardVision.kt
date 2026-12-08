package com.chessnow.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Chess Reviewer-style board vision:
 * 1) Learn at START: capture visual templates for every piece type + empty squares.
 * 2) Later frames: match each cell against templates, rebuild FEN.
 * 3) Track previous FEN and prefer legal-move updates when only 1–2 squares change.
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

    /** Grayscale 8x8 patch per piece label (e.g. "P", "n", "empty_light"). */
    private val templates = mutableMapOf<String, FloatArray>()
    private var learned = false
    private var lastFen: String? = null
    private var lastOcc: Array<BooleanArray>? = null

    fun isLearned(): Boolean = learned

    fun resetLearn() {
        templates.clear()
        learned = false
        lastFen = null
        lastOcc = null
    }

    /**
     * Call once with pieces in the START position (Chess Reviewer Learn).
 * Captures templates for every piece type from known squares.
     */
    fun learnFromStart(bitmap: Bitmap, flipped: Boolean): Boolean {
        val region = findBoard(bitmap) ?: return false
        val board = region.bounds
        templates.clear()

        // Known start layout as seen on screen (rank 0 = top of image)
        // If white is at bottom (not flipped): top is black back rank
        val layout = if (!flipped) {
            arrayOf(
                charArrayOf('r', 'n', 'b', 'q', 'k', 'b', 'n', 'r'),
                charArrayOf('p', 'p', 'p', 'p', 'p', 'p', 'p', 'p'),
                charArrayOf('.', '.', '.', '.', '.', '.', '.', '.'),
                charArrayOf('.', '.', '.', '.', '.', '.', '.', '.'),
                charArrayOf('.', '.', '.', '.', '.', '.', '.', '.'),
                charArrayOf('.', '.', '.', '.', '.', '.', '.', '.'),
                charArrayOf('P', 'P', 'P', 'P', 'P', 'P', 'P', 'P'),
                charArrayOf('R', 'N', 'B', 'Q', 'K', 'B', 'N', 'R')
            )
        } else {
            arrayOf(
                charArrayOf('R', 'N', 'B', 'K', 'Q', 'B', 'N', 'R'),
                charArrayOf('P', 'P', 'P', 'P', 'P', 'P', 'P', 'P'),
                charArrayOf('.', '.', '.', '.', '.', '.', '.', '.'),
                charArrayOf('.', '.', '.', '.', '.', '.', '.', '.'),
                charArrayOf('.', '.', '.', '.', '.', '.', '.', '.'),
                charArrayOf('.', '.', '.', '.', '.', '.', '.', '.'),
                charArrayOf('p', 'p', 'p', 'p', 'p', 'p', 'p', 'p'),
                charArrayOf('r', 'n', 'b', 'k', 'q', 'b', 'n', 'r')
            )
        }

        for (rank in 0 until 8) {
            for (file in 0 until 8) {
                val cell = cellRect(board, file, rank)
                val patch = extractPatch(bitmap, cell)
                val piece = layout[rank][file]
                val key = if (piece == '.') {
                    if (isLightSquare(file, rank)) "empty_light" else "empty_dark"
                } else {
                    piece.toString()
                }
                // Average multiple samples of same piece type
                val existing = templates[key]
                if (existing == null) {
                    templates[key] = patch
                } else {
                    for (i in patch.indices) existing[i] = (existing[i] + patch[i]) * 0.5f
                }
            }
        }

        learned = templates.size >= 8
        lastFen = START_FEN.replace(" w ", if (flipped) " b " else " w ")
        lastOcc = readOccupancy(bitmap, board)
        return learned
    }

    fun analyzeScreenshot(bitmap: Bitmap, preferFlipped: Boolean = false): VisionResult? {
        val region = findBoard(bitmap) ?: return null
        val board = region.bounds
        val occ = readOccupancy(bitmap, board)

        if (!learned) {
            // Fallback before Learn: only reliable on start position
            if (isStartLike(occ)) {
                val side = if (preferFlipped) "b" else "w"
                val fen = START_FEN.replace(" w ", " $side ")
                lastFen = fen
                lastOcc = occ
                return VisionResult(fen, region.copy(flipped = preferFlipped), 0.9f)
            }
            return VisionResult(
                fen = lastFen ?: START_FEN,
                board = region.copy(flipped = preferFlipped),
                confidence = 0.2f
            )
        }

        // Template match every square
        val grid = Array(8) { arrayOfNulls<Char>(8) }
        for (rank in 0 until 8) {
            for (file in 0 until 8) {
                val cell = cellRect(board, file, rank)
                val patch = extractPatch(bitmap, cell)
                grid[rank][file] = matchPiece(patch, file, rank)
            }
        }

        var fen = gridToFen(grid, preferFlipped)

        // Prefer legal-move transition from lastFen when occupancy change is small
        val prev = lastFen
        val prevOcc = lastOcc
        if (prev != null && prevOcc != null) {
            val changed = countChanged(prevOcc, occ)
            if (changed in 1..4) {
                val fromMove = tryExplainByMove(prev, grid, preferFlipped)
                if (fromMove != null) fen = fromMove
            }
        }

        lastFen = fen
        lastOcc = occ
        return VisionResult(
            fen = fen,
            board = region.copy(flipped = preferFlipped),
            confidence = 0.85f
        )
    }

    private fun matchPiece(patch: FloatArray, file: Int, rank: Int): Char? {
        var bestKey = "empty_light"
        var bestDist = Float.MAX_VALUE
        for ((key, tmpl) in templates) {
            val d = patchDistance(patch, tmpl)
            if (d < bestDist) {
                bestDist = d
                bestKey = key
            }
        }
        // Empty squares are more common — slightly prefer empty if close
        val emptyKey = if (isLightSquare(file, rank)) "empty_light" else "empty_dark"
        val emptyT = templates[emptyKey]
        if (emptyT != null) {
            val ed = patchDistance(patch, emptyT)
            if (ed < bestDist * 1.08f && ed < 18f) return null
        }
        if (bestKey.startsWith("empty")) return null
        if (bestDist > 35f) {
            // Too far from any template — treat empty if low variance
            val mean = patch.average().toFloat()
            val varc = patch.map { val d = it - mean; d * d }.average()
            if (varc < 180) return null
        }
        return bestKey[0]
    }

    private fun patchDistance(a: FloatArray, b: FloatArray): Float {
        var s = 0.0
        val n = min(a.size, b.size)
        for (i in 0 until n) {
            val d = (a[i] - b[i]).toDouble()
            s += d * d
        }
        return sqrt(s / n).toFloat()
    }

    private fun extractPatch(bmp: Bitmap, cell: Rect): FloatArray {
        val size = 8
        val out = FloatArray(size * size)
        for (j in 0 until size) {
            for (i in 0 until size) {
                val x = (cell.left + (i + 0.5f) * cell.width() / size).toInt()
                    .coerceIn(0, bmp.width - 1)
                val y = (cell.top + (j + 0.5f) * cell.height() / size).toInt()
                    .coerceIn(0, bmp.height - 1)
                val c = bmp.getPixel(x, y)
                out[j * size + i] =
                    (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c))
            }
        }
        // Normalize mean
        val mean = out.average().toFloat()
        for (i in out.indices) out[i] -= mean
        return out
    }

    private fun gridToFen(grid: Array<Array<Char?>>, flipped: Boolean): String {
        val fenRanks = StringBuilder()
        val rankOrder = if (flipped) (0..7) else (7 downTo 0)
        val fileOrder = if (flipped) (7 downTo 0) else (0..7)
        for (r in rankOrder) {
            var empty = 0
            for (f in fileOrder) {
                val p = grid[r][f]
                if (p == null) empty++
                else {
                    if (empty > 0) { fenRanks.append(empty); empty = 0 }
                    fenRanks.append(p)
                }
            }
            if (empty > 0) fenRanks.append(empty)
            fenRanks.append('/')
        }
        return "${fenRanks.dropLast(1)} w KQkq - 0 1"
    }

    private fun tryExplainByMove(
        prevFen: String,
        newGrid: Array<Array<Char?>>,
        flipped: Boolean
    ): String? {
        return try {
            val board = ChessEngine.Board.fromFen(prevFen)
            val moves = board.generateLegalMoves()
            val newFenBoard = gridToFen(newGrid, flipped).split(" ")[0]
            for (m in moves) {
                val copy = board.copy()
                copy.makeMove(m)
                val after = boardToFenPlacement(copy)
                if (after == newFenBoard) {
                    val side = if (copy.whiteToMove) "w" else "b"
                    return "$after $side - - 0 1"
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun boardToFenPlacement(b: ChessEngine.Board): String {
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
        return sb.toString()
    }

    private fun countChanged(a: Array<BooleanArray>, b: Array<BooleanArray>): Int {
        var n = 0
        for (r in 0 until 8) for (f in 0 until 8) if (a[r][f] != b[r][f]) n++
        return n
    }

    private fun isLightSquare(file: Int, rank: Int) = (file + rank) % 2 == 0

    fun findBoard(bitmap: Bitmap): BoardRegion? {
        val w = bitmap.width
        val h = bitmap.height
        val minSide = min(w, h)

        var bestRect: Rect? = null
        var bestScore = -1.0

        val sizeFactors = listOf(0.98f, 0.94f, 0.90f, 0.86f, 0.80f, 0.74f)
        val yOffsets = listOf(0.08f, 0.11f, 0.14f, 0.17f, 0.20f, 0.24f, 0.28f)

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
        if (sideW <= h) {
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
            val side = (minSide * 0.9f).toInt()
            val left = (w - side) / 2
            val top = (h * 0.12f).toInt()
            bestRect = Rect(left, top, left + side, min(top + side, h))
        }

        val maxBottom = (h * 0.72f).toInt()
        if (bestRect.bottom > maxBottom) {
            val side = bestRect.width()
            val top = (bestRect.top - (bestRect.bottom - maxBottom)).coerceAtLeast((h * 0.08f).toInt())
            bestRect = Rect(bestRect.left, top, bestRect.left + side, top + side)
        }

        val inset = (bestRect.width() * 0.008f).toInt().coerceAtLeast(2)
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
                if (abs(lums[rank][file] - lums[rank][file + 1]) > 22) good++
                total++
            }
        }
        for (file in 0 until 8) {
            for (rank in 0 until 7) {
                if (abs(lums[rank][file] - lums[rank + 1][file]) > 22) good++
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
        return top >= 12 && bot >= 12 && mid <= 3
    }

    private fun isOccupied(bmp: Bitmap, cell: Rect): Boolean {
        val samples = sampleLums(bmp, cell, 10)
        if (samples.isEmpty()) return false
        val avg = samples.average()
        val variance = samples.map { val d = it - avg; d * d }.average()
        return variance > 200
    }

    private fun cellRect(board: Rect, file: Int, rank: Int): Rect {
        val cw = board.width() / 8f
        val ch = board.height() / 8f
        val l = (board.left + file * cw).toInt()
        val t = (board.top + rank * ch).toInt()
        val r = (board.left + (file + 1) * cw).toInt()
        val b = (board.top + (rank + 1) * ch).toInt()
        val ix = ((r - l) * 0.14f).toInt()
        val iy = ((b - t) * 0.14f).toInt()
        return Rect(l + ix, t + iy, r - ix, b - iy)
    }

    private fun sampleLums(bmp: Bitmap, cell: Rect, grid: Int): List<Double> {
        val out = mutableListOf<Double>()
        for (i in 0 until grid) {
            for (j in 0 until grid) {
                val x = (cell.left + (i + 0.5) * cell.width() / grid).toInt()
                val y = (cell.top + (j + 0.5) * cell.height() / grid).toInt()
                out.add(luminance(bmp, x, y).toDouble())
            }
        }
        return out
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

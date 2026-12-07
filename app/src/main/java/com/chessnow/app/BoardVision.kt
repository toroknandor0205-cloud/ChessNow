package com.chessnow.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.min

/**
 * Detects chess.com board on a screenshot.
 * When the position looks like the starting setup, uses the known starting FEN
 * so move suggestions (e4, d4, Nf3…) and arrows are correct.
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

    fun analyzeScreenshot(bitmap: Bitmap, preferFlipped: Boolean = false): VisionResult? {
        val region = findBoard(bitmap) ?: return null
        val occ = readOccupancy(bitmap, region.bounds)

        val fen = if (isStartLike(occ)) {
            val side = if (preferFlipped) "b" else "w"
            START_FEN.replace(" w ", " $side ")
        } else {
            squaresToFen(bitmap, region.bounds, preferFlipped, occ)
        }

        return VisionResult(
            fen = fen,
            board = region.copy(flipped = preferFlipped),
            confidence = if (isStartLike(occ)) 0.95f else 0.5f
        )
    }

    fun findBoard(bitmap: Bitmap): BoardRegion? {
        val w = bitmap.width
        val h = bitmap.height
        val minSide = min(w, h)

        var bestRect: Rect? = null
        var bestScore = -1.0

        val sizeFactors = listOf(0.98f, 0.94f, 0.90f, 0.86f, 0.80f, 0.74f)
        // chess.com board sits in upper portion (opponent header above, controls below)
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

        // Prefer width-filling board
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

        // Pull board up if detection included the bottom player bar
        // (arrows were appearing on the name area)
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

    private fun squaresToFen(
        bmp: Bitmap,
        board: Rect,
        flipped: Boolean,
        occupancy: Array<BooleanArray>
    ): String {
        val grid = Array(8) { arrayOfNulls<Char>(8) }
        for (rank in 0 until 8) {
            for (file in 0 until 8) {
                if (!occupancy[rank][file]) continue
                grid[rank][file] = classifyPiece(bmp, cellRect(board, file, rank), rank)
            }
        }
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

    private fun classifyPiece(bmp: Bitmap, cell: Rect, screenRank: Int): Char {
        val samples = sampleLums(bmp, cell, 12)
        val edge = edgeLum(bmp, cell)
        val pieceLums = samples.filter { abs(it - edge) > 28 }
        val pieceAvg = if (pieceLums.isNotEmpty()) pieceLums.average() else samples.average()
        val isWhite = pieceAvg > 145 || pieceAvg > edge + 20
        val fill = pieceLums.size.toDouble() / samples.size.coerceAtLeast(1)

        val type = when {
            screenRank == 1 || screenRank == 6 -> 'P'
            fill > 0.48 -> 'Q'
            fill > 0.36 -> 'R'
            fill > 0.26 -> 'N'
            fill > 0.18 -> 'B'
            else -> 'P'
        }
        return if (isWhite) type else type.lowercaseChar()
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

    private fun edgeLum(bmp: Bitmap, cell: Rect): Double {
        val pts = listOf(
            cell.left to cell.top,
            cell.right - 1 to cell.top,
            cell.left to cell.bottom - 1,
            cell.right - 1 to cell.bottom - 1
        )
        return pts.map { (x, y) -> luminance(bmp, x, y).toDouble() }.average()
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

    /** Engine square 0=a1 … 63=h8 → screen pixel inside board rect. */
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

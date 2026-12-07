package com.chessnow.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Detects a chessboard on a screenshot and reconstructs a FEN string.
 * Tuned for mobile chess.com-style boards (large centered square, alternating colors).
 */
object BoardVision {

    data class BoardRegion(val bounds: Rect, val flipped: Boolean = false)

    data class VisionResult(
        val fen: String,
        val board: BoardRegion,
        val confidence: Float
    )

    fun analyzeScreenshot(bitmap: Bitmap, preferFlipped: Boolean = false): VisionResult? {
        val region = findBoard(bitmap) ?: return null
        val fen = squaresToFen(bitmap, region.bounds, preferFlipped)
        return VisionResult(fen, region.copy(flipped = preferFlipped), 0.7f)
    }

    /** Find largest near-square region that looks like an 8x8 chessboard. */
    fun findBoard(bitmap: Bitmap): BoardRegion? {
        val w = bitmap.width
        val h = bitmap.height
        // Prefer center-square crop candidates of different sizes
        val candidates = mutableListOf<Rect>()
        val minSide = min(w, h)
        val sizes = listOf(
            (minSide * 0.95f).toInt(),
            (minSide * 0.85f).toInt(),
            (minSide * 0.75f).toInt(),
            (minSide * 0.65f).toInt()
        )
        for (side in sizes) {
            if (side < 160) continue
            val left = (w - side) / 2
            val top = ((h - side) / 2).coerceAtLeast(0)
            candidates.add(Rect(left, top, left + side, top + side))
            // slightly higher (common UI has clock below board)
            val top2 = (top - side / 10).coerceAtLeast(0)
            if (top2 != top) candidates.add(Rect(left, top2, left + side, top2 + side))
        }

        var best: Rect? = null
        var bestScore = -1.0
        for (r in candidates) {
            val score = boardScore(bitmap, r)
            if (score > bestScore) {
                bestScore = score
                best = r
            }
        }
        if (best == null || bestScore < 0.15) {
            // fallback: centered square
            val side = (minSide * 0.9f).toInt()
            val left = (w - side) / 2
            val top = (h - side) / 2
            best = Rect(left, top, left + side, top + side)
        }
        return BoardRegion(best!!)
    }

    private fun boardScore(bmp: Bitmap, r: Rect): Double {
        // Sample 8x8 cell centers; chessboards alternate light/dark
        var alternations = 0
        var total = 0
        var prevLight: Boolean? = null
        for (rank in 0 until 8) {
            for (file in 0 until 8) {
                val cx = r.left + (file + 0.5) * r.width() / 8.0
                val cy = r.top + (rank + 0.5) * r.height() / 8.0
                val lum = luminance(bmp, cx.toInt().coerceIn(0, bmp.width - 1), cy.toInt().coerceIn(0, bmp.height - 1))
                val light = lum > 140
                if (prevLight != null && prevLight != light) alternations++
                prevLight = light
                total++
            }
            prevLight = null // reset each rank for row-wise check
        }
        // also check vertical alternation roughly
        return alternations.toDouble() / total.coerceAtLeast(1)
    }

    private fun luminance(bmp: Bitmap, x: Int, y: Int): Int {
        val c = bmp.getPixel(x, y)
        val r = Color.red(c)
        val g = Color.green(c)
        val b = Color.blue(c)
        return (0.299 * r + 0.587 * g + 0.114 * b).toInt()
    }

    private fun squaresToFen(bmp: Bitmap, board: Rect, flipped: Boolean): String {
        val grid = Array(8) { arrayOfNulls<Char>(8) }
        for (rank in 0 until 8) {
            for (file in 0 until 8) {
                val cell = cellRect(board, file, rank)
                val piece = classifySquare(bmp, cell, file, rank)
                grid[rank][file] = piece
            }
        }
        // If flipped, reverse ranks and files for FEN (black at bottom on screen)
        val fenRanks = StringBuilder()
        val rankOrder = if (flipped) (0..7) else (7 downTo 0)
        val fileOrder = if (flipped) (7 downTo 0) else (0..7)
        for (r in rankOrder) {
            var empty = 0
            for (f in fileOrder) {
                val p = grid[r][f]
                if (p == null) {
                    empty++
                } else {
                    if (empty > 0) {
                        fenRanks.append(empty)
                        empty = 0
                    }
                    fenRanks.append(p)
                }
            }
            if (empty > 0) fenRanks.append(empty)
            fenRanks.append('/')
        }
        val boardPart = fenRanks.dropLast(1)
        // default white to move; OverlayService can toggle
        return "$boardPart w KQkq - 0 1"
    }

    private fun cellRect(board: Rect, file: Int, rank: Int): Rect {
        val cw = board.width() / 8f
        val ch = board.height() / 8f
        val l = (board.left + file * cw).toInt()
        val t = (board.top + rank * ch).toInt()
        val r = (board.left + (file + 1) * cw).toInt()
        val b = (board.top + (rank + 1) * ch).toInt()
        // inset to avoid borders
        val ix = ((r - l) * 0.12f).toInt()
        val iy = ((b - t) * 0.12f).toInt()
        return Rect(l + ix, t + iy, r - ix, b - iy)
    }

    /**
     * Classify a square: empty or piece letter (PNBRQK / pnbrqk).
     * Uses occupancy + brightness + simple shape heuristics.
     */
    private fun classifySquare(bmp: Bitmap, cell: Rect, file: Int, rank: Int): Char? {
        val samples = samplePixels(bmp, cell, 12)
        if (samples.isEmpty()) return null

        // Expected empty square color alternates
        val expectedLight = (file + rank) % 2 == 0 // depends on orientation; we use variance instead

        val avgLum = samples.map { it.first }.average()
        val variance = samples.map { val d = it.first - avgLum; d * d }.average()

        // Empty squares are relatively uniform
        if (variance < 180) return null

        // Piece pixels: those far from median luminance of the cell edge (square color)
        val edgeLum = edgeLuminance(bmp, cell)
        val piecePixels = samples.filter { abs(it.first - edgeLum) > 35 }
        if (piecePixels.size < samples.size * 0.08) return null

        val pieceLum = piecePixels.map { it.first }.average()
        val isWhitePiece = pieceLum > edgeLum // light piece on dark OR overall bright piece
            || pieceLum > 160

        // Shape / fill ratio heuristics for piece type
        val fill = piecePixels.size.toDouble() / samples.size
        val aspect = cell.height().toDouble() / cell.width().coerceAtLeast(1)

        val type = when {
            fill > 0.55 && aspect > 1.15 -> 'Q' // tall dense → queen-ish
            fill > 0.50 -> 'K' // dense center → king-ish
            fill > 0.35 && fill <= 0.50 -> 'R'
            fill > 0.22 && fill <= 0.40 -> if (aspect < 0.95) 'N' else 'B'
            else -> 'P'
        }

        return if (isWhitePiece) type else type.lowercaseChar()
    }

    private fun edgeLuminance(bmp: Bitmap, cell: Rect): Double {
        val pts = listOf(
            cell.left to cell.top,
            cell.right - 1 to cell.top,
            cell.left to cell.bottom - 1,
            cell.right - 1 to cell.bottom - 1,
            cell.centerX() to cell.top,
            cell.centerX() to cell.bottom - 1
        )
        return pts.map { (x, y) ->
            luminance(bmp, x.coerceIn(0, bmp.width - 1), y.coerceIn(0, bmp.height - 1))
        }.average()
    }

    private fun samplePixels(bmp: Bitmap, cell: Rect, grid: Int): List<Pair<Int, Int>> {
        val out = mutableListOf<Pair<Int, Int>>()
        for (i in 0 until grid) {
            for (j in 0 until grid) {
                val x = cell.left + (i + 0.5) * cell.width() / grid
                val y = cell.top + (j + 0.5) * cell.height() / grid
                val xi = x.toInt().coerceIn(0, bmp.width - 1)
                val yi = y.toInt().coerceIn(0, bmp.height - 1)
                val lum = luminance(bmp, xi, yi)
                out.add(lum to Color.rgb(
                    Color.red(bmp.getPixel(xi, yi)),
                    Color.green(bmp.getPixel(xi, yi)),
                    Color.blue(bmp.getPixel(xi, yi))
                ))
            }
        }
        return out
    }

    /** Map board-square (0-63, a1=0) to screen pixel center given board rect and orientation. */
    fun squareToScreen(board: Rect, square: Int, flipped: Boolean): Pair<Float, Float> {
        val file = square % 8
        val rank = square / 8
        val f = if (flipped) 7 - file else file
        val r = if (flipped) rank else 7 - rank
        val cx = board.left + (f + 0.5f) * board.width() / 8f
        val cy = board.top + (r + 0.5f) * board.height() / 8f
        return cx to cy
    }
}

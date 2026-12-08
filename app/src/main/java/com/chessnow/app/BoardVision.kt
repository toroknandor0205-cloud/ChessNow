package com.chessnow.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Learn locks START FEN + fixed board rectangle (no re-detect every frame).
 * Moves detected by occupancy delta → legal move, with full-grid fallback.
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
    private var lastOcc: Array<BooleanArray>? = null

    // Adaptive thresholds from Learn calibration
    private var varThresh = 100.0
    private var satThresh = 18.0

    fun isLearned(): Boolean = learned
    fun currentPosition(): String = currentFen

    fun resetLearn() {
        learned = false
        currentFen = START_FEN
        boardBounds = null
        lastOcc = null
    }

    fun learnFromStart(bitmap: Bitmap, flipped: Boolean): Boolean {
        val region = findBoard(bitmap) ?: fallbackBoard(bitmap)
        flippedState = flipped
        boardBounds = Rect(region.bounds)
        currentFen = START_FEN
        calibrate(bitmap, region.bounds)
        lastOcc = readOccupancy(bitmap, region.bounds)
        learned = true
        return true
    }

    fun analyzeScreenshot(bitmap: Bitmap, preferFlipped: Boolean = false): VisionResult? {
        // CRITICAL: after Learn, NEVER re-find board — shifting bounds breaks tracking
        val bounds = if (learned && boardBounds != null) {
            Rect(boardBounds)
        } else {
            val region = findBoard(bitmap) ?: fallbackBoard(bitmap)
            boardBounds = Rect(region.bounds)
            Rect(region.bounds)
        }

        val flipped = if (learned) flippedState else preferFlipped
        val region = BoardRegion(bounds, flipped)
        val occ = readOccupancy(bitmap, bounds)

        if (!learned) {
            if (isStartLike(occ)) {
                currentFen = START_FEN
                flippedState = preferFlipped
                calibrate(bitmap, bounds)
                lastOcc = occ
                learned = true
                return VisionResult(START_FEN, region.copy(flipped = preferFlipped), 0.7f)
            }
            return VisionResult(currentFen, region, 0.3f)
        }

        val prev = lastOcc
        if (prev == null) {
            lastOcc = occ
            return VisionResult(currentFen, region, 0.9f)
        }

        // Expected occupancy from current FEN
        val expected = try {
            occupancyFromFen(ChessEngine.Board.fromFen(currentFen), flipped)
        } catch (_: Exception) {
            null
        }

        if (expected != null) {
            val d = occDiffCount(expected, occ)
            if (d <= 1) {
                lastOcc = occ
                return VisionResult(currentFen, region, 0.98f)
            }
        }

        // 1) Delta vs previous frame → legal move
        val changes = diffOcc(prev, occ)
        if (changes.isNotEmpty()) {
            val byDelta = matchLegalFromDelta(currentFen, changes, flipped)
            if (byDelta != null) {
                currentFen = byDelta
                lastOcc = occ
                return VisionResult(byDelta, region, 0.95f)
            }
        }

        // 2) Full occupancy vs all legal 1-ply and 2-ply
        val byFull = matchByFullOccupancy(currentFen, occ, flipped)
        if (byFull != null) {
            currentFen = byFull.first
            lastOcc = occ
            return VisionResult(byFull.first, region, byFull.second)
        }

        // 3) If previous-frame delta looks like a move but legal match failed,
        // try matching delta against ALL legal moves with soft rules
        if (changes.size in 1..6) {
            val soft = softMatchDelta(currentFen, changes, flipped)
            if (soft != null) {
                currentFen = soft
                lastOcc = occ
                return VisionResult(soft, region, 0.8f)
            }
        }

        lastOcc = occ
        return VisionResult(currentFen, region, 0.4f)
    }

    private data class Change(val file: Int, val rank: Int, val occupiedNow: Boolean)

    private fun diffOcc(a: Array<BooleanArray>, b: Array<BooleanArray>): List<Change> {
        val out = mutableListOf<Change>()
        for (r in 0 until 8) for (f in 0 until 8) {
            if (a[r][f] != b[r][f]) out.add(Change(f, r, b[r][f]))
        }
        return out
    }

    private fun occDiffCount(a: Array<BooleanArray>, b: Array<BooleanArray>): Int {
        var d = 0
        for (r in 0 until 8) for (f in 0 until 8) if (a[r][f] != b[r][f]) d++
        return d
    }

    private fun screenToSq(file: Int, rank: Int, flipped: Boolean): Int {
        val engFile = if (flipped) 7 - file else file
        val engRank = if (flipped) rank else 7 - rank
        return engFile + engRank * 8
    }

    private fun matchLegalFromDelta(fen: String, changes: List<Change>, flipped: Boolean): String? {
        return try {
            val board = ChessEngine.Board.fromFen(fen)
            val moves = board.generateLegalMoves()
            val emptied = changes.filter { !it.occupiedNow }.map { screenToSq(it.file, it.rank, flipped) }.toSet()
            val filled = changes.filter { it.occupiedNow }.map { screenToSq(it.file, it.rank, flipped) }.toSet()

            // Quiet / capture / castle candidates
            for (m in moves) {
                if (m.from !in emptied && !m.isCastle) continue

                if (m.isCastle) {
                    if (m.from in emptied && m.to in filled) {
                        val c = board.copy(); c.makeMove(m); return fenAfter(c)
                    }
                    continue
                }

                // Destination gained a piece
                if (m.to in filled) {
                    val c = board.copy(); c.makeMove(m); return fenAfter(c)
                }
                // Capture: destination was occupied, stays occupied → only from emptied
                if (board.pieceAt(m.to) != null && emptied.size in 1..2 && filled.isEmpty()) {
                    val c = board.copy(); c.makeMove(m); return fenAfter(c)
                }
                // Capture with highlight noise: from emptied, to may appear in either set
                if (board.pieceAt(m.to) != null && m.from in emptied) {
                    if (filled.isEmpty() || m.to in filled || filled.size <= 2) {
                        val c = board.copy(); c.makeMove(m); return fenAfter(c)
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun softMatchDelta(fen: String, changes: List<Change>, flipped: Boolean): String? {
        return try {
            val board = ChessEngine.Board.fromFen(fen)
            val moves = board.generateLegalMoves()
            val emptied = changes.filter { !it.occupiedNow }.map { screenToSq(it.file, it.rank, flipped) }.toSet()
            if (emptied.isEmpty()) return null

            // Prefer moves whose from-square emptied
            val candidates = moves.filter { it.from in emptied }
            if (candidates.size == 1) {
                val c = board.copy(); c.makeMove(candidates[0]); return fenAfter(c)
            }
            // If multiple, pick one whose to matches a filled square if any
            val filled = changes.filter { it.occupiedNow }.map { screenToSq(it.file, it.rank, flipped) }.toSet()
            val hit = candidates.firstOrNull { it.to in filled }
            if (hit != null) {
                val c = board.copy(); c.makeMove(hit); return fenAfter(c)
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun matchByFullOccupancy(
        fen: String,
        observed: Array<BooleanArray>,
        flipped: Boolean
    ): Pair<String, Float>? {
        return try {
            val board = ChessEngine.Board.fromFen(fen)
            val moves = board.generateLegalMoves()
            var bestFen: String? = null
            var bestDiff = 64

            fun consider(b: ChessEngine.Board) {
                val exp = occupancyFromFen(b, flipped)
                val d = occDiffCount(exp, observed)
                if (d < bestDiff) {
                    bestDiff = d
                    bestFen = fenAfter(b)
                }
            }

            for (m in moves) {
                val copy = board.copy(); copy.makeMove(m); consider(copy)
            }
            if (bestDiff > 2) {
                for (m1 in moves) {
                    val mid = board.copy(); mid.makeMove(m1)
                    for (m2 in mid.generateLegalMoves()) {
                        val end = mid.copy(); end.makeMove(m2); consider(end)
                    }
                }
            }

            // Require clearly better than current position
            val curDiff = try {
                occDiffCount(occupancyFromFen(board, flipped), observed)
            } catch (_: Exception) { 64 }

            if (bestFen != null && bestDiff <= 3 && bestDiff < curDiff) {
                val conf = if (bestDiff == 0) 0.97f else 0.85f
                return bestFen to conf
            }
            null
        } catch (_: Exception) {
            null
        }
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

    private fun calibrate(bmp: Bitmap, board: Rect) {
        val emptyVars = mutableListOf<Double>()
        val pieceVars = mutableListOf<Double>()
        val emptySats = mutableListOf<Double>()
        val pieceSats = mutableListOf<Double>()
        for (rank in 0 until 8) {
            for (file in 0 until 8) {
                val cell = cellRect(board, file, rank)
                val (v, s) = cellStats(bmp, cell)
                val emptyRank = rank in 2..5 // START middle ranks empty
                if (emptyRank) {
                    emptyVars += v
                    emptySats += s
                } else {
                    pieceVars += v
                    pieceSats += s
                }
            }
        }
        val eVar = emptyVars.average().takeIf { !it.isNaN() } ?: 30.0
        val pVar = pieceVars.average().takeIf { !it.isNaN() } ?: 250.0
        val eSat = emptySats.average().takeIf { !it.isNaN() } ?: 40.0
        val pSat = pieceSats.average().takeIf { !it.isNaN() } ?: 15.0
        varThresh = (eVar + pVar) / 2.0
        if (varThresh < eVar + 30) varThresh = eVar + 40
        // Pieces often desaturate the green (lower sat) OR add contrast
        satThresh = (eSat + pSat) / 2.0
    }

    fun findBoard(bitmap: Bitmap): BoardRegion? {
        val w = bitmap.width
        val h = bitmap.height
        var best: Rect? = null
        var bestScore = 0.0

        val minSize = min(w, h) * 2 / 5
        val maxSize = min(w, h)

        var size = maxSize
        while (size >= minSize) {
            val step = (size / 10).coerceAtLeast(6)
            var top = 0
            while (top + size <= h) {
                var left = 0
                while (left + size <= w) {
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
        return if (best != null && bestScore > 0.40) BoardRegion(best) else null
    }

    private fun fallbackBoard(bitmap: Bitmap): BoardRegion {
        val w = bitmap.width
        val h = bitmap.height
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
                val cx = (r.left + (file + 0.5f) * cw).toInt().coerceIn(0, bmp.width - 1)
                val cy = (r.top + (rank + 0.5f) * ch).toInt().coerceIn(0, bmp.height - 1)
                val c = bmp.getPixel(cx, cy)
                val red = Color.red(c)
                val g = Color.green(c)
                val b = Color.blue(c)
                val lum = (0.299 * red + 0.587 * g + 0.114 * b).toInt()
                val expectLight = (file + rank) % 2 == 0
                if ((lum > 95) == expectLight) alt++
                if (g > red + 8 && g > b + 5) greenish++
                total++
            }
        }
        val pattern = alt.toDouble() / total
        val green = greenish.toDouble() / total
        return pattern * 0.55 + green * 0.45
    }

    private fun cellStats(bmp: Bitmap, cell: Rect): Pair<Double, Double> {
        var sumL = 0.0
        var sumL2 = 0.0
        var sumSat = 0.0
        var n = 0
        val g = 5
        for (i in 1 until g) {
            for (j in 1 until g) {
                val x = (cell.left + i * cell.width() / g.toFloat()).toInt().coerceIn(0, bmp.width - 1)
                val y = (cell.top + j * cell.height() / g.toFloat()).toInt().coerceIn(0, bmp.height - 1)
                val c = bmp.getPixel(x, y)
                val r = Color.red(c)
                val gg = Color.green(c)
                val b = Color.blue(c)
                val lum = 0.299 * r + 0.587 * gg + 0.114 * b
                val max = maxOf(r, gg, b).toDouble()
                val minc = minOf(r, gg, b).toDouble()
                val sat = if (max > 1) ((max - minc) / max) * 100.0 else 0.0
                sumL += lum
                sumL2 += lum * lum
                sumSat += sat
                n++
            }
        }
        if (n == 0) return 0.0 to 0.0
        val mean = sumL / n
        val variance = (sumL2 / n) - mean * mean
        return variance to (sumSat / n)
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

    private fun isOccupied(bmp: Bitmap, cell: Rect): Boolean {
        val (variance, sat) = cellStats(bmp, cell)
        // Piece: high local contrast OR low saturation vs green empty
        if (variance > varThresh) return true
        // Flat but not green (piece fills square): low saturation relative to empty greens
        // Empty greens are saturated; wooden/white/black pieces less so in center
        if (variance > varThresh * 0.45 && sat < satThresh) return true
        return false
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
        return top >= 10 && bot >= 10 && mid <= 8
    }

    private fun cellRect(board: Rect, file: Int, rank: Int): Rect {
        val cw = board.width() / 8f
        val ch = board.height() / 8f
        val l = (board.left + file * cw).toInt()
        val t = (board.top + rank * ch).toInt()
        val r = (board.left + (file + 1) * cw).toInt()
        val b = (board.top + (rank + 1) * ch).toInt()
        val ix = ((r - l) * 0.28f).toInt()
        val iy = ((b - t) * 0.28f).toInt()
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

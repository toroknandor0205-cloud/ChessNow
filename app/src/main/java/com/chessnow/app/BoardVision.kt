package com.chessnow.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Learn freezes board bounds + empty-square colors.
 * Occupancy = color distance from empty light/dark templates (not variance).
 * Move tracking: pick legal (1–2 ply) FEN that best matches observed occupancy
 * relative to the current FEN — works even with noisy grids.
 */
object BoardVision {

    data class BoardRegion(val bounds: Rect, val flipped: Boolean = false)

    data class VisionResult(
        val fen: String,
        val board: BoardRegion,
        val confidence: Float
    )

    private data class Rgb(val r: Double, val g: Double, val b: Double) {
        fun dist(o: Rgb): Double {
            val dr = r - o.r; val dg = g - o.g; val db = b - o.b
            return sqrt(dr * dr + dg * dg + db * db)
        }
    }

    private const val START_FEN =
        "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

    private var learned = false
    private var currentFen: String = START_FEN
    private var boardBounds: Rect? = null
    private var flippedState = false

    // Empty square color templates (from Learn, ranks 2–5)
    private var emptyLight = Rgb(180.0, 200.0, 140.0)
    private var emptyDark = Rgb(80.0, 120.0, 60.0)
    private var occupyDist = 28.0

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
        calibrateEmptyColors(bitmap, region.bounds)
        learned = true
        return true
    }

    fun analyzeScreenshot(bitmap: Bitmap, preferFlipped: Boolean = false): VisionResult? {
        // Freeze bounds after Learn — re-detecting shifts grid and kills tracking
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
                calibrateEmptyColors(bitmap, bounds)
                learned = true
                return VisionResult(START_FEN, region.copy(flipped = preferFlipped), 0.7f)
            }
            return VisionResult(currentFen, region, 0.3f)
        }

        // Relative match: which legal continuation best explains the screen?
        val updated = updateFenFromOccupancy(currentFen, occ, flipped)
        if (updated != null) {
            currentFen = updated.first
            return VisionResult(updated.first, region, updated.second)
        }

        return VisionResult(currentFen, region, 0.5f)
    }

    /**
     * Compare observed occupancy to current FEN and every 1-ply / 2-ply child.
     * Accept a child if it fits clearly better than staying put.
     */
    private fun updateFenFromOccupancy(
        fen: String,
        observed: Array<BooleanArray>,
        flipped: Boolean
    ): Pair<String, Float>? {
        return try {
            val root = ChessEngine.Board.fromFen(fen)
            val rootDiff = occDiffCount(occupancyFromFen(root, flipped), observed)

            // Already matches well enough
            if (rootDiff <= 2) {
                return fen to 0.97f
            }

            var bestFen = fen
            var bestDiff = rootDiff
            var moved = false

            val moves = root.generateLegalMoves()

            for (m in moves) {
                val b = root.copy()
                b.makeMove(m)
                val d = occDiffCount(occupancyFromFen(b, flipped), observed)
                if (d < bestDiff) {
                    bestDiff = d
                    bestFen = fenAfter(b)
                    moved = true
                }
            }

            // If still bad, opponent may have replied — try 2 plies
            if (bestDiff > 3) {
                for (m1 in moves) {
                    val mid = root.copy()
                    mid.makeMove(m1)
                    for (m2 in mid.generateLegalMoves()) {
                        val end = mid.copy()
                        end.makeMove(m2)
                        val d = occDiffCount(occupancyFromFen(end, flipped), observed)
                        if (d < bestDiff) {
                            bestDiff = d
                            bestFen = fenAfter(end)
                            moved = true
                        }
                    }
                }
            }

            // Accept if improved by ≥2 squares OR absolute match is decent
            val improved = bestDiff <= rootDiff - 2
            val goodEnough = bestDiff <= 4
            if (moved && (improved || goodEnough)) {
                val conf = when {
                    bestDiff <= 1 -> 0.98f
                    bestDiff <= 2 -> 0.92f
                    bestDiff <= 4 -> 0.8f
                    else -> 0.65f
                }
                return bestFen to conf
            }

            // Staying: only if current is OK
            if (rootDiff <= 4) return fen to 0.7f
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun occDiffCount(a: Array<BooleanArray>, b: Array<BooleanArray>): Int {
        var d = 0
        for (r in 0 until 8) for (f in 0 until 8) {
            if (a[r][f] != b[r][f]) d++
        }
        return d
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

    private fun calibrateEmptyColors(bmp: Bitmap, board: Rect) {
        val lights = mutableListOf<Rgb>()
        val darks = mutableListOf<Rgb>()
        val pieceDists = mutableListOf<Double>()

        for (rank in 0 until 8) {
            for (file in 0 until 8) {
                val rgb = cellMean(bmp, cellRect(board, file, rank))
                val isLight = (file + rank) % 2 == 0
                // START: screen ranks 2–5 should be empty (white at bottom)
                if (rank in 2..5) {
                    if (isLight) lights += rgb else darks += rgb
                }
            }
        }

        if (lights.isNotEmpty()) {
            emptyLight = Rgb(
                lights.map { it.r }.average(),
                lights.map { it.g }.average(),
                lights.map { it.b }.average()
            )
        }
        if (darks.isNotEmpty()) {
            emptyDark = Rgb(
                darks.map { it.r }.average(),
                darks.map { it.g }.average(),
                darks.map { it.b }.average()
            )
        }

        // Piece squares on start (ranks 0,1,6,7): distance from empty template
        for (rank in listOf(0, 1, 6, 7)) {
            for (file in 0 until 8) {
                val rgb = cellMean(bmp, cellRect(board, file, rank))
                val isLight = (file + rank) % 2 == 0
                val empty = if (isLight) emptyLight else emptyDark
                pieceDists += empty.dist(rgb)
            }
        }

        val meanPiece = pieceDists.average().takeIf { !it.isNaN() } ?: 50.0
        // Threshold: halfway to typical piece distance, min 18
        occupyDist = (meanPiece * 0.45).coerceIn(18.0, 55.0)
    }

    private fun cellMean(bmp: Bitmap, cell: Rect): Rgb {
        var rs = 0.0; var gs = 0.0; var bs = 0.0; var n = 0
        val steps = 5
        for (i in 1 until steps) {
            for (j in 1 until steps) {
                val x = (cell.left + i * cell.width() / steps.toFloat()).toInt()
                    .coerceIn(0, bmp.width - 1)
                val y = (cell.top + j * cell.height() / steps.toFloat()).toInt()
                    .coerceIn(0, bmp.height - 1)
                val c = bmp.getPixel(x, y)
                rs += Color.red(c); gs += Color.green(c); bs += Color.blue(c)
                n++
            }
        }
        if (n == 0) return Rgb(0.0, 0.0, 0.0)
        return Rgb(rs / n, gs / n, bs / n)
    }

    private fun readOccupancy(bmp: Bitmap, board: Rect): Array<BooleanArray> {
        val grid = Array(8) { BooleanArray(8) }
        for (rank in 0 until 8) {
            for (file in 0 until 8) {
                val rgb = cellMean(bmp, cellRect(board, file, rank))
                val isLight = (file + rank) % 2 == 0
                val empty = if (isLight) emptyLight else emptyDark
                grid[rank][file] = empty.dist(rgb) >= occupyDist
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
        return top >= 10 && bot >= 10 && mid <= 8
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
        val checker = if (pattern < 0.5) pattern else 0.5 + (1.0 - pattern) * 0.2
        return checker * 0.6 + green * 0.4
    }

    private fun cellRect(board: Rect, file: Int, rank: Int): Rect {
        val cw = board.width() / 8f
        val ch = board.height() / 8f
        val l = (board.left + file * cw).toInt()
        val t = (board.top + rank * ch).toInt()
        val r = (board.left + (file + 1) * cw).toInt()
        val b = (board.top + (rank + 1) * ch).toInt()
        // Center inset — ignore highlight rings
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

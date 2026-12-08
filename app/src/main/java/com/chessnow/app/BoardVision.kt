package com.chessnow.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Move tracking that actually works on chess.com:
 * 1) Learn freezes board rect + empty colors + START FEN
 * 2) Every frame: per-square RGB; big color deltas = moved squares
 * 3) Match those squares to a legal move (from/to)
 * Absolute occupancy is only a backup — delta is primary.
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

        val lum: Double get() = 0.299 * r + 0.587 * g + 0.114 * b
    }

    private data class CellDelta(val file: Int, val rank: Int, val dist: Double)

    private const val START_FEN =
        "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

    private var learned = false
    private var currentFen: String = START_FEN
    private var boardBounds: Rect? = null
    private var flippedState = false

    private var emptyLight = Rgb(190.0, 210.0, 150.0)
    private var emptyDark = Rgb(90.0, 130.0, 70.0)

    /** Previous frame cell colors — PRIMARY signal for moves. */
    private var prevColors: Array<Array<Rgb>>? = null

    fun isLearned(): Boolean = learned
    fun currentPosition(): String = currentFen

    fun resetLearn() {
        learned = false
        currentFen = START_FEN
        boardBounds = null
        prevColors = null
    }

    fun learnFromStart(bitmap: Bitmap, flipped: Boolean): Boolean {
        val region = findBoard(bitmap) ?: fallbackBoard(bitmap)
        flippedState = flipped
        boardBounds = Rect(region.bounds)
        currentFen = START_FEN
        calibrateEmpty(bitmap, region.bounds)
        prevColors = readColors(bitmap, region.bounds)
        learned = true
        return true
    }

    fun analyzeScreenshot(bitmap: Bitmap, preferFlipped: Boolean = false): VisionResult? {
        val bounds = if (learned && boardBounds != null) {
            Rect(boardBounds)
        } else {
            val region = findBoard(bitmap) ?: fallbackBoard(bitmap)
            boardBounds = Rect(region.bounds)
            Rect(region.bounds)
        }

        val flipped = if (learned) flippedState else preferFlipped
        val region = BoardRegion(bounds, flipped)
        val colors = readColors(bitmap, bounds)

        if (!learned) {
            currentFen = START_FEN
            flippedState = preferFlipped
            calibrateEmpty(bitmap, bounds)
            prevColors = colors
            learned = true
            return VisionResult(START_FEN, region.copy(flipped = preferFlipped), 0.6f)
        }

        val prev = prevColors
        if (prev == null) {
            prevColors = colors
            return VisionResult(currentFen, region, 0.9f)
        }

        // --- PRIMARY: frame-to-frame color deltas ---
        val deltas = mutableListOf<CellDelta>()
        for (rank in 0 until 8) {
            for (file in 0 until 8) {
                val d = colors[rank][file].dist(prev[rank][file])
                if (d >= 18.0) {
                    deltas += CellDelta(file, rank, d)
                }
            }
        }
        deltas.sortByDescending { it.dist }

        if (deltas.isNotEmpty()) {
            val matched = matchMoveFromDeltas(currentFen, deltas, colors, flipped)
            if (matched != null) {
                currentFen = matched
                prevColors = colors
                return VisionResult(matched, region, 0.95f)
            }
        }

        // --- BACKUP: relative occupancy vs legal moves ---
        val occ = colorsToOccupancy(colors)
        val byOcc = matchByOccupancyRelative(currentFen, occ, flipped)
        if (byOcc != null) {
            currentFen = byOcc.first
            prevColors = colors
            return VisionResult(byOcc.first, region, byOcc.second)
        }

        // No move detected — still refresh colors so next delta is vs settled board
        // Only refresh if almost no change (board idle); if mid-animation keep prev
        if (deltas.size <= 1) {
            prevColors = colors
        }
        return VisionResult(currentFen, region, 0.55f)
    }

    /**
     * Map the strongest color-changing squares to a legal move.
     */
    private fun matchMoveFromDeltas(
        fen: String,
        deltas: List<CellDelta>,
        colors: Array<Array<Rgb>>,
        flipped: Boolean
    ): String? {
        return try {
            val board = ChessEngine.Board.fromFen(fen)
            val moves = board.generateLegalMoves()
            if (moves.isEmpty()) return null

            val top = deltas.take(8)
            val changedSq = top.map { screenToEngineSq(it.file, it.rank, flipped) }.toSet()

            // Classify emptied vs filled using distance-to-empty
            val emptied = mutableSetOf<Int>()
            val filled = mutableSetOf<Int>()
            for (c in top) {
                val sq = screenToEngineSq(c.file, c.rank, flipped)
                val rgb = colors[c.rank][c.file]
                val isLight = (c.file + c.rank) % 2 == 0
                val empty = if (isLight) emptyLight else emptyDark
                if (empty.dist(rgb) < 22.0) emptied += sq else filled += sq
            }

            var best: ChessEngine.Move? = null
            var bestScore = -1

            for (m in moves) {
                var score = 0
                if (m.from in changedSq) score += 4
                if (m.to in changedSq) score += 4
                if (m.from in emptied) score += 5
                if (m.to in filled) score += 5
                // Capture: to may stay "occupied" looking
                if (board.pieceAt(m.to) != null && m.from in emptied) score += 3
                if (m.isCastle && m.from in changedSq) score += 2

                if (score > bestScore) {
                    bestScore = score
                    best = m
                }
            }

            // Need solid evidence
            if (best != null && bestScore >= 8) {
                val copy = board.copy()
                copy.makeMove(best)
                return fenAfter(copy)
            }

            // Weaker: only from-square emptied among legal moves
            if (emptied.isNotEmpty()) {
                val cands = moves.filter { it.from in emptied }
                if (cands.size == 1) {
                    val copy = board.copy()
                    copy.makeMove(cands[0])
                    return fenAfter(copy)
                }
                if (cands.isNotEmpty() && filled.isNotEmpty()) {
                    val hit = cands.firstOrNull { it.to in filled }
                    if (hit != null) {
                        val copy = board.copy()
                        copy.makeMove(hit)
                        return fenAfter(copy)
                    }
                }
            }

            // 2-ply: own move + opponent reply already on screen
            if (deltas.size >= 3) {
                for (m1 in moves) {
                    val mid = board.copy()
                    mid.makeMove(m1)
                    for (m2 in mid.generateLegalMoves()) {
                        var score = 0
                        if (m1.from in changedSq) score += 2
                        if (m1.to in changedSq) score += 2
                        if (m2.from in changedSq) score += 2
                        if (m2.to in changedSq) score += 2
                        if (score >= 8) {
                            val end = mid.copy()
                            end.makeMove(m2)
                            return fenAfter(end)
                        }
                    }
                }
            }

            null
        } catch (_: Exception) {
            null
        }
    }

    private fun matchByOccupancyRelative(
        fen: String,
        observed: Array<BooleanArray>,
        flipped: Boolean
    ): Pair<String, Float>? {
        return try {
            val root = ChessEngine.Board.fromFen(fen)
            val rootDiff = occDiff(occupancyFromFen(root, flipped), observed)
            if (rootDiff <= 2) return fen to 0.9f

            var bestFen = fen
            var bestDiff = rootDiff
            var moved = false

            val moves = root.generateLegalMoves()
            for (m in moves) {
                val b = root.copy()
                b.makeMove(m)
                val d = occDiff(occupancyFromFen(b, flipped), observed)
                if (d < bestDiff) {
                    bestDiff = d
                    bestFen = fenAfter(b)
                    moved = true
                }
            }

            if (bestDiff > 3) {
                for (m1 in moves) {
                    val mid = root.copy()
                    mid.makeMove(m1)
                    for (m2 in mid.generateLegalMoves()) {
                        val end = mid.copy()
                        end.makeMove(m2)
                        val d = occDiff(occupancyFromFen(end, flipped), observed)
                        if (d < bestDiff) {
                            bestDiff = d
                            bestFen = fenAfter(end)
                            moved = true
                        }
                    }
                }
            }

            if (moved && bestDiff <= rootDiff - 2 && bestDiff <= 8) {
                return bestFen to 0.75f
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun screenToEngineSq(file: Int, rank: Int, flipped: Boolean): Int {
        val engFile = if (flipped) 7 - file else file
        val engRank = if (flipped) rank else 7 - rank
        return engFile + engRank * 8
    }

    private fun occupancyFromFen(b: ChessEngine.Board, flipped: Boolean): Array<BooleanArray> {
        val grid = Array(8) { BooleanArray(8) }
        for (sq in 0 until 64) {
            if (b.pieceAt(sq) == null) continue
            val engFile = sq % 8
            val engRank = sq / 8
            val sf = if (flipped) 7 - engFile else engFile
            val sr = if (flipped) engRank else 7 - engRank
            grid[sr][sf] = true
        }
        return grid
    }

    private fun colorsToOccupancy(colors: Array<Array<Rgb>>): Array<BooleanArray> {
        val grid = Array(8) { BooleanArray(8) }
        for (rank in 0 until 8) {
            for (file in 0 until 8) {
                grid[rank][file] = isOccupiedColor(colors[rank][file], file, rank)
            }
        }
        return grid
    }

    private fun isOccupiedColor(rgb: Rgb, file: Int, rank: Int): Boolean {
        val isLight = (file + rank) % 2 == 0
        val empty = if (isLight) emptyLight else emptyDark
        val d = empty.dist(rgb)
        // Strong green + close to empty template → empty
        val greenness = rgb.g - maxOf(rgb.r, rgb.b)
        if (greenness > 12 && d < 25) return false
        // White-ish piece
        if (rgb.lum > 155 && d > 20) return true
        // Dark piece (low lum, not green)
        if (rgb.lum < 95 && greenness < 12 && d > 18) return true
        return d >= 26
    }

    private fun occDiff(a: Array<BooleanArray>, b: Array<BooleanArray>): Int {
        var d = 0
        for (r in 0 until 8) for (f in 0 until 8) if (a[r][f] != b[r][f]) d++
        return d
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

    private fun calibrateEmpty(bmp: Bitmap, board: Rect) {
        val lights = mutableListOf<Rgb>()
        val darks = mutableListOf<Rgb>()
        for (rank in 2..5) {
            for (file in 0 until 8) {
                val rgb = cellMean(bmp, cellRect(board, file, rank))
                if ((file + rank) % 2 == 0) lights += rgb else darks += rgb
            }
        }
        if (lights.isNotEmpty()) {
            emptyLight = Rgb(lights.map { it.r }.average(), lights.map { it.g }.average(), lights.map { it.b }.average())
        }
        if (darks.isNotEmpty()) {
            emptyDark = Rgb(darks.map { it.r }.average(), darks.map { it.g }.average(), darks.map { it.b }.average())
        }
    }

    private fun readColors(bmp: Bitmap, board: Rect): Array<Array<Rgb>> {
        return Array(8) { rank ->
            Array(8) { file ->
                cellMean(bmp, cellRect(board, file, rank))
            }
        }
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

    private fun cellRect(board: Rect, file: Int, rank: Int): Rect {
        val cw = board.width() / 8f
        val ch = board.height() / 8f
        val l = (board.left + file * cw).toInt()
        val t = (board.top + rank * ch).toInt()
        val r = (board.left + (file + 1) * cw).toInt()
        val b = (board.top + (rank + 1) * ch).toInt()
        val ix = ((r - l) * 0.30f).toInt()
        val iy = ((b - t) * 0.30f).toInt()
        return Rect(l + ix, t + iy, r - ix, b - iy)
    }

    fun findBoard(bitmap: Bitmap): BoardRegion? {
        val w = bitmap.width
        val h = bitmap.height
        var best: Rect? = null
        var bestScore = 0.0
        val minSize = min(w, h) * 2 / 5
        var size = min(w, h)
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
                if ((lum > 95) == ((file + rank) % 2 == 0)) alt++
                if (g > red + 8 && g > b + 5) greenish++
                total++
            }
        }
        val pattern = alt.toDouble() / total
        val green = greenish.toDouble() / total
        return (if (pattern < 0.5) pattern else 0.5) * 0.55 + green * 0.45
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

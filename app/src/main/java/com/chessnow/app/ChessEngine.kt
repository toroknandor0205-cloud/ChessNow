package com.chessnow.app

import android.content.Context

object ChessEngine {

    data class MoveSuggestion(
        val from: Int,
        val to: Int,
        val san: String,
        val uci: String,
        val percent: Int,
        val primary: Boolean
    )

    data class AnalysisResult(
        val moveText: String,
        val evalText: String,
        val suggestions: List<MoveSuggestion> = emptyList()
    )

    private val pieceValues = mapOf(
        'P' to 100, 'N' to 320, 'B' to 330, 'R' to 500, 'Q' to 900, 'K' to 0,
        'p' to -100, 'n' to -320, 'b' to -330, 'r' to -500, 'q' to -900, 'k' to 0
    )

    fun analyze(fen: String, context: Context? = null, eloTarget: Int? = 2000): AnalysisResult {
        if (context != null) {
            val sf = try {
                val moveTime = when {
                    eloTarget == null -> 800
                    eloTarget >= 2400 -> 600
                    eloTarget >= 2000 -> 450
                    else -> 350
                }
                StockfishEngine.analyze(context, fen, eloTarget, moveTime)
            } catch (_: Exception) {
                null
            }
            if (sf != null) {
                return fromStockfish(fen, sf)
            }
        }
        return analyzeFallback(fen)
    }

    private fun fromStockfish(fen: String, sf: StockfishEngine.SfResult): AnalysisResult {
        return try {
            val board = Board.fromFen(fen)
            val side = if (board.whiteToMove) "White" else "Black"

            val evalLine = when {
                sf.mateIn != null -> {
                    val m = sf.mateIn
                    if (m > 0) "Eval ($side): Mate in $m"
                    else "Eval ($side): Mate in ${-m}"
                }
                sf.evalCp != null -> {
                    val pawns = sf.evalCp / 100.0
                    val sign = if (pawns >= 0) "+" else ""
                    "Eval ($side): $sign${"%.2f".format(pawns)}"
                }
                else -> "Eval ($side): —"
            }

            val pvs = sf.multipv.ifEmpty {
                listOf(StockfishEngine.PvLine(1, sf.bestUci, sf.evalCp, sf.mateIn))
            }

            val suggestions = pvs.mapIndexed { idx, pv ->
                val from = uciSquare(pv.uci, 0)
                val to = uciSquare(pv.uci, 2)
                val moves = board.generateLegalMoves()
                val match = moves.find { it.from == from && it.to == to }
                val san = match?.toSanApprox(board) ?: pv.uci
                val pct = when (idx) {
                    0 -> 100
                    1 -> 55
                    else -> 30
                }
                MoveSuggestion(from, to, san, pv.uci, pct, idx == 0)
            }

            val best = suggestions.firstOrNull()
            val bestText = if (best != null) formatBest(best) else sf.bestUci
            AnalysisResult(bestText, evalLine, suggestions)
        } catch (_: Exception) {
            AnalysisResult(sf.bestUci, "Eval: —")
        }
    }

    private fun uciSquare(uci: String, offset: Int): Int {
        if (uci.length < offset + 2) return 0
        val file = uci[offset] - 'a'
        val rank = uci[offset + 1] - '1'
        return file + rank * 8
    }

    private fun analyzeFallback(fen: String): AnalysisResult {
        return try {
            val board = Board.fromFen(fen)
            val moves = board.generateLegalMoves()
            if (moves.isEmpty()) {
                val status = if (board.isInCheck()) "Checkmate" else "Stalemate"
                AnalysisResult(status, "No legal moves")
            } else {
                val scored = moves.map { it to scoreMove(board, it) }.sortedByDescending { it.second }
                val top = scored.take(3)
                val max = top.first().second.coerceAtLeast(1)
                val suggestions = top.mapIndexed { i, (m, sc) ->
                    MoveSuggestion(
                        m.from, m.to, m.toSanApprox(board), m.toUci(),
                        ((sc * 100.0) / max).toInt().coerceIn(5, 100), i == 0
                    )
                }
                val best = suggestions.first()
                AnalysisResult(
                    moveText = formatBest(best),
                    evalText = "Eval: ${board.materialEval() / 100.0}",
                    suggestions = suggestions
                )
            }
        } catch (e: Exception) {
            AnalysisResult("Error", e.message ?: "bad fen")
        }
    }

    fun formatBest(s: MoveSuggestion): String {
        val pieceHint = s.san
        return "$pieceHint (${s.uci})"
    }

    private fun scoreMove(board: Board, move: Move): Int {
        var score = 0
        val copy = board.copy()
        val captured = board.pieceAt(move.to)
        if (captured != null) score += kotlin.math.abs(pieceValues[captured] ?: 0) * 10
        copy.makeMove(move)
        if (copy.isInCheck()) score += 80
        when (move.toUci()) {
            "e2e4", "e7e5" -> score += 200
            "d2d4", "d7d5" -> score += 190
            "g1f3", "g8f6" -> score += 160
            "b1c3", "b8c6" -> score += 150
            "c2c4", "c7c5" -> score += 140
        }
        val file = move.to % 8
        val rank = move.to / 8
        if (file in 2..5 && rank in 2..5) score += 20
        if (copy.isSquareAttacked(move.to, copy.whiteToMove)) {
            val me = board.pieceAt(move.from)
            score -= (kotlin.math.abs(pieceValues[me ?: 'P'] ?: 100) / 2)
        }
        return score
    }

    class Board(
        val squares: Array<Char?>,
        var whiteToMove: Boolean,
        var castling: String,
        var epSquare: Int?
    ) {
        fun pieceAt(sq: Int): Char? = if (sq in 0..63) squares[sq] else null

        fun materialEval(): Int {
            var total = 0
            for (p in squares) if (p != null) total += pieceValues[p] ?: 0
            return total
        }

        fun isInCheck(): Boolean {
            val king = if (whiteToMove) 'K' else 'k'
            val kingSq = squares.indexOf(king)
            if (kingSq < 0) return false
            return isSquareAttacked(kingSq, !whiteToMove)
        }

        fun isSquareAttacked(sq: Int, byWhite: Boolean): Boolean {
            val directions = listOf(
                Pair(1, 2), Pair(1, -2), Pair(-1, 2), Pair(-1, -2),
                Pair(2, 1), Pair(2, -1), Pair(-2, 1), Pair(-2, -1)
            )
            for ((df, dr) in directions) {
                val t = sq + df + dr * 8
                if (t in 0..63 && Math.abs((t % 8) - (sq % 8)) == Math.abs(df)) {
                    val p = squares[t]
                    if (p != null && isWhite(p) == byWhite && (p == 'N' || p == 'n')) return true
                }
            }
            for (dr in -1..1) for (df in -1..1) {
                if (dr == 0 && df == 0) continue
                val t = sq + df + dr * 8
                if (t in 0..63 && Math.abs((t % 8) - (sq % 8)) <= 1) {
                    val p = squares[t]
                    if (p != null && isWhite(p) == byWhite && (p == 'K' || p == 'k')) return true
                }
            }
            val pawnDir = if (byWhite) -1 else 1
            for (df in listOf(-1, 1)) {
                val t = sq + df + pawnDir * 8
                if (t in 0..63 && Math.abs((t % 8) - (sq % 8)) == 1) {
                    val p = squares[t]
                    if (p != null && isWhite(p) == byWhite && (p == 'P' || p == 'p')) return true
                }
            }
            val rayDirs = listOf(
                Pair(1, 0), Pair(-1, 0), Pair(0, 1), Pair(0, -1),
                Pair(1, 1), Pair(1, -1), Pair(-1, 1), Pair(-1, -1)
            )
            for ((df, dr) in rayDirs) {
                var f = sq % 8 + df
                var r = sq / 8 + dr
                while (f in 0..7 && r in 0..7) {
                    val t = f + r * 8
                    val p = squares[t]
                    if (p != null) {
                        val white = isWhite(p)
                        if (white == byWhite) {
                            val up = p.uppercaseChar()
                            val isDiag = df != 0 && dr != 0
                            val isOrtho = df == 0 || dr == 0
                            if (up == 'Q') return true
                            if (isDiag && up == 'B') return true
                            if (isOrtho && up == 'R') return true
                        }
                        break
                    }
                    f += df; r += dr
                }
            }
            return false
        }

        fun generateLegalMoves(): List<Move> {
            return generatePseudoLegal().filter { m ->
                val c = copy()
                c.makeMove(m)
                !c.isInCheckOpposite()
            }
        }

        private fun isInCheckOpposite(): Boolean {
            val king = if (!whiteToMove) 'K' else 'k'
            val kingSq = squares.indexOf(king)
            if (kingSq < 0) return false
            return isSquareAttacked(kingSq, whiteToMove)
        }

        private fun generatePseudoLegal(): List<Move> {
            val moves = mutableListOf<Move>()
            for (sq in 0..63) {
                val p = squares[sq] ?: continue
                if (isWhite(p) != whiteToMove) continue
                when (p.uppercaseChar()) {
                    'P' -> genPawn(sq, p, moves)
                    'N' -> genKnight(sq, moves)
                    'B' -> genSliding(sq, listOf(Pair(1,1),Pair(1,-1),Pair(-1,1),Pair(-1,-1)), moves)
                    'R' -> genSliding(sq, listOf(Pair(0,1),Pair(0,-1),Pair(1,0),Pair(-1,0)), moves)
                    'Q' -> genSliding(sq, listOf(
                        Pair(0,1),Pair(0,-1),Pair(1,0),Pair(-1,0),
                        Pair(1,1),Pair(1,-1),Pair(-1,1),Pair(-1,-1)
                    ), moves)
                    'K' -> genKing(sq, moves)
                }
            }
            return moves
        }

        private fun genPawn(sq: Int, p: Char, moves: MutableList<Move>) {
            val white = isWhite(p)
            val dir = if (white) 1 else -1
            val startRank = if (white) 1 else 6
            val promoRank = if (white) 7 else 0
            val one = sq + dir * 8
            if (one in 0..63 && squares[one] == null) {
                if (one / 8 == promoRank) {
                    for (promo in listOf('Q', 'R', 'B', 'N'))
                        moves.add(Move(sq, one, if (white) promo else promo.lowercaseChar()))
                } else {
                    moves.add(Move(sq, one))
                    if (sq / 8 == startRank) {
                        val two = sq + dir * 16
                        if (two in 0..63 && squares[two] == null) moves.add(Move(sq, two))
                    }
                }
            }
            for (df in listOf(-1, 1)) {
                val t = sq + df + dir * 8
                if (t in 0..63 && Math.abs((t % 8) - (sq % 8)) == 1) {
                    val cap = squares[t]
                    if (cap != null && isWhite(cap) != white) {
                        if (t / 8 == promoRank) {
                            for (promo in listOf('Q', 'R', 'B', 'N'))
                                moves.add(Move(sq, t, if (white) promo else promo.lowercaseChar()))
                        } else moves.add(Move(sq, t))
                    } else if (epSquare == t) moves.add(Move(sq, t, isEp = true))
                }
            }
        }

        private fun genKnight(sq: Int, moves: MutableList<Move>) {
            val deltas = listOf(
                Pair(1, 2), Pair(1, -2), Pair(-1, 2), Pair(-1, -2),
                Pair(2, 1), Pair(2, -1), Pair(-2, 1), Pair(-2, -1)
            )
            for ((df, dr) in deltas) {
                val t = sq + df + dr * 8
                if (t !in 0..63) continue
                if (Math.abs((t % 8) - (sq % 8)) != Math.abs(df)) continue
                val p = squares[t]
                if (p == null || isWhite(p) != whiteToMove) moves.add(Move(sq, t))
            }
        }

        private fun genSliding(sq: Int, dirs: List<Pair<Int, Int>>, moves: MutableList<Move>) {
            for ((df, dr) in dirs) {
                var f = sq % 8 + df
                var r = sq / 8 + dr
                while (f in 0..7 && r in 0..7) {
                    val t = f + r * 8
                    val p = squares[t]
                    if (p == null) moves.add(Move(sq, t))
                    else {
                        if (isWhite(p) != whiteToMove) moves.add(Move(sq, t))
                        break
                    }
                    f += df; r += dr
                }
            }
        }

        private fun genKing(sq: Int, moves: MutableList<Move>) {
            for (dr in -1..1) for (df in -1..1) {
                if (dr == 0 && df == 0) continue
                val t = sq + df + dr * 8
                if (t in 0..63 && Math.abs((t % 8) - (sq % 8)) <= 1) {
                    val p = squares[t]
                    if (p == null || isWhite(p) != whiteToMove) moves.add(Move(sq, t))
                }
            }
            if (whiteToMove) {
                if (castling.contains('K') && squares[5] == null && squares[6] == null)
                    moves.add(Move(4, 6, isCastle = true))
                if (castling.contains('Q') && squares[1] == null && squares[2] == null && squares[3] == null)
                    moves.add(Move(4, 2, isCastle = true))
            } else {
                if (castling.contains('k') && squares[61] == null && squares[62] == null)
                    moves.add(Move(60, 62, isCastle = true))
                if (castling.contains('q') && squares[57] == null && squares[58] == null && squares[59] == null)
                    moves.add(Move(60, 58, isCastle = true))
            }
        }

        fun makeMove(move: Move) {
            val piece = squares[move.from]!!
            squares[move.from] = null
            if (move.isEp) {
                val capSq = if (whiteToMove) move.to - 8 else move.to + 8
                squares[capSq] = null
            }
            if (move.isCastle) {
                when (move.to) {
                    6 -> { squares[5] = 'R'; squares[7] = null }
                    2 -> { squares[3] = 'R'; squares[0] = null }
                    62 -> { squares[61] = 'r'; squares[63] = null }
                    58 -> { squares[59] = 'r'; squares[56] = null }
                }
            }
            squares[move.to] = move.promotion ?: piece
            whiteToMove = !whiteToMove
            if (piece == 'K' || move.from == 4) castling = castling.replace("K", "").replace("Q", "")
            if (piece == 'k' || move.from == 60) castling = castling.replace("k", "").replace("q", "")
            if (move.from == 0 || move.to == 0) castling = castling.replace("Q", "")
            if (move.from == 7 || move.to == 7) castling = castling.replace("K", "")
            if (move.from == 56 || move.to == 56) castling = castling.replace("q", "")
            if (move.from == 63 || move.to == 63) castling = castling.replace("k", "")
            epSquare = null
            if (piece.uppercaseChar() == 'P' && Math.abs(move.to - move.from) == 16)
                epSquare = (move.from + move.to) / 2
        }

        fun copy(): Board = Board(squares.copyOf(), whiteToMove, castling, epSquare)

        fun toFen(): String {
            val sb = StringBuilder()
            for (rank in 7 downTo 0) {
                var empty = 0
                for (file in 0..7) {
                    val p = squares[file + rank * 8]
                    if (p == null) empty++
                    else {
                        if (empty > 0) { sb.append(empty); empty = 0 }
                        sb.append(p)
                    }
                }
                if (empty > 0) sb.append(empty)
                if (rank > 0) sb.append('/')
            }
            sb.append(if (whiteToMove) " w " else " b ")
            sb.append(if (castling.isBlank()) "-" else castling)
            sb.append(' ')
            if (epSquare == null) sb.append('-')
            else {
                val f = epSquare!! % 8
                val r = epSquare!! / 8
                sb.append(('a' + f).toChar()).append((1 + r).toString())
            }
            sb.append(" 0 1")
            return sb.toString()
        }

        companion object {
            fun fromFen(fen: String): Board {
                val parts = fen.trim().split("\\s+".toRegex())
                if (parts.isEmpty()) throw IllegalArgumentException("Empty FEN")
                val boardPart = parts[0]
                val squares = arrayOfNulls<Char>(64)
                var rank = 7
                var file = 0
                for (c in boardPart) {
                    when {
                        c == '/' -> { rank--; file = 0 }
                        c.isDigit() -> file += c.digitToInt()
                        else -> {
                            if (file > 7 || rank < 0) throw IllegalArgumentException("Bad FEN board")
                            squares[file + rank * 8] = c
                            file++
                        }
                    }
                }
                val white = parts.getOrNull(1) != "b"
                val castling = parts.getOrNull(2) ?: "-"
                val ep = parts.getOrNull(3)
                val epSq = if (ep == null || ep == "-") null else {
                    val f = ep[0] - 'a'
                    val r = ep[1] - '1'
                    f + r * 8
                }
                return Board(squares, white, if (castling == "-") "" else castling, epSq)
            }
        }
    }

    data class Move(
        val from: Int,
        val to: Int,
        val promotion: Char? = null,
        val isEp: Boolean = false,
        val isCastle: Boolean = false
    ) {
        fun toUci(): String {
            val f = "${'a' + from % 8}${1 + from / 8}"
            val t = "${'a' + to % 8}${1 + to / 8}"
            val promo = promotion?.lowercaseChar()?.toString() ?: ""
            return f + t + promo
        }

        fun toSanApprox(board: Board): String {
            val piece = board.pieceAt(from) ?: return toUci()
            val p = piece.uppercaseChar()
            if (isCastle) return if (to % 8 > from % 8) "O-O" else "O-O-O"
            if (p == 'P') {
                return if (board.pieceAt(to) != null || isEp)
                    "${'a' + from % 8}x${'a' + to % 8}${1 + to / 8}"
                else "${'a' + to % 8}${1 + to / 8}"
            }
            val capture = if (board.pieceAt(to) != null) "x" else ""
            return "$p$capture${'a' + to % 8}${1 + to / 8}"
        }
    }

    private fun isWhite(p: Char) = p.isUpperCase()
}

package com.chessnow.app

/** Move history with undo/redo and simple PGN support. */
class GameSession(startFen: String = ChessBoardView.START_FEN) {

    data class Ply(val fenBefore: String, val fenAfter: String, val san: String, val uci: String)

    private var startField: String = ChessBoardView.normalizeFen(startFen)
    private val plies = mutableListOf<Ply>()
    private var cursor = 0

    fun startFen(): String = startField
    fun currentFen(): String = if (cursor == 0) startField else plies[cursor - 1].fenAfter
    fun canUndo(): Boolean = cursor > 0
    fun canRedo(): Boolean = cursor < plies.size
    fun moveList(): List<Ply> = plies.take(cursor)
    fun cursor(): Int = cursor
    fun size(): Int = plies.size

    fun reset(fen: String = ChessBoardView.START_FEN) {
        startField = ChessBoardView.normalizeFen(fen)
        plies.clear()
        cursor = 0
    }

    fun load(start: String, loaded: List<Ply>) {
        startField = ChessBoardView.normalizeFen(start)
        plies.clear()
        plies.addAll(loaded)
        cursor = plies.size
    }

    fun applyMove(fenBefore: String, fenAfter: String, san: String, uci: String) {
        while (plies.size > cursor) plies.removeAt(plies.lastIndex)
        plies.add(Ply(fenBefore, fenAfter, san, uci))
        cursor = plies.size
    }

    fun undo(): String? {
        if (!canUndo()) return null
        cursor--
        return currentFen()
    }

    fun redo(): String? {
        if (!canRedo()) return null
        cursor++
        return currentFen()
    }

    fun goToPly(index: Int): String {
        cursor = index.coerceIn(0, plies.size)
        return currentFen()
    }

    fun toPgn(white: String = "White", black: String = "Black"): String {
        val sb = StringBuilder()
        sb.appendLine("[Event \"ChessNow\"]")
        sb.appendLine("[White \"$white\"]")
        sb.appendLine("[Black \"$black\"]")
        sb.appendLine("[Result \"*\"]")
        if (startField != ChessBoardView.START_FEN) {
            sb.appendLine("[FEN \"$startField\"]")
            sb.appendLine("[SetUp \"1\"]")
        }
        sb.appendLine()
        val applied = plies.take(cursor)
        val startWhite = startField.split(" ").getOrNull(1) != "b"
        var n = 1
        var whiteToMove = startWhite
        for (p in applied) {
            if (whiteToMove) {
                sb.append("$n. ${p.san} ")
                whiteToMove = false
            } else {
                sb.append("${p.san} ")
                whiteToMove = true
                n++
            }
        }
        sb.append("*")
        return sb.toString()
    }

    companion object {
        fun parsePgn(pgn: String): Pair<String, List<Ply>> {
            val text = pgn.replace("\r", "")
            val fenMatch = Regex("""\[FEN\s+\"([^\"]+)\"]""").find(text)
            val fen = fenMatch?.groupValues?.get(1) ?: ChessBoardView.START_FEN
            var body = text.replace(Regex("""\{[^}]*}"""), " ")
            body = body.replace(Regex("""\([^)]*\)"""), " ")
            body = body.replace(Regex("""\[[^\]]*\]"""), " ")
            body = body.replace(Regex("""\d+\.\.\."""), " ")
            body = body.replace(Regex("""\d+\."""), " ")
            body = body.replace(Regex("""1-0|0-1|1/2-1/2|\*"""), " ")
            val tokens = body.split(Regex("\\s+")).filter { it.isNotBlank() }
            val board = ChessEngine.Board.fromFen(ChessBoardView.normalizeFen(fen))
            val out = mutableListOf<Ply>()
            for (tok in tokens) {
                val san = tok.replace(Regex("[+#]"), "")
                val legal = board.generateLegalMoves()
                val move = legal.find {
                    it.toSanApprox(board).replace(Regex("[+#]"), "") == san
                } ?: legal.find { it.toUci() == tok.lowercase() } ?: continue
                val before = board.toFen()
                val approx = move.toSanApprox(board)
                val uci = move.toUci()
                board.makeMove(move)
                out.add(Ply(before, board.toFen(), approx, uci))
            }
            return fen to out
        }
    }
}

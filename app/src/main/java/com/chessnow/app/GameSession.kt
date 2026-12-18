package com.chessnow.app

/** Move history with undo/redo, grades and annotated PGN. */
class GameSession(startFen: String = ChessBoardView.START_FEN) {

    data class Ply(
        val fenBefore: String,
        val fenAfter: String,
        val san: String,
        val uci: String,
        var grade: MoveGrade? = null,
        var bestSan: String? = null,
        var lossCp: Int? = null
    )

    private var startField: String = ChessBoardView.normalizeFen(startFen)
    private val plies = mutableListOf<Ply>()
    private var cursor = 0

    fun startFen(): String = startField
    fun currentFen(): String = if (cursor == 0) startField else plies[cursor - 1].fenAfter
    fun canUndo(): Boolean = cursor > 0
    fun canRedo(): Boolean = cursor < plies.size
    fun moveList(): List<Ply> = plies.take(cursor)
    fun allPlies(): List<Ply> = plies.toList()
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
        if (cursor < plies.size) {
            plies.subList(cursor, plies.size).clear()
        }
        plies.add(Ply(fenBefore, fenAfter, san, uci))
        cursor = plies.size
    }

    fun undo(): String? {
        if (cursor <= 0) return null
        cursor--
        return currentFen()
    }

    fun redo(): String? {
        if (cursor >= plies.size) return null
        cursor++
        return currentFen()
    }

    fun setGradeAt(index: Int, grade: MoveGrade, bestSan: String?, lossCp: Int?) {
        if (index in plies.indices) {
            plies[index].grade = grade
            plies[index].bestSan = bestSan
            plies[index].lossCp = lossCp
        }
    }

    fun accuracyPercent(): Int? {
        val graded = plies.mapNotNull { it.grade }
            .filter { it != MoveGrade.BOOK && it != MoveGrade.FORCED }
        if (graded.isEmpty()) return null
        var score = 0
        for (g in graded) {
            score += when (g) {
                MoveGrade.BRILLIANT -> 100
                MoveGrade.GREAT -> 100
                MoveGrade.BEST -> 100
                MoveGrade.EXCELLENT -> 90
                MoveGrade.GOOD -> 75
                MoveGrade.INACCURACY -> 40
                MoveGrade.MISTAKE -> 15
                MoveGrade.BLUNDER, MoveGrade.MISS -> 0
                else -> 50
            }
        }
        return score / graded.size
    }

    fun toPgn(): String {
        val sb = StringBuilder()
        sb.append("[Event \"ChessNow\"]\n[Site \"?\"]\n[Result \"*\"]\n\n")
        moveList().forEachIndexed { i, ply ->
            if (i % 2 == 0) sb.append("${i / 2 + 1}. ")
            sb.append(ply.san)
            ply.grade?.let { g ->
                if (g.short.isNotEmpty()) sb.append(g.short)
            }
            sb.append(' ')
        }
        sb.append('*')
        return sb.toString().trim()
    }

    fun toAnnotatedPgn(): String {
        val sb = StringBuilder()
        sb.append("[Event \"ChessNow Analysis\"]\n")
        sb.append("[Site \"ChessNow\"]\n")
        sb.append("[Result \"*\"]\n")
        accuracyPercent()?.let { sb.append("[Accuracy \"$it\"]\n") }
        sb.append('\n')
        moveList().forEachIndexed { i, ply ->
            if (i % 2 == 0) sb.append("${i / 2 + 1}. ")
            sb.append(ply.san)
            ply.grade?.let { g ->
                if (g.short.isNotEmpty()) sb.append(g.short)
                sb.append(" {${g.label}")
                ply.lossCp?.let { sb.append(" loss ${it}cp") }
                ply.bestSan?.let { if (it != ply.san) sb.append("; best $it") }
                sb.append('}')
            }
            sb.append(' ')
        }
        sb.append('*')
        return sb.toString().trim()
    }

    fun goToPly(index: Int): String {
        cursor = index.coerceIn(0, plies.size)
        return currentFen()
    }

    companion object {
        fun parsePgn(pgn: String): Pair<String, List<Ply>>? {
            return try {
                val cleaned = pgn.replace(Regex("\\{[^}]*\\}"), " ")
                    .replace(Regex("\\([^)]*\\)"), " ")
                    .lines()
                    .filter { !it.trimStart().startsWith("[") }
                    .joinToString(" ")
                val tokens = cleaned.split(Regex("\\s+")).filter { it.isNotBlank() && it != "*" && !it.endsWith(".") }
                var board = ChessEngine.Board.fromFen(ChessBoardView.START_FEN)
                val start = board.toFen()
                val out = mutableListOf<Ply>()
                for (tok in tokens) {
                    val san = tok.replace(Regex("[!?+#]+$"), "")
                    val moves = board.generateLegalMoves()
                    val match = moves.find { m ->
                        val s = m.toSanApprox(board)
                        s == san || s.replace("x", "") == san.replace("x", "")
                    } ?: moves.find { it.toUci().startsWith(san.take(4).lowercase()) }
                    if (match == null) continue
                    val before = board.toFen()
                    val sanOut = match.toSanApprox(board)
                    board.makeMove(match)
                    out.add(Ply(before, board.toFen(), sanOut, match.toUci()))
                }
                start to out
            } catch (_: Exception) {
                null
            }
        }
    }
}

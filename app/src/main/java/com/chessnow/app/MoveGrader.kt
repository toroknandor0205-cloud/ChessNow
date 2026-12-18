package com.chessnow.app

import android.content.Context

/** Grades a played move against engine best at the pre-move position. */
object MoveGrader {

    data class GradeResult(
        val grade: MoveGrade,
        val lossCp: Int,
        val bestSan: String?,
        val bestUci: String?,
        val playedEvalCp: Int?,
        val bestEvalCp: Int?
    )

    fun gradePlayedMove(
        context: Context,
        fenBefore: String,
        playedUci: String,
        playedSan: String
    ): GradeResult {
        val analysis = ChessEngine.analyze(fenBefore, context, 2200)
        val best = analysis.suggestions.firstOrNull()
        val bestUci = best?.uci
        val bestSan = best?.san

        // Prefer Stockfish multipv scores when available
        val sf = try {
            StockfishEngine.analyze(context, fenBefore, 2200, 500, 5)
        } catch (_: Exception) {
            null
        }

        val bestCp = sf?.evalCp ?: estimateCp(analysis)
        val playedLine = sf?.multipv?.find {
            it.uci.take(4) == playedUci.take(4)
        }
        val playedCp = playedLine?.scoreCp ?: run {
            // Fallback: analyze position after move, flip sign
            val after = try {
                val b = ChessEngine.Board.fromFen(fenBefore)
                val m = b.generateLegalMoves().find { it.toUci().startsWith(playedUci.take(4)) }
                if (m != null) {
                    b.makeMove(m)
                    val r = ChessEngine.analyze(b.toFen(), context, 2200)
                    val cp = estimateCp(r)
                    // After move side to move flipped → negate for previous side POV
                    cp?.let { -it }
                } else null
            } catch (_: Exception) {
                null
            }
            after
        }

        val loss = when {
            bestCp != null && playedCp != null -> (bestCp - playedCp).coerceAtLeast(0)
            bestUci != null && bestUci.take(4) == playedUci.take(4) -> 0
            else -> 80
        }

        val legalCount = try {
            ChessEngine.Board.fromFen(fenBefore).generateLegalMoves().size
        } catch (_: Exception) {
            20
        }
        val isOnly = legalCount == 1
        val isBook = OpeningBook.isBookMove(fenBefore, playedUci)
        val missedMate = sf?.mateIn != null && sf.mateIn!! > 0 &&
            (playedLine?.mateIn == null || (playedLine.mateIn ?: 0) <= 0)
        val foundMate = playedLine?.mateIn != null && playedLine.mateIn!! > 0

        val grade = MoveGrade.classify(
            lossCp = loss,
            isBook = isBook,
            isOnlyMove = isOnly,
            missedMate = missedMate,
            foundMate = foundMate,
            wasSacrifice = looksLikeSacrifice(fenBefore, playedUci),
            prevAdvantageCp = bestCp ?: 0
        )

        return GradeResult(grade, loss, bestSan, bestUci, playedCp, bestCp)
    }

    private fun estimateCp(r: ChessEngine.AnalysisResult): Int? {
        val mate = Regex("""Mate in (\\d+)""").find(r.evalText)?.groupValues?.get(1)?.toIntOrNull()
        if (mate != null) return 10000 - mate * 10
        val m = Regex("""([+-]?\\d+\\.\\d+)""").find(r.evalText)?.groupValues?.get(1)?.toDoubleOrNull()
        return m?.let { (it * 100).toInt() }
    }

    private fun looksLikeSacrifice(fen: String, uci: String): Boolean {
        return try {
            val b = ChessEngine.Board.fromFen(fen)
            if (uci.length < 4) return false
            val from = (uci[0] - 'a') + (uci[1] - '1') * 8
            val to = (uci[2] - 'a') + (uci[3] - '1') * 8
            val mover = b.pieceAt(from) ?: return false
            val cap = b.pieceAt(to) ?: return false
            val mv = material(mover)
            val cv = material(cap)
            mv > cv + 50
        } catch (_: Exception) {
            false
        }
    }

    private fun material(p: Char): Int = when (p.uppercaseChar()) {
        'P' -> 100; 'N', 'B' -> 320; 'R' -> 500; 'Q' -> 900; else -> 0
    }
}

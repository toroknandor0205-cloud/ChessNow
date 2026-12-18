package com.chessnow.app

object OpeningBook {

    private val byMoves = linkedMapOf(
        "e2e4" to "King's Pawn",
        "e2e4 e7e5" to "Open Game",
        "e2e4 e7e5 g1f3" to "King's Knight",
        "e2e4 e7e5 g1f3 b8c6" to "Italian / Spanish setup",
        "e2e4 e7e5 g1f3 b8c6 f1b5" to "Ruy Lopez",
        "e2e4 e7e5 g1f3 b8c6 f1c4" to "Italian Game",
        "e2e4 e7e5 g1f3 b8c6 f1c4 g8f6" to "Two Knights Defense",
        "e2e4 e7e5 g1f3 b8c6 d2d4" to "Scotch Game",
        "e2e4 e7e5 f2f4" to "King's Gambit",
        "e2e4 c7c5" to "Sicilian Defense",
        "e2e4 c7c5 g1f3" to "Sicilian (Open)",
        "e2e4 c7c5 g1f3 d7d6" to "Sicilian Najdorf/Classical",
        "e2e4 c7c5 g1f3 b8c6" to "Sicilian Open (Nc6)",
        "e2e4 c7c5 g1f3 e7e6" to "Sicilian Kan/Taimanov",
        "e2e4 e7e6" to "French Defense",
        "e2e4 e7e6 d2d4 d7d5" to "French Defense",
        "e2e4 c7c6" to "Caro-Kann Defense",
        "e2e4 c7c6 d2d4 d7d5" to "Caro-Kann Defense",
        "e2e4 d7d5" to "Scandinavian Defense",
        "e2e4 g8f6" to "Alekhine Defense",
        "e2e4 b8c6" to "Nimzowitsch Defense",
        "d2d4" to "Queen's Pawn",
        "d2d4 d7d5" to "Closed Game",
        "d2d4 d7d5 c2c4" to "Queen's Gambit",
        "d2d4 d7d5 c2c4 e7e6" to "Queen's Gambit Declined",
        "d2d4 d7d5 c2c4 c7c6" to "Slav Defense",
        "d2d4 d7d5 c2c4 d5c4" to "Queen's Gambit Accepted",
        "d2d4 g8f6" to "Indian Defense",
        "d2d4 g8f6 c2c4 g7g6" to "King's Indian Defense",
        "d2d4 g8f6 c2c4 e7e6" to "Nimzo/Queen's Indian",
        "d2d4 g8f6 c2c4 e7e6 b1c3 f8b4" to "Nimzo-Indian Defense",
        "d2d4 g8f6 c2c4 c7c5" to "Benoni / Benko",
        "d2d4 f7f5" to "Dutch Defense",
        "d2d4 d7d5 b1c3" to "Jobava / Veresov",
        "c2c4" to "English Opening",
        "c2c4 e7e5" to "English (Reversed Sicilian)",
        "g1f3" to "Reti / Zukertort",
        "g1f3 d7d5" to "Reti",
        "b2b3" to "Larsen's Opening",
        "f2f4" to "Bird's Opening"
    )

    val trainerLines: List<Pair<String, List<String>>> = listOf(
        "Italian Game" to listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1c4"),
        "Ruy Lopez" to listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1b5"),
        "Sicilian Open" to listOf("e2e4", "c7c5", "g1f3", "d7d6", "d2d4"),
        "Queen's Gambit" to listOf("d2d4", "d7d5", "c2c4"),
        "French Advance setup" to listOf("e2e4", "e7e6", "d2d4", "d7d5", "e4e5"),
        "King's Indian" to listOf("d2d4", "g8f6", "c2c4", "g7g6", "b1c3", "f8g7")
    )

    fun nameFor(uciMoves: List<String>): String {
        if (uciMoves.isEmpty()) return "Starting Position"
        for (len in uciMoves.size downTo 1) {
            val key = uciMoves.take(len).joinToString(" ")
            byMoves[key]?.let { return it }
        }
        return "Custom position"
    }

    fun nameForSession(session: GameSession): String {
        val uci = session.moveList().map { it.uci }
        return nameFor(uci)
    }

    /** True if this UCI continues a known book line from the empty or partial key matching fen's path is hard; use ply count heuristic via keys. */
    fun isBookMove(fenBefore: String, playedUci: String): Boolean {
        val u = playedUci.take(4).lowercase()
        // Any single first-move or second-move key that ends with this uci counts as book
        return byMoves.keys.any { key ->
            val parts = key.split(" ")
            parts.last() == u && parts.size <= 6
        }
    }
}

package com.chessnow.app

data class Puzzle(
    val id: String,
    val fen: String,
    val solutionUci: List<String>,
    val themes: String,
    val rating: Int
)

object PuzzleBank {
    val all: List<Puzzle> = listOf(
        Puzzle("1", "r1bqkb1r/pppp1ppp/2n2n2/4p3/2B1P3/5N2/PPPP1PPP/RNBQK2R w KQkq - 4 4", listOf("f3e5"), "fork · opening", 900),
        Puzzle("2", "r1bqk2r/pppp1ppp/2n2n2/2b1p3/2B1P3/5N2/PPPP1PPP/RNBQK2R w KQkq - 4 4", listOf("c4f7"), "scholar · check", 800),
        Puzzle("3", "rnbqkb1r/pppp1ppp/5n2/4p3/4P3/5N2/PPPP1PPP/RNBQKB1R w KQkq - 2 3", listOf("f3e5"), "center · capture", 700),
        Puzzle("4", "2r3k1/pp3ppp/2n5/3p4/3P4/2P2N2/PP3PPP/2R3K1 w - - 0 1", listOf("c1c6"), "exchange · rook", 1100),
        Puzzle("5", "r2qk2r/ppp2ppp/2n1bn2/2bpp3/2B1P3/2NP1N2/PPP2PPP/R1BQK2R w KQkq - 0 7", listOf("c4e6"), "bishop · trade", 1000),
        Puzzle("6", "6k1/5ppp/8/8/8/8/5PPP/4R1K1 w - - 0 1", listOf("e1e8"), "back rank", 600),
        Puzzle("7", "r1bqkbnr/pppp1ppp/2n5/4p3/2B1P3/5Q2/PPPP1PPP/RNB1K1NR b KQkq - 3 3", listOf("c6d4"), "trap · queen", 1200),
        Puzzle("8", "rnb1kbnr/pppp1ppp/8/4p3/5P2/8/PPPPP1PP/RNBQKBNR w KQkq - 0 2", listOf("f4e5"), "king gambit", 750),
        Puzzle("9", "6k1/ppp2ppp/8/3p4/3P4/2P5/PP3PPP/4R1K1 w - - 0 1", listOf("e1e8"), "back rank mate", 650),
        Puzzle("10", "r1bq1rk1/ppp2ppp/2n2n2/2bpp3/2B1P3/2NP1N2/PPP2PPP/R1BQ1RK1 w - - 0 8", listOf("c4d5"), "center break", 1300)
    )

    fun daily(): Puzzle {
        val day = (System.currentTimeMillis() / 86_400_000L).toInt()
        return all[day.mod(all.size)]
    }
}

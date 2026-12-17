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
        Puzzle("p1", "r1bqkb1r/pppp1ppp/2n2n2/4p2Q/2B1P3/8/PPPP1PPP/RNB1K1NR w KQkq - 4 4", listOf("h5f7"), "mateIn1", 800),
        Puzzle("p2", "rnbqkbnr/pppp1ppp/8/4p3/6P1/5P2/PPPPP2P/RNBQKBNR b KQkq - 0 2", listOf("d8h4"), "mateIn1", 600),
        Puzzle("p3", "6k1/5ppp/8/8/8/8/5PPP/4R1K1 w - - 0 1", listOf("e1e8"), "mateIn1", 700),
        Puzzle("p4", "2r3k1/5ppp/8/8/8/8/5PPP/2R3K1 w - - 0 1", listOf("c1c8"), "mateIn1", 750),
        Puzzle("p5", "5k2/5ppp/8/8/8/5Q2/5PPP/5K2 w - - 0 1", listOf("f3f7"), "mateIn1", 650),
        Puzzle("p6", "6k1/3R1ppp/8/8/8/8/5PPP/6K1 w - - 0 1", listOf("d7d8"), "mateIn1", 680),
        Puzzle("p7", "3q1qk1/5ppp/8/8/8/8/5PPP/3Q2K1 w - - 0 1", listOf("d1d8"), "mateIn1", 720),
        Puzzle("p8", "6k1/5p1p/6p1/8/8/5Q2/5PPP/6K1 w - - 0 1", listOf("f3f7"), "mateIn1", 640),
        Puzzle("p9", "4k3/8/8/8/8/8/4R3/4K3 w - - 0 1", listOf("e2e8"), "mateIn1", 500),
        Puzzle("p10", "3r2k1/5ppp/8/8/8/8/5PPP/3R2K1 w - - 0 1", listOf("d1d8"), "mateIn1", 710),
        Puzzle("p11", "5k2/8/5K2/8/8/8/8/7R w - - 0 1", listOf("h1h8"), "mateIn1", 550),
        Puzzle("p12", "6k1/6pp/8/8/8/8/6PP/R5K1 w - - 0 1", listOf("a1a8"), "mateIn1", 600),
        Puzzle("p13", "2k5/2p2ppp/8/8/8/8/2Q2PPP/6K1 w - - 0 1", listOf("c2c7"), "mateIn1", 700),
        Puzzle("p14", "5rk1/5ppp/8/8/8/8/1Q3PPP/6K1 w - - 0 1", listOf("b2f6"), "mateThreat", 950),
        Puzzle("p15", "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1", listOf("e7e5"), "opening", 400)
    )

    fun daily(): Puzzle {
        val day = ((System.currentTimeMillis() / 86_400_000L) % all.size).toInt()
        return all[day]
    }
}

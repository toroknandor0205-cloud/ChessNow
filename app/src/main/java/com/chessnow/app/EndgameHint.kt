package com.chessnow.app

object EndgameHint {
    fun hint(fen: String): String? {
        val board = fen.split(" ").firstOrNull() ?: return null
        var pieces = 0
        var whiteK = false
        var blackK = false
        val counts = mutableMapOf<Char, Int>()
        for (c in board) {
            if (c.isLetter()) {
                pieces++
                counts[c] = (counts[c] ?: 0) + 1
                if (c == 'K') whiteK = true
                if (c == 'k') blackK = true
            }
        }
        if (!whiteK || !blackK) return null
        if (pieces > 7) return null
        val keys = counts.keys.map { it.uppercaseChar() }.toSet()
        return when {
            pieces == 2 -> "Dead position · draw"
            pieces == 3 && ('Q' in keys || 'R' in keys) -> "Endgame · K+Q/R vs K · mate technique"
            pieces == 3 && ('B' in keys || 'N' in keys) -> "Insufficient material · draw (K+minor vs K)"
            pieces == 4 && counts.filter { it.key.uppercaseChar() == 'B' }.size == 2 -> "Opposite bishops? · often drawish"
            pieces <= 5 -> "Endgame · ≤5 pieces · play for technique"
            else -> "Endgame · $pieces pieces"
        }
    }
}

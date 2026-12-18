package com.chessnow.app

enum class MoveGrade(
    val label: String,
    val short: String,
    val colorHex: Long
) {
    BRILLIANT("Brilliant", "!!", 0xFF26C6DA),
    GREAT("Great", "!", 0xFF00C853),
    BEST("Best", "★", 0xFF00BB7F),
    EXCELLENT("Excellent", "!", 0xFF3DDC97),
    GOOD("Good", "", 0xFF5784D6),
    BOOK("Book", "", 0xFF8B7355),
    INACCURACY("Inaccuracy", "?!", 0xFFE8A838),
    MISTAKE("Mistake", "?", 0xFFE67E22),
    BLUNDER("Blunder", "??", 0xFFE61B20),
    MISS("Miss", "‽", 0xFFC62828),
    FORCED("Forced", "", 0xFF72767A);

    companion object {
        /**
         * Chess.com-style classification from centipawn loss vs best,
         * optional mate/only-move hints, and opening book flag.
         */
        fun classify(
            lossCp: Int,
            isBook: Boolean = false,
            isOnlyMove: Boolean = false,
            missedMate: Boolean = false,
            foundMate: Boolean = false,
            wasSacrifice: Boolean = false,
            prevAdvantageCp: Int = 0
        ): MoveGrade {
            if (isBook) return BOOK
            if (isOnlyMove && lossCp <= 15) return FORCED
            if (missedMate) return MISS
            if (foundMate && lossCp <= 5) return if (wasSacrifice) BRILLIANT else BEST
            // Brilliant: near-best sacrifice or only path that flips large disadvantage
            if (wasSacrifice && lossCp <= 20 && prevAdvantageCp < -150) return BRILLIANT
            if (lossCp <= 5) return BEST
            if (lossCp <= 15) return GREAT
            if (lossCp <= 30) return EXCELLENT
            if (lossCp <= 60) return GOOD
            if (lossCp <= 120) return INACCURACY
            if (lossCp <= 250) return MISTAKE
            return BLUNDER
        }

        /** Backward-compatible helper. */
        fun fromLossCp(lossCp: Int, isOnlyMove: Boolean = false): MoveGrade {
            return classify(lossCp = lossCp, isOnlyMove = isOnlyMove)
        }
    }
}

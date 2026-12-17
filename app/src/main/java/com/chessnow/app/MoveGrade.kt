package com.chessnow.app

enum class MoveGrade(val label: String, val short: String, val colorHex: Long) {
    BEST("Best", "!!", 0xFF00BB7F),
    EXCELLENT("Excellent", "!", 0xFF3DDC97),
    GOOD("Good", "", 0xFF5784D6),
    INACCURACY("Inaccuracy", "?!", 0xFFE8A838),
    MISTAKE("Mistake", "?", 0xFFE67E22),
    BLUNDER("Blunder", "??", 0xFFE61B20),
    BOOK("Book", "", 0xFF72767A),
    FORCED("Forced", "", 0xFF72767A);

    companion object {
        fun fromLossCp(lossCp: Int, isOnlyMove: Boolean = false): MoveGrade {
            if (isOnlyMove) return FORCED
            return when {
                lossCp <= 10 -> BEST
                lossCp <= 25 -> EXCELLENT
                lossCp <= 50 -> GOOD
                lossCp <= 100 -> INACCURACY
                lossCp <= 200 -> MISTAKE
                else -> BLUNDER
            }
        }
    }
}

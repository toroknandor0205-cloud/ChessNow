package com.chessnow.app

import android.content.Context

object AppPrefs {
    private const val NAME = "chessnow_prefs"

    enum class DepthMode(val label: String, val moveTimeMs: Int, val multipv: Int) {
        FAST("Fast", 250, 3),
        NORMAL("Normal", 500, 5),
        DEEP("Deep", 2000, 5)
    }

    enum class ClockPreset(val label: String, val initialMs: Long, val incrementMs: Long) {
        NONE("Off", 0L, 0L),
        BULLET_1("1+0", 60_000L, 0L),
        BLITZ_3("3+2", 180_000L, 2_000L),
        BLITZ_5("5+0", 300_000L, 0L),
        RAPID_10("10+0", 600_000L, 0L)
    }

    /** Board colors inspired by Chess.com / Lichess themes. */
    enum class BoardTheme(val label: String, val light: String, val dark: String) {
        CLASSIC("Classic", "#E8EDD7", "#769656"),
        GREEN("Green", "#FFFFDD", "#86A666"),
        BROWN("Brown", "#F0D9B5", "#B58863"),
        BLUE("Blue", "#EAE9D2", "#4B7399"),
        ICY("Icy Sea", "#C5D6E0", "#6F8FA0"),
        TOURNAMENT("Tournament", "#EFEFEF", "#C3C3C3"),
        PURPLE("Purple", "#E0D4E8", "#8476A7"),
        WOOD("Wood", "#E8C992", "#B58863"),
        DARK("Dark", "#4A4A4A", "#2D2D2D"),
        NEON("Neon", "#1A1A2E", "#16213E")
    }

    /** Tone profiles approximating Chess.com move SFX families. */
    enum class SoundPack(val label: String) {
        DEFAULT("Default"),
        CLASSIC("Classic"),
        WOOD("Wood"),
        METAL("Metal"),
        SILENT("Silent")
    }

    private fun sp(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun depthMode(ctx: Context): DepthMode {
        val v = sp(ctx).getString("depth_mode", DepthMode.NORMAL.name) ?: DepthMode.NORMAL.name
        return runCatching { DepthMode.valueOf(v) }.getOrDefault(DepthMode.NORMAL)
    }

    fun setDepthMode(ctx: Context, mode: DepthMode) {
        sp(ctx).edit().putString("depth_mode", mode.name).apply()
    }

    fun lightTheme(ctx: Context): Boolean = sp(ctx).getBoolean("light_theme", false)
    fun setLightTheme(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("light_theme", on).apply()
    }

    fun puzzleStreak(ctx: Context): Int = sp(ctx).getInt("puzzle_streak", 0)
    fun setPuzzleStreak(ctx: Context, n: Int) {
        sp(ctx).edit().putInt("puzzle_streak", n.coerceAtLeast(0)).apply()
    }

    fun puzzleBestStreak(ctx: Context): Int = sp(ctx).getInt("puzzle_best_streak", 0)
    fun setPuzzleBestStreak(ctx: Context, n: Int) {
        val cur = puzzleBestStreak(ctx)
        if (n > cur) sp(ctx).edit().putInt("puzzle_best_streak", n).apply()
    }

    fun lastDailyPuzzleDay(ctx: Context): String =
        sp(ctx).getString("daily_puzzle_day", "") ?: ""

    fun setLastDailyPuzzleDay(ctx: Context, day: String) {
        sp(ctx).edit().putString("daily_puzzle_day", day).apply()
    }

    fun dailyPuzzleSolved(ctx: Context): Boolean =
        sp(ctx).getBoolean("daily_puzzle_solved", false)

    fun setDailyPuzzleSolved(ctx: Context, solved: Boolean) {
        sp(ctx).edit().putBoolean("daily_puzzle_solved", solved).apply()
    }

    fun puzzleFilterMin(ctx: Context): Int = sp(ctx).getInt("puzzle_min", 600)
    fun puzzleFilterMax(ctx: Context): Int = sp(ctx).getInt("puzzle_max", 2200)
    fun setPuzzleFilter(ctx: Context, min: Int, max: Int) {
        sp(ctx).edit().putInt("puzzle_min", min).putInt("puzzle_max", max).apply()
    }

    fun soundEnabled(ctx: Context): Boolean = sp(ctx).getBoolean("sound_on", true)
    fun setSoundEnabled(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("sound_on", on).apply()
    }

    fun soundPack(ctx: Context): SoundPack {
        val v = sp(ctx).getString("sound_pack", SoundPack.DEFAULT.name) ?: SoundPack.DEFAULT.name
        return runCatching { SoundPack.valueOf(v) }.getOrDefault(SoundPack.DEFAULT)
    }

    fun setSoundPack(ctx: Context, pack: SoundPack) {
        sp(ctx).edit().putString("sound_pack", pack.name).apply()
    }

    fun hapticEnabled(ctx: Context): Boolean = sp(ctx).getBoolean("haptic_on", true)
    fun setHapticEnabled(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("haptic_on", on).apply()
    }

    fun clockPreset(ctx: Context): ClockPreset {
        val v = sp(ctx).getString("clock_preset", ClockPreset.BLITZ_5.name) ?: ClockPreset.BLITZ_5.name
        return runCatching { ClockPreset.valueOf(v) }.getOrDefault(ClockPreset.BLITZ_5)
    }

    fun setClockPreset(ctx: Context, p: ClockPreset) {
        sp(ctx).edit().putString("clock_preset", p.name).apply()
    }

    fun boardTheme(ctx: Context): BoardTheme {
        val v = sp(ctx).getString("board_theme", BoardTheme.CLASSIC.name) ?: BoardTheme.CLASSIC.name
        return runCatching { BoardTheme.valueOf(v) }.getOrDefault(BoardTheme.CLASSIC)
    }

    fun setBoardTheme(ctx: Context, t: BoardTheme) {
        sp(ctx).edit().putString("board_theme", t.name).apply()
    }

    fun passAndPlay(ctx: Context): Boolean = sp(ctx).getBoolean("pass_and_play", false)
    fun setPassAndPlay(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("pass_and_play", on).apply()
    }

    fun autoFlip(ctx: Context): Boolean = sp(ctx).getBoolean("auto_flip", true)
    fun setAutoFlip(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("auto_flip", on).apply()
    }

    fun showCoordinates(ctx: Context): Boolean = sp(ctx).getBoolean("show_coords", true)
    fun setShowCoordinates(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("show_coords", on).apply()
    }
}

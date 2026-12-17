package com.chessnow.app

import android.content.Context

object AppPrefs {
    private const val NAME = "chessnow_prefs"

    enum class DepthMode(val label: String, val moveTimeMs: Int, val multipv: Int) {
        FAST("Fast", 250, 3),
        NORMAL("Normal", 500, 5),
        DEEP("Deep", 2000, 5)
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

    fun puzzleFilterMin(ctx: Context): Int = sp(ctx).getInt("puzzle_min", 600)
    fun puzzleFilterMax(ctx: Context): Int = sp(ctx).getInt("puzzle_max", 2200)
    fun setPuzzleFilter(ctx: Context, min: Int, max: Int) {
        sp(ctx).edit().putInt("puzzle_min", min).putInt("puzzle_max", max).apply()
    }
}

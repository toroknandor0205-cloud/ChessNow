package com.chessnow.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class SavedGame(
    val id: Long,
    val title: String,
    val pgn: String,
    val result: String,
    val timestamp: Long
)

object GameHistory {
    private const val KEY = "saved_games_json"
    private const val MAX = 50

    private fun sp(ctx: Context) =
        ctx.getSharedPreferences("chessnow_prefs", Context.MODE_PRIVATE)

    fun list(ctx: Context): List<SavedGame> {
        val raw = sp(ctx).getString(KEY, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        SavedGame(
                            id = o.getLong("id"),
                            title = o.getString("title"),
                            pgn = o.getString("pgn"),
                            result = o.optString("result", "*"),
                            timestamp = o.getLong("ts")
                        )
                    )
                }
            }.sortedByDescending { it.timestamp }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun save(ctx: Context, title: String, pgn: String, result: String = "*") {
        val games = list(ctx).toMutableList()
        games.add(
            0,
            SavedGame(
                id = System.currentTimeMillis(),
                title = title.ifBlank { "Game" },
                pgn = pgn,
                result = result,
                timestamp = System.currentTimeMillis()
            )
        )
        while (games.size > MAX) games.removeAt(games.lastIndex)
        persist(ctx, games)
    }

    fun delete(ctx: Context, id: Long) {
        persist(ctx, list(ctx).filter { it.id != id })
    }

    private fun persist(ctx: Context, games: List<SavedGame>) {
        val arr = JSONArray()
        games.forEach { g ->
            arr.put(
                JSONObject()
                    .put("id", g.id)
                    .put("title", g.title)
                    .put("pgn", g.pgn)
                    .put("result", g.result)
                    .put("ts", g.timestamp)
            )
        }
        sp(ctx).edit().putString(KEY, arr.toString()).apply()
    }
}

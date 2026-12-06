package com.xtreamtv.home

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Histórico do perfil atual para a fileira "Continuar assistindo" (SharedPreferences). */
class WatchHistory(ctx: Context) {
    private val sp = ctx.getSharedPreferences(
        "watch_history_" + (ProfileStore(ctx).currentId ?: "default"), Context.MODE_PRIVATE
    )

    /** Chame ao sair do player: [positionMs]/[durationMs] da reprodução. */
    fun save(tab: Int, item: HomeItem, url: String, positionMs: Long, durationMs: Long) {
        if (durationMs <= 0) return
        val pct = (positionMs * 100 / durationMs).toInt()
        val list = load(tab).filter { it.getString("id") != item.id }.toMutableList()
        if (pct in 2..95) {                       // terminou ou mal começou: não entra
            list.add(0, JSONObject().apply {
                put("id", item.id); put("title", item.title); put("sub", item.subtitle)
                put("img", item.imageUrl ?: ""); put("series", item.isSeries)
                put("url", url); put("pct", pct); put("pos", positionMs)
            })
        }
        sp.edit().putString("tab$tab", JSONArray(list.take(20)).toString()).apply()
    }

    private fun load(tab: Int): List<JSONObject> {
        val arr = JSONArray(sp.getString("tab$tab", "[]"))
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    fun row(tab: Int): HomeRow? {
        val items = load(tab).map {
            HomeItem(
                id = it.getString("id"), title = it.getString("title"),
                subtitle = it.getString("sub"), imageUrl = it.getString("img").ifBlank { null },
                progress = it.getInt("pct"), isSeries = it.getBoolean("series"),
                payload = ResumeRef(StreamRef(it.getString("url")), it.getLong("pos"))
            )
        }
        return if (items.isEmpty()) null else HomeRow("Continuar", "assistindo", RowStyle.CARD, items)
    }
}

data class ResumeRef(val stream: StreamRef, val positionMs: Long)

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

    /** Guarda o que foi aberto por último no player (vale também para Ao Vivo, que não tem duração). */
    fun saveLast(tab: Int, item: HomeItem, url: String) {
        sp.edit().putString("last", JSONObject().apply {
            put("tab", tab); put("title", item.title); put("sub", item.subtitle)
            put("img", item.imageUrl ?: ""); put("series", item.isSeries); put("url", url)
        }.toString()).apply()
    }

    /** Último item reproduzido neste perfil, com a posição salva (se houver); null se nunca assistiu. */
    fun last(): LastPlay? {
        val o = runCatching { JSONObject(sp.getString("last", null) ?: return null) }.getOrNull() ?: return null
        val url = o.optString("url")
        if (url.isBlank()) return null
        val tab = o.optInt("tab")
        val pos = load(tab).firstOrNull { it.getString("id") == url }?.optLong("pos", 0L) ?: 0L
        return LastPlay(
            tab, HomeItem(id = url, title = o.optString("title"), subtitle = o.optString("sub"),
                imageUrl = o.optString("img").ifBlank { null }, isSeries = o.optBoolean("series")),
            url, pos
        )
    }

    /** Progresso salvo de um item (porcentagem e posição em ms), ou null se não há. */
    fun progress(tab: Int, url: String): Pair<Int, Long>? =
        load(tab).firstOrNull { it.getString("id") == url }?.let { it.optInt("pct") to it.optLong("pos", 0L) }

    /** O item mais recente do histórico entre [urls] (ex.: episódios de uma série). */
    fun latestAmong(tab: Int, urls: Set<String>): String? =
        load(tab).firstOrNull { it.getString("id") in urls }?.getString("id")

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
                payload = ResumeRef(StreamRef(it.getString("url")), it.getLong("pos"), tab)
            )
        }
        return if (items.isEmpty()) null else HomeRow("Continuar", "assistindo", RowStyle.CARD, items)
    }
}

data class ResumeRef(val stream: StreamRef, val positionMs: Long, val tab: Int = -1)

data class LastPlay(val tab: Int, val item: HomeItem, val url: String, val positionMs: Long)

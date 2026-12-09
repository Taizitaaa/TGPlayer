package com.xtreamtv.home

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Cópia pequena da tela inicial (as primeiras fileiras e o destaque) guardada em disco.
 * Ao abrir o app ela aparece na hora, enquanto o catálogo inteiro (milhares de itens) é lido e
 * interpretado em segundo plano. Só para listas Xtream; é descartada se a lista ou o perfil mudam.
 */
object HomeSnapshot {
    private const val PER_ROW = 24

    class Data(val rows: List<HomeRow>, val hero: List<HomeItem>)

    private fun file(ctx: Context, cfg: SourceConfig, profile: String?) =
        File(ctx.filesDir, "home_snap_" + cfg.stableKey() + "_" + (profile ?: "x") + ".json")

    fun save(ctx: Context, cfg: SourceConfig, profile: String?, rows: List<HomeRow>, hero: List<HomeItem>) {
        if (cfg.type != SourceType.XTREAM) return
        runCatching {
            val o = JSONObject()
            o.put("rows", JSONArray().also { a ->
                rows.forEach { r ->
                    a.put(JSONObject().put("t", r.title).put("h", r.highlight).put("c", r.style == RowStyle.CARD)
                        .put("i", JSONArray().also { ia -> r.items.take(PER_ROW).forEach { item(it)?.let(ia::put) } }))
                }
            })
            o.put("hero", JSONArray().also { a -> hero.forEach { item(it)?.let(a::put) } })
            val f = file(ctx, cfg, profile)
            val tmp = File(f.path + ".tmp")
            tmp.writeText(o.toString())
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    fun load(ctx: Context, cfg: SourceConfig, profile: String?): Data? = runCatching {
        val f = file(ctx, cfg, profile)
        if (!f.isFile) return null
        val o = JSONObject(f.readText())
        val rows = o.getJSONArray("rows").let { a ->
            (0 until a.length()).map { k ->
                val r = a.getJSONObject(k)
                val ia = r.getJSONArray("i")
                HomeRow(r.getString("t"), r.optString("h"), if (r.optBoolean("c")) RowStyle.CARD else RowStyle.POSTER,
                    (0 until ia.length()).mapNotNull { parse(ia.getJSONObject(it)) })
            }.filter { it.items.isNotEmpty() }
        }
        val ha = o.getJSONArray("hero")
        val hero = (0 until ha.length()).mapNotNull { parse(ha.getJSONObject(it)) }
        if (hero.isEmpty()) null else Data(rows, hero)
    }.getOrNull()

    // ---- banners do destaque: guardados à parte, para o destaque aparecer na hora ao abrir (sem esperar a rede) ----
    private fun bdFile(ctx: Context, cfg: SourceConfig, profile: String?) =
        File(ctx.filesDir, "home_bd_" + cfg.stableKey() + "_" + (profile ?: "x") + ".json")

    fun saveBackdrops(ctx: Context, cfg: SourceConfig, profile: String?, map: Map<String, String>) {
        if (cfg.type != SourceType.XTREAM) return
        runCatching {
            val o = JSONObject()
            map.forEach { (k, v) -> o.put(k, v) }
            val f = bdFile(ctx, cfg, profile)
            val tmp = File(f.path + ".tmp")
            tmp.writeText(o.toString())
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    fun loadBackdrops(ctx: Context, cfg: SourceConfig, profile: String?): Map<String, String> = runCatching {
        val f = bdFile(ctx, cfg, profile)
        if (!f.isFile) return emptyMap()
        val o = JSONObject(f.readText())
        val out = LinkedHashMap<String, String>()
        o.keys().forEach { k -> o.optString(k).takeIf { it.isNotBlank() }?.let { out[k] = it } }
        out
    }.getOrDefault(emptyMap())

    private fun item(it: HomeItem): JSONObject? {
        val o = JSONObject().put("id", it.id).put("n", it.title).put("s", it.subtitle)
            .put("m", it.imageUrl ?: "").put("d", it.description).put("v", it.isSeries).put("a", it.added)
        when (val p = it.payload) {
            is StreamRef -> o.put("u", p.url).put("e", p.epgId)
            is SeriesRef -> o.put("q", p.seriesId)
            else -> return null
        }
        return o
    }

    private fun parse(o: JSONObject): HomeItem? {
        val payload: Any = when {
            o.has("u") -> StreamRef(o.getString("u"), o.optString("e"))
            o.has("q") -> SeriesRef(o.getString("q"))
            else -> return null
        }
        return HomeItem(
            id = o.getString("id"), title = o.getString("n"), subtitle = o.optString("s"),
            imageUrl = o.optString("m").ifBlank { null }, description = o.optString("d"),
            isSeries = o.optBoolean("v"), added = o.optLong("a"), payload = payload
        )
    }
}

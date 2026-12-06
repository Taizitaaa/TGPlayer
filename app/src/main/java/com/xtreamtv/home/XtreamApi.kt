package com.xtreamtv.home

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Cliente mínimo do player_api.php (Xtream Codes) para Ao Vivo, Filmes e Séries.
 * [server] sem barra final, ex.: http://servidor.com:8080
 */
class XtreamApi(
    private val server: String,
    private val user: String,
    private val pass: String,
    private val http: OkHttpClient = OkHttpClient(),
    private val hls: Boolean = true
) {
    private fun url(action: String, extra: String = "") =
        "${server.trimEnd('/')}/player_api.php?username=$user&password=$pass&action=$action$extra"

    /** User-Agent que funcionou com o servidor (vazio = o padrão do cliente HTTP). */
    var workingUa: String? = null
        private set

    /**
     * Baixa o texto da URL. Alguns painéis (ou proxies tipo Cloudflare) devolvem uma página HTML
     * quando não gostam do User-Agent; nesse caso tentamos outros antes de desistir.
     */
    private suspend fun fetch(u: String): String = withContext(Dispatchers.IO) {
        val candidates = (listOfNotNull(workingUa) + UA_FALLBACKS).distinct()
        var last = ""
        for (ua in candidates) {
            val req = Request.Builder().url(u).apply { if (ua.isNotEmpty()) header("User-Agent", ua) }.build()
            val body = http.newCall(req).execute().use { it.body?.string().orEmpty() }
            last = body
            if (!body.trimStart().startsWith("<")) {   // não é HTML: serve
                workingUa = ua
                return@withContext body
            }
        }
        last
    }

    private fun looksLikeHtml(body: String) = body.trimStart().startsWith("<")

    private suspend fun getArray(u: String): JSONArray {
        val body = fetch(u)
        // alguns painéis devolvem {} ou texto quando a lista está vazia
        return if (body.trimStart().startsWith("[")) JSONArray(body) else JSONArray()
    }

    private suspend fun getObject(u: String, strict: Boolean = false): JSONObject {
        val body = fetch(u).trim()
        if (looksLikeHtml(body)) {
            if (strict) throw IOException(
                "o endereço respondeu uma página da web em vez da API do Xtream. " +
                    "Confira o servidor e a porta (ex.: http://servidor.com:8080, sem /c nem /get.php) " +
                    "ou se o provedor bloqueia este app."
            )
            return JSONObject()
        }
        return try {
            JSONObject(body.ifBlank { "{}" })
        } catch (e: JSONException) {
            if (strict) throw IOException("resposta inválida do servidor (não é JSON).")
            JSONObject()
        }
    }

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
    private fun JSONObject.str(k: String) = optString(k, "").takeIf { it != "null" }.orEmpty()

    private fun categoryNames(arr: JSONArray) =
        arr.objects().associate { it.str("category_id") to it.str("category_name") }

    /** Testa servidor, usuário e senha. */
    suspend fun authenticate(): Boolean {
        val o = getObject("${server.trimEnd('/')}/player_api.php?username=$user&password=$pass", strict = true)
        return o.optJSONObject("user_info")?.optString("auth") == "1"
    }

    // ---------- Ao Vivo ----------
    suspend fun liveRows(): List<HomeRow> {
        val cats = categoryNames(getArray(url("get_live_categories")))
        val items = getArray(url("get_live_streams")).objects().map {
            HomeItem(
                id = it.str("stream_id"),
                title = it.str("name"),
                subtitle = cats[it.str("category_id")].orEmpty(),
                imageUrl = it.str("stream_icon").ifBlank { null },
                payload = StreamRef("${server.trimEnd('/')}/live/$user/$pass/${it.str("stream_id")}.${if (hls) "m3u8" else "ts"}")
            ) to it.str("category_id")
        }
        return group(items, cats, RowStyle.POSTER)
    }

    // ---------- Filmes ----------
    suspend fun movieRows(): List<HomeRow> {
        val cats = categoryNames(getArray(url("get_vod_categories")))
        val raw = getArray(url("get_vod_streams")).objects()
        val items = raw.map {
            val ext = it.str("container_extension").ifBlank { "mp4" }
            HomeItem(
                id = it.str("stream_id"),
                title = it.str("name"),
                subtitle = cats[it.str("category_id")].orEmpty(),
                imageUrl = it.str("stream_icon").ifBlank { null },
                description = it.str("rating").takeIf { r -> r.isNotBlank() && r != "0" }?.let { r -> "Nota $r" }.orEmpty(),
                payload = StreamRef("${server.trimEnd('/')}/movie/$user/$pass/${it.str("stream_id")}.$ext")
            ) to it.str("category_id")
        }
        val byId = items.associate { it.first.id to it.first }
        val recent = raw.sortedByDescending { it.optLong("added", 0) }.take(30).mapNotNull { o -> byId[o.str("stream_id")] }
        return listOf(HomeRow("Adicionados", "recentemente", RowStyle.POSTER, recent)) +
            group(items, cats, RowStyle.POSTER)
    }

    // ---------- Séries ----------
    suspend fun seriesRows(): List<HomeRow> {
        val cats = categoryNames(getArray(url("get_series_categories")))
        val raw = getArray(url("get_series")).objects()
        val items = raw.map {
            HomeItem(
                id = it.str("series_id"),
                title = it.str("name"),
                subtitle = it.str("genre").ifBlank { cats[it.str("category_id")].orEmpty() },
                imageUrl = it.str("cover").ifBlank { null },
                description = it.str("plot"),
                isSeries = true,
                payload = SeriesRef(it.str("series_id"))
            ) to it.str("category_id")
        }
        val byId = items.associate { it.first.id to it.first }
        val recent = raw.sortedByDescending { it.optLong("last_modified", 0) }.take(30).mapNotNull { o -> byId[o.str("series_id")] }
        return listOf(HomeRow("Séries", "adicionadas", RowStyle.POSTER, recent)) +
            group(items, cats, RowStyle.POSTER)
    }

    /** Temporadas e episódios de uma série (para a tela de detalhes/episódios). */
    suspend fun seriesEpisodes(seriesId: String): List<Episode> {
        val info = getObject(url("get_series_info", "&series_id=$seriesId"))
        val seasons = info.optJSONObject("episodes") ?: return emptyList()
        val out = mutableListOf<Episode>()
        for (key in seasons.keys()) {
            val arr = seasons.optJSONArray(key) ?: continue
            arr.objects().forEach {
                val ext = it.str("container_extension").ifBlank { "mp4" }
                out += Episode(
                    season = key.toIntOrNull() ?: 0,
                    number = it.optInt("episode_num"),
                    title = it.str("title"),
                    stream = StreamRef("${server.trimEnd('/')}/series/$user/$pass/${it.str("id")}.$ext")
                )
            }
        }
        return out.sortedWith(compareBy({ it.season }, { it.number }))
    }

    private fun group(
        items: List<Pair<HomeItem, String>>,
        cats: Map<String, String>,
        style: RowStyle
    ): List<HomeRow> =
        items.groupBy({ it.second }, { it.first }).map { (cid, list) ->
            HomeRow(cats[cid].orEmpty().ifBlank { "Outros" }, "", style, list)
        }.sortedBy { it.title }
}

/** Utilitários de endereço e User-Agents de reserva. */
private val UA_FALLBACKS = listOf(
    "",                                         // padrão do cliente (Mozilla/5.0 ou o digitado)
    "VLC/3.0.18 LibVLC/3.0.18",
    "okhttp/4.12.0",
    "IPTVSmartersPro",
    "Mozilla/5.0 (Linux; Android 11; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"
)

/**
 * Limpa o que o usuário digitou como servidor: adiciona http:// se faltar, e remove
 * /player_api.php, /get.php, /c, parâmetros e barras finais.
 */
fun normalizeServer(raw: String): String {
    var s = raw.trim()
    if (s.isEmpty()) return s
    if (!s.startsWith("http://", true) && !s.startsWith("https://", true)) s = "http://$s"
    s = s.substringBefore('?').substringBefore('#')
    s = s.replace(Regex("/(player_api\\.php|get\\.php|panel_api\\.php|xmltv\\.php)$", RegexOption.IGNORE_CASE), "")
    s = s.trimEnd('/')
    s = s.replace(Regex("/c$", RegexOption.IGNORE_CASE), "")
    return s.trimEnd('/')
}

data class StreamRef(val url: String)
data class SeriesRef(val seriesId: String, val episodes: List<Episode> = emptyList())
data class Episode(val season: Int, val number: Int, val title: String, val stream: StreamRef)

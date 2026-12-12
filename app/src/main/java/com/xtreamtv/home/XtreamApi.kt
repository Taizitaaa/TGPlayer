package com.xtreamtv.home

import android.util.JsonReader
import android.util.JsonToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import okio.buffer
import okio.sink

/**
 * Cliente mínimo do player_api.php (Xtream Codes) para Ao Vivo, Filmes e Séries.
 * [server] sem barra final, ex.: http://servidor.com:8080
 */
class XtreamApi(
    server: String,
    private val user: String,
    private val pass: String,
    private val http: OkHttpClient = OkHttpClient(),
    private val hls: Boolean = true,
    /** Se informado, as listas grandes (canais/filmes/séries) ficam em cache em disco por [CACHE_TTL_MS]. */
    private val cacheDir: java.io.File? = null,
    /** TV com pouca memória: lê uma lista grande por vez (menos memória no pico, sem travar o aparelho). */
    serialParse: Boolean = false
) {
    /** Progresso (0..100) de cada lista grande: baixar vai até 60, ler e montar vai até 95. */
    var onProgress: ((action: String, percent: Int) -> Unit)? = null
    private val parseGate: Mutex? = if (serialParse) Mutex() else null
    private val parseStart = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private fun actionOf(u: String) = Regex("[?&]action=([a-z_]+)").find(u)?.groupValues?.get(1).orEmpty()

    /** Servidor em uso. Pode virar a versão http/https que funcionou (veja [authenticate]). */
    private var base: String = server.trimEnd('/')
    val resolvedServer: String get() = base

    private fun url(action: String, extra: String = "") =
        "$base/player_api.php?username=$user&password=$pass&action=$action$extra"

    /** User-Agent que funcionou com o servidor (vazio = o padrão do cliente HTTP). */
    var workingUa: String? = null
        private set

    /** Resposta crua: texto, código HTTP e endereço final (sem usuário/senha). */
    private class Fetched(val body: String, val code: Int, val where: String)

    private var lastFetch: Fetched? = null

    /**
     * Como execute().use{}, mas quem cancelar a coroutine (ex.: limite de tempo do EPG) também derruba a chamada de rede.
     * Sem isso o execute() bloqueante segue até o readTimeout (90 s) e o limite de tempo não adianta nada.
     */
    @OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)
    private suspend fun <T> okhttp3.Call.executeCancellable(block: (okhttp3.Response) -> T): T {
        val handle = kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]
            ?.invokeOnCompletion(onCancelling = true) { cancel() }
        try { return execute().use(block) } finally { handle?.dispose() }
    }

    private fun Fetched.isHtml() = body.trimStart().startsWith("<")

    /**
     * Baixa o texto da URL. Alguns painéis (ou proxies tipo Cloudflare) devolvem uma página HTML
     * quando não gostam do User-Agent; nesse caso tentamos outros antes de desistir.
     */
    private suspend fun fetch(u: String): String = withContext(Dispatchers.IO) {
        val candidates = (listOfNotNull(workingUa) + UA_FALLBACKS).distinct()
        var last: Fetched? = null
        for (ua in candidates) {
            val req = Request.Builder().url(u).apply { if (ua.isNotEmpty()) header("User-Agent", ua) }.build()
            val f = http.newCall(req).executeCancellable { r ->
                val h = r.request.url
                val port = if (h.port != HttpUrl.defaultPort(h.scheme)) ":${h.port}" else ""
                Fetched(r.body?.string().orEmpty(), r.code, "${h.scheme}://${h.host}$port${h.encodedPath}")
            }
            last = f
            if (!f.isHtml()) {                    // não é HTML: serve
                workingUa = ua
                lastFetch = f
                return@withContext f.body
            }
        }
        lastFetch = last
        last?.body.orEmpty()
    }

    /** Resumo curto de uma página HTML recebida: título ou começo do texto. */
    private fun htmlHint(body: String): String {
        val title = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(body)?.groupValues?.get(1)
        val raw = title ?: body.replace(Regex("<[^>]*>"), " ")
        return raw.replace(Regex("\\s+"), " ").trim().take(80)
    }

    private fun swapScheme(s: String) = when {
        s.startsWith("https://", true) -> "http://" + s.substring(8)
        s.startsWith("http://", true) -> "https://" + s.substring(7)
        else -> s
    }

    private fun looksLikeHtml(body: String) = body.trimStart().startsWith("<")

    private fun cacheFile(u: String): java.io.File? {
        val dir = cacheDir ?: return null
        val key = java.security.MessageDigest.getInstance("SHA-256").digest(u.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(32)
        return java.io.File(dir, "xtream_$key.json")
    }

    /**
     * Arquivo local com o JSON de uma lista. Com [staleOk] usa o cache mesmo vencido (sem rede):
     * a tela abre na hora e a atualização acontece em segundo plano. A lista é gravada direto em disco
     * (sem montar um String gigante na memória) e só depois lida em fluxo.
     */
    private suspend fun listFile(u: String, staleOk: Boolean): java.io.File? = withContext(Dispatchers.IO) {
        val cf = cacheFile(u)
            ?: java.io.File(System.getProperty("java.io.tmpdir") ?: ".", "xtream_tmp_${u.hashCode()}.json")
        val has = cf.isFile && cf.length() > 1
        if (has && (staleOk || System.currentTimeMillis() - cf.lastModified() < CACHE_TTL_MS)) return@withContext cf
        try {
            download(u, cf) ?: if (has) cf else null
        } catch (e: IOException) {
            if (has) cf else throw e              // sem rede: melhor uma lista velha do que nenhuma
        }
    }

    /** Baixa [u] para [dest] (via arquivo .part). Devolve null se a resposta não for uma lista JSON. */
    private fun download(u: String, dest: java.io.File): java.io.File? {
        val part = java.io.File(dest.path + ".part")
        for (ua in (listOfNotNull(workingUa) + UA_FALLBACKS).distinct()) {
            val req = Request.Builder().url(u).apply { if (ua.isNotEmpty()) header("User-Agent", ua) }.build()
            val result = http.newCall(req).execute().use { r ->
                val src = r.body?.source() ?: return@use 0
                val peek = src.peek()
                var first = -1
                while (!peek.exhausted()) {
                    val b = peek.readByte().toInt()
                    if (b != 32 && b != 10 && b != 13 && b != 9) { first = b; break }
                }
                when (first) {
                    '['.code -> {
                        val action = actionOf(u)
                        // sem Content-Length (resposta em partes), estima pelo tamanho da lista anterior
                        val total = (r.body?.contentLength() ?: -1L).takeIf { it > 0 }
                            ?: dest.takeIf { it.isFile }?.length() ?: 0L
                        part.sink().buffer().use { out ->
                            var done = 0L
                            var lastPct = -1
                            while (true) {
                                val n = src.read(out.buffer, 64 * 1024L)
                                if (n < 0) break
                                out.emitCompleteSegments()
                                done += n
                                if (total > 0) {
                                    val pct = (done * 60 / total).toInt().coerceAtMost(59)
                                    if (pct != lastPct) { lastPct = pct; onProgress?.invoke(action, pct) }
                                }
                            }
                        }
                        onProgress?.invoke(action, 60)
                        parseStart[action] = 60
                        1
                    }
                    '<'.code -> 2                  // página HTML: tenta outro User-Agent
                    else -> 0                      // {} ou texto: lista vazia
                }
            }
            when (result) {
                1 -> {
                    workingUa = ua
                    if (!part.renameTo(dest)) { dest.delete(); part.renameTo(dest) }
                    return dest
                }
                0 -> return null
            }
        }
        return null
    }

    private fun JsonReader.scalar(): String = when (peek()) {
        JsonToken.STRING, JsonToken.NUMBER -> nextString()
        JsonToken.BOOLEAN -> nextBoolean().toString()
        JsonToken.NULL -> { nextNull(); "" }
        else -> { skipValue(); "" }
    }.takeIf { it != "null" }.orEmpty()

    /** Percorre um array de objetos lendo só os campos de [keys] (o resto é ignorado sem alocar). */
    private inline fun JsonReader.forEachObject(keys: Array<String>, each: (Array<String>) -> Unit) {
        val v = Array(keys.size) { "" }
        beginArray()
        while (hasNext()) {
            if (peek() != JsonToken.BEGIN_OBJECT) { skipValue(); continue }
            v.fill("")
            beginObject()
            while (hasNext()) {
                val i = keys.indexOf(nextName())
                if (i >= 0) v[i] = scalar() else skipValue()
            }
            endObject()
            each(v)
        }
        endArray()
    }

    private fun <T> parseFile(f: java.io.File, u: String, parse: (JsonReader) -> T): T {
        val action = actionOf(u)
        val from = parseStart.remove(action) ?: 0      // se acabou de baixar, a leitura começa em 60%
        val len = f.length().coerceAtLeast(1L)
        var got = 0L
        var lastPct = -1
        val counting = object : java.io.FilterInputStream(f.inputStream().buffered(64 * 1024)) {
            override fun read(b: ByteArray, off: Int, n: Int): Int {
                val c = super.read(b, off, n)
                if (c > 0) {
                    got += c
                    val pct = from + ((95 - from) * got / len).toInt()
                    if (pct != lastPct) { lastPct = pct; onProgress?.invoke(action, pct.coerceAtMost(95)) }
                }
                return c
            }
        }
        return JsonReader(counting.reader(Charsets.UTF_8)).use(parse)
    }

    /** Lê a lista; em TV com pouca memória uma de cada vez. Cache corrompido: baixa de novo. */
    private suspend fun <T> parseList(u: String, f: java.io.File?, empty: T, parse: (JsonReader) -> T): T {
        if (f == null) return empty
        suspend fun once(file: java.io.File): T =
            parseGate?.withLock { parseFile(file, u, parse) } ?: parseFile(file, u, parse)
        return try {
            once(f)
        } catch (e: Exception) {
            f.delete()
            val again = listFile(u, false) ?: return empty
            once(again)
        }
    }

    private suspend fun <T> withList(u: String, staleOk: Boolean, empty: T, parse: (JsonReader) -> T): T =
        parseList(u, listFile(u, staleOk), empty, parse)

    /** Linhas cruas (só os campos pedidos) de uma lista. */
    private suspend fun rawList(u: String, staleOk: Boolean, keys: Array<String>): List<Array<String>> =
        withList(u, staleOk, emptyList()) { r ->
            val out = ArrayList<Array<String>>()
            r.forEachObject(keys) { out += it.copyOf() }
            out
        }

    private suspend fun categoryNames(u: String, staleOk: Boolean): Map<String, String> =
        rawList(u, staleOk, arrayOf("category_id", "category_name")).associate { it[0] to it[1] }

    /** true se a lista principal desta ação já tem cache em disco dentro da validade. */
    fun isFresh(action: String): Boolean {
        val f = cacheFile(url(action)) ?: return false
        return f.isFile && System.currentTimeMillis() - f.lastModified() < CACHE_TTL_MS
    }

    private suspend fun getObject(u: String, strict: Boolean = false): JSONObject {
        val body = fetch(u).trim()
        if (looksLikeHtml(body)) {
            if (strict) {
                val f = lastFetch
                throw IOException(
                    "o servidor respondeu uma página da web (HTTP ${f?.code}) em vez da API do Xtream.\n" +
                        "Endereço: ${f?.where}\nA página diz: \"${htmlHint(body)}\"\n" +
                        "Confira se o servidor e a porta são os do painel (sem /c nem /get.php)."
                )
            }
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

    /** Testa servidor, usuário e senha. Se o endereço só responder com http↔https trocado, passa a usá-lo. */
    suspend fun authenticate(): Boolean {
        val first = base
        var error: IOException? = null
        for (candidate in listOf(first, swapScheme(first)).distinct()) {
            base = candidate
            try {
                val o = getObject("$base/player_api.php?username=$user&password=$pass", strict = true)
                return o.optJSONObject("user_info")?.optString("auth") == "1"
            } catch (e: IOException) {
                if (error == null) error = e          // guarda o diagnóstico do endereço digitado
            }
        }
        base = first
        throw error ?: IOException("sem resposta do servidor.")
    }

    // ---------- Ao Vivo ----------
    suspend fun liveRows(staleOk: Boolean = false): List<HomeRow> = coroutineScope {
        // categorias e canais em paralelo
        // categorias e lista baixam juntas; depois cada canal vira item direto da leitura (sem lista intermediária)
        val catsD = async { categoryNames(url("get_live_categories"), staleOk) }
        val u = url("get_live_streams")
        val fileD = async { listFile(u, staleOk) }
        val cats = catsD.await()
        val ext = if (hls) "m3u8" else "ts"
        val items = parseList(u, fileD.await(), emptyList<Pair<HomeItem, String>>()) { r ->
            val out = ArrayList<Pair<HomeItem, String>>()
            r.forEachObject(arrayOf("stream_id", "name", "category_id", "stream_icon")) { v ->
                out += HomeItem(
                    id = v[0],
                    title = v[1],
                    subtitle = cats[v[2]].orEmpty(),
                    imageUrl = v[3].ifBlank { null },   // logo do canal
                    payload = StreamRef("$base/live/$user/$pass/${v[0]}.$ext", epgId = v[0])
                ) to v[2]
            }
            out
        }
        group(items, cats, RowStyle.POSTER)
    }

    // ---------- Filmes ----------
    suspend fun movieRows(staleOk: Boolean = false): List<HomeRow> = coroutineScope {
        val catsD = async { categoryNames(url("get_vod_categories"), staleOk) }
        val u = url("get_vod_streams")
        val fileD = async { listFile(u, staleOk) }
        val cats = catsD.await()
        val items = parseList(u, fileD.await(), emptyList<Pair<HomeItem, String>>()) { r ->
            val out = ArrayList<Pair<HomeItem, String>>()
            r.forEachObject(arrayOf("stream_id", "name", "category_id", "stream_icon", "rating", "container_extension", "added")) { v ->
                val ext = v[5].ifBlank { "mp4" }
                out += HomeItem(
                    id = v[0],
                    title = stripAgeTag(v[1]),
                    subtitle = cats[v[2]].orEmpty(),
                    imageUrl = v[3].ifBlank { null },
                    description = v[4].takeIf { it.isNotBlank() && it != "0" }?.let { "Nota $it" }.orEmpty(),
                    added = v[6].toLongOrNull() ?: 0L,
                    payload = StreamRef("$base/movie/$user/$pass/${v[0]}.$ext")
                ) to v[2]
            }
            out
        }
        val recent = items.sortedByDescending { it.first.added }.take(30).map { it.first }
        listOf(HomeRow("Adicionados", "recentemente", RowStyle.POSTER, recent)) +
            group(items, cats, RowStyle.POSTER)
    }

    // ---------- Séries ----------
    suspend fun seriesRows(staleOk: Boolean = false): List<HomeRow> = coroutineScope {
        val catsD = async { categoryNames(url("get_series_categories"), staleOk) }
        val u = url("get_series")
        val fileD = async { listFile(u, staleOk) }
        val cats = catsD.await()
        val items = parseList(u, fileD.await(), emptyList<Pair<HomeItem, String>>()) { r ->
            val out = ArrayList<Pair<HomeItem, String>>()
            r.forEachObject(arrayOf("series_id", "name", "category_id", "genre", "cover", "plot", "last_modified")) { v ->
                out += HomeItem(
                    id = v[0],
                    title = stripAgeTag(v[1]),
                    subtitle = v[3].ifBlank { cats[v[2]].orEmpty() },
                    imageUrl = v[4].ifBlank { null },
                    description = v[5].take(PLOT_MAX),     // sinopses longas de milhares de séries pesam na memória
                    isSeries = true,
                    added = v[6].toLongOrNull() ?: 0L,
                    payload = SeriesRef(v[0])
                ) to v[2]
            }
            out
        }
        val recent = items.sortedByDescending { it.first.added }.take(30).map { it.first }
        listOf(HomeRow("Séries", "adicionadas", RowStyle.POSTER, recent)) +
            group(items, cats, RowStyle.POSTER)
    }

    /** Sinopse, elenco, classificação, duração etc. de um filme (get_vod_info). */
    suspend fun vodInfo(vodId: String): VodInfo? {
        val root = getObject(url("get_vod_info", "&vod_id=$vodId"))
        val info = root.optJSONObject("info") ?: return null
        return info.toVodInfo().copy(media = mediaOf(info, root.optJSONObject("movie_data")))
    }

    /** Os mesmos detalhes para uma série (get_series_info). */
    suspend fun seriesInfo(seriesId: String): VodInfo? {
        val root = getObject(url("get_series_info", "&series_id=$seriesId"))
        // o número de temporadas fica fora de "info": na lista "seasons" ou nas chaves de "episodes"
        val seasons = maxOf(root.optJSONArray("seasons")?.length() ?: 0, root.optJSONObject("episodes")?.length() ?: 0)
        return root.optJSONObject("info")?.toVodInfo(seasons)
    }

    /** Dados técnicos do arquivo (codec, resolução, áudio...) do "info" do filme/episódio; o que o servidor não manda fica vazio. */
    private fun mediaOf(info: JSONObject?, data: JSONObject?): MediaInfo {
        if (info == null) return MediaInfo()
        val v = info.optJSONObject("video")      // vem como [] quando o servidor não sabe: optJSONObject dá null
        val a = info.optJSONObject("audio")
        fun kbps(raw: String): String {
            val n = raw.toDoubleOrNull()?.takeIf { it > 0 } ?: return ""
            return "${(if (n >= 10000) n / 1000 else n).toLong()} kbps"
        }
        val w = v?.optInt("width", 0) ?: 0
        val h = v?.optInt("height", 0) ?: 0
        val fps = v?.firstStr("avg_frame_rate", "r_frame_rate").orEmpty().let { fr ->
            val p = fr.split("/")
            val n = if (p.size == 2) (p[0].toDoubleOrNull() ?: 0.0) / (p[1].toDoubleOrNull()?.takeIf { it != 0.0 } ?: 1.0) else fr.toDoubleOrNull() ?: 0.0
            if (n > 0) String.format(java.util.Locale.US, "%.3f", n).trimEnd('0').trimEnd('.') + " fps" else ""
        }
        val depth = v?.str("bits_per_raw_sample").orEmpty().ifBlank {
            if (v?.str("pix_fmt").orEmpty().contains("10")) "10" else ""
        }
        val langs = a?.optJSONObject("tags")?.str("language").orEmpty()
        val subs = info.optJSONArray("subtitles")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i)
                (o?.optJSONObject("tags")?.str("language") ?: o?.str("language") ?: arr.optString(i)).takeIf { !it.isNullOrBlank() && it != "null" }
            }.distinct().joinToString(", ")
        }.orEmpty()
        return MediaInfo(
            filename = data?.str("name").orEmpty(),
            container = (data?.str("container_extension")).orEmpty().uppercase(),
            vCodec = v?.str("codec_name").orEmpty().uppercase(),
            resolution = if (w > 0 && h > 0) "$w x $h" else "",
            vBitrate = kbps(v?.str("bit_rate").orEmpty().ifBlank { info.str("bitrate") }),
            aspect = if (w > 0 && h > 0) String.format(java.util.Locale.US, "%.2f", w.toDouble() / h) else "",
            fps = fps,
            colorSpace = v?.str("color_space").orEmpty(),
            bitDepth = depth,
            profile = v?.str("profile").orEmpty(),
            aCodec = a?.str("codec_name").orEmpty().uppercase(),
            channels = a?.str("channels").orEmpty(),
            aBitrate = kbps(a?.str("bit_rate").orEmpty()),
            layout = a?.str("channel_layout").orEmpty(),
            languages = langs,
            subtitles = subs
        )
    }

    private fun JSONObject.firstStr(vararg keys: String) =
        keys.asSequence().map { str(it) }.firstOrNull { it.isNotBlank() }.orEmpty()

    private fun JSONObject.toVodInfo(seasons: Int = 0): VodInfo {
        val rating = str("rating").takeIf { it.isNotBlank() && it != "0" && it != "0.0" }
        val year = firstStr("releasedate", "releaseDate", "release_date").take(4)
            .takeIf { it.length == 4 && it.all(Char::isDigit) } ?: str("year")
        val backdrop = optJSONArray("backdrop_path")?.optString(0).orEmpty().ifBlank { str("backdrop_path") }
        return VodInfo(
            plot = firstStr("plot", "description"),
            genre = str("genre"),
            year = year,
            rating = rating.orEmpty(),
            cast = firstStr("cast", "actors"),
            director = str("director"),
            duration = formatDuration(this),
            ageRating = firstStr("mpaa_rating", "age", "age_rating"),
            backdrop = backdrop,
            trailer = youtubeId(firstStr("youtube_trailer", "trailer")),
            seasons = seasons
        )
    }

    /** O servidor manda o id do vídeo ("dQw4w9WgXcQ") ou o endereço inteiro; devolve só o id (ou vazio). */
    private fun youtubeId(raw: String): String {
        val s = raw.trim()
        if (Regex("[A-Za-z0-9_-]{11}").matches(s)) return s
        return Regex("(?:v=|youtu\\.be/|embed/|shorts/)([A-Za-z0-9_-]{11})").find(s)?.groupValues?.get(1).orEmpty()
    }

    /** Aceita "01:45:20", duration_secs ou minutos (runtime / episode_run_time) e devolve "1h 45min". */
    private fun formatDuration(o: JSONObject): String {
        var minutes = o.optLong("duration_secs", 0) / 60
        if (minutes <= 0) {
            val parts = o.str("duration").split(":").mapNotNull { it.trim().toLongOrNull() }
            if (parts.size == 3) minutes = parts[0] * 60 + parts[1]
            else if (parts.size == 2) minutes = parts[0]
        }
        if (minutes <= 0) minutes = (o.str("runtime").ifBlank { o.str("episode_run_time") }).toLongOrNull() ?: 0
        if (minutes <= 0) return ""
        return if (minutes >= 60) "${minutes / 60}h" + (if (minutes % 60 > 0) " ${minutes % 60}min" else "") else "${minutes}min"
    }

    /** Programação curta (agora e próximos) de um canal ao vivo. Os textos vêm em base64. */
    suspend fun shortEpg(streamId: String, limit: Int = 4): List<Programme> {
        val short = runCatching { epgListings(url("get_short_epg", "&stream_id=$streamId&limit=$limit")) }
            .getOrDefault(emptyList())
        val now = System.currentTimeMillis()
        if (short.any { it.stopMs > now }) return short
        // muitos painéis deixam o "curto" vazio: a grade completa do dia costuma ter os dados
        return runCatching { epgListings(url("get_simple_data_table", "&stream_id=$streamId")) }
            .getOrDefault(emptyList())
            .filter { it.stopMs > now }
            .sortedBy { it.startMs }
            .take(limit.coerceAtLeast(10))
    }

    private suspend fun epgListings(u: String): List<Programme> {
        val arr = getObject(u).optJSONArray("epg_listings") ?: return emptyList()
        fun decode(s: String) = runCatching {
            String(android.util.Base64.decode(s, android.util.Base64.DEFAULT), Charsets.UTF_8)
                .takeIf { t -> t.isNotBlank() && t.none { c -> c == '\uFFFD' } } ?: s
        }.getOrDefault(s)
        val df = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
        fun ts(o: JSONObject, tsKey: String, textKey: String): Long? =
            o.str(tsKey).toLongOrNull()?.let { it * 1000 }
                ?: runCatching { df.parse(o.str(textKey))?.time }.getOrNull()
        return arr.objects().mapNotNull {
            val start = ts(it, "start_timestamp", "start") ?: return@mapNotNull null
            val stop = ts(it, "stop_timestamp", "end") ?: return@mapNotNull null
            val title = decode(it.str("title")).trim()
            val desc = decode(it.str("description")).trim()
            if (title.isBlank()) null else Programme(title, start, stop, desc)
        }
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
                val einfo = it.optJSONObject("info")
                out += Episode(
                    season = key.toIntOrNull() ?: 0,
                    number = it.optInt("episode_num"),
                    title = it.str("title"),
                    stream = StreamRef("$base/series/$user/$pass/${it.str("id")}.$ext"),
                    image = einfo?.str("movie_image").orEmpty(),
                    rating = einfo?.str("rating").orEmpty().takeIf { r -> r.isNotBlank() && r != "0" && r != "0.0" }.orEmpty(),
                    plot = einfo?.str("plot").orEmpty(),
                    meta = episodeMeta(einfo),
                    media = mediaOf(einfo, it)
                )
            }
        }
        return out.sortedWith(compareBy({ it.season }, { it.number }))
    }

    /** "36 min  •  27 ago. 2021" a partir do "info" do episódio (duração e data de lançamento, o que houver). */
    private fun episodeMeta(info: JSONObject?): String {
        if (info == null) return ""
        val secs = info.str("duration_secs").toLongOrNull()
            ?: info.str("duration").split(":").mapNotNull { it.toLongOrNull() }.takeIf { it.size == 3 }
                ?.let { it[0] * 3600 + it[1] * 60 + it[2] }
        val dur = secs?.takeIf { it >= 60 }?.let { val m = it / 60; if (m >= 60) "${m / 60}h ${m % 60}min" else "$m min" }
        val raw = info.str("releasedate").ifBlank { info.str("release_date") }.ifBlank { info.str("air_date") }
        val date = runCatching {
            val d = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(raw.take(10))
            java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(d!!)
        }.getOrNull()
        return listOfNotNull(dur, date).joinToString("  \u2022  ")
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

private const val CACHE_TTL_MS = 30 * 60 * 1000L
private const val PLOT_MAX = 240          // letras da sinopse guardadas por série na lista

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
private val AGE_L_TAG = Regex("""(?i)\s*[(\[]\s*L\s*[)\]]|\s+[-|]\s*L\s*$""")

/** Tira do título dos filmes/séries a marca "(L)" / "[L]" (classificação "livre") que algumas listas colam no nome. */
fun stripAgeTag(title: String): String =
    title.replace(AGE_L_TAG, "").trim().ifBlank { title }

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

/** [epgId]: id do canal na grade (stream_id no Xtream, tvg-id na M3U); vazio = sem guia. */
data class VodInfo(
    val plot: String, val genre: String, val year: String, val rating: String,
    val cast: String = "",          // "Ator A, Ator B, ..."
    val director: String = "",
    val duration: String = "",      // já formatada: "1h 45min"
    val ageRating: String = "",     // classificação indicativa: "L", "12", "16"...
    val backdrop: String = "",      // imagem promocional horizontal, se houver
    val trailer: String = "",       // id do vídeo do trailer no YouTube, se houver
    val seasons: Int = 0,           // número de temporadas (séries)
    val castList: List<CastMember> = emptyList(),  // elenco com foto (vem do TMDB)
    val media: MediaInfo = MediaInfo()             // dados técnicos do arquivo (filmes)
)
/** Informações técnicas do arquivo, como o servidor informar. Campo vazio = não aparece na tela. */
data class MediaInfo(
    val filename: String = "", val container: String = "",
    val vCodec: String = "", val resolution: String = "", val vBitrate: String = "", val aspect: String = "",
    val fps: String = "", val colorSpace: String = "", val bitDepth: String = "", val profile: String = "",
    val aCodec: String = "", val channels: String = "", val aBitrate: String = "", val layout: String = "",
    val languages: String = "", val subtitles: String = ""
) { val isEmpty get() = this == MediaInfo() }
data class CastMember(val name: String, val photo: String = "")
data class StreamRef(val url: String, val epgId: String = "")
data class SeriesRef(val seriesId: String, val episodes: List<Episode> = emptyList())
data class Episode(
    val season: Int, val number: Int, val title: String, val stream: StreamRef,
    val image: String = "",      // miniatura do episódio, se o servidor trouxer
    val rating: String = "",     // nota do episódio, se houver
    val plot: String = "",       // sinopse do episódio, se o servidor trouxer
    val meta: String = "",       // "36 min  •  27 ago. 2021", já formatado
    val media: MediaInfo = MediaInfo()
)

package com.xtreamtv.home

import com.xtreamtv.BuildConfig
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Complementa os dados do servidor com o TMDB (themoviedb.org): sinopse, ano, nota, temporadas,
 * classificação indicativa (Brasil), imagem de fundo e trailer. Só preenche o que o servidor deixou
 * em branco. A chave é opcional e fica nas configurações da lista; sem ela não faz nada.
 */
object Tmdb {
    private var sp: android.content.SharedPreferences? = null

    /** Chamar uma vez ao abrir o app (XtreamApp). */
    fun init(ctx: Context) { sp = ctx.applicationContext.getSharedPreferences("tmdb", Context.MODE_PRIVATE) }

    /** Chave do TMDB que a pessoa colocou (vazia = usa o servidor do app, se houver). Aceita a chave v3 ou o token v4. */
    var key: String
        get() = sp?.getString("key", "").orEmpty().trim()
        set(v) {
            sp?.edit()?.putString("key", v.trim())?.apply()
            cache.clear(); misses.clear()          // chave nova: refaz as buscas
        }

    /** Servidor do app (Cloudflare Worker) que guarda a chave dele; vazio se o build não configurou. */
    private val proxy = BuildConfig.TMDB_PROXY.trim().trimEnd('/').takeIf { it.startsWith("https://") }.orEmpty()
    val hasProxy get() = proxy.isNotEmpty()

    val enabled get() = key.isNotEmpty() || hasProxy

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).build()

    // por título: não repete a busca ao voltar para o mesmo filme/série
    private val cache = ConcurrentHashMap<String, VodInfo>()
    private val misses = ConcurrentHashMap.newKeySet<String>()
    private val FAILED = VodInfo("", "", "", "")

    /** Último erro ao falar com o TMDB (vazio = tudo certo). Aparece em Configurações. */
    @Volatile var lastError: String = ""

    private const val API = "https://api.themoviedb.org/3"
    private const val IMG = "https://image.tmdb.org/t/p/w1280"
    private const val FACE = "https://image.tmdb.org/t/p/w185"

    /** Devolve [base] com os campos vazios preenchidos pelo TMDB (ou só os do TMDB se [base] for nulo). */
    suspend fun enrich(base: VodInfo?, title: String, isSeries: Boolean): VodInfo? {
        if (!enabled || title.isBlank()) return base
        // já está completo: não gasta rede
        if (base != null && base.trailer.isNotBlank() && base.plot.isNotBlank() && base.ageRating.isNotBlank() &&
            base.backdrop.isNotBlank() && base.castList.isNotEmpty() && (!isSeries || base.seasons > 0)) return base
        val (name, yearInTitle) = clean(title)
        val ck = (if (isSeries) "s|" else "m|") + name.lowercase() + "|" + (base?.year?.ifBlank { yearInTitle } ?: yearInTitle)
        if (ck in misses) return base
        val found = cache[ck] ?: withContext(Dispatchers.IO) {
            try { lookup(name, base?.year?.ifBlank { null } ?: yearInTitle, isSeries).also { lastError = "" } }
            catch (e: Exception) { lastError = e.message ?: e.javaClass.simpleName; FAILED }
        }
        if (found === FAILED) return base                 // sem rede / chave recusada: tenta de novo no próximo foco
        if (found == null) { misses.add(ck); return base } // o TMDB respondeu, mas não tem esse título
        cache[ck] = found
        return merge(base, found)
    }

    private fun merge(a: VodInfo?, t: VodInfo): VodInfo {
        if (a == null) return t
        fun pick(x: String, y: String) = x.ifBlank { y }
        return a.copy(
            plot = pick(a.plot, t.plot), genre = pick(a.genre, t.genre), year = pick(a.year, t.year),
            rating = pick(a.rating, t.rating), duration = pick(a.duration, t.duration),
            ageRating = pick(a.ageRating, t.ageRating), backdrop = pick(a.backdrop, t.backdrop),
            trailer = pick(a.trailer, t.trailer), seasons = if (a.seasons > 0) a.seasons else t.seasons,
            cast = pick(a.cast, t.cast), director = pick(a.director, t.director),
            castList = a.castList.ifEmpty { t.castList }
        )
    }

    /** Tira do título o que as listas IPTV costumam colar: "(2020)", "[4K]", "PT-BR", "S01"... */
    internal fun clean(raw: String): Pair<String, String> {
        val year = CLEAN_YEAR.find(raw)?.groupValues?.get(1).orEmpty()
        var s = raw
            .replace(CLEAN_BRACKETS, " ")
            .replace(CLEAN_PREFIX, "")                                      // "PT | Título", "BR - Título"
            .replace(CLEAN_TAGS, " ")
            .replace(CLEAN_SEASON, " ")
            .replace(CLEAN_SPACES, " ").trim(' ', '-', '|', ':')
        if (s.isBlank()) s = raw.trim()
        return s to year
    }

    // compilados uma vez só: clean() roda para cada título do catálogo ao montar "em alta"
    private val CLEAN_YEAR = Regex("[(\\[]((?:19|20)\\d{2})[)\\]]")
    private val CLEAN_BRACKETS = Regex("[(\\[][^)\\]]*[)\\]]")
    private val CLEAN_PREFIX = Regex("^\\s*[A-Z]{2,3}\\s*[|:\\-]\\s*")
    private val CLEAN_TAGS = Regex("\\b(4K|UHD|FHD|HD|SD|HDR|DUAL|DUBLADO|LEGENDADO|LEG|DUB|NACIONAL)\\b", RegexOption.IGNORE_CASE)
    private val CLEAN_SEASON = Regex("\\bS\\d{1,2}(E\\d{1,3})?\\b", RegexOption.IGNORE_CASE)
    private val CLEAN_SPACES = Regex("\\s+")

    /** Título em alta: nomes (em português e original) e ano de lançamento (0 = desconhecido). */
    data class Hot(val titles: List<String>, val year: Int)

    private val trendingCache = ConcurrentHashMap<String, Pair<Long, List<Hot>>>()

    /** O "em alta" que já está guardado (de qualquer idade); vazio se ainda não buscou. Nunca usa a rede. */
    fun trendingCached(isSeries: Boolean): List<Hot> =
        trendingCache[(if (isSeries) "tv" else "movie") + "|" + key]?.second.orEmpty()

    /** Em alta na semana (3 páginas). Lista vazia sem chave ou sem rede. Guardado por 6 horas. */
    suspend fun trending(isSeries: Boolean): List<Hot> {
        if (!enabled) return emptyList()
        val kind = if (isSeries) "tv" else "movie"
        val ck = "$kind|$key"
        trendingCache[ck]?.takeIf { System.currentTimeMillis() - it.first < 6 * 60 * 60_000L }?.let { return it.second }
        val list = withContext(Dispatchers.IO) {
            val out = ArrayList<Hot>()
            try {
                for (page in 1..3) {
                    val results = get("/trending/$kind/week", "language" to "pt-BR", "page" to "$page")
                        ?.optJSONArray("results") ?: break
                    for (i in 0 until results.length()) {
                        val o = results.optJSONObject(i) ?: continue
                        val names = listOf("title", "name", "original_title", "original_name")
                            .map { o.optString(it) }.filter { it.isNotBlank() }.distinct()
                        val date = o.optString("release_date").ifBlank { o.optString("first_air_date") }
                        out += Hot(names, date.take(4).toIntOrNull() ?: 0)
                    }
                }
            } catch (e: Exception) { /* sem rede: usa o que já veio */ }
            out
        }
        if (list.isNotEmpty()) trendingCache[ck] = System.currentTimeMillis() to list
        return list
    }

    /** Testa uma chave: true = vale, false = o TMDB recusou, null = não deu para verificar (sem rede). */
    fun check(k: String): Boolean? = try {
        val v4 = k.startsWith("eyJ")
        val url = "$API/configuration".toHttpUrl().newBuilder().apply { if (!v4) addQueryParameter("api_key", k) }.build()
        val req = Request.Builder().url(url).apply { if (v4) header("Authorization", "Bearer $k") }.build()
        http.newCall(req).execute().use { r -> if (r.isSuccessful) true else if (r.code == 401 || r.code == 403) false else null }
    } catch (e: Exception) { null }

    private fun get(path: String, vararg params: Pair<String, String>): JSONObject? {
        val key = key
        // chave da própria pessoa: fala direto com o TMDB; sem ela, vai pelo servidor do app (que põe a chave)
        val base = if (key.isEmpty()) "$proxy/3" else API
        val url = "$base$path".toHttpUrl().newBuilder().apply {
            params.forEach { (k, v) -> addQueryParameter(k, v) }
            if (key.isNotEmpty() && !key.startsWith("eyJ")) addQueryParameter("api_key", key)     // chave v3
        }.build()
        val req = Request.Builder().url(url).apply {
            if (key.startsWith("eyJ")) header("Authorization", "Bearer $key") // token v4
        }.build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException(
                when (r.code) {
                    401, 403 -> "o TMDB recusou a chave (erro ${r.code})"
                    404 -> if (key.isEmpty()) "o servidor do app não achou a rota (erro 404)" else "não encontrado (erro 404)"
                    429 -> "muitas consultas ao TMDB (erro 429)"
                    else -> "erro ${r.code} do TMDB"
                })
            return JSONObject(r.body?.string().orEmpty())
        }
    }

    /** Teste de ponta a ponta para as Configurações: busca um filme conhecido e confere se veio elenco com foto. */
    suspend fun selfTest(): String = withContext(Dispatchers.IO) {
        if (!enabled) return@withContext "TMDB desligado: coloque a chave acima."
        try {
            val info = lookup("Matrix", "1999", false)
                ?: return@withContext "O TMDB respondeu, mas não achou o filme de teste."
            val faces = info.castList.count { it.photo.isNotBlank() }
            if (info.castList.isEmpty()) "Conectou, mas o elenco veio vazio."
            else "TMDB funcionando: ${info.castList.size} atores, $faces com foto."
        } catch (e: Exception) { "TMDB falhou: ${e.message ?: e.javaClass.simpleName}" }
    }

    private fun lookup(name: String, year: String, series: Boolean): VodInfo? {
        val kind = if (series) "tv" else "movie"
        fun search(withYear: Boolean) = get("/search/$kind",
            "query" to name, "language" to "pt-BR", "include_adult" to "false",
            *(if (withYear && year.isNotBlank()) arrayOf((if (series) "first_air_date_year" else "year") to year) else emptyArray())
        )?.optJSONArray("results")?.optJSONObject(0)
        val hit = search(true) ?: search(false) ?: return null
        val id = hit.optInt("id", 0).takeIf { it > 0 } ?: return null
        val d = get("/$kind/$id",
            "language" to "pt-BR",
            "append_to_response" to if (series) "videos,content_ratings,credits" else "videos,release_dates,credits",
            "include_video_language" to "pt,en,null"
        ) ?: return null

        val date = d.optString(if (series) "first_air_date" else "release_date")
        val vote = d.optDouble("vote_average", 0.0)
        val genres = d.optJSONArray("genres")?.let { g -> (0 until g.length()).map { g.getJSONObject(it).optString("name") } }.orEmpty()
        val runtime = if (series) d.optJSONArray("episode_run_time")?.optInt(0, 0) ?: 0 else d.optInt("runtime", 0)
        return VodInfo(
            plot = d.optString("overview"),
            genre = genres.joinToString(", "),
            year = date.take(4).takeIf { it.length == 4 } ?: "",
            rating = if (vote > 0) String.format(Locale.US, "%.1f", vote) else "",
            duration = if (runtime > 0) (if (runtime >= 60) "${runtime / 60}h ${runtime % 60}min" else "${runtime}min") else "",
            ageRating = ageBr(d, series),
            backdrop = d.optString("backdrop_path").takeIf { it.startsWith("/") }?.let { IMG + it } ?: "",
            trailer = trailerId(d.optJSONObject("videos")?.optJSONArray("results")),
            seasons = if (series) d.optInt("number_of_seasons", 0) else 0,
            castList = castOf(d.optJSONObject("credits")?.optJSONArray("cast"))
        )
    }

    /** Os 10 primeiros do elenco, com foto quando o TMDB tem. */
    private fun castOf(list: org.json.JSONArray?): List<CastMember> {
        if (list == null) return emptyList()
        return (0 until minOf(list.length(), 10)).mapNotNull { i ->
            val c = list.getJSONObject(i)
            val name = c.optString("name").trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            CastMember(name, c.optString("profile_path").takeIf { it.startsWith("/") }?.let { FACE + it } ?: "")
        }
    }

    /** Melhor vídeo do YouTube: trailer oficial em português, depois em inglês, depois teaser. */
    private fun trailerId(list: org.json.JSONArray?): String {
        if (list == null) return ""
        val vids = (0 until list.length()).map { list.getJSONObject(it) }
            .filter { it.optString("site") == "YouTube" && it.optString("key").isNotBlank() }
        fun score(v: JSONObject) =
            (if (v.optString("type") == "Trailer") 4 else if (v.optString("type") == "Teaser") 2 else 0) +
                (if (v.optBoolean("official")) 1 else 0) +
                (if (v.optString("iso_639_1") == "pt") 2 else 0)
        return vids.filter { it.optString("type") == "Trailer" || it.optString("type") == "Teaser" }
            .maxByOrNull(::score)?.optString("key").orEmpty()
    }

    /** Classificação indicativa do Brasil: "L", "10", "12", "14", "16" ou "18". */
    private fun ageBr(d: JSONObject, series: Boolean): String {
        if (series) {
            val l = d.optJSONObject("content_ratings")?.optJSONArray("results") ?: return ""
            for (i in 0 until l.length()) l.getJSONObject(i).let { if (it.optString("iso_3166_1") == "BR") return it.optString("rating") }
            return ""
        }
        val l = d.optJSONObject("release_dates")?.optJSONArray("results") ?: return ""
        for (i in 0 until l.length()) {
            val c = l.getJSONObject(i)
            if (c.optString("iso_3166_1") != "BR") continue
            val rs = c.optJSONArray("release_dates") ?: continue
            for (j in 0 until rs.length()) rs.getJSONObject(j).optString("certification").takeIf { it.isNotBlank() }?.let { return it }
        }
        return ""
    }
}

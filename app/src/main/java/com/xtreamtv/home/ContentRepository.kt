package com.xtreamtv.home

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** Entrega as fileiras de cada aba, venha a lista de Xtream, link M3U ou arquivo M3U. */
class ContentRepository(private val ctx: Context, private val cfg: SourceConfig) {

    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val ua = cfg.userAgent.ifBlank { "Mozilla/5.0" }
        val req = chain.request()
        chain.proceed(if (req.header("User-Agent") != null) req else req.newBuilder().header("User-Agent", ua).build())
    }.build()

    private val xtream by lazy { XtreamApi(cfg.server, cfg.user, cfg.pass, http, hls = cfg.useHls) }
    private var m3u: List<M3uEntry>? = null

    suspend fun rows(tab: Int): List<HomeRow> =
        if (cfg.type == SourceType.XTREAM) when (tab) {
            0 -> xtream.liveRows(); 1 -> xtream.movieRows(); else -> xtream.seriesRows()
        } else m3uRows(tab)

    suspend fun episodes(ref: SeriesRef): List<Episode> = when {
        ref.episodes.isNotEmpty() -> ref.episodes
        cfg.type == SourceType.XTREAM -> xtream.seriesEpisodes(ref.seriesId)
        else -> m3uEpisodes(ref.seriesId)          // na M3U, seriesId é o nome da série
    }

    private suspend fun m3uEpisodes(title: String): List<Episode> =
        loadM3u().filter { it.kind == Kind.SERIES && M3uParser.seriesName(it.name) == title }.map {
            val (s, e) = M3uParser.seasonEpisode(it.name)
            Episode(s, e, it.name, StreamRef(it.url))
        }.sortedWith(compareBy({ it.season }, { it.number }))

    // ---------- M3U ----------
    private suspend fun loadM3u(): List<M3uEntry> {
        m3u?.let { return it }
        val text = withContext(Dispatchers.IO) {
            if (cfg.type == SourceType.M3U_FILE) {
                ctx.contentResolver.openInputStream(Uri.parse(cfg.m3uFileUri))!!
                    .bufferedReader().use { it.readText() }
            } else {
                http.newCall(Request.Builder().url(cfg.m3uUrl).build()).execute()
                    .use { it.body?.string().orEmpty() }
            }
        }
        return M3uParser.parse(text).also { m3u = it }
    }

    private suspend fun m3uRows(tab: Int): List<HomeRow> {
        val kind = when (tab) { 0 -> Kind.LIVE; 1 -> Kind.MOVIE; else -> Kind.SERIES }
        val entries = loadM3u().filter { it.kind == kind }
        return entries.groupBy { it.group }.map { (group, list) ->
            val items = if (kind == Kind.SERIES) seriesItems(list, group) else list.map {
                HomeItem(id = it.url, title = it.name, subtitle = group, imageUrl = it.logo,
                    payload = StreamRef(it.url))
            }
            HomeRow(group, "", RowStyle.POSTER, items)
        }.sortedBy { it.title }
    }

    /** Junta os episódios soltos da M3U em um pôster por série. */
    private fun seriesItems(list: List<M3uEntry>, group: String): List<HomeItem> =
        list.groupBy { M3uParser.seriesName(it.name) }.map { (title, eps) ->
            val episodes = eps.map {
                val (s, e) = M3uParser.seasonEpisode(it.name)
                Episode(s, e, it.name, StreamRef(it.url))
            }.sortedWith(compareBy({ it.season }, { it.number }))
            HomeItem(id = title, title = title, subtitle = group, imageUrl = eps.first().logo,
                isSeries = true, payload = SeriesRef(title, episodes))
        }
}

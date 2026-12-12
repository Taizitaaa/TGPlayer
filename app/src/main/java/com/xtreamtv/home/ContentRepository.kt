package com.xtreamtv.home

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Entrega as fileiras de cada aba, venha a lista de Xtream, link M3U ou arquivo M3U. */
class ContentRepository(private val ctx: Context, private val cfg: SourceConfig) {

    // catálogo por aba, em memória: voltar do player ou trocar de aba não refaz rede nem parsing
    private val rowsCache = java.util.concurrent.ConcurrentHashMap<Int, List<HomeRow>>()
    fun isCached(tab: Int) = rowsCache.containsKey(tab)

    private val http = OkHttpClient.Builder()
        // painéis IPTV demoram para montar listas grandes: 10s de leitura (padrão) estoura à toa
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS)
        .addInterceptor { chain ->
        val ua = cfg.userAgent.ifBlank { "Mozilla/5.0" }
        val req = chain.request()
        chain.proceed(if (req.header("User-Agent") != null) req else req.newBuilder().header("User-Agent", ua).build())
    }.build()

    /** Quanto de cada aba já carregou (0..100): 0 Ao vivo, 1 Filmes, 2 Séries. */
    private val _progress = MutableStateFlow(mapOf(0 to 0, 1 to 0, 2 to 0))
    val progress: StateFlow<Map<Int, Int>> = _progress

    private fun setProgress(tab: Int, pct: Int) =
        _progress.update { it + (tab to maxOf(it[tab] ?: 0, pct.coerceIn(0, 100))) }

    private fun tabOfAction(a: String) = when (a) {
        "get_live_streams" -> 0; "get_vod_streams" -> 1; "get_series" -> 2; else -> null
    }

    private val xtream by lazy {
        // TV de 2 GB: lê uma lista grande por vez em vez de montar as três ao mesmo tempo
        XtreamApi(cfg.server, cfg.user, cfg.pass, http, hls = cfg.useHls, cacheDir = ctx.cacheDir,
            serialParse = Perf.lowRam(ctx)).also { api ->
            api.onProgress = { action, pct -> tabOfAction(action)?.let { setProgress(it, pct) } }
        }
    }
    @Volatile private var m3u: List<M3uEntry>? = null
    private val m3uLock = Mutex()
    private var m3uEpgUrls: List<String> = emptyList()
    private var xmltv: Map<String, List<Programme>>? = null
    private val epgLock = Mutex()
    private val shortEpgCache = HashMap<String, Pair<Long, EpgNow?>>()
    private val scheduleCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<Programme>>>()

    /** Agora/depois de um canal ao vivo. Xtream: consulta curta por canal; M3U: guia XMLTV da lista. */
    suspend fun nowNext(ref: StreamRef): EpgNow? {
        if (ref.epgId.isBlank()) return null
        return try {
            if (cfg.type == SourceType.XTREAM) {
                shortEpgCache[ref.epgId]?.takeIf { System.currentTimeMillis() - it.first < 5 * 60_000L }
                    ?.let { return it.second }
                val e = EpgNow.from(xtream.shortEpg(ref.epgId))
                shortEpgCache[ref.epgId] = System.currentTimeMillis() to e
                e
            } else {
                if (m3uEpgUrls.isEmpty()) loadM3u()         // garante os endereços do guia (já vêm da cópia salva)
                val map = epgLock.withLock {
                    // NonCancellable: se quem pediu desistir (tempo), o guia termina de baixar e fica guardado para os demais
                    xmltv ?: withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                        Xmltv.load(m3uEpgUrls, http, ctx.cacheDir)
                    }.also { xmltv = it }
                }
                map[ref.epgId.lowercase()]?.let { EpgNow.from(it) }
            }
        } catch (e: Exception) { null }
    }

    /** Próximos programas de um canal (para a lista "Programação"). */
    suspend fun schedule(ref: StreamRef): List<Programme> {
        if (ref.epgId.isBlank()) return emptyList()
        scheduleCache[ref.epgId]?.takeIf { System.currentTimeMillis() - it.first < 5 * 60_000L }
            ?.let { c -> return c.second.filter { it.stopMs > System.currentTimeMillis() } }
        return try {
            if (cfg.type == SourceType.XTREAM) xtream.shortEpg(ref.epgId, 12)
            else {
                nowNext(ref)                               // garante o guia carregado
                xmltv?.get(ref.epgId.lowercase()).orEmpty()
            }.sortedBy { it.startMs }.filter { it.stopMs > System.currentTimeMillis() }
                .also { if (it.isNotEmpty()) scheduleCache[ref.epgId] = System.currentTimeMillis() to it }
        } catch (e: Exception) { emptyList() }
    }

    /** Detalhes de um filme (só Xtream; o id vem do endereço /movie/usuário/senha/ID.ext). */
    suspend fun vodInfo(streamUrl: String, title: String = ""): VodInfo? {
        val id = if (cfg.type == SourceType.XTREAM)
            Regex("/movie/[^/]+/[^/]+/(\\d+)\\.").find(streamUrl)?.groupValues?.get(1) else null
        val base = if (id == null) null else try { xtream.vodInfo(id) } catch (e: Exception) { null }
        return Tmdb.enrich(base, title, isSeries = false)      // o TMDB completa o que o servidor não trouxe
    }

    /** Detalhes de uma série (só Xtream). */
    suspend fun seriesInfo(ref: SeriesRef, title: String = ""): VodInfo? {
        val base = if (cfg.type != SourceType.XTREAM) null else try { xtream.seriesInfo(ref.seriesId) } catch (e: Exception) { null }
        return Tmdb.enrich(base, title, isSeries = true)
    }

    // carregamentos em andamento: quem pede a mesma aba (clique ou pré-carga) espera o mesmo trabalho
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val pending = HashMap<Int, Deferred<List<HomeRow>>>()
    private val refreshLock = Mutex()

    private suspend fun build(tab: Int, staleOk: Boolean): List<HomeRow> = sortLive(tab, dedupe(tab,
        if (cfg.type == SourceType.XTREAM) when (tab) {
            0 -> xtream.liveRows(staleOk); 1 -> xtream.movieRows(staleOk); else -> xtream.seriesRows(staleOk)
        } else m3uRows(tab)))

    /** Categorias de canais em ordem alfabética (sem diferenciar maiúsculas, acentos nem símbolos no começo). */
    private fun sortLive(tab: Int, rows: List<HomeRow>): List<HomeRow> {
        if (tab != 0) return rows
        val coll = java.text.Collator.getInstance(java.util.Locale("pt", "BR")).apply { strength = java.text.Collator.PRIMARY }
        fun key(r: HomeRow) = listOf(r.title, r.highlight).filter { it.isNotBlank() }.joinToString(" ")
            .trimStart { !it.isLetterOrDigit() }
        return rows.sortedWith { a, b -> coll.compare(key(a), key(b)) }
    }

    /** Listas IPTV repetem o mesmo filme/série (ids diferentes, mesmo título): mostra uma vez por fileira. */
    private fun dedupe(tab: Int, rows: List<HomeRow>): List<HomeRow> {
        if (tab == 0) return rows                       // canais: o mesmo nome pode ser outra qualidade/stream
        return rows.map { r ->
            val seen = HashSet<String>()
            r.copy(items = r.items.filter { seen.add(titleKey(it.title).ifEmpty { it.id }) })
        }.filter { it.items.isNotEmpty() }
    }

    suspend fun rows(tab: Int): List<HomeRow> {
        rowsCache[tab]?.let { return it }
        val job = synchronized(pending) {
            pending.getOrPut(tab) {
                scope.async {
                    try {
                        // 1) cópia salva da última vez: abre na hora, sem rede e sem interpretar a lista de novo
                        val saved = withContext(Dispatchers.IO) { CatalogStore.load(ctx, cfg, tab) }
                        if (saved != null) {
                            if (m3uEpgUrls.isEmpty() && saved.extras.isNotEmpty()) m3uEpgUrls = saved.extras
                            val sorted = sortLive(tab, saved.rows)
                            rowsCache[tab] = sorted
                            setProgress(tab, 100)
                            refreshInBackground(tab, saved.savedAt)
                            return@async sorted
                        }
                        // 2) primeira vez (ou cópia perdida): carrega e já guarda para a próxima abertura
                        val r = build(tab, staleOk = true)
                        setProgress(tab, 100)
                        if (r.isNotEmpty()) { rowsCache[tab] = r; saveCatalog(tab, r) }
                        refreshInBackground(tab, JUST_BUILT)
                        r
                    } finally {
                        synchronized(pending) { pending.remove(tab) }
                    }
                }
            }
        }
        return job.await()          // se a tela sair, o carregamento continua e deixa tudo pronto
    }

    private suspend fun saveCatalog(tab: Int, rows: List<HomeRow>) = withContext(Dispatchers.IO) {
        CatalogStore.save(ctx, cfg, tab, rows, if (cfg.type == SourceType.XTREAM) emptyList() else m3uEpgUrls)
    }

    /**
     * Atualiza a lista em segundo plano, sem a pessoa perceber. Xtream: quando o cache de rede venceu;
     * M3U: a cada [M3U_TTL_MS]. A tela já aberta não muda; a próxima visita usa a versão nova.
     */
    private fun refreshInBackground(tab: Int, savedAt: Long) {
        when (cfg.type) {
            SourceType.XTREAM -> {
                val action = when (tab) { 0 -> "get_live_streams"; 1 -> "get_vod_streams"; else -> "get_series" }
                if (xtream.isFresh(action)) return
            }
            else -> if (savedAt == JUST_BUILT || System.currentTimeMillis() - savedAt < M3U_TTL_MS) return
        }
        scope.launch {
            kotlinx.coroutines.delay(REFRESH_DELAY_MS)       // deixa a tela abrir e a rede livre antes de baixar listas grandes de novo
            refreshLock.withLock {
                val fresh = runCatching { build(tab, staleOk = false) }.getOrNull()
                if (!fresh.isNullOrEmpty()) { rowsCache[tab] = fresh; saveCatalog(tab, fresh) }
            }
        }
    }

    /**
     * Para o WorkManager: baixa de novo as três abas (uma por vez, para não estourar a memória da TV)
     * e guarda no disco. Devolve false se alguma aba falhou (o WorkManager tenta de novo mais tarde).
     */
    suspend fun refreshAll(): Boolean {
        var ok = true
        for (tab in intArrayOf(1, 2, 0)) {
            val fresh = runCatching { refreshLock.withLock { build(tab, staleOk = false) } }.getOrNull()
            if (fresh.isNullOrEmpty()) { ok = false; continue }
            rowsCache[tab] = fresh
            saveCatalog(tab, fresh)
        }
        return ok
    }

    /** Carrega as outras abas enquanto a pessoa navega, para a troca de aba ser instantânea. */
    fun prefetch(vararg tabs: Int) {
        scope.launch {
            kotlinx.coroutines.delay(PREFETCH_DELAY_MS)      // primeiro a tela atual; as outras abas depois
            for (t in tabs) runCatching { rows(t) }
        }
    }

    private companion object {
        const val PREFETCH_DELAY_MS = 4_000L
        const val REFRESH_DELAY_MS = 20_000L
        const val M3U_TTL_MS = 6 * 60 * 60 * 1000L           // lista M3U: confere de novo a cada 6 horas
        const val JUST_BUILT = -1L
    }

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
        return m3uLock.withLock {
            m3u ?: run {
                for (t in 0..2) setProgress(t, 10)
                readM3u().also { m3u = it; for (t in 0..2) setProgress(t, 80) }   // uma leitura só, mesmo com pré-carga
            }
        }
    }

    private suspend fun readM3u(): List<M3uEntry> {
        // lê e interpreta linha a linha (sem carregar a lista inteira como um String gigante)
        val entries = withContext(Dispatchers.IO) {
            if (cfg.type == SourceType.M3U_FILE) {
                ctx.contentResolver.openInputStream(Uri.parse(cfg.m3uFileUri))!!
                    .bufferedReader().use { M3uParser.parse(it.lineSequence(), ::onM3uHeader) }
            } else {
                http.newCall(Request.Builder().url(cfg.m3uUrl).build()).execute().use { r ->
                    val src = r.body?.source() ?: return@use emptyList()
                    generateSequence { src.readUtf8Line() }.let { M3uParser.parse(it, ::onM3uHeader) }
                }
            }
        }
        return entries
    }

    private fun onM3uHeader(line: String) { m3uEpgUrls = M3uParser.epgUrls(line) }

    private suspend fun m3uRows(tab: Int): List<HomeRow> {
        val kind = when (tab) { 0 -> Kind.LIVE; 1 -> Kind.MOVIE; else -> Kind.SERIES }
        val entries = loadM3u().filter { it.kind == kind }
        return entries.groupBy { it.group }.map { (group, list) ->
            val items = if (kind == Kind.SERIES) seriesItems(list, group) else list.map {
                HomeItem(id = it.url, title = if (kind == Kind.LIVE) it.name else stripAgeTag(it.name), subtitle = group, imageUrl = it.logo,
                    payload = StreamRef(it.url, it.tvgId.orEmpty()))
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
            HomeItem(id = title, title = stripAgeTag(title), subtitle = group, imageUrl = eps.first().logo,
                isSeries = true, payload = SeriesRef(title, episodes))
        }
}

/** Título sem acento, caixa e pontuação: "Ação  Total!" e "acao total" contam como o mesmo. */
internal fun titleKey(t: String) = java.text.Normalizer.normalize(t, java.text.Normalizer.Form.NFD)
    .replace(ACCENTS, "").lowercase().replace(NON_ALNUM, "")

// compiladas uma vez só: antes um Regex novo era criado a cada título (dezenas de milhares por aba)
private val ACCENTS = Regex("\\p{Mn}+")
private val NON_ALNUM = Regex("[^a-z0-9]+")

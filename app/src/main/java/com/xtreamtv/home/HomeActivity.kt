package com.xtreamtv.home

import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import coil3.dispose
import coil3.load
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.crossfade
import com.xtreamtv.R
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.util.Date
import java.util.Locale

/**
 * Tela inicial. Copie o corpo para a sua MainActivity.
 * Sem lista configurada, mostra um aviso e o botão para adicionar (opcional); a SourceActivity abre só se a pessoa quiser.
 */
class HomeActivity : AppCompatActivity() {

    private lateinit var rowsList: RecyclerView
    private lateinit var catList: RecyclerView
    private lateinit var gridList: RecyclerView
    private var rows: List<HomeRow> = emptyList()
    private var catAdapter: CategoryAdapter? = null
    private var catIndex = 0      // 0 = Todos; n = rows[n-1]
    private lateinit var tabs: List<View>
    private lateinit var store: SourceStore
    private lateinit var history: WatchHistory
    private var repo: ContentRepository? = null
    private var loadedCfg: SourceConfig? = null
    private var loadedProfile: String? = null
    private var currentTab = -1   // 0 Ao Vivo, 1 Filmes, 2 Séries, 3 Início (destaque + fileiras)
    private lateinit var live: LivePanel
    private lateinit var rowsAdapter: RecyclerView.Adapter<*>
    private lateinit var gridAdapter: PosterAdapter
    private val uiHandler = Handler(Looper.getMainLooper())
    private var epgJob: kotlinx.coroutines.Job? = null
    private var pendingFocus: HomeItem? = null
    private var shownFocus: HomeItem? = null
    private var infoJob: kotlinx.coroutines.Job? = null
    private val prefs by lazy { PlayerPrefs(this) }
    private val detailCast by lazy { CastStrip(findViewById(R.id.detailCast)) }

    private val applyFocus = Runnable {
        val item = pendingFocus ?: return@Runnable
        if (item === shownFocus) return@Runnable
        shownFocus = item
        if (currentTab == 1 || currentTab == 2) return@Runnable    // Filmes/Séries: só a grade de pôsteres, sem painel de sinopse
        findViewById<TextView>(R.id.txtGenres).text = item.subtitle
        findViewById<TextView>(R.id.txtTitle).text = item.title
        // sinopse e elenco: o que o item já traz agora; o resto chega do servidor/TMDB quando o foco assenta
        findViewById<TextView>(R.id.txtDesc).text = item.description.takeIf { !it.startsWith("Nota ") }.orEmpty()
        detailCast.bind(emptyList(), false)
        // Filmes/Séries: o banner grande vem com as informações; até lá a área fica limpa (sem o pôster/card
        // aparecendo antes). Canais ao vivo: o logo do canal entra na hora.
        if (currentTab == 1 || currentTab == 2) clearDetailImage() else showDetailImage(item.imageUrl)
        // guia de programação (EPG) dos canais ao vivo
        epgJob?.cancel()
        infoJob?.cancel()
        val ref = item.payload as? StreamRef
        if (currentTab == 0 && ref != null && ref.epgId.isNotBlank()) {
            epgJob = lifecycleScope.launch {
                val epg = repo?.nowNext(ref) ?: return@launch
                if (shownFocus === item) findViewById<TextView>(R.id.txtDesc).text = epg.text()
            }
        } else if (currentTab == 1 || currentTab == 2) {
            infoJob = lifecycleScope.launch {
                kotlinx.coroutines.delay(350)            // passagem rápida pelos cards não dispara rede
                Synopsis.request(repo, item) { info ->
                    if (shownFocus !== item) return@request
                    if (info == null) {                       // sem informações do servidor: aí sim usa o pôster
                        showDetailImage(item.imageUrl)
                        return@request
                    }
                    findViewById<TextView>(R.id.txtGenres).text =
                        listOfNotNull(item.subtitle.takeIf { it.isNotBlank() }, Synopsis.meta(info).takeIf { it.isNotBlank() }).joinToString("  ·  ")
                    findViewById<TextView>(R.id.txtDesc).text =
                        info.plot.ifBlank { item.description.takeIf { !it.startsWith("Nota ") }.orEmpty().ifBlank { "Sem sinopse disponível." } }
                    detailCast.bind(CastStrip.membersOf(info), prefs.showCast)
                    showDetailImage(info.backdrop.ifBlank { item.imageUrl })
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        store = SourceStore(this)
        history = WatchHistory(this)
        live = LivePanel(this, findViewById(R.id.livePanel))
        live.onHidden = { categoryHidden ->
            if (categoryHidden) catIndex = 0
            refocusLive = true
            loadRows(0)
        }
        rowsList = findViewById(R.id.rowsList)
        rowsList.layoutManager = LinearLayoutManager(this)
        rowsList.setHasFixedSize(true)
        rowsList.setItemViewCacheSize(3)

        catList = findViewById(R.id.catList)
        catList.layoutManager = LinearLayoutManager(this)
        catList.setHasFixedSize(true)
        (catList.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false

        gridList = findViewById(R.id.gridList)
        val catCols = catalogColumns()
        gridList.layoutManager = GridLayoutManager(this, catCols)
        gridList.setHasFixedSize(true)
        gridList.setItemViewCacheSize(12)
        gridList.recycledViewPool.setMaxRecycledViews(0, 36)
        gridAdapter = PosterAdapter(RowStyle.POSTER, ::onItemFocused, ::onItemClicked, spanCount = catCols)
        gridList.adapter = gridAdapter
        val gap = (4 * resources.displayMetrics.density).toInt()   // o espaço vertical do card já vem da margem dele
        gridList.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
                outRect.bottom = gap
            }
        })

        // lista de categorias escondida: aparece quando o foco entra nela e some quando volta ao conteúdo
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            if (now == null) return@addOnGlobalFocusChangeListener
            if (isInside(now, catList)) showCats() else hideCats()
            onHeroFocus(isInside(now, heroBox))
        }

        tabs = listOf(R.id.tabLive, R.id.tabMovies, R.id.tabSeries, R.id.btnHome).map { findViewById<View>(it) }
        tabs.forEachIndexed { i, t ->
            t.setOnClickListener { selectTab(i) }
            t.setOnFocusChangeListener { _, focused -> if (focused) selectTab(i) }
        }

        setupHero()

        // Lupa = buscar canais, filmes e séries
        findViewById<View>(R.id.btnSearch).setOnClickListener {
            if (repo == null) Toast.makeText(this, "Adicione uma lista para buscar.", Toast.LENGTH_SHORT).show()
            else startActivity(Intent(this, SearchActivity::class.java))
        }

        // Perfil = voltar à escolha de perfil
        findViewById<View>(R.id.btnProfile).setOnClickListener {
            startActivity(Intent(this, ProfileActivity::class.java).putExtra("switch", true))
        }

        // Engrenagem = Configurações (TMDB, lista, atualização); segurar o OK = procurar atualização do app
        findViewById<View>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<View>(R.id.btnAddList).setOnClickListener {
            startActivity(Intent(this, SourceActivity::class.java))
        }
        findViewById<View>(R.id.btnSettings).setOnLongClickListener {
            Updater.check(this, manual = true); true
        }
        // verificar atualização pode esperar: não disputa CPU/rede com a abertura da Home
        uiHandler.postDelayed({ if (!isFinishing && !isDestroyed) Updater.check(this) }, 6_000L)

        // Voltar sobe um nível por vez: categorias -> conteúdo -> abas -> Canais -> sair
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val f = currentFocus
                when {
                    f != null && isInside(f, catList) ->
                        if (currentTab == 0) live.focusList()
                        else (if (gridList.visibility == View.VISIBLE) gridList else rowsList).requestFocus()
                    f != null && (inContent(f) || isInside(f, heroBox)) -> tabs.getOrNull(currentTab)?.requestFocus()
                    currentTab != HOME -> tabs[HOME].requestFocus()   // o foco na aba abre o Início
                    else -> { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
                }
            }
        })
    }

    /** Aparece suavemente (troca de aba/categoria sem "piscar"). */
    private fun fadeIn(v: View) {
        v.animate().cancel()
        v.alpha = 0f
        v.animate().alpha(1f).setDuration(180).start()
    }

    // ---------- Início: destaque principal ----------
    private val heroBox by lazy { findViewById<View>(R.id.heroBox) }
    private var heroItems: List<HomeItem> = emptyList()
    private var heroIndex = 0
    private val heroInfos = HashMap<String, VodInfo?>()
    private val heroBackdrops = LinkedHashMap<String, String>()   // banners já conhecidos (também em disco): destaque instantâneo ao abrir
    private val heroInfoDone = HashSet<String>()            // itens cujas informações já terminaram de chegar (com ou sem sucesso)
    private val heroTick = object : Runnable {
        override fun run() {
            if (currentTab == HOME && heroItems.size > 1 && !(trailer.isActive && trailerPlaying))
                showHero((heroIndex + 1) % heroItems.size)
            uiHandler.postDelayed(this, HERO_MS)
        }
    }

    private val trailer by lazy { HeroTrailer(findViewById(R.id.heroMedia), 1) }   // 0 = imagem, 1 = trailer, depois os degradês
    private val trailerStart = Runnable { startTrailer() }
    private var heroFocused = false

    private fun setupHero() {
        findViewById<View>(R.id.heroPlay).setOnClickListener {
            val item = heroItems.getOrNull(heroIndex) ?: return@setOnClickListener
            val ref = item.payload as? StreamRef
            if (ref != null) {                               // filme: toca direto
                PlaybackQueue.set(emptyList(), -1, repo)
                play(item, ref.url, 0L, 1)
            } else onItemClicked(item)                       // série: vai para os episódios
        }
        findViewById<View>(R.id.heroInfo).setOnClickListener {
            heroItems.getOrNull(heroIndex)?.let(::onItemClicked)
        }
        // "direita" em Detalhes passa para o próximo destaque (enquanto o foco está aqui o automático para)
        findViewById<View>(R.id.heroInfo).setOnKeyListener { _, code, ev ->
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT && ev.action == KeyEvent.ACTION_DOWN && heroItems.size > 1) {
                showHero((heroIndex + 1) % heroItems.size); true
            } else false
        }
        trailer.onPlaying = {
            trailerPlaying = true
            uiHandler.removeCallbacks(trailerTimeout)
            heroHint(null)
        }
        trailer.onFailed = { heroHint("Trailer indisponível (o dono do vídeo não permite exibir aqui).") }
    }


    private fun onHeroFocus(inHero: Boolean) {
        if (inHero == heroFocused) return
        heroFocused = inHero
        if (inHero) {
            scheduleTrailer()                                // o carrossel continua passando; só pausa enquanto o trailer toca
        } else {
            stopTrailer()
            if (currentTab == HOME) startHeroTicker()
        }
    }

    private fun scheduleTrailer() {
        uiHandler.removeCallbacks(trailerStart)
        if (heroFocused) uiHandler.postDelayed(trailerStart, TRAILER_DELAY_MS)
    }

    private fun startTrailer() {
        if (Perf.lowRam(this)) return          // TV de 2 GB: o WebView do trailer pesa demais; fica só a imagem
        if (!heroFocused || currentTab != HOME) return
        val item = heroItems.getOrNull(heroIndex) ?: return
        val info = heroInfos[heroKey(item)]
        val id = info?.trailer.orEmpty()
        when {
            id.isNotBlank() -> {
                heroHint("Carregando trailer…")
                trailer.play(id)
                uiHandler.removeCallbacks(trailerTimeout)
                uiHandler.postDelayed(trailerTimeout, TRAILER_TIMEOUT_MS)
            }
            // sem trailer: diz o motivo em vez de ficar parado sem explicação
            info != null -> heroHint(
                if (Tmdb.enabled) "Sem trailer disponível para este título."
                else "A lista não traz trailer. Coloque a chave do TMDB em Configurações (engrenagem) para ver trailers."
            )
            !Tmdb.enabled && !heroInfos.containsKey(heroKey(item)) -> Unit      // ainda pedindo as informações
            else -> Unit
        }
    }

    private val trailerTimeout = Runnable {
        if (heroFocused && trailer.isActive && !trailerPlaying) heroHint("Trailer indisponível (o YouTube não liberou este vídeo).")
    }
    private var trailerPlaying = false

    private fun heroHint(text: String?) {
        findViewById<TextView>(R.id.heroHint).apply {
            this.text = text.orEmpty()
            visibility = if (text.isNullOrBlank()) View.GONE else View.VISIBLE
        }
    }

    private fun stopTrailer() {
        uiHandler.removeCallbacks(trailerTimeout)
        trailerPlaying = false
        heroHint(null)
        uiHandler.removeCallbacks(trailerStart)
        if (trailer.isActive) trailer.stop()
    }

    private fun startHeroTicker() {
        uiHandler.removeCallbacks(heroTick)
        if (heroItems.size > 1) uiHandler.postDelayed(heroTick, HERO_MS)
    }

    private fun stopHeroTicker() = uiHandler.removeCallbacks(heroTick)

    private fun heroKey(it: HomeItem) = (if (it.isSeries) "s" else "m") + it.id

    private fun setHero(items: List<HomeItem>) {
        heroItems = items
        heroIndex = -1
        val dots = findViewById<android.widget.LinearLayout>(R.id.heroDots)
        dots.removeAllViews()
        val d = resources.displayMetrics.density
        items.forEach { _ ->
            dots.addView(View(this).apply {
                setBackgroundResource(R.drawable.bg_dot)
                layoutParams = android.widget.LinearLayout.LayoutParams((6 * d).toInt(), (6 * d).toInt()).apply { marginStart = (5 * d).toInt() }
            })
        }
        if (items.isEmpty()) { heroBox.visibility = View.GONE; return }
        heroBox.visibility = View.VISIBLE
        showHero(0)
        startHeroTicker()
    }

    private fun showHero(i: Int) {
        val item = heroItems.getOrNull(i) ?: return
        heroIndex = i
        val key = heroKey(item)
        stopTrailer()                                       // trocou de item: o trailer anterior sai
        findViewById<TextView>(R.id.heroTag).text = if (item.isSeries) "SÉRIE" else "FILME"
        findViewById<TextView>(R.id.heroTitle).text = item.title
        findViewById<TextView>(R.id.heroPlay).text = if (item.isSeries) "\u25B6  Ver episódios" else "\u25B6  Assistir"
        bindHero(item, if (heroInfos.containsKey(key)) heroInfos[key] else null)
        // pontinhos: o atual fica mais largo e brilhante
        val dots = findViewById<android.widget.LinearLayout>(R.id.heroDots)
        for (k in 0 until dots.childCount) {
            val v = dots.getChildAt(k)
            val on = k == i
            v.animate().alpha(if (on) 1f else 0.35f).setDuration(200).start()
            v.layoutParams = v.layoutParams.apply { width = ((if (on) 16 else 6) * resources.displayMetrics.density).toInt() }
        }
        if (!heroInfos.containsKey(key)) {
            heroInfos[key] = null                           // já pedido: evita repetir
            val r = repo ?: return
            lifecycleScope.launch {
                val info = when (val p = item.payload) {
                    is SeriesRef -> r.seriesInfo(p, item.title)
                    is StreamRef -> r.vodInfo(p.url, item.title)
                    else -> null
                }
                heroInfos[key] = info
                heroInfoDone.add(key)
                val bd = info?.backdrop?.takeIf { it.isNotBlank() }
                val cfgNow = loadedCfg
                if (bd != null && cfgNow != null && heroBackdrops[key] != bd) {
                    heroBackdrops.remove(key); heroBackdrops[key] = bd
                    while (heroBackdrops.size > 60) heroBackdrops.remove(heroBackdrops.keys.first())
                    val copy = LinkedHashMap(heroBackdrops); val prof = loadedProfile
                    lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) { HomeSnapshot.saveBackdrops(this@HomeActivity, cfgNow, prof, copy) }
                }
                if (heroItems.getOrNull(heroIndex)?.let(::heroKey) == key) {
                    bindHero(item, info)                    // sem informações: bindHero cai no pôster
                    if (info != null) scheduleTrailer()     // as informações (e o trailer) chegaram com o foco já aqui
                }
            }
        } else scheduleTrailer()
    }

    private var detailImageUrl: String? = null

    /** Limpa a imagem do painel (e cancela o pedido em andamento, para a anterior não aparecer atrasada). */
    private fun clearDetailImage() {
        val iv = findViewById<ImageView>(R.id.detailImage)
        iv.dispose()
        iv.setImageDrawable(null)
        detailImageUrl = null
    }

    /** Imagem do painel do topo (Filmes/Séries). Banner horizontal preenche a área; pôster vertical fica inteiro, à direita. */
    private fun showDetailImage(url: String?) {
        val iv = findViewById<ImageView>(R.id.detailImage)
        if (url.isNullOrBlank()) { detailImageUrl = null; iv.setImageDrawable(null); return }
        if (url == detailImageUrl) return
        detailImageUrl = url
        iv.load(url) {
            crossfade(500)
            listener(object : ImageRequest.Listener {
                override fun onSuccess(request: ImageRequest, result: SuccessResult) =
                    fitDetailImage(iv, result.image.width, result.image.height)
            })
        }
    }

    private fun fitDetailImage(iv: ImageView, imgW: Int, imgH: Int) {
        iv.post {
            val vw = iv.width.toFloat(); val vh = iv.height.toFloat()
            val dw = imgW.toFloat(); val dh = imgH.toFloat()
            if (vw <= 0f || vh <= 0f || dw <= 0f || dh <= 0f) return@post
            val m = android.graphics.Matrix()
            if (dw >= dh) {                                   // banner: preenche, corta mais embaixo que em cima
                val scale = maxOf(vw / dw, vh / dh)
                m.setScale(scale, scale)
                m.postTranslate((vw - dw * scale) / 2f, (vh - dh * scale) * 0.2f)
            } else {                                          // pôster: altura toda, encostado na direita
                val scale = vh / dh
                m.setScale(scale, scale)
                m.postTranslate(vw - dw * scale - 24f * iv.resources.displayMetrics.density, 0f)
            }
            iv.imageMatrix = m
            if (dw >= dh) BackdropFx.start(iv) else BackdropFx.stop(iv)   // zoom só no banner, não no pôster
        }
    }

    private fun bindHero(item: HomeItem, info: VodInfo?) {
        // categoria · ano · temporadas (ou duração) · nota
        val category = (info?.genre?.takeIf { it.isNotBlank() } ?: item.subtitle).split(",", "/").first().trim()
        val seasons = info?.seasons?.takeIf { it > 0 }?.let { if (it == 1) "1 temporada" else "$it temporadas" }
        val meta = listOfNotNull(
            category.takeIf { it.isNotBlank() },
            info?.year?.takeIf { it.isNotBlank() },
            seasons ?: info?.duration?.takeIf { it.isNotBlank() },
            info?.rating?.takeIf { it.isNotBlank() }?.let { "★ $it" }
        ).joinToString("  ·  ")
        findViewById<TextView>(R.id.heroMeta).text = meta
        findViewById<TextView>(R.id.heroAge).apply {
            val age = info?.ageRating?.trim().orEmpty().takeUnless { it.equals("L", ignoreCase = true) }.orEmpty()   // "L" (livre) não aparece
            text = if (age.all(Char::isDigit) && age != "0") "$age+" else age
            visibility = if (age.isBlank()) View.GONE else View.VISIBLE
        }
        // etiquetas: novo = entrou no catálogo nos últimos 30 dias; popular = nota alta
        val isNew = item.added > 0 && System.currentTimeMillis() / 1000 - item.added < NEW_DAYS * 86400L
        val score = info?.rating?.replace(',', '.')?.toDoubleOrNull() ?: 0.0
        findViewById<View>(R.id.heroTagNew).visibility = if (isNew) View.VISIBLE else View.GONE
        findViewById<View>(R.id.heroTagPop).visibility = if (score >= POPULAR_SCORE) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.heroDesc).text =
            info?.plot?.takeIf { it.isNotBlank() } ?: item.description
        val iv = findViewById<ImageView>(R.id.heroImage)
        iv.scaleType = ImageView.ScaleType.MATRIX
        // banner grande: se as informações ainda não chegaram, não mostra o pôster (card) no lugar; a imagem
        // fica limpa e o banner entra com fade. Só cai no pôster se as informações chegaram sem banner.
        val backdrop = info?.backdrop?.takeIf { it.isNotBlank() } ?: heroBackdrops[heroKey(item)]
        val img = backdrop ?: if (info != null || heroKey(item) in heroInfoDone) item.imageUrl else null
        if (img == null) {
            iv.dispose()
            iv.setImageDrawable(null)
            return
        }
        iv.load(img) {
            crossfade(700)
            listener(object : ImageRequest.Listener {
                override fun onSuccess(request: ImageRequest, result: SuccessResult) =
                    fitHeroImage(iv, result.image.width, result.image.height)
            })
        }
    }

    /**
     * Preenche toda a área da imagem (sem faixas nas bordas). Quando precisa cortar na altura, corta
     * mais embaixo do que em cima, para não perder os rostos.
     */
    private fun fitHeroImage(iv: ImageView, imgW: Int, imgH: Int) {
        iv.post {
            val vw = iv.width.toFloat(); val vh = iv.height.toFloat()
            val dw = imgW.toFloat(); val dh = imgH.toFloat()
            if (vw <= 0f || vh <= 0f || dw <= 0f || dh <= 0f) return@post
            val scale = maxOf(vw / dw, vh / dh)
            val m = android.graphics.Matrix()
            m.setScale(scale, scale)
            m.postTranslate((vw - dw * scale) / 2f, (vh - dh * scale) * 0.2f)
            iv.imageMatrix = m
            BackdropFx.start(iv, durationMs = HERO_MS + 1_500L)     // zoom lento até o próximo destaque
        }
    }

    /** Início: destaque + fileiras (continuar assistindo, filmes e séries novos, algumas categorias). */
    private fun loadHome() {
        val r = repo ?: return
        val cfg = loadedCfg ?: return
        val profile = loadedProfile
        // Os arquivos da cópia são lidos FORA da thread principal (ou já vêm prontos do aquecimento feito na
        // tela de perfil): a Home desenha as barras na hora e as fileiras entram logo em seguida.
        lifecycleScope.launch {
            var snapshotShown = false
            val needSnap = !r.isCached(1) || !r.isCached(2)
            val pre = Warmup.takeSnapshot(cfg, profile)
            val (snap, bd) = pre ?: kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                (if (needSnap) HomeSnapshot.load(this@HomeActivity, cfg, profile) else null) to
                    (if (heroBackdrops.isEmpty()) HomeSnapshot.loadBackdrops(this@HomeActivity, cfg, profile) else emptyMap())
            }
            if (cfg != loadedCfg) return@launch                      // a lista mudou enquanto lia
            if (heroBackdrops.isEmpty()) heroBackdrops.putAll(bd)
            // catálogo ainda não está em memória: mostra a cópia da última vez na hora e segue carregando
            if (snap != null && needSnap && currentTab == HOME && !(r.isCached(1) && r.isCached(2))) {
                applyHome(homeRows(snap.rows), snap.hero)
                snapshotShown = true
                findViewById<View>(R.id.loading).visibility = View.GONE
            }   // sem tela de "carregando": o catálogo chega em segundo plano
            loadHomeFull(r, cfg, profile, snapshotShown)
        }
    }

    private fun loadHomeFull(r: ContentRepository, cfg: SourceConfig, profile: String?, snapshotShown: Boolean) {
        lifecycleScope.launch {
            val (movies, series) = try {
                coroutineScope {
                    val m = async { runCatching { r.rows(1) }.getOrDefault(emptyList()).adultLast() }
                    val s = async { runCatching { r.rows(2) }.getOrDefault(emptyList()).adultLast() }
                    m.await() to s.await()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                Toast.makeText(this@HomeActivity, "Lista grande demais para a memória deste aparelho.", Toast.LENGTH_LONG).show()
                emptyList<HomeRow>() to emptyList<HomeRow>()
            }
            if (currentTab != HOME) return@launch
            findViewById<View>(R.id.loading).visibility = View.GONE
            if (movies.isEmpty() && series.isEmpty()) {
                if (!snapshotShown) {
                    Toast.makeText(this@HomeActivity, "Esta lista não tem filmes nem séries.", Toast.LENGTH_SHORT).show()
                    heroBox.visibility = View.GONE
                }
                return@launch
            }
            // destaque: alterna filmes e séries mais recentes
            val m = movies.firstOrNull { !isAdult(it.title) }?.items.orEmpty().filterNot { isAdult(it.subtitle) }.take(HERO_COUNT)
            val s = series.firstOrNull { !isAdult(it.title) }?.items.orEmpty().filterNot { isAdult(it.subtitle) }.take(HERO_COUNT)
            val mix = ArrayList<HomeItem>()
            for (k in 0 until maxOf(m.size, s.size)) { m.getOrNull(k)?.let { x -> mix.add(x) }; s.getOrNull(k)?.let { x -> mix.add(x) } }
            val hero = mix.filter { !it.imageUrl.isNullOrBlank() }.ifEmpty { mix }.take(HERO_COUNT * 2)

            val suggestions = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                HomeSuggestions.build(movies, series)
            }
            if (currentTab != HOME) return@launch
            val rows = homeRows(suggestions)

            // guarda a cópia para a próxima abertura (fora da thread principal)
            lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) { HomeSnapshot.save(this@HomeActivity, cfg, profile, suggestions, hero) }

            // se a pessoa já está navegando pela cópia, não troca a tela debaixo do foco dela
            val f = currentFocus
            val busy = snapshotShown && f != null && (isInside(f, rowsList) || isInside(f, heroBox))
            if (!busy) applyHome(rows, hero)
            else if (f != null && !isInside(f, rowsList)) showHomeRows(rows)
            r.prefetch(0)

            // "em alta" do TMDB: busca em segundo plano e troca as fileiras quando chegar (a tela não espera por isso)
            if (Tmdb.enabled) lifecycleScope.launch {
                val hotMovies = Tmdb.trending(isSeries = false)
                val hotSeries = Tmdb.trending(isSeries = true)
                if (hotMovies.isEmpty() && hotSeries.isEmpty()) return@launch
                val better = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { HomeSuggestions.build(movies, series) }
                val newRows = homeRows(better)
                if (currentTab != HOME || better.isEmpty() || newRows == homeShown) return@launch
                lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) { HomeSnapshot.save(this@HomeActivity, cfg, profile, better, hero) }
                val cur = currentFocus
                if (cur == null || !isInside(cur, rowsList)) showHomeRows(newRows)   // não troca a tela debaixo do foco da pessoa
            }
        }
    }

    /** Início com no máximo 3 fileiras: "Continuar assistindo" (se houver) vem primeiro e as sugestões completam. */
    private fun homeRows(suggestions: List<HomeRow>): List<HomeRow> =
        (listOfNotNull(resumeRow()) + suggestions).take(HomeSuggestions.ROWS)

    private fun resumeRow(): HomeRow? {
        val resume = history.row(1)?.items.orEmpty() + history.row(2)?.items.orEmpty()
        return if (resume.isEmpty()) null else HomeRow("Continuar", "assistindo", RowStyle.CARD, resume.take(20))
    }

    private fun applyHome(rows: List<HomeRow>, hero: List<HomeItem>) {
        showHomeRows(rows)
        val same = heroBox.visibility == View.VISIBLE && heroItems.isNotEmpty() &&
            heroItems.map(::heroKey) == hero.map(::heroKey)
        if (!same) { setHero(hero); fadeIn(heroBox) }      // mesmo destaque da cópia: não reinicia nem pisca
    }

    /** Mesmas fileiras e mesmos itens visíveis? Evita refazer a tela quando o catálogo completo só confirma a cópia. */
    private fun sameOnScreen(a: List<HomeRow>, b: List<HomeRow>, perSection: Int): Boolean {
        if (a.size != b.size) return false
        for (k in a.indices) {
            val x = a[k]; val y = b[k]
            if (x.title != y.title || x.highlight != y.highlight || x.style != y.style) return false
            val n = if (x.style == RowStyle.CARD) Int.MAX_VALUE else perSection
            if (x.items.take(n).map { it.id + it.isSeries } != y.items.take(n).map { it.id + it.isSeries }) return false
        }
        return true
    }

    private var homeAdapter: HomeGridAdapter? = null
    private var homeShown: List<HomeRow> = emptyList()

    /** Fileiras do Início. Voltar de um filme não pode jogar a pessoa de volta para o começo. */
    /** Filmes e Séries: 5 colunas, ou 6 quando a tela é larga o bastante (cards de ~140dp ou mais). */
    private fun catalogColumns(): Int {
        val d = resources.displayMetrics
        val usableDp = d.widthPixels / d.density - 16f - 32f      // menos a margem esquerda e as margens
        return (usableDp / 140f).toInt().coerceIn(5, 6)
    }

    /** Põe o rowsList em modo grade com [cols] colunas (ou volta ao modo lista se [cols] = 0). */
    private fun setRowsGrid(cols: Int, lookup: GridLayoutManager.SpanSizeLookup? = null) {
        val pad = if (cols > 0) (16 * resources.displayMetrics.density).toInt() else 0
        val lm = rowsList.layoutManager
        if (cols == 0) {
            if (lm == null || lm is GridLayoutManager) rowsList.layoutManager = LinearLayoutManager(this)
        } else {
            val g = if (lm is GridLayoutManager && lm.spanCount == cols) lm
                    else GridLayoutManager(this, cols).also { rowsList.layoutManager = it }
            g.spanSizeLookup = lookup ?: GridLayoutManager.DefaultSpanSizeLookup()
        }
        rowsList.setPadding(pad, rowsList.paddingTop, pad, rowsList.paddingBottom)
    }

    private fun showHomeRows(rows: List<HomeRow>) {
        this.rows = rows
        catAdapter = null
        catList.adapter = null
        gridList.visibility = View.GONE
        val onScreen = homeAdapter != null && rowsList.adapter === homeAdapter
        if (onScreen && rowsList.visibility == View.VISIBLE && sameOnScreen(rows, homeShown, catalogColumns() * 2)) {
            homeShown = rows
            return                                                                          // nada mudou na tela
        }
        val scroll = if (onScreen) rowsList.layoutManager?.onSaveInstanceState() else null
        val hadFocus = currentFocus?.let { isInside(it, rowsList) } == true
        homeShown = rows
        // Início: "Continuar assistindo" + sugestões em grade com as MESMAS colunas de Filmes e Séries
        // (5 ou 6, conforme a largura da tela), para os cards terem o mesmo tamanho nas três abas
        val cols = catalogColumns()
        val grid = HomeGridAdapter(rows, ::onItemFocused, ::onItemClicked, cols, perSection = cols * 2)
        setRowsGrid(cols, grid.spanLookup)
        homeAdapter = grid.also {
            rowsAdapter = it
            rowsList.adapter = it
        }
        scroll?.let { rowsList.layoutManager?.onRestoreInstanceState(it) }
        rowsList.visibility = View.VISIBLE
        fadeIn(rowsList)
        if (hadFocus) rowsList.post { if (currentFocus == null) recoverFocus() }
    }

    private companion object {
        const val HOME = 3
        const val HERO_MS = 8000L
        const val HERO_COUNT = 4
        const val TRAILER_TIMEOUT_MS = 12_000L
        const val TRAILER_DELAY_MS = 1200L     // espera o foco "assentar" antes de carregar o trailer
        const val NEW_DAYS = 30
        const val POPULAR_SCORE = 7.0
    }

    // ---------- lista de categorias que desliza para dentro ----------
    private fun isInside(v: View, parent: View): Boolean {
        var p: View? = v
        while (p != null) {
            if (p === parent) return true
            p = p.parent as? View
        }
        return false
    }

    private fun showCats() {
        if (catList.visibility == View.VISIBLE && catList.alpha == 1f) return
        catList.animate().cancel()
        if (catList.visibility != View.VISIBLE) {
            catList.alpha = 0f
            catList.translationX = -catList.width.coerceAtLeast(40).toFloat() / 3
            catList.visibility = View.VISIBLE
        }
        catList.animate().alpha(1f).translationX(0f).setDuration(160).start()
    }

    private fun hideCats() {
        if (catList.visibility != View.VISIBLE) return
        catList.animate().cancel()
        catList.visibility = View.GONE          // some na hora: nada de foco "preso" numa lista que está indo embora
    }

    /** Abre a lista e põe o foco na categoria atual. */
    private fun openCats() {
        if (catAdapter == null) return
        showCats()
        fun focus(tries: Int) {
            val v = (catList.layoutManager as? LinearLayoutManager)?.findViewByPosition(catIndex)
            if (v != null) v.requestFocus()
            else if (tries > 0) { catList.scrollToPosition(catIndex); catList.postDelayed({ focus(tries - 1) }, 40) }
        }
        catList.post { focus(5) }
    }

    private fun inContent(v: View) = isInside(v, rowsList) || isInside(v, gridList) || live.contains(v)

    private fun isDpad(code: Int) = code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT ||
        code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_DPAD_CENTER

    /** Devolve o foco a algo que exista na tela: o conteúdo visível, senão a aba atual, senão o botão de início. */
    private fun recoverFocus() {
        val empty = findViewById<View>(R.id.emptyState)
        val ok = when {
            empty.visibility == View.VISIBLE -> findViewById<View>(R.id.btnAddList).requestFocus()
            currentTab == 0 && live.visible -> { live.focusList(); true }
            gridList.visibility == View.VISIBLE && gridList.childCount > 0 -> gridList.requestFocus()
            rowsList.visibility == View.VISIBLE && rowsList.childCount > 0 -> rowsList.requestFocus()
            else -> false
        }
        if (!ok) (tabs.getOrNull(currentTab) ?: findViewById(R.id.btnHome)).requestFocus()
    }

    /** "Esquerda" no começo de uma fileira/grade não tem para onde ir: abre a lista de categorias. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // rede de segurança: se o foco se perdeu (lista trocada, item reciclado), o controle "não faz nada".
        // Na primeira tecla de direção devolvemos o foco à aba atual em vez de ignorar o botão.
        if (event.action == KeyEvent.ACTION_DOWN && currentFocus == null && isDpad(event.keyCode)) {
            recoverFocus(); return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && event.action == KeyEvent.ACTION_DOWN) {
            val f = currentFocus
            if (f != null && inContent(f) && currentTab != HOME && currentTab != 0) {
                val next = f.focusSearch(View.FOCUS_LEFT)
                if (next == null || !inContent(next)) {
                    openCats(); return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /** Foto do perfil escolhido no botão do topo (quadrada). */
    private fun updateProfileButton() {
        val btn = findViewById<ImageView>(R.id.btnProfile)
        val p = ProfileStore(this).current()
        if (p != null) btn.setImageDrawable(AvatarDrawable.of(p, 18f))
        else btn.setImageResource(R.drawable.ic_avatar)
    }

    override fun onResume() {
        super.onResume()
        updateProfileButton()
        if (currentTab >= 0) applyContentTop()          // opção "Mostrar elenco" pode ter mudado nas configurações
        val cfg = store.load()
        if (cfg == null) {
            // sem lista: não força a tela de lista; mostra um aviso e deixa a pessoa decidir
            showEmpty(true)
            if (loadedCfg != null) {           // a lista foi removida: limpa o que estava na tela
                lifecycleScope.launch(kotlinx.coroutines.Dispatchers.Default) { CatalogRefreshWorker.cancel(this@HomeActivity) }
                loadedCfg = null
                repo = null
                live.reset()
                currentTab = -1
            }
            return
        }
        showEmpty(false)
        val pid = ProfileStore(this).currentId
        if (pid != loadedProfile) {        // perfil trocado: histórico próprio
            loadedProfile = pid
            history = WatchHistory(this)
            loadedCfg = null
        }
        if (cfg != loadedCfg) {            // primeira vez, lista ou perfil trocados
            loadedCfg = cfg
            heroBackdrops.clear(); heroInfos.clear(); heroInfoDone.clear()
            lifecycleScope.launch(kotlinx.coroutines.Dispatchers.Default) { CatalogRefreshWorker.schedule(this@HomeActivity) }
            repo = Warmup.repoFor(applicationContext, cfg)      // o mesmo que foi aquecido na tela de perfil
            watchProgress(repo!!)
            SearchActivity.repo = repo         // a busca reaproveita o catálogo já em memória
            live.reset()
            currentTab = -1
            selectTab(HOME)
        }
    }

    /** Estado "sem lista": esconde o conteúdo e mostra o convite para adicionar (opcional). */
    private fun showEmpty(empty: Boolean) {
        val box = findViewById<View>(R.id.emptyState)
        box.visibility = if (empty) View.VISIBLE else View.GONE
        if (empty) {
            live.hide()
            rowsList.visibility = View.GONE
            gridList.visibility = View.GONE
            findViewById<View>(R.id.detailBox).visibility = View.GONE
            findViewById<View>(R.id.detailMedia).visibility = View.GONE
            heroBox.visibility = View.GONE
            findViewById<View>(R.id.loading).visibility = View.GONE
            box.findViewById<View>(R.id.btnAddList).requestFocus()
        }
    }

    private var navbarScaleApplied = -1f

    /**
     * Redimensiona a pílula do topo conforme Configurações › Barra do topo. Os valores base (escala 1.0) são os do
     * layout: botões de 36dp com ícone de 18dp, avatar de 28dp, divisórias de 16dp e padding de 5/8dp.
     */
    private fun applyNavbarSize() {
        val sc = prefs.navbarScale
        if (sc == navbarScaleApplied) return
        navbarScaleApplied = sc
        val d = resources.displayMetrics.density
        fun px(dp: Float) = (dp * sc * d).toInt()
        val bar = findViewById<GlassBlurLinearLayout>(R.id.sideMenu)
        bar.setPadding(px(5f), px(5f), px(8f), px(5f))
        for (i in 0 until bar.childCount) {
            val v = bar.getChildAt(i)
            val lp = v.layoutParams as android.widget.LinearLayout.LayoutParams
            when {
                v.id == R.id.btnProfile -> {
                    lp.width = px(28f); lp.height = px(28f); lp.marginStart = px(8f)
                }
                v is android.widget.ImageButton -> {
                    lp.width = px(36f); lp.height = px(36f); lp.marginStart = px(4f)
                    val pad = px(9f); v.setPadding(pad, pad, pad, pad)
                }
                else -> {                                   // divisória
                    lp.height = px(16f); lp.marginStart = px(7f); lp.marginEnd = px(3f)
                }
            }
            v.layoutParams = lp
        }
        if (currentTab >= 0) applyContentTop()
    }

    /** Onde começam as fileiras/grade: abaixo do destaque (Início) ou do painel de sinopse e elenco. */
    private fun applyContentTop() {
        val d = resources.displayMetrics.density
        val poster = currentTab == 1 || currentTab == 2       // grade de pôsteres logo abaixo da barra do topo
        // na grade de pôsteres a barra fica logo acima: acompanha o tamanho escolhido (46dp na escala 1.0)
        val barExtra = if (poster) (46 * (prefs.navbarScale - 1f)).toInt() else 0
        val top = if (currentTab == HOME) 306 else if (poster) 64 + barExtra else if (prefs.showCast) 262 else 204
        (rowsList.layoutParams as FrameLayout.LayoutParams).topMargin = (top * d).toInt()
        (gridList.layoutParams as FrameLayout.LayoutParams).topMargin = ((top - 20) * d).toInt()
        // Filmes e Séries: fundo grafite em degradê (como no tvOS); as outras abas ficam no preto
        findViewById<View>(R.id.homeRoot).setBackgroundResource(if (poster) R.drawable.bg_charcoal else R.color.pb_bg)
        rowsList.requestLayout(); gridList.requestLayout()
    }

    private fun selectTab(i: Int) {
        if (i == currentTab) return
        if (repo == null) return              // sem lista não há o que mostrar
        currentTab = i
        catIndex = 0
        tabs.forEachIndexed { idx, t -> t.isActivated = idx == i }
        heroBox.visibility = View.GONE
        stopHeroTicker()
        stopTrailer()
        applyContentTop()
        // enquanto a lista não chega a tela não pode ficar vazia: spinner + progresso (Filmes 50%  Séries 100%)
        val cached = if (i == HOME) repo!!.isCached(1) && repo!!.isCached(2) else repo!!.isCached(i)
        findViewById<View>(R.id.loading).visibility = if (cached) View.GONE else View.VISIBLE   // só o texto de progresso, e só se o catálogo ainda não está pronto
        if (i == 0 || i == HOME) {
            // Canais: o painel ao vivo ocupa a página principal no lugar das fileiras
            // Início: o destaque aparece quando o catálogo chega
            rowsList.visibility = View.GONE
            gridList.visibility = View.GONE
            findViewById<View>(R.id.detailBox).visibility = View.GONE
            findViewById<View>(R.id.detailMedia).visibility = View.GONE
            if (i == HOME) live.hide()
        } else {
            live.hide()
            findViewById<View>(R.id.detailBox).visibility = View.GONE       // sem painel de sinopse: só os pôsteres
            findViewById<View>(R.id.detailMedia).visibility = View.GONE
        }
        loadRows(i)
    }

    private var refocusLive = false
    private var hiddenStamp: Set<String> = emptySet()   // ocultos usados na lista de canais que está na tela

    private var progressJob: kotlinx.coroutines.Job? = null

    /** Acompanha o carregamento das listas e mostra, por exemplo, "Filmes 50%   Séries 100%". */
    private fun watchProgress(r: ContentRepository) {
        progressJob?.cancel()
        progressJob = lifecycleScope.launch { r.progress.collect { renderProgress(it) } }
    }

    private fun renderProgress(p: Map<Int, Int> = repo?.progress?.value ?: emptyMap()) {
        val parts = when (currentTab) {
            HOME -> listOf("Filmes" to 1, "Séries" to 2)
            0 -> listOf("Canais" to 0)
            1 -> listOf("Filmes" to 1)
            2 -> listOf("Séries" to 2)
            else -> emptyList()
        }
        findViewById<TextView>(R.id.loadingText).text =
            parts.joinToString("   ") { (name, tab) -> "$name ${p[tab] ?: 0}%" }
        // o aviso aparece em Configurações enquanto alguma parte ainda não chegou a 100%
        val busy = repo != null && parts.any { (_, tab) -> (p[tab] ?: 0) < 100 }
        LoadStatus.set(if (busy) "Carregando a lista…  " + parts.joinToString("   ") { (name, tab) -> "$name ${p[tab] ?: 0}%" } else null)
    }

    private fun loadRows(tab: Int) {
        renderProgress()
        if (tab == HOME) { loadHome(); return }
        val r = repo ?: return
        // só mostra o "carregando" se ainda não há nada em cache para esta aba
        lifecycleScope.launch {
            var shown: List<HomeRow> = emptyList()
            val rows = try {
                val hidden = if (tab == 0) HiddenStore(this@HomeActivity) else null
                val all = r.rows(tab)                           // roda fora da thread principal
                val catalog = (hidden?.filter(all) ?: all).adultLast()
                if (hidden != null) hiddenStamp = hidden.stamp()
                val hist = if (tab == 0) emptyList() else listOfNotNull(history.row(tab))
                shown = hist + overviewOf(tab, catalog)         // a "visão geral" também é calculada fora da thread principal
                hist + catalog
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                Toast.makeText(this@HomeActivity, "Lista grande demais para a memória deste aparelho.", Toast.LENGTH_LONG).show()
                emptyList()
            } catch (e: Exception) {
                Toast.makeText(this@HomeActivity, "Erro ao carregar: ${e.message}", Toast.LENGTH_LONG).show()
                emptyList()
            }
            if (tab != currentTab) return@launch          // resposta de aba antiga
            findViewById<View>(R.id.loading).visibility = View.GONE
            if (rows.isEmpty()) {
                val what = listOf("canais", "filmes", "séries")[tab]
                Toast.makeText(this@HomeActivity, "Esta lista não tem $what.", Toast.LENGTH_SHORT).show()
            }
            showRows(rows, shown)
            if (tab == 0 && refocusLive) { refocusLive = false; live.focusList() }
            r.prefetch(1, 2, 0)                           // aquece as outras abas em segundo plano
        }
    }

    private fun showRows(rows: List<HomeRow>, overview: List<HomeRow>) {
        // trocar o adapter derruba o foco; guarda se ele estava no conteúdo para devolver depois
        val hadFocus = currentFocus?.let { inContent(it) } == true
        this.rows = rows
        if (currentTab == 1 || currentTab == 2) {
            // "Todos": seções em grade de 5 a 6 colunas (2 linhas por seção; a categoria inteira abre na grade)
            val cols = catalogColumns()
            val g = HomeGridAdapter(overview, ::onItemFocused, ::onItemClicked, cols, perSection = cols * 2)
            setRowsGrid(cols, g.spanLookup)
            rowsAdapter = g
        } else {
            setRowsGrid(0)
            rowsAdapter = RowsAdapter(overview, ::onItemFocused, ::onItemClicked)
        }
        rowsList.adapter = rowsAdapter
        if (hadFocus && currentTab != 0) rowsList.post { if (currentFocus == null) recoverFocus() }

        val cats = if (rows.isEmpty()) emptyList() else
            listOf("Todos" to rows.sumOf { it.items.size }) +
                rows.map { listOf(it.title, it.highlight).filter { s -> s.isNotBlank() }.joinToString(" ") to it.items.size }
        if (catIndex >= cats.size) catIndex = 0
        catAdapter = CategoryAdapter(
            cats, catIndex,
            onSelect = ::selectCategory,
            onClick = { i ->
                selectCategory(i)
                if (currentTab == 0) live.focusList()
                else (if (gridList.visibility == View.VISIBLE) gridList else rowsList).requestFocus()
            }
        )
        catList.adapter = catAdapter
        if (currentTab == 0) {
            fun logos(rs: List<HomeItem>) = rs.mapNotNull { it.imageUrl?.takeIf { u -> u.isNotBlank() } }.take(3)
            val entries = listOf(LiveCatAdapter.Entry(0, "Todos", rows.sumOf { it.items.size }, logos(rows.flatMap { it.items.take(3) }))) +
                rows.mapIndexed { i, r ->
                    LiveCatAdapter.Entry(i + 1, listOf(r.title, r.highlight).filter { it.isNotBlank() }.joinToString(" "), r.items.size, logos(r.items))
                }
            live.setCategories(entries, catIndex, ::selectCategory)
        }
        applyCategory()
    }

    /**
     * Filmes e Séries, visão "Todos": o que já está em "Adicionados recentemente" não se repete nas
     * fileiras das categorias. Ao abrir uma categoria (grade) ela continua completa.
     */
    private val overviewCache = HashMap<Int, Pair<List<HomeRow>, List<HomeRow>>>()

    /** Calcula (uma vez por catálogo, fora da thread principal) a visão "Todos" sem repetir os títulos recentes. */
    private suspend fun overviewOf(tab: Int, catalog: List<HomeRow>): List<HomeRow> {
        if (tab != 1 && tab != 2) return catalog
        overviewCache[tab]?.takeIf { it.first === catalog }?.let { return it.second }
        val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { overviewRows(catalog) }
        overviewCache[tab] = catalog to result
        return result
    }

    private fun overviewRows(rows: List<HomeRow>): List<HomeRow> {
        val recent = rows.firstOrNull { it.highlight.isNotBlank() && it.style == RowStyle.POSTER } ?: return rows
        val seen = recent.items.mapTo(HashSet()) { titleKey(it.title).ifEmpty { it.id } }
        return rows.mapNotNull { r ->
            if (r === recent || r.style != RowStyle.POSTER) r
            else r.copy(items = r.items.filter { titleKey(it.title).ifEmpty { it.id } !in seen }).takeIf { it.items.isNotEmpty() }
        }
    }

    private fun selectCategory(i: Int) {
        if (i < 0 || i == catIndex) return
        catIndex = i
        catAdapter?.setSelected(i)
        applyCategory()
    }

    /** 0 = todas as fileiras; n = só os itens da categoria n, em grade. */
    private fun applyCategory() {
        if (currentTab == 0) {
            rowsList.visibility = View.GONE
            gridList.visibility = View.GONE
            // Canais: a lista (todos ou da categoria) vai para o painel ao vivo
            live.markCategory(catIndex)
            val chosen = rows.getOrNull(catIndex - 1)
            val channels = if (catIndex == 0) rows.flatMap { it.items } else chosen?.items.orEmpty()
            val name = chosen?.let { listOf(it.title, it.highlight).filter { s -> s.isNotBlank() }.joinToString(" ") }.orEmpty()
            live.show(channels, name, repo)
            return
        }
        if (catIndex == 0) {
            gridList.visibility = View.GONE
            rowsList.visibility = View.VISIBLE
            fadeIn(rowsList)
            rows.firstOrNull()?.items?.firstOrNull()?.let(::onItemFocused)
        } else {
            val row = rows.getOrNull(catIndex - 1) ?: return
            // reaproveita o mesmo adapter: DiffUtil só troca o que mudou
            gridAdapter.submitList(row.items) { gridList.scrollToPosition(0) }
            rowsList.visibility = View.GONE
            gridList.visibility = View.VISIBLE
            fadeIn(gridList)
            row.items.firstOrNull()?.let(::onItemFocused)
        }
    }

    /** Com o controle remoto o foco passa por muitos itens rápido; só atualiza o painel quando para. */
    private fun onItemFocused(item: HomeItem) {
        pendingFocus = item
        uiHandler.removeCallbacks(applyFocus)
        uiHandler.postDelayed(applyFocus, 120)
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(applyFocus)
        infoJob?.cancel()
        uiHandler.removeCallbacks(trailerStart)
        uiHandler.removeCallbacks(trailerTimeout)
        stopHeroTicker()
        trailer.destroy()
        super.onDestroy()
    }

    private fun onItemClicked(item: HomeItem) {
        when (val p = item.payload) {
            is StreamRef -> {
                PlaybackQueue.set(emptyList(), -1, repo)
                // filmes abrem a tela de detalhes; canais ao vivo continuam indo direto ao player
                if (currentTab == 1 || currentTab == HOME) startActivity(DetailsActivity.intent(this, item, p.url))
                else play(item, p.url, 0L)
            }
            is ResumeRef -> play(item, p.stream.url, p.positionMs, if (p.tab >= 0) p.tab else currentTab)
            is SeriesRef -> startActivity(DetailsActivity.intent(this, item, seriesId = p.seriesId))
        }
    }

    /** Sinopse do card aberto (só filmes e séries; canais ao vivo não têm). */

    private fun play(item: HomeItem, url: String, startMs: Long, tab: Int = currentTab) {
        startActivity(VodPlayerActivity.intent(this, item, url, tab, startMs))
    }

    override fun onRestart() {
        super.onRestart()
        // volta do player: atualiza a fileira "Continuar assistindo"
        // o catálogo fica em cache no repositório; só o histórico é lido de novo
        // (na aba Canais não precisa: o painel ao vivo retoma sozinho no onStart)
        // (a não ser que algo tenha voltado a aparecer em Configurações)
        if (currentTab > 0) loadRows(currentTab)
        else if (currentTab == 0 && HiddenStore(this).stamp() != hiddenStamp) loadRows(0)
    }

    override fun onStart() {
        super.onStart()
        applyNavbarSize()                                                  // tamanho da barra mudou em Configurações?
        findViewById<GlassBlurLinearLayout>(R.id.sideMenu).reloadBlur()   // nível de desfoque mudou em Configurações?
        trailer.resume()
        if (currentTab == HOME) startHeroTicker()
        if (currentTab == 0) live.start()          // volta do player: retoma o canal (e o que trocou na tela cheia)
    }

    override fun onStop() {
        BackdropFx.stop(findViewById(R.id.heroImage))
        BackdropFx.stop(findViewById(R.id.detailImage))
        stopHeroTicker()
        stopTrailer()
        trailer.pause()
        live.stop()                                // não deixa o vídeo tocando em segundo plano
        super.onStop()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (live.visible && live.onKey(keyCode)) return true
        return super.onKeyDown(keyCode, event)
    }
}

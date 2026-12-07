package com.xtreamtv.home

import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import coil.load
import com.xtreamtv.R
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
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
    private var currentTab = -1   // 0 Ao Vivo, 1 Filmes, 2 Séries
    private lateinit var live: LivePanel
    private lateinit var rowsAdapter: RowsAdapter
    private lateinit var gridAdapter: PosterAdapter
    private val uiHandler = Handler(Looper.getMainLooper())
    private var epgJob: kotlinx.coroutines.Job? = null
    private var pendingFocus: HomeItem? = null
    private var shownFocus: HomeItem? = null
    private val applyFocus = Runnable {
        val item = pendingFocus ?: return@Runnable
        if (item === shownFocus) return@Runnable
        shownFocus = item
        findViewById<TextView>(R.id.txtGenres).text = item.subtitle
        findViewById<TextView>(R.id.txtTitle).text = item.title
        findViewById<TextView>(R.id.txtDesc).text = item.description
        findViewById<ImageView>(R.id.backdrop).load(item.imageUrl) { crossfade(200) }
        // guia de programação (EPG) dos canais ao vivo
        epgJob?.cancel()
        val ref = item.payload as? StreamRef
        if (currentTab == 0 && ref != null && ref.epgId.isNotBlank()) {
            epgJob = lifecycleScope.launch {
                val epg = repo?.nowNext(ref) ?: return@launch
                if (shownFocus === item) findViewById<TextView>(R.id.txtDesc).text = epg.text()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // fundo desfocado (Android 12+): o "vidro" dos painéis fica sobre uma imagem suave
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            findViewById<ImageView>(R.id.backdrop).setRenderEffect(
                android.graphics.RenderEffect.createBlurEffect(22f, 22f, android.graphics.Shader.TileMode.CLAMP))
        }

        store = SourceStore(this)
        history = WatchHistory(this)
        live = LivePanel(this, findViewById(R.id.livePanel))
        rowsList = findViewById(R.id.rowsList)
        rowsList.layoutManager = LinearLayoutManager(this)
        rowsList.setHasFixedSize(true)
        rowsList.setItemViewCacheSize(3)

        catList = findViewById(R.id.catList)
        catList.layoutManager = LinearLayoutManager(this)
        catList.setHasFixedSize(true)
        (catList.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false

        gridList = findViewById(R.id.gridList)
        gridList.layoutManager = GridLayoutManager(this, 6)
        gridList.setHasFixedSize(true)
        gridList.setItemViewCacheSize(12)
        gridList.recycledViewPool.setMaxRecycledViews(0, 36)
        gridAdapter = PosterAdapter(RowStyle.POSTER, ::onItemFocused, ::onItemClicked)
        gridList.adapter = gridAdapter
        val gap = (22 * resources.displayMetrics.density).toInt()
        gridList.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
                outRect.bottom = gap
            }
        })

        // lista de categorias escondida: aparece quando o foco entra nela e some quando volta ao conteúdo
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            if (now == null) return@addOnGlobalFocusChangeListener
            if (isInside(now, catList)) showCats() else hideCats()
        }

        tabs = listOf(R.id.tabLive, R.id.tabMovies, R.id.tabSeries).map { findViewById<View>(it) }
        tabs.forEachIndexed { i, t ->
            t.setOnClickListener { selectTab(i) }
            t.setOnFocusChangeListener { _, focused -> if (focused) selectTab(i) }
        }

        // Início: volta para Canais, categoria "Todos"
        findViewById<View>(R.id.btnHome).setOnClickListener {
            if (currentTab != 0) selectTab(0) else selectCategory(0)
        }

        findViewById<TextView>(R.id.txtDate).text =
            SimpleDateFormat("EEEE, d 'de' MMMM", Locale("pt", "BR")).format(Date())
                .replaceFirstChar { it.uppercase() }

        // Perfil = voltar à escolha de perfil
        findViewById<View>(R.id.btnProfile).setOnClickListener {
            startActivity(Intent(this, ProfileActivity::class.java).putExtra("switch", true))
        }

        // Ajustes = trocar de lista; segurar o OK = procurar atualização do app
        findViewById<View>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SourceActivity::class.java))
        }
        findViewById<View>(R.id.btnAddList).setOnClickListener {
            startActivity(Intent(this, SourceActivity::class.java))
        }
        findViewById<View>(R.id.btnSettings).setOnLongClickListener {
            Updater.check(this, manual = true); true
        }
        Updater.check(this)             // ao abrir o app: avisa se houver versão nova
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

    /** "Esquerda" no começo de uma fileira/grade não tem para onde ir: abre a lista de categorias. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && event.action == KeyEvent.ACTION_DOWN) {
            val f = currentFocus
            if (f != null && inContent(f)) {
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
        val cfg = store.load()
        if (cfg == null) {
            // sem lista: não força a tela de lista; mostra um aviso e deixa a pessoa decidir
            showEmpty(true)
            if (loadedCfg != null) {           // a lista foi removida: limpa o que estava na tela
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
            repo = ContentRepository(applicationContext, cfg)
            live.reset()
            currentTab = -1
            selectTab(0)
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
            findViewById<View>(R.id.loading).visibility = View.GONE
            box.findViewById<View>(R.id.btnAddList).requestFocus()
        }
    }

    private fun selectTab(i: Int) {
        if (i == currentTab) return
        if (repo == null) return              // sem lista não há o que mostrar
        currentTab = i
        catIndex = 0
        tabs.forEachIndexed { idx, t -> t.isActivated = idx == i }
        if (i == 0) {
            // Canais: o painel ao vivo ocupa a página principal no lugar das fileiras
            rowsList.visibility = View.GONE
            gridList.visibility = View.GONE
            findViewById<View>(R.id.detailBox).visibility = View.GONE
        } else {
            live.hide()
            findViewById<View>(R.id.detailBox).visibility = View.VISIBLE
        }
        loadRows(i)
    }

    private fun loadRows(tab: Int) {
        val r = repo ?: return
        // só mostra o "carregando" se ainda não há nada em cache para esta aba
        if (!r.isCached(tab)) findViewById<View>(R.id.loading).visibility = View.VISIBLE
        lifecycleScope.launch {
            val rows = try {
                val catalog = r.rows(tab)                       // roda fora da thread principal
                if (tab == 0) catalog else listOfNotNull(history.row(tab)) + catalog
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                Toast.makeText(this@HomeActivity, "Lista grande demais para a memória deste aparelho.", Toast.LENGTH_LONG).show()
                emptyList()
            } catch (e: Exception) {
                Toast.makeText(this@HomeActivity, "Erro ao carregar: ${e.message}", Toast.LENGTH_LONG).show()
                emptyList()
            }
            findViewById<View>(R.id.loading).visibility = View.GONE
            if (tab != currentTab) return@launch          // resposta de aba antiga
            if (rows.isEmpty()) {
                val what = listOf("canais", "filmes", "séries")[tab]
                Toast.makeText(this@HomeActivity, "Esta lista não tem $what.", Toast.LENGTH_SHORT).show()
            }
            showRows(rows)
        }
    }

    private fun showRows(rows: List<HomeRow>) {
        this.rows = rows
        rowsAdapter = RowsAdapter(rows, ::onItemFocused, ::onItemClicked)
        rowsList.adapter = rowsAdapter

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
        applyCategory()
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
            // Canais: a lista (todos ou da categoria) vai para o painel ao vivo
            rowsList.visibility = View.GONE
            gridList.visibility = View.GONE
            val chosen = rows.getOrNull(catIndex - 1)
            val channels = if (catIndex == 0) rows.flatMap { it.items } else chosen?.items.orEmpty()
            val name = chosen?.let { listOf(it.title, it.highlight).filter { s -> s.isNotBlank() }.joinToString(" ") }.orEmpty()
            live.show(channels, name, repo)
            return
        }
        if (catIndex == 0) {
            gridList.visibility = View.GONE
            rowsList.visibility = View.VISIBLE
            rows.firstOrNull()?.items?.firstOrNull()?.let(::onItemFocused)
        } else {
            val row = rows.getOrNull(catIndex - 1) ?: return
            // reaproveita o mesmo adapter: DiffUtil só troca o que mudou
            gridAdapter.submitList(row.items) { gridList.scrollToPosition(0) }
            rowsList.visibility = View.GONE
            gridList.visibility = View.VISIBLE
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
        super.onDestroy()
    }

    private fun onItemClicked(item: HomeItem) {
        when (val p = item.payload) {
            is StreamRef -> {
                PlaybackQueue.set(emptyList(), -1, repo)
                // filmes abrem a tela de detalhes; canais ao vivo continuam indo direto ao player
                if (currentTab == 1) startActivity(DetailsActivity.intent(this, item, p.url))
                else play(item, p.url, 0L)
            }
            is ResumeRef -> play(item, p.stream.url, p.positionMs)
            is SeriesRef -> startActivity(DetailsActivity.intent(this, item, seriesId = p.seriesId))
        }
    }

    private fun play(item: HomeItem, url: String, startMs: Long) {
        startActivity(VodPlayerActivity.intent(this, item, url, currentTab, startMs))
    }

    override fun onRestart() {
        super.onRestart()
        // volta do player: atualiza a fileira "Continuar assistindo"
        // o catálogo fica em cache no repositório; só o histórico é lido de novo
        // (na aba Canais não precisa: o painel ao vivo retoma sozinho no onStart)
        if (currentTab > 0) loadRows(currentTab)
    }

    override fun onStart() {
        super.onStart()
        if (currentTab == 0) live.start()          // volta do player: retoma o canal (e o que trocou na tela cheia)
    }

    override fun onStop() {
        live.stop()                                // não deixa o vídeo tocando em segundo plano
        super.onStop()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (live.visible && live.onKey(keyCode)) return true
        return super.onKeyDown(keyCode, event)
    }
}

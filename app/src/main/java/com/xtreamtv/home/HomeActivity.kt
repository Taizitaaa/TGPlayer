package com.xtreamtv.home

import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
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
 * Sem lista configurada, abre a SourceActivity (Xtream, link M3U ou arquivo M3U).
 */
class HomeActivity : AppCompatActivity() {

    private lateinit var rowsList: RecyclerView
    private lateinit var catList: RecyclerView
    private lateinit var gridList: RecyclerView
    private var rows: List<HomeRow> = emptyList()
    private var catAdapter: CategoryAdapter? = null
    private var catIndex = 0      // 0 = Todos; n = rows[n-1]
    private lateinit var tabs: List<TextView>
    private lateinit var store: SourceStore
    private lateinit var history: WatchHistory
    private var repo: ContentRepository? = null
    private var loadedCfg: SourceConfig? = null
    private var loadedProfile: String? = null
    private var currentTab = -1   // 0 Ao Vivo, 1 Filmes, 2 Séries

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        store = SourceStore(this)
        history = WatchHistory(this)
        rowsList = findViewById(R.id.rowsList)
        rowsList.layoutManager = LinearLayoutManager(this)

        catList = findViewById(R.id.catList)
        catList.layoutManager = LinearLayoutManager(this)
        (catList.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false

        gridList = findViewById(R.id.gridList)
        gridList.layoutManager = GridLayoutManager(this, 6)
        val gap = (22 * resources.displayMetrics.density).toInt()
        gridList.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
                outRect.bottom = gap
            }
        })

        tabs = listOf(R.id.tabLive, R.id.tabMovies, R.id.tabSeries).map { findViewById<TextView>(it) }
        tabs.forEachIndexed { i, t ->
            t.setOnClickListener { selectTab(i) }
            t.setOnFocusChangeListener { _, focused -> if (focused) selectTab(i) }
        }

        findViewById<TextView>(R.id.txtDate).text =
            SimpleDateFormat("EEEE, d 'de' MMMM", Locale("pt", "BR")).format(Date())
                .replaceFirstChar { it.uppercase() }

        // Perfil = voltar à escolha de perfil
        findViewById<View>(R.id.btnProfile).setOnClickListener {
            startActivity(Intent(this, ProfileActivity::class.java).putExtra("switch", true))
        }

        // Ajustes = trocar de lista
        findViewById<View>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SourceActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        val cfg = store.load()
        if (cfg == null) {
            startActivity(Intent(this, SourceActivity::class.java))
            return
        }
        val pid = ProfileStore(this).currentId
        if (pid != loadedProfile) {        // perfil trocado: histórico próprio
            loadedProfile = pid
            history = WatchHistory(this)
            loadedCfg = null
        }
        if (cfg != loadedCfg) {            // primeira vez, lista ou perfil trocados
            loadedCfg = cfg
            repo = ContentRepository(this, cfg)
            currentTab = -1
            selectTab(0)
        }
    }

    private fun selectTab(i: Int) {
        if (i == currentTab) return
        currentTab = i
        catIndex = 0
        tabs.forEachIndexed { idx, t -> t.isActivated = idx == i }
        loadRows(i)
    }

    private fun loadRows(tab: Int) {
        val r = repo ?: return
        findViewById<View>(R.id.loading).visibility = View.VISIBLE
        lifecycleScope.launch {
            val rows = try {
                listOfNotNull(history.row(tab)) + r.rows(tab)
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
        rowsList.adapter = RowsAdapter(rows, ::onItemFocused, ::onItemClicked)

        val cats = if (rows.isEmpty()) emptyList() else
            listOf("Todos" to rows.sumOf { it.items.size }) +
                rows.map { listOf(it.title, it.highlight).filter { s -> s.isNotBlank() }.joinToString(" ") to it.items.size }
        if (catIndex >= cats.size) catIndex = 0
        catAdapter = CategoryAdapter(
            cats, catIndex,
            onSelect = ::selectCategory,
            onClick = { i ->
                selectCategory(i)
                (if (gridList.visibility == View.VISIBLE) gridList else rowsList).requestFocus()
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
        if (catIndex == 0) {
            gridList.visibility = View.GONE
            rowsList.visibility = View.VISIBLE
            rows.firstOrNull()?.items?.firstOrNull()?.let(::onItemFocused)
        } else {
            val row = rows.getOrNull(catIndex - 1) ?: return
            gridList.adapter = PosterAdapter(RowStyle.POSTER, row.items, ::onItemFocused, ::onItemClicked)
            gridList.scrollToPosition(0)
            rowsList.visibility = View.GONE
            gridList.visibility = View.VISIBLE
            row.items.firstOrNull()?.let(::onItemFocused)
        }
    }

    private fun onItemFocused(item: HomeItem) {
        findViewById<TextView>(R.id.txtGenres).text = item.subtitle
        findViewById<TextView>(R.id.txtTitle).text = item.title
        findViewById<TextView>(R.id.txtDesc).text = item.description
        findViewById<ImageView>(R.id.backdrop).load(item.imageUrl) { crossfade(300) }
    }

    private fun onItemClicked(item: HomeItem) {
        when (val p = item.payload) {
            is StreamRef -> play(item, p.url, 0L)
            is ResumeRef -> play(item, p.stream.url, p.positionMs)
            is SeriesRef -> startActivity(EpisodesActivity.intent(this, item, p))
        }
    }

    private fun play(item: HomeItem, url: String, startMs: Long) {
        startActivity(VodPlayerActivity.intent(this, item, url, currentTab, startMs))
    }

    override fun onRestart() {
        super.onRestart()
        // volta do player: atualiza a fileira "Continuar assistindo"
        if (currentTab >= 0) loadRows(currentTab)
    }
}

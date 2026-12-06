package com.xtreamtv.home

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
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
    private lateinit var tabs: List<TextView>
    private lateinit var store: SourceStore
    private lateinit var history: WatchHistory
    private var repo: ContentRepository? = null
    private var loadedCfg: SourceConfig? = null
    private var currentTab = -1   // 0 Ao Vivo, 1 Filmes, 2 Séries

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        store = SourceStore(this)
        history = WatchHistory(this)
        rowsList = findViewById(R.id.rowsList)
        rowsList.layoutManager = LinearLayoutManager(this)

        tabs = listOf(R.id.tabLive, R.id.tabMovies, R.id.tabSeries).map { findViewById<TextView>(it) }
        tabs.forEachIndexed { i, t ->
            t.setOnClickListener { selectTab(i) }
            t.setOnFocusChangeListener { _, focused -> if (focused) selectTab(i) }
        }

        findViewById<TextView>(R.id.txtDate).text =
            SimpleDateFormat("EEEE, d 'de' MMMM", Locale("pt", "BR")).format(Date())
                .replaceFirstChar { it.uppercase() }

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
        if (cfg != loadedCfg) {            // primeira vez ou lista trocada
            loadedCfg = cfg
            repo = ContentRepository(this, cfg)
            currentTab = -1
            selectTab(0)
        }
    }

    private fun selectTab(i: Int) {
        if (i == currentTab) return
        currentTab = i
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
        rowsList.adapter = RowsAdapter(rows, ::onItemFocused, ::onItemClicked)
        rows.firstOrNull()?.items?.firstOrNull()?.let(::onItemFocused)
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

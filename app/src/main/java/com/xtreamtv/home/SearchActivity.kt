package com.xtreamtv.home

import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.xtreamtv.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.Normalizer

/**
 * Busca em tudo da lista: canais (aba 0), filmes (aba 1) e séries (aba 2).
 * Usa o catálogo que a Home já carregou (mesmo ContentRepository), então a primeira busca
 * só espera o que ainda não estiver em memória. Ignora acentos e maiúsculas.
 */
class SearchActivity : AppCompatActivity() {

    private class Entry(val tab: Int, val item: HomeItem, val key: String)

    private var index: List<Entry> = emptyList()
    private var ready = false
    private var filter = ALL
    private var searchJob: Job? = null
    private val shown = HashMap<String, Entry>()      // id exibido -> entrada (os ids de abas diferentes podem repetir)

    private lateinit var edQuery: EditText
    private lateinit var txtInfo: TextView
    private lateinit var resultsList: RecyclerView
    private lateinit var adapter: PosterAdapter
    private lateinit var filters: Map<Int, TextView>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_search)

        edQuery = findViewById(R.id.edQuery)
        txtInfo = findViewById(R.id.txtInfo)
        resultsList = findViewById(R.id.results)

        adapter = PosterAdapter(RowStyle.POSTER, onFocus = {}, onClick = ::open, synopsis = { item, cb ->
            // canais ao vivo não têm sinopse
            if (shown[item.id]?.tab != 0) Synopsis.request(repo, shown[item.id]?.item ?: item, cb)
        })
        resultsList.layoutManager = GridLayoutManager(this, 7)
        resultsList.adapter = adapter
        val gap = (22 * resources.displayMetrics.density).toInt()
        resultsList.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
                outRect.bottom = gap
            }
        })

        filters = mapOf(
            ALL to findViewById(R.id.fltAll), MOVIES to findViewById(R.id.fltMovies),
            SERIES to findViewById(R.id.fltSeries), LIVE to findViewById(R.id.fltLive)
        )
        filters.forEach { (f, v) -> v.setOnClickListener { setFilter(f) } }
        setFilter(ALL)

        edQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = scheduleSearch(150)
        })
        edQuery.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_DONE) {
                hideKeyboard(); resultsList.requestFocus(); true
            } else false
        }

        loadIndex()
        edQuery.requestFocus()
    }

    private fun setFilter(f: Int) {
        filter = f
        filters.forEach { (k, v) -> v.isActivated = k == f }
        scheduleSearch(0)
    }

    /** Carrega canais, filmes e séries ao mesmo tempo (o que já está em cache volta na hora). */
    private fun loadIndex() {
        val r = repo
        if (r == null) { finish(); return }
        txtInfo.text = "Carregando o catálogo…"
        lifecycleScope.launch {
            val built = withContext(Dispatchers.Default) {
                (0..2).map { tab ->
                    async {
                        val rows = try { r.rows(tab) } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (e: Throwable) { emptyList() }
                        rows.flatMap { it.items }.distinctBy { it.id }
                            .map { Entry(tab, it, norm(it.title)) }
                    }
                }.awaitAll().flatten()
            }
            index = built
            ready = true
            if (built.isEmpty()) Toast.makeText(this@SearchActivity, "Nada para buscar: a lista está vazia.", Toast.LENGTH_LONG).show()
            scheduleSearch(0)
        }
    }

    private fun scheduleSearch(delayMs: Long) {
        searchJob?.cancel()
        searchJob = lifecycleScope.launch {
            if (delayMs > 0) delay(delayMs)
            if (!ready) return@launch
            val q = norm(edQuery.text.toString())
            val words = q.split(' ').filter { it.isNotEmpty() }
            if (words.isEmpty()) {
                showResults(emptyList())
                txtInfo.text = "Digite para buscar em ${index.size} títulos e canais."
                return@launch
            }
            val hits = withContext(Dispatchers.Default) {
                index.asSequence()
                    .filter { filter == ALL || it.tab == tabOf(filter) }
                    .filter { e -> words.all { e.key.contains(it) } }
                    // começa pelo que começa com o texto; depois ordem alfabética
                    .sortedWith(compareBy({ if (it.key.startsWith(q)) 0 else 1 }, { it.key }))
                    .take(MAX_RESULTS)
                    .toList()
            }
            showResults(hits)
            txtInfo.text = when {
                hits.isEmpty() -> "Nada encontrado para \"${edQuery.text.toString().trim()}\"."
                hits.size >= MAX_RESULTS -> "Mostrando os primeiros $MAX_RESULTS resultados. Digite mais para refinar."
                else -> "${hits.size} resultado" + if (hits.size == 1) "" else "s"
            }
        }
    }

    private fun showResults(hits: List<Entry>) {
        shown.clear()
        val items = hits.map { e ->
            val id = "${e.tab}:${e.item.id}"          // id único entre canais, filmes e séries
            shown[id] = e
            // legenda: de onde vem o resultado
            val kind = when (e.tab) { 0 -> "Canal"; 1 -> "Filme"; else -> "Série" }
            e.item.copy(id = id, subtitle = listOf(kind, e.item.subtitle).filter { it.isNotBlank() }.joinToString(" · "))
        }
        adapter.submitList(items) { resultsList.scrollToPosition(0) }
    }

    private fun open(item: HomeItem) {
        val e = shown[item.id] ?: return
        val original = e.item
        hideKeyboard()
        when (val p = original.payload) {
            is StreamRef -> {
                PlaybackQueue.set(emptyList(), -1, repo)
                if (e.tab == 0) startActivity(VodPlayerActivity.intent(this, original, p.url, 0, 0L))
                else startActivity(DetailsActivity.intent(this, original, p.url))
            }
            is SeriesRef -> startActivity(DetailsActivity.intent(this, original, seriesId = p.seriesId))
        }
    }

    private fun hideKeyboard() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(edQuery.windowToken, 0)
    }

    private fun tabOf(f: Int) = when (f) { LIVE -> 0; MOVIES -> 1; else -> 2 }

    /** minúsculas e sem acento, para "acao" achar "Ação". */
    private fun norm(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "").lowercase().trim()

    companion object {
        private const val ALL = 0
        private const val MOVIES = 1
        private const val SERIES = 2
        private const val LIVE = 3
        private const val MAX_RESULTS = 210

        /** Repositório da lista aberta na Home (definido pela HomeActivity). */
        @Volatile var repo: ContentRepository? = null
    }
}

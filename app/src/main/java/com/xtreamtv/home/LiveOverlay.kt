package com.xtreamtv.home

import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.xtreamtv.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Lista de canais por cima do vídeo em tela cheia: categorias à esquerda, canais (com o programa
 * de agora) ao lado. Escolher um canal chama [onPick] com a lista mostrada e a posição.
 */
class LiveOverlay(
    private val activity: AppCompatActivity,
    private val root: View,
    private val onPick: (list: List<HomeItem>, position: Int) -> Unit
) {
    private val cats: RecyclerView = root.findViewById(R.id.ovCats)
    private val channels: RecyclerView = root.findViewById(R.id.ovChannels)
    private val limiter = Semaphore(4)
    private var job: Job? = null
    private var items: List<HomeItem> = emptyList()
    private var adapter: LiveOverlayAdapter? = null
    private var playingUrl = ""
    private var category = 0
    private var rows: List<HomeRow> = emptyList()
    private var pending = 0
    private val pick = Runnable { showCategory(pending) }

    init {
        cats.layoutManager = LinearLayoutManager(activity)
        cats.itemAnimator = null
        channels.layoutManager = LinearLayoutManager(activity)
        channels.itemAnimator = null
    }

    val isOpen: Boolean get() = root.visibility == View.VISIBLE

    fun open(url: String, queue: List<HomeItem>) {
        playingUrl = url
        root.visibility = View.VISIBLE
        job?.cancel()
        job = activity.lifecycleScope.launch {
            val all = runCatching { PlaybackQueue.repo?.rows(0) }.getOrNull().orEmpty()
            rows = HiddenStore(activity).filter(all).adultLast()
            if (rows.isEmpty() && queue.isNotEmpty()) rows = listOf(HomeRow("Canais", items = queue))
            val total = rows.sumOf { it.items.size }
            // abre na mesma categoria de onde a pessoa veio
            category = if (queue.isEmpty() || queue.size == total) 0
                       else rows.indexOfFirst { it.items == queue } + 1
            val names = listOf("Todos" to total) + rows.map { it.title to it.items.size }
            lateinit var catAdapter: CategoryAdapter
            catAdapter = CategoryAdapter(names, category,
                onSelect = { i ->                      // espera o foco assentar antes de trocar a lista
                    pending = i
                    catAdapter.setSelected(i)
                    cats.removeCallbacks(pick)
                    cats.postDelayed(pick, 150)
                },
                onClick = { i -> cats.removeCallbacks(pick); showCategory(i); focusChannel(6) })
            cats.adapter = catAdapter
            cats.scrollToPosition(category)
            fill()
            focusChannel(6)
        }
    }

    fun close() {
        job?.cancel()
        cats.removeCallbacks(pick)
        root.visibility = View.GONE
    }

    private fun showCategory(i: Int) {
        if (i == category || !isOpen) return
        category = i
        fill()
    }

    private fun fill() {
        items = (if (category == 0) rows.flatMap { it.items } else rows.getOrNull(category - 1)?.items.orEmpty())
            .filter { it.payload is StreamRef }
        val current = items.indexOfFirst { (it.payload as StreamRef).url == playingUrl }
        val a = LiveOverlayAdapter(items, ::loadNow, { pos -> val list = items; close(); onPick(list, pos) })
        adapter = a
        channels.adapter = a
        a.selected = current
        channels.scrollToPosition(current.coerceAtLeast(0))
    }

    private fun focusChannel(tries: Int) {
        val pos = (adapter?.selected ?: 0).coerceAtLeast(0)
        val v = (channels.layoutManager as LinearLayoutManager).findViewByPosition(pos)
        if (v != null) v.requestFocus()
        else if (tries > 0) channels.postDelayed({ if (isOpen) focusChannel(tries - 1) }, 40)
    }

    private fun loadNow(pos: Int) {
        val a = adapter ?: return
        val ref = items.getOrNull(pos)?.payload as? StreamRef ?: return
        activity.lifecycleScope.launch {
            val e = limiter.withPermit { PlaybackQueue.repo?.nowNext(ref) }
            if (a === adapter) a.setNow(pos, e)
        }
    }
}

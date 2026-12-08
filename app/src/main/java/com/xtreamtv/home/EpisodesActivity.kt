package com.xtreamtv.home

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import com.xtreamtv.R
import kotlinx.coroutines.launch

/** Temporadas à esquerda, episódios à direita. Ao escolher um, abre o player. */
class EpisodesActivity : AppCompatActivity() {

    private var byseason: Map<Int, List<Episode>> = emptyMap()
    private var seriesTitle = ""
    private var seriesImage: String? = null
    private var seriesSub = ""
    private var seriesDesc = ""
    private lateinit var episodeList: RecyclerView
    private lateinit var seasonList: RecyclerView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_episodes)

        val seriesId = intent.getStringExtra(EXTRA_ID).orEmpty()
        seriesTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        seriesImage = intent.getStringExtra(EXTRA_IMAGE)
        seriesSub = intent.getStringExtra(EXTRA_SUB).orEmpty()
        seriesDesc = intent.getStringExtra(EXTRA_DESC).orEmpty()

        findViewById<TextView>(R.id.txtSeries).text = seriesTitle
        findViewById<TextView>(R.id.txtSub).text = seriesSub
        findViewById<ImageView>(R.id.poster).load(seriesImage)

        episodeList = findViewById(R.id.episodeList)
        episodeList.layoutManager = LinearLayoutManager(this)
        seasonList = findViewById(R.id.seasonList)
        seasonList.layoutManager = LinearLayoutManager(this)

        val cfg = SourceStore(this).load()
        if (cfg == null) { finish(); return }
        lifecycleScope.launch {
            val eps = try {
                ContentRepository(this@EpisodesActivity, cfg).episodes(SeriesRef(seriesId))
            } catch (e: Exception) { emptyList() }
            findViewById<View>(R.id.loading).visibility = View.GONE
            if (eps.isEmpty()) {
                findViewById<TextView>(R.id.txtEmpty).apply {
                    text = "Nenhum episódio encontrado."; visibility = View.VISIBLE
                }
                return@launch
            }
            byseason = eps.groupBy { it.season }.toSortedMap()
            seasonList.adapter = SeasonAdapter(byseason.keys.toList()) { showSeason(it) }
            showSeason(byseason.keys.first())
        }
    }

    private fun showSeason(season: Int) {
        val list = byseason[season].orEmpty()
        episodeList.adapter = EpisodeAdapter(list) { ep -> play(season, ep) }
    }

    private fun play(season: Int, ep: Episode) {
        val label = if (season > 0) "T$season E${ep.number}" else "Ep. ${ep.number}"
        val title = "$seriesTitle · $label"
        val item = HomeItem(id = ep.stream.url, title = title, subtitle = seriesSub,
            imageUrl = seriesImage, description = seriesDesc, isSeries = true)
        startActivity(VodPlayerActivity.intent(this, item, ep.stream.url, tab = 2))
    }

    // ----- adapters -----
    private class SeasonAdapter(val seasons: List<Int>, val onSelect: (Int) -> Unit) :
        RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var active = 0
        override fun getItemCount() = seasons.size
        override fun onCreateViewHolder(p: ViewGroup, t: Int) = object : RecyclerView.ViewHolder(
            LayoutInflater.from(p.context).inflate(R.layout.item_season, p, false)) {}
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
            val tv = h.itemView as TextView
            val s = seasons[i]
            tv.text = if (s > 0) "Temporada $s" else "Episódios"
            tv.isActivated = i == active
            val select = select@{
                val pos = h.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@select
                val old = active; active = pos
                // adiado: notificar durante o layout do RecyclerView derrubaria o app
                h.itemView.post { notifyItemChanged(old); notifyItemChanged(active) }
                onSelect(s)
            }
            tv.setOnClickListener { select() }
            tv.setOnFocusChangeListener { _, f -> if (f && active != h.bindingAdapterPosition) select() }
        }
    }

    private class EpisodeAdapter(val items: List<Episode>, val onClick: (Episode) -> Unit) :
        RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = items.size
        override fun onCreateViewHolder(p: ViewGroup, t: Int) = object : RecyclerView.ViewHolder(
            LayoutInflater.from(p.context).inflate(R.layout.item_episode, p, false)) {}
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
            val ep = items[i]
            h.itemView.findViewById<TextView>(R.id.epNumber).text = "E${ep.number}"
            h.itemView.findViewById<TextView>(R.id.epTitle).text = ep.title.ifBlank { "Episódio ${ep.number}" }
            h.itemView.setOnClickListener { onClick(ep) }
        }
    }

    companion object {
        const val EXTRA_ID = "id"
        const val EXTRA_TITLE = "title"
        const val EXTRA_IMAGE = "image"
        const val EXTRA_SUB = "sub"
        const val EXTRA_DESC = "desc"

        fun intent(ctx: Context, item: HomeItem, ref: SeriesRef) =
            Intent(ctx, EpisodesActivity::class.java)
                .putExtra(EXTRA_ID, ref.seriesId).putExtra(EXTRA_TITLE, item.title)
                .putExtra(EXTRA_IMAGE, item.imageUrl).putExtra(EXTRA_SUB, item.subtitle).putExtra(EXTRA_DESC, item.description)
    }
}

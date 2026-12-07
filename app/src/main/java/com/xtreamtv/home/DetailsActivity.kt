package com.xtreamtv.home

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import coil.load
import com.xtreamtv.R
import kotlinx.coroutines.launch

/**
 * Detalhes de um filme ou série: capa, sinopse, elenco, classificação indicativa e duração.
 * Abre ao selecionar um título; o botão leva ao player (filme) ou à lista de episódios (série).
 * Mostra de imediato o que a Home já sabe e completa com get_vod_info / get_series_info.
 */
class DetailsActivity : AppCompatActivity() {

    private lateinit var item: HomeItem
    private var streamUrl: String? = null
    private var seriesId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_details)

        streamUrl = intent.getStringExtra(EXTRA_URL)
        seriesId = intent.getStringExtra(EXTRA_SERIES_ID)
        item = HomeItem(
            id = intent.getStringExtra(EXTRA_ID).orEmpty(),
            title = intent.getStringExtra(EXTRA_TITLE).orEmpty(),
            subtitle = intent.getStringExtra(EXTRA_SUB).orEmpty(),
            imageUrl = intent.getStringExtra(EXTRA_IMAGE),
            description = intent.getStringExtra(EXTRA_DESC).orEmpty(),
            isSeries = seriesId != null
        )

        findViewById<TextView>(R.id.txtTitle).text = item.title
        findViewById<TextView>(R.id.txtGenres).text = item.subtitle
        findViewById<TextView>(R.id.txtPlot).text = item.description.ifBlank { "Sem sinopse disponível." }
        findViewById<ImageView>(R.id.poster).load(item.imageUrl)
        findViewById<ImageView>(R.id.backdrop).load(item.imageUrl) { crossfade(200) }

        val play = findViewById<TextView>(R.id.btnPlay)
        play.text = if (item.isSeries) "Ver episódios" else "Assistir"
        play.setOnClickListener { onPlay() }
        play.requestFocus()

        val cfg = SourceStore(this).load() ?: return
        val repo = ContentRepository(this, cfg)
        lifecycleScope.launch {
            val info = if (item.isSeries) repo.seriesInfo(SeriesRef(seriesId.orEmpty()), item.title)
                       else streamUrl?.let { repo.vodInfo(it, item.title) }
            if (info != null) show(info)
        }
    }

    private fun show(info: VodInfo) {
        if (info.plot.isNotBlank()) findViewById<TextView>(R.id.txtPlot).text = info.plot
        if (info.genre.isNotBlank()) findViewById<TextView>(R.id.txtGenres).text = info.genre

        // classificação indicativa em selo; ano, duração e nota na linha ao lado
        findViewById<TextView>(R.id.txtAge).apply {
            val age = info.ageRating.trim()
            if (age.isNotBlank()) {
                text = if (age.all(Char::isDigit) && age != "0") "$age+" else age
                visibility = View.VISIBLE
            }
        }
        findViewById<TextView>(R.id.txtMeta).text = listOfNotNull(
            info.year.takeIf { it.isNotBlank() },
            info.duration.takeIf { it.isNotBlank() },
            info.rating.takeIf { it.isNotBlank() }?.let { "★ $it" }
        ).joinToString("  ·  ")

        findViewById<TextView>(R.id.txtCast).apply {
            if (info.cast.isNotBlank()) { text = "Elenco: ${info.cast}"; visibility = View.VISIBLE }
        }
        findViewById<TextView>(R.id.txtDirector).apply {
            if (info.director.isNotBlank()) { text = "Direção: ${info.director}"; visibility = View.VISIBLE }
        }
        if (info.backdrop.isNotBlank()) findViewById<ImageView>(R.id.backdrop).load(info.backdrop) { crossfade(200) }
    }

    private fun onPlay() {
        val sid = seriesId
        val url = streamUrl
        when {
            sid != null -> startActivity(EpisodesActivity.intent(this, item, SeriesRef(sid)))
            url != null -> {
                if (PlaybackQueue.repo == null) {
                    SourceStore(this).load()?.let { PlaybackQueue.set(emptyList(), -1, ContentRepository(this, it)) }
                }
                startActivity(VodPlayerActivity.intent(this, item, url, tab = 1))
            }
        }
    }

    companion object {
        private const val EXTRA_ID = "id"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_SUB = "sub"
        private const val EXTRA_IMAGE = "image"
        private const val EXTRA_DESC = "desc"
        private const val EXTRA_URL = "url"
        private const val EXTRA_SERIES_ID = "seriesId"

        /** Filme: passe [url]. Série: passe [seriesId]. */
        fun intent(ctx: Context, item: HomeItem, url: String? = null, seriesId: String? = null) =
            Intent(ctx, DetailsActivity::class.java)
                .putExtra(EXTRA_ID, item.id).putExtra(EXTRA_TITLE, item.title)
                .putExtra(EXTRA_SUB, item.subtitle).putExtra(EXTRA_IMAGE, item.imageUrl)
                .putExtra(EXTRA_DESC, item.description)
                .putExtra(EXTRA_URL, url).putExtra(EXTRA_SERIES_ID, seriesId)
    }
}

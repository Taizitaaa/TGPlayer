package com.xtreamtv.home

import android.content.Context
import android.content.Intent
import android.graphics.Outline
import android.os.Bundle
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.crossfade
import coil3.request.placeholder
import coil3.request.error
import com.xtreamtv.R
import kotlinx.coroutines.launch

/**
 * Detalhes de filme e série na mesma tela: capa grande, título, sinopse e botão de assistir.
 * Nas séries, os episódios aparecem logo abaixo em cards, com seletor de temporada.
 * Mostra de imediato o que a Home já sabe e completa com get_vod_info / get_series_info.
 */
class DetailsActivity : AppCompatActivity() {

    private lateinit var item: HomeItem
    private lateinit var history: WatchHistory
    private var streamUrl: String? = null
    private var seriesId: String? = null
    private var backdropUrl: String? = null

    private var byseason: Map<Int, List<Episode>> = emptyMap()
    private var season = -1
    private var playTarget: Episode? = null          // série: episódio que o botão toca
    private var playStartMs = 0L
    private lateinit var episodeList: RecyclerView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_details)
        history = WatchHistory(this)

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
        backdropUrl = item.imageUrl

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<TextView>(R.id.txtTitle).text = item.title
        findViewById<TextView>(R.id.txtPlot).text = item.description.ifBlank { "Sem sinopse disponível." }
        setGenre(item.subtitle)
        findViewById<TextView>(R.id.txtMeta).text = if (item.isSeries) "Série" else "Filme"
        findViewById<ImageView>(R.id.backdrop).also { bd -> loadBackdrop(bd, item.imageUrl) }

        episodeList = findViewById(R.id.episodeList)
        episodeList.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)

        val play = findViewById<TextView>(R.id.btnPlay)
        play.setOnClickListener { onPlay() }
        play.requestFocus()

        if (item.isSeries) {
            findViewById<View>(R.id.episodesBox).visibility = View.VISIBLE
        } else {
            val saved = streamUrl?.let { history.progress(1, it) }
            if (saved != null && saved.second > 0) play.text = "\u25B6  Continuar assistindo"
        }

        val cfg = SourceStore(this).load() ?: return
        val repo = ContentRepository(this, cfg)
        lifecycleScope.launch {
            val info = try {
                if (item.isSeries) repo.seriesInfo(SeriesRef(seriesId.orEmpty()), item.title)
                else streamUrl?.let { repo.vodInfo(it, item.title) }
            } catch (e: Exception) { null }
            if (info != null) show(info)
        }
        if (item.isSeries) lifecycleScope.launch {
            val eps = try { repo.episodes(SeriesRef(seriesId.orEmpty())) } catch (e: Exception) { emptyList() }
            showEpisodes(eps)
        }
    }

    // ---------- destaque ----------
    private fun setGenre(genre: String) {
        val first = genre.split(",", "/").first().trim()
        findViewById<TextView>(R.id.txtGenres).apply {
            text = first
            visibility = if (first.isBlank()) View.GONE else View.VISIBLE
        }
    }

    private fun show(info: VodInfo) {
        if (info.plot.isNotBlank()) findViewById<TextView>(R.id.txtPlot).text = info.plot
        if (info.genre.isNotBlank()) setGenre(info.genre)

        // nota em destaque (estrela dourada) e classificação indicativa em selo
        findViewById<TextView>(R.id.txtRating).apply {
            val r = info.rating.trim()
            if (r.isNotBlank()) {
                text = SpannableString("$r ★").apply {
                    setSpan(ForegroundColorSpan(ContextCompat.getColor(context, R.color.pb_gold)), length - 1, length, 0)
                }
                visibility = View.VISIBLE
            }
        }
        findViewById<TextView>(R.id.txtAge).apply {
            val age = info.ageRating.trim().takeUnless { it.equals("L", ignoreCase = true) }.orEmpty()   // "L" (livre) não aparece
            if (age.isNotBlank()) {
                text = if (age.all(Char::isDigit) && age != "0") "$age+" else age
                visibility = View.VISIBLE
            }
        }
        val seasons = info.seasons.takeIf { it > 0 }?.let { if (it == 1) "1 temporada" else "$it temporadas" }
        findViewById<TextView>(R.id.txtMeta).text = listOfNotNull(
            info.year.takeIf { it.isNotBlank() },
            seasons ?: info.duration.takeIf { it.isNotBlank() }
        ).joinToString("  ·  ").ifBlank { if (item.isSeries) "Série" else "Filme" }

        findViewById<TextView>(R.id.txtCast).apply {
            if (info.cast.isNotBlank()) { text = "Elenco: ${info.cast}"; visibility = View.VISIBLE }
        }
        findViewById<TextView>(R.id.txtDirector).apply {
            if (info.director.isNotBlank()) { text = "Direção: ${info.director}"; visibility = View.VISIBLE }
        }
        if (info.backdrop.isNotBlank()) {
            backdropUrl = info.backdrop
            findViewById<ImageView>(R.id.backdrop).also { bd -> loadBackdrop(bd, info.backdrop) }
            episodeList.adapter?.notifyDataSetChanged()      // miniaturas sem imagem passam a usar a capa horizontal
        }
    }

    /**
     * Banner (horizontal): preenche a tela toda, cortando mais embaixo que em cima, com zoom lento.
     * Pôster (vertical, quando o banner ainda não chegou): fica com a altura toda, encostado na direita,
     * em vez de ampliar o meio do pôster até ficar borrado.
     */
    private fun loadBackdrop(bd: ImageView, url: String?) {
        if (url.isNullOrBlank()) return
        bd.scaleType = ImageView.ScaleType.MATRIX
        bd.load(url) {
            crossfade(700)
            listener(object : ImageRequest.Listener {
                override fun onSuccess(request: ImageRequest, result: SuccessResult) {
                    val dw = result.image.width.toFloat(); val dh = result.image.height.toFloat()
                    bd.post {
                        val vw = bd.width.toFloat(); val vh = bd.height.toFloat()
                        if (vw <= 0f || vh <= 0f || dw <= 0f || dh <= 0f) return@post
                        val m = android.graphics.Matrix()
                        if (dw >= dh) {
                            val s = maxOf(vw / dw, vh / dh)
                            m.setScale(s, s)
                            m.postTranslate((vw - dw * s) / 2f, (vh - dh * s) * 0.2f)
                        } else {
                            val s = vh / dh
                            m.setScale(s, s)
                            m.postTranslate(vw - dw * s - 24f * bd.resources.displayMetrics.density, 0f)
                        }
                        bd.imageMatrix = m
                        if (dw >= dh) BackdropFx.start(bd, durationMs = 18_000L, restart = false)
                        else BackdropFx.stop(bd)
                    }
                }
            })
        }
    }

    // ---------- episódios ----------
    private fun showEpisodes(eps: List<Episode>) {
        val empty = findViewById<TextView>(R.id.txtEmpty)
        if (eps.isEmpty()) { empty.text = "Nenhum episódio encontrado."; return }
        empty.visibility = View.GONE
        byseason = eps.groupBy { it.season }.toSortedMap()

        // o botão continua de onde parou; sem histórico, começa no primeiro episódio
        val byUrl = eps.associateBy { it.stream.url }
        val last = history.latestAmong(2, byUrl.keys)?.let { byUrl[it] }
        playTarget = last ?: eps.firstOrNull { it.season > 0 } ?: eps.first()
        playStartMs = last?.let { history.progress(2, it.stream.url)?.second } ?: 0L
        findViewById<TextView>(R.id.btnPlay).text =
            if (last != null) "\u25B6  Continuar assistindo" else "\u25B6  Assistir"
        playTarget?.let { t ->
            findViewById<TextView>(R.id.txtNow).apply {
                text = if (t.season > 0) "Temporada ${t.season}  ·  Episódio ${t.number}" else "Episódio ${t.number}"
                visibility = View.VISIBLE
            }
        }

        val btn = findViewById<TextView>(R.id.btnSeason)
        if (byseason.size > 1) {
            btn.visibility = View.VISIBLE
            btn.setOnClickListener { chooseSeason() }
        }
        showSeason(playTarget?.season ?: byseason.keys.first())
    }

    private fun seasonLabel(s: Int) = if (s > 0) "Temporada $s" else "Episódios"

    private fun chooseSeason() {
        val keys = byseason.keys.toList()
        AlertDialog.Builder(this)
            .setTitle("Temporadas")
            .setItems(keys.map(::seasonLabel).toTypedArray()) { _, i -> showSeason(keys[i]) }
            .show()
    }

    private fun showSeason(s: Int) {
        season = s
        findViewById<TextView>(R.id.btnSeason).text = seasonLabel(s) + "   \u25BE"
        episodeList.adapter = EpisodeAdapter(byseason[s].orEmpty(), history, { backdropUrl }) { ep -> playEpisode(ep, 0L) }
        episodeList.scrollToPosition(0)
    }

    private fun playEpisode(ep: Episode, startMs: Long) {
        val label = if (ep.season > 0) "T${ep.season} E${ep.number}" else "Ep. ${ep.number}"
        val epItem = HomeItem(id = ep.stream.url, title = "${item.title} · $label", subtitle = item.subtitle,
            imageUrl = item.imageUrl, description = item.description, isSeries = true)
        // se o episódio já foi começado, retoma de onde parou
        val pos = if (startMs > 0) startMs else history.progress(2, ep.stream.url)?.second ?: 0L
        startActivity(VodPlayerActivity.intent(this, epItem, ep.stream.url, tab = 2, startMs = pos))
    }

    private fun onPlay() {
        if (item.isSeries) {
            val t = playTarget
            if (t == null) { Toast.makeText(this, "Carregando episódios…", Toast.LENGTH_SHORT).show(); return }
            playEpisode(t, playStartMs)
            return
        }
        val url = streamUrl ?: return
        if (PlaybackQueue.repo == null) {
            SourceStore(this).load()?.let { PlaybackQueue.set(emptyList(), -1, ContentRepository(this, it)) }
        }
        val pos = history.progress(1, url)?.second ?: 0L
        startActivity(VodPlayerActivity.intent(this, item, url, tab = 1, startMs = pos))
    }

    override fun onPause() {
        BackdropFx.stop(findViewById(R.id.backdrop))
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        findViewById<ImageView>(R.id.backdrop).let { bd ->
            val d = bd.drawable
            if (d != null && d.intrinsicWidth >= d.intrinsicHeight) BackdropFx.start(bd, durationMs = 18_000L)
        }
        // voltou do player: atualiza as barras de progresso e o botão "Continuar assistindo"
        episodeList.adapter?.notifyDataSetChanged()
        if (item.isSeries && byseason.isNotEmpty()) {
            val all = byseason.values.flatten()
            val byUrl = all.associateBy { it.stream.url }
            history.latestAmong(2, byUrl.keys)?.let { byUrl[it] }?.let { last ->
                playTarget = last
                playStartMs = history.progress(2, last.stream.url)?.second ?: 0L
                findViewById<TextView>(R.id.btnPlay).text = "\u25B6  Continuar assistindo"
                findViewById<TextView>(R.id.txtNow).text =
                    if (last.season > 0) "Temporada ${last.season}  ·  Episódio ${last.number}" else "Episódio ${last.number}"
            }
        }
    }

    // ---------- cards de episódio ----------
    private class EpisodeAdapter(
        val items: List<Episode>,
        val history: WatchHistory,
        val fallback: () -> String?,
        val onClick: (Episode) -> Unit
    ) : RecyclerView.Adapter<EpisodeAdapter.VH>() {

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val image: ImageView = v.findViewById(R.id.epImage)
            val number: TextView = v.findViewById(R.id.epNumber)
            val rating: TextView = v.findViewById(R.id.epRating)
            val title: TextView = v.findViewById(R.id.epTitle)
            val progress: ProgressBar = v.findViewById(R.id.epProgress)
        }

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(p: ViewGroup, t: Int): VH {
            val h = VH(LayoutInflater.from(p.context).inflate(R.layout.item_episode, p, false))
            val radius = 14f * p.resources.displayMetrics.density
            h.itemView.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
                }
            }
            h.itemView.clipToOutline = true
            h.itemView.setOnClickListener {
                val pos = h.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) onClick(items[pos])
            }
            h.itemView.setOnFocusChangeListener { v, focused ->
                val s = if (focused) 1.08f else 1f
                v.animate().scaleX(s).scaleY(s).setDuration(120).start()
                v.translationZ = if (focused) 8f else 0f
            }
            return h
        }

        override fun onBindViewHolder(h: VH, i: Int) {
            val ep = items[i]
            h.number.text = "Episódio ${ep.number}"
            h.title.text = ep.title.ifBlank { "Episódio ${ep.number}" }
            h.rating.apply {
                text = if (ep.rating.isNotBlank()) "${ep.rating} ★" else ""
                visibility = if (ep.rating.isNotBlank()) View.VISIBLE else View.GONE
            }
            val img = ep.image.ifBlank { fallback().orEmpty() }
            if (img.isBlank()) h.image.setImageResource(R.drawable.bg_placeholder)
            else h.image.load(img) {
                crossfade(false)
                placeholder(R.drawable.bg_placeholder)
                error(R.drawable.bg_placeholder)
            }
            val pct = history.progress(2, ep.stream.url)?.first ?: -1
            h.progress.visibility = if (pct >= 0) View.VISIBLE else View.GONE
            h.progress.progress = pct.coerceIn(0, 100)
        }

        override fun onViewRecycled(h: VH) { h.itemView.animate().cancel() }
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

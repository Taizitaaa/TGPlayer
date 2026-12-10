package com.xtreamtv.home

import android.content.Context
import android.content.Intent
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Outline
import android.graphics.Shader
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.ScrollView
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
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.request.transformations
import coil3.request.placeholder
import coil3.request.error
import coil3.size.Scale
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
    private lateinit var seasonTabs: RecyclerView
    private var seasonAdapter: SeasonAdapter? = null
    private lateinit var scroll: ScrollView
    private val trailer by lazy { HeroTrailer(findViewById<FrameLayout>(R.id.heroMedia), 1) }   // 0 = imagem, 1 = trailer, depois o degradê
    private var trailerId = ""
    private val marks by lazy { UserMarks(this) }
    private val markKey get() = if (item.isSeries) "s" + seriesId.orEmpty() else streamUrl.orEmpty()
    private val castStrip by lazy { CastStrip(findViewById(R.id.castRow), max = 14, faceDp = 76, slotDp = 96, textSp = 12f) }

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

        scroll = findViewById(R.id.detailsScroll)
        // o topo ocupa a tela toda, menos uma faixa embaixo onde aparecem as temporadas e o começo dos episódios
        findViewById<View>(R.id.hero).let { h ->
            h.layoutParams = h.layoutParams.apply { height = resources.displayMetrics.heightPixels - (140 * resources.displayMetrics.density).toInt() }
        }
        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<TextView>(R.id.txtTitle).text = item.title
        findViewById<TextView>(R.id.txtPlot).text = item.description.ifBlank { "Sem sinopse disponível." }
        setGenre(item.subtitle)
        findViewById<TextView>(R.id.txtMeta).text = if (item.isSeries) "Série" else "Filme"
        findViewById<ImageView>(R.id.backdrop).also { bd -> loadBackdrop(bd, item.imageUrl) }
        loadHero(item.imageUrl)

        episodeList = findViewById(R.id.episodeList)
        episodeList.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        seasonTabs = findViewById(R.id.seasonTabs)
        seasonTabs.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        seasonTabs.itemAnimator = null

        val play = findViewById<TextView>(R.id.btnPlay)
        play.setOnClickListener { onPlay() }
        play.requestFocus()
        val trailerBtn = findViewById<View>(R.id.btnTrailer)
        trailerBtn.setOnClickListener { toggleTrailer() }
        trailer.onFailed = { Toast.makeText(this, "Trailer indisponível para este título.", Toast.LENGTH_SHORT).show() }
        findViewById<View>(R.id.btnRestart).setOnClickListener { restartFromBeginning() }
        bindMarkButtons()
        // voltar o foco para os botões do topo traz a tela de volta ao começo
        listOf<View>(play, trailerBtn, findViewById(R.id.btnRestart), findViewById(R.id.btnBack),
            findViewById(R.id.btnWatched), findViewById(R.id.btnList), findViewById(R.id.btnFav)).forEach { v ->
            v.setOnFocusChangeListener { _, focused -> if (focused) scroll.smoothScrollTo(0, 0) }
        }
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (trailer.isActive) trailer.stop() else finish()     // Voltar primeiro para o trailer
            }
        })

        if (item.isSeries) {
            findViewById<View>(R.id.episodesBox).visibility = View.VISIBLE
        } else {
            val saved = streamUrl?.let { history.progress(1, it) }
            if (saved != null && saved.second > 0) {
                play.text = "\u25B6  Continuar assistindo"
                findViewById<View>(R.id.btnRestart).visibility = View.VISIBLE
            }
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
        val list = genre.split(",", "/").map { it.trim() }.filter { it.isNotEmpty() }.take(3).joinToString("  |  ")
        findViewById<TextView>(R.id.txtGenres).apply {
            text = list
            visibility = if (list.isBlank()) View.GONE else View.VISIBLE
        }
    }

    private fun show(info: VodInfo) {
        if (info.plot.isNotBlank() && !(item.isSeries && !playTarget?.plot.isNullOrBlank())) findViewById<TextView>(R.id.txtPlot).text = info.plot
        if (info.genre.isNotBlank()) setGenre(info.genre)

        // nota em destaque (estrela dourada) e classificação indicativa em selo
        findViewById<TextView>(R.id.txtRating).apply {
            val r = info.rating.trim()
            if (r.isNotBlank()) {
                text = SpannableString("★ $r").apply {
                    setSpan(ForegroundColorSpan(ContextCompat.getColor(context, R.color.pb_gold)), 0, 1, 0)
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

        if (!item.isSeries) bindMedia(info.media)
        val members = CastStrip.membersOf(info)
        if (members.isNotEmpty() && PlayerPrefs(this).showCast) {
            findViewById<View>(R.id.castBox).visibility = View.VISIBLE
            castStrip.bind(members, true)
        }
        findViewById<TextView>(R.id.txtDirector).apply {
            if (info.director.isNotBlank()) { text = "Direção: ${info.director}"; visibility = View.VISIBLE }
        }
        if (info.trailer.isNotBlank() && !Perf.lowRam(this)) {       // TV de 2 GB: o WebView do trailer pesa demais
            trailerId = info.trailer
            findViewById<View>(R.id.btnTrailer).visibility = View.VISIBLE
        }
        if (info.backdrop.isNotBlank()) {
            backdropUrl = info.backdrop
            loadHero(info.backdrop)
            findViewById<ImageView>(R.id.backdrop).also { bd -> loadBackdrop(bd, info.backdrop) }
            episodeList.adapter?.notifyDataSetChanged()      // miniaturas sem imagem passam a usar a capa horizontal
        }
    }

    /**
     * Imagem nítida do topo. Banner (horizontal): preenche a área toda, cortando mais embaixo que em cima.
     * Pôster (vertical, quando o banner ainda não chegou): fica com a altura toda, encostado na direita,
     * em vez de ampliar o meio do pôster até ficar borrado.
     */
    private fun loadHero(url: String?) {
        if (url.isNullOrBlank()) return
        val iv = findViewById<ImageView>(R.id.heroImage)
        iv.scaleType = ImageView.ScaleType.MATRIX
        iv.load(url) {
            crossfade(500)
            listener(object : ImageRequest.Listener {
                override fun onSuccess(request: ImageRequest, result: SuccessResult) {
                    val dw = result.image.width.toFloat(); val dh = result.image.height.toFloat()
                    iv.post {
                        val vw = iv.width.toFloat(); val vh = iv.height.toFloat()
                        if (vw <= 0f || vh <= 0f || dw <= 0f || dh <= 0f) return@post
                        val m = android.graphics.Matrix()
                        if (dw >= dh) {
                            val s = maxOf(vw / dw, vh / dh)
                            m.setScale(s, s)
                            m.postTranslate((vw - dw * s) / 2f, (vh - dh * s) * 0.2f)
                        } else {
                            val s = vh / dh
                            m.setScale(s, s)
                            m.postTranslate(vw - dw * s - 24f * iv.resources.displayMetrics.density, 0f)
                        }
                        iv.imageMatrix = m
                    }
                }
            })
        }
    }

    private fun toggleTrailer() {
        if (trailer.isActive) { trailer.stop(); scroll.smoothScrollTo(0, 0); return }
        if (trailerId.isBlank()) return
        scroll.smoothScrollTo(0, 0)
        trailer.play(trailerId)
    }

    /** "Do início": toca de novo desde o começo, ignorando onde a pessoa tinha parado. */
    private fun restartFromBeginning() {
        if (item.isSeries) { playTarget?.let { playEpisode(it, 0L, fresh = true) }; return }
        val url = streamUrl ?: return
        startActivity(VodPlayerActivity.intent(this, item, url, tab = 1, startMs = 0L))
    }

    /**
     * Fundo estilo tvOS: a capa vira só manchas de cor borradas e saturadas ocupando a tela inteira.
     * O desfoque é feito de verdade (BlurTransformation) em qualquer Android; antes só o Android 12+ borrava
     * e nas outras TVs ficava uma imagem minúscula ampliada, com aspecto embaçado e quadriculado.
     */
    private fun loadBackdrop(bd: ImageView, url: String?) {
        if (url.isNullOrBlank()) return
        bd.scaleType = ImageView.ScaleType.CENTER_CROP
        bd.colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(1.8f) })
        bd.load(url) {
            size(160, 90)
            scale(Scale.FILL)
            allowHardware(false)
            transformations(BlurTransformation())
            crossfade(600)
        }
    }

    // ---------- botões redondos: assistido, minha lista, favorito ----------
    private fun bindMarkButtons() {
        fun setup(id: Int, kind: UserMarks.Kind, off: Int, on: Int, msgOn: String, msgOff: String) {
            val b = findViewById<ImageView>(id)
            fun paint(state: Boolean) {
                b.setImageResource(if (state) on else off)
                b.imageTintList = ContextCompat.getColorStateList(this, if (state) R.color.hero_icon_on else R.color.hero_btn_text)
            }
            paint(marks.has(kind, markKey))
            b.setOnClickListener {
                val now = marks.toggle(kind, markKey)
                paint(now)
                Toast.makeText(this, if (now) msgOn else msgOff, Toast.LENGTH_SHORT).show()
            }
        }
        setup(R.id.btnWatched, UserMarks.Kind.WATCHED, R.drawable.ic_eye, R.drawable.ic_eye, "Marcado como assistido", "Desmarcado")
        setup(R.id.btnList, UserMarks.Kind.LIST, R.drawable.ic_bookmark_line, R.drawable.ic_bookmark_fill, "Adicionado à minha lista", "Removido da minha lista")
        setup(R.id.btnFav, UserMarks.Kind.FAV, R.drawable.ic_star_line, R.drawable.ic_star_fill, "Adicionado aos favoritos", "Removido dos favoritos")
    }

    // ---------- painel de informações técnicas ----------
    /** Preenche as colunas Mediainfo / Vídeo / Áudio / Legendas; coluna sem dados some, e sem nenhum dado o painel inteiro some. */
    private fun bindMedia(m: MediaInfo?) {
        val box = findViewById<View>(R.id.mediaBox)
        if (m == null || m.isEmpty) { box.visibility = View.GONE; return }
        fun fill(col: Int, rows: Int, data: List<Pair<String, String>>): Boolean {
            val host = findViewById<LinearLayout>(rows)
            host.removeAllViews()
            val shown = data.filter { it.second.isNotBlank() }
            shown.forEach { (label, value) ->
                host.addView(TextView(this).apply {
                    val line = "$label  |  $value"
                    text = SpannableString(line).apply {
                        setSpan(ForegroundColorSpan(0x99FFFFFF.toInt()), 0, label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    setTextColor(0xFFFFFFFF.toInt())
                    textSize = 14f
                    setPadding(0, 0, 0, (8 * resources.displayMetrics.density).toInt())
                })
            }
            findViewById<View>(col).visibility = if (shown.isEmpty()) View.GONE else View.VISIBLE
            return shown.isNotEmpty()
        }
        val any = listOf(
            fill(R.id.colInfo, R.id.rowsInfo, listOf("Arquivo" to m.filename, "Contêiner" to m.container)),
            fill(R.id.colVideo, R.id.rowsVideo, listOf(
                "Codec" to m.vCodec, "Resolução" to m.resolution, "Bitrate" to m.vBitrate, "Proporção" to m.aspect,
                "Quadros" to m.fps, "Espaço de cor" to m.colorSpace, "Profundidade" to m.bitDepth, "Perfil" to m.profile)),
            fill(R.id.colAudio, R.id.rowsAudio, listOf(
                "Codec" to m.aCodec, "Canais" to m.channels, "Bitrate" to m.aBitrate,
                "Layout" to m.layout, "Idiomas" to m.languages)),
            fill(R.id.colSubs, R.id.rowsSubs, listOf("Idiomas" to m.subtitles))
        ).any { it }
        box.visibility = if (any) View.VISIBLE else View.GONE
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
        refreshNow()

        val keys = byseason.keys.toList()
        seasonAdapter = SeasonAdapter(keys, ::seasonLabel) { showSeason(it) }
        seasonTabs.adapter = seasonAdapter
        showSeason(playTarget?.season ?: keys.first())
    }

    /** Centro do topo: "T2 · E9 · Nome" e a sinopse do episódio que o botão vai tocar. */
    private fun refreshNow() {
        val t = playTarget ?: return
        findViewById<TextView>(R.id.txtNow).apply {
            val name = t.title.ifBlank { "Episódio ${t.number}" }
            text = (if (t.season > 0) "T${t.season}  ·  E${t.number}  ·  " else "E${t.number}  ·  ") + name
            visibility = View.VISIBLE
        }
        if (t.plot.isNotBlank()) findViewById<TextView>(R.id.txtPlot).text = t.plot
        bindMedia(t.media)
        findViewById<View>(R.id.btnRestart).visibility = if (playStartMs > 0) View.VISIBLE else View.GONE
    }

    private fun seasonLabel(s: Int) = if (s > 0) "Temporada $s" else "Episódios"

    private fun showSeason(s: Int) {
        if (s == season && episodeList.adapter != null) return
        season = s
        seasonAdapter?.setSelected(s)
        episodeList.adapter = EpisodeAdapter(byseason[s].orEmpty(), history, { backdropUrl }) { ep -> playEpisode(ep, 0L) }
        episodeList.scrollToPosition(0)
    }

    /** Abas de temporada (estilo tvOS): ao passar o foco a lista de episódios troca; OK também escolhe. */
    private class SeasonAdapter(
        val keys: List<Int>, val label: (Int) -> String, val onPick: (Int) -> Unit
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var selected = Int.MIN_VALUE
        private var rv: RecyclerView? = null

        override fun getItemCount() = keys.size
        override fun onAttachedToRecyclerView(r: RecyclerView) { rv = r }
        override fun onDetachedFromRecyclerView(r: RecyclerView) { if (rv === r) rv = null }

        override fun onCreateViewHolder(p: ViewGroup, t: Int): RecyclerView.ViewHolder {
            val v = LayoutInflater.from(p.context).inflate(R.layout.item_season, p, false)
            val h = object : RecyclerView.ViewHolder(v) {}
            v.setOnClickListener { val i = h.bindingAdapterPosition; if (i != RecyclerView.NO_POSITION) onPick(keys[i]) }
            v.setOnFocusChangeListener { _, focused ->
                val i = h.bindingAdapterPosition
                if (focused && i != RecyclerView.NO_POSITION) onPick(keys[i])
            }
            return h
        }

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
            (h.itemView as TextView).text = label(keys[i])
            h.itemView.isActivated = keys[i] == selected
        }

        fun setSelected(key: Int) {
            if (key == selected) return
            val old = keys.indexOf(selected); selected = key; val now = keys.indexOf(key)
            val apply = { if (old >= 0) notifyItemChanged(old); if (now >= 0) notifyItemChanged(now) }
            val r = rv
            if (r != null && (r.isComputingLayout || r.isLayoutRequested)) r.post { apply() } else apply()
        }
    }

    private fun playEpisode(ep: Episode, startMs: Long, fresh: Boolean = false) {
        val label = if (ep.season > 0) "T${ep.season} E${ep.number}" else "Ep. ${ep.number}"
        val epItem = HomeItem(id = ep.stream.url, title = "${item.title} · $label", subtitle = item.subtitle,
            imageUrl = item.imageUrl, description = item.description, isSeries = true)
        // se o episódio já foi começado, retoma de onde parou
        val pos = if (fresh) 0L else if (startMs > 0) startMs else history.progress(2, ep.stream.url)?.second ?: 0L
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

    override fun onStop() {
        if (trailer.isActive) trailer.stop()
        super.onStop()
    }

    override fun onDestroy() {
        trailer.destroy()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        // voltou do player: atualiza as barras de progresso e o botão "Continuar assistindo"
        episodeList.adapter?.notifyDataSetChanged()
        if (!item.isSeries) {
            val saved = streamUrl?.let { history.progress(1, it) }
            val resumed = saved != null && saved.second > 0
            findViewById<TextView>(R.id.btnPlay).text = if (resumed) "\u25B6  Continuar assistindo" else "\u25B6  Assistir"
            findViewById<View>(R.id.btnRestart).visibility = if (resumed) View.VISIBLE else View.GONE
        }
        if (item.isSeries && byseason.isNotEmpty()) {
            val all = byseason.values.flatten()
            val byUrl = all.associateBy { it.stream.url }
            history.latestAmong(2, byUrl.keys)?.let { byUrl[it] }?.let { last ->
                playTarget = last
                playStartMs = history.progress(2, last.stream.url)?.second ?: 0L
                findViewById<TextView>(R.id.btnPlay).text = "\u25B6  Continuar assistindo"
                refreshNow()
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
            val title: TextView = v.findViewById(R.id.epTitle)
            val plot: TextView = v.findViewById(R.id.epPlot)
            val meta: TextView = v.findViewById(R.id.epMeta)
            val progress: ProgressBar = v.findViewById(R.id.epProgress)
        }

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(p: ViewGroup, t: Int): VH {
            val h = VH(LayoutInflater.from(p.context).inflate(R.layout.item_episode, p, false))
            val radius = 18f * p.resources.displayMetrics.density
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
                val s = if (focused) 1.06f else 1f
                v.animate().scaleX(s).scaleY(s).setDuration(120).start()
                v.translationZ = if (focused) 8f else 0f
            }
            return h
        }

        override fun onBindViewHolder(h: VH, i: Int) {
            val ep = items[i]
            val name = ep.title.ifBlank { "Episódio ${ep.number}" }
            h.title.text = if (ep.number > 0 && !name.trimStart().startsWith("${ep.number}")) "${ep.number}. $name" else name
            h.plot.text = ep.plot.ifBlank { "Sem sinopse disponível." }
            h.meta.text = listOf(ep.meta, ep.rating.takeIf { it.isNotBlank() }?.let { "$it \u2605" }.orEmpty())
                .filter { it.isNotBlank() }.joinToString("  \u2022  ")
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

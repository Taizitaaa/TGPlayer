package com.xtreamtv.home

import android.content.Context
import android.content.pm.ActivityInfo
import android.media.audiofx.LoudnessEnhancer
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import androidx.appcompat.app.AlertDialog
import androidx.media3.common.MimeTypes
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import android.widget.ProgressBar
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.VideoSize
import coil3.load
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.PlayerView
import androidx.media3.ui.TimeBar
import com.xtreamtv.R
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Player de Ao Vivo, Filmes e Episódios, com retomada e histórico.
 * Abra com [VodPlayerActivity.intent].
 *
 * Robustez: usa OkHttp (redirecionamentos, http/https, timeouts), tenta reconectar sozinho em falhas
 * de rede, volta para o ao vivo quando fica para trás, troca .m3u8 por .ts (e o contrário) se o
 * formato escolhido não funcionar, e mostra mensagens claras em vez de códigos técnicos.
 */
@OptIn(UnstableApi::class)
class VodPlayerActivity : AppCompatActivity() {

    private var player: ExoPlayer? = null
    private var livePlayback: LivePlayback? = null     // canais ao vivo: ExoPlayer/mpv com fallback
    private lateinit var playerView: PlayerView
    private lateinit var history: WatchHistory
    private lateinit var item: HomeItem
    private lateinit var url: String
    private var tab = 0
    private var startMs = 0L

    // troca de canais (só Ao Vivo, quando veio da Home)
    private var queueItems: List<HomeItem> = emptyList()
    private var queueIndex = -1
    private var epgRef: StreamRef? = null
    private var epgJob: Job? = null
    private var videoLabel = ""
    private enum class MenuKind(val type: Int, val title: String) {
        SUBS(C.TRACK_TYPE_TEXT, "LEGENDAS"), AUDIO(C.TRACK_TYPE_AUDIO, "ÁUDIO"), VIDEO(C.TRACK_TYPE_VIDEO, "QUALIDADE"),
        SETTINGS(C.TRACK_TYPE_UNKNOWN, "AJUSTES")
    }
    private var menuKind: MenuKind? = null
    private lateinit var prefs: PlayerPrefs
    private var enhancer: LoudnessEnhancer? = null
    private var forcedStereo = false        // surround falhou neste aparelho: fica em estéreo
    private var softwareVideo = false       // decodificador de hardware falhou: prefere software (último degrau)
    private var hdrOn = false
    private lateinit var backCb: OnBackPressedCallback
    private var playInfoOpen = false
    private var vodInfo: VodInfo? = null
    private var vodJob: Job? = null
    private var scrub: ScrubPreview? = null
    private var userAgent = "Mozilla/5.0"

    // Ao Vivo em tela cheia: lista de canais, guia e resolução/FPS
    private var overlay: LiveOverlay? = null
    private var guideJob: Job? = null
    private var lastFrames = -1
    private var lastFramesAt = 0L
    private var measuredFps = 0
    private val statsTick = object : Runnable {
        override fun run() {
            val banner = findViewById<View>(R.id.infoPanel).visibility == View.VISIBLE
            if (!banner && !guideOpen) return
            updateLiveStats()
            handler.postDelayed(this, 1_000)
        }
    }
    private val guideOpen: Boolean get() = findViewById<View>(R.id.epgPanel).visibility == View.VISIBLE

    private val hideInfo = Runnable { findViewById<View>(R.id.infoPanel).visibility = View.GONE }

    private val handler = Handler(Looper.getMainLooper())
    private var retries = 0
    private var triedAlternate = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_vod_player)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // tela cheia de verdade (sem barras do sistema)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        history = WatchHistory(this)
        prefs = PlayerPrefs(this)
        url = intent.getStringExtra(EXTRA_URL).orEmpty()
        tab = intent.getIntExtra(EXTRA_TAB, 0)
        startMs = if (savedInstanceState?.containsKey("pos") == true) savedInstanceState.getLong("pos")
                  else intent.getLongExtra(EXTRA_START_MS, 0L)
        item = HomeItem(
            id = url,                                   // chave do histórico: um item por URL
            title = intent.getStringExtra(EXTRA_TITLE).orEmpty(),
            subtitle = intent.getStringExtra(EXTRA_SUB).orEmpty(),
            imageUrl = intent.getStringExtra(EXTRA_IMAGE),
            isSeries = intent.getBooleanExtra(EXTRA_SERIES, false)
        )
        if (url.isNotBlank()) history.saveLast(tab, item, url)
        if (tab == 0) {
            val q = PlaybackQueue
            val cur = q.items.getOrNull(q.index)
            if (cur != null && (cur.payload as? StreamRef)?.url == url) {
                queueItems = q.items; queueIndex = q.index; epgRef = cur.payload as StreamRef
            }
        }
        playerView = findViewById(R.id.player)
        // Ao Vivo não tem barra de busca
        playerView.useController = tab != 0

        // controles no estilo Apple TV: título, botões (legendas/áudio/qualidade) e menu de vidro
        playerView.findViewById<TextView>(R.id.ctlTitle)?.text = item.title
        playerView.findViewById<TextView>(R.id.ctlSubtitle)?.apply {
            text = item.subtitle
            visibility = if (item.subtitle.isBlank()) View.GONE else View.VISIBLE
        }
        setupScrubPreview()
        playerView.findViewById<View>(R.id.btnSubs)?.setOnClickListener { toggleMenu(MenuKind.SUBS) }
        playerView.findViewById<View>(R.id.btnAudio)?.setOnClickListener { toggleMenu(MenuKind.AUDIO) }
        playerView.findViewById<View>(R.id.btnQuality)?.setOnClickListener { toggleMenu(MenuKind.VIDEO) }
        playerView.findViewById<View>(R.id.btnSettings)?.setOnClickListener { toggleMenu(MenuKind.SETTINGS) }
        backCb = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                when {
                    overlay?.isOpen == true -> closeChannels()
                    guideOpen -> closeGuide()
                    playInfoOpen -> closePlayInfo()
                    else -> closeMenu()
                }
            }
        }
        if (tab == 0) {
            overlay = LiveOverlay(this, findViewById(R.id.chOverlay)) { list, pos ->
                backCb.isEnabled = false
                queueItems = list
                PlaybackQueue.set(list, pos, PlaybackQueue.repo)
                // escolheu o canal que já está tocando: só fecha a lista
                if ((list.getOrNull(pos)?.payload as? StreamRef)?.url == url) { queueIndex = pos; showInfo() }
                else tune(pos)
            }
            // celular/tablet: tocar na tela abre a lista de canais
            playerView.setOnClickListener { openChannels() }
            findViewById<View>(R.id.mpvSurface).setOnClickListener { openChannels() }
        }
        findViewById<View>(R.id.tabInfo).isActivated = true      // aba "Info" destacada
        findViewById<View>(R.id.btnFromStart).setOnClickListener {
            player?.seekTo(0); closePlayInfo()
        }
        findViewById<View>(R.id.btnDetails).setOnClickListener { showDetails() }
        onBackPressedDispatcher.addCallback(this, backCb)
    }

    override fun onStart() {
        super.onStart()
        if (url.isBlank()) { showMessage("Endereço de reprodução inválido."); return }
        retries = 0
        triedAlternate = false
        hideMessage()
        if (playInfoOpen) closePlayInfo()

        if (tab == 0) {
            // veio da busca ou de outro lugar sem lista: garante o repositório para a lista e o guia
            if (PlaybackQueue.repo == null) SourceStore(this).load()?.let {
                PlaybackQueue.set(queueItems, queueIndex, ContentRepository(applicationContext, it))
            }
            // Ao Vivo: quem escolhe o player (ExoPlayer ou mpv) e trata as falhas é o LivePlayback
            livePlayback = LivePlayback(this, playerView, findViewById(R.id.mpvSurface), object : LivePlayback.Ui {
                override fun onMessage(text: String?) { if (text == null) hideMessage() else showMessage(text) }
                override fun onEngine(kind: EngineKind, note: String) {}
            }).also { it.play(url) }
            showInfo()
            return
        }

        val cfg = SourceStore(this).load()
        val ua = cfg?.userAgent?.ifBlank { null } ?: "Mozilla/5.0"
        userAgent = ua

        val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)                    // http <-> https
            .build()
        val dataSource = OkHttpDataSource.Factory(client).setUserAgent(ua)

        val mediaSources = DefaultMediaSourceFactory(this)
            .setDataSourceFactory(dataSource)
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(6))   // mais tentativas por trecho

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(20_000, 60_000, 2_500, 5_000)
            .build()

        // Escada: hardware primeiro (já é a ordem padrão, e troca de decodificador se um não abrir);
        // software só depois que o hardware falhou de vez neste vídeo (ver handleError)
        val selector = if (!softwareVideo) MediaCodecSelector.DEFAULT else MediaCodecSelector { mime, secure, tunneling ->
            MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling).sortedBy { it.hardwareAccelerated }
        }
        val p = ExoPlayer.Builder(this)
            .setRenderersFactory(DefaultRenderersFactory(this)
                .setMediaCodecSelector(selector)
                .setEnableDecoderFallback(true))
            .setMediaSourceFactory(mediaSources)
            .setLoadControl(loadControl)
            .setSeekBackIncrementMs(15_000)              // botões ↺15 / 15↻ do controle
            .setSeekForwardIncrementMs(15_000)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()

        // áudio e legenda em português quando existirem; surround (5.1) preferido, com estéreo de segurança
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguage("pt")
            .setPreferredTextLanguage("pt")
            .setMaxAudioChannelCount(if (prefs.surround && !forcedStereo) Int.MAX_VALUE else 2)
            .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)             // sem limite: 4K inteiro
            .setForceHighestSupportedBitrate(false)
            .build()
        configureFrameRate(p)

        player = p
        playerView.player = p
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) {       // voltou a tocar: zera as tentativas
                    retries = 0
                    hideMessage()
                }
            }

            override fun onVideoSizeChanged(size: VideoSize) {
                videoLabel = describeVideo(p, size)
                updateResolution()
                applyDisplay(p)
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) = applyDisplay(p)

            override fun onAudioSessionIdChanged(audioSessionId: Int) = applyBoost()

            override fun onPlayerError(error: PlaybackException) = handleError(p, error)
        })
        p.setMediaItem(MediaItem.fromUri(url))
        if (startMs > 0) p.seekTo(startMs)
        p.prepare()
        p.playWhenReady = true
        applyBoost()
        showInfo()
    }

    /** Miniatura acima da barra ao avançar/voltar (só filmes e séries). */
    private fun setupScrubPreview() {
        if (tab == 0) return
        val card = playerView.findViewById<View>(R.id.scrubPreview) ?: return
        val timeBar = playerView.findViewById<DefaultTimeBar>(androidx.media3.ui.R.id.exo_progress) ?: return
        val sp = ScrubPreview(
            scope = lifecycleScope,
            card = card,
            image = playerView.findViewById(R.id.scrubImage),
            timeText = playerView.findViewById(R.id.scrubTime),
            bar = timeBar,
            posterUrl = item.imageUrl,
            url = { url },
            userAgent = { userAgent },
            useFrames = { prefs.scrubFrames }
        )
        scrub = sp
        timeBar.addListener(object : TimeBar.OnScrubListener {
            override fun onScrubStart(timeBar: TimeBar, position: Long) {
                sp.begin(); sp.update(position, player?.duration ?: 0L)
            }
            override fun onScrubMove(timeBar: TimeBar, position: Long) = sp.update(position, player?.duration ?: 0L)
            override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) = sp.end()
        })
    }

    // ---------- 4K HDR direto, taxa de quadros, surround e volume 150% ----------

    /** Imagem direta na tela (SurfaceView, sem GL no meio): liga o modo HDR da TV quando o vídeo é HDR/Dolby Vision. */
    private fun applyDisplay(p: ExoPlayer) {
        if (tab == 0) return
        val v = p.videoFormat ?: return
        val hdr = v.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION ||
            v.colorInfo?.colorTransfer.let { it == C.COLOR_TRANSFER_ST2084 || it == C.COLOR_TRANSFER_HLG }
        if (hdr != hdrOn) {
            hdrOn = hdr
            window.colorMode = if (hdr) ActivityInfo.COLOR_MODE_HDR else ActivityInfo.COLOR_MODE_DEFAULT
        }
        matchFrameRate(v.frameRate)
    }

    private fun configureFrameRate(p: ExoPlayer) {
        p.setVideoChangeFrameRateStrategy(if (prefs.frameRateMatch)
            C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS else C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
    }

    /** Opcional: pede à TV o modo de tela cuja taxa é a do filme (ex.: 24 fps -> 24/48/72 Hz). */
    @Suppress("DEPRECATION")
    private fun matchFrameRate(fps: Float) {
        val lp = window.attributes
        var id = 0
        if (prefs.frameRateMatch && fps > 0f) {
            val d = windowManager.defaultDisplay
            val cur = d.mode
            id = d.supportedModes
                .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
                .mapNotNull { m ->
                    val ratio = m.refreshRate / fps
                    val n = Math.round(ratio)
                    if (n >= 1 && Math.abs(ratio - n) / n < 0.005f) m to n else null
                }
                .minByOrNull { it.second }?.first?.modeId ?: 0     // menor múltiplo exato; sem par: não mexe
        }
        if (lp.preferredDisplayModeId != id) { lp.preferredDisplayModeId = id; window.attributes = lp }
    }

    private fun resetDisplay() {
        hdrOn = false
        window.colorMode = ActivityInfo.COLOR_MODE_DEFAULT
        val lp = window.attributes
        if (lp.preferredDisplayModeId != 0) { lp.preferredDisplayModeId = 0; window.attributes = lp }
    }

    /** Volume até 150%: ganho de ~3,5 dB (x1,5) por cima do volume do sistema. */
    private fun applyBoost() {
        val p = player ?: return
        enhancer?.release(); enhancer = null
        val session = p.audioSessionId
        if (!prefs.boost150 || tab == 0 || session == C.AUDIO_SESSION_ID_UNSET) return
        enhancer = runCatching {
            LoudnessEnhancer(session).apply { setTargetGain(BOOST_MB); enabled = true }
        }.getOrNull()
    }

    private fun setSurround(on: Boolean) {
        prefs.surround = on
        forcedStereo = false
        changeTracks { setMaxAudioChannelCount(if (on) Int.MAX_VALUE else 2) }
    }

    /** Falha de áudio (decodificador ou saída): é o gatilho para cair para estéreo. */
    private fun isAudioFailure(e: PlaybackException): Boolean {
        if (e.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
            e.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED) return true
        val x = e as? ExoPlaybackException ?: return false
        return x.type == ExoPlaybackException.TYPE_RENDERER && MimeTypes.isAudio(x.rendererFormat?.sampleMimeType)
    }

    private fun settingsEntries(p: ExoPlayer): List<Entry> {
        val out = ArrayList<Entry>()
        val now = badges(p)
        if (now.isNotEmpty()) out += Entry("Agora: " + now.joinToString(" · "), false, 0) {}
        out += Entry("Taxa de quadros automática", prefs.frameRateMatch, 0) {
            prefs.frameRateMatch = !prefs.frameRateMatch
            configureFrameRate(p)
            matchFrameRate(p.videoFormat?.frameRate ?: -1f)
        }
        out += Entry("Som surround (estéreo de segurança)", prefs.surround && !forcedStereo, 0) {
            setSurround(!(prefs.surround && !forcedStereo))
        }
        out += Entry("Volume até 150%", prefs.boost150, 0) {
            prefs.boost150 = !prefs.boost150
            applyBoost()
        }
        out += Entry("Miniaturas ao avançar", prefs.scrubFrames, 0) {
            prefs.scrubFrames = !prefs.scrubFrames
            scrub?.resetFrames()
        }
        return out
    }

    // ---------- menu de legendas / áudio / qualidade ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun changeTracks(f: TrackSelectionParameters.Builder.() -> Unit) {
        val p = player ?: return
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().apply(f).build()
    }

    private fun toggleMenu(kind: MenuKind) { if (menuKind == kind) closeMenu() else openMenu(kind) }

    private fun closeMenu() {
        menuKind = null
        backCb.isEnabled = false
        findViewById<View>(R.id.trackMenu).visibility = View.GONE
        playerView.controllerShowTimeoutMs = 4000
        playerView.showController()
    }

    private class Entry(val label: String, val checked: Boolean, val sortKey: Int, val action: () -> Unit)

    private fun trackLabel(f: androidx.media3.common.Format, n: Int): String {
        val lang = f.language?.takeIf { it.isNotBlank() && it != "und" }
            ?.let { java.util.Locale(it).displayLanguage.replaceFirstChar { c -> c.uppercase() } }
        val base = f.label?.takeIf { it.isNotBlank() } ?: lang ?: "Faixa $n"
        return if (f.channelCount >= 6) "$base · 5.1" else base
    }

    private fun openMenu(kind: MenuKind) {
        val p = player ?: return
        val params = p.trackSelectionParameters
        val type = kind.type
        val entries = ArrayList<Entry>()
        val disabled = params.disabledTrackTypes.contains(type)
        val noOverride = params.overrides.keys.none { it.type == type }

        if (kind == MenuKind.SETTINGS) entries += settingsEntries(p) else {
        entries += Entry("Auto", noOverride && !disabled, Int.MAX_VALUE) {
            changeTracks { clearOverridesOfType(type); setTrackTypeDisabled(type, false) }
        }
        if (kind == MenuKind.SUBS) entries += Entry("Desativadas", disabled, Int.MAX_VALUE - 1) {
            changeTracks { setTrackTypeDisabled(type, true) }
        }
        val heights = HashSet<Int>()
        var n = 0
        for (g in p.currentTracks.groups) {
            if (g.type != type) continue
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                val f = g.getTrackFormat(i)
                n++
                val label: String
                var key = 0
                if (kind == MenuKind.VIDEO) {
                    if (f.height <= 0 || !heights.add(f.height)) continue
                    label = "${f.height}p"; key = f.height
                } else label = trackLabel(f, n)
                val checked = params.overrides[g.mediaTrackGroup]?.trackIndices?.contains(i) == true
                entries += Entry(label, checked, key) {
                    changeTracks {
                        setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
                        setTrackTypeDisabled(type, false)
                    }
                }
            }
        }
        }
        // qualidade: maiores primeiro, depois Auto no topo
        val sorted = if (kind == MenuKind.VIDEO)
            entries.sortedWith(compareByDescending<Entry> { it.sortKey })
        else entries

        val list = findViewById<LinearLayout>(R.id.menuList)
        list.removeAllViews()
        findViewById<TextView>(R.id.menuTitle).text = kind.title
        var focusRow: View? = null
        for (e in sorted) {
            val row = menuRow(e)
            list.addView(row)
            if (e.checked && focusRow == null) focusRow = row
        }
        if (sorted.size <= 1 && kind != MenuKind.SUBS && kind != MenuKind.SETTINGS) list.addView(TextView(this).apply {
            text = "Sem outras opções neste conteúdo"
            setTextColor(0x99FFFFFF.toInt()); textSize = 12f
            setPadding(dp(14), dp(6), dp(14), dp(6))
        })
        (list.parent as? ScrollView)?.layoutParams?.let {
            it.height = if (sorted.size > 6) dp(6 * 42) else ViewGroup.LayoutParams.WRAP_CONTENT
        }

        menuKind = kind
        backCb.isEnabled = true
        playerView.showController()
        playerView.controllerShowTimeoutMs = 0          // não esconde os controles com o menu aberto
        findViewById<View>(R.id.trackMenu).visibility = View.VISIBLE
        list.post { (focusRow ?: list.getChildAt(0))?.requestFocus() }
    }

    private fun menuRow(e: Entry): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            isClickable = true
            setPadding(dp(14), 0, dp(14), 0)
            background = ContextCompat.getDrawable(this@VodPlayerActivity, R.drawable.bg_menu_item)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40))
                .apply { topMargin = dp(2) }
        }
        val colors = ContextCompat.getColorStateList(this, R.color.menu_text)
        row.addView(TextView(this).apply {
            text = e.label; textSize = 14f; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(colors); isDuplicateParentStateEnabled = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(TextView(this).apply {
            text = if (e.checked) "✓" else ""; textSize = 14f
            setTextColor(colors); isDuplicateParentStateEnabled = true
        })
        row.setOnClickListener { e.action(); closeMenu() }
        return row
    }

    // ---------- painel de informações (estilo Apple TV) ----------
    private fun descriptionText(): String =
        vodInfo?.plot?.takeIf { it.isNotBlank() }
            ?: item.description.takeIf { it.isNotBlank() && !it.startsWith("Nota ") }
            ?: ""

    private fun openPlayInfo() {
        val p = player ?: return
        if (tab == 0 || playInfoOpen) return
        playInfoOpen = true
        backCb.isEnabled = true
        handler.removeCallbacks(hideInfo)
        findViewById<View>(R.id.infoPanel).visibility = View.GONE
        playerView.hideController()
        playerView.useController = false

        findViewById<ImageView>(R.id.playPoster).apply {
            if (item.imageUrl.isNullOrBlank()) visibility = View.GONE
            else { visibility = View.VISIBLE; load(item.imageUrl) }
        }
        findViewById<TextView>(R.id.playTitle).text = item.title
        fillPlayInfo()
        findViewById<View>(R.id.playInfo).visibility = View.VISIBLE
        findViewById<View>(R.id.btnFromStart).requestFocus()

        // filmes: busca sinopse/gênero/ano/nota no servidor (uma vez)
        if (vodInfo == null && !item.isSeries) {
            vodJob?.cancel()
            vodJob = lifecycleScope.launch {
                val info = PlaybackQueue.repo?.vodInfo(url, item.title) ?: return@launch
                vodInfo = info
                if (playInfoOpen) fillPlayInfo()
            }
        }
    }

    private fun closePlayInfo() {
        playInfoOpen = false
        backCb.isEnabled = menuKind != null
        findViewById<View>(R.id.playInfo).visibility = View.GONE
        playerView.useController = tab != 0
    }

    private fun fillPlayInfo() {
        val p = player ?: return
        val desc = descriptionText()
        findViewById<TextView>(R.id.playDesc).text = desc.ifBlank { "Sem sinopse disponível." }

        val meta = findViewById<LinearLayout>(R.id.playMeta)
        meta.removeAllViews()
        val parts = listOfNotNull(
            (vodInfo?.genre?.takeIf { it.isNotBlank() } ?: item.subtitle).takeIf { it.isNotBlank() },
            vodInfo?.year?.takeIf { it.isNotBlank() },
            durationText(p.duration),
            vodInfo?.rating?.takeIf { it.isNotBlank() }?.let { "★ $it" }
        )
        meta.addView(TextView(this).apply {
            text = parts.joinToString("  ·  "); textSize = 12f
            setTextColor(0xE6FFFFFF.toInt()); maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f)
                .apply { marginEnd = dp(10) }
            // em telas estreitas o texto cede espaço aos selos
            maxWidth = dp(360)
        })
        for (b in badges(p)) meta.addView(TextView(this).apply {
            text = b; textSize = 9f; setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(0xFFFFFFFF.toInt())
            background = ContextCompat.getDrawable(this@VodPlayerActivity, R.drawable.bg_badge_outline)
            setPadding(dp(5), dp(1), dp(5), dp(1))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginEnd = dp(6) }
        })
    }

    private fun durationText(ms: Long): String? {
        if (ms <= 0 || ms == C.TIME_UNSET) return null
        val min = ms / 60_000
        return if (min >= 60) "${min / 60} h ${min % 60} min" else "$min min"
    }

    /** Selos tirados do que está tocando de verdade: 4K/HD, HDR, Dolby Vision, Dolby Atmos, 5.1, legendas. */
    private fun badges(p: ExoPlayer): List<String> {
        val out = ArrayList<String>()
        val v = p.videoFormat
        val h = p.videoSize.height
        when {
            h >= 2000 -> out += "4K"; h >= 1000 -> out += "FHD"; h >= 700 -> out += "HD"; h > 0 -> out += "SD"
        }
        if (v?.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION) out += "DOLBY VISION"
        else if (v?.colorInfo?.colorTransfer.let { it == C.COLOR_TRANSFER_ST2084 || it == C.COLOR_TRANSFER_HLG }) out += "HDR"
        val a = p.audioFormat
        when {
            a?.sampleMimeType == MimeTypes.AUDIO_E_AC3_JOC -> out += "ATMOS"
            a?.sampleMimeType == MimeTypes.AUDIO_AC3 || a?.sampleMimeType == MimeTypes.AUDIO_E_AC3 -> out += "DOLBY"
        }
        if ((a?.channelCount ?: 0) >= 6) out += "5.1"
        if (p.currentTracks.groups.any { it.type == C.TRACK_TYPE_TEXT && it.length > 0 }) out += "CC"
        return out
    }

    private fun showDetails() {
        val lines = ArrayList<String>()
        descriptionText().takeIf { it.isNotBlank() }?.let { lines += it }
        vodInfo?.genre?.takeIf { it.isNotBlank() }?.let { lines += "Gênero: $it" }
        vodInfo?.year?.takeIf { it.isNotBlank() }?.let { lines += "Ano: $it" }
        vodInfo?.rating?.takeIf { it.isNotBlank() }?.let { lines += "Nota: $it" }
        durationText(player?.duration ?: 0)?.let { lines += "Duração: $it" }
        if (videoLabel.isNotBlank()) lines += "Vídeo: $videoLabel"
        AlertDialog.Builder(this)
            .setTitle(item.title)
            .setMessage(lines.joinToString("\n\n").ifBlank { "Sem informações adicionais." })
            .setPositiveButton("Fechar", null)
            .show()
    }

    // ---------- informações do canal, agora/depois, resolução ----------
    private fun describeVideo(p: ExoPlayer, size: VideoSize): String {
        if (size.height <= 0) return ""
        val h = size.height
        val q = when {
            h >= 2000 -> "4K"; h >= 1400 -> "2K"; h >= 1000 -> "Full HD"; h >= 700 -> "HD"; else -> "SD"
        }
        val f = p.videoFormat
        val codec = when (f?.sampleMimeType) {
            "video/avc" -> "H.264"; "video/hevc" -> "H.265"; "video/av01" -> "AV1"
            "video/mpeg2" -> "MPEG-2"; "video/x-vnd.on2.vp9" -> "VP9"; else -> null
        }
        val fps = f?.frameRate?.takeIf { it > 0f }?.let { "${Math.round(it)} fps" }
        return listOfNotNull("$q ${size.width}x$h", fps, codec).joinToString(" · ")
    }

    private fun updateResolution() {
        if (tab == 0) { updateLiveStats(); return }
        findViewById<TextView>(R.id.infoRes).apply {
            text = videoLabel
            visibility = if (videoLabel.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    /** Mostra o painel por alguns segundos; no Ao Vivo busca também o agora/depois do canal. */
    private fun showInfo() {
        val live = tab == 0
        findViewById<ImageView>(R.id.infoLogo).apply {
            if (item.imageUrl.isNullOrBlank()) visibility = View.GONE
            else { visibility = View.VISIBLE; load(item.imageUrl) }
        }
        findViewById<TextView>(R.id.infoNumber).apply {
            text = if (live && queueIndex >= 0) (queueIndex + 1).toString() else ""
            visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        }
        findViewById<TextView>(R.id.infoName).text = item.title
        findViewById<TextView>(R.id.infoGroup).text = item.subtitle
        findViewById<TextView>(R.id.infoNow).text = ""
        findViewById<TextView>(R.id.infoNext).text = ""
        findViewById<ProgressBar>(R.id.infoProgress).visibility = View.GONE
        updateResolution()
        findViewById<View>(R.id.infoPanel).visibility = View.VISIBLE
        if (live) { handler.removeCallbacks(statsTick); handler.postDelayed(statsTick, 1_000) }
        handler.removeCallbacks(hideInfo)
        handler.postDelayed(hideInfo, 6_000)

        epgJob?.cancel()
        val ref = epgRef
        if (live && ref != null && ref.epgId.isNotBlank()) {
            epgJob = lifecycleScope.launch {
                val epg = PlaybackQueue.repo?.nowNext(ref) ?: return@launch
                if (epgRef !== ref) return@launch                      // já trocou de canal
                val f = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                epg.now?.let {
                    findViewById<TextView>(R.id.infoNow).text =
                        "Agora: ${it.title}  ${f.format(it.startMs)}–${f.format(it.stopMs)}"
                    val total = (it.stopMs - it.startMs).coerceAtLeast(1)
                    findViewById<ProgressBar>(R.id.infoProgress).apply {
                        progress = ((System.currentTimeMillis() - it.startMs) * 100 / total).toInt().coerceIn(0, 100)
                        visibility = View.VISIBLE
                    }
                }
                epg.next?.let {
                    findViewById<TextView>(R.id.infoNext).text = "Depois: ${it.title}  ${f.format(it.startMs)}"
                }
            }
        }
    }

    /** +1 = próximo canal, -1 = anterior (dá a volta no fim da lista). */
    private fun zap(delta: Int) {
        val n = queueItems.size
        if (n < 2) return
        tune(((queueIndex + delta) % n + n) % n)
    }

    /** Troca para o canal [i] da lista atual. */
    private fun tune(i: Int) {
        val next = queueItems.getOrNull(i) ?: return
        val ref = next.payload as? StreamRef ?: return
        queueIndex = i
        PlaybackQueue.index = i
        epgRef = ref
        url = ref.url
        item = HomeItem(id = ref.url, title = next.title, subtitle = next.subtitle, imageUrl = next.imageUrl)
        retries = 0; triedAlternate = false; videoLabel = ""
        lastFrames = -1; measuredFps = 0
        handler.removeCallbacksAndMessages(null)
        hideMessage()
        history.saveLast(tab, item, url)
        livePlayback?.play(url)
        showInfo()
    }

    // ---------- Ao Vivo: lista de canais, guia e resolução/FPS ----------
    private fun openChannels() {
        val o = overlay ?: return
        if (o.isOpen) return
        closeGuide()
        handler.removeCallbacks(hideInfo)
        findViewById<View>(R.id.infoPanel).visibility = View.GONE
        backCb.isEnabled = true
        o.open(url, queueItems)
    }

    private fun closeChannels() {
        overlay?.close()
        backCb.isEnabled = false
    }

    private fun statsText(): String {
        val s = livePlayback?.stats() ?: return ""
        // muitos canais não declaram o FPS: mede pelos quadros exibidos no último segundo ou mais
        if (s.frames >= 0) {
            val now = android.os.SystemClock.elapsedRealtime()
            val elapsed = now - lastFramesAt
            if (lastFrames < 0 || s.frames < lastFrames || elapsed > 3_000) {
                lastFrames = s.frames; lastFramesAt = now
            } else if (elapsed >= 900) {
                measuredFps = Math.round((s.frames - lastFrames) * 1000f / elapsed)
                lastFrames = s.frames; lastFramesAt = now
            }
        }
        val fps = if (s.fps > 0f) Math.round(s.fps) else measuredFps
        return listOfNotNull("${s.width}×${s.height}", if (fps > 0) "$fps fps" else null, s.codec).joinToString(" · ")
    }

    private fun updateLiveStats() {
        val text = statsText()
        findViewById<TextView>(R.id.infoRes).apply {
            this.text = text
            visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        }
        findViewById<TextView>(R.id.epgStats).text = text
    }

    /** Guia do canal atual, à direita. */
    private fun openGuide() {
        handler.removeCallbacks(hideInfo)
        findViewById<View>(R.id.infoPanel).visibility = View.GONE
        findViewById<View>(R.id.epgPanel).visibility = View.VISIBLE
        backCb.isEnabled = true
        findViewById<TextView>(R.id.epgName).text = item.title
        handler.removeCallbacks(statsTick)
        statsTick.run()
        val box = findViewById<LinearLayout>(R.id.epgItems)
        box.removeAllViews()
        box.addView(guideLine("Carregando o guia…", false))
        findViewById<ScrollView>(R.id.epgScroll).scrollTo(0, 0)
        guideJob?.cancel()
        val playing = url
        guideJob = lifecycleScope.launch {
            // canal aberto pela busca não traz o id do guia: procura na lista
            val ref = epgRef ?: runCatching { PlaybackQueue.repo?.rows(0) }.getOrNull().orEmpty()
                .asSequence().flatMap { it.items.asSequence() }
                .mapNotNull { it.payload as? StreamRef }.firstOrNull { it.url == playing }
            val list = if (ref == null) emptyList() else PlaybackQueue.repo?.schedule(ref).orEmpty()
            box.removeAllViews()
            if (list.isEmpty()) box.addView(guideLine("Sem programação disponível para este canal.", false))
            val f = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
            val now = System.currentTimeMillis()
            list.take(20).forEach {
                box.addView(guideLine("${f.format(it.startMs)}   ${it.title}", now in it.startMs until it.stopMs))
            }
        }
    }

    private fun guideLine(text: String, current: Boolean) = TextView(this).apply {
        this.text = text
        textSize = 13f
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
        setTextColor(if (current) 0xFFFFFFFF.toInt() else 0x99FFFFFF.toInt())
        if (current) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, dp(7), 0, dp(7))
    }

    private fun closeGuide() {
        guideJob?.cancel()
        findViewById<View>(R.id.epgPanel).visibility = View.GONE
        backCb.isEnabled = false
    }

    /** Controle remoto no Ao Vivo, com a lista de canais fechada. true = tecla tratada. */
    private fun liveKey(code: Int, first: Boolean): Boolean {
        val up = code == KeyEvent.KEYCODE_DPAD_UP
        val down = code == KeyEvent.KEYCODE_DPAD_DOWN
        val ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
        val side = code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
        if (guideOpen) {
            if (up || down) findViewById<ScrollView>(R.id.epgScroll).smoothScrollBy(0, dp(if (up) -80 else 80))
            else if (ok || side) { if (first) closeGuide() }
            else return false
            return true
        }
        when {
            up || code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_PAGE_UP -> zap(+1)
            down || code == KeyEvent.KEYCODE_CHANNEL_DOWN || code == KeyEvent.KEYCODE_PAGE_DOWN -> zap(-1)
            ok || code == KeyEvent.KEYCODE_DPAD_LEFT -> if (first) openChannels()
            code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_GUIDE || code == KeyEvent.KEYCODE_MENU ->
                if (first) openGuide()
            code == KeyEvent.KEYCODE_INFO -> showInfo()
            else -> return false
        }
        return true
    }

    // ---------- erros ----------
    private fun httpCode(e: PlaybackException): Int? =
        (e.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode

    private fun isNetworkError(e: PlaybackException): Boolean {
        val code = httpCode(e)
        if (code != null) return code >= 500                // 5xx: servidor instável, vale tentar de novo
        return e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            e.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED
    }

    private fun handleError(p: ExoPlayer, e: PlaybackException) {
        // rede de segurança: o surround falhou (decodificador ou saída de áudio) -> segue em estéreo, na mesma posição
        if (tab != 0 && !forcedStereo && isAudioFailure(e)) {
            forcedStereo = true
            changeTracks { setMaxAudioChannelCount(2) }
            showMessage("Surround indisponível neste aparelho. Usando estéreo…")
            val pos = p.currentPosition
            p.seekTo(pos)
            p.prepare()
            return
        }
        // último degrau da escada: o hardware não decodificou o vídeo -> recria o player em software, na mesma posição
        if (tab != 0 && !softwareVideo && isVideoDecoderFailure(e)) {
            softwareVideo = true
            startMs = p.currentPosition
            showMessage("Decodificador de hardware indisponível. Usando software…")
            enhancer?.release(); enhancer = null
            playerView.player = null
            p.release()
            player = null
            onStart()                                   // recria o player (agora preferindo software)
            return
        }
        // ficou para trás da janela do ao vivo: volta para o ponto atual da transmissão
        if (e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            p.seekToDefaultPosition()
            p.prepare()
            return
        }
        // falha de rede: reconecta sozinho até 3 vezes
        if (isNetworkError(e) && retries < MAX_RETRIES) {
            retries++
            showMessage("Reconectando… ($retries/$MAX_RETRIES)")
            handler.postDelayed({ if (player === p) p.prepare() }, 1_500L * retries)
            return
        }
        // Ao Vivo: se o formato (.m3u8 ou .ts) não funcionou, tenta o outro uma vez
        alternateUrl()?.let { alt ->
            if (!triedAlternate && tab == 0) {
                triedAlternate = true
                retries = 0
                url = alt
                showMessage("Tentando outro formato…")
                p.setMediaItem(MediaItem.fromUri(alt))
                p.prepare()
                return
            }
        }
        showMessage(friendlyMessage(e))
    }

    /** Falha do decodificador de VÍDEO (a de áudio já foi tratada antes: cai para estéreo). */
    private fun isVideoDecoderFailure(e: PlaybackException): Boolean =
        (e.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            e.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED) && !isAudioFailure(e)

    private fun alternateUrl(): String? = when {
        url.endsWith(".m3u8", true) -> url.dropLast(5) + ".ts"
        url.endsWith(".ts", true) -> url.dropLast(3) + ".m3u8"
        else -> null
    }

    private fun friendlyMessage(e: PlaybackException): String {
        val code = httpCode(e)
        return when {
            code == 401 || code == 403 ->
                "O servidor recusou o acesso ($code).\nConfira usuário e senha ou se há conexões demais em uso."
            code == 404 -> "Este item não foi encontrado no servidor (404)."
            code != null -> "O servidor respondeu com erro $code."
            e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                "Sem conexão com o servidor.\nConfira a internet da TV."
            e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
                e.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
                e.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ||
                e.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
                "Não foi possível abrir este vídeo.\nO canal pode estar fora do ar, o limite de conexões foi atingido ou o formato não é suportado."
            else -> "Não foi possível reproduzir.\n${e.errorCodeName}"
        }
    }

    // ---------- ciclo de vida ----------
    override fun onStop() {
        handler.removeCallbacksAndMessages(null)
        if (overlay?.isOpen == true) closeChannels()
        if (tab == 0) closeGuide()
        scrub?.closeSource()
        saveProgress()
        livePlayback?.release()
        livePlayback = null
        enhancer?.release(); enhancer = null
        resetDisplay()
        playerView.player = null
        player?.release()
        player = null
        super.onStop()
    }

    override fun onDestroy() {
        scrub?.destroy(); scrub = null
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong("pos", player?.currentPosition ?: startMs)
    }

    private fun saveProgress() {
        val p = player ?: return
        if (tab == 0) return                              // Ao Vivo não entra no histórico
        val dur = p.duration
        if (dur <= 0) return
        startMs = p.currentPosition
        history.save(tab, item, url, p.currentPosition, dur)
    }

    private fun showMessage(msg: String) {
        findViewById<TextView>(R.id.txtError).apply { text = msg; visibility = View.VISIBLE }
    }

    private fun hideMessage() {
        findViewById<View>(R.id.txtError).visibility = View.GONE
    }

    /** Antes do PlayerView (que engoliria o D-pad para mostrar os controles): abre/fecha o painel de informações. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (tab == 0) {
            if (overlay?.isOpen == true) {
                // segurar o OK que abriu a lista não pode escolher um canal sem querer
                val ok = event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER
                if (ok && event.repeatCount > 0) return true
            } else if (event.action == KeyEvent.ACTION_DOWN && liveKey(event.keyCode, event.repeatCount == 0)) return true
            return super.dispatchKeyEvent(event)
        }
        if (tab != 0 && event.action == KeyEvent.ACTION_DOWN) {
            val k = event.keyCode
            if (playInfoOpen) {
                // cima, estando no primeiro botão, fecha o painel (como o "deslizar" da Apple TV)
                if (k == KeyEvent.KEYCODE_DPAD_UP && currentFocus?.id == R.id.btnFromStart) {
                    closePlayInfo(); return true
                }
            } else if (menuKind == null && !playerView.isControllerFullyVisible &&
                (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN ||
                    k == KeyEvent.KEYCODE_INFO || k == KeyEvent.KEYCODE_MENU)) {
                openPlayInfo(); return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    // Teclas de mídia e D-pad: OK mostra os controles; esquerda/direita pulam 15s em VOD.
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val p = player
        if (p != null && tab != 0 && !playInfoOpen && !playerView.isControllerFullyVisible) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { p.seekTo((p.currentPosition - 15_000).coerceAtLeast(0)); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { p.seekTo(p.currentPosition + 15_000); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { playerView.showController(); return true }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    companion object {
        private const val MAX_RETRIES = 3
        private const val BOOST_MB = 352        // +3,52 dB = x1,5 (150%)
        const val EXTRA_URL = "url"
        const val EXTRA_TITLE = "title"
        const val EXTRA_SUB = "sub"
        const val EXTRA_IMAGE = "image"
        const val EXTRA_SERIES = "series"
        const val EXTRA_TAB = "tab"
        const val EXTRA_START_MS = "start_ms"

        fun intent(ctx: Context, item: HomeItem, url: String, tab: Int, startMs: Long = 0L) =
            Intent(ctx, VodPlayerActivity::class.java)
                .putExtra(EXTRA_URL, url).putExtra(EXTRA_TITLE, item.title)
                .putExtra(EXTRA_SUB, item.subtitle).putExtra(EXTRA_IMAGE, item.imageUrl)
                .putExtra(EXTRA_SERIES, item.isSeries).putExtra(EXTRA_TAB, tab)
                .putExtra(EXTRA_START_MS, startMs)
    }
}

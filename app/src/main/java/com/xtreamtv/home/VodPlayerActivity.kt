package com.xtreamtv.home

import android.content.Context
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
import coil.load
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
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.ui.PlayerView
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
        SUBS(C.TRACK_TYPE_TEXT, "LEGENDAS"), AUDIO(C.TRACK_TYPE_AUDIO, "ÁUDIO"), VIDEO(C.TRACK_TYPE_VIDEO, "QUALIDADE")
    }
    private var menuKind: MenuKind? = null
    private lateinit var backCb: OnBackPressedCallback

    /** Atualiza o "-1:05:55" (tempo restante) do controle. */
    private val tick = object : Runnable {
        override fun run() {
            val p = player
            if (p != null && tab != 0) {
                val d = p.duration
                if (d > 0) playerView.findViewById<TextView>(R.id.ctlRemaining)
                    ?.text = "-" + clock(d - p.currentPosition)
            }
            handler.postDelayed(this, 1000)
        }
    }

    private fun clock(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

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
        playerView.findViewById<View>(R.id.btnSubs)?.setOnClickListener { toggleMenu(MenuKind.SUBS) }
        playerView.findViewById<View>(R.id.btnAudio)?.setOnClickListener { toggleMenu(MenuKind.AUDIO) }
        playerView.findViewById<View>(R.id.btnQuality)?.setOnClickListener { toggleMenu(MenuKind.VIDEO) }
        backCb = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() { closeMenu() }
        }
        onBackPressedDispatcher.addCallback(this, backCb)
    }

    override fun onStart() {
        super.onStart()
        if (url.isBlank()) { showMessage("Endereço de reprodução inválido."); return }
        retries = 0
        triedAlternate = false
        hideMessage()

        val cfg = SourceStore(this).load()
        val ua = cfg?.userAgent?.ifBlank { null } ?: "Mozilla/5.0"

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

        val p = ExoPlayer.Builder(this)
            .setRenderersFactory(DefaultRenderersFactory(this).setEnableDecoderFallback(true))
            .setMediaSourceFactory(mediaSources)
            .setLoadControl(loadControl)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()

        // áudio e legenda em português quando existirem
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguage("pt")
            .setPreferredTextLanguage("pt")
            .build()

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
            }

            override fun onPlayerError(error: PlaybackException) = handleError(p, error)
        })
        p.setMediaItem(MediaItem.fromUri(url))
        if (startMs > 0) p.seekTo(startMs)
        p.prepare()
        p.playWhenReady = true
        showInfo()
        handler.removeCallbacks(tick)
        handler.post(tick)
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
        if (sorted.size <= 1 && kind != MenuKind.SUBS) list.addView(TextView(this).apply {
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
        val i = ((queueIndex + delta) % n + n) % n
        val next = queueItems[i]
        val ref = next.payload as? StreamRef ?: return
        queueIndex = i
        PlaybackQueue.index = i
        epgRef = ref
        url = ref.url
        item = HomeItem(id = ref.url, title = next.title, subtitle = next.subtitle, imageUrl = next.imageUrl)
        retries = 0; triedAlternate = false; videoLabel = ""
        handler.removeCallbacksAndMessages(null)
        hideMessage()
        history.saveLast(tab, item, url)
        player?.apply {
            setMediaItem(MediaItem.fromUri(url))
            prepare()
            playWhenReady = true
        }
        showInfo()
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
        saveProgress()
        playerView.player = null
        player?.release()
        player = null
        super.onStop()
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

    // Teclas de mídia e D-pad: OK mostra os controles; esquerda/direita pulam 10s em VOD.
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val p = player
        if (tab == 0) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> { zap(+1); return true }
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> { zap(-1); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_INFO -> { showInfo(); return true }
            }
        }
        if (p != null && tab != 0 && !playerView.isControllerFullyVisible) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { p.seekTo((p.currentPosition - 10_000).coerceAtLeast(0)); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { p.seekTo(p.currentPosition + 10_000); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { playerView.showController(); return true }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    companion object {
        private const val MAX_RETRIES = 3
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

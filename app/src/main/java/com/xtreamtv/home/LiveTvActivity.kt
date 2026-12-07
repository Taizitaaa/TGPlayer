package com.xtreamtv.home

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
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
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.xtreamtv.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * TV ao vivo em tela dividida: canais à esquerda; vídeo, canal atual e programação à direita.
 * OK no canal que já está tocando (ou no vídeo) abre em tela cheia.
 */
@OptIn(UnstableApi::class)
class LiveTvActivity : AppCompatActivity() {

    private lateinit var items: List<HomeItem>
    private lateinit var list: RecyclerView
    private lateinit var adapter: LiveChannelAdapter
    private lateinit var playerView: PlayerView
    private var player: ExoPlayer? = null
    private var index = 0
    private var url = ""
    private var retries = 0
    private var triedAlternate = false
    private var infoJob: Job? = null
    private val handler = Handler(Looper.getMainLooper())
    private val limiter = Semaphore(4)               // poucas consultas de guia ao mesmo tempo
    private val hm = SimpleDateFormat("HH:mm", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        items = PlaybackQueue.items
        if (items.isEmpty()) { finish(); return }
        setContentView(R.layout.activity_live_tv)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        index = PlaybackQueue.index.coerceIn(0, items.size - 1)
        findViewById<TextView>(R.id.listTitle).text =
            intent.getStringExtra(EXTRA_CATEGORY)?.takeIf { it.isNotBlank() } ?: "Todos os canais"
        findViewById<TextView>(R.id.listCount).text = "${items.size}"

        playerView = findViewById(R.id.livePlayer)
        findViewById<View>(R.id.videoBox).setOnClickListener { openFullscreen() }

        adapter = LiveChannelAdapter(items, ::loadNow) { pos ->
            if (pos == index) openFullscreen() else select(pos)
        }
        list = findViewById(R.id.channelList)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        list.itemAnimator = null
        adapter.selected = index
        list.scrollToPosition(index)
        list.post { focusRow(index, 6) }
        showInfo()
    }

    override fun onStart() {
        super.onStart()
        if (items.isEmpty()) return
        // voltou da tela cheia: pode ter trocado de canal lá dentro
        val q = PlaybackQueue.index.coerceIn(0, items.size - 1)
        if (q != index) { index = q; adapter.selected = index; list.scrollToPosition(index); showInfo() }
        startPlayer()
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacksAndMessages(null)
        playerView.player = null
        player?.release(); player = null
    }

    // ---------- lista ----------
    private fun focusRow(pos: Int, tries: Int) {
        val v = (list.layoutManager as LinearLayoutManager).findViewByPosition(pos)
        if (v != null) v.requestFocus()
        else if (tries > 0) list.postDelayed({ focusRow(pos, tries - 1) }, 40)
    }

    private fun loadNow(pos: Int) {
        val ref = items[pos].payload as? StreamRef
        lifecycleScope.launch {
            val e = if (ref == null) null else limiter.withPermit { PlaybackQueue.repo?.nowNext(ref) }
            adapter.setNow(pos, e)
            if (pos == index) showInfo(refreshOnly = true)
        }
    }

    private fun select(pos: Int) {
        index = pos
        PlaybackQueue.index = pos
        adapter.selected = pos
        showInfo()
        retries = 0; triedAlternate = false
        handler.removeCallbacksAndMessages(null)
        hideMessage()
        val ref = items[pos].payload as? StreamRef ?: return
        url = ref.url
        WatchHistory(this).saveLast(0, items[pos].copy(id = url), url)
        player?.apply {
            setMediaItem(MediaItem.fromUri(url))
            prepare(); playWhenReady = true
        }
    }

    private fun zap(delta: Int) {
        val n = items.size
        if (n < 2) return
        val p = ((index + delta) % n + n) % n
        select(p)
        list.scrollToPosition(p)
    }

    // ---------- informações do canal atual ----------
    private fun showInfo(refreshOnly: Boolean = false) {
        val item = items[index]
        val e = adapter.nowOf(index)
        val cur = e?.now
        findViewById<TextView>(R.id.curName).text = item.title
        findViewById<TextView>(R.id.curProgram).text = cur?.title ?: item.subtitle
        findViewById<TextView>(R.id.curTime).text =
            cur?.let { "${hm.format(it.startMs)} – ${hm.format(it.stopMs)}" } ?: ""
        if (refreshOnly) return
        val logo = findViewById<ImageView>(R.id.curLogo)
        if (item.imageUrl.isNullOrBlank()) logo.setImageDrawable(null) else logo.load(item.imageUrl)

        val box = findViewById<LinearLayout>(R.id.epgList)
        box.removeAllViews()
        infoJob?.cancel()
        val ref = item.payload as? StreamRef ?: return
        infoJob = lifecycleScope.launch {
            val prog = PlaybackQueue.repo?.schedule(ref).orEmpty()
            if (items[index].payload !== ref) return@launch            // já trocou de canal
            findViewById<LinearLayout>(R.id.epgList).apply {
                removeAllViews()
                if (prog.isEmpty()) addView(row("Sem programação disponível para este canal.", ""))
                else prog.take(10).forEach { addView(row(it.title, hm.format(it.startMs))) }
            }
            // se o "agora" ainda não tinha chegado, usa o guia completo
            if (adapter.nowOf(index)?.now == null) EpgNow.from(prog)?.let {
                adapter.setNow(index, it); showInfo(refreshOnly = true)
            }
        }
    }

    private fun row(title: String, time: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(6), 0, dp(6))
        addView(TextView(context).apply {
            text = "•"; setTextColor(0x99FFFFFF.toInt()); textSize = 14f
            setPadding(0, 0, dp(10), 0)
        })
        addView(TextView(context).apply {
            text = title; setTextColor(0xFFFFFFFF.toInt()); textSize = 13f
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        addView(TextView(context).apply {
            text = time; setTextColor(0xB3FFFFFF.toInt()); textSize = 13f
        })
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---------- tela cheia ----------
    private fun openFullscreen() {
        val ref = items[index].payload as? StreamRef ?: return
        PlaybackQueue.index = index
        startActivity(VodPlayerActivity.intent(this, items[index], ref.url, 0))
    }

    // ---------- player ----------
    private fun startPlayer() {
        val ref = items[index].payload as? StreamRef ?: return
        url = ref.url
        retries = 0; triedAlternate = false
        hideMessage()
        val ua = SourceStore(this).load()?.userAgent?.ifBlank { null } ?: "Mozilla/5.0"
        val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true).followRedirects(true).followSslRedirects(true).build()
        val sources = DefaultMediaSourceFactory(this)
            .setDataSourceFactory(OkHttpDataSource.Factory(client).setUserAgent(ua))
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(6))
        val p = ExoPlayer.Builder(this)
            .setRenderersFactory(DefaultRenderersFactory(this).setEnableDecoderFallback(true))
            .setMediaSourceFactory(sources)
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 40_000, 2_000, 4_000).build())
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguage("pt").build()
        player = p
        playerView.player = p
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) { retries = 0; hideMessage() }
            }
            override fun onPlayerError(error: PlaybackException) = handleError(p, error)
        })
        p.setMediaItem(MediaItem.fromUri(url))
        p.prepare(); p.playWhenReady = true
    }

    private fun handleError(p: ExoPlayer, e: PlaybackException) {
        if (e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            p.seekToDefaultPosition(); p.prepare(); return
        }
        if (retries < MAX_RETRIES) {
            retries++
            showMessage("Reconectando… ($retries/$MAX_RETRIES)")
            handler.postDelayed({ if (player === p) p.prepare() }, 1_500L * retries)
            return
        }
        val alt = when {
            url.endsWith(".m3u8", true) -> url.dropLast(5) + ".ts"
            url.endsWith(".ts", true) -> url.dropLast(3) + ".m3u8"
            else -> null
        }
        if (alt != null && !triedAlternate) {
            triedAlternate = true; retries = 0; url = alt
            showMessage("Tentando outro formato…")
            p.setMediaItem(MediaItem.fromUri(alt)); p.prepare(); return
        }
        val http = (e.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        showMessage(if (http != null) "O servidor respondeu com erro $http." else "Canal indisponível no momento.")
    }

    private fun showMessage(m: String) = findViewById<TextView>(R.id.liveMessage).apply { text = m; visibility = View.VISIBLE }
    private fun hideMessage() { findViewById<View>(R.id.liveMessage).visibility = View.GONE }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> { zap(-1); return true }
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> { zap(+1); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    companion object {
        private const val MAX_RETRIES = 3
        const val EXTRA_CATEGORY = "category"
        fun intent(ctx: Context, category: String) =
            Intent(ctx, LiveTvActivity::class.java).putExtra(EXTRA_CATEGORY, category)
    }
}

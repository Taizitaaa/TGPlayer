package com.xtreamtv.home

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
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
        playerView = findViewById(R.id.player)
        // Ao Vivo não tem barra de busca
        playerView.useController = tab != 0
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

            override fun onPlayerError(error: PlaybackException) = handleError(p, error)
        })
        p.setMediaItem(MediaItem.fromUri(url))
        if (startMs > 0) p.seekTo(startMs)
        p.prepare()
        p.playWhenReady = true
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

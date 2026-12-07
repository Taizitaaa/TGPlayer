package com.xtreamtv.home

import android.content.Context
import androidx.annotation.OptIn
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
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Falha de um player. [network] = vale tentar de novo; [behindLive] = só voltar ao ponto atual. */
data class EngineError(val network: Boolean, val behindLive: Boolean = false, val text: String)

interface EngineCallbacks {
    fun onReady()
    fun onError(e: EngineError)
}

/** Um player de TV ao vivo (ExoPlayer ou mpv). Quem decide qual usar e o fallback é o [LivePlayback]. */
interface LiveEngine {
    val kind: EngineKind
    fun play(url: String)
    fun reload()
    fun release()
}

/** ExoPlayer ajustado para abrir o canal rápido (buffer inicial pequeno). */
@OptIn(UnstableApi::class)
class ExoEngine(
    ctx: Context,
    private val view: PlayerView,
    ua: String,
    private val cb: EngineCallbacks
) : LiveEngine {

    override val kind = EngineKind.EXO
    private val player: ExoPlayer

    init {
        val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true).followRedirects(true).followSslRedirects(true).build()
        val sources = DefaultMediaSourceFactory(ctx)
            .setDataSourceFactory(OkHttpDataSource.Factory(client).setUserAgent(ua))
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(6))
        player = ExoPlayer.Builder(ctx)
            .setRenderersFactory(DefaultRenderersFactory(ctx).setEnableDecoderFallback(true))
            .setMediaSourceFactory(sources)
            // começa a tocar com ~0,8 s de vídeo (antes eram 2 s): o canal abre quase na hora
            .setLoadControl(DefaultLoadControl.Builder()
                .setBufferDurationsMs(8_000, 30_000, 800, 2_000)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build())
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguage("pt").build()
        view.player = player
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) cb.onReady()
            }
            override fun onPlayerError(error: PlaybackException) = cb.onError(map(error))
        })
    }

    override fun play(url: String) {
        player.setMediaItem(MediaItem.fromUri(url))
        player.prepare()
        player.playWhenReady = true
    }

    override fun reload() {
        player.seekToDefaultPosition()
        player.prepare()
    }

    override fun release() {
        view.player = null
        player.release()
    }

    private fun httpCode(e: PlaybackException): Int? =
        (e.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode

    private fun map(e: PlaybackException): EngineError {
        val code = httpCode(e)
        val network = if (code != null) code >= 500 else
            e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                e.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED
        val text = when {
            code == 401 || code == 403 ->
                "O servidor recusou o acesso ($code).\nConfira usuário e senha ou se há conexões demais em uso."
            code == 404 -> "Este canal não foi encontrado no servidor (404)."
            code != null -> "O servidor respondeu com erro $code."
            e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                "Sem conexão com o servidor.\nConfira a internet da TV."
            else -> "Canal indisponível no momento.\n${e.errorCodeName}"
        }
        return EngineError(network, e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW, text)
    }
}

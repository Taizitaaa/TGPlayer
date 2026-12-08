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
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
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
    /** Qual decodificador está em uso (ex.: "hardware", "software"); chega logo antes do [onReady]. */
    fun onDecoder(label: String) {}
}

/** O que está tocando de verdade. [fps] 0 = o stream não informa; aí conta-se pelos [frames] já exibidos. */
data class VideoStats(val width: Int, val height: Int, val fps: Float, val codec: String?, val frames: Int = -1)

/** Um player de TV ao vivo (ExoPlayer ou mpv). Quem decide qual usar e o fallback é o [LivePlayback]. */
interface LiveEngine {
    val kind: EngineKind
    fun play(url: String)
    fun reload()
    fun release()
    fun stats(): VideoStats?
}

/**
 * ExoPlayer ajustado para abrir o canal rápido (buffer inicial pequeno).
 * Decodifica por hardware (MediaCodec) com troca automática de decodificador se o primeiro não abrir.
 * [softwareRung]: sem mpv de reserva, se o hardware falhar de vez recria o player preferindo
 * decodificadores de software (uma vez só) antes de desistir.
 */
@OptIn(UnstableApi::class)
class ExoEngine(
    private val ctx: Context,
    private val view: PlayerView,
    private val ua: String,
    private val cb: EngineCallbacks,
    private val softwareRung: Boolean = false
) : LiveEngine {

    override val kind = EngineKind.EXO
    private var player: ExoPlayer = build(softwareFirst = false)
    private var softwareTried = false
    private var url: String? = null

    private fun build(softwareFirst: Boolean): ExoPlayer {
        val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true).followRedirects(true).followSslRedirects(true).build()
        val sources = DefaultMediaSourceFactory(ctx)
            .setDataSourceFactory(OkHttpDataSource.Factory(client).setUserAgent(ua))
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(6))
        // O seletor padrão já lista os decodificadores de hardware primeiro. No degrau de software a ordem inverte.
        val selector = if (!softwareFirst) MediaCodecSelector.DEFAULT else MediaCodecSelector { mime, secure, tunneling ->
            MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling).sortedBy { it.hardwareAccelerated }
        }
        val p = ExoPlayer.Builder(ctx)
            .setRenderersFactory(DefaultRenderersFactory(ctx)
                .setMediaCodecSelector(selector)
                .setEnableDecoderFallback(true))      // se um decodificador não abre, tenta o próximo da lista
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
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguage("pt").build()
        view.player = p
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY && p === player) cb.onReady()
            }
            override fun onPlayerError(error: PlaybackException) {
                if (p !== player) return
                if (softwareRung && !softwareTried && isDecoderFailure(error)) {
                    softwareTried = true
                    url?.let { rebuildInSoftware(it) }
                    return
                }
                cb.onError(map(error))
            }
        })
        return p
    }

    private fun isDecoderFailure(e: PlaybackException) =
        e.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            e.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED

    private fun rebuildInSoftware(u: String) {
        val old = player
        player = build(softwareFirst = true)
        old.release()
        play(u)
    }

    override fun play(url: String) {
        this.url = url
        player.setMediaItem(MediaItem.fromUri(url))
        player.prepare()
        player.playWhenReady = true
    }

    override fun reload() {
        player.seekToDefaultPosition()
        player.prepare()
    }

    override fun stats(): VideoStats? {
        val size = player.videoSize
        if (size.height <= 0) return null
        val f = player.videoFormat
        val codec = when (f?.sampleMimeType) {
            "video/avc" -> "H.264"; "video/hevc" -> "H.265"; "video/av01" -> "AV1"
            "video/mpeg2" -> "MPEG-2"; "video/x-vnd.on2.vp9" -> "VP9"; else -> null
        }
        val frames = player.videoDecoderCounters?.let { it.ensureUpdated(); it.renderedOutputBufferCount } ?: -1
        return VideoStats(size.width, size.height, f?.frameRate?.takeIf { it > 0f } ?: 0f, codec, frames)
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

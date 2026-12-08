package com.xtreamtv.home

import android.os.Handler
import android.os.Looper
import android.view.SurfaceView
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.ui.PlayerView

/**
 * Toca um canal ao vivo escolhendo o player e cuidando das falhas:
 *  - AUTO: ExoPlayer (abre rápido); se falhar, tenta o mpv. Se o mpv resolveu, o canal fica memorizado
 *    para começar direto por ele. Se o mpv memorizado falhar, volta ao ExoPlayer.
 *  - ExoPlayer / mpv (substituição por canal, em [ChannelPrefs]): usa só aquele, sem trocar.
 * Em qualquer caso reconecta sozinho em falha de rede e, no último player, tenta .m3u8 <-> .ts.
 */
class LivePlayback(
    private val activity: AppCompatActivity,
    private val exoView: PlayerView,
    private val mpvSurface: SurfaceView,
    private val ui: Ui
) {
    interface Ui {
        /** Mensagem de estado/erro; null esconde. */
        fun onMessage(text: String?)
        /** O canal começou a tocar com [kind]; [note] diz por quê ("automático", "manual"...). */
        fun onEngine(kind: EngineKind, note: String)
    }

    private val prefs = ChannelPrefs(activity)
    private val handler = Handler(Looper.getMainLooper())
    private var engine: LiveEngine? = null
    private var engineId = 0          // muda quando o engine é recriado: ignora avisos do antigo
    private var token = 0             // muda a cada canal/tentativa: cancela o cronômetro de abertura
    private var channelUrl = ""
    private var url = ""
    private var order: List<EngineKind> = listOf(EngineKind.EXO)
    private var step = 0
    private var retries = 0
    private var triedAlternate = false
    private var ready = false
    private var decoder: String? = null      // "hardware", "hardware (cópia)" ou "software" (informado pelo mpv)

    /** Toca [newUrl]. Se o primeiro player da vez já é o que está ativo, ele é reaproveitado (troca rápida). */
    fun play(newUrl: String) {
        channelUrl = newUrl; url = newUrl
        order = decideOrder(newUrl); step = 0
        retries = 0; triedAlternate = false; ready = false; decoder = null
        handler.removeCallbacksAndMessages(null)
        ui.onMessage(null)
        val e = engine
        if (e != null && e.kind == order[0]) { e.play(url); armWatchdog() } else startEngine()
    }

    /** Resolução, FPS e codec do canal que está tocando; null enquanto não há imagem. */
    fun stats(): VideoStats? = engine?.stats()

    fun release() {
        token++; engineId++
        handler.removeCallbacksAndMessages(null)
        engine?.release(); engine = null
    }

    private fun decideOrder(u: String): List<EngineKind> {
        val mpvOk = ChannelPrefs.mpvAvailable
        return when (prefs.engineOf(u)) {
            EngineKind.EXO -> listOf(EngineKind.EXO)
            EngineKind.MPV -> if (mpvOk) listOf(EngineKind.MPV) else listOf(EngineKind.EXO)
            else -> when {
                !mpvOk -> listOf(EngineKind.EXO)
                prefs.learnedMpv(u) -> listOf(EngineKind.MPV, EngineKind.EXO)
                else -> listOf(EngineKind.EXO, EngineKind.MPV)
            }
        }
    }

    private fun noteFor(kind: EngineKind): String =
        decoder?.takeIf { kind == EngineKind.MPV }?.let { "${baseNote(kind)} · $it" } ?: baseNote(kind)

    private fun baseNote(kind: EngineKind): String = when {
        prefs.engineOf(channelUrl) != EngineKind.AUTO -> "manual"
        kind == EngineKind.MPV && step > 0 -> "automático · o ExoPlayer falhou"
        kind == EngineKind.MPV -> "automático · memorizado"
        kind == EngineKind.EXO && step > 0 -> "automático · o mpv falhou"
        else -> "automático"
    }

    private fun startEngine() {
        engine?.release(); engine = null
        val kind = order[step]
        val id = ++engineId
        val cb = object : EngineCallbacks {
            override fun onReady() { if (id == engineId) ready() }
            override fun onError(e: EngineError) { if (id == engineId) failed(e) }
            override fun onDecoder(label: String) { if (id == engineId) decoder = label }
        }
        val ua = SourceStore(activity).load()?.userAgent?.ifBlank { null } ?: "Mozilla/5.0"
        exoView.visibility = if (kind == EngineKind.EXO) View.VISIBLE else View.GONE
        mpvSurface.visibility = if (kind == EngineKind.MPV) View.VISIBLE else View.GONE
        val e = if (kind == EngineKind.MPV) MpvEngine(activity, mpvSurface, ua, cb)
                else ExoEngine(activity, exoView, ua, cb,
                    // sem mpv de reserva, o próprio ExoPlayer ganha um degrau de software se o hardware falhar
                    softwareRung = order.size == 1)
        engine = e
        e.play(url)
        armWatchdog()
    }

    /** Se o canal não começar a tocar a tempo, conta como falha (no último player dá mais tempo). */
    private fun armWatchdog() {
        val t = ++token
        val last = step == order.size - 1
        handler.postDelayed({
            if (t == token && !ready) failed(EngineError(false, text = "Tempo esgotado ao abrir o canal."))
        }, if (last) 25_000L else 10_000L)
    }

    private fun ready() {
        ready = true; retries = 0; token++            // cancela o cronômetro
        ui.onMessage(null)
        val kind = order[step]
        if (prefs.engineOf(channelUrl) == EngineKind.AUTO && step > 0) {
            if (kind == EngineKind.MPV) prefs.setLearnedMpv(channelUrl, true)
            if (kind == EngineKind.EXO) prefs.setLearnedMpv(channelUrl, false)
        }
        ui.onEngine(kind, noteFor(kind))
    }

    private fun failed(e: EngineError) {
        if (e.behindLive) { engine?.reload(); return }
        val last = step == order.size - 1
        val maxRetries = if (last) 3 else 2
        if (e.network && retries < maxRetries) {
            retries++
            ui.onMessage("Reconectando… ($retries/$maxRetries)")
            val id = engineId
            handler.postDelayed({ if (id == engineId) engine?.reload() }, 1_500L * retries)
            return
        }
        if (last && !triedAlternate) {
            val alt = alternateOf(url)
            if (alt != null) {
                triedAlternate = true; retries = 0; url = alt
                ui.onMessage("Tentando outro formato…")
                engine?.play(alt); armWatchdog()
                return
            }
        }
        if (!last) {
            step++
            retries = 0; ready = false; triedAlternate = false; url = channelUrl
            ui.onMessage("Tentando com ${order[step].label}…")
            startEngine()
            return
        }
        ui.onMessage(e.text)
    }

    private fun alternateOf(u: String): String? = when {
        u.endsWith(".m3u8", true) -> u.dropLast(5) + ".ts"
        u.endsWith(".ts", true) -> u.dropLast(3) + ".m3u8"
        else -> null
    }
}

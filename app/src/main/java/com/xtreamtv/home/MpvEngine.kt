package com.xtreamtv.home

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import dev.jdtech.mpv.MPVLib

/**
 * mpv (libmpv) para os canais que o ExoPlayer não abre: aceita mais formatos, codecs e listas "tortas".
 *
 * TODO O CÓDIGO QUE TOCA NA BIBLIOTECA FICA NESTE ARQUIVO. Se o build reclamar de alguma chamada
 * `MPVLib.*` (a API muda entre versões da dev.jdtech.mpv:libmpv), é só aqui que precisa ajustar.
 *
 * O libmpv é um núcleo único no processo: só um [MpvEngine] fica ativo por vez; criar outro
 * derruba o anterior (evita briga entre a Home e a tela cheia na troca de telas).
 *
 * Em vez de observar eventos, consulta duas propriedades a cada 0,5 s:
 *  - `time-pos` existe  -> começou a tocar;  - `idle-active` -> parou/falhou.
 */
class MpvEngine(
    private val ctx: Context,
    private val surface: SurfaceView,
    private val ua: String,
    private val cb: EngineCallbacks
) : LiveEngine, SurfaceHolder.Callback {

    override val kind = EngineKind.MPV
    private val handler = Handler(Looper.getMainLooper())
    private var coreUp = false
    private var released = false
    private var url: String? = null
    private var loadAt = 0L
    private var ready = false

    init {
        active?.takeIf { it !== this }?.release()
        active = this
        surface.visibility = View.VISIBLE
        surface.holder.addCallback(this)
    }

    override fun play(url: String) {
        this.url = url
        tryLoad()
    }

    override fun reload() = tryLoad()

    override fun release() {
        if (released) return
        released = true
        handler.removeCallbacksAndMessages(null)
        surface.holder.removeCallback(this)
        teardown()
        if (active === this) active = null
    }

    // ---------- superfície ----------
    override fun surfaceCreated(holder: SurfaceHolder) { tryLoad() }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
    override fun surfaceDestroyed(holder: SurfaceHolder) { teardown() }

    private fun tryLoad() {
        if (released) return
        val u = url ?: return
        if (!surface.holder.surface.isValid) return          // o surfaceCreated chama de novo
        if (!coreUp && !initCore()) return
        ready = false
        loadAt = System.currentTimeMillis()
        try {
            MPVLib.command(arrayOf("loadfile", u))
        } catch (t: Throwable) {
            fail("O mpv não conseguiu abrir este canal."); return
        }
        handler.removeCallbacks(poll)
        handler.postDelayed(poll, 500)
    }

    private fun initCore(): Boolean {
        return try {
            MPVLib.create(ctx.applicationContext)
            MPVLib.setOptionString("vo", "gpu")
            MPVLib.setOptionString("gpu-context", "android")
            MPVLib.setOptionString("opengl-es", "yes")
            MPVLib.setOptionString("hwdec", "mediacodec,mediacodec-copy")
            MPVLib.setOptionString("hwdec-codecs", "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1")
            MPVLib.setOptionString("ao", "audiotrack,opensles")
            MPVLib.setOptionString("user-agent", ua)
            MPVLib.setOptionString("tls-verify", "no")              // listas IPTV costumam ter certificado ruim
            MPVLib.setOptionString("network-timeout", "15")
            MPVLib.setOptionString("cache", "yes")
            MPVLib.setOptionString("demuxer-max-bytes", "32MiB")
            MPVLib.setOptionString("demuxer-readahead-secs", "8")
            MPVLib.setOptionString("alang", "pt,por")
            MPVLib.setOptionString("sid", "no")
            MPVLib.attachSurface(surface.holder.surface)            // define o "wid": antes do init()
            MPVLib.init()
            coreUp = true
            true
        } catch (t: Throwable) {
            fail("O mpv não está disponível neste aparelho.")
            false
        }
    }

    private fun teardown() {
        handler.removeCallbacks(poll)
        if (!coreUp) return
        coreUp = false
        if (active !== this) return                                  // outro engine já assumiu o núcleo
        runCatching { MPVLib.detachSurface() }
        runCatching { MPVLib.destroy() }
    }

    // ---------- estado ----------
    private val poll = object : Runnable {
        override fun run() {
            if (!coreUp || released) return
            val pos = runCatching { MPVLib.getPropertyDouble("time-pos") }.getOrNull()
            val idle = runCatching { MPVLib.getPropertyBoolean("idle-active") }.getOrNull() == true
            if (!ready && pos != null) {
                ready = true
                cb.onReady()
            } else if (idle && System.currentTimeMillis() - loadAt > 1_500) {
                // depois de ter tocado, parar = a transmissão caiu: vale reconectar
                fail("O mpv não conseguiu abrir este canal.", network = ready)
                return
            }
            handler.postDelayed(this, 500)
        }
    }

    private fun fail(text: String, network: Boolean = false) {
        // avisa fora da pilha atual: o LivePlayback pode trocar de engine dentro do callback
        handler.post { if (!released) cb.onError(EngineError(network = network, text = text)) }
    }

    private companion object {
        @Volatile var active: MpvEngine? = null
    }
}

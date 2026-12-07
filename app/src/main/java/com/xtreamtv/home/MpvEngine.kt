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
    private var mpv: MPVLib? = null      // libmpv 1.0+: a API é por instância (MPVLib.create devolve o objeto)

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
            mpv!!.command(arrayOf("loadfile", u))
        } catch (t: Throwable) {
            fail("O mpv não conseguiu abrir este canal."); return
        }
        handler.removeCallbacks(poll)
        handler.postDelayed(poll, 500)
    }

    private fun initCore(): Boolean {
        return try {
            val m = MPVLib.create(ctx.applicationContext) ?: error("libmpv não iniciou")
            mpv = m
            m.setOptionString("vo", "gpu")
            m.setOptionString("gpu-context", "android")
            m.setOptionString("opengl-es", "yes")
            m.setOptionString("hwdec", "mediacodec,mediacodec-copy")
            m.setOptionString("hwdec-codecs", "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1")
            m.setOptionString("ao", "audiotrack,opensles")
            m.setOptionString("user-agent", ua)
            m.setOptionString("tls-verify", "no")              // listas IPTV costumam ter certificado ruim
            m.setOptionString("network-timeout", "15")
            m.setOptionString("cache", "yes")
            m.setOptionString("demuxer-max-bytes", "32MiB")
            m.setOptionString("demuxer-readahead-secs", "8")
            m.setOptionString("alang", "pt,por")
            m.setOptionString("sid", "no")
            m.attachSurface(surface.holder.surface)            // define o "wid": antes do init()
            m.init()
            coreUp = true
            true
        } catch (t: Throwable) {
            mpv = null
            fail("O mpv não está disponível neste aparelho.")
            false
        }
    }

    private fun teardown() {
        handler.removeCallbacks(poll)
        if (!coreUp) return
        coreUp = false
        val m = mpv
        mpv = null
        if (m == null) return
        runCatching { m.detachSurface() }
        runCatching { m.destroy() }
    }

    // ---------- estado ----------
    private val poll = object : Runnable {
        override fun run() {
            if (!coreUp || released) return
            val m = mpv ?: return
            val pos = runCatching { m.getPropertyDouble("time-pos") }.getOrNull()
            val idle = runCatching { m.getPropertyBoolean("idle-active") }.getOrNull() == true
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

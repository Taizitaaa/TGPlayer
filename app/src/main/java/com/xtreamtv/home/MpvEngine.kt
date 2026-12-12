package com.xtreamtv.home

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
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
 *
 * ESCADA DE DECODIFICAÇÃO ([DecoderRung]): começa pelo decodificador de hardware (MediaCodec direto,
 * quase nada de CPU/bateria) e só desce se der problema: hardware -> hardware com cópia -> software.
 * "Problema" = o vídeo foi reconhecido mas o decodificador não entregou quadros a tempo, o mpv caiu
 * para software sozinho, ou a reprodução terminou logo depois de reconhecer o vídeo. Falta de rede NÃO
 * desce degrau. O degrau que funcionou fica memorizado por canal ([ChannelPrefs.learnedRung]).
 */
class MpvEngine(
    private val ctx: Context,
    private val surface: View,           // SurfaceView (tela cheia) ou TextureView (painel com cantos arredondados)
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
    private val prefs = ChannelPrefs(ctx)
    private var rung = DecoderRung.HW

    // TextureView: ao contrário da SurfaceView, respeita o recorte de cantos arredondados do quadro
    private var texSurface: Surface? = null
    private val texListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
            texSurface?.release()
            texSurface = Surface(st)
            tryLoad()
        }
        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {}
        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
            teardown()
            texSurface?.release(); texSurface = null
            return true
        }
        override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
    }

    init {
        active?.takeIf { it !== this }?.release()
        active = this
        surface.visibility = View.VISIBLE
        when (surface) {
            is SurfaceView -> surface.holder.addCallback(this)
            is TextureView -> {
                surface.surfaceTextureListener = texListener
                surface.surfaceTexture?.let { texSurface = Surface(it) }
            }
        }
    }

    /** A superfície onde o mpv desenha, se já estiver pronta. */
    private fun currentSurface(): Surface? = when (surface) {
        is SurfaceView -> surface.holder.surface.takeIf { it.isValid }
        is TextureView -> texSurface?.takeIf { it.isValid }
        else -> null
    }

    override fun play(url: String) {
        // troca de canal: recomeça do degrau que funcionou para ele (ou do hardware, se for novo);
        // o formato alternativo (.m3u8 <-> .ts) do mesmo canal mantém o degrau atual
        if (ChannelPrefs.key(url) != this.url?.let { ChannelPrefs.key(it) }) {
            rung = prefs.learnedRung(url)
            mpv?.let { applyRung(it, rung, runtime = true) }
        }
        this.url = url
        tryLoad()
    }

    override fun reload() = tryLoad()

    override fun stats(): VideoStats? {
        if (!coreUp || !ready) return null
        val w = prop("video-params/w")?.toIntOrNull() ?: return null
        val h = prop("video-params/h")?.toIntOrNull() ?: return null
        val fps = (prop("container-fps") ?: prop("estimated-vf-fps"))?.toFloatOrNull() ?: 0f
        val codec = when (val c = prop("video-format")) {
            "h264" -> "H.264"; "hevc" -> "H.265"; "mpeg2video" -> "MPEG-2"; else -> c?.uppercase()
        }
        return VideoStats(w, h, fps, codec)
    }

    override fun release() {
        if (released) return
        released = true
        handler.removeCallbacksAndMessages(null)
        when (surface) {
            is SurfaceView -> surface.holder.removeCallback(this)
            is TextureView -> surface.surfaceTextureListener = null
        }
        teardown()
        texSurface?.release(); texSurface = null
        if (active === this) active = null
    }

    // ---------- superfície ----------
    override fun surfaceCreated(holder: SurfaceHolder) { tryLoad() }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
    override fun surfaceDestroyed(holder: SurfaceHolder) { teardown() }

    private fun tryLoad() {
        if (released) return
        val u = url ?: return
        if (currentSurface() == null) return                 // o surfaceCreated / onSurfaceTextureAvailable chama de novo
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
            m.setOptionString("hwdec-codecs", "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1")
            applyRung(m, rung, runtime = false)
            m.setOptionString("ao", "audiotrack,opensles")
            m.setOptionString("user-agent", ua)
            m.setOptionString("tls-verify", "no")              // listas IPTV costumam ter certificado ruim
            m.setOptionString("network-timeout", "15")
            m.setOptionString("cache", "yes")
            m.setOptionString("demuxer-max-bytes", "32MiB")
            m.setOptionString("demuxer-readahead-secs", "8")
            m.setOptionString("alang", "pt,por")
            m.setOptionString("sid", "no")
            m.attachSurface(currentSurface() ?: error("sem superfície"))            // define o "wid": antes do init()
            m.init()
            coreUp = true
            true
        } catch (t: Throwable) {
            mpv = null
            fail("O mpv não está disponível neste aparelho.")
            false
        }
    }

    /** Configura o decodificador do degrau [r]. Antes do init() usa opções; com o núcleo no ar, o comando `set`. */
    private fun applyRung(m: MPVLib, r: DecoderRung, runtime: Boolean) {
        val soft = r == DecoderRung.SOFT
        val opts = listOf(
            "hwdec" to r.hwdec,
            // em software, tudo que alivia a CPU: sem filtro de laço nos quadros não-referência, decodificação
            // "rápida" e descarte de quadros no decodificador quando a TV box não acompanha
            "vd-lavc-fast" to if (soft) "yes" else "no",
            "vd-lavc-skiploopfilter" to if (soft) "nonref" else "default",
            "framedrop" to if (soft) "decoder+vo" else "vo"
        )
        for ((k, v) in opts) runCatching {
            if (runtime) m.command(arrayOf("set", k, v)) else m.setOptionString(k, v)
        }
    }

    /** Desce um degrau e recarrega o canal. false = já estava no último (aí o erro sobe para o [LivePlayback]). */
    private fun escalate(): Boolean {
        val m = mpv ?: return false
        val n = rung.next() ?: return false
        rung = n
        url?.let { prefs.setLearnedRung(it, n) }
        applyRung(m, n, runtime = true)
        tryLoad()
        return true
    }

    private fun prop(name: String): String? =
        runCatching { mpv?.getPropertyString(name) }.getOrNull()?.takeIf { it.isNotBlank() }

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
            val elapsed = System.currentTimeMillis() - loadAt
            // o mpv já reconheceu o vídeo (tem codec)? Então o problema, se houver, é do decodificador, não da rede
            val videoKnown = !ready && prop("video-codec") != null

            if (!ready && pos != null) {
                // o mpv cai para software sozinho quando o MediaCodec não abre: confere o que está de fato em uso
                val actual = prop("hwdec-current")
                if (rung != DecoderRung.SOFT && actual == "no") {
                    if (escalate()) { handler.postDelayed(this, 500); return }
                    rung = DecoderRung.SOFT
                    url?.let { prefs.setLearnedRung(it, rung) }
                }
                ready = true
                cb.onDecoder(rung.label)
                cb.onReady()
            } else if (idle && elapsed > 1_500) {
                // reconheceu o vídeo mas parou sem tocar = decodificador falhou: tenta o próximo degrau
                if (videoKnown && escalate()) { handler.postDelayed(this, 500); return }
                // depois de ter tocado, parar = a transmissão caiu: vale reconectar
                fail("O mpv não conseguiu abrir este canal.", network = ready)
                return
            } else if (videoKnown && elapsed > RUNG_TIMEOUT_MS && escalate()) {
                // vídeo reconhecido, mas nenhum quadro saiu a tempo: o decodificador travou
                handler.postDelayed(this, 500)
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
        /** Tempo que cada degrau tem para entregar o primeiro quadro (hardware + cópia cabem nos 10 s do watchdog). */
        const val RUNG_TIMEOUT_MS = 4_000L
        @Volatile var active: MpvEngine? = null
    }
}

package com.xtreamtv.home

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout

/**
 * Trailer do destaque: um vídeo do YouTube, mudo, que toca por cima da imagem enquanto o foco
 * está no destaque. O WebView só é criado na primeira vez que um trailer é pedido (aparelhos de TV
 * simples gastam memória à toa se ele ficar sempre pronto) e fica invisível até o vídeo realmente
 * começar a tocar; se o vídeo não puder ser incorporado, a imagem continua à mostra.
 */
class HeroTrailer(private val host: FrameLayout, private val insertAt: Int) {
    private val ui = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    private var currentId = ""

    /** Chamado quando o vídeo começa a tocar de verdade. */
    var onPlaying: (() -> Unit)? = null

    /** Chamado quando o YouTube recusa o vídeo (dono não permite incorporar, por exemplo). */
    var onFailed: (() -> Unit)? = null

    val isActive get() = currentId.isNotEmpty()

    /** O processo do WebView morreu (pouca memória): sem este tratamento o app inteiro fecha com tela branca. */
    private var broken = false

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWeb(): WebView = web ?: WebView(host.context).also { w ->
        w.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        w.alpha = 0f
        w.scaleX = 1.25f; w.scaleY = 1.25f         // preenche a área larga sem faixas pretas nas laterais
        w.isFocusable = false                      // nunca rouba o foco do controle remoto
        w.isFocusableInTouchMode = false
        w.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        w.isClickable = false
        w.setBackgroundColor(0xFF000000.toInt())
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false   // sem isso o vídeo não começa sozinho
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        w.webChromeClient = WebChromeClient()
        w.webViewClient = object : WebViewClient() {
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                ui.post { broken = true; destroy(); onFailed?.invoke() }
                return true                          // avisa o sistema que já tratamos: o app continua aberto
            }
        }
        w.addJavascriptInterface(Bridge(w), "Android")
        host.addView(w, insertAt)
        web = w
    }

    /** Recebe os avisos do player do YouTube (mantida pelo R8 por causa do @JavascriptInterface). */
    private inner class Bridge(private val w: WebView) {
        @JavascriptInterface fun playing() { ui.post { show(w) } }
        @JavascriptInterface fun failed() { ui.post { hideWeb(); onFailed?.invoke() } }
    }

    private fun show(w: WebView) {
        if (currentId.isEmpty()) return
        w.animate().alpha(1f).setDuration(400).start()
        onPlaying?.invoke()
    }

    private fun hideWeb() {
        web?.let { it.animate().cancel(); it.alpha = 0f }
    }

    fun play(youtubeId: String) {
        if (broken || youtubeId.isBlank() || youtubeId == currentId) return
        // aparelho sem WebView instalado: segue sem trailer, só com a imagem
        val w = try { ensureWeb() } catch (e: Exception) { return }
        currentId = youtubeId
        hideWeb()
        // IFrame API: avisa quando o vídeo toca (playing) ou quando o dono não permite incorporar (failed)
        val html = """
            <html><body style="margin:0;background:#000;overflow:hidden">
            <div id="p"></div>
            <script src="https://www.youtube.com/iframe_api"></script>
            <script>
              function onYouTubeIframeAPIReady(){
                new YT.Player('p',{width:'100%',height:'100%',videoId:'$youtubeId',
                  playerVars:{autoplay:1,mute:1,controls:0,rel:0,playsinline:1,modestbranding:1,iv_load_policy:3,disablekb:1,fs:0,loop:1,playlist:'$youtubeId'},
                  events:{
                    onReady:function(e){e.target.mute();e.target.playVideo();},
                    onStateChange:function(e){ if(e.data===1) Android.playing(); },
                    onError:function(){ Android.failed(); }
                  }});
              }
            </script></body></html>
        """.trimIndent()
        w.loadDataWithBaseURL("https://www.youtube.com", html, "text/html", "utf-8", null)
    }

    fun stop() {
        currentId = ""
        hideWeb()
        web?.loadUrl("about:blank")                // para o vídeo e o som
    }

    fun pause() { web?.onPause() }
    fun resume() { web?.onResume() }

    fun destroy() {
        ui.removeCallbacksAndMessages(null)
        web?.let { w ->
            host.removeView(w)
            runCatching { w.loadUrl("about:blank") }
            runCatching { w.destroy() }
        }
        web = null
        currentId = ""
    }
}

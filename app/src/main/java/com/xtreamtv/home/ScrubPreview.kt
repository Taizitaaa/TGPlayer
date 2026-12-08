package com.xtreamtv.home

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.lifecycle.LifecycleCoroutineScope
import coil3.load
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/**
 * Miniatura acima da barra de progresso enquanto o usuário avança/volta (filmes e séries).
 *
 * - Sempre mostra a miniatura com o tempo da posição, acompanhando o ponto da barra.
 * - Se [useFrames] estiver ligado, tenta trocar a capa pelo quadro real daquele instante
 *   (MediaMetadataRetriever numa thread própria, sem travar a tela). Se o servidor/formato não
 *   permitir, volta sozinho para a capa.
 */
class ScrubPreview(
    private val scope: LifecycleCoroutineScope,
    private val card: View,
    private val image: ImageView,
    private val timeText: TextView,
    private val bar: View,
    private val posterUrl: String?,
    private val url: () -> String,
    private val userAgent: () -> String,
    private val useFrames: () -> Boolean
) {
    private val exec = Executors.newSingleThreadExecutor()
    private val io = exec.asCoroutineDispatcher()
    private var retriever: MediaMetadataRetriever? = null
    @Volatile private var framesFailed = false
    private var job: Job? = null
    private var target = -1L

    /** Começou a avançar/voltar: mostra a miniatura (com a capa, até chegar um quadro). */
    fun begin() {
        card.visibility = View.VISIBLE
        if (posterUrl.isNullOrBlank()) image.setImageDrawable(null) else image.load(posterUrl)
    }

    /** A posição mudou: move a miniatura junto com o ponto da barra e atualiza o tempo/quadro. */
    fun update(posMs: Long, durMs: Long) {
        if (durMs <= 0) return
        if (card.visibility != View.VISIBLE) begin()
        val cw = card.layoutParams.width.toFloat()
        val barW = bar.width.toFloat()
        val x = barW * (posMs.toFloat() / durMs) - cw / 2f
        card.translationX = x.coerceIn(0f, (barW - cw).coerceAtLeast(0f))
        timeText.text = clock(posMs)
        if (useFrames() && !framesFailed) requestFrame(posMs)
    }

    fun end() {
        job?.cancel(); job = null
        target = -1L
        card.visibility = View.GONE
    }

    /** Liga/desliga a leitura de quadros: dá nova chance depois de uma falha. */
    fun resetFrames() { framesFailed = false }

    /** Fecha a conexão de leitura (ao sair da tela). */
    fun closeSource() {
        end()
        exec.execute { retriever?.release(); retriever = null }
    }

    fun destroy() {
        closeSource()
        exec.shutdown()
    }

    private fun requestFrame(posMs: Long) {
        target = posMs
        if (job?.isActive == true) return
        job = scope.launch {
            while (true) {
                val t = target
                if (t < 0) break
                target = -1L
                val bmp = withContext(io) { frameAt(t) }
                if (bmp != null) image.setImageBitmap(bmp)
                else if (framesFailed) break
            }
        }
    }

    // roda na thread própria (nunca na principal)
    private fun frameAt(posMs: Long): Bitmap? {
        return try {
            val r = retriever ?: open() ?: return null
            val raw = r.getFrameAtTime(posMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
            val w = 320
            val h = (raw.height * (w.toFloat() / raw.width)).toInt().coerceAtLeast(1)
            val out = Bitmap.createScaledBitmap(raw, w, h, true)
            if (out !== raw) raw.recycle()
            out
        } catch (e: Exception) {
            null
        }
    }

    private fun open(): MediaMetadataRetriever? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(url(), mapOf("User-Agent" to userAgent()))
            retriever = r
            r
        } catch (e: Exception) {
            framesFailed = true
            try { r.release() } catch (e: Exception) {}
            null
        }
    }

    private fun clock(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }
}

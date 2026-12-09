package com.xtreamtv.home

import android.view.animation.LinearInterpolator
import android.widget.ImageView

/**
 * Efeito de fundo estilo cinema (como o banner do rivo.st): a imagem de fundo faz um zoom bem lento
 * (efeito Ken Burns) enquanto entra com fade. Só mexe na escala da própria imagem, os degradês por cima
 * ficam parados. Em TVs de 2 GB ou menos o zoom é desligado para manter o app leve.
 */
object BackdropFx {
    private const val ZOOM = 1.08f

    /** Começa o zoom lento. Com [restart] falso, se o zoom já estiver rodando ele continua de onde está. */
    fun start(iv: ImageView, durationMs: Long = 12_000L, restart: Boolean = true) {
        if (Perf.lowRam(iv.context)) return
        if (!restart && iv.scaleX > 1f) return
        iv.animate().cancel()
        iv.scaleX = 1f
        iv.scaleY = 1f
        iv.post {
            iv.pivotX = iv.width * 0.5f
            iv.pivotY = iv.height * 0.4f          // zoom puxa um pouco para cima, onde ficam os rostos
            iv.animate()
                .scaleX(ZOOM).scaleY(ZOOM)
                .setDuration(durationMs)
                .setInterpolator(LinearInterpolator())
                .start()
        }
    }

    fun stop(iv: ImageView) {
        iv.animate().cancel()
        iv.scaleX = 1f
        iv.scaleY = 1f
    }
}

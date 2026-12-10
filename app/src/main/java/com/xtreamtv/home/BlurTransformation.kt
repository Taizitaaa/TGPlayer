package com.xtreamtv.home

import android.graphics.Bitmap
import coil3.size.Size
import coil3.transform.Transformation

/**
 * Desfoque de verdade feito na CPU, para o fundo da tela de detalhes ficar com manchas de cor lisas
 * (estilo tvOS) em qualquer Android, inclusive nas TVs com Android 9/10/11, que não têm RenderEffect.
 * Antes o app só ampliava uma imagem 160x90, o que dava um fundo "embaçado" cheio de blocos.
 *
 * Passos: reduz para algo bem pequeno, borra, amplia suavemente e borra de novo. Tudo em bitmaps pequenos,
 * então custa poucos milissegundos e o resultado fica guardado no cache do Coil.
 */
class BlurTransformation(
    private val smallW: Int = 96,
    private val bigW: Int = 480,
) : Transformation() {

    override val cacheKey: String = "blur_v2_${smallW}_$bigW"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        val ratio = input.height.toFloat() / input.width.toFloat()
        val sh = (smallW * ratio).toInt().coerceAtLeast(8)
        val bh = (bigW * ratio).toInt().coerceAtLeast(8)

        // 1) versão minúscula, borrada forte: vira só as manchas de cor da capa
        val small = Bitmap.createScaledBitmap(input, smallW, sh, true)
            .copy(Bitmap.Config.ARGB_8888, true)
        boxBlur(small, radius = 5, passes = 3)

        // 2) amplia com filtro e borra de novo para sumir qualquer degrau da ampliação
        val big = Bitmap.createScaledBitmap(small, bigW, bh, true)
            .copy(Bitmap.Config.ARGB_8888, true)
        if (small !== input) small.recycle()
        boxBlur(big, radius = 14, passes = 2)
        return big
    }

    /** Desfoque de caixa repetido (3 passadas ≈ gaussiano). Horizontal e vertical separados, bordas repetidas. */
    private fun boxBlur(bmp: Bitmap, radius: Int, passes: Int) {
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)
        repeat(passes) {
            blurLine(px, tmp, w, h, radius, horizontal = true)
            blurLine(tmp, px, w, h, radius, horizontal = false)
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h)
    }

    private fun blurLine(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
        val lines = if (horizontal) h else w
        val len = if (horizontal) w else h
        val step = if (horizontal) 1 else w
        val win = 2 * r + 1
        for (line in 0 until lines) {
            val base = if (horizontal) line * w else line
            var a = 0; var rr = 0; var g = 0; var b = 0
            // janela inicial, repetindo o pixel da borda para posições antes de 0
            for (i in -r..r) {
                val c = src[base + i.coerceIn(0, len - 1) * step]
                a += c ushr 24; rr += (c shr 16) and 255; g += (c shr 8) and 255; b += c and 255
            }
            for (i in 0 until len) {
                dst[base + i * step] = ((a / win) shl 24) or ((rr / win) shl 16) or ((g / win) shl 8) or (b / win)
                val out = src[base + (i - r).coerceIn(0, len - 1) * step]
                val inn = src[base + (i + r + 1).coerceIn(0, len - 1) * step]
                a += (inn ushr 24) - (out ushr 24)
                rr += ((inn shr 16) and 255) - ((out shr 16) and 255)
                g += ((inn shr 8) and 255) - ((out shr 8) and 255)
                b += (inn and 255) - (out and 255)
            }
        }
    }
}

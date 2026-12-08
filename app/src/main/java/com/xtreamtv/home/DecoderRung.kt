package com.xtreamtv.home

/**
 * Degraus da escada de decodificação do mpv, do mais leve para o mais pesado.
 * Só desce um degrau quando o anterior falha; assim a TV box fraca usa o chip de vídeo (pouca CPU/bateria)
 * sempre que possível e só cai para software em último caso.
 */
enum class DecoderRung(val label: String, val hwdec: String) {
    HW("hardware", "mediacodec"),            // MediaCodec direto na tela (zero-copy): o mais leve
    HW_COPY("hardware (cópia)", "mediacodec-copy"), // MediaCodec, mas devolvendo os quadros à CPU: mais compatível
    SOFT("software", "no");                  // CPU: funciona sempre, mas é o mais pesado

    fun next(): DecoderRung? = values().getOrNull(ordinal + 1)
}

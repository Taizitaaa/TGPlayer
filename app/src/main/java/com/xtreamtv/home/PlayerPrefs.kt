package com.xtreamtv.home

import android.content.Context

/** Ajustes do player (filmes e séries), guardados no aparelho. */
class PlayerPrefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("player_prefs", Context.MODE_PRIVATE)

    /** Ajusta a tela à taxa de quadros do vídeo (24/25/30/50/60). Opcional: a tela pode piscar ao trocar. */
    var frameRateMatch: Boolean
        get() = sp.getBoolean("fps_match", false)
        set(v) = sp.edit().putBoolean("fps_match", v).apply()

    /** Prefere o som surround (5.1); se o aparelho não conseguir, cai para estéreo sozinho. */
    var surround: Boolean
        get() = sp.getBoolean("surround", true)
        set(v) = sp.edit().putBoolean("surround", v).apply()

    /** Volume até 150% (ganho extra de ~3,5 dB). */
    var boost150: Boolean
        get() = sp.getBoolean("boost150", false)
        set(v) = sp.edit().putBoolean("boost150", v).apply()

    /**
     * Miniatura real da cena ao avançar/voltar. Abre uma SEGUNDA conexão com o servidor só para ler os quadros,
     * o que pode derrubar a reprodução em contas de IPTV com 1 conexão: por isso vem desligada.
     * Desligada, a miniatura mostra a capa do título com o tempo.
     */
    var scrubFrames: Boolean
        get() = sp.getBoolean("scrub_frames", false)
        set(v) = sp.edit().putBoolean("scrub_frames", v).apply()

    /** Mostra o elenco (com foto, quando há) no painel grande do topo. */
    var showCast: Boolean
        get() = sp.getBoolean("show_cast", true)
        set(v) = sp.edit().putBoolean("show_cast", v).apply()

    /** Força do desfoque do vidro da barra do topo (1 = leve, 8 = bem fosco). */
    var glassBlur: Int
        get() = sp.getInt("glass_blur", 5).coerceIn(1, 8)
        set(v) = sp.edit().putInt("glass_blur", v.coerceIn(1, 8)).apply()

    /** Tamanho da barra do topo (pílula de navegação): índice em [NAVBAR_SIZES]. Padrão = Média. */
    var navbarSize: Int
        get() = sp.getInt("navbar_size", 1).coerceIn(0, NAVBAR_SIZES.lastIndex)
        set(v) = sp.edit().putInt("navbar_size", v.coerceIn(0, NAVBAR_SIZES.lastIndex)).apply()

    val navbarScale: Float get() = NAVBAR_SIZES[navbarSize].second

    companion object {
        /** Nome e escala de cada tamanho (1.0 = botões de 36dp, barra de 46dp de altura). */
        val NAVBAR_SIZES = listOf(
            "Pequena" to 0.85f,
            "Média" to 1.0f,
            "Grande" to 1.2f,
            "Muito grande" to 1.4f
        )
    }
}

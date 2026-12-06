package com.xtreamtv.home

import android.content.Context

enum class SourceType { XTREAM, M3U_URL, M3U_FILE }

data class SourceConfig(
    val type: SourceType = SourceType.XTREAM,
    val server: String = "",
    val user: String = "",
    val pass: String = "",
    val m3uUrl: String = "",
    val m3uFileUri: String = "",
    val userAgent: String = "",
    val useHls: Boolean = false
)

/** Guarda a lista escolhida pelo usuário. Pode ser trocado pelo seu Prefs existente. */
class SourceStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("source_cfg", Context.MODE_PRIVATE)

    fun load(): SourceConfig? {
        val t = sp.getString("type", null) ?: return null
        return SourceConfig(
            type = runCatching { SourceType.valueOf(t) }.getOrDefault(SourceType.XTREAM),
            server = sp.getString("server", "").orEmpty(),
            user = sp.getString("user", "").orEmpty(),
            pass = sp.getString("pass", "").orEmpty(),
            m3uUrl = sp.getString("m3uUrl", "").orEmpty(),
            m3uFileUri = sp.getString("m3uFileUri", "").orEmpty(),
            userAgent = sp.getString("ua", "").orEmpty(),
            useHls = sp.getBoolean("hls", false)
        )
    }

    fun save(c: SourceConfig) = sp.edit()
        .putString("type", c.type.name).putString("server", c.server)
        .putString("user", c.user).putString("pass", c.pass)
        .putString("m3uUrl", c.m3uUrl).putString("m3uFileUri", c.m3uFileUri)
        .putString("ua", c.userAgent).putBoolean("hls", c.useHls).apply()
}

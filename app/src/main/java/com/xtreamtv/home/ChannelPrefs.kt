package com.xtreamtv.home

import android.content.Context
import android.net.Uri
import android.os.Build

/** Qual player usar. AUTO = ExoPlayer primeiro; se falhar, mpv (e vice-versa). */
enum class EngineKind(val label: String) { AUTO("Automático"), EXO("ExoPlayer"), MPV("mpv") }

/**
 * Escolha de player por canal (substituição manual) e o que o modo automático já aprendeu:
 * se um canal só funcionou no mpv, da próxima vez começa direto por ele.
 */
class ChannelPrefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("channel_engine", Context.MODE_PRIVATE)

    fun engineOf(url: String): EngineKind =
        runCatching { EngineKind.valueOf(sp.getString("o:" + key(url), null) ?: "AUTO") }
            .getOrDefault(EngineKind.AUTO)

    /** Substituição manual. Voltar para AUTO também esquece o que o automático tinha aprendido. */
    fun setOverride(url: String, kind: EngineKind) {
        val k = key(url)
        sp.edit().apply {
            if (kind == EngineKind.AUTO) { remove("o:$k"); remove("l:$k"); remove("r:$k") } else putString("o:$k", kind.name)
        }.apply()
    }

    fun learnedMpv(url: String) = sp.getBoolean("l:" + key(url), false)

    fun setLearnedMpv(url: String, v: Boolean) {
        val k = "l:" + key(url)
        sp.edit().apply { if (v) putBoolean(k, true) else remove(k) }.apply()
    }

    /** Degrau de decodificação (mpv) que funcionou para este canal; começa direto nele da próxima vez. */
    fun learnedRung(url: String): DecoderRung =
        runCatching { DecoderRung.valueOf(sp.getString("r:" + key(url), null) ?: "HW") }
            .getOrDefault(DecoderRung.HW)

    fun setLearnedRung(url: String, r: DecoderRung) {
        val k = "r:" + key(url)
        sp.edit().apply { if (r == DecoderRung.HW) remove(k) else putString(k, r.name) }.apply()
    }

    companion object {
        /** Xtream: servidor + id do canal (a troca de senha não perde a escolha). M3U: o próprio endereço. */
        fun key(url: String): String {
            val id = Regex("/live/[^/]+/[^/]+/(\\d+)\\.").find(url)?.groupValues?.get(1)
            return if (id != null) "xt:${Uri.parse(url).host}:$id" else url
        }

        /** mpv exige Android 8+ e a biblioteca presente no APK. */
        val mpvAvailable: Boolean by lazy {
            Build.VERSION.SDK_INT >= 26 &&
                runCatching { Class.forName("dev.jdtech.mpv.MPVLib") }.isSuccess
        }
    }
}

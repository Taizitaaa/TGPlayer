package com.xtreamtv.home

import android.app.ActivityManager
import android.content.Context

/** Detecta aparelhos com pouca memória (TVs de 2 GB ou menos) para o app usar o modo leve. */
object Perf {
    @Volatile private var cached: Boolean? = null

    fun lowRam(ctx: Context): Boolean = cached ?: run {
        val am = ctx.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        // TVs de "2 GB" informam entre ~1,5 e ~2,1 GB de memória total
        (am.isLowRamDevice || info.totalMem <= 2_300L * 1024 * 1024).also { cached = it }
    }
}

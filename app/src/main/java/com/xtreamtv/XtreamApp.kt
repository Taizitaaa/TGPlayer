package com.xtreamtv

import android.app.Application
import android.graphics.Bitmap
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import okhttp3.OkHttpClient

/** ImageLoader único do app, ajustado para listas longas de pôsteres/logos. */
class XtreamApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        com.xtreamtv.home.Tmdb.init(this)
        // Se o app fechar sozinho, grava o motivo; a próxima abertura mostra o erro para ser corrigido.
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val text = "Thread: ${t.name}\n" + android.util.Log.getStackTraceString(e)
                java.io.File(filesDir, CRASH_FILE).writeText(text)
            }
            previous?.uncaughtException(t, e)
        }
    }

    companion object { const val CRASH_FILE = "last_crash.txt" }

    override fun newImageLoader(): ImageLoader {
        val low = com.xtreamtv.home.Perf.lowRam(this)
        return ImageLoader.Builder(this)
            .okHttpClient { OkHttpClient.Builder()
                // o padrão (5 por host) deixa os pôsteres na fila: quase todos vêm do mesmo servidor de imagens
                .dispatcher(okhttp3.Dispatcher().apply { maxRequests = if (low) 24 else 64; maxRequestsPerHost = if (low) 8 else 16 })
                .addInterceptor { chain ->
                val r = chain.request()
                chain.proceed(if (r.header("User-Agent") != null) r else
                    r.newBuilder().header("User-Agent", "Mozilla/5.0").build())
            }.build() }
            .memoryCache { MemoryCache.Builder(this).maxSizePercent(if (low) 0.08 else 0.15).build() }
            .diskCache {
                DiskCache.Builder().directory(cacheDir.resolve("img")).maxSizeBytes(150L * 1024 * 1024).build()
            }
            .bitmapConfig(Bitmap.Config.RGB_565)      // metade da memória por imagem
            .respectCacheHeaders(false)               // servidores IPTV costumam mandar no-cache
            .crossfade(false)
            .build()
    }
}

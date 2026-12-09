package com.xtreamtv

import android.app.Application
import android.graphics.Bitmap
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.bitmapConfig
import coil3.request.crossfade
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath

/** ImageLoader único do app (Coil 3), ajustado para listas longas de pôsteres/logos. */
class XtreamApp : Application(), SingletonImageLoader.Factory, Configuration.Provider {
    override fun onCreate() {
        super.onCreate()
        com.xtreamtv.home.Tmdb.init(this)
        // já na tela de perfil: lê a cópia da Home e o catálogo do disco, para a Home abrir pronta
        com.xtreamtv.home.Warmup.start(this)
        // cache de imagens do Coil 2 (formato antigo): apaga uma vez, em segundo plano
        Thread { runCatching { cacheDir.resolve("img").takeIf { it.exists() }?.deleteRecursively() } }.start()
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

    /** WorkManager só é iniciado quando for usado (não pesa na abertura do app em TV de 2 GB). */
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setMinimumLoggingLevel(android.util.Log.ERROR).build()

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        val low = com.xtreamtv.home.Perf.lowRam(this)
        val client = OkHttpClient.Builder()
            // o padrão (5 por host) deixa os pôsteres na fila: quase todos vêm do mesmo servidor de imagens
            .dispatcher(okhttp3.Dispatcher().apply { maxRequests = if (low) 24 else 64; maxRequestsPerHost = if (low) 8 else 16 })
            .addInterceptor { chain ->
                val r = chain.request()
                chain.proceed(if (r.header("User-Agent") != null) r else
                    r.newBuilder().header("User-Agent", "Mozilla/5.0").build())
            }.build()
        return ImageLoader.Builder(this)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { client })) }
            .memoryCache { MemoryCache.Builder().maxSizePercent(this, if (low) 0.08 else 0.15).build() }
            .diskCache {
                // Coil 3 não respeita o cache-control do servidor por padrão (servidores IPTV mandam no-cache)
                DiskCache.Builder().directory(cacheDir.resolve("img3").toOkioPath()).maxSizeBytes(150L * 1024 * 1024).build()
            }
            .bitmapConfig(Bitmap.Config.RGB_565)      // metade da memória por imagem
            .crossfade(false)
            .build()
    }
}

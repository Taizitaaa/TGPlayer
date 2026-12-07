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
    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .okHttpClient { OkHttpClient.Builder().addInterceptor { chain ->
                val r = chain.request()
                chain.proceed(if (r.header("User-Agent") != null) r else
                    r.newBuilder().header("User-Agent", "Mozilla/5.0").build())
            }.build() }
            .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.25).build() }
            .diskCache {
                DiskCache.Builder().directory(cacheDir.resolve("img")).maxSizeBytes(150L * 1024 * 1024).build()
            }
            .bitmapConfig(Bitmap.Config.RGB_565)      // metade da memória por imagem
            .respectCacheHeaders(false)               // servidores IPTV costumam mandar no-cache
            .crossfade(false)
            .build()
}

package com.xtreamtv.home

import android.content.Context
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Aquecimento da abertura: assim que o processo nasce (tela de perfil, com a animação do logo), já
 * lê do disco a cópia da tela inicial e o catálogo de Filmes e Séries, e baixa o banner do destaque.
 * Quando a pessoa escolhe o perfil, a Home encontra tudo pronto em memória.
 *
 * O [ContentRepository] é compartilhado: a Home reaproveita o mesmo que foi aquecido (mesma lista = mesma instância).
 */
object Warmup {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val started = AtomicBoolean(false)

    @Volatile private var repo: ContentRepository? = null
    @Volatile private var repoCfg: SourceConfig? = null

    private class Snap(val key: String, val profile: String?, val data: HomeSnapshot.Data?, val backdrops: Map<String, String>)
    @Volatile private var snap: Snap? = null

    /** Repositório da lista atual: o mesmo enquanto a lista não mudar (o catálogo em memória é reaproveitado). */
    @Synchronized
    fun repoFor(ctx: Context, cfg: SourceConfig): ContentRepository {
        val cur = repo
        if (cur != null && repoCfg == cfg) return cur
        return ContentRepository(ctx.applicationContext, cfg).also { repo = it; repoCfg = cfg }
    }

    /** Cópia da tela inicial já lida no aquecimento (uma vez só), se for da mesma lista e do mesmo perfil. */
    fun takeSnapshot(cfg: SourceConfig, profile: String?): Pair<HomeSnapshot.Data?, Map<String, String>>? {
        val s = snap ?: return null
        snap = null
        return if (s.key == cfg.stableKey() && s.profile == profile) s.data to s.backdrops else null
    }

    /** Chamar no onCreate do Application. Roda em segundo plano e é seguro chamar mais de uma vez. */
    fun start(ctx: Context) {
        if (!started.compareAndSet(false, true)) return
        val app = ctx.applicationContext
        scope.launch {
            val cfg = runCatching { SourceStore(app).load() }.getOrNull() ?: return@launch
            val profile = runCatching { ProfileStore(app).currentId }.getOrNull()

            // 1) cópia da tela inicial + banners: arquivos pequenos, lidos primeiro
            val data = HomeSnapshot.load(app, cfg, profile)
            val backdrops = HomeSnapshot.loadBackdrops(app, cfg, profile)
            snap = Snap(cfg.stableKey(), profile, data, backdrops)

            // 2) imagens do destaque: só baixa para o disco do Coil (sem decodificar nem ocupar memória)
            if (data != null) {
                val urls = data.hero.take(2).mapNotNull { h ->
                    backdrops[(if (h.isSeries) "s" else "m") + h.id] ?: h.imageUrl
                }
                val loader = SingletonImageLoader.get(app)
                urls.forEach { u ->
                    runCatching {
                        loader.enqueue(ImageRequest.Builder(app).data(u).size(64, 64)
                            .memoryCachePolicy(CachePolicy.DISABLED).build())
                    }
                }
            }

            // 3) catálogo de Filmes e Séries (o Início usa os dois). Em TV de 2 GB: um por vez
            val r = repoFor(app, cfg)
            runCatching {
                if (Perf.lowRam(app)) { r.rows(1); r.rows(2) }
                else listOf(async { r.rows(1) }, async { r.rows(2) }).awaitAll()
            }
        }
    }
}

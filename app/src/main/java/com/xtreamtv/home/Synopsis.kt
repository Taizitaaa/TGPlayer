package com.xtreamtv.home

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Sinopse sob demanda para o card que abre ao receber o foco.
 * Filmes da lista só trazem a nota; a sinopse vem de get_vod_info / get_series_info (e do TMDB, se houver chave).
 * Guarda em memória o que já buscou, então voltar ao mesmo card é instantâneo.
 */
object Synopsis {
    private val cache = ConcurrentHashMap<String, VodInfo>()
    private val asked = ConcurrentHashMap.newKeySet<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private fun keyOf(item: HomeItem) = when (val p = item.payload) {
        is SeriesRef -> "s" + p.seriesId
        is StreamRef -> p.url
        else -> null
    }

    /** Chama [cb] (na thread principal) com a linha de informações e a sinopse. Itens sem fonte de detalhes não chamam nada. */
    fun request(repo: ContentRepository?, item: HomeItem, cb: (meta: String, plot: String) -> Unit) {
        val key = keyOf(item) ?: return
        cache[key]?.let { cb(meta(it), it.plot); return }
        val r = repo ?: return
        if (!asked.add(key)) return                        // já está buscando; o próximo foco no card usa o cache
        scope.launch {
            val info = try {
                when (val p = item.payload) {
                    is SeriesRef -> r.seriesInfo(p, item.title)
                    is StreamRef -> r.vodInfo(p.url, item.title)
                    else -> null
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { null }
            asked.remove(key)
            if (info != null) { cache[key] = info; cb(meta(info), info.plot) } else cb("", "")
        }
    }

    private fun meta(i: VodInfo): String = listOfNotNull(
        i.year.takeIf { it.isNotBlank() },
        if (i.seasons > 0) (if (i.seasons == 1) "1 temporada" else "${i.seasons} temporadas") else i.duration.takeIf { it.isNotBlank() },
        i.rating.takeIf { it.isNotBlank() }?.let { "★ $it" }
    ).joinToString("  ·  ")
}

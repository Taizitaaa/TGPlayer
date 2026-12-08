package com.xtreamtv.home

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Atualiza a lista (canais, filmes e séries) em segundo plano a cada poucas horas, para o app já abrir
 * com o catálogo novo. Só roda com internet e usa a lista que estiver configurada na hora.
 */
class CatalogRefreshWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val cfg = SourceStore(applicationContext).load() ?: return Result.success()   // sem lista: nada a fazer
        val ok = ContentRepository(applicationContext, cfg).refreshAll()
        return if (ok) Result.success() else Result.retry()
    }

    companion object {
        private const val NAME = "catalog_refresh"
        private const val EVERY_HOURS = 6L

        /** Agenda (uma vez só: se já está agendado, não reinicia a contagem). */
        fun schedule(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<CatalogRefreshWorker>(EVERY_HOURS, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(ctx.applicationContext)
                .enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }

        /** Lista removida: para de atualizar. */
        fun cancel(ctx: Context) {
            WorkManager.getInstance(ctx.applicationContext).cancelUniqueWork(NAME)
        }
    }
}

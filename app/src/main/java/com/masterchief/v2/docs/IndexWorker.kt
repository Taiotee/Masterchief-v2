package com.masterchief.v2.docs

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Keeps the document index fresh in the background (a few times a day, not on low battery). */
class IndexWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (Duplicates.autoEnabled(applicationContext) && com.masterchief.v2.phone.Capability.FILES.granted(applicationContext)) {
            runCatching { Duplicates.clean(applicationContext, null, 1024, auto = true) }
        }
        DocIndex.update(applicationContext)
        PhotoIndex.update(applicationContext)
        return Result.success()
    }

    companion object {
        private const val PERIODIC = "doc_index_periodic"
        private const val NOW = "doc_index_now"

        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<IndexWorker>(8, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
        }

        /** Runs an update soon if the last one is older than [olderThanMs]. */
        fun kick(context: Context, olderThanMs: Long = 6 * 3_600_000L) {
            if (System.currentTimeMillis() - DocIndex.lastRun(context) < olderThanMs) return
            WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<IndexWorker>().build())
        }
    }
}

package com.masterchief.v2.auto

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.masterchief.v2.docs.Duplicates
import com.masterchief.v2.phone.Capability
import java.util.concurrent.TimeUnit

/**
 * The background clean-up: removes exact duplicate files (pre-approved by the user) and warns when
 * storage runs low. Runs about twice a day when the battery isn't low; "test" runs the self-test
 * through this same background path so the user can see the automatic job really works.
 */
class CleanupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        if (inputData.getBoolean(TEST, false)) {
            val r = Duplicates.selfTest(ctx, "in the background")
            Duplicates.notifyCleaned(ctx, "Auto clean-up test", r)
            return Result.success()
        }
        if (Duplicates.autoEnabled(ctx) && Capability.FILES.granted(ctx)) {
            runCatching { Duplicates.clean(ctx, null, 1024, auto = true) }
        }
        runCatching { StorageAdvisor.checkLow(ctx) }
        return Result.success()
    }

    companion object {
        private const val PERIODIC = "cleanup_periodic"
        private const val TEST = "test"

        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<CleanupWorker>(12, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .setInitialDelay(20, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
        }

        /** Runs the self-test through the background job system now. */
        fun runTest(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "cleanup_test", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<CleanupWorker>().setInputData(workDataOf(TEST to true)).build()
            )
        }

        /** Runs the real automatic clean-up through the background job system now. */
        fun runNow(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork("cleanup_now", ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<CleanupWorker>().build())
        }
    }
}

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
            val r = runCatching { Duplicates.clean(ctx, null, 1024, auto = true) }.getOrElse { "failed: ${it.message}" }
            if (!r.startsWith("A duplicate scan is already running")) {
                ctx.getSharedPreferences(AUTO_PREFS, 0).edit()
                    .putLong("lastAuto", System.currentTimeMillis()).putString("lastAutoResult", r.substringBefore('\n').take(160)).apply()
            }
        }
        if (SmartClean.enabled(ctx) && Capability.FILES.granted(ctx)) {
            runCatching { SmartClean.run(ctx) }
        }
        ctx.getSharedPreferences(AUTO_PREFS, 0).edit().putLong("lastWorker", System.currentTimeMillis()).apply()
        runCatching { com.masterchief.v2.storage.MemoryCard.tidy(ctx) }
        runCatching { StorageAdvisor.checkLow(ctx) }
        return Result.success()
    }

    companion object {
        private const val PERIODIC = "cleanup_periodic"
        private const val TEST = "test"
        private const val AUTO_PREFS = "cleanup_auto"

        /** When the automatic duplicate clean-up last ran by itself, and what it did. */
        fun lastAuto(context: Context): Pair<Long, String> = context.getSharedPreferences(AUTO_PREFS, 0).let {
            it.getLong("lastAuto", 0) to it.getString("lastAutoResult", "").orEmpty()
        }

        /**
         * ColorOS often skips the 12-hour job when the app has been in the background. If it's overdue,
         * run it now (called on app start, after updates and from the 15-minute worker).
         */
        fun catchUp(context: Context) {
            com.masterchief.v2.storage.Keeper.tick(context)
            if (!(Duplicates.autoEnabled(context) || SmartClean.enabled(context)) || !Capability.FILES.granted(context)) return
            val last = context.getSharedPreferences(AUTO_PREFS, 0).getLong("lastWorker", 0)
            if (System.currentTimeMillis() - last > 13 * 3_600_000L) runNow(context)
        }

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

package ru.rubirds.app.data.sync

import android.content.Context
import androidx.work.*
import ru.rubirds.app.RuBirdsApp
import java.util.concurrent.TimeUnit

class SyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as RuBirdsApp).container
        if (!container.sessionStore.hasCredentials()) return Result.success()
        val res = container.repository.syncAll(fullObservations = false)
        if (res.isSuccess && !container.repository.hasPendingWrites()) return Result.success()
        // R04: bound automatic retries so conflicted or permanently failing items never spin forever
        return if (runAttemptCount >= 5) Result.failure() else Result.retry()
    }

    companion object {
        private const val UNIQUE_WORK = "rubirds_sync_pending"

        fun enqueueOneShot(context: Context) {
            val req = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_WORK,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                req,
            )
        }
    }
}

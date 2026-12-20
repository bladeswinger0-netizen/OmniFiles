package com.omnifiles.core.jobs

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit

/** Daily housekeeping: permanently removes Recycle Bin items older than 30 days. */
@HiltWorker
internal class PurgeTrashWorker @AssistedInject constructor(
    @Assisted ctx: Context,
    @Assisted params: WorkerParameters,
    private val trash: TrashManager,
) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        trash.purgeOlderThan(TrashManager.RETENTION_MS)
        return Result.success()
    }
}

object TrashScheduler {
    fun schedule(ctx: Context) {
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
            "purge-trash",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<PurgeTrashWorker>(1, TimeUnit.DAYS).build(),
        )
    }
}

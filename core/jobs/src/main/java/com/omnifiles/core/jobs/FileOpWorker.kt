package com.omnifiles.core.jobs

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.omnifiles.core.fs.ProviderRegistry
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException

@HiltWorker
class FileOpWorker @AssistedInject constructor(
    @Assisted ctx: Context,
    @Assisted params: WorkerParameters,
    private val registry: ProviderRegistry,
    private val trash: TrashManager,
) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val kind = JobKind.valueOf(inputData.getString(KEY_KIND) ?: return fail("Bad job"))
        val sources = (inputData.getStringArray(KEY_SOURCES) ?: emptyArray()).mapNotNull { registry.resolve(it) }
        val dest = inputData.getString(KEY_DEST)?.let { registry.resolve(it) }
        val name = inputData.getString(KEY_NAME)
        if (kind != JobKind.DELETE && kind != JobKind.TRASH && dest == null) return fail("Destination not found")

        val title = when (kind) { JobKind.COPY -> "Copying"; JobKind.MOVE -> "Moving"; JobKind.DELETE -> "Deleting"; JobKind.TRASH -> "Moving to Recycle Bin"; JobKind.COMPRESS -> "Compressing" }
        val total = if (kind == JobKind.DELETE || kind == JobKind.TRASH) 0L else FileOps.totalSize(sources)
        var done = 0L
        var last = 0L
        var current = ""

        suspend fun publish(force: Boolean = false) {
            val now = SystemClock.elapsedRealtime()
            if (!force && now - last < 300) return
            last = now
            try { setForeground(foregroundInfo(title, current, done, total)) } catch (_: IllegalStateException) { }
            setProgress(workDataOf(KEY_DONE to done, KEY_TOTAL to total))
        }

        val progress: Progress = { n -> done += n; publish() }
        val errors = mutableListOf<String>()

        publish(force = true)
        if (kind == JobKind.COMPRESS) {
            current = name ?: "Archive.zip"
            // Passwords never touch WorkManager's database: only an in-memory token travels in the input data.
            val token = inputData.getString(KEY_SECRET)
            val password = token?.let { JobSecrets.take(it) }
            if (token != null && password == null) {
                return fail("The password was lost because the app restarted. Please try again.")
            }
            try {
                ArchiveWriters.create(
                    inputData.getString(KEY_FORMAT) ?: "zip", sources, dest!!, current, password,
                    applicationContext.cacheDir, progress,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errors += e.message ?: e.javaClass.simpleName
            } finally {
                password?.fill('\u0000')
            }
        } else {
            for (src in sources) {
                current = src.name
                try {
                    when (kind) {
                        JobKind.COPY -> FileOps.copy(src, dest!!, progress)
                        JobKind.MOVE -> FileOps.move(src, dest!!, progress)
                        JobKind.DELETE -> src.delete()
                        JobKind.TRASH -> trash.trash(src)
                        JobKind.COMPRESS -> Unit
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    errors += "${src.name}: ${e.message ?: e.javaClass.simpleName}"
                }
            }
        }
        return if (errors.isEmpty()) Result.success()
        else fail("${errors.size} item(s) failed. ${errors.first()}")
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo("Preparing…", "", 0, 0)

    private fun fail(msg: String) = Result.failure(workDataOf(KEY_ERROR to msg))

    private fun foregroundInfo(title: String, text: String, done: Long, total: Long): ForegroundInfo {
        val ctx = applicationContext
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "File operations", NotificationManager.IMPORTANCE_LOW)
        )
        val determinate = total > 0
        val notif = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, if (determinate) (done * 100 / total).toInt() else 0, !determinate)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel, "Cancel",
                WorkManager.getInstance(ctx).createCancelPendingIntent(id),
            )
            .build()
        val nid = id.hashCode()
        return if (Build.VERSION.SDK_INT >= 29)
            ForegroundInfo(nid, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(nid, notif)
    }

    companion object {
        const val CHANNEL = "file_ops"
        const val KEY_KIND = "kind"
        const val KEY_SOURCES = "sources"
        const val KEY_DEST = "dest"
        const val KEY_NAME = "name"
        const val KEY_FORMAT = "format"
        const val KEY_SECRET = "secret"
        const val KEY_ERROR = "error"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
    }
}

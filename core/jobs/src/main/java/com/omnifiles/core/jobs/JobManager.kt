package com.omnifiles.core.jobs

import android.content.Context
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

enum class JobKind { COPY, MOVE, DELETE, TRASH, COMPRESS }

sealed interface JobResult {
    data object Done : JobResult
    data object Cancelled : JobResult
    data class Failed(val message: String) : JobResult
}

@Singleton
class JobManager @Inject constructor(@ApplicationContext private val ctx: Context) {

    private val wm get() = WorkManager.getInstance(ctx)

    /**
     * Runs the job as a foreground worker (notification + cancel) and suspends until it finishes.
     * [format] ("zip" or "7z") and [password] only apply to COMPRESS.
     */
    suspend fun run(
        kind: JobKind,
        sources: List<String>,
        dest: String?,
        name: String? = null,
        format: String? = null,
        password: CharArray? = null,
    ): JobResult {
        val token = password?.let { JobSecrets.put(it) }
        try {
            // NOTE: WorkManager input is capped at ~10KB; chunk the sources if you ever select thousands of files.
            val req = OneTimeWorkRequestBuilder<FileOpWorker>()
                .setInputData(
                    workDataOf(
                        FileOpWorker.KEY_KIND to kind.name,
                        FileOpWorker.KEY_SOURCES to sources.toTypedArray(),
                        FileOpWorker.KEY_DEST to dest,
                        FileOpWorker.KEY_NAME to name,
                        FileOpWorker.KEY_FORMAT to format,
                        FileOpWorker.KEY_SECRET to token,
                    )
                )
                .build()
            wm.enqueue(req)
            val info = wm.getWorkInfoByIdFlow(req.id).first { it != null && it.state.isFinished }!!
            return when (info.state) {
                WorkInfo.State.SUCCEEDED -> JobResult.Done
                WorkInfo.State.CANCELLED -> JobResult.Cancelled
                else -> JobResult.Failed(info.outputData.getString(FileOpWorker.KEY_ERROR) ?: "Operation failed")
            }
        } finally {
            token?.let { JobSecrets.discard(it) }
        }
    }
}

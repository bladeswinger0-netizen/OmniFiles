package com.omnifiles.core.fs

import android.content.Context
import android.os.Environment
import android.os.storage.StorageManager
import java.io.File

data class LocalVolume(val dir: File, val label: String, val primary: Boolean)

/** Mounted storage volumes the app can reach directly (internal storage, SD cards, USB drives). */
object LocalVolumes {
    fun list(ctx: Context): List<LocalVolume> {
        val sm = ctx.getSystemService(StorageManager::class.java)
        val dirs = ctx.getExternalFilesDirs(null).filterNotNull().mapNotNull { f ->
            val p = f.absolutePath
            val i = p.indexOf("/Android/data")
            if (i > 0) File(p.substring(0, i)) else null
        }.distinct().filter { it.isDirectory }
            .ifEmpty { listOf(Environment.getExternalStorageDirectory()) }
        return dirs.mapIndexed { idx, d ->
            val primary = idx == 0
            val label = if (primary) "Internal storage"
            else runCatching { sm.getStorageVolume(d)?.getDescription(ctx) }.getOrNull() ?: d.name
            LocalVolume(d, label, primary)
        }
    }
}

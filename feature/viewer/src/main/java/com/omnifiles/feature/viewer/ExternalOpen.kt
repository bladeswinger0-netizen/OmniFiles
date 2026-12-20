package com.omnifiles.feature.viewer

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/** "Open with…" hand-off. Needs the FileProvider declared in the app manifest. */
internal fun openExternally(ctx: Context, file: File, mime: String?): Boolean = runCatching {
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
    val view = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, mime ?: "*/*")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(view, null))
}.isSuccess

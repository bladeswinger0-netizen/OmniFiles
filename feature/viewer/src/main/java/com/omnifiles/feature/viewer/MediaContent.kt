package com.omnifiles.feature.viewer

import android.net.Uri
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.io.File

/** Video and audio via Media3 ExoPlayer. Released with the composition, paused when the app stops. */
@OptIn(UnstableApi::class)
@Composable
internal fun MediaContent(file: File, isAudio: Boolean) {
    val ctx = LocalContext.current
    val exo = remember(file) {
        ExoPlayer.Builder(ctx).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(exo) { onDispose { exo.release() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { exo.pause() }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { c ->
            PlayerView(c).apply {
                player = exo
                useController = true
                if (isAudio) controllerShowTimeoutMs = 0 // keep controls visible for audio
            }
        },
        update = { it.player = exo },
    )
}

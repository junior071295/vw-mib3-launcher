package com.vw.mib3.launcher.ui.components

import android.net.Uri
import android.view.TextureView
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import java.io.File

/**
 * Creates and owns a single continuous silent looping ExoPlayer instance for the active
 * animated cover path. Hoisting this above the compact/expanded Now Playing transition ensures
 * the video NEVER pauses, reloads, or hits hardware-decoder contention when expanding/collapsing.
 */
@OptIn(UnstableApi::class)
@Composable
fun rememberSharedMotionPlayer(localVideoPath: String?): ExoPlayer? {
    val context = LocalContext.current
    val validPath = remember(localVideoPath) {
        if (!localVideoPath.isNullOrBlank() && File(localVideoPath).exists()) localVideoPath else null
    }

    val player = remember(validPath) {
        if (validPath == null) {
            null
        } else {
            ExoPlayer.Builder(context).build().apply {
                setMediaItem(MediaItem.fromUri(Uri.fromFile(File(validPath))))
                repeatMode = Player.REPEAT_MODE_ONE
                volume = 0f
                videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
                playWhenReady = true
                prepare()
            }
        }
    }

    DisposableEffect(player) {
        onDispose {
            player?.release()
        }
    }

    return player
}

/**
 * Lightweight TextureView surface attached to an existing shared ExoPlayer.
 * Works cleanly inside Compose AnimatedContent / scale / alpha transitions without
 * SurfaceView z-order artifacts or decoder restarts.
 */
@Composable
fun MotionArtworkSurface(
    exoPlayer: ExoPlayer,
    modifier: Modifier = Modifier
) {
    AndroidView(
        factory = { ctx ->
            TextureView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                exoPlayer.setVideoTextureView(this)
                if (!exoPlayer.isPlaying) {
                    exoPlayer.playWhenReady = true
                }
            }
        },
        update = { textureView ->
            exoPlayer.setVideoTextureView(textureView)
            if (!exoPlayer.isPlaying) {
                exoPlayer.playWhenReady = true
            }
        },
        onRelease = { textureView ->
            // ExoPlayer only clears if this TextureView is still the active target,
            // so transferring to the expanded/collapsed view never interrupts playback.
            exoPlayer.clearVideoTextureView(textureView)
        },
        modifier = modifier
    )
}

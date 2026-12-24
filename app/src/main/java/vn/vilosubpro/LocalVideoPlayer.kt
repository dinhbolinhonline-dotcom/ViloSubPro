package vn.vilosubpro

import android.content.Context
import android.net.Uri
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView

/**
 * In-app Media3 player for user-selected local videos and direct media URLs.
 * Protected DRM streams and websites requiring their own authenticated player
 * remain the responsibility of the embedded browser.
 */
class LocalVideoPlayer(context: Context) : LinearLayout(context) {
    private val exoPlayer = ExoPlayer.Builder(context).build()
    private val playerView = PlayerView(context).apply {
        player = exoPlayer
        useController = true
        layoutParams = LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    init {
        orientation = VERTICAL
        addView(playerView)
    }

    fun play(uri: Uri) {
        exoPlayer.setMediaItem(MediaItem.fromUri(uri))
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    fun pause() {
        exoPlayer.pause()
    }

    fun release() {
        exoPlayer.release()
    }
}

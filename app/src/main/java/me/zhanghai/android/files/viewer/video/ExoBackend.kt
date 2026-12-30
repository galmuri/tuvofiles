package me.zhanghai.android.files.viewer.video

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import me.zhanghai.android.files.R
import java.io.File

/** ExoPlayer with the decoders of the phone. Starts fast, but reads fewer formats. */
class ExoBackend(
    private val context: Context,
    private val playerView: PlayerView,
    file: File,
    subtitle: File?,
    startPosition: Long,
    playWhenReady: Boolean,
    private val listener: VideoBackend.Listener
) : VideoBackend, Player.Listener {
    private val player = ExoPlayer.Builder(
        context, DefaultRenderersFactory(context).setEnableDecoderFallback(true)
    ).build()
    private val videoUri = Uri.fromFile(file)
    private val handler = Handler(Looper.getMainLooper())

    // ExoPlayer doesn't report the passing of time by itself.
    private val timeRunnable = object : Runnable {
        override fun run() {
            listener.onTime(time)
            handler.postDelayed(this, TIME_INTERVAL_MILLIS)
        }
    }

    init {
        playerView.player = player
        player.addListener(this)
        player.setMediaItem(mediaItem(subtitle), startPosition)
        player.playWhenReady = playWhenReady
        player.prepare()
    }

    private fun mediaItem(subtitle: File?): MediaItem {
        val builder = MediaItem.Builder().setUri(videoUri)
        if (subtitle != null) {
            val mimeType = if (subtitle.extension == "vtt") {
                MimeTypes.TEXT_VTT
            } else {
                MimeTypes.APPLICATION_SUBRIP
            }
            builder.setSubtitleConfigurations(
                listOf(
                    MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(subtitle))
                        .setMimeType(mimeType)
                        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        .build()
                )
            )
        }
        return builder.build()
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        when (playbackState) {
            Player.STATE_READY -> {
                if (player.duration != C.TIME_UNSET) {
                    listener.onLength(player.duration)
                }
                listener.onPlaying()
            }
            Player.STATE_ENDED -> listener.onEnded()
            else -> {}
        }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        handler.removeCallbacks(timeRunnable)
        if (isPlaying) {
            handler.post(timeRunnable)
            listener.onPlaying()
        } else {
            listener.onPaused()
        }
    }

    override fun onRenderedFirstFrame() {
        listener.onFirstPicture()
    }

    override fun onTracksChanged(tracks: Tracks) {
        // A sound or picture the phone can't decode would just be missing, without an error.
        val hasUnsupported = tracks.groups.any { group ->
            (group.type == C.TRACK_TYPE_VIDEO || group.type == C.TRACK_TYPE_AUDIO) &&
                !group.isSupported
        }
        if (hasUnsupported) {
            listener.onError()
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        error.printStackTrace()
        listener.onError()
    }

    override val name: String
        get() = "ExoPlayer"

    override val isPlaying: Boolean
        get() = player.isPlaying

    override val time: Long
        get() = player.currentPosition

    override val length: Long
        get() = player.duration.takeIf { it != C.TIME_UNSET } ?: 0

    override fun play() {
        player.play()
    }

    override fun pause() {
        player.pause()
    }

    override fun seekTo(millis: Long) {
        player.seekTo(millis)
    }

    override fun setRate(rate: Float) {
        player.setPlaybackSpeed(rate)
    }

    override fun subtitleTracks(): List<VideoTrack> {
        val tracks = tracksOfType(C.TRACK_TYPE_TEXT)
        if (tracks.isEmpty()) {
            return tracks
        }
        val off = VideoTrack(
            context.getString(R.string.video_player_subtitle_off), tracks.none { it.isSelected }
        ) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
        }
        return listOf(off) + tracks
    }

    override fun audioTracks(): List<VideoTrack> = tracksOfType(C.TRACK_TYPE_AUDIO)

    private fun tracksOfType(type: Int): List<VideoTrack> =
        player.currentTracks.groups.filter { it.type == type && it.isSupported }
            .mapIndexed { index, group ->
                val format = group.getTrackFormat(0)
                val name = listOfNotNull(format.label, format.language).joinToString(" - ")
                    .ifEmpty { (index + 1).toString() }
                VideoTrack(name, group.isSelected) {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(type, false)
                        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0))
                        .build()
                }
            }

    override fun addSubtitle(file: File) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .build()
        // The video is opened again with the file beside it, at the same place.
        player.setMediaItem(mediaItem(file), player.currentPosition)
        player.prepare()
    }

    override fun release() {
        handler.removeCallbacks(timeRunnable)
        player.removeListener(this)
        playerView.player = null
        player.release()
    }

    companion object {
        private const val TIME_INTERVAL_MILLIS = 500L

        private val VIDEO_EXTENSIONS = setOf("mp4", "m4v", "mov", "mkv", "webm", "3gp")
        private val SUBTITLE_EXTENSIONS = setOf("srt", "vtt")

        fun canTry(videoName: String): Boolean =
            VideoSubtitles.extensionOf(videoName) in VIDEO_EXTENSIONS

        fun canShowSubtitle(name: String): Boolean =
            VideoSubtitles.extensionOf(name) in SUBTITLE_EXTENSIONS
    }
}

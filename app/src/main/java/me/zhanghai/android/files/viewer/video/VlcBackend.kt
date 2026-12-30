package me.zhanghai.android.files.viewer.video

import android.net.Uri
import android.os.ParcelFileDescriptor
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File

/** libVLC, which reads nearly every format. */
class VlcBackend(
    libVlc: LibVLC,
    videoLayout: VLCVideoLayout,
    file: File?,
    uri: Uri?,
    // Owned by this player and closed with it.
    private val descriptor: ParcelFileDescriptor?,
    startPosition: Long,
    private val listener: VideoBackend.Listener
) : VideoBackend {
    private val player = MediaPlayer(libVlc)
    private var isReleased = false

    init {
        player.attachViews(videoLayout, null, true, false)
        player.setEventListener { event ->
            // Events may still arrive for a player that is gone.
            if (!isReleased) {
                onEvent(event)
            }
        }
        val media = when {
            file != null -> Media(libVlc, Uri.fromFile(file))
            descriptor != null -> Media(libVlc, descriptor.fileDescriptor)
            else -> Media(libVlc, uri!!)
        }
        if (startPosition > 0) {
            media.addOption(":start-time=${startPosition / 1000}")
        }
        player.setMedia(media)
        media.release()
        player.play()
    }

    private fun onEvent(event: MediaPlayer.Event) {
        when (event.type) {
            MediaPlayer.Event.Playing -> listener.onPlaying()
            MediaPlayer.Event.Paused -> listener.onPaused()
            MediaPlayer.Event.Vout -> {
                if (event.voutCount > 0) {
                    listener.onFirstPicture()
                }
            }
            MediaPlayer.Event.LengthChanged -> listener.onLength(player.length)
            MediaPlayer.Event.TimeChanged -> listener.onTime(player.time)
            MediaPlayer.Event.EndReached -> listener.onEnded()
            MediaPlayer.Event.EncounteredError -> listener.onError()
        }
    }

    override val name: String
        get() = "VLC"

    override val isPlaying: Boolean
        get() = player.isPlaying

    override val time: Long
        get() = player.time

    override val length: Long
        get() = player.length

    override fun play() {
        player.play()
    }

    override fun pause() {
        player.pause()
    }

    override fun seekTo(millis: Long) {
        player.setTime(millis)
    }

    override fun setRate(rate: Float) {
        player.setRate(rate)
    }

    override fun subtitleTracks(): List<VideoTrack> =
        player.spuTracks?.map { track ->
            VideoTrack(track.name, track.id == player.spuTrack) { player.setSpuTrack(track.id) }
        }.orEmpty()

    override fun audioTracks(): List<VideoTrack> =
        player.audioTracks?.map { track ->
            VideoTrack(track.name, track.id == player.audioTrack) {
                player.setAudioTrack(track.id)
            }
        }.orEmpty()

    override fun addSubtitle(file: File) {
        player.addSlave(IMedia.Slave.Type.Subtitle, Uri.fromFile(file), true)
    }

    override fun release() {
        isReleased = true
        player.stop()
        player.detachViews()
        player.release()
        descriptor?.close()
    }
}

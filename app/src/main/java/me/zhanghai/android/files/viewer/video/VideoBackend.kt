package me.zhanghai.android.files.viewer.video

import java.io.File

/** A track of sound or subtitles that can be chosen. */
class VideoTrack(val name: String, val isSelected: Boolean, val select: () -> Unit)

/** One player engine playing one video. Used on the main thread only. */
interface VideoBackend {
    interface Listener {
        fun onPlaying()
        fun onPaused()
        fun onFirstPicture()
        fun onLength(millis: Long)
        fun onTime(millis: Long)
        fun onEnded()
        /** The engine can't play this video, or a part of it. */
        fun onError()
    }

    val name: String
    val isPlaying: Boolean
    val time: Long
    val length: Long

    fun play()
    fun pause()
    fun seekTo(millis: Long)
    fun setRate(rate: Float)
    fun subtitleTracks(): List<VideoTrack>
    fun audioTracks(): List<VideoTrack>
    fun addSubtitle(file: File)
    fun release()
}

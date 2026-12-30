package me.zhanghai.android.files.viewer.video

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat
import org.videolan.libvlc.LibVLC

/**
 * The one player engine of this process. Creating it loads a large native library, which takes
 * noticeably long the first time, so it is made once, ahead of the first video, and kept.
 */
object VideoEngine {
    const val LOG_TAG = "VideoStart"

    /** The times of opening a video, in the log and on the screen. Off unless looked into. */
    const val IS_TIME_LOG_ON = false

    // Long enough for the first screen to have appeared.
    private const val PREPARE_DELAY_MILLIS = 1500L

    private var libVlc: LibVLC? = null

    /** How long making the engine took, for the time shown on the player. */
    @Volatile
    var createMillis = 0L
        private set

    /** Waits if the engine is being made, so this must not be called on the main thread. */
    @Synchronized
    fun get(): LibVLC =
        libVlc ?: run {
            val start = SystemClock.elapsedRealtime()
            LibVLC(
                application, arrayListOf(
                    "--subsdec-encoding=UTF-8",
                    // Smaller numbers are larger letters.
                    "--freetype-rel-fontsize=14"
                )
            ).also {
                libVlc = it
                createMillis = SystemClock.elapsedRealtime() - start
                if (IS_TIME_LOG_ON) {
                    Log.i(LOG_TAG, "engine created in $createMillis ms")
                }
            }
        }

    fun prepareLater() {
        Handler(Looper.getMainLooper()).postDelayed({
            if (Settings.VIDEO_OPEN_IN_APP.valueCompat) {
                Thread({
                    try {
                        get()
                    } catch (e: Throwable) {
                        // The player reports it when a video is opened.
                        e.printStackTrace()
                    }
                }, "VideoEngine").start()
            }
        }, PREPARE_DELAY_MILLIS)
    }
}

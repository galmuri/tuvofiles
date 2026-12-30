package me.zhanghai.android.files.viewer.video

/** Decides whether a place in a video is worth coming back to. */
object VideoResume {
    private const val MIN_POSITION_MILLIS = 10_000L
    private const val MIN_LEFT_MILLIS = 10_000L

    fun isWorthKeeping(position: Long, length: Long): Boolean {
        if (position < MIN_POSITION_MILLIS) {
            return false
        }
        // The last few percent are usually the credits.
        return length <= 0 || length - position > maxOf(MIN_LEFT_MILLIS, length * 3 / 100)
    }
}

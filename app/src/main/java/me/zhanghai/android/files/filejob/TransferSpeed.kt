package me.zhanghai.android.files.filejob

/** The speed of a transfer over the last few seconds. */
class TransferSpeedMeter {
    private class Sample(val timeMillis: Long, val bytes: Long)

    private val samples = ArrayDeque<Sample>()

    /** Records the number of bytes transferred so far. */
    fun add(timeMillis: Long, bytes: Long) {
        val last = samples.lastOrNull()
        if (last != null && bytes < last.bytes) {
            samples.clear()
        }
        // Samples close to each other replace each other, so that the list stays short.
        if (samples.size >= 2
            && timeMillis - samples[samples.size - 2].timeMillis < MIN_SAMPLE_MILLIS) {
            samples.removeLast()
        }
        samples.addLast(Sample(timeMillis, bytes))
        trim(timeMillis)
    }

    /** Returns the bytes per second, or null while there is too little to tell. */
    fun bytesPerSecond(nowMillis: Long): Long? {
        trim(nowMillis)
        val first = samples.firstOrNull() ?: return null
        val duration = nowMillis - first.timeMillis
        if (duration < MIN_DURATION_MILLIS) {
            return null
        }
        return (samples.last().bytes - first.bytes) * 1000 / duration
    }

    // One sample older than the window stays, so that a stalled transfer slows down to zero.
    private fun trim(nowMillis: Long) {
        while (samples.size >= 2 && nowMillis - samples[1].timeMillis >= WINDOW_MILLIS) {
            samples.removeFirst()
        }
    }

    companion object {
        private const val WINDOW_MILLIS = 5_000L
        private const val MIN_SAMPLE_MILLIS = 250L
        private const val MIN_DURATION_MILLIS = 1_000L
    }
}

/** Returns the seconds left, or null if the speed doesn't allow a guess. */
fun remainingSeconds(totalBytes: Long, doneBytes: Long, bytesPerSecond: Long?): Long? {
    if (bytesPerSecond == null || bytesPerSecond <= 0 || totalBytes <= 0) {
        return null
    }
    val left = (totalBytes - doneBytes).coerceAtLeast(0)
    return (left + bytesPerSecond - 1) / bytesPerSecond
}

fun formatClock(seconds: Long): String {
    val twoDigits = { value: Long -> value.toString().padStart(2, '0') }
    return if (seconds >= 3600) {
        "${seconds / 3600}:${twoDigits(seconds / 60 % 60)}:${twoDigits(seconds % 60)}"
    } else {
        "${twoDigits(seconds / 60)}:${twoDigits(seconds % 60)}"
    }
}

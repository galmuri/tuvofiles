package me.zhanghai.android.files.filejob

import android.os.SystemClock

/** A running copy, move, extraction or compression, as shown on the screen. */
class FileTransfer(
    val jobId: Int,
    val title: String,
    val fileName: String,
    val fileIndex: Int,
    val fileCount: Int,
    val doneBytes: Long,
    val totalBytes: Long,
    val bytesPerSecond: Long?,
    val elapsedMillis: Long,
    /** Files are being deleted: [doneBytes] and [totalBytes] count files then. */
    val isDelete: Boolean = false
) {
    val percent: Int
        get() = if (totalBytes > 0) {
            (doneBytes.coerceIn(0, totalBytes) * 100.0 / totalBytes).toInt()
        } else {
            0
        }

    val remainingSeconds: Long?
        get() = remainingSeconds(totalBytes, doneBytes, bytesPerSecond)
}

/** A transfer that has just ended without a problem. */
class FinishedTransfer(val fileName: String, val fileCount: Int)

/** The progress of the running file jobs. Jobs write it and the screen reads it. */
object FileTransfers {
    private class State(val startMillis: Long) {
        val meter = TransferSpeedMeter()
        var title = ""
        var fileName = ""
        var fileIndex = 0
        var fileCount = 0
        var doneBytes = 0L
        var totalBytes = 0L
        var isShown = false
        var isDelete = false
    }

    private val states = LinkedHashMap<Int, State>()

    /**
     * @param copiedBytes the bytes really read and written, which skipped or renamed files are not
     * part of, so that they don't count towards the speed
     */
    @Synchronized
    fun update(
        jobId: Int,
        title: String,
        fileName: String,
        fileIndex: Int,
        fileCount: Int,
        doneBytes: Long,
        totalBytes: Long,
        copiedBytes: Long,
        isDelete: Boolean = false
    ) {
        val now = SystemClock.elapsedRealtime()
        val state = states.getOrPut(jobId) { State(now) }
        state.title = title
        state.isDelete = isDelete
        state.fileName = fileName
        state.fileIndex = fileIndex
        state.fileCount = fileCount
        state.doneBytes = doneBytes
        state.totalBytes = totalBytes
        state.meter.add(now, copiedBytes)
    }

    private var finished: FinishedTransfer? = null
    private var finishedMillis = 0L

    @Synchronized
    fun finish(jobId: Int, isSuccessful: Boolean) {
        val state = states.remove(jobId) ?: return
        val now = SystemClock.elapsedRealtime()
        // Very short ones would only make the screen flicker.
        if (isSuccessful && now - state.startMillis >= MIN_ANNOUNCED_MILLIS) {
            finished = FinishedTransfer(state.fileName, state.fileCount)
            finishedMillis = now
        }
    }

    /** The transfer that has ended within the given time, if any. */
    @Synchronized
    fun recentlyFinished(withinMillis: Long): FinishedTransfer? =
        finished?.takeIf { SystemClock.elapsedRealtime() - finishedMillis < withinMillis }

    val isActive: Boolean
        @Synchronized
        get() = states.isNotEmpty()

    @Synchronized
    fun snapshot(): List<FileTransfer> {
        val now = SystemClock.elapsedRealtime()
        return states.map { (jobId, state) ->
            FileTransfer(
                jobId, state.title, state.fileName, state.fileIndex, state.fileCount,
                state.doneBytes, state.totalBytes, state.meter.bytesPerSecond(now),
                now - state.startMillis, state.isDelete
            )
        }
    }

    /**
     * Returns whether there is a transfer that has been running for a while and hasn't been
     * announced yet, and counts all current ones as announced.
     */
    @Synchronized
    fun takeUnshown(minElapsedMillis: Long): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (states.values.none { !it.isShown && now - it.startMillis >= minElapsedMillis }) {
            return false
        }
        states.values.forEach { it.isShown = true }
        return true
    }

    private const val MIN_ANNOUNCED_MILLIS = 1000L
}

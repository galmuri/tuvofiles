package me.zhanghai.android.files.provider.common

/**
 * The rules for going on with a transfer that was cut off.
 *
 * A file being transferred is written under another name, which tells which version of the source it
 * belongs to. It gets its own name only after all of it has arrived.
 */
object ResumeRules {
    const val SUFFIX = ".mfpart"

    /** Smaller files are simply transferred again. */
    const val MIN_SIZE = 2L * 1024 * 1024

    /** How much of the end of a part is compared with the source before going on. */
    private const val CHECK_SIZE = 64 * 1024

    private const val MAX_NAME_BYTES = 255

    /** Returns the name for the unfinished file, or `null` if that name would be too long. */
    fun getPartName(name: String, sourceSize: Long, sourceTimeSeconds: Long): String? {
        val partName = "$name.${sourceSize.toString(36)}-${sourceTimeSeconds.toString(36)}$SUFFIX"
        return partName.takeIf { it.toByteArray(Charsets.UTF_8).size <= MAX_NAME_BYTES }
    }

    /** Whether an unfinished file of [partSize] bytes may be added to. */
    fun canContinue(partSize: Long, sourceSize: Long): Boolean = partSize in 1..sourceSize

    fun getCheckSize(partSize: Long): Int = minOf(partSize, CHECK_SIZE.toLong()).toInt()
}

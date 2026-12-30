package me.zhanghai.android.files.provider.ftp

import java.security.MessageDigest
import java.util.zip.CRC32

// Having an FTP server compute a hash of a file. Nothing here depends on Android.
//
// None of these commands is part of the FTP standard, so which one works depends on the server.

enum class FtpHashAlgorithm(val label: String, val hexLength: Int) {
    SHA256("SHA-256", 64),
    SHA512("SHA-512", 128),
    SHA1("SHA-1", 40),
    MD5("MD5", 32),
    CRC32("CRC32", 8)
}

data class FtpHashMethod(val command: String, val algorithm: FtpHashAlgorithm)

/** The commands other than HASH, the preferred ones first. */
private val COMMANDS = listOf(
    FtpHashMethod("XSHA256", FtpHashAlgorithm.SHA256),
    FtpHashMethod("XSHA512", FtpHashAlgorithm.SHA512),
    FtpHashMethod("XSHA1", FtpHashAlgorithm.SHA1),
    FtpHashMethod("XSHA", FtpHashAlgorithm.SHA1),
    FtpHashMethod("XMD5", FtpHashAlgorithm.MD5),
    FtpHashMethod("MD5", FtpHashAlgorithm.MD5),
    FtpHashMethod("XCRC", FtpHashAlgorithm.CRC32)
)

/**
 * Returns what a server offers, the preferred ones first.
 *
 * @param hasFeature whether the reply to FEAT names a feature
 * @param hashValues what follows HASH there, such as "SHA-256*;SHA-1;MD5"
 */
fun findFtpHashMethods(
    hasFeature: (String) -> Boolean,
    hashValues: List<String>
): List<FtpHashMethod> {
    val names = hashValues.flatMap { it.split(';', ' ', ',') }
        .map { it.trim().removeSuffix("*").uppercase() }
        .toSet()
    val hash = FtpHashAlgorithm.entries.filter { it.label in names }
        .map { FtpHashMethod("HASH", it) }
    return hash + COMMANDS.filter { hasFeature(it.command) }
}

/**
 * Reads the hash from a reply such as "250 1A2B3C4D" or "213 SHA-256 0-9 0f3c... name", in lower
 * case. Returns `null` if there is none.
 */
fun parseFtpHashReply(method: FtpHashMethod, reply: String): String? {
    val line = reply.trim().lines().lastOrNull()?.trim() ?: return null
    // The first word is the reply code.
    val words = line.split(' ', '\t').filter { it.isNotEmpty() }.drop(1)
        .map { it.trim('"', '.', ',').removePrefix("0x").removePrefix("0X") }
    val length = method.algorithm.hexLength
    // A CRC-32 may come without its leading zeros.
    val isCrc = method.algorithm == FtpHashAlgorithm.CRC32
    fun isHash(word: String): Boolean =
        (if (isCrc) word.length in 1..length else word.length == length) &&
            word.all { it in "0123456789abcdefABCDEF" }
    // HASH puts the name of the file after the hash, the others have nothing after it.
    val word = if (method.command == "HASH") {
        words.firstOrNull { isHash(it) }
    } else if (isCrc) {
        words.lastOrNull()?.takeIf { isHash(it) }
    } else {
        words.lastOrNull { isHash(it) }
    }
    return word?.lowercase()?.padStart(length, '0')
}

/** Computes several hashes of the same bytes at once. */
class FtpHashes(algorithms: Collection<FtpHashAlgorithm>) {
    private val crc = CRC32()

    private val digests = algorithms.filter { it != FtpHashAlgorithm.CRC32 }
        .associateWith { MessageDigest.getInstance(it.label) }

    fun update(bytes: ByteArray, offset: Int, length: Int) {
        crc.update(bytes, offset, length)
        for (digest in digests.values) {
            digest.update(bytes, offset, length)
        }
    }

    /** The hashes of everything given so far, in lower case. Can be called only once. */
    fun finish(): Map<FtpHashAlgorithm, String> {
        val result = digests.mapValues { (_, digest) ->
            digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        }
        return result + (FtpHashAlgorithm.CRC32 to "%08x".format(crc.value))
    }
}

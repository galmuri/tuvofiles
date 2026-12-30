package me.zhanghai.android.files.provider.dropbox

import java.security.MessageDigest
import java.security.SecureRandom

/** The parts of the Dropbox protocol that don't need Android. */
object DropboxProtocol {
    private const val BASE64_URL =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    /** Base64 with the URL alphabet and without padding. */
    fun base64Url(bytes: ByteArray): String {
        val result = StringBuilder()
        var buffer = 0
        var bits = 0
        for (byte in bytes) {
            buffer = ((buffer shl 8) or (byte.toInt() and 0xFF)) and 0xFFFF
            bits += 8
            while (bits >= 6) {
                bits -= 6
                result.append(BASE64_URL[(buffer shr bits) and 0x3F])
            }
        }
        if (bits > 0) {
            result.append(BASE64_URL[(buffer shl (6 - bits)) and 0x3F])
        }
        return result.toString()
    }

    fun newCodeVerifier(): String =
        base64Url(ByteArray(48).also { SecureRandom().nextBytes(it) })

    fun codeChallenge(verifier: String): String =
        base64Url(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        )

    fun isValidAppKey(appKey: String): Boolean =
        appKey.isNotEmpty() && appKey.all { it in 'a'..'z' || it in '0'..'9' }

    /** Without a redirect URI, Dropbox shows the code for the user to copy. */
    fun authorizeUrl(appKey: String, verifier: String): String =
        "https://www.dropbox.com/oauth2/authorize?client_id=$appKey&response_type=code" +
            "&code_challenge=${codeChallenge(verifier)}&code_challenge_method=S256" +
            "&token_access_type=offline"

    /** Arguments in an HTTP header must be ASCII, so everything else is escaped. */
    fun headerSafeJson(json: String): String =
        buildString {
            for (char in json) {
                if (char.code < 0x7F) {
                    append(char)
                } else {
                    append("\\u")
                    append(char.code.toString(16).padStart(4, '0'))
                }
            }
        }

    /** Whether two names are the same to Dropbox, which ignores case, but not to us. */
    fun isCaseOnlyChange(path: String, newPath: String): Boolean =
        path != newPath && path.equals(newPath, ignoreCase = true)

    /** The API calls the root folder "", not "/". */
    fun apiPath(path: String): String = if (path == "/") "" else path
}

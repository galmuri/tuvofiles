package me.zhanghai.android.files.provider.gdrive

import me.zhanghai.android.files.provider.dropbox.DropboxProtocol
import java.net.URLDecoder
import java.net.URLEncoder

/** The parts of the Google Drive protocol that don't need Android. */
object GoogleDriveProtocol {
    const val FOLDER_TYPE = "application/vnd.google-apps.folder"
    private const val GOOGLE_TYPE_PREFIX = "application/vnd.google-apps."

    // A name on Google Drive may contain "/", which a path here can't.
    private const val SLASH_SUBSTITUTE = '\u2215'

    fun newCodeVerifier(): String = DropboxProtocol.newCodeVerifier()

    fun isValidClientId(clientId: String): Boolean =
        clientId.endsWith(".apps.googleusercontent.com") && clientId.none { it.isWhitespace() }

    fun redirectUri(port: Int): String = "http://127.0.0.1:$port"

    /** For a client of the "Desktop app" type, which may be sent back to this device. */
    fun authorizeUrl(clientId: String, verifier: String, port: Int): String =
        "https://accounts.google.com/o/oauth2/v2/auth" +
            "?client_id=${encode(clientId)}" +
            "&redirect_uri=${encode(redirectUri(port))}" +
            "&response_type=code" +
            "&scope=${encode("https://www.googleapis.com/auth/drive")}" +
            "&code_challenge=${DropboxProtocol.codeChallenge(verifier)}" +
            "&code_challenge_method=S256" +
            "&access_type=offline&prompt=consent"

    /** The code, given either by itself or inside the address that the browser was sent to. */
    fun parseCode(input: String): String? {
        val text = input.trim()
        if (text.isEmpty()) {
            return null
        }
        if (!text.contains("code=")) {
            return text.takeUnless { it.contains("://") || it.contains("error=") }
        }
        val value = text.substringAfter("code=").substringBefore('&').substringBefore(' ')
        return URLDecoder.decode(value, "UTF-8").ifEmpty { null }
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    /** Google's own documents have no content of their own to download. */
    fun isGoogleDocument(mimeType: String): Boolean =
        mimeType.startsWith(GOOGLE_TYPE_PREFIX) && mimeType != FOLDER_TYPE

    private fun documentSuffix(mimeType: String): String =
        if (isGoogleDocument(mimeType)) {
            when (val type = mimeType.removePrefix(GOOGLE_TYPE_PREFIX)) {
                "document" -> ".gdoc"
                "spreadsheet" -> ".gsheet"
                "presentation" -> ".gslides"
                else -> ".g$type"
            }
        } else {
            ""
        }

    /** The name shown here for a name on Google Drive. */
    fun displayName(name: String, mimeType: String): String {
        val shown = name.replace('/', SLASH_SUBSTITUTE)
        val safe = when (shown) {
            "", ".", ".." -> "_$shown"
            else -> shown
        }
        return safe + documentSuffix(mimeType)
    }

    /** The name to give Google Drive for a name typed here. */
    fun driveName(name: String, mimeType: String): String =
        name.removeSuffix(documentSuffix(mimeType)).replace(SLASH_SUBSTITUTE, '/')

    /** Google Drive allows files with the same name in a folder, so later ones are numbered. */
    fun numberedName(name: String, number: Int): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) {
            "${name.substring(0, dot)} ($number)${name.substring(dot)}"
        } else {
            "$name ($number)"
        }
    }
}

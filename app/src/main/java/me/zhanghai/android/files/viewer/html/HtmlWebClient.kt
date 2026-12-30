package me.zhanghai.android.files.viewer.html

import android.net.Uri
import android.os.Build
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.RequiresApi
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java8.nio.file.Path
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.viewer.ViewerFonts

/**
 * Shows an HTML file with the files next to it. The host name doesn't exist; a request for it is
 * answered from the folder of the file, for the kinds of files that a page is made of only.
 */
class HtmlWebClient(
    private val file: Path,
    /** False when only the file itself and what is next to it may be read, not folders below. */
    private val mayReadFolders: Boolean,
    private val onLink: (Uri) -> Unit,
    private val onFinished: () -> Unit,
    private val onFailed: (String) -> Unit,
    private val onGone: () -> Unit
) : WebViewClient() {
    @Volatile
    var isNetworkAllowed = true

    /** The font that the person chose in place of those of the page, if any. */
    @Volatile
    var font: File? = null

    /** A number that changes with the font, so that the one before isn't kept. */
    @Volatile
    var fontVersion = 0

    /** The zoom of the page, 0 until it has been told. */
    var scale = 0f
        private set

    /** The part of an address that tells which page of the folder it is, or null. */
    fun pagePathOf(url: String?): String? {
        val uri = Uri.parse(url ?: return null)
        return if (uri.scheme == "https" && uri.host == HOST) uri.encodedPath else null
    }

    fun urlOf(pagePath: String): String = "https://$HOST$pagePath"

    override fun onScaleChanged(view: WebView, oldScale: Float, newScale: Float) {
        scale = newScale
    }

    val pageUrl: String
        get() = Uri.Builder()
            .scheme("https")
            .authority(HOST)
            .appendPath(file.fileName.toString())
            .build()
            .toString()

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest
    ): WebResourceResponse? {
        val url = request.url
        if (url.scheme != "https" && url.scheme != "http") {
            return null
        }
        if (url.host != HOST) {
            // The pages of the other viewers of the app are never reached from here.
            if (url.host?.endsWith(".invalid") == true || !isNetworkAllowed) {
                return notFound()
            }
            return null
        }
        val names = url.pathSegments
        if (names.size == 1 && names[0] == FONT_NAME) {
            val font = font ?: return notFound()
            return try {
                respond(ViewerFonts.mimeTypeOf(font), null, font.inputStream())
            } catch (e: IOException) {
                e.printStackTrace()
                notFound()
            }
        }
        if (names.isEmpty() || names.any { it == ".." || it == "." || '/' in it }) {
            return notFound()
        }
        if (!mayReadFolders && names.size > 1) {
            return notFound()
        }
        val extension = names.last().substringAfterLast('.', "").lowercase()
        val isFileItself = names.size == 1 && names[0] == file.fileName.toString()
        val mimeType = MIME_TYPES[extension]
            ?: if (isFileItself) "text/html" else return notFound()
        return try {
            var path = file.parent ?: return notFound()
            for (name in names) {
                path = path.resolve(name)
            }
            if (mimeType == "text/html" || mimeType == "application/xhtml+xml") {
                respondPage(mimeType, path)
            } else {
                respond(mimeType, null, path.newInputStream())
            }
        } catch (e: Exception) {
            e.printStackTrace()
            if (request.isForMainFrame) {
                view.post { onFailed(e.toString()) }
            }
            notFound()
        }
    }

    /** A page is read whole, to tell its encoding when it doesn't say. */
    @Throws(IOException::class)
    private fun respondPage(mimeType: String, path: Path): WebResourceResponse {
        val output = ByteArrayOutputStream()
        path.newInputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) {
                    break
                }
                output.write(buffer, 0, count)
                if (output.size() > MAX_PAGE_SIZE) {
                    throw IOException("The page is too large")
                }
            }
        }
        val bytes = output.toByteArray()
        val head = String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1)
        val encoding = when {
            head.contains("charset=", true) || head.contains("encoding=", true) -> null
            isUtf8(bytes) -> "UTF-8"
            // Older Korean pages.
            else -> "EUC-KR"
        }
        return respond(mimeType, encoding, ByteArrayInputStream(withFont(mimeType, bytes)))
    }

    /** The page with a style added that puts the chosen font in place of its own. */
    private fun withFont(mimeType: String, bytes: ByteArray): ByteArray {
        if (font == null) {
            return bytes
        }
        // Code keeps its letters of equal width.
        val style = "<style>@font-face{font-family:'UserFont';" +
            "src:url('/$FONT_NAME?v=$fontVersion')}" +
            "body,body *:not(pre):not(code):not(kbd):not(samp):not(pre *):not(code *)" +
            "{font-family:'UserFont'!important}</style>"
        // One letter for each byte, so that the place found is the place in the bytes.
        val end = String(bytes, Charsets.ISO_8859_1).lastIndexOf("</body>", ignoreCase = true)
        val at = when {
            end >= 0 -> end
            // Nothing may follow the end of a document of XML.
            mimeType == "text/html" -> bytes.size
            else -> return bytes
        }
        return bytes.copyOfRange(0, at) + style.toByteArray() + bytes.copyOfRange(at, bytes.size)
    }

    private fun isUtf8(bytes: ByteArray): Boolean =
        try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes))
            true
        } catch (e: CharacterCodingException) {
            false
        }

    private fun respond(
        mimeType: String,
        encoding: String?,
        data: InputStream
    ): WebResourceResponse {
        val headers = mutableMapOf("Cache-Control" to "no-store")
        if (!isNetworkAllowed) {
            // Also stops what doesn't come through here, such as web sockets.
            headers["Content-Security-Policy"] =
                "default-src 'self' data: blob: 'unsafe-inline' 'unsafe-eval'"
        }
        return WebResourceResponse(mimeType, encoding, 200, "OK", headers, data)
    }

    private fun notFound(): WebResourceResponse =
        WebResourceResponse(
            "text/plain", null, 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0))
        )

    @RequiresApi(Build.VERSION_CODES.N)
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        if (!request.isForMainFrame) {
            return false
        }
        // A page doesn't get to open the browser by itself.
        return handleUrl(request.url, request.hasGesture())
    }

    // For Android 6.
    @Suppress("OVERRIDE_DEPRECATION")
    override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
        handleUrl(Uri.parse(url), true)

    private fun handleUrl(url: Uri, hasGesture: Boolean): Boolean {
        if (url.scheme == "https" && url.host == HOST) {
            return false
        }
        if (hasGesture && url.scheme in LINK_SCHEMES) {
            onLink(url)
        }
        return true
    }

    override fun onPageFinished(view: WebView, url: String) {
        onFinished()
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        onGone()
        return true
    }

    companion object {
        private const val HOST = "htmlfile.invalid"
        private const val FONT_NAME = "__userfont"
        private const val MAX_PAGE_SIZE = 20 * 1024 * 1024
        private val LINK_SCHEMES = setOf("http", "https", "mailto", "tel")
        private val MIME_TYPES = mapOf(
            "html" to "text/html",
            "htm" to "text/html",
            "xhtml" to "application/xhtml+xml",
            "css" to "text/css",
            "js" to "text/javascript",
            "mjs" to "text/javascript",
            "json" to "application/json",
            "map" to "application/json",
            "wasm" to "application/wasm",
            "png" to "image/png",
            "jpg" to "image/jpeg",
            "jpeg" to "image/jpeg",
            "gif" to "image/gif",
            "webp" to "image/webp",
            "bmp" to "image/bmp",
            "svg" to "image/svg+xml",
            "ico" to "image/x-icon",
            "woff" to "font/woff",
            "woff2" to "font/woff2",
            "ttf" to "font/ttf",
            "otf" to "font/otf",
            "mp4" to "video/mp4",
            "webm" to "video/webm",
            "mp3" to "audio/mpeg",
            "ogg" to "audio/ogg",
            "wav" to "audio/wav"
        )
    }
}

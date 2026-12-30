package me.zhanghai.android.files.viewer.pdf

import me.zhanghai.android.files.viewer.ViewerWood
import android.content.Context
import android.net.Uri
import android.os.Build
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.RequiresApi
import java.io.ByteArrayInputStream
import java.io.File
import me.zhanghai.android.files.viewer.ViewerFonts
import java.io.IOException

/**
 * Answers every request of the page from inside the app. The host name doesn't exist, and nothing
 * is ever loaded from the network.
 */
class PdfWebClient(
    private val context: Context,
    private val onLink: (Uri) -> Unit,
    private val onGone: () -> Unit,
    /** The folder of the assets that the page is made of. */
    private val assets: String = "pdfviewer"
) : WebViewClient() {
    /** Set before the page is loaded. */
    @Volatile
    var document: File? = null

    /** The font the person chose for the page, if any. */
    @Volatile
    var font: File? = null

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest
    ): WebResourceResponse? {
        val url = request.url
        // Data and blob URLs stay inside the page.
        if (url.scheme != "https" && url.scheme != "http") {
            return null
        }
        if (url.scheme != "https" || url.host != HOST) {
            return notFound()
        }
        val name = url.path?.removePrefix("/") ?: return notFound()
        return try {
            if (name == FONT_NAME) {
                val file = font ?: return notFound()
                respond(ViewerFonts.mimeTypeOf(file), file.length(), file.inputStream())
            } else if (name == DOCUMENT_NAME || name == ANY_DOCUMENT_NAME) {
                val file = document ?: return notFound()
                val mimeType =
                    if (name == DOCUMENT_NAME) "application/pdf" else "application/octet-stream"
                respond(mimeType, file.length(), file.inputStream())
            } else if (".." in name) {
                notFound()
            } else {
                respond(mimeTypeOf(name), null, context.assets.open("${this.assets}/$name"))
            }
        } catch (e: IOException) {
            e.printStackTrace()
            notFound()
        }
    }

    private fun respond(
        mimeType: String,
        length: Long?,
        data: java.io.InputStream
    ): WebResourceResponse {
        val headers = mutableMapOf("Cache-Control" to "no-store")
        if (length != null) {
            headers["Content-Length"] = length.toString()
        }
        return WebResourceResponse(mimeType, null, 200, "OK", headers, data)
    }

    private fun notFound(): WebResourceResponse =
        WebResourceResponse(
            "text/plain", null, 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0))
        )

    private fun mimeTypeOf(name: String): String =
        when (name.substringAfterLast('.', "").lowercase()) {
            "html" -> "text/html"
            "js", "mjs" -> "text/javascript"
            "css" -> "text/css"
            "wasm" -> "application/wasm"
            "svg" -> "image/svg+xml"
            "png" -> "image/png"
            "gif" -> "image/gif"
            else -> "application/octet-stream"
        }

    // The newer method calls this one.
    @Suppress("OVERRIDE_DEPRECATION")
    override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
        val uri = Uri.parse(url)
        if (uri.scheme == "https" && uri.host == HOST) {
            // Nothing but the page of the viewer is shown here.
            return uri.path != "/$PAGE_NAME"
        }
        if (uri.scheme == "http" || uri.scheme == "https" || uri.scheme == "mailto") {
            onLink(uri)
        }
        return true
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        onGone()
        return true
    }

    companion object {
        private const val HOST = "appassets.invalid"
        private const val PAGE_NAME = "viewer.html"
        private const val DOCUMENT_NAME = "document.pdf"
        private const val ANY_DOCUMENT_NAME = "document"
        private const val FONT_NAME = "userfont"

        fun pageUrl(page: Int, isNight: Boolean): String =
            "https://$HOST/$PAGE_NAME?page=$page&night=${if (isNight) 1 else 0}" +
                if (ViewerWood.active) "&wood=1" else ""
    }
}

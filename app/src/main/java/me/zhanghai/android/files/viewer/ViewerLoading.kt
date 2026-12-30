package me.zhanghai.android.files.viewer

import android.view.View
import android.webkit.WebView
import androidx.core.view.isVisible
import me.zhanghai.android.files.util.IosMotion

/**
 * What the viewers that show a page of the web view do while it is being opened, so that nothing
 * blank, and in the night mode nothing white, is seen in between.
 */
object ViewerLoading {
    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val TIMEOUT_MILLIS = 3000L

    /**
     * Sets what the web view shows before its page is there: the colour of the night mode, or
     * white otherwise. Left alone while the wooden background is on, which is seen through it.
     */
    fun applyBackground(webView: WebView?, isNight: Boolean, nightColor: Int) {
        if (webView == null || ViewerWood.active) {
            return
        }
        webView.setBackgroundColor(if (isNight) nightColor else WHITE)
    }

    /**
     * Hides the opening screen [status] once [webView] has drawn what it was given, and in any
     * case after a while, as long as [isStillShown] says that the document is there (it is not
     * hidden over an error message).
     */
    fun hideWhenDrawn(webView: WebView?, status: View, isStillShown: () -> Boolean) {
        val hide = {
            if (isStillShown() && status.isVisible) {
                IosMotion.prepareFade(status)
                status.isVisible = false
            }
        }
        if (webView == null) {
            hide()
            return
        }
        try {
            webView.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    hide()
                }
            })
        } catch (e: Exception) {
            hide()
            return
        }
        status.postDelayed({ hide() }, TIMEOUT_MILLIS)
    }
}

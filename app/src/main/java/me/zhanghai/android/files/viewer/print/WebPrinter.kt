package me.zhanghai.android.files.viewer.print

import android.content.Context
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.WebView

/** Prints what a web view shows, laid out for paper by the style rules for printing of the page. */
object WebPrinter {
    /** @param activity printing has to be started from an activity */
    fun print(activity: Context, webView: WebView, jobName: String, isLandscape: Boolean = false) {
        val printManager = activity.getSystemService(Context.PRINT_SERVICE) as PrintManager
        val size = if (isLandscape) {
            PrintAttributes.MediaSize.ISO_A4.asLandscape()
        } else {
            PrintAttributes.MediaSize.ISO_A4
        }
        val attributes = PrintAttributes.Builder()
            .setMediaSize(size)
            .setMinMargins(PrintAttributes.Margins(400, 400, 400, 400))
            .build()
        printManager.print(jobName, webView.createPrintDocumentAdapter(jobName), attributes)
    }
}

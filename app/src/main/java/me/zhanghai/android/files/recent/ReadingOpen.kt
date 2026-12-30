package me.zhanghai.android.files.recent

import android.content.Context
import android.content.Intent
import java8.nio.file.Path
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.file.guessFromPath
import me.zhanghai.android.files.util.createViewIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.viewer.epub.EpubViewerActivity
import me.zhanghai.android.files.viewer.hwp.HwpViewerActivity
import me.zhanghai.android.files.viewer.pdf.PdfViewerActivity

/** The intent that shows a document in the viewer of the app, which goes on where it was left. */
fun createReadingIntent(context: Context, path: Path): Intent {
    val name = path.fileName?.toString() ?: path.toString()
    val mimeType = MimeType.guessFromPath(name)
    return path.fileProviderUri.createViewIntent(mimeType)
        .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        .apply {
            extraPath = path
            when {
                HwpViewerActivity.canShow(name) -> setClass(context, HwpViewerActivity::class.java)
                EpubViewerActivity.canShow(name) -> setClass(context, EpubViewerActivity::class.java)
                name.endsWith(".pdf", true) -> setClass(context, PdfViewerActivity::class.java)
            }
        }
}

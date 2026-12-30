package me.zhanghai.android.files.recent

import android.content.Context
import android.content.Intent
import java.io.File
import java8.nio.file.Paths
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.file.guessFromPath
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.createInstallPackageIntent
import me.zhanghai.android.files.util.createViewIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.files.viewer.firmware.FirmwareActivity
import me.zhanghai.android.files.viewer.hwp.HwpViewerActivity
import me.zhanghai.android.files.viewer.image.ImageViewerActivity
import me.zhanghai.android.files.viewer.epub.EpubViewerActivity
import me.zhanghai.android.files.viewer.json.JsonViewerActivity
import me.zhanghai.android.files.viewer.html.HtmlViewerActivity
import me.zhanghai.android.files.viewer.markdown.MarkdownViewerActivity
import me.zhanghai.android.files.viewer.pdf.PdfViewerActivity
import me.zhanghai.android.files.viewer.sheet.SheetViewerActivity
import me.zhanghai.android.files.viewer.video.VideoPlayerActivity

/**
 * Opens a file of the phone the way the list of files does.
 *
 * @param onArchive called instead for archives, which are looked into from the list of files
 */
fun Context.openFile(file: File, onArchive: () -> Unit) {
    if (!file.isFile) {
        showToast(R.string.recent_gone)
        return
    }
    val path = Paths.get(file.path)
    val name = file.name
    val mimeType = MimeType.guessFromPath(file.path)
    val category = categoryOf(name)
    if (category == RecentCategory.APK && name.endsWith(".apk", true)) {
        startActivitySafe(path.fileProviderUri.createInstallPackageIntent())
        return
    }
    if (category == RecentCategory.ARCHIVE) {
        onArchive()
        return
    }
    val context = this
    val intent = path.fileProviderUri.createViewIntent(mimeType)
        .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        .apply {
            extraPath = path
            when {
                HwpViewerActivity.canShow(name) ->
                    setClass(context, HwpViewerActivity::class.java)
                JsonViewerActivity.canShow(name) ->
                    setClass(context, JsonViewerActivity::class.java)
                EpubViewerActivity.canShow(name) ->
                    setClass(context, EpubViewerActivity::class.java)
                MarkdownViewerActivity.canShow(name) ->
                    setClass(context, MarkdownViewerActivity::class.java)
                HtmlViewerActivity.canShow(name) ->
                    setClass(context, HtmlViewerActivity::class.java)
                SheetViewerActivity.canShow(name) ->
                    setClass(context, SheetViewerActivity::class.java)
                FirmwareActivity.canShow(name) ->
                    setClass(context, FirmwareActivity::class.java)
                Settings.PDF_OPEN_IN_APP.valueCompat && mimeType == MimeType.PDF ->
                    setClass(context, PdfViewerActivity::class.java)
                Settings.IMAGE_OPEN_IN_APP.valueCompat && ImageViewerActivity.canShow(mimeType) -> {
                    ImageViewerActivity.putExtras(this, listOf(path), 0)
                    setClass(context, ImageViewerActivity::class.java)
                }
                Settings.VIDEO_OPEN_IN_APP.valueCompat && mimeType.type == "video" ->
                    setClass(context, VideoPlayerActivity::class.java)
            }
        }
    startActivitySafe(intent)
}

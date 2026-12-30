package me.zhanghai.android.files.viewer.video

import android.content.Context
import java8.nio.file.Path
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.guessFromPath
import me.zhanghai.android.files.file.isVideo
import me.zhanghai.android.files.filelist.getCollationKeyForFileName
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.provider.common.newInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.text.Collator

/** The files in the folder of a video that matter to the player. */
class VideoFolder(val subtitleNames: List<String>, val videoNames: List<String>)

/** Lists the folder of the video. The videos are in the order of their names. */
@Throws(IOException::class)
fun Path.listVideoFolder(): VideoFolder {
    val directory = parent ?: return VideoFolder(emptyList(), emptyList())
    val name = fileName.toString()
    val names = directory.newDirectoryStream().use { stream ->
        stream.map { it.fileName.toString() }
    }
    val collator = Collator.getInstance()
    val videoNames = names
        .filter { it == name || !it.startsWith(".") && MimeType.guessFromPath(it).isVideo }
        .map { it to collator.getCollationKeyForFileName(it) }
        .sortedBy { it.second }
        .map { it.first }
    return VideoFolder(names.filter { VideoSubtitles.isSubtitle(it) }.sorted(), videoNames)
}

/** Copies a subtitle file next to the video into the cache, converted to UTF-8. */
@Throws(IOException::class)
fun Path.prepareSubtitle(context: Context, name: String): File {
    val source = parent!!.resolve(name)
    val output = ByteArrayOutputStream()
    source.newInputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) {
                break
            }
            output.write(buffer, 0, count)
            if (output.size() > VideoSubtitles.MAX_SIZE) {
                throw IOException("Subtitle file is too large: $name")
            }
        }
    }
    val directory = File(context.cacheDir, "subtitles")
    directory.mkdirs()
    // The player tells the format from the extension. The name itself may contain anything.
    val file = File(directory, "subtitle.${VideoSubtitles.extensionOf(name)}")
    file.writeBytes(VideoSubtitles.toUtf8(output.toByteArray()))
    return file
}

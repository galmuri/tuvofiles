/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.result.ActivityResultCaller
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.edit
import java.io.File
import java.io.IOException
import me.zhanghai.android.files.R
import me.zhanghai.android.files.util.showToast

/**
 * Fonts that the person has added (.ttf and .otf files), kept in the app, and which one each
 * viewer uses. Every viewer has its own choice.
 */
object ViewerFonts {
    private const val PREFERENCES = "viewer_fonts"
    private const val MAX_BYTES = 80L * 1024 * 1024

    /** The font that comes with the app, used until the person chooses something else. */
    private const val BUILT_IN_NAME = "RIDIBatang.otf"
    private const val BUILT_IN_DIRECTORY = "builtin_fonts"

    /** What is kept when the person has chosen the font of the system, or of the page. */
    private const val SYSTEM = ""

    /** The font that comes with the app as a file, or null if it couldn't be made. */
    fun builtIn(context: Context): File? {
        // Apart from the added fonts, so that it isn't listed, deleted or backed up with them.
        val directory = File(context.filesDir, BUILT_IN_DIRECTORY)
        val file = File(directory, BUILT_IN_NAME)
        if (file.isFile) {
            return file
        }
        return try {
            directory.mkdirs()
            val temporary = File.createTempFile("font", ".part", directory)
            context.assets.open(BUILT_IN_NAME).use { input ->
                temporary.outputStream().use { input.copyTo(it) }
            }
            file.takeIf { temporary.renameTo(file) || file.isFile }
        } catch (e: IOException) {
            e.printStackTrace()
            null
        }
    }

    /** Whether the person has made a choice for [viewer]. */
    fun isChosen(context: Context, viewer: String): Boolean =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).contains(viewer)

    fun directory(context: Context): File =
        File(context.filesDir, "fonts").apply { mkdirs() }

    fun list(context: Context): List<File> =
        directory(context).listFiles { file -> file.isFile }
            ?.sortedBy { it.name.lowercase() } ?: emptyList()

    /** The font that [viewer] uses, or null for that of the system or the page. */
    fun selected(context: Context, viewer: String): File? {
        val name = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getString(viewer, null) ?: return builtIn(context)
        if (name == SYSTEM) {
            return null
        }
        if (name == BUILT_IN_NAME) {
            return builtIn(context)
        }
        return File(directory(context), name).takeIf { it.isFile } ?: builtIn(context)
    }

    fun select(context: Context, viewer: String, font: File?) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit {
            putString(viewer, font?.name ?: SYSTEM)
        }
    }

    /** A number that changes when the font that [viewer] uses changes; 0 for the normal font. */
    fun version(context: Context, viewer: String): Int {
        val font = selected(context, viewer) ?: return 0
        return ((font.name.hashCode() xor font.length().toInt()) and 0x3fffffff) + 1
    }

    fun typeface(context: Context, viewer: String): Typeface? {
        val font = selected(context, viewer) ?: return null
        return try {
            Typeface.createFromFile(font)
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    fun mimeTypeOf(font: File): String =
        if (font.name.endsWith(".otf", true)) "font/otf" else "font/ttf"

    /** Copies the font in; null when the file is not a font that can be used. */
    fun import(context: Context, uri: Uri): File? {
        val displayName = context.contentResolver.query(
            uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
        )?.use { if (it.moveToFirst()) it.getString(0) else null }
        val base = (displayName ?: "font")
            .replace(Regex("[^\\p{L}\\p{N} ._-]"), "_")
            .removeSuffix(".ttf").removeSuffix(".otf").removeSuffix(".TTF").removeSuffix(".OTF")
            .ifBlank { "font" }
        val temporary = File(directory(context), ".adding")
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                temporary.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MAX_BYTES) {
                            temporary.delete()
                            return null
                        }
                        output.write(buffer, 0, count)
                    }
                }
            } ?: return null
            val extension = kind(temporary) ?: run {
                temporary.delete()
                return null
            }
            val target = File(directory(context), "$base.$extension")
            target.delete()
            return if (temporary.renameTo(target)) target else null
        } catch (e: Exception) {
            e.printStackTrace()
            temporary.delete()
            return null
        }
    }

    /** "ttf" or "otf" from the start of the file; null for anything else (a .ttc as well). */
    private fun kind(file: File): String? {
        val head = ByteArray(4)
        file.inputStream().use { if (it.read(head) < 4) return null }
        return when {
            head.contentEquals(byteArrayOf(0, 1, 0, 0)) -> "ttf"
            String(head, Charsets.ISO_8859_1) == "true" -> "ttf"
            String(head, Charsets.ISO_8859_1) == "OTTO" -> "otf"
            else -> null
        }
    }

    fun delete(context: Context, font: File) {
        font.delete()
        val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        preferences.edit {
            for ((viewer, name) in preferences.all) {
                if (name == font.name) remove(viewer)
            }
        }
    }
}

/**
 * Asks which font a viewer should use, and lets a font file be added. Create it while the
 * activity or fragment is being created, as it has to register for the result of the file picker.
 */
class FontPicker(
    caller: ActivityResultCaller,
    private val contextProvider: () -> Context,
    private val viewer: String,
    /** What the choice of not using a font of the app is called. */
    private val systemName: Int = R.string.viewer_font_default,
    private val onChanged: () -> Unit
) {
    private val pickFile = caller.registerForActivityResult(
        me.zhanghai.android.files.filelist.FileListActivity.OpenFileUriContract()
    ) { uri ->
        if (uri == null) {
            return@registerForActivityResult
        }
        val context = contextProvider()
        val font = ViewerFonts.import(context, uri)
        if (font == null) {
            context.showToast(R.string.viewer_font_invalid)
        } else {
            ViewerFonts.select(context, viewer, font)
            onChanged()
        }
    }

    fun show() {
        val context = contextProvider()
        val fonts = ViewerFonts.list(context)
        val current = ViewerFonts.selected(context, viewer)
        val builtIn = ViewerFonts.builtIn(context)
        // The font of the system, the one of the app, and those that have been added.
        val choices = listOfNotNull(builtIn) + fonts
        val names = arrayOf(context.getString(systemName)) +
            choices.map { it.nameWithoutExtension }.toTypedArray() +
            context.getString(R.string.viewer_font_add)
        val checked = if (current == null) 0 else choices.indexOf(current) + 1
        val builder = ViewerDialogBuilder(context)
            .setTitle(R.string.viewer_font_title)
            .setSingleChoiceItems(names, checked) { dialog, which ->
                dialog.dismiss()
                when {
                    which == 0 -> {
                        ViewerFonts.select(context, viewer, null)
                        onChanged()
                    }
                    which == names.size - 1 -> pickFile.launch(arrayOf("*/*"))
                    else -> {
                        ViewerFonts.select(context, viewer, choices[which - 1])
                        onChanged()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
        if (fonts.isNotEmpty()) {
            builder.setNeutralButton(R.string.viewer_font_delete) { _, _ -> showDelete() }
        }
        builder.show()
    }

    private fun showDelete() {
        val context = contextProvider()
        val fonts = ViewerFonts.list(context)
        if (fonts.isEmpty()) {
            return
        }
        ViewerDialogBuilder(context)
            .setTitle(R.string.viewer_font_delete)
            .setItems(fonts.map { it.nameWithoutExtension }.toTypedArray()) { _, which ->
                val usedHere = ViewerFonts.selected(context, viewer) == fonts[which]
                ViewerFonts.delete(context, fonts[which])
                if (usedHere) {
                    onChanged()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}

package me.zhanghai.android.files.backup

import android.content.Context
import android.content.SharedPreferences
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.defaultSharedPreferences
import me.zhanghai.android.files.compat.PreferenceManagerCompat
import me.zhanghai.android.files.theme.background.BackgroundImage
import me.zhanghai.android.files.viewer.ViewerFonts
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Settings, bookmarks, storages (including server passwords), view options of folders, options of
 * the viewers and the added fonts, and the
 * background picture in one file. The file is a ZIP, encrypted with AES-256 if a password is
 * given.
 *
 * Layout: magic, format version, encryption flag, then either the ZIP, or salt, IV and the
 * encrypted ZIP.
 */
object SettingsBackup {
    private val MAGIC = "MFBK".toByteArray(Charsets.US_ASCII)
    private const val FORMAT_VERSION: Byte = 1
    private const val FLAG_PLAIN: Byte = 0
    private const val FLAG_ENCRYPTED: Byte = 1
    private val HEADER_SIZE = MAGIC.size + 2
    private const val SALT_SIZE = 16
    private const val IV_SIZE = 12
    private const val TAG_BITS = 128
    private const val KEY_BITS = 256
    private const val ITERATIONS = 200_000

    private const val SETTINGS_NAME = "settings.json"
    private const val BACKGROUND_NAME = "background_image"
    // Backups made before the application ID was changed can still be restored.
    private const val OLD_APPLICATION_ID = "me.zhanghai.android.files.personal"
    private const val KEY_APP = "app"
    private const val KEY_TIME = "time"
    private const val KEY_PREFERENCES = "preferences"
    private const val KEY_PATH_PREFERENCES = "pathPreferences"
    private const val KEY_OTHER_PREFERENCES = "otherPreferences"
    private const val FONT_PREFIX = "fonts/"
    // Added fonts are only kept in the backup up to this much, so that it stays small.
    private const val MAX_FONT_BYTES = 20L * 1024 * 1024

    /**
     * Options of the viewers, the notepad, the developer tools and the picture editor, and the
     * viewer fonts that were chosen. The open tabs are not kept; where documents were left off is, with the list of what was read.
     */
    /**
     * The storages (with their passwords) are kept encrypted with a key of this device; the
     * backup has them as plain text, and the backup file itself is what is encrypted with the
     * password the person chose.
     */
    private fun readableForBackup(context: Context, all: Map<String, *>): Map<String, Any?> {
        val key = context.getString(R.string.pref_key_storages)
        val copy = LinkedHashMap<String, Any?>(all)
        (copy[key] as? String)?.let {
            copy[key] = me.zhanghai.android.files.util.SecretBox.decrypt(it)
        }
        return copy
    }

    private val OTHER_PREFERENCES_NAMES = listOf(
        "epub_viewer", "hwp_viewer", "hwp_stamp_widths", "html_viewer", "json_viewer", "markdown_viewer",
        "pdf_viewer", "pdf_bookmarks", "sheet_viewer", "text_editor", "dev_tools", "image_edit", "content_search",
        "broken_images", "recent_files", "viewer_fonts", "file_search",
        // Where each document was left off and the list of what was read.
        "reading_history", "pdf_positions", "pdf_viewstate", "pdf_progress", "text_reading", "html_reading"
    )
    private const val KEY_TYPE = "type"
    private const val KEY_VALUE = "value"

    class Contents(
        val time: Long,
        val preferences: Map<String, Any>,
        val pathPreferences: Map<String, Any>,
        val backgroundImage: ByteArray?,
        /** Null for a backup made before these were kept; they are left as they are then. */
        val otherPreferences: Map<String, Map<String, Any>>? = null,
        val fonts: Map<String, ByteArray> = emptyMap()
    )

    class WrongPasswordException : IOException()

    private fun getPathPreferences(context: Context): SharedPreferences =
        context.getSharedPreferences(
            "${PreferenceManagerCompat.getDefaultSharedPreferencesName(context)}_path",
            PreferenceManagerCompat.defaultSharedPreferencesMode
        )

    /** Must not be called on the main thread. */
    @Throws(IOException::class)
    fun create(context: Context, password: String): ByteArray {
        val json = try {
            JSONObject()
                .put(KEY_APP, context.packageName)
                .put(KEY_TIME, System.currentTimeMillis())
                .put(KEY_PREFERENCES, toJson(readableForBackup(context, defaultSharedPreferences.all)))
                .put(KEY_PATH_PREFERENCES, toJson(getPathPreferences(context).all))
                .put(
                    KEY_OTHER_PREFERENCES,
                    JSONObject().apply {
                        for (name in OTHER_PREFERENCES_NAMES) {
                            put(
                                name,
                                toJson(context.getSharedPreferences(name, Context.MODE_PRIVATE).all)
                            )
                        }
                    }
                )
        } catch (e: JSONException) {
            throw IOException(e)
        }
        val zipBytes = ByteArrayOutputStream()
        ZipOutputStream(zipBytes).use { zip ->
            zip.putNextEntry(ZipEntry(SETTINGS_NAME))
            zip.write(json.toString().toByteArray())
            zip.closeEntry()
            val backgroundFile = BackgroundImage.getFile(context)
            if (backgroundFile.isFile) {
                zip.putNextEntry(ZipEntry(BACKGROUND_NAME))
                backgroundFile.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
            val fonts = ViewerFonts.list(context)
            if (fonts.sumOf { it.length() } <= MAX_FONT_BYTES) {
                for (font in fonts) {
                    zip.putNextEntry(ZipEntry(FONT_PREFIX + font.name))
                    font.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }
        val output = ByteArrayOutputStream()
        output.write(MAGIC)
        output.write(FORMAT_VERSION.toInt())
        if (password.isEmpty()) {
            output.write(FLAG_PLAIN.toInt())
            output.write(zipBytes.toByteArray())
        } else {
            output.write(FLAG_ENCRYPTED.toInt())
            val random = SecureRandom()
            val salt = ByteArray(SALT_SIZE).also { random.nextBytes(it) }
            val iv = ByteArray(IV_SIZE).also { random.nextBytes(it) }
            output.write(salt)
            output.write(iv)
            try {
                output.write(
                    createCipher(Cipher.ENCRYPT_MODE, password, salt, iv)
                        .doFinal(zipBytes.toByteArray())
                )
            } catch (e: GeneralSecurityException) {
                throw IOException(e)
            }
        }
        return output.toByteArray()
    }

    @Throws(GeneralSecurityException::class)
    private fun createCipher(mode: Int, password: String, salt: ByteArray, iv: ByteArray): Cipher {
        val spec = PBEKeySpec(password.toCharArray(), salt, ITERATIONS, KEY_BITS)
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).encoded
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
        }
    }

    private fun isBackup(bytes: ByteArray): Boolean =
        bytes.size > HEADER_SIZE && bytes.copyOf(MAGIC.size).contentEquals(MAGIC)
            && bytes[MAGIC.size] == FORMAT_VERSION

    @Throws(IOException::class)
    fun isEncrypted(bytes: ByteArray): Boolean {
        if (!isBackup(bytes)) {
            throw IOException("Not a settings backup")
        }
        return bytes[MAGIC.size + 1] == FLAG_ENCRYPTED
    }

    /** Reads and checks the whole backup without changing anything. */
    @Throws(IOException::class)
    fun read(context: Context, bytes: ByteArray, password: String): Contents {
        val zipBytes = if (isEncrypted(bytes)) {
            val ivStart = HEADER_SIZE + SALT_SIZE
            val dataStart = ivStart + IV_SIZE
            if (bytes.size <= dataStart) {
                throw IOException("The backup is incomplete")
            }
            try {
                createCipher(
                    Cipher.DECRYPT_MODE, password, bytes.copyOfRange(HEADER_SIZE, ivStart),
                    bytes.copyOfRange(ivStart, dataStart)
                ).doFinal(bytes, dataStart, bytes.size - dataStart)
            } catch (e: AEADBadTagException) {
                throw WrongPasswordException()
            } catch (e: GeneralSecurityException) {
                throw IOException(e)
            }
        } else {
            bytes.copyOfRange(HEADER_SIZE, bytes.size)
        }
        var settings: String? = null
        var backgroundImage: ByteArray? = null
        val fonts = mutableMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                when (entry.name) {
                    SETTINGS_NAME -> settings = zip.readBytes().toString(Charsets.UTF_8)
                    BACKGROUND_NAME -> backgroundImage = zip.readBytes()
                    else -> if (entry.name.startsWith(FONT_PREFIX)) {
                        val name = entry.name.removePrefix(FONT_PREFIX)
                        // Only plain file names, never a path.
                        if (name.isNotEmpty() && '/' !in name && '\\' !in name && name != "..") {
                            fonts[name] = zip.readBytes()
                        }
                    }
                }
            }
        }
        try {
            val json = JSONObject(settings ?: throw IOException("The backup has no settings"))
            val app = json.getString(KEY_APP)
            if (app != context.packageName && app != OLD_APPLICATION_ID) {
                throw IOException("The backup is from another app")
            }
            return Contents(
                json.getLong(KEY_TIME), fromJson(json.getJSONObject(KEY_PREFERENCES)),
                fromJson(json.getJSONObject(KEY_PATH_PREFERENCES)), backgroundImage,
                json.optJSONObject(KEY_OTHER_PREFERENCES)?.let { other ->
                    // A backup made before these were kept does not have them; they stay as they are.
                    OTHER_PREFERENCES_NAMES.filter { other.has(it) }.associateWith {
                        other.optJSONObject(it)?.let { values -> fromJson(values) } ?: emptyMap()
                    }
                },
                fonts
            )
        } catch (e: JSONException) {
            throw IOException(e)
        }
    }

    /** Replaces the current settings. Must be called on the main thread. */
    @Throws(IOException::class)
    fun apply(context: Context, contents: Contents) {
        val backgroundVersion = BackgroundImage.replace(context, contents.backgroundImage)
        val backgroundKey = context.getString(R.string.pref_key_background_image_version)
        replace(getPathPreferences(context), contents.pathPreferences)
        contents.otherPreferences?.let { other ->
            for ((name, values) in other) {
                replace(context.getSharedPreferences(name, Context.MODE_PRIVATE), values)
            }
            // The fonts in the backup take the place of the added ones; none are lost when the
            // backup was made without them.
            if (contents.fonts.isNotEmpty()) {
                val directory = ViewerFonts.directory(context)
                directory.listFiles()?.forEach { it.delete() }
                for ((name, bytes) in contents.fonts) {
                    java.io.File(directory, name).writeBytes(bytes)
                }
            }
        }
        replace(
            defaultSharedPreferences,
            contents.preferences + (backgroundKey to backgroundVersion)
        )
    }

    // Keys are changed one by one so that every change listener is told which setting changed.
    private fun replace(preferences: SharedPreferences, values: Map<String, Any>) {
        val editor = preferences.edit()
        (preferences.all.keys - values.keys).forEach { editor.remove(it) }
        for ((key, value) in values) {
            @Suppress("UNCHECKED_CAST")
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is String -> editor.putString(key, value)
                is Set<*> -> editor.putStringSet(key, value as Set<String>)
            }
        }
        if (!editor.commit()) {
            throw IOException("Cannot save the settings")
        }
    }

    @Throws(JSONException::class)
    private fun toJson(values: Map<String, *>): JSONObject {
        val json = JSONObject()
        for ((key, value) in values) {
            val type = when (value) {
                is Boolean -> "boolean"
                is Int -> "int"
                is Long -> "long"
                is Float -> "float"
                is String -> "string"
                is Set<*> -> "set"
                else -> continue
            }
            val jsonValue: Any = if (value is Set<*>) JSONArray(value.toList()) else value!!
            json.put(key, JSONObject().put(KEY_TYPE, type).put(KEY_VALUE, jsonValue))
        }
        return json
    }

    @Throws(JSONException::class)
    private fun fromJson(json: JSONObject): Map<String, Any> {
        val values = mutableMapOf<String, Any>()
        for (key in json.keys()) {
            val item = json.getJSONObject(key)
            values[key] = when (item.getString(KEY_TYPE)) {
                "boolean" -> item.getBoolean(KEY_VALUE)
                "int" -> item.getInt(KEY_VALUE)
                "long" -> item.getLong(KEY_VALUE)
                "float" -> item.getDouble(KEY_VALUE).toFloat()
                "string" -> item.getString(KEY_VALUE)
                "set" -> {
                    val array = item.getJSONArray(KEY_VALUE)
                    (0 until array.length()).map { array.getString(it) }.toSet()
                }
                else -> throw JSONException("Unknown type of $key")
            }
        }
        return values
    }
}

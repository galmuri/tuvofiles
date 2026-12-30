package me.zhanghai.android.files.provider.dropbox

import java8.nio.file.AccessDeniedException
import java8.nio.file.DirectoryNotEmptyException
import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.FileSystemException
import java8.nio.file.NoSuchFileException
import java8.nio.file.Path
import me.zhanghai.android.files.app.okHttpClient
import me.zhanghai.android.files.provider.common.LocalWatchService
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.storage.DropboxStorage
import me.zhanghai.android.files.util.valueCompat
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.time.Instant
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.TimeUnit

/** Calls the Dropbox HTTP API. */
internal object DropboxClient {
    private const val API_URL = "https://api.dropboxapi.com"
    private const val CONTENT_URL = "https://content.dropboxapi.com"

    private val JSON_TYPE = "application/json".toMediaType()
    private val DATA_TYPE = "application/octet-stream".toMediaType()

    // Also the largest part of a file that is held in memory.
    private const val UPLOAD_CHUNK_SIZE = 8 * 1024 * 1024

    private const val MAX_BUSY_RETRIES = 6

    // Sending a piece of a file over a slow network takes longer than usual.
    private val httpClient by lazy {
        okHttpClient.newBuilder()
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(90, TimeUnit.SECONDS)
            .build()
    }

    class Metadata(
        val name: String,
        val isDirectory: Boolean,
        val size: Long,
        val modifiedTime: Instant?
    )

    class Account(val authority: Authority, val refreshToken: String, val email: String)

    private class AccessToken(val value: String, val expiresAtMillis: Long)

    private val accessTokens = mutableMapOf<String, AccessToken>()

    // Filled when a folder is listed, so that reading each file's attributes needs no request.
    private val listedMetadata =
        Collections.synchronizedMap(WeakHashMap<DropboxPath, Metadata>())

    /** Trades the code that the user has copied for a token that lasts. */
    @Throws(IOException::class)
    fun authorize(appKey: String, code: String, verifier: String): Account {
        val json = requestToken(
            FormBody.Builder()
                .add("grant_type", "authorization_code")
                .add("code", code)
                .add("code_verifier", verifier)
                .add("client_id", appKey)
                .build()
        )
        try {
            val accessToken = json.getString("access_token")
            val refreshToken = json.getString("refresh_token")
            val uid = json.getString("uid")
            val account = readJson(
                apiRequest("/2/users/get_current_account", "null", accessToken), uid
            )
            return Account(Authority("u$uid"), refreshToken, account.optString("email"))
        } catch (e: JSONException) {
            throw IOException(e)
        }
    }

    @Throws(IOException::class)
    fun listFolder(directory: DropboxPath): List<DropboxPath> {
        val file = directory.toString()
        var url = "/2/files/list_folder"
        var argument = JSONObject().put("path", DropboxProtocol.apiPath(file))
        val paths = mutableListOf<DropboxPath>()
        try {
            while (true) {
                val json = call(directory.authority, file) {
                    apiRequest(url, argument.toString(), it)
                }.use { readJson(it, file) }
                val entries = json.getJSONArray("entries")
                for (index in 0 until entries.length()) {
                    val metadata = entries.getJSONObject(index).toMetadata() ?: continue
                    val path = directory.resolve(metadata.name)
                    listedMetadata[path] = metadata
                    paths += path
                }
                if (!json.getBoolean("has_more")) {
                    return paths
                }
                url = "/2/files/list_folder/continue"
                argument = JSONObject().put("cursor", json.getString("cursor"))
            }
        } catch (e: JSONException) {
            throw IOException(e)
        }
    }

    @Throws(IOException::class)
    fun getMetadata(path: DropboxPath): Metadata {
        val apiPath = DropboxProtocol.apiPath(path.toString())
        // The API has nothing to say about the root folder.
        if (apiPath.isEmpty()) {
            return Metadata("", true, 0, null)
        }
        listedMetadata.remove(path)?.let { return it }
        return requestMetadata(path)
    }

    /** Asks the server, for decisions about changing files. Returns `null` if nothing is there. */
    @Throws(IOException::class)
    fun findMetadata(path: DropboxPath): Metadata? {
        if (DropboxProtocol.apiPath(path.toString()).isEmpty()) {
            return Metadata("", true, 0, null)
        }
        return try {
            requestMetadata(path)
        } catch (e: NoSuchFileException) {
            null
        }
    }

    private fun requestMetadata(path: DropboxPath): Metadata {
        val apiPath = DropboxProtocol.apiPath(path.toString())
        val file = path.toString()
        val argument = JSONObject().put("path", apiPath).toString()
        val json = call(path.authority, file) {
            apiRequest("/2/files/get_metadata", argument, it)
        }.use { readJson(it, file) }
        return try {
            json.toMetadata() ?: throw NoSuchFileException(file)
        } catch (e: JSONException) {
            throw IOException(e)
        }
    }

    /** Opens a file from [position], for [length] bytes or, if it is `null`, to the end. */
    @Throws(IOException::class)
    fun download(path: DropboxPath, position: Long = 0, length: Int? = null): InputStream {
        val argument = DropboxProtocol.headerSafeJson(
            JSONObject().put("path", DropboxProtocol.apiPath(path.toString())).toString()
        )
        val isRange = position > 0 || length != null
        val response = call(path.authority, path.toString(), allowRangeError = isRange) {
            Request.Builder()
                .url("$CONTENT_URL/2/files/download")
                .header("Authorization", "Bearer $it")
                .header("Dropbox-API-Arg", argument)
                .apply {
                    if (isRange) {
                        val end = if (length != null) (position + length - 1).toString() else ""
                        header("Range", "bytes=$position-$end")
                    }
                }
                .post(ByteArray(0).toRequestBody(null))
                .build()
        }
        if (response.code == 416) {
            // Reading at or past the end of the file.
            response.close()
            return ByteArrayInputStream(ByteArray(0))
        }
        val inputStream = response.body!!.byteStream()
        if (position > 0 && response.code != 206) {
            // The whole file has come, so skip to where reading should start.
            var remaining = position
            val buffer = ByteArray(64 * 1024)
            while (remaining > 0) {
                val read = inputStream.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                if (read == -1) {
                    break
                }
                remaining -= read
            }
        }
        return inputStream
    }

    @Throws(IOException::class)
    fun createFolder(directory: DropboxPath) {
        val argument = JSONObject()
            .put("path", DropboxProtocol.apiPath(directory.toString()))
            .put("autorename", false)
        change(directory, "/2/files/create_folder_v2", argument)
        LocalWatchService.onEntryCreated(directory as Path)
    }

    /** Deletes a file or an empty folder. Dropbox itself would delete a folder with its files. */
    @Throws(IOException::class)
    fun delete(path: DropboxPath) {
        val metadata = findMetadata(path) ?: throw NoSuchFileException(path.toString())
        if (metadata.isDirectory && !isEmptyFolder(path)) {
            throw DirectoryNotEmptyException(path.toString())
        }
        val argument = JSONObject().put("path", DropboxProtocol.apiPath(path.toString()))
        change(path, "/2/files/delete_v2", argument)
        forget(path)
        LocalWatchService.onEntryDeleted(path as Path)
    }

    private fun isEmptyFolder(directory: DropboxPath): Boolean {
        val file = directory.toString()
        val argument = JSONObject()
            .put("path", DropboxProtocol.apiPath(file))
            .toString()
        val json = call(directory.authority, file) {
            apiRequest("/2/files/list_folder", argument, it)
        }.use { readJson(it, file) }
        return try {
            json.getJSONArray("entries").length() == 0 && !json.getBoolean("has_more")
        } catch (e: JSONException) {
            throw IOException(e)
        }
    }

    /** Moves or renames a file, or a folder with everything in it. */
    @Throws(IOException::class)
    fun move(source: DropboxPath, target: DropboxPath) {
        relocate(source, target, "/2/files/move_v2")
        forget(source)
        forget(target)
        LocalWatchService.onEntryDeleted(source as Path)
        LocalWatchService.onEntryCreated(target as Path)
    }

    /** Copies a file on the server. */
    @Throws(IOException::class)
    fun copy(source: DropboxPath, target: DropboxPath) {
        relocate(source, target, "/2/files/copy_v2")
        forget(target)
        LocalWatchService.onEntryCreated(target as Path)
    }

    private fun relocate(source: DropboxPath, target: DropboxPath, url: String) {
        val argument = JSONObject()
            .put("from_path", DropboxProtocol.apiPath(source.toString()))
            .put("to_path", DropboxProtocol.apiPath(target.toString()))
            .put("autorename", false)
        change(source, url, argument)
    }

    private fun change(path: DropboxPath, url: String, argument: JSONObject) {
        val body = argument.toString()
        call(path.authority, path.toString()) { apiRequest(url, body, it) }.close()
    }

    /**
     * Opens a file to write all of it. With [isCreateNew], an existing file is not replaced.
     */
    fun upload(
        path: DropboxPath,
        isCreateNew: Boolean,
        modifiedTime: Instant?
    ): ChunkedOutputStream =
        ChunkedOutputStream(Upload(path, isCreateNew, modifiedTime), UPLOAD_CHUNK_SIZE)

    private class Upload(
        private val path: DropboxPath,
        private val isCreateNew: Boolean,
        private val modifiedTime: Instant?
    ) : ChunkedOutputStream.Uploader {
        private fun commit(): JSONObject =
            JSONObject()
                .put("path", DropboxProtocol.apiPath(path.toString()))
                .put("mode", if (isCreateNew) "add" else "overwrite")
                .put("autorename", false)
                .put("strict_conflict", isCreateNew)
                .apply {
                    if (modifiedTime != null) {
                        put(
                            "client_modified",
                            modifiedTime.truncatedTo(ChronoUnit.SECONDS).toString()
                        )
                    }
                }

        private fun cursor(session: String, offset: Long): JSONObject =
            JSONObject().put("session_id", session).put("offset", offset)

        override fun upload(data: ByteArray, length: Int) {
            send("upload", commit(), data, length).close()
            onCommitted()
        }

        override fun start(data: ByteArray, length: Int): String {
            val json = send("upload_session/start", JSONObject(), data, length)
                .use { readJson(it, path.toString()) }
            return try {
                json.getString("session_id")
            } catch (e: JSONException) {
                throw IOException(e)
            }
        }

        override fun append(session: String, offset: Long, data: ByteArray, length: Int) {
            val argument = JSONObject().put("cursor", cursor(session, offset))
            send("upload_session/append_v2", argument, data, length).close()
        }

        override fun finish(session: String, offset: Long, data: ByteArray, length: Int) {
            val argument = JSONObject()
                .put("cursor", cursor(session, offset))
                .put("commit", commit())
            send("upload_session/finish", argument, data, length).close()
            onCommitted()
        }

        private fun send(
            endpoint: String,
            argument: JSONObject,
            data: ByteArray,
            length: Int
        ): Response {
            val header = DropboxProtocol.headerSafeJson(argument.toString())
            return call(path.authority, path.toString()) {
                Request.Builder()
                    .url("$CONTENT_URL/2/files/$endpoint")
                    .header("Authorization", "Bearer $it")
                    .header("Dropbox-API-Arg", header)
                    .post(data.toRequestBody(DATA_TYPE, 0, length))
                    .build()
            }
        }

        private fun onCommitted() {
            forget(path)
            LocalWatchService.onEntryCreated(path as Path)
            LocalWatchService.onEntryModified(path as Path)
        }
    }

    /** Drops what is remembered of a path and everything below it. */
    private fun forget(path: DropboxPath) {
        synchronized(listedMetadata) {
            listedMetadata.keys.removeAll { it.startsWith(path) }
        }
    }

    private fun apiRequest(url: String, argument: String, accessToken: String): Request =
        Request.Builder()
            .url("$API_URL$url")
            .header("Authorization", "Bearer $accessToken")
            .post(argument.toByteArray().toRequestBody(JSON_TYPE))
            .build()

    @Throws(IOException::class)
    private fun readJson(request: Request, file: String): JSONObject =
        execute(request, file, false).use { readJson(it, file) }

    @Throws(IOException::class)
    private fun readJson(response: Response, file: String): JSONObject =
        try {
            JSONObject(response.body!!.string())
        } catch (e: JSONException) {
            throw FileSystemException(file, null, "Unexpected answer from Dropbox")
        }

    /** Sends a request as an account, and gets a new token once if the old one is refused. */
    @Throws(IOException::class)
    private fun call(
        authority: Authority,
        file: String,
        allowRangeError: Boolean = false,
        createRequest: (String) -> Request
    ): Response {
        val storage = Settings.STORAGES.valueCompat
            .filterIsInstance<DropboxStorage>()
            .firstOrNull { it.authority == authority }
            ?: throw AccessDeniedException(file, null, "This Dropbox account isn't added")
        var isTokenRenewed = false
        var renewToken = false
        var busyRetries = 0
        while (true) {
            val response = httpClient
                .newCall(createRequest(getAccessToken(storage, renewToken)))
                .execute()
            renewToken = false
            if (response.code == 401 && !isTokenRenewed) {
                response.close()
                isTokenRenewed = true
                renewToken = true
                continue
            }
            // Many changes in a row make Dropbox ask to wait.
            if ((response.code == 429 || response.code == 503) &&
                busyRetries < MAX_BUSY_RETRIES) {
                val seconds = response.header("Retry-After")?.toLongOrNull() ?: 2L
                response.close()
                ++busyRetries
                try {
                    Thread.sleep(seconds.coerceIn(1, 30) * 1000)
                } catch (e: InterruptedException) {
                    throw InterruptedIOException()
                }
                continue
            }
            return check(response, file, allowRangeError)
        }
    }

    @Throws(IOException::class)
    private fun execute(request: Request, file: String, allowRangeError: Boolean): Response =
        check(okHttpClient.newCall(request).execute(), file, allowRangeError)

    @Throws(IOException::class)
    private fun check(response: Response, file: String, allowRangeError: Boolean): Response {
        if (response.isSuccessful || (allowRangeError && response.code == 416)) {
            return response
        }
        val code = response.code
        val body = response.use { it.body!!.string() }
        val summary = try {
            JSONObject(body).optString("error_summary")
        } catch (e: JSONException) {
            ""
        }.ifEmpty { body.take(200) }
        throw when {
            code == 401 || code == 403 -> AccessDeniedException(file, null, summary)
            code == 409 && (summary.contains("not_found") || summary.contains("not_folder")) ->
                NoSuchFileException(file)
            code == 409 && summary.contains("conflict") -> FileAlreadyExistsException(file)
            code == 409 && summary.contains("insufficient_space") ->
                FileSystemException(file, null, "Not enough space in Dropbox")
            code == 429 -> FileSystemException(file, null, "Too many requests to Dropbox")
            else -> FileSystemException(file, null, "Dropbox error $code: $summary")
        }
    }

    @Throws(IOException::class)
    private fun getAccessToken(storage: DropboxStorage, forceNew: Boolean): String {
        synchronized(accessTokens) {
            val token = accessTokens[storage.refreshToken]
            if (!forceNew && token != null && System.currentTimeMillis() < token.expiresAtMillis) {
                return token.value
            }
            val json = requestToken(
                FormBody.Builder()
                    .add("grant_type", "refresh_token")
                    .add("refresh_token", storage.refreshToken)
                    .add("client_id", storage.appKey)
                    .build()
            )
            val value = try {
                json.getString("access_token")
            } catch (e: JSONException) {
                throw IOException(e)
            }
            val lifetimeSeconds = json.optLong("expires_in", 3600)
            accessTokens[storage.refreshToken] =
                AccessToken(value, System.currentTimeMillis() + (lifetimeSeconds - 60) * 1000)
            return value
        }
    }

    @Throws(IOException::class)
    private fun requestToken(form: FormBody): JSONObject =
        readJson(Request.Builder().url("$API_URL/oauth2/token").post(form).build(), "Dropbox")

    @Throws(JSONException::class)
    private fun JSONObject.toMetadata(): Metadata? {
        val isDirectory = when (getString(".tag")) {
            "folder" -> true
            "file" -> false
            else -> return null
        }
        val modifiedTime = optString("client_modified").takeIf { it.isNotEmpty() }?.let {
            try {
                Instant.parse(it)
            } catch (e: DateTimeParseException) {
                null
            }
        }
        return Metadata(getString("name"), isDirectory, optLong("size"), modifiedTime)
    }
}

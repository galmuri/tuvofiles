package me.zhanghai.android.files.provider.gdrive

import java8.nio.file.AccessDeniedException
import java8.nio.file.DirectoryNotEmptyException
import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.FileSystemException
import java8.nio.file.NoSuchFileException
import java8.nio.file.Path
import me.zhanghai.android.files.app.okHttpClient
import me.zhanghai.android.files.provider.common.LocalWatchService
import me.zhanghai.android.files.provider.dropbox.ChunkedOutputStream
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.storage.GoogleDriveStorage
import me.zhanghai.android.files.util.valueCompat
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.time.Instant
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit

/**
 * Calls the Google Drive HTTP API. Drive knows files by their IDs, so a path is followed folder by
 * folder, and what each folder holds is remembered for a while.
 */
internal object GoogleDriveClient {
    private const val API_URL = "https://www.googleapis.com/drive/v3"
    private const val UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3/files"
    private const val TOKEN_URL = "https://oauth2.googleapis.com/token"
    private const val FIELDS = "id,name,mimeType,size,modifiedTime"
    private const val ROOT_ID = "root"

    private val JSON_TYPE = "application/json; charset=UTF-8".toMediaType()
    private val DATA_TYPE = "application/octet-stream".toMediaType()

    // Also the largest part of a file that is held in memory. Must be a multiple of 256 KB.
    private const val UPLOAD_CHUNK_SIZE = 8 * 1024 * 1024

    private const val MAX_BUSY_RETRIES = 6
    private const val LISTING_LIFETIME_MILLIS = 60_000L

    // Sending a piece of a file over a slow network takes longer than usual.
    private val httpClient by lazy {
        okHttpClient.newBuilder()
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(90, TimeUnit.SECONDS)
            // 308 means "send the next piece" here.
            .followRedirects(false)
            .build()
    }

    class Metadata(
        val name: String,
        val isDirectory: Boolean,
        val size: Long,
        val modifiedTime: Instant?,
        val id: String = ROOT_ID,
        val mimeType: String = GoogleDriveProtocol.FOLDER_TYPE
    )

    class Account(val authority: Authority, val refreshToken: String, val email: String)

    private class AccessToken(val value: String, val expiresAtMillis: Long)

    private class Listing(val children: LinkedHashMap<String, Metadata>, val timeMillis: Long)

    private val accessTokens = mutableMapOf<String, AccessToken>()

    // By account and folder ID.
    private val listings = mutableMapOf<Pair<String, String>, Listing>()

    // The name each file was last shown with, so that numbered names don't move around.
    private val shownNames = mutableMapOf<Pair<String, String>, String>()

    /** Trades the code that the browser brought back for a token that lasts. */
    @Throws(IOException::class)
    fun authorize(
        clientId: String,
        clientSecret: String,
        code: String,
        verifier: String,
        redirectUri: String
    ): Account {
        val json = requestToken(
            FormBody.Builder()
                .add("grant_type", "authorization_code")
                .add("code", code)
                .add("code_verifier", verifier)
                .add("client_id", clientId)
                .add("client_secret", clientSecret)
                .add("redirect_uri", redirectUri)
                .build()
        )
        try {
            val accessToken = json.getString("access_token")
            val refreshToken = json.getString("refresh_token")
            val request = Request.Builder()
                .url("$API_URL/about?fields=user(emailAddress,permissionId)")
                .header("Authorization", "Bearer $accessToken")
                .build()
            val user = readJson(check(httpClient.newCall(request).execute(), "Google Drive"))
                .getJSONObject("user")
            return Account(
                Authority("g${user.getString("permissionId")}"), refreshToken,
                user.optString("emailAddress")
            )
        } catch (e: JSONException) {
            throw IOException(e)
        }
    }

    @Throws(IOException::class)
    fun listFolder(directory: GoogleDrivePath): List<GoogleDrivePath> {
        val metadata = getMetadata(directory)
        if (!metadata.isDirectory) {
            throw FileSystemException(directory.toString(), null, "Not a directory")
        }
        val listing = fetchListing(directory.authority, metadata.id, directory.toString())
        return synchronized(listings) { listing.children.keys.toList() }
            .map { directory.resolve(it) }
    }

    @Throws(IOException::class)
    fun getMetadata(path: GoogleDrivePath): Metadata =
        lookUp(path) ?: throw NoSuchFileException(path.toString())

    /** For decisions about changing files. Returns `null` if nothing is there. */
    @Throws(IOException::class)
    fun findMetadata(path: GoogleDrivePath): Metadata? = lookUp(path)

    private fun getNames(path: GoogleDrivePath): List<String> =
        path.toString().split('/').filter { it.isNotEmpty() }

    private fun lookUp(path: GoogleDrivePath): Metadata? {
        var metadata = Metadata("", true, 0, null)
        for (name in getNames(path)) {
            if (!metadata.isDirectory) {
                return null
            }
            val key = path.authority.host to metadata.id
            val cached = synchronized(listings) { listings[key] }
            val isFresh = cached != null &&
                System.currentTimeMillis() - cached.timeMillis < LISTING_LIFETIME_MILLIS
            // A name that isn't remembered may have appeared since, so the server is asked.
            metadata = (if (isFresh) synchronized(listings) { cached!!.children[name] } else null)
                ?: fetchListing(path.authority, metadata.id, path.toString()).children[name]
                ?: return null
        }
        return metadata
    }

    private fun fetchListing(authority: Authority, folderId: String, file: String): Listing {
        val entries = mutableListOf<JSONObject>()
        var pageToken: String? = null
        try {
            do {
                val url = "$API_URL/files".toHttpUrl().newBuilder()
                    .addQueryParameter("q", "'$folderId' in parents and trashed = false")
                    .addQueryParameter("fields", "nextPageToken,files($FIELDS)")
                    .addQueryParameter("orderBy", "createdTime")
                    .addQueryParameter("pageSize", "1000")
                    .apply { if (pageToken != null) addQueryParameter("pageToken", pageToken) }
                    .build()
                val json = call(authority, file) {
                    Request.Builder().url(url).header("Authorization", "Bearer $it").build()
                }.use { readJson(it) }
                val files = json.getJSONArray("files")
                for (index in 0 until files.length()) {
                    entries += files.getJSONObject(index)
                }
                pageToken = json.optString("nextPageToken").takeIf { it.isNotEmpty() }
            } while (pageToken != null)
            return synchronized(listings) {
                Listing(nameEntries(authority, entries), System.currentTimeMillis())
                    .also { listings[authority.host to folderId] = it }
            }
        } catch (e: JSONException) {
            throw IOException(e)
        }
    }

    private fun nameEntries(
        authority: Authority,
        entries: List<JSONObject>
    ): LinkedHashMap<String, Metadata> {
        val children = LinkedHashMap<String, Metadata>()
        val unnamed = mutableListOf<Pair<JSONObject, String>>()
        for (entry in entries) {
            val id = entry.getString("id")
            val name = GoogleDriveProtocol.displayName(
                entry.getString("name"), entry.getString("mimeType")
            )
            val shownName = shownNames[authority.host to id]
            if (shownName != null && shownName !in children &&
                isSameOrNumbered(shownName, name)) {
                children[shownName] = entry.toMetadata(shownName)
            } else {
                unnamed += entry to name
            }
        }
        for ((entry, name) in unnamed) {
            var shownName = name
            var number = 2
            while (shownName in children) {
                shownName = GoogleDriveProtocol.numberedName(name, number++)
            }
            children[shownName] = entry.toMetadata(shownName)
            shownNames[authority.host to entry.getString("id")] = shownName
        }
        return children
    }

    private fun isSameOrNumbered(shownName: String, name: String): Boolean {
        if (shownName == name) {
            return true
        }
        val number = shownName.substringAfterLast(" (", "").substringBefore(')').toIntOrNull()
            ?: return false
        return shownName == GoogleDriveProtocol.numberedName(name, number)
    }

    private fun JSONObject.toMetadata(shownName: String): Metadata {
        val mimeType = getString("mimeType")
        val modifiedTime = optString("modifiedTime").takeIf { it.isNotEmpty() }?.let {
            try {
                Instant.parse(it)
            } catch (e: DateTimeParseException) {
                null
            }
        }
        return Metadata(
            shownName, mimeType == GoogleDriveProtocol.FOLDER_TYPE, optLong("size"), modifiedTime,
            getString("id"), mimeType
        )
    }

    /** Opens a file from [position], for [length] bytes or, if it is `null`, to the end. */
    @Throws(IOException::class)
    fun download(path: GoogleDrivePath, position: Long = 0, length: Int? = null): InputStream {
        val metadata = getMetadata(path)
        if (GoogleDriveProtocol.isGoogleDocument(metadata.mimeType)) {
            throw FileSystemException(
                path.toString(), null, "Google Docs files can only be opened in Google's apps"
            )
        }
        val isRange = position > 0 || length != null
        val response = call(path.authority, path.toString(), allowedCode = 416) {
            Request.Builder()
                .url("$API_URL/files/${metadata.id}?alt=media")
                .header("Authorization", "Bearer $it")
                .apply {
                    if (isRange) {
                        val end = if (length != null) (position + length - 1).toString() else ""
                        header("Range", "bytes=$position-$end")
                    }
                }
                .build()
        }
        if (response.code == 416) {
            // Reading at or past the end of the file.
            response.close()
            return ByteArrayInputStream(ByteArray(0))
        }
        if (position > 0 && response.code != 206) {
            response.close()
            throw FileSystemException(path.toString(), null, "Google Drive ignored the position")
        }
        return response.body!!.byteStream()
    }

    private fun getParentFolder(path: GoogleDrivePath): Metadata {
        val parent = (path as Path).parent as GoogleDrivePath? ?: throw AccessDeniedException(
            path.toString(), null, "The top folder can't be changed"
        )
        val metadata = getMetadata(parent)
        if (!metadata.isDirectory) {
            throw FileSystemException(path.toString(), null, "Not a directory")
        }
        return metadata
    }

    private fun getName(path: GoogleDrivePath): String = getNames(path).last()

    @Throws(IOException::class)
    fun createFolder(directory: GoogleDrivePath) {
        if (findMetadata(directory) != null) {
            throw FileAlreadyExistsException(directory.toString())
        }
        val parent = getParentFolder(directory)
        val body = JSONObject()
            .put(
                "name",
                GoogleDriveProtocol.driveName(getName(directory), GoogleDriveProtocol.FOLDER_TYPE)
            )
            .put("mimeType", GoogleDriveProtocol.FOLDER_TYPE)
            .put("parents", JSONArray().put(parent.id))
            .toString()
        call(directory.authority, directory.toString()) {
            jsonRequest("$API_URL/files", it).post(body.toByteArray().toRequestBody(JSON_TYPE))
                .build()
        }.close()
        forget(directory.authority, parent.id)
        LocalWatchService.onEntryCreated(directory as Path)
    }

    /** Moves a file or an empty folder to the trash of Google Drive. */
    @Throws(IOException::class)
    fun delete(path: GoogleDrivePath) {
        val metadata = findMetadata(path) ?: throw NoSuchFileException(path.toString())
        if (metadata.id == ROOT_ID) {
            throw AccessDeniedException(path.toString(), null, "The top folder can't be deleted")
        }
        if (metadata.isDirectory &&
            fetchListing(path.authority, metadata.id, path.toString()).children.isNotEmpty()) {
            throw DirectoryNotEmptyException(path.toString())
        }
        val body = JSONObject().put("trashed", true).toString()
        call(path.authority, path.toString()) {
            jsonRequest("$API_URL/files/${metadata.id}", it)
                .patch(body.toByteArray().toRequestBody(JSON_TYPE))
                .build()
        }.close()
        // Only this entry is dropped, so that the names of the others stay as they are.
        synchronized(listings) {
            listings.values.forEach { listing ->
                listing.children.values.removeAll { it.id == metadata.id }
            }
        }
        LocalWatchService.onEntryDeleted(path as Path)
    }

    /** Moves or renames a file, or a folder with everything in it. */
    @Throws(IOException::class)
    fun move(source: GoogleDrivePath, target: GoogleDrivePath) {
        val metadata = getMetadata(source)
        val sourceParent = getParentFolder(source)
        val targetParent = getParentFolder(target)
        val url = "$API_URL/files/${metadata.id}".toHttpUrl().newBuilder()
            .apply {
                if (sourceParent.id != targetParent.id) {
                    addQueryParameter("addParents", targetParent.id)
                    // "root" is only another name for the real ID, so it is asked for.
                    addQueryParameter("removeParents", getParentId(source, metadata.id))
                }
            }
            .build()
        val body = JSONObject()
            .put("name", GoogleDriveProtocol.driveName(getName(target), metadata.mimeType))
            .toString()
        call(source.authority, source.toString()) {
            Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $it")
                .patch(body.toByteArray().toRequestBody(JSON_TYPE))
                .build()
        }.close()
        forget(source.authority, sourceParent.id)
        forget(target.authority, targetParent.id)
        LocalWatchService.onEntryDeleted(source as Path)
        LocalWatchService.onEntryCreated(target as Path)
    }

    private fun getParentId(path: GoogleDrivePath, id: String): String {
        val json = call(path.authority, path.toString()) {
            jsonRequest("$API_URL/files/$id?fields=parents", it).build()
        }.use { readJson(it) }
        return try {
            json.getJSONArray("parents").getString(0)
        } catch (e: JSONException) {
            throw IOException(e)
        }
    }

    /** Copies a file on the server. */
    @Throws(IOException::class)
    fun copy(source: GoogleDrivePath, target: GoogleDrivePath) {
        val metadata = getMetadata(source)
        val parent = getParentFolder(target)
        val body = JSONObject()
            .put("name", GoogleDriveProtocol.driveName(getName(target), metadata.mimeType))
            .put("parents", JSONArray().put(parent.id))
            .toString()
        call(source.authority, source.toString()) {
            jsonRequest("$API_URL/files/${metadata.id}/copy", it)
                .post(body.toByteArray().toRequestBody(JSON_TYPE))
                .build()
        }.close()
        forget(target.authority, parent.id)
        LocalWatchService.onEntryCreated(target as Path)
    }

    /**
     * Opens a file to write all of it. With [isCreateNew], an existing file is not replaced.
     */
    @Throws(IOException::class)
    fun upload(
        path: GoogleDrivePath,
        isCreateNew: Boolean,
        modifiedTime: Instant?
    ): ChunkedOutputStream {
        val existing = findMetadata(path)
        if (existing != null) {
            if (isCreateNew) {
                throw FileAlreadyExistsException(path.toString())
            }
            if (existing.isDirectory ||
                GoogleDriveProtocol.isGoogleDocument(existing.mimeType)) {
                throw FileSystemException(path.toString(), null, "This can't be overwritten")
            }
        }
        val parentId = getParentFolder(path).id
        return ChunkedOutputStream(
            Upload(path, parentId, existing?.id, modifiedTime), UPLOAD_CHUNK_SIZE
        )
    }

    private class Upload(
        private val path: GoogleDrivePath,
        private val parentId: String,
        private val existingId: String?,
        private val modifiedTime: Instant?
    ) : ChunkedOutputStream.Uploader {
        // Asks for a place to send the content to. The old file stays until all of it arrives.
        private fun open(): String {
            val metadata = JSONObject()
            if (modifiedTime != null) {
                metadata.put("modifiedTime", modifiedTime.truncatedTo(ChronoUnit.SECONDS).toString())
            }
            if (existingId == null) {
                metadata
                    .put("name", GoogleDriveProtocol.driveName(getName(path), ""))
                    .put("parents", JSONArray().put(parentId))
            }
            val body = metadata.toString().toByteArray().toRequestBody(JSON_TYPE)
            val response = call(path.authority, path.toString()) {
                val builder = Request.Builder().header("Authorization", "Bearer $it")
                if (existingId == null) {
                    builder.url("$UPLOAD_URL?uploadType=resumable").post(body)
                } else {
                    builder.url("$UPLOAD_URL/$existingId?uploadType=resumable").patch(body)
                }
                builder.build()
            }
            return response.use { it.header("Location") }
                ?: throw FileSystemException(
                    path.toString(), null, "Google Drive gave no upload address"
                )
        }

        /** Sends a piece at [offset]. The [total] size is known only with the last piece. */
        private fun send(
            session: String,
            offset: Long,
            data: ByteArray,
            length: Int,
            total: Long?
        ) {
            var sent = 0
            var stalls = 0
            while (true) {
                val start = offset + sent
                val count = length - sent
                val range = if (count == 0) "*" else "$start-${start + count - 1}"
                val response = call(path.authority, path.toString(), allowedCode = 308) {
                    Request.Builder()
                        .url(session)
                        .header("Authorization", "Bearer $it")
                        .header("Content-Range", "bytes $range/${total ?: "*"}")
                        .put(data.toRequestBody(DATA_TYPE, sent, count))
                        .build()
                }
                val code = response.code
                val received = response.use { it.header("Range") }
                if (code != 308) {
                    if (total == null) {
                        throw FileSystemException(path.toString(), null, "The upload ended early")
                    }
                    return
                }
                // The server says how much it has, which may be less than what was sent.
                val next = received?.substringAfter('-')?.toLongOrNull()?.plus(1) ?: 0L
                val newSent = (next - offset).toInt()
                if (total == null && newSent == length) {
                    return
                }
                if (newSent < 0 || newSent > length || (newSent <= sent && ++stalls > 3)) {
                    throw FileSystemException(path.toString(), null, "The upload has stalled")
                }
                sent = newSent
            }
        }

        override fun upload(data: ByteArray, length: Int) {
            send(open(), 0, data, length, length.toLong())
            onCommitted()
        }

        override fun start(data: ByteArray, length: Int): String {
            val session = open()
            send(session, 0, data, length, null)
            return session
        }

        override fun append(session: String, offset: Long, data: ByteArray, length: Int) {
            send(session, offset, data, length, null)
        }

        override fun finish(session: String, offset: Long, data: ByteArray, length: Int) {
            send(session, offset, data, length, offset + length)
            onCommitted()
        }

        private fun onCommitted() {
            forget(path.authority, parentId)
            LocalWatchService.onEntryCreated(path as Path)
            LocalWatchService.onEntryModified(path as Path)
        }
    }

    private fun forget(authority: Authority, folderId: String) {
        synchronized(listings) {
            listings.remove(authority.host to folderId)
            // The top folder is remembered as "root", whatever its real ID is.
            listings.remove(authority.host to ROOT_ID)
        }
    }

    private fun jsonRequest(url: String, accessToken: String): Request.Builder =
        Request.Builder().url(url).header("Authorization", "Bearer $accessToken")

    @Throws(IOException::class)
    private fun readJson(response: Response): JSONObject =
        try {
            JSONObject(response.body!!.string())
        } catch (e: JSONException) {
            throw IOException("Unexpected answer from Google Drive", e)
        }

    /** Sends a request as an account, and gets a new token once if the old one is refused. */
    @Throws(IOException::class)
    private fun call(
        authority: Authority,
        file: String,
        allowedCode: Int? = null,
        createRequest: (String) -> Request
    ): Response {
        val storage = Settings.STORAGES.valueCompat
            .filterIsInstance<GoogleDriveStorage>()
            .firstOrNull { it.authority == authority }
            ?: throw AccessDeniedException(file, null, "This Google Drive account isn't added")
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
            // Many requests in a row make Google ask to wait, sometimes with code 403.
            val isBusy = response.code == 429 || response.code == 503 ||
                (response.code == 403 &&
                    response.peekBody(4096).string().contains("ateLimitExceeded"))
            if (isBusy && busyRetries < MAX_BUSY_RETRIES) {
                response.close()
                try {
                    Thread.sleep(1000L shl busyRetries)
                } catch (e: InterruptedException) {
                    throw InterruptedIOException()
                }
                ++busyRetries
                continue
            }
            if (response.code == allowedCode) {
                return response
            }
            return check(response, file)
        }
    }

    @Throws(IOException::class)
    private fun check(response: Response, file: String): Response {
        if (response.isSuccessful) {
            return response
        }
        val code = response.code
        val body = response.use { it.body!!.string() }
        val message = try {
            val json = JSONObject(body)
            val error = json.opt("error")
            if (error is JSONObject) {
                error.optString("message")
            } else {
                "$error ${json.optString("error_description")}"
            }
        } catch (e: JSONException) {
            body.take(200)
        }
        throw when {
            body.contains("storageQuotaExceeded") ->
                FileSystemException(file, null, "Not enough space in Google Drive")
            body.contains("invalid_grant") -> AccessDeniedException(
                file, null, "Google sign-in has expired. Remove the account and add it again"
            )
            code == 401 || code == 403 -> AccessDeniedException(file, null, message)
            code == 404 -> NoSuchFileException(file)
            else -> FileSystemException(file, null, "Google Drive error $code: $message")
        }
    }

    @Throws(IOException::class)
    private fun getAccessToken(storage: GoogleDriveStorage, forceNew: Boolean): String {
        synchronized(accessTokens) {
            val token = accessTokens[storage.refreshToken]
            if (!forceNew && token != null && System.currentTimeMillis() < token.expiresAtMillis) {
                return token.value
            }
            val json = requestToken(
                FormBody.Builder()
                    .add("grant_type", "refresh_token")
                    .add("refresh_token", storage.refreshToken)
                    .add("client_id", storage.clientId)
                    .add("client_secret", storage.clientSecret)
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
    private fun requestToken(form: FormBody): JSONObject {
        val request = Request.Builder().url(TOKEN_URL).post(form).build()
        return check(httpClient.newCall(request).execute(), "Google Drive").use { readJson(it) }
    }
}

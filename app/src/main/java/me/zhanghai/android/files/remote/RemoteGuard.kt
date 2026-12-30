package me.zhanghai.android.files.remote

import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import java8.nio.file.OpenOption
import java8.nio.file.Path
import java8.nio.file.StandardOpenOption
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.provider.dropbox.isDropboxPath
import me.zhanghai.android.files.provider.ftp.isFtpPath
import me.zhanghai.android.files.provider.gdrive.isGoogleDrivePath
import me.zhanghai.android.files.provider.sftp.isSftpPath
import me.zhanghai.android.files.provider.smb.isSmbPath
import me.zhanghai.android.files.provider.webdav.isWebDavPath
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat

/**
 * Keeps remote servers read-only until the user unlocks them, so that nothing on them is deleted or
 * changed by a slip of the finger.
 *
 * The file system providers call [checkWritable] before every change, so that no screen can miss
 * it. Screens ask the user to unlock before they start.
 */
object RemoteGuard {
    const val PREFERENCES_NAME = "remote_guard"
    private const val KEY_UNPROTECTED = "unprotected"
    private const val KEY_READ_UNPROTECTED = "read_unprotected"

    /**
     * Reading a server is kept in the same lock state as changing it, under the key of the server
     * with this in front, so that work that was allowed to run keeps being allowed to read when
     * the screen goes off.
     */
    private const val READ_PREFIX = "r:"

    private val state = RemoteLockState()

    private val _changes = MutableLiveData(0)

    /** Changes whenever a server is locked, unlocked, protected or unprotected. */
    val changes: LiveData<Int> = _changes

    private val preferences: SharedPreferences
        get() = application.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    private val Path.isRemoteStorage: Boolean
        get() = isFtpPath || isSftpPath || isSmbPath || isWebDavPath || isDropboxPath ||
            isGoogleDrivePath

    /** The server that a path is on, or `null` if it isn't on a remote server. */
    fun getServerKey(path: Path): String? {
        if (!path.isRemoteStorage) {
            return null
        }
        val uri = path.toUri()
        return "${uri.scheme}://${uri.rawAuthority}"
    }

    fun getServerKeys(paths: Collection<Path>): Set<String> =
        paths.mapNotNullTo(linkedSetOf()) { getServerKey(it) }

    /** The name that the user has given to a server, or else its address. */
    fun getServerName(context: Context, key: String): String =
        Settings.STORAGES.valueCompat
            .firstOrNull { storage -> storage.path?.let { getServerKey(it) } == key }
            ?.getName(context) ?: key

    fun isProtected(key: String): Boolean =
        key !in preferences.getStringSet(KEY_UNPROTECTED, null).orEmpty()

    fun setProtected(key: String, isProtected: Boolean) {
        val unprotected = preferences.getStringSet(KEY_UNPROTECTED, null).orEmpty()
        preferences.edit()
            .putStringSet(KEY_UNPROTECTED, if (isProtected) unprotected - key else unprotected + key)
            .apply()
        if (isProtected) {
            state.lock(key)
        }
        notifyChanged()
    }

    /** Whether the server asks who it is before it is opened. On unless it is turned off. */
    fun isReadProtected(key: String): Boolean =
        key !in preferences.getStringSet(KEY_READ_UNPROTECTED, null).orEmpty()

    fun setReadProtected(key: String, isProtected: Boolean) {
        val unprotected = preferences.getStringSet(KEY_READ_UNPROTECTED, null).orEmpty()
        preferences.edit()
            .putStringSet(
                KEY_READ_UNPROTECTED, if (isProtected) unprotected - key else unprotected + key
            )
            .apply()
        if (isProtected) {
            state.lock(READ_PREFIX + key)
        }
        notifyChanged()
    }

    fun isReadLocked(key: String): Boolean =
        isReadProtected(key) && !state.isUnlocked(READ_PREFIX + key)

    fun unlockRead(keys: Collection<String>) {
        state.unlock(keys.map { READ_PREFIX + it })
        notifyChanged()
    }

    /** Asks for the unlock again the next time the server is opened. */
    fun lockRead(key: String) {
        state.lock(READ_PREFIX + key)
        notifyChanged()
    }

    @Throws(RemoteLockedException::class)
    fun checkReadable(path: Path) {
        val key = getServerKey(path) ?: return
        if (isReadLocked(key)) {
            throw RemoteLockedException(
                path.toString(), application.getString(R.string.remote_read_locked_error),
                true, key
            )
        }
    }

    fun isLocked(key: String): Boolean = isProtected(key) && !state.isUnlocked(key)

    fun getLockedKeys(paths: Collection<Path>): Set<String> =
        getServerKeys(paths).filterTo(linkedSetOf()) { isLocked(it) }

    fun unlock(keys: Collection<String>) {
        state.unlock(keys)
        notifyChanged()
    }

    fun lock(key: String) {
        state.lock(key)
        notifyChanged()
    }

    fun lockAll() {
        state.lockAll()
        notifyChanged()
    }

    fun currentGrant(): Set<String> = state.snapshot()

    fun <T> withGrant(grant: Set<String>, block: () -> T): T = state.withGrant(grant, block)

    @Throws(RemoteLockedException::class)
    fun checkWritable(path: Path) {
        val key = getServerKey(path) ?: return
        if (isLocked(key)) {
            throw RemoteLockedException(
                path.toString(), application.getString(R.string.remote_locked_error)
            )
        }
    }

    /** Checks a file that is about to be opened, if it is opened for more than reading. */
    @Throws(RemoteLockedException::class)
    fun checkOpen(path: Path, options: Collection<OpenOption>) {
        checkReadable(path)
        if (options.any { it in WRITING_OPTIONS }) {
            checkWritable(path)
        }
    }

    private val WRITING_OPTIONS = setOf<OpenOption>(
        StandardOpenOption.WRITE, StandardOpenOption.APPEND, StandardOpenOption.CREATE,
        StandardOpenOption.CREATE_NEW, StandardOpenOption.TRUNCATE_EXISTING,
        StandardOpenOption.DELETE_ON_CLOSE
    )

    private fun notifyChanged() {
        // May be called from any thread.
        _changes.postValue((_changes.value ?: 0) + 1)
    }
}

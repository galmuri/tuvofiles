package me.zhanghai.android.files.filelist

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java8.nio.file.Path
import me.zhanghai.android.files.R
import me.zhanghai.android.files.provider.ftp.client.UntrustedCertificateException
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.storage.DropboxStorage
import me.zhanghai.android.files.storage.FtpServer
import me.zhanghai.android.files.storage.GoogleDriveStorage
import me.zhanghai.android.files.storage.SftpServer
import me.zhanghai.android.files.storage.SmbServer
import me.zhanghai.android.files.storage.Storage
import me.zhanghai.android.files.storage.WebDavServer
import me.zhanghai.android.files.util.valueCompat

class ConnectionHelp(
    val message: String,
    val storage: Storage?,
    /** Set when the server certificate has to be accepted by the user before connecting. */
    val certificate: UntrustedCertificateException? = null,
    /** Set when the server asks the user to prove who they are before it is opened. */
    val readLockedKey: String? = null
)

fun getConnectionHelp(context: Context, path: Path, throwable: Throwable): ConnectionHelp {
    val storage = findRemoteStorage(path)
    val readLocked = generateSequence(throwable) { it.cause }.take(10)
        .filterIsInstance<me.zhanghai.android.files.remote.RemoteLockedException>()
        .firstOrNull { it.isRead }
    if (readLocked != null) {
        return ConnectionHelp(
            context.getString(R.string.remote_read_locked_error), storage, null,
            readLocked.serverKey
        )
    }
    val certificate = generateSequence(throwable) { it.cause }.take(10)
        .filterIsInstance<UntrustedCertificateException>().firstOrNull()
    if (certificate != null) {
        return ConnectionHelp(
            context.getString(
                if (certificate.isChanged) {
                    R.string.connection_help_certificate_changed
                } else {
                    R.string.connection_help_certificate
                }
            ), storage, certificate
        )
    }
    val problem = findConnectionProblem(throwable)
    val connectivityManager = context.getSystemService(ConnectivityManager::class.java)
    val network = connectivityManager.activeNetwork
    val isRemote = storage != null
    val message = if (isRemote && network == null && problem.isNetworkProblem) {
        context.getString(R.string.connection_help_offline)
    } else {
        val text = context.getString(
            when (problem) {
                ConnectionProblem.HOST_NOT_FOUND -> R.string.connection_help_host_not_found
                ConnectionProblem.UNREACHABLE -> R.string.connection_help_unreachable
                ConnectionProblem.REFUSED -> R.string.connection_help_refused
                ConnectionProblem.TIMEOUT -> R.string.connection_help_timeout
                ConnectionProblem.SECURITY -> R.string.connection_help_security
                ConnectionProblem.ACCESS_DENIED ->
                    if (isRemote) {
                        R.string.connection_help_login_failed
                    } else {
                        R.string.connection_help_no_permission
                    }
                ConnectionProblem.NOT_FOUND -> R.string.connection_help_not_found
                ConnectionProblem.DISCONNECTED -> R.string.connection_help_disconnected
                ConnectionProblem.OTHER -> R.string.connection_help_other
            }
        )
        val host = storage?.host
        val isVpn = network != null && connectivityManager.getNetworkCapabilities(network)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        if (problem.isNetworkProblem && host != null && isLocalHost(host)) {
            val hint = if (isVpn) {
                R.string.connection_help_hint_vpn_on
            } else {
                R.string.connection_help_hint_vpn_off
            }
            text + "\n" + context.getString(hint)
        } else {
            text
        }
    }
    return ConnectionHelp(message, storage)
}

private fun findRemoteStorage(path: Path): Storage? =
    Settings.STORAGES.valueCompat.firstOrNull {
        (it is FtpServer || it is SftpServer || it is SmbServer || it is WebDavServer ||
            it is DropboxStorage || it is GoogleDriveStorage) && it.path?.fileSystem == path.fileSystem
    }

private val Storage.host: String?
    get() = when (this) {
        is FtpServer -> authority.host
        is SftpServer -> authority.host
        is SmbServer -> authority.host
        is WebDavServer -> authority.host
        else -> null
    }

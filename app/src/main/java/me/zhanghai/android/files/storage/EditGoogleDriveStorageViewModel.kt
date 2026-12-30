package me.zhanghai.android.files.storage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.provider.gdrive.GoogleDriveClient
import me.zhanghai.android.files.provider.gdrive.GoogleDriveProtocol
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

internal sealed class GoogleDriveConnectState {
    object Ready : GoogleDriveConnectState()
    object Running : GoogleDriveConnectState()
    class Success(
        val clientId: String,
        val clientSecret: String,
        val account: GoogleDriveClient.Account
    ) : GoogleDriveConnectState()
    class Error(val throwable: Throwable) : GoogleDriveConnectState()
}

/**
 * Waits for the browser to come back with the code after the user has approved, and keeps the
 * request going if the screen is rotated.
 */
internal class EditGoogleDriveStorageViewModel : ViewModel() {
    private val _connectState =
        MutableStateFlow<GoogleDriveConnectState>(GoogleDriveConnectState.Ready)
    val connectState: StateFlow<GoogleDriveConnectState> = _connectState

    private val _receivedCode = MutableStateFlow<String?>(null)
    val receivedCode: StateFlow<String?> = _receivedCode

    private var serverSocket: ServerSocket? = null

    /** Starts listening on this device only, and returns the port. */
    @Throws(IOException::class)
    fun listen(donePage: String): Int {
        serverSocket?.close()
        _receivedCode.value = null
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        server.soTimeout = WAIT_MILLIS
        serverSocket = server
        viewModelScope.launch {
            val code = withContext(Dispatchers.IO) {
                try {
                    server.use { waitForCode(it, donePage) }
                } catch (e: IOException) {
                    // Closed, or nobody came. The address can still be pasted.
                    null
                }
            }
            if (code != null) {
                _receivedCode.value = code
            }
        }
        return server.localPort
    }

    private fun waitForCode(server: ServerSocket, donePage: String): String? {
        while (true) {
            val socket = server.accept()
            val line = socket.use { answer(it, donePage) } ?: continue
            // Browsers also ask for other things, such as an icon.
            if (line.contains("code=") || line.contains("error=")) {
                return if (line.contains("code=")) GoogleDriveProtocol.parseCode(line) else null
            }
        }
    }

    private fun answer(socket: Socket, donePage: String): String? =
        try {
            socket.soTimeout = 5000
            val line = socket.getInputStream().bufferedReader().readLine()
            val body = "<meta charset=\"utf-8\"><h2>$donePage</h2>".toByteArray()
            socket.getOutputStream().apply {
                write(
                    ("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                        "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray()
                )
                write(body)
                flush()
            }
            line
        } catch (e: IOException) {
            null
        }

    fun connect(
        clientId: String,
        clientSecret: String,
        code: String,
        verifier: String,
        redirectUri: String
    ) {
        _receivedCode.value = null
        _connectState.value = GoogleDriveConnectState.Running
        viewModelScope.launch {
            _connectState.value = try {
                val account = withContext(Dispatchers.IO) {
                    GoogleDriveClient.authorize(
                        clientId, clientSecret, code, verifier, redirectUri
                    )
                }
                GoogleDriveConnectState.Success(clientId, clientSecret, account)
            } catch (e: Exception) {
                GoogleDriveConnectState.Error(e)
            }
        }
    }

    fun finishConnecting() {
        _connectState.value = GoogleDriveConnectState.Ready
    }

    override fun onCleared() {
        serverSocket?.close()
    }

    private companion object {
        private const val WAIT_MILLIS = 10 * 60 * 1000
    }
}

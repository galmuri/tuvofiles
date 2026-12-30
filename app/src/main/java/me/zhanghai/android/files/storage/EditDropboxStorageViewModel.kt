package me.zhanghai.android.files.storage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.provider.dropbox.DropboxClient

internal sealed class DropboxConnectState {
    object Ready : DropboxConnectState()
    object Running : DropboxConnectState()
    class Success(val appKey: String, val account: DropboxClient.Account) : DropboxConnectState()
    class Error(val throwable: Throwable) : DropboxConnectState()
}

/** Keeps the request going if the screen is rotated, as the code can be used only once. */
internal class EditDropboxStorageViewModel : ViewModel() {
    private val _connectState = MutableStateFlow<DropboxConnectState>(DropboxConnectState.Ready)
    val connectState: StateFlow<DropboxConnectState> = _connectState

    fun connect(appKey: String, code: String, verifier: String) {
        _connectState.value = DropboxConnectState.Running
        viewModelScope.launch {
            _connectState.value = try {
                val account = withContext(Dispatchers.IO) {
                    DropboxClient.authorize(appKey, code, verifier)
                }
                DropboxConnectState.Success(appKey, account)
            } catch (e: Exception) {
                DropboxConnectState.Error(e)
            }
        }
    }

    fun finishConnecting() {
        _connectState.value = DropboxConnectState.Ready
    }
}

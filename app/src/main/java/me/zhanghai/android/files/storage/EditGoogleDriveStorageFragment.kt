package me.zhanghai.android.files.storage

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.launch
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.EditGoogleDriveStorageFragmentBinding
import me.zhanghai.android.files.provider.gdrive.GoogleDriveProtocol
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.fadeToVisibilityUnsafe
import me.zhanghai.android.files.util.finish
import me.zhanghai.android.files.util.hideTextInputLayoutErrorOnTextChange
import me.zhanghai.android.files.util.setResult
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.takeIfNotEmpty
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.files.util.viewModels

/**
 * Adds a Google Drive account: the user enters their own OAuth client, approves in the browser, and
 * the browser comes back to this device with the code.
 */
class EditGoogleDriveStorageFragment : Fragment() {
    private val args by args<Args>()

    private val viewModel by viewModels { { EditGoogleDriveStorageViewModel() } }

    private lateinit var binding: EditGoogleDriveStorageFragmentBinding

    // Made when the approval page is opened, and needed to use the code it gives.
    private var verifier: String? = null
    private var verifierClientId: String? = null
    private var port = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        verifier = savedInstanceState?.getString(STATE_VERIFIER)
        verifierClientId = savedInstanceState?.getString(STATE_CLIENT_ID)
        port = savedInstanceState?.getInt(STATE_PORT) ?: 0
        lifecycleScope.launchWhenStarted {
            launch { viewModel.connectState.collect { onConnectStateChanged(it) } }
            launch { viewModel.receivedCode.collect { onCodeReceived(it) } }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putString(STATE_VERIFIER, verifier)
        outState.putString(STATE_CLIENT_ID, verifierClientId)
        outState.putInt(STATE_PORT, port)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        EditGoogleDriveStorageFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val storage = args.storage
        val activity = requireActivity() as AppCompatActivity
        activity.lifecycleScope.launchWhenCreated {
            activity.setSupportActionBar(binding.toolbar)
            activity.supportActionBar!!.setDisplayHomeAsUpEnabled(true)
            activity.setTitle(
                if (storage != null) {
                    R.string.storage_edit_google_drive_title_edit
                } else {
                    R.string.storage_edit_google_drive_title_add
                }
            )
        }

        binding.authorizeLayout.isVisible = storage == null
        binding.clientIdEdit.hideTextInputLayoutErrorOnTextChange(binding.clientIdLayout)
        binding.codeEdit.hideTextInputLayoutErrorOnTextChange(binding.codeLayout)
        binding.clientSecretEdit.hideTextInputLayoutErrorOnTextChange(binding.clientSecretLayout)
        binding.authorizeButton.setOnClickListener { openApprovalPage() }
        binding.removeButton.isVisible = storage != null
        binding.removeButton.setOnClickListener { remove() }
        binding.cancelButton.setOnClickListener { finish() }
        binding.saveOrConnectAndAddButton.setText(
            if (storage != null) R.string.save else R.string.storage_edit_google_drive_connect_and_add
        )
        binding.saveOrConnectAndAddButton.setOnClickListener {
            if (storage != null) save() else connectAndAdd()
        }
        if (savedInstanceState == null && storage != null) {
            binding.nameEdit.setText(storage.getName(requireContext()))
        }
    }

    private fun getClientIdOrSetError(): String? {
        val clientId = binding.clientIdEdit.text.toString().trim()
        if (!GoogleDriveProtocol.isValidClientId(clientId)) {
            binding.clientIdLayout.error =
                getString(R.string.storage_edit_google_drive_client_id_error)
            return null
        }
        return clientId
    }

    private fun getClientSecretOrSetError(): String? {
        val clientSecret = binding.clientSecretEdit.text.toString().trim()
        if (clientSecret.isEmpty()) {
            binding.clientSecretLayout.error =
                getString(R.string.storage_edit_google_drive_client_secret_error)
            return null
        }
        return clientSecret
    }

    private fun openApprovalPage() {
        val clientId = getClientIdOrSetError() ?: return
        getClientSecretOrSetError() ?: return
        val newVerifier = GoogleDriveProtocol.newCodeVerifier()
        port = try {
            viewModel.listen(getString(R.string.storage_edit_google_drive_done_page))
        } catch (e: IOException) {
            showToast(e.toString())
            return
        }
        verifier = newVerifier
        verifierClientId = clientId
        binding.codeEdit.text = null
        val url = GoogleDriveProtocol.authorizeUrl(clientId, newVerifier, port)
        startActivitySafe(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    private fun onCodeReceived(code: String?) {
        if (code != null) {
            binding.codeEdit.setText(code)
            connectAndAdd()
        }
    }

    private fun connectAndAdd() {
        if (viewModel.connectState.value != GoogleDriveConnectState.Ready) {
            return
        }
        val clientId = getClientIdOrSetError() ?: return
        val clientSecret = getClientSecretOrSetError() ?: return
        val verifier = verifier
        if (verifier == null || clientId != verifierClientId) {
            binding.codeLayout.error = getString(R.string.storage_edit_google_drive_open_page_first)
            return
        }
        val code = GoogleDriveProtocol.parseCode(binding.codeEdit.text.toString())
        if (code == null) {
            binding.codeLayout.error = getString(R.string.storage_edit_google_drive_code_error)
            return
        }
        viewModel.connect(
            clientId, clientSecret, code, verifier, GoogleDriveProtocol.redirectUri(port)
        )
    }

    private fun onConnectStateChanged(state: GoogleDriveConnectState) {
        when (state) {
            is GoogleDriveConnectState.Ready, is GoogleDriveConnectState.Running -> {
                val isConnecting = state is GoogleDriveConnectState.Running
                binding.progress.fadeToVisibilityUnsafe(isConnecting)
                binding.scrollView.fadeToVisibilityUnsafe(!isConnecting)
                binding.saveOrConnectAndAddButton.isEnabled = !isConnecting
            }
            is GoogleDriveConnectState.Success -> {
                val account = state.account
                // Adding the same account again renews its token.
                val existing = Settings.STORAGES.valueCompat
                    .filterIsInstance<GoogleDriveStorage>()
                    .firstOrNull { it.authority == account.authority }
                Storages.addOrReplace(
                    GoogleDriveStorage(
                        existing?.id ?: Random.nextLong(), getName() ?: existing?.customName,
                        account.authority, state.clientId, state.clientSecret,
                        account.refreshToken, account.email
                    )
                )
                setResult(Activity.RESULT_OK)
                finish()
            }
            is GoogleDriveConnectState.Error -> {
                val throwable = state.throwable
                throwable.printStackTrace()
                showToast(throwable.toString())
                viewModel.finishConnecting()
            }
        }
    }

    private fun getName(): String? =
        binding.nameEdit.text.toString().takeIfNotEmpty()
            ?.takeUnless { it == args.storage?.getDefaultName(requireContext()) }

    private fun save() {
        val storage = args.storage!!
        Storages.addOrReplace(
            GoogleDriveStorage(
                storage.id, getName(), storage.authority, storage.clientId,
                storage.clientSecret, storage.refreshToken, storage.email
            )
        )
        setResult(Activity.RESULT_OK)
        finish()
    }

    private fun remove() {
        Storages.remove(args.storage!!)
        setResult(Activity.RESULT_OK)
        finish()
    }

    @Parcelize
    class Args(val storage: GoogleDriveStorage? = null) : ParcelableArgs

    private companion object {
        private const val STATE_VERIFIER = "verifier"
        private const val STATE_CLIENT_ID = "client_id"
        private const val STATE_PORT = "port"
    }
}

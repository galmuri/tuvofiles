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
import kotlin.random.Random
import kotlinx.coroutines.launch
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.EditDropboxStorageFragmentBinding
import me.zhanghai.android.files.provider.dropbox.DropboxProtocol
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
 * Adds a Dropbox account: the user enters the key of their own Dropbox app, approves in the
 * browser, and pastes the code that Dropbox shows.
 */
class EditDropboxStorageFragment : Fragment() {
    private val args by args<Args>()

    private val viewModel by viewModels { { EditDropboxStorageViewModel() } }

    private lateinit var binding: EditDropboxStorageFragmentBinding

    // Made when the approval page is opened, and needed to use the code it gives.
    private var verifier: String? = null
    private var verifierAppKey: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        verifier = savedInstanceState?.getString(STATE_VERIFIER)
        verifierAppKey = savedInstanceState?.getString(STATE_APP_KEY)
        lifecycleScope.launchWhenStarted {
            launch { viewModel.connectState.collect { onConnectStateChanged(it) } }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putString(STATE_VERIFIER, verifier)
        outState.putString(STATE_APP_KEY, verifierAppKey)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        EditDropboxStorageFragmentBinding.inflate(inflater, container, false)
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
                    R.string.storage_edit_dropbox_title_edit
                } else {
                    R.string.storage_edit_dropbox_title_add
                }
            )
        }

        binding.authorizeLayout.isVisible = storage == null
        binding.appKeyEdit.hideTextInputLayoutErrorOnTextChange(binding.appKeyLayout)
        binding.codeEdit.hideTextInputLayoutErrorOnTextChange(binding.codeLayout)
        binding.authorizeButton.setOnClickListener { openApprovalPage() }
        binding.removeButton.isVisible = storage != null
        binding.removeButton.setOnClickListener { remove() }
        binding.cancelButton.setOnClickListener { finish() }
        binding.saveOrConnectAndAddButton.setText(
            if (storage != null) R.string.save else R.string.storage_edit_dropbox_connect_and_add
        )
        binding.saveOrConnectAndAddButton.setOnClickListener {
            if (storage != null) save() else connectAndAdd()
        }
        if (savedInstanceState == null && storage != null) {
            binding.nameEdit.setText(storage.getName(requireContext()))
        }
    }

    private fun getAppKeyOrSetError(): String? {
        val appKey = binding.appKeyEdit.text.toString().trim()
        if (!DropboxProtocol.isValidAppKey(appKey)) {
            binding.appKeyLayout.error = getString(R.string.storage_edit_dropbox_app_key_error)
            return null
        }
        return appKey
    }

    private fun openApprovalPage() {
        val appKey = getAppKeyOrSetError() ?: return
        val newVerifier = DropboxProtocol.newCodeVerifier()
        verifier = newVerifier
        verifierAppKey = appKey
        binding.codeEdit.text = null
        val url = DropboxProtocol.authorizeUrl(appKey, newVerifier)
        startActivitySafe(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    private fun connectAndAdd() {
        if (viewModel.connectState.value != DropboxConnectState.Ready) {
            return
        }
        val appKey = getAppKeyOrSetError() ?: return
        val verifier = verifier
        if (verifier == null || appKey != verifierAppKey) {
            binding.codeLayout.error = getString(R.string.storage_edit_dropbox_open_page_first)
            return
        }
        val code = binding.codeEdit.text.toString().trim()
        if (code.isEmpty()) {
            binding.codeLayout.error = getString(R.string.storage_edit_dropbox_code_error)
            return
        }
        viewModel.connect(appKey, code, verifier)
    }

    private fun onConnectStateChanged(state: DropboxConnectState) {
        when (state) {
            is DropboxConnectState.Ready, is DropboxConnectState.Running -> {
                val isConnecting = state is DropboxConnectState.Running
                binding.progress.fadeToVisibilityUnsafe(isConnecting)
                binding.scrollView.fadeToVisibilityUnsafe(!isConnecting)
                binding.saveOrConnectAndAddButton.isEnabled = !isConnecting
            }
            is DropboxConnectState.Success -> {
                val account = state.account
                // Adding the same account again renews its token.
                val existing = Settings.STORAGES.valueCompat
                    .filterIsInstance<DropboxStorage>()
                    .firstOrNull { it.authority == account.authority }
                Storages.addOrReplace(
                    DropboxStorage(
                        existing?.id ?: Random.nextLong(), getName() ?: existing?.customName,
                        account.authority, state.appKey, account.refreshToken, account.email
                    )
                )
                setResult(Activity.RESULT_OK)
                finish()
            }
            is DropboxConnectState.Error -> {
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
            DropboxStorage(
                storage.id, getName(), storage.authority, storage.appKey, storage.refreshToken,
                storage.email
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
    class Args(val storage: DropboxStorage? = null) : ParcelableArgs

    private companion object {
        private const val STATE_VERIFIER = "verifier"
        private const val STATE_APP_KEY = "app_key"
    }
}

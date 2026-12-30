/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import android.app.ActivityManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.backup.BackupRestoreUi
import me.zhanghai.android.files.provider.ftp.client.FtpTrustedCertificates
import me.zhanghai.android.files.theme.custom.CustomThemeHelper
import me.zhanghai.android.files.theme.custom.ThemeColor
import me.zhanghai.android.files.theme.background.BackgroundImage
import me.zhanghai.android.files.theme.night.NightMode
import me.zhanghai.android.files.theme.night.NightModeHelper
import me.zhanghai.android.files.trash.TrashActivity
import me.zhanghai.android.files.ui.PreferenceFragmentCompat
import me.zhanghai.android.files.ui.applyCardStyle
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe

class SettingsPreferenceFragment : PreferenceFragmentCompat() {
    private lateinit var localePreference: LocalePreference
    private lateinit var removeBackgroundImagePreference: Preference

    private val pickBackgroundImageLauncher = registerForActivityResult(
        me.zhanghai.android.files.filelist.FileListActivity.OpenFileUriContract(),
        ::onBackgroundImagePicked
    )

    // Must be created with the fragment because it registers for activity results.
    private val backupRestore = BackupRestoreUi(this)

    // Also registers for the result of the font file picker.
    private val appFontPicker = me.zhanghai.android.files.viewer.FontPicker(
        this, { requireContext() }, me.zhanghai.android.files.app.AppFont.KEY
    ) {
        val context = requireContext()
        if (me.zhanghai.android.files.viewer.ViewerFonts.selected(
                context, me.zhanghai.android.files.app.AppFont.KEY
            ) == null
        ) {
            // The system-wide replacement cannot be undone while the process lives.
            android.widget.Toast.makeText(
                context, R.string.settings_app_font_restart, android.widget.Toast.LENGTH_LONG
            ).show()
        } else {
            me.zhanghai.android.files.app.AppFont.installSystemWide(context)
        }
        requireActivity().recreate()
    }

    override fun onCreatePreferencesFix(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.settings)

        localePreference = preferenceScreen.findPreference(getString(R.string.pref_key_locale))!!
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            localePreference.setApplicationLocalesPre33 = { locales ->
                val activity = requireActivity() as SettingsActivity
                activity.setApplicationLocalesPre33(locales)
            }
        }

        findPreference<Preference>(getString(R.string.pref_key_background_image))!!
            .setOnPreferenceClickListener {
                pickBackgroundImageLauncher.launch(arrayOf("image/*"))
                true
            }
        findPreference<Preference>(getString(R.string.pref_key_app_font))!!.apply {
            summary = me.zhanghai.android.files.viewer.ViewerFonts.selected(
                requireContext(), me.zhanghai.android.files.app.AppFont.KEY
            )?.nameWithoutExtension ?: getString(R.string.viewer_font_default)
            setOnPreferenceClickListener {
                appFontPicker.show()
                true
            }
        }
        findPreference<Preference>(getString(R.string.pref_key_open_trash))!!
            .setOnPreferenceClickListener {
                startActivitySafe(TrashActivity::class.createIntent())
                true
            }
        findPreference<Preference>(getString(R.string.pref_key_ftp_trusted_certificates))!!
            .setOnPreferenceClickListener {
                showFtpTrustedCertificates()
                true
            }
        findPreference<Preference>(getString(R.string.pref_key_backup_settings))!!
            .setOnPreferenceClickListener {
                backupRestore.startBackup()
                true
            }
        findPreference<Preference>(getString(R.string.pref_key_restore_settings))!!
            .setOnPreferenceClickListener {
                backupRestore.startRestore()
                true
            }
        findPreference<Preference>(getString(R.string.pref_key_reset_settings))!!
            .setOnPreferenceClickListener {
                confirmResetSettings()
                true
            }
        findPreference<Preference>(getString(R.string.pref_key_full_reset))!!
            .setOnPreferenceClickListener {
                confirmFullReset()
                true
            }
        removeBackgroundImagePreference =
            findPreference(getString(R.string.pref_key_remove_background_image))!!
        removeBackgroundImagePreference.setOnPreferenceClickListener {
            BackgroundImage.remove(requireContext())
            true
        }
    }

    /** Lists the FTP server certificates the user accepted, to forget the ones picked. */
    private fun showFtpTrustedCertificates() {
        val certificates = FtpTrustedCertificates.all()
        if (certificates.isEmpty()) {
            showToast(R.string.settings_ftp_trusted_certificates_empty)
            return
        }
        val keys = certificates.keys.toList()
        val labels = keys.map { "$it\n${certificates.getValue(it)}" }.toTypedArray()
        val checked = BooleanArray(keys.size)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.settings_ftp_trusted_certificates_title)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton(R.string.settings_ftp_trusted_certificates_forget) { _, _ ->
                FtpTrustedCertificates.removeKeys(keys.filterIndexed { i, _ -> checked[i] })
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmResetSettings() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.settings_reset_title)
            .setMessage(R.string.settings_reset_message)
            .setPositiveButton(android.R.string.ok) { _, _ -> resetSettings() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun resetSettings() {
        val activity = requireActivity()
        SettingsReset.reset(activity.applicationContext)
        activity.applicationContext.showToast(R.string.settings_reset_done)
        // Closing is simpler than refreshing every preference shown here.
        activity.finish()
    }

    private fun onBackgroundImagePicked(uri: Uri?) {
        if (uri == null) {
            return
        }
        val context = requireContext().applicationContext
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { BackgroundImage.copyFrom(context, uri) }
                BackgroundImage.onChanged()
            } catch (e: Exception) {
                e.printStackTrace()
                context.showToast(R.string.settings_background_image_error)
            }
        }
    }

    /**
     * The rows here are as big as the rows of the file list, which follow the chosen list text
     * size, so that the two do not look different.
     */
    private fun applyListTextSize() {
        listView.addOnChildAttachStateChangeListener(
            object : androidx.recyclerview.widget.RecyclerView.OnChildAttachStateChangeListener {
                override fun onChildViewAttachedToWindow(view: android.view.View) {
                    val scale = (Settings.FILE_LIST_TEXT_SIZE.valueCompat.toIntOrNull() ?: 100) /
                        100f
                    view.findViewById<android.widget.TextView>(android.R.id.title)?.setTextSize(
                        android.util.TypedValue.COMPLEX_UNIT_SP, 16f * scale
                    )
                    view.findViewById<android.widget.TextView>(android.R.id.summary)?.setTextSize(
                        android.util.TypedValue.COMPLEX_UNIT_SP, 14f * scale
                    )
                }

                override fun onChildViewDetachedFromWindow(view: android.view.View) {}
            }
        )
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        super.onActivityCreated(savedInstanceState)

        applyCardStyle()
        applyListTextSize()

        val viewLifecycleOwner = viewLifecycleOwner
        // The following may end up passing the same lambda instance to the observer because it has
        // no capture, and result in an IllegalArgumentException "Cannot add the same observer with
        // different lifecycles" if activity is finished and instantly started again. To work around
        // this, always use an instance method reference.
        // https://stackoverflow.com/a/27524543
        //Settings.THEME_COLOR.observe(viewLifecycleOwner) { CustomThemeHelper.sync() }
        //Settings.MATERIAL_DESIGN_3.observe(viewLifecycleOwner) { CustomThemeHelper.sync() }
        //Settings.NIGHT_MODE.observe(viewLifecycleOwner) { NightModeHelper.sync() }
        //Settings.BLACK_NIGHT_MODE.observe(viewLifecycleOwner) { CustomThemeHelper.sync() }
        Settings.THEME_COLOR.observe(viewLifecycleOwner, this::onThemeColorChanged)
        Settings.MATERIAL_DESIGN_3.observe(viewLifecycleOwner, this::onMaterialDesign3Changed)
        Settings.NIGHT_MODE.observe(viewLifecycleOwner, this::onNightModeChanged)
        Settings.BLACK_NIGHT_MODE.observe(viewLifecycleOwner, this::onBlackNightModeChanged)
        Settings.BACKGROUND_IMAGE_VERSION.observe(
            viewLifecycleOwner, this::onBackgroundImageVersionChanged
        )
    }

    private fun confirmFullReset() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.settings_full_reset_title)
            .setMessage(R.string.settings_full_reset_message)
            .setPositiveButton(R.string.settings_full_reset_confirm) { _, _ -> resetApp() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Deletes all data of this app, as in the system settings. The app is closed by the system. */
    private fun resetApp() {
        val context = requireContext().applicationContext
        val activityManager = context.getSystemService(ActivityManager::class.java)
        if (!activityManager.clearApplicationUserData()) {
            context.showToast(R.string.settings_full_reset_error)
        }
    }

    private fun onThemeColorChanged(themeColor: ThemeColor) {
        CustomThemeHelper.sync()
    }

    private fun onMaterialDesign3Changed(isMaterialDesign3: Boolean) {
        CustomThemeHelper.sync()
    }

    private fun onNightModeChanged(nightMode: NightMode) {
        NightModeHelper.sync()
    }

    private fun onBlackNightModeChanged(blackNightMode: Boolean) {
        CustomThemeHelper.sync()
    }

    private fun onBackgroundImageVersionChanged(version: Long) {
        removeBackgroundImagePreference.isEnabled = version != 0L
    }

    override fun onResume() {
        super.onResume()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Refresh locale preference summary because we aren't notified for an external change
            // between system default and the locale that's the current system default.
            localePreference.notifyChanged()
        }
    }
}

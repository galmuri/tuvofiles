package me.zhanghai.android.files.viewer.apk

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Build
import android.os.Bundle
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.Menu
import android.view.MenuItem
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import java.io.File
import java8.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.theme.background.BackgroundImageHelper
import me.zhanghai.android.files.theme.background.BackgroundImageScreen
import me.zhanghai.android.files.databinding.FirmwareActivityBinding
import me.zhanghai.android.files.file.asMimeType
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.util.createInstallPackageIntent
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.createSendStreamIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.withChooser
import me.zhanghai.android.files.viewer.pdf.PdfSource

/** Tells what an APK file or an installed app is: its version, permissions and signature. */
class ApkInfoActivity : AppActivity(), BackgroundImageScreen {
    private lateinit var binding: FirmwareActivityBinding

    private var path: Path? = null

    private var report = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        path = intent.extraPath
        val packageName = intent.getStringExtra(EXTRA_PACKAGE)
        if (path == null && packageName == null) {
            finish()
            return
        }
        title = path?.fileName?.toString() ?: packageName
        binding = FirmwareActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        BackgroundImageHelper.applyToScreen(binding.root)
        setSupportActionBar(binding.toolbar)
        // The name of the file is not shown, so that someone nearby does not read it.
        supportActionBar!!.setDisplayShowTitleEnabled(false)
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        binding.buttons.isVisible = false
        binding.progress.isVisible = true
        binding.reportText.text = getString(R.string.firmware_reading)
        lifecycleScope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    val file = path?.let { PdfSource.open(applicationContext, it) { _, _ -> } }
                    describe(file, packageName) { ensureActive() }
                }
                report = text
                binding.reportText.text = text
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                binding.reportText.text = getString(R.string.apk_info_failed_format, e.toString())
            }
            binding.progress.isVisible = false
            invalidateOptionsMenu()
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        super.onCreateOptionsMenu(menu)

        menuInflater.inflate(R.menu.apk_info, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_copy_report).isVisible = report.isNotEmpty()
        menu.findItem(R.id.action_install).isVisible = path != null
        menu.findItem(R.id.action_share).isVisible = path != null
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_copy_report -> {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText(null, report))
                showToast(R.string.firmware_copied)
                true
            }
            R.id.action_install -> {
                path?.let { startActivitySafe(it.fileProviderUri.createInstallPackageIntent()) }
                true
            }
            R.id.action_share -> {
                path?.let {
                    startActivitySafe(
                        it.fileProviderUri.createSendStreamIntent(
                            "application/vnd.android.package-archive".asMimeType()
                        ).withChooser()
                    )
                }
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    @Suppress("DEPRECATION")
    private fun describe(file: File?, installedName: String?, checkCancelled: () -> Unit): String {
        val manager = packageManager
        val flags = PackageManager.GET_PERMISSIONS or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                PackageManager.GET_SIGNATURES
            })
        val info: PackageInfo = if (file != null) {
            manager.getPackageArchiveInfo(file.path, flags)
                ?: return getString(R.string.apk_info_not_apk)
        } else {
            manager.getPackageInfo(installedName!!, flags)
        }
        val application = info.applicationInfo
        if (file != null && application != null) {
            // Without these the name and the icon of the file can't be read.
            application.sourceDir = file.path
            application.publicSourceDir = file.path
        }
        val apkFile = file ?: application?.sourceDir?.let { File(it) }
        val report = StringBuilder()
        fun line(text: String = "") {
            report.append(text).append('\n')
        }
        fun item(label: Int, value: String) = line("${getString(label)}: $value")
        fun title(text: Int) {
            line()
            line("■ ${getString(text)}")
        }
        item(R.string.apk_info_name, application?.loadLabel(manager)?.toString() ?: "?")
        item(R.string.apk_info_package, info.packageName)
        item(
            R.string.apk_info_version,
            "${info.versionName ?: "-"} (${PackageInfoCompat.getLongVersionCode(info)})"
        )
        if (application != null) {
            item(
                R.string.apk_info_min_sdk,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    sdkText(application.minSdkVersion)
                } else {
                    "-"
                }
            )
            item(R.string.apk_info_target_sdk, sdkText(application.targetSdkVersion))
        }
        if (apkFile != null) {
            item(R.string.apk_info_size, Formatter.formatFileSize(this, apkFile.length()))
        }
        if (file == null) {
            item(R.string.apk_info_installed, dateText(info.firstInstallTime))
            item(R.string.apk_info_updated, dateText(info.lastUpdateTime))
            application?.splitSourceDirs?.let {
                if (it.isNotEmpty()) {
                    item(R.string.apk_info_splits, it.size.toString())
                }
            }
        }
        if (application != null) {
            val flagsText = mutableListOf<String>()
            if (application.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                flagsText.add("debuggable")
            }
            if (application.flags and ApplicationInfo.FLAG_ALLOW_BACKUP != 0) {
                flagsText.add("allowBackup")
            }
            if (application.flags and ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC != 0) {
                flagsText.add("cleartext")
            }
            if (application.flags and ApplicationInfo.FLAG_LARGE_HEAP != 0) {
                flagsText.add("largeHeap")
            }
            if (flagsText.isNotEmpty()) {
                item(R.string.apk_info_flags, flagsText.joinToString(", "))
            }
        }
        if (apkFile != null) {
            val abis = nativeAbis(apkFile)
            item(R.string.apk_info_abis, if (abis.isEmpty()) getString(R.string.apk_info_none) else abis.joinToString(", "))
            item(R.string.apk_info_sha256, "\n  " + fileSha256(apkFile, checkCancelled))
        }
        // Permissions, the ones that ask the user first at the top.
        val permissions = info.requestedPermissions?.toList() ?: emptyList()
        title(R.string.apk_info_permissions)
        if (permissions.isEmpty()) {
            line(getString(R.string.apk_info_none))
        } else {
            val dangerous = mutableListOf<String>()
            val others = mutableListOf<String>()
            for (name in permissions) {
                val isDangerous = try {
                    manager.getPermissionInfo(name, 0).protectionLevel and
                        PermissionInfo.PROTECTION_MASK_BASE == PermissionInfo.PROTECTION_DANGEROUS
                } catch (e: PackageManager.NameNotFoundException) {
                    false
                }
                (if (isDangerous) dangerous else others).add(name.removePrefix("android.permission."))
            }
            if (dangerous.isNotEmpty()) {
                line("⚠ " + getString(R.string.apk_info_dangerous, dangerous.size))
                dangerous.sorted().forEach { line("  $it") }
            }
            if (others.isNotEmpty()) {
                line(getString(R.string.apk_info_other_permissions, others.size))
                others.sorted().forEach { line("  $it") }
            }
        }
        // The signature.
        title(R.string.apk_info_signature)
        val signers: List<ByteArray> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signing = info.signingInfo
            val list = if (signing == null) {
                emptyList()
            } else if (signing.hasMultipleSigners()) {
                signing.apkContentsSigners.toList()
            } else {
                signing.signingCertificateHistory?.toList() ?: emptyList()
            }
            list.map { it.toByteArray() }
        } else {
            info.signatures?.map { it.toByteArray() } ?: emptyList()
        }
        if (signers.isEmpty()) {
            line(getString(R.string.apk_info_unsigned))
        }
        for ((index, bytes) in signers.withIndex()) {
            if (signers.size > 1) {
                line("#${index + 1}")
            }
            val certificate = readCertificate(bytes)
            if (certificate == null) {
                line(getString(R.string.apk_info_unreadable))
                continue
            }
            item(R.string.apk_info_subject, certificate.subject)
            item(R.string.apk_info_issuer, certificate.issuer)
            item(
                R.string.apk_info_valid,
                "${dateText(certificate.notBefore)} ~ ${dateText(certificate.notAfter)}"
            )
            item(R.string.apk_info_algorithm, certificate.algorithm)
            line("SHA-256:\n  ${certificate.sha256}")
            line("SHA-1:\n  ${certificate.sha1}")
            line("MD5:\n  ${certificate.md5}")
        }
        return report.toString()
    }

    private fun dateText(time: Long): String =
        DateUtils.formatDateTime(
            this, time,
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_NUMERIC_DATE
        )

    private fun sdkText(sdk: Int): String = "API $sdk"

    companion object {
        private const val EXTRA_PACKAGE = "me.zhanghai.android.files.extra.PACKAGE_NAME"

        fun createIntent(path: Path): Intent =
            ApkInfoActivity::class.createIntent().apply { extraPath = path }

        fun createPackageIntent(packageName: String): Intent =
            ApkInfoActivity::class.createIntent().putExtra(EXTRA_PACKAGE, packageName)
    }
}

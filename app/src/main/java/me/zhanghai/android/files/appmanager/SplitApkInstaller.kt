package me.zhanghai.android.files.appmanager

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.IOException
import me.zhanghai.android.files.R
import me.zhanghai.android.files.util.showToast

/**
 * Installs the .apk files of one folder as a single app, as the backup of an app that comes
 * as split APKs (base.apk and split_config.*.apk) has to be installed.
 */
object SplitApkInstaller {
    private const val ACTION = "me.zhanghai.android.files.action.SPLIT_APK_INSTALL_RESULT"

    /** The APKs to install, the base one first; empty if the folder is not such a backup. */
    fun findApks(directory: File): List<File> {
        val apks = directory.listFiles { file ->
            file.isFile && file.name.endsWith(".apk", true)
        }?.toList() ?: return emptyList()
        if (apks.none { it.name.equals("base.apk", true) }) {
            return emptyList()
        }
        return apks.sortedWith(
            compareByDescending<File> { it.name.equals("base.apk", true) }.thenBy { it.name }
        )
    }

    /** Writes the files into an install session; run it off the main thread. */
    @Throws(IOException::class)
    fun install(context: Context, apks: List<File>) {
        val appContext = context.applicationContext
        val installer = appContext.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setSize(apks.sumOf { it.length() })
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                for (apk in apks) {
                    apk.inputStream().use { input ->
                        session.openWrite(apk.name, 0, apk.length()).use { output ->
                            input.copyTo(output)
                            session.fsync(output)
                        }
                    }
                }
                registerResultReceiver(appContext)
                var flags = PendingIntent.FLAG_UPDATE_CURRENT
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    // The installer adds the result to the intent.
                    flags = flags or PendingIntent.FLAG_MUTABLE
                }
                val intent = Intent(ACTION).setPackage(appContext.packageName)
                val pending = PendingIntent.getBroadcast(appContext, sessionId, intent, flags)
                session.commit(pending.intentSender)
            }
        } catch (e: Exception) {
            try {
                installer.abandonSession(sessionId)
            } catch (ignored: Exception) {
            }
            throw if (e is IOException) e else IOException(e)
        }
    }

    private var isReceiverRegistered = false

    @Synchronized
    private fun registerResultReceiver(context: Context) {
        if (isReceiverRegistered) {
            return
        }
        isReceiverRegistered = true
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val status = intent.getIntExtra(
                    PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE
                )
                when (status) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        // The system asks the user to confirm.
                        @Suppress("DEPRECATION")
                        val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                        confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        try {
                            context.startActivity(confirm)
                        } catch (e: Exception) {
                            toast(context, e.toString())
                        }
                    }
                    PackageInstaller.STATUS_SUCCESS ->
                        toast(context, context.getString(R.string.split_apk_install_done))
                    else -> {
                        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                        toast(
                            context,
                            context.getString(R.string.split_apk_install_failed_format, message ?: status)
                        )
                    }
                }
            }
        }
        val filter = IntentFilter(ACTION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
    }

    private fun toast(context: Context, text: String) {
        Handler(Looper.getMainLooper()).post { context.showToast(text) }
    }
}

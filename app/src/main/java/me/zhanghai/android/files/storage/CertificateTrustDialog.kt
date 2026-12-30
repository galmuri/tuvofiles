package me.zhanghai.android.files.storage

import android.content.Context
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.R
import me.zhanghai.android.files.provider.ftp.client.FtpTrustedCertificates
import me.zhanghai.android.files.provider.ftp.client.UntrustedCertificateException

/** Shows the fingerprint of a server certificate, and remembers it if the user agrees. */
object CertificateTrustDialog {
    fun show(context: Context, exception: UntrustedCertificateException, onTrusted: () -> Unit) {
        val message = context.getString(
            if (exception.isChanged) {
                R.string.storage_edit_ftp_server_certificate_changed_message_format
            } else {
                R.string.storage_edit_ftp_server_certificate_message_format
            },
            exception.host, exception.port, exception.subject, exception.fingerprint
        )
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.storage_edit_ftp_server_certificate_title)
            .setMessage(message)
            .setPositiveButton(R.string.storage_edit_ftp_server_certificate_trust) { _, _ ->
                FtpTrustedCertificates.put(exception.host, exception.port, exception.fingerprint)
                onTrusted()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}

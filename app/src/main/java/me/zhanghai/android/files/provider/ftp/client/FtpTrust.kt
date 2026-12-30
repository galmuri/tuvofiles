package me.zhanghai.android.files.provider.ftp.client

import android.content.Context
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import me.zhanghai.android.files.app.application

/**
 * The server certificate that was not trusted: self-signed, or different from the one the user
 * accepted before. The fingerprint is what the user is shown to decide.
 */
class UntrustedCertificateException(
    val host: String,
    val port: Int,
    val subject: String,
    val fingerprint: String,
    val isChanged: Boolean
) : CertificateException(
    "FTP server certificate of $host:$port is not trusted ($subject, SHA-256 $fingerprint)" +
        if (isChanged) "; it differs from the one accepted before" else ""
)

/** Certificates the user accepted, by server, kept as SHA-256 fingerprints. */
object FtpTrustedCertificates {
    private const val PREFERENCES_NAME = "ftp_trusted_certificates"

    private val preferences
        get() = application.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    private fun key(host: String, port: Int) = "${host.lowercase()}:$port"

    fun get(host: String, port: Int): String? = preferences.getString(key(host, port), null)

    fun put(host: String, port: Int, fingerprint: String) {
        preferences.edit().putString(key(host, port), fingerprint).apply()
    }

    fun remove(host: String, port: Int) {
        preferences.edit().remove(key(host, port)).apply()
    }

    /** "host:port" to fingerprint, for every accepted server. */
    fun all(): Map<String, String> =
        preferences.all.mapNotNull { (key, value) -> (value as? String)?.let { key to it } }
            .sortedBy { it.first }.toMap()

    fun removeKeys(keys: Collection<String>) {
        preferences.edit().apply { keys.forEach { remove(it) } }.apply()
    }
}

/**
 * Accepts what the system trusts, and otherwise only the certificate the user accepted for this
 * server before, so a changed certificate is stopped.
 */
class FtpTrustManager(private val host: String, private val port: Int) : X509TrustManager {
    private val system: X509TrustManager? = try {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        factory.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
    } catch (e: Exception) {
        null
    }

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
        throw CertificateException("Not supported")
    }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        try {
            system?.checkServerTrusted(chain, authType)
                ?: throw CertificateException("No system trust manager")
            return
        } catch (e: CertificateException) {
            if (chain.isEmpty()) {
                throw e
            }
        }
        val leaf = chain[0]
        val fingerprint = fingerprint(leaf)
        val trusted = FtpTrustedCertificates.get(host, port)
        if (trusted == fingerprint) {
            return
        }
        throw UntrustedCertificateException(
            host, port, leaf.subjectX500Principal.name, fingerprint, trusted != null
        )
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> =
        system?.acceptedIssuers ?: emptyArray()

    companion object {
        fun fingerprint(certificate: X509Certificate): String =
            MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
                .joinToString(":") { "%02X".format(it) }
    }
}

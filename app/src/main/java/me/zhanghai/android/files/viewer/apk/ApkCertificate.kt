package me.zhanghai.android.files.viewer.apk

import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.zip.ZipFile

// Reading certificates and files of an APK. Nothing here depends on Android.

class CertificateInfo(
    val subject: String,
    val issuer: String,
    val notBefore: Long,
    val notAfter: Long,
    val algorithm: String,
    val sha256: String,
    val sha1: String,
    val md5: String
)

fun fingerprint(algorithm: String, bytes: ByteArray): String =
    MessageDigest.getInstance(algorithm).digest(bytes)
        .joinToString(":") { "%02X".format(it.toInt() and 0xFF) }

/** Reads the certificate that signs an app, as Android hands it over. Null if it isn't X.509. */
fun readCertificate(encoded: ByteArray): CertificateInfo? =
    try {
        val certificate = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(encoded)) as X509Certificate
        CertificateInfo(
            certificate.subjectX500Principal.name, certificate.issuerX500Principal.name,
            certificate.notBefore.time, certificate.notAfter.time, certificate.sigAlgName,
            fingerprint("SHA-256", certificate.encoded), fingerprint("SHA-1", certificate.encoded),
            fingerprint("MD5", certificate.encoded)
        )
    } catch (e: Exception) {
        null
    }

/** The kinds of processors that an app brings its own code for, in the folder lib of the file. */
fun nativeAbis(apk: File): List<String> =
    try {
        ZipFile(apk).use { zip ->
            zip.entries().asSequence()
                .map { it.name }
                .filter { it.startsWith("lib/") && it.count { c -> c == '/' } >= 2 }
                .map { it.split('/')[1] }
                .distinct()
                .sorted()
                .toList()
        }
    } catch (e: Exception) {
        emptyList()
    }

fun fileSha256(file: File, checkCancelled: () -> Unit = {}): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(256 * 1024)
        while (true) {
            checkCancelled()
            val count = input.read(buffer)
            if (count < 0) {
                break
            }
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
}

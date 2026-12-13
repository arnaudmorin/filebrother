package fr.filebrother.data.net

import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.text.DateFormat
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** Thrown by [PinnedTrustManager] when the server presents a different certificate. */
class PinMismatchException(val presentedSha256: String) :
    CertificateException("Server certificate changed (now $presentedSha256)")

fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02X".format(it) }

/** "AB12CD..." -> "AB:12:CD:..." */
fun formatFingerprint(hex: String): String = hex.chunked(2).joinToString(":")

/**
 * Trusts exactly one certificate: the leaf whose SHA-256 (over its DER encoding)
 * matches the pin the user accepted on first connect. Because the leaf itself is
 * pinned, hostname verification adds nothing and is skipped, which lets the
 * server be reached by IP, LAN name or dynamic DNS alike.
 */
class PinnedTrustManager(private val pinSha256: String) : X509TrustManager {
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("No certificate")
        val fp = sha256Hex(leaf.encoded)
        if (!fp.equals(pinSha256, ignoreCase = true)) throw PinMismatchException(fp)
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        throw CertificateException("Client certificates not supported")

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

/** Accepts any certificate but remembers it; used only for the first-connect probe. */
private class CapturingTrustManager : X509TrustManager {
    @Volatile var captured: X509Certificate? = null
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        captured = chain?.firstOrNull()
    }
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        throw CertificateException("Client certificates not supported")
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

private fun OkHttpClient.Builder.trusting(tm: X509TrustManager): OkHttpClient.Builder {
    val ctx = SSLContext.getInstance("TLS")
    ctx.init(null, arrayOf(tm), SecureRandom())
    return sslSocketFactory(ctx.socketFactory, tm).hostnameVerifier { _, _ -> true }
}

fun pinnedClientBuilder(pinSha256: String): OkHttpClient.Builder =
    OkHttpClient.Builder()
        .trusting(PinnedTrustManager(pinSha256))
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)

data class ServerCert(
    val sha256: String,
    val subject: String,
    val issuer: String,
    val validFrom: String,
    val validUntil: String,
    val selfSigned: Boolean,
)

/**
 * Connects to [baseUrl], records the certificate it presents and checks that it
 * is a FileBrother server. Nothing secret is sent.
 */
fun probeCertificate(baseUrl: String): ServerCert {
    val tm = CapturingTrustManager()
    val client = OkHttpClient.Builder()
        .trusting(tm)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
    client.newCall(Request.Builder().url("$baseUrl/api/info").build()).execute().use { resp ->
        val body = resp.body?.string().orEmpty()
        if (!resp.isSuccessful || !body.contains("FileBrother")) {
            throw ApiException(resp.code, "This doesn't look like a FileBrother server")
        }
    }
    val cert = tm.captured ?: throw CertificateException("Server sent no certificate")
    val df = DateFormat.getDateInstance(DateFormat.MEDIUM)
    return ServerCert(
        sha256 = sha256Hex(cert.encoded),
        subject = cert.subjectX500Principal.name,
        issuer = cert.issuerX500Principal.name,
        validFrom = df.format(cert.notBefore),
        validUntil = df.format(cert.notAfter),
        selfSigned = cert.subjectX500Principal == cert.issuerX500Principal,
    )
}

/** Walks the cause chain looking for a pin mismatch. */
fun Throwable.findPinMismatch(): PinMismatchException? {
    var t: Throwable? = this
    while (t != null) {
        if (t is PinMismatchException) return t
        t.suppressed.forEach { s -> s.findPinMismatch()?.let { return it } }
        t = t.cause
    }
    return null
}

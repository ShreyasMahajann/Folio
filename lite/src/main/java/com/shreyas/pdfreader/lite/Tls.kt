package com.shreyas.pdfreader.lite

import android.content.Context
import org.conscrypt.Conscrypt
import java.net.HttpURLConnection
import java.net.URL
import java.security.cert.CertPathValidator
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** Modern TLS for Android 4.0, which itself knows only TLS 1.0. Web servers refuse that. */
class Tls private constructor(context: Context) {

    private val roots: Set<TrustAnchor> = context.resources.openRawResource(R.raw.roots).use { file ->
        CertificateFactory.getInstance("X.509").generateCertificates(file)
            .map { TrustAnchor(it as X509Certificate, null) }.toSet()
    }
    private val sockets = SSLContext.getInstance("TLS", Conscrypt.newProvider())
        .apply { init(null, arrayOf(Trust()), null) }.socketFactory

    /** @param address must be https */
    fun connect(address: String): HttpsURLConnection =
        (URL(address).openConnection() as HttpsURLConnection).apply { sslSocketFactory = sockets }

    /** Checks the website against the root certificates in the app: those of the tablet are from 2012. */
    private inner class Trust : X509TrustManager {
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

        override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) = throw CertificateException()

        override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) {
            // The chain ends at the first certificate that one of the roots signed. Servers can send more.
            val names = roots.map { it.trustedCert.subjectX500Principal }
            val end = chain.indexOfFirst { it.issuerX500Principal in names }
            if (end < 0) throw CertificateException("unknown root")
            try {
                val path = CertificateFactory.getInstance("X.509").generateCertPath(chain.take(end + 1))
                CertPathValidator.getInstance("PKIX").validate(path, PKIXParameters(roots).apply {
                    isRevocationEnabled = false
                    date = today()
                })
            } catch (e: Exception) {
                throw CertificateException(e)
            }
        }
    }

    // An empty battery sets the clock of the tablet back to 1970, and then no certificate is valid.
    private fun today(): Date {
        val now = System.currentTimeMillis()
        if (now > BUILT) return Date(now)
        val connection = URL("http://www.google.com/generate_204").openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            return Date(maxOf(connection.date, BUILT))
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val BUILT = 1_797_900_000_000L  // December 2026
        private var instance: Tls? = null

        @Synchronized
        fun get(context: Context) = instance ?: Tls(context.applicationContext).also { instance = it }
    }
}

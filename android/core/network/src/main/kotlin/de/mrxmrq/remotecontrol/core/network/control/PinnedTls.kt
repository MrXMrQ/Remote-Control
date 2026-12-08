package de.mrxmrq.remotecontrol.core.network.control

import de.mrxmrq.remotecontrol.core.crypto.DeviceIdentity
import de.mrxmrq.remotecontrol.core.crypto.fingerprint
import java.net.Socket
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

/**
 * TLS 1.3 client that trusts exactly one host certificate, identified by its `fp`.
 * No chain or hostname checks: trust comes from pairing, see docs/PROTOCOL.md (TLS).
 * Presents [identity] as client certificate; without one the host treats the app as not paired.
 */
internal class PinnedTls(hostFp: ByteArray, identity: DeviceIdentity?) {
    private val trustManager = PinnedTrustManager(hostFp)

    val socketFactory: SSLSocketFactory = SSLContext.getInstance("TLSv1.3").run {
        init(arrayOf(IdentityKeyManager(identity)), arrayOf(trustManager), null)
        socketFactory
    }

    /** True once the host presented the pinned certificate. */
    val hostVerified: Boolean get() = trustManager.verified
}

private class PinnedTrustManager(private val hostFp: ByteArray) : X509ExtendedTrustManager() {
    @Volatile
    var verified = false
        private set

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("Host sent no certificate")
        if (!MessageDigest.isEqual(fingerprint(leaf.encoded), hostFp)) {
            throw CertificateException("Host certificate does not match the expected fingerprint")
        }
        verified = true
    }

    override fun checkServerTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
        socket: Socket?
    ) = checkServerTrusted(chain, authType)

    override fun checkServerTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
        engine: SSLEngine?
    ) = checkServerTrusted(chain, authType)

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?): Unit =
        throw CertificateException("Client mode only")

    override fun checkClientTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
        socket: Socket?
    ): Unit = throw CertificateException("Client mode only")

    override fun checkClientTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
        engine: SSLEngine?
    ): Unit = throw CertificateException("Client mode only")

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

private class IdentityKeyManager(private val identity: DeviceIdentity?) : X509ExtendedKeyManager() {
    private val alias = if (identity != null) ALIAS else null

    override fun chooseClientAlias(
        keyType: Array<out String>?,
        issuers: Array<out Principal>?,
        socket: Socket?
    ): String? = alias

    override fun chooseEngineClientAlias(
        keyType: Array<out String>?,
        issuers: Array<out Principal>?,
        engine: SSLEngine?
    ): String? = alias

    override fun getClientAliases(
        keyType: String?,
        issuers: Array<out Principal>?
    ): Array<String>? = alias?.let { arrayOf(it) }

    override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
        identity?.takeIf { alias == ALIAS }?.let { arrayOf(it.certificate) }

    override fun getPrivateKey(alias: String?): PrivateKey? = identity?.takeIf {
        alias == ALIAS
    }?.privateKey

    override fun chooseServerAlias(
        keyType: String?,
        issuers: Array<out Principal>?,
        socket: Socket?
    ): String? = null

    override fun getServerAliases(
        keyType: String?,
        issuers: Array<out Principal>?
    ): Array<String>? = null

    private companion object {
        const val ALIAS = "device"
    }
}

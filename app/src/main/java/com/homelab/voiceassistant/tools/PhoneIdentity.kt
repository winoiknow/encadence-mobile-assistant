package com.homelab.voiceassistant.tools

import java.net.Socket
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.PublicKey
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/** The key and certificate this phone proves itself with (mTLS). Methods may block; call them off the main thread. */
interface PhoneIdentity {
    /** For connections that present the certificate, or null if there is none that's valid now. */
    fun tls(): ClientTls?

    /** Make a new key, and return the certificate request for it. The current certificate stays in use. */
    fun newRequest(): String

    /** Switch to the certificate issued for the latest [newRequest]. */
    fun install(chainPem: String)
}

/** How servers are trusted doesn't change: the phone's usual authorities. */
class ClientTls(
    key: PrivateKey,
    chain: List<X509Certificate>,
    val trust: X509TrustManager = systemTrust(),
) {
    val sockets: SSLSocketFactory = SSLContext.getInstance("TLS")
        .apply { init(arrayOf(OneKey(key, chain.toTypedArray())), arrayOf(trust), null) }.socketFactory

    /** Always offers the one certificate, whichever authorities the server says it accepts. */
    private class OneKey(private val key: PrivateKey, private val chain: Array<X509Certificate>) : X509ExtendedKeyManager() {
        override fun chooseClientAlias(types: Array<String>?, issuers: Array<Principal>?, socket: Socket?) = ALIAS
        override fun chooseEngineClientAlias(types: Array<String>?, issuers: Array<Principal>?, engine: SSLEngine?) = ALIAS
        override fun getClientAliases(type: String?, issuers: Array<Principal>?) = arrayOf(ALIAS)
        override fun getCertificateChain(alias: String?) = chain
        override fun getPrivateKey(alias: String?) = key
        override fun getServerAliases(type: String?, issuers: Array<Principal>?): Array<String>? = null
        override fun chooseServerAlias(type: String?, issuers: Array<Principal>?, socket: Socket?): String? = null
    }

    private companion object {
        const val ALIAS = "phone"
        fun systemTrust() = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(null as KeyStore?) }.trustManagers.filterIsInstance<X509TrustManager>().first()
    }
}

/** A PKCS #10 request with no name, since the server decides it. Android has no public class for this. */
object CertificateRequest {
    private const val SEQUENCE = 0x30
    private val VERSION = byteArrayOf(2, 1, 0)
    private val NO_NAME = byteArrayOf(SEQUENCE.toByte(), 0)
    private val NO_ATTRIBUTES = byteArrayOf(0xA0.toByte(), 0)
    private val ECDSA_WITH_SHA256 = der(SEQUENCE, byteArrayOf(6, 8, 0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 4, 3, 2))

    /** [sign] is SHA256withECDSA. */
    fun pem(key: PublicKey, sign: (ByteArray) -> ByteArray): String {
        val info = der(SEQUENCE, VERSION + NO_NAME + key.encoded + NO_ATTRIBUTES)
        val request = der(SEQUENCE, info + ECDSA_WITH_SHA256 + der(3, byteArrayOf(0) + sign(info)))
        val lines = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(request)
        return "-----BEGIN CERTIFICATE REQUEST-----\n$lines\n-----END CERTIFICATE REQUEST-----\n"
    }

    private fun der(tag: Int, content: ByteArray): ByteArray {
        val n = content.size
        val length = when {
            n < 0x80 -> byteArrayOf(n.toByte())
            n < 0x100 -> byteArrayOf(0x81.toByte(), n.toByte())
            else -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
        }
        return byteArrayOf(tag.toByte()) + length + content
    }
}

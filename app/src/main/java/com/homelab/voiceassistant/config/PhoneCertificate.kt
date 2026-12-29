package com.homelab.voiceassistant.config

import android.content.Context
import android.net.http.SslCertificate
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.util.Log
import com.homelab.voiceassistant.tools.CertificateRequest
import com.homelab.voiceassistant.tools.ClientTls
import com.homelab.voiceassistant.tools.PhoneIdentity
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date

/**
 * This phone's certificate for the tools server. Its key is made in the phone's secure hardware and can't
 * be copied out. It works without unlocking the phone, because the connection must also come back while
 * it's locked.
 */
class PhoneCertificate(context: Context) : PhoneIdentity {
    private val prefs = context.applicationContext.getSharedPreferences("phone_certificate", Context.MODE_PRIVATE)
    private val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private var tls: ClientTls? = null

    private val current: String? get() = prefs.getString("alias", null)
    private val next: String get() = ALIASES.first { it != current }

    private fun leaf(): X509Certificate? = current?.let { store.getCertificate(it) as? X509Certificate }

    /** What an admin needs to find this certificate at the CA. */
    class Details(val name: String, val serial: String, val issuer: String, val expires: Date)

    @Synchronized fun details(): Details? = leaf()?.let {
        val names = SslCertificate(it)
        Details(names.issuedTo.cName, it.serialNumber.toString(16), names.issuedBy.cName, it.notAfter)
    }

    @Synchronized override fun tls(): ClientTls? {
        val now = Date()
        // Never present an expired one: the server's proxy would refuse everything, even pairing.
        if (leaf()?.let { now >= it.notBefore && now.time < it.notAfter.time - MARGIN_MS } != true) return null
        tls?.let { return it }
        val alias = current!!
        return ClientTls(key(alias), store.getCertificateChain(alias).map { it as X509Certificate }).also { tls = it }
    }

    @Synchronized override fun newRequest(): String {
        val alias = next
        val public = try {
            generate(alias, strongBox = true)
        } catch (e: StrongBoxUnavailableException) {
            Log.i(TAG, "no separate security chip; using the processor's secure area")
            generate(alias, strongBox = false)
        }
        return CertificateRequest.pem(public) { data ->
            Signature.getInstance("SHA256withECDSA").run { initSign(key(alias)); update(data); sign() }
        }
    }

    @Synchronized override fun install(chainPem: String) {
        val chain = CertificateFactory.getInstance("X.509").generateCertificates(chainPem.byteInputStream())
            .map { it as X509Certificate }
        val alias = next
        check(chain.isNotEmpty() && chain[0].publicKey == store.getCertificate(alias)?.publicKey) { "it's for another key" }
        store.setKeyEntry(alias, key(alias), null, chain.toTypedArray())
        val old = current
        check(prefs.edit().putString("alias", alias).commit()) { "couldn't save" }
        tls = null
        old?.let(store::deleteEntry)
    }

    /** For a new pairing: certificates belong to one. */
    @Synchronized fun forget() {
        prefs.edit().clear().commit()
        tls = null
        ALIASES.forEach { runCatching { store.deleteEntry(it) } }
    }

    private fun key(alias: String) = store.getKey(alias, null) as PrivateKey

    private fun generate(alias: String, strongBox: Boolean) =
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
            initialize(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    // TLS hashes first and then signs, which is DIGEST_NONE.
                    .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE)
                    .setIsStrongBoxBacked(strongBox)
                    .build(),
            )
            generateKeyPair().public
        }

    private companion object {
        const val TAG = "PhoneCertificate"
        const val MARGIN_MS = 60_000L
        val ALIASES = listOf("phone-certificate-a", "phone-certificate-b")
    }
}

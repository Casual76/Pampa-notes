package dev.pampa.pampanotes.core.quaderno.transfer

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.net.Socket
import java.security.AlgorithmParameters
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.util.Date
import java.util.UUID
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal

/**
 * Q9b/T12 only. One side per test APK installation. The harness must deliver the other
 * side's exact DER through its trusted lab channel and call remove() on both AVDs.
 */
internal class PeerTestIdentity(run: UUID, side: String) {
  init {
    require(side == "a" || side == "b")
  }

  private val alias = "qn-t12-$run-$side"
  private val subject = X500Principal("CN=$alias")
  private val opposite = X500Principal("CN=qn-t12-$run-${if (side == "a") "b" else "a"}")

  // AndroidKeyStore generation replaces an existing alias. Serialize all instances in this runner.
  fun create(): ByteArray = synchronized(lock) {
    val store = testStore()
    check(!store.containsAlias(alias)) { "T12 identity already exists" }
    val now = System.currentTimeMillis()
    val end = Date(now + 2 * 60 * 60_000L)
    val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
      .setAlgorithmParameterSpec(ECGenParameterSpec(CURVE))
      // Conscrypt signs a precomputed TLS digest. Android signs the certificate with SHA-256.
      .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)
      .setCertificateSubject(subject)
      .setCertificateNotBefore(Date(now - 5 * 60_000L))
      .setCertificateNotAfter(end)
      .setKeyValidityEnd(end)
      .build()
    val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE)
    generator.initialize(spec)
    val generated = generator.generateKeyPair()
    try {
      val certificate = ownedEntry(store).certificate as X509Certificate
      check(certificate.publicKey.encoded.contentEquals(generated.public.encoded))
      certificate.checkValidity()
      certificate.encoded
    } catch (failure: Exception) {
      runCatching { remove() }.exceptionOrNull()?.let(failure::addSuppressed)
      throw failure
    }
  }

  fun context(peerCertificate: ByteArray): SSLContext = synchronized(lock) {
    val store = testStore()
    val peer = decodePeer(peerCertificate)
    val entry = ownedEntry(store)
    val local = entry.certificate as X509Certificate
    local.checkValidity()
    if (peer.publicKey.encoded.contentEquals(local.publicKey.encoded)) {
      throw CertificateException("T12 sides must have distinct keys")
    }
    SSLContext.getInstance("TLSv1.2").apply {
      init(arrayOf(OnlyKey(alias, entry.privateKey, local)), arrayOf(OnlyPeer(peer)), null)
    }
  }

  fun remove() = synchronized(lock) {
    val store = testStore()
    if (store.containsAlias(alias)) {
      ownedEntry(store) // A matching expired test identity can still be cleaned up.
      store.deleteEntry(alias)
      check(!store.containsAlias(alias))
    }
  }

  private fun testStore(): KeyStore {
    val runner = InstrumentationRegistry.getInstrumentation()
    check(runner.context.packageName == TEST_PACKAGE && runner.targetContext.packageName == TEST_PACKAGE)
    return KeyStore.getInstance(STORE).apply { load(null) }
  }

  private fun ownedEntry(store: KeyStore): KeyStore.PrivateKeyEntry {
    val entry = checkNotNull(store.getEntry(alias, null) as? KeyStore.PrivateKeyEntry)
    val certificate = checkNotNull(entry.certificateChain.singleOrNull() as? X509Certificate)
    verifyIdentity(certificate, subject)
    val info = KeyFactory.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE)
      .getKeySpec(entry.privateKey, KeyInfo::class.java)
    check(info.keystoreAlias == alias && info.origin == KeyProperties.ORIGIN_GENERATED && info.keySize == 256)
    return entry
  }

  private fun decodePeer(bytes: ByteArray): X509Certificate {
    if (bytes.size !in 1..4096) throw CertificateException("Invalid T12 certificate size")
    val der = bytes.copyOf()
    val input = ByteArrayInputStream(der)
    val peer = CertificateFactory.getInstance("X.509").generateCertificate(input) as? X509Certificate
      ?: throw CertificateException("Missing T12 certificate")
    if (input.available() != 0 || !der.contentEquals(peer.encoded)) {
      throw CertificateException("Expected one DER certificate")
    }
    verifyIdentity(peer, opposite)
    peer.checkValidity()
    return peer
  }

  private fun verifyIdentity(certificate: X509Certificate, expected: X500Principal) {
    val params = (certificate.publicKey as? ECPublicKey)?.params
    if (certificate.subjectX500Principal.name != expected.name ||
      certificate.issuerX500Principal.name != expected.name ||
      certificate.sigAlgOID != SHA256_ECDSA || certificate.basicConstraints != -1 ||
      certificate.hasUnsupportedCriticalExtension() || params == null ||
      params.curve != p256.curve || params.generator != p256.generator ||
      params.order != p256.order || params.cofactor != p256.cofactor) {
      throw CertificateException("Unexpected T12 identity")
    }
    try {
      certificate.verify(certificate.publicKey)
    } catch (failure: GeneralSecurityException) {
      throw CertificateException("Invalid T12 self-signature", failure)
    }
  }

  // The name binds the pairing to a run and side. The entire certificate pins the TLS peer.
  private class OnlyPeer(private val peer: X509Certificate) : X509TrustManager {
    override fun getAcceptedIssuers() = arrayOf(peer)
    override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = verify(chain, authType)
    override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) = verify(chain, authType)

    private fun verify(chain: Array<out X509Certificate>, authType: String) {
      if (authType.isEmpty() || chain.size != 1 || !peer.encoded.contentEquals(chain[0].encoded)) {
        throw CertificateException("Unpaired T12 peer")
      }
      peer.checkValidity()
    }
  }

  // Never pass the whole AndroidKeyStore to a key manager factory or resolve an alias from JSSE.
  private class OnlyKey(
    private val name: String,
    private val key: PrivateKey,
    private val certificate: X509Certificate,
  ) : X509ExtendedKeyManager() {
    override fun getPrivateKey(alias: String?) = key.takeIf { alias == name }
    override fun getCertificateChain(alias: String?) = if (alias == name) arrayOf(certificate) else null

    private fun select(type: String?, issuers: Array<out Principal>?): String? =
      name.takeIf { type == "EC" && (issuers.isNullOrEmpty() || issuers.any { it == certificate.issuerX500Principal }) }

    override fun getClientAliases(type: String?, issuers: Array<out Principal>?) =
      select(type, issuers)?.let { arrayOf(it) }

    override fun getServerAliases(type: String?, issuers: Array<out Principal>?) =
      getClientAliases(type, issuers)

    override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) =
      types?.firstNotNullOfOrNull { select(it, issuers) }

    override fun chooseServerAlias(type: String?, issuers: Array<out Principal>?, socket: Socket?) =
      select(type, issuers)

    override fun chooseEngineClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) =
      chooseClientAlias(types, issuers, null)

    override fun chooseEngineServerAlias(type: String?, issuers: Array<out Principal>?, engine: SSLEngine?) =
      select(type, issuers)
  }

  private companion object {
    const val TEST_PACKAGE = "dev.pampa.pampanotes.core.test"
    const val STORE = "AndroidKeyStore"
    const val CURVE = "secp256r1"
    const val SHA256_ECDSA = "1.2.840.10045.4.3.2"
    val lock = Any()
    val p256: ECParameterSpec by lazy {
      AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec(CURVE)) }
        .getParameterSpec(ECParameterSpec::class.java)
    }
  }
}

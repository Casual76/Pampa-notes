package dev.pampa.pampanotes.core.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import dev.antigravity.fluidengine.ai.keys.AiKeyStore
import dev.antigravity.fluidengine.ai.keys.SecretCipher
import dev.antigravity.fluidengine.ai.net.AiHttp
import dev.antigravity.fluidengine.ai.provider.ChatProvider
import dev.antigravity.fluidengine.ai.provider.ModelCatalogue
import dev.antigravity.fluidengine.ai.provider.ModelInfo
import dev.antigravity.fluidengine.ai.provider.ModelKind
import dev.antigravity.fluidengine.vault.VaultException
import dev.antigravity.fluidengine.vault.VaultUnavailability
import dev.pampa.pampanotes.core.refinement.RefinementService
import dev.pampa.pampanotes.core.repo.RefinementRepository
import dev.pampa.pampanotes.core.transcription.CloudCredentials
import io.mockk.coEvery
import io.mockk.mockk
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VaultResilienceTest {

  @get:Rule
  val tmp = TemporaryFolder()

  private var storeCounter = 0

  private fun storeWith(scope: CoroutineScope, cipher: SecretCipher, syncCipher: SecretCipher = cipher): PampaSettingsStore {
    val file = File(tmp.root, "pampa_settings_${storeCounter++}.preferences_pb")
    val ds = PreferenceDataStoreFactory.create(scope = scope) { file }
    return PampaSettingsStore(ds, cipher = cipher, syncCipher = syncCipher)
  }

  @Test
  fun endpointToken_returnsNullWhenCipherThrowsVaultUnavailable() = runTest {
    val passthrough = object : SecretCipher {
      override fun encrypt(plain: String): String = "enc:$plain"
      override fun decrypt(blob: String): String = throw VaultException.Unavailable(VaultUnavailability.KeystoreError)
    }
    val store = storeWith(backgroundScope, passthrough)
    store.setEndpointToken("secret-token")

    val result = store.endpointToken()
    assertNull("endpointToken should degrade to null when Keystore is unavailable", result)
  }

  @Test
  fun endpointToken_returnsNullWhenCipherNeedsAuthentication() = runTest {
    val needsAuth = object : SecretCipher {
      override fun encrypt(plain: String): String = "enc:$plain"
      override fun decrypt(blob: String): String = throw VaultException.NeedsAuthentication()
    }
    val store = storeWith(backgroundScope, needsAuth)
    store.setEndpointToken("secret-token")

    assertNull("endpointToken should degrade to null when Keystore needs auth", store.endpointToken())
  }

  @Test
  fun syncToken_returnsNullWhenCipherThrowsVaultUnavailable() = runTest {
    val failingDecrypt = object : SecretCipher {
      override fun encrypt(plain: String): String = "enc:$plain"
      override fun decrypt(blob: String): String = throw VaultException.Unavailable(VaultUnavailability.KeystoreError)
    }
    val store = storeWith(backgroundScope, failingDecrypt)
    store.setSyncToken("sync-secret")

    val result = store.syncToken()
    assertNull("syncToken should degrade to null when Keystore is unavailable", result)
  }

  @Test
  fun applyRemoteEndpoint_returnsFalseAndStaysRetryableWhenTokenEncryptionFails() = runTest {
    val failEncrypt = AtomicBoolean(false)
    val toggleCipher = object : SecretCipher {
      override fun encrypt(plain: String): String {
        if (failEncrypt.get()) throw VaultException.Unavailable(VaultUnavailability.KeystoreError)
        return "enc:$plain"
      }
      override fun decrypt(blob: String): String? = blob.removePrefix("enc:")
    }
    val store = storeWith(backgroundScope, toggleCipher)

    // Existing endpoint + token from a previous account or earlier sync.
    assertTrue(
      store.applyRemoteEndpoint(
        url = "http://10.0.0.5:8765",
        remoteUrl = "",
        name = "Old PC",
        model = "base",
        token = "old-token",
        updatedAt = 500L,
      ),
    )

    // Transient Keystore failure during remote apply must abort cleanly without advancing updatedAt.
    failEncrypt.set(true)
    val failedApply = store.applyRemoteEndpoint(
      url = "http://192.168.1.50:8765/",
      remoteUrl = "https://home.ts.net/",
      name = "Studio PC",
      model = "large-v3",
      token = "remote-token",
      updatedAt = 1_000L,
    )

    assertFalse("applyRemoteEndpoint must return false when token encryption fails", failedApply)
    val afterFail = store.current()
    assertEquals("http://10.0.0.5:8765", afterFail.endpointUrl)
    assertEquals("Old PC", afterFail.endpointName)
    assertEquals(500L, afterFail.endpointUpdatedAt)
    assertEquals("old-token", store.endpointToken())

    // Once the Keystore recovers, retrying the exact same revision succeeds completely.
    failEncrypt.set(false)
    val retryApply = store.applyRemoteEndpoint(
      url = "http://192.168.1.50:8765/",
      remoteUrl = "https://home.ts.net/",
      name = "Studio PC",
      model = "large-v3",
      token = "remote-token",
      updatedAt = 1_000L,
    )

    assertTrue("retry after Keystore recovery must succeed", retryApply)
    val afterRetry = store.current()
    assertEquals("http://192.168.1.50:8765", afterRetry.endpointUrl)
    assertEquals("https://home.ts.net", afterRetry.endpointRemoteUrl)
    assertEquals("Studio PC", afterRetry.endpointName)
    assertEquals(1_000L, afterRetry.endpointUpdatedAt)
    assertEquals("remote-token", store.endpointToken())
  }

  @Test
  fun setSyncToken_delayedEncryptionDoesNotOverwriteLaterServerChange() = runBlocking {
    val encryptStarted = CountDownLatch(1)
    val allowEncrypt = CountDownLatch(1)
    val delayedCipher = object : SecretCipher {
      override fun encrypt(plain: String): String {
        encryptStarted.countDown()
        assertTrue("timed out waiting to release encrypt", allowEncrypt.await(5, TimeUnit.SECONDS))
        return "enc:$plain"
      }
      override fun decrypt(blob: String): String? = blob.removePrefix("enc:")
    }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
      val store = storeWith(scope, cipher = delayedCipher, syncCipher = delayedCipher)
      store.setSyncServerUrl("https://old.example")

      val slowTokenSave = launch(Dispatchers.Default) { store.setSyncToken("old-server-token") }
      assertTrue("encrypt must start", encryptStarted.await(5, TimeUnit.SECONDS))

      val serverChange = launch(Dispatchers.Default) { store.setSyncServerUrl("https://new.example") }
      // Give serverChange time to enqueue on DataStore; if encrypt ran outside edit(), serverChange would
      // already commit and then be clobbered by slowTokenSave.
      Thread.sleep(60)
      allowEncrypt.countDown()

      slowTokenSave.join()
      serverChange.join()

      assertEquals("https://new.example", store.current().syncServerUrl)
      assertNull("in-flight token save must never attach an old token to the new server", store.syncToken())
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun setEndpointToken_delayedEncryptionDoesNotOverwriteLaterClear() = runBlocking {
    val encryptStarted = CountDownLatch(1)
    val allowEncrypt = CountDownLatch(1)
    val delayedCipher = object : SecretCipher {
      override fun encrypt(plain: String): String {
        encryptStarted.countDown()
        assertTrue("timed out waiting to release encrypt", allowEncrypt.await(5, TimeUnit.SECONDS))
        return "enc:$plain"
      }
      override fun decrypt(blob: String): String? = blob.removePrefix("enc:")
    }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
      val store = storeWith(scope, cipher = delayedCipher)

      val slowSave = launch(Dispatchers.Default) { store.setEndpointToken("stale-token") }
      assertTrue("encrypt must start", encryptStarted.await(5, TimeUnit.SECONDS))

      val clear = launch(Dispatchers.Default) { store.setEndpointToken(null) }
      Thread.sleep(60)
      allowEncrypt.countDown()

      slowSave.join()
      clear.join()

      assertNull("a later clear must win over an in-flight token save", store.endpointToken())
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun saveEndpointConfig_isAtomicWhenTokenEncryptionThrows() = runTest {
    val failEncrypt = AtomicBoolean(false)
    val toggleCipher = object : SecretCipher {
      override fun encrypt(plain: String): String {
        if (failEncrypt.get()) throw VaultException.Unavailable(VaultUnavailability.KeystoreError)
        return "enc:$plain"
      }
      override fun decrypt(blob: String): String? = blob.removePrefix("enc:")
    }
    val store = storeWith(backgroundScope, toggleCipher)
    store.saveEndpointConfig(
      url = "http://10.0.0.1:8765",
      remoteUrl = "",
      name = "Existing",
      model = "large-v3",
      token = "good-token",
      replaceToken = true,
    )

    failEncrypt.set(true)
    try {
      store.saveEndpointConfig(
        url = "http://10.0.0.99:8765",
        remoteUrl = "https://other.ts.net",
        name = "",
        model = "large-v3",
        token = "new-token",
        replaceToken = true,
        preferredProvider = TranscriptionProviderId.CUSTOM,
      )
      fail("expected VaultException.Unavailable")
    } catch (_: VaultException.Unavailable) {
      // expected
    }

    val after = store.current()
    assertEquals("http://10.0.0.1:8765", after.endpointUrl)
    assertEquals("Existing", after.endpointName)
    assertEquals("good-token", store.endpointToken())
  }

  @Test
  fun saveSyncConfig_isAtomicWhenTokenEncryptionThrows() = runTest {
    val failEncrypt = AtomicBoolean(false)
    val toggleCipher = object : SecretCipher {
      override fun encrypt(plain: String): String {
        if (failEncrypt.get()) throw VaultException.Unavailable(VaultUnavailability.KeystoreError)
        return "enc:$plain"
      }
      override fun decrypt(blob: String): String? = blob.removePrefix("enc:")
    }
    val store = storeWith(backgroundScope, toggleCipher)
    store.saveSyncConfig(url = "https://sync-a.example", token = "tok-a", deviceName = "Tablet", enable = true)

    failEncrypt.set(true)
    try {
      store.saveSyncConfig(url = "https://sync-b.example", token = "tok-b", deviceName = "Phone", enable = true)
      fail("expected VaultException.Unavailable")
    } catch (_: VaultException.Unavailable) {
      // expected
    }

    val after = store.current()
    assertEquals("https://sync-a.example", after.syncServerUrl)
    assertEquals("Tablet", after.syncDeviceName)
    assertEquals("tok-a", store.syncToken())
  }

  @Test
  fun cloudCredentials_mistralReturnsNullWhenCipherThrowsVaultException() = runTest {
    val keyFile = File(tmp.root, "mistral.key").apply { writeText("v1:sealed") }
    val failingCipher = object : SecretCipher {
      override fun encrypt(plain: String): String = "v1:$plain"
      override fun decrypt(blob: String): String = throw VaultException.Unavailable(VaultUnavailability.KeystoreError)
    }
    val creds = CloudCredentials(file = keyFile, cipher = failingCipher, keys = mockk<AiKeyStore>(relaxed = true))

    assertNull("CloudCredentials.key(mistral) should degrade to null on VaultException", creds.key("mistral"))
  }

  @Test
  fun refinementPreferredModels_excludesRetiredLlama31() {
    assertFalse(
      "llama-3.1-8b-instant was retired by Groq and must not be in PREFERRED_MODELS",
      RefinementService.PREFERRED_MODELS.any { it.equals("llama-3.1-8b-instant", ignoreCase = true) },
    )
    assertNull(
      "pickModel must not return a retired model even if it is the only chat model",
      RefinementService.pickModel(listOf("llama-3.1-8b-instant")),
    )
  }

  @Test
  fun refinementRepository_resolveModel_ignoresPersistedRetiredLlama31() = runTest {
    val provider = mockk<ChatProvider>()
    coEvery { provider.listModels() } returns ModelCatalogue(
      chat = listOf(
        ModelInfo(id = "llama-3.1-8b-instant", displayName = "Retired", kind = ModelKind.CHAT),
        ModelInfo(id = "llama-3.3-70b-versatile", displayName = "Llama 3.3", kind = ModelKind.CHAT),
      ),
      stt = emptyList(),
    )
    val repo = RefinementRepository(
      keys = mockk<AiKeyStore>(relaxed = true),
      http = mockk<AiHttp>(relaxed = true),
      settingsStore = mockk<PampaSettingsStore>(relaxed = true),
    )

    val resolved = repo.resolveModel(provider, PampaSettings(refinementModel = "llama-3.1-8b-instant"))
    assertEquals("llama-3.3-70b-versatile", resolved)
  }
}

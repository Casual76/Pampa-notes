package dev.pampa.pampanotes.core.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.antigravity.fluidengine.ai.keys.SecretCipher
import dev.pampa.pampanotes.core.sync.AccountComputer
import dev.pampa.pampanotes.core.sync.ComputerSync
import dev.pampa.pampanotes.core.sync.SyncApi
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Wave A · le invarianti della sessione del sync e del computer dell'account (B2, B4):
 * - l'uscita da remoto e' una transazione sola, idempotente, e toglie solo quello che e' arrivato dall'account;
 * - la provenienza del token del PC segue il token, non gli indirizzi (con la regola di migrazione);
 * - il rinnovo dopo un 401 e il computer che segue l'account scrivono solo sopra la sessione da cui sono partiti.
 */
class SyncSessionGuardsTest {

  @get:Rule val tmp = TemporaryFolder()

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private var counter = 0

  /** Come il Keystore: lo stesso testo cifrato due volte da' due blob diversi. */
  private val cipher = object : SecretCipher {
    private val nonce = AtomicInteger()
    override fun encrypt(plain: String): String = "enc:${nonce.incrementAndGet()}:$plain"
    override fun decrypt(blob: String): String? = blob.substringAfter(':').substringAfter(':')
  }

  @After fun tearDown() = scope.cancel()

  private fun dataStore(): DataStore<Preferences> {
    val file = File(tmp.root, "settings_${counter++}.preferences_pb")
    return PreferenceDataStoreFactory.create(scope = scope) { file }
  }

  private fun store(ds: DataStore<Preferences> = dataStore()) = PampaSettingsStore(ds, cipher = cipher, syncCipher = cipher)

  private suspend fun PampaSettingsStore.openPampaSession(token: String = "sessione") =
    assertTrue(setSyncPampaSession(token, "pampa:acc_1", "acc_1", "Alessio", "https://sync.example", enable = true))

  private suspend fun PampaSettingsStore.accountComputer(token: String? = "pc-account", updatedAt: Long = 10L) =
    assertTrue(applyRemoteEndpoint("http://192.168.1.2:8765", "http://100.64.0.2:8765", "PC", "", token, updatedAt = updatedAt))

  // --- B4 · rinnovo condizionale ---------------------------------------------------------------

  @Test
  fun refreshedToken_isWrittenOnlyOverTheSameSession() = runBlocking {
    val store = store()
    store.openPampaSession("vecchio")
    val before = store.syncSessionSnapshot()
    assertTrue(store.commitRefreshedSyncSession(before, "nuovo", "pampa:acc_1", "acc_1", "Alessio"))
    assertEquals("nuovo", store.syncToken())
    assertTrue(store.current().syncAuthGeneration > before.generation)
    // La stessa fotografia, una seconda volta: la sessione non e' piu' quella.
    assertFalse(store.commitRefreshedSyncSession(before, "terzo", "pampa:acc_1", "acc_1", "Alessio"))
    assertEquals("nuovo", store.syncToken())
  }

  @Test
  fun refreshedToken_isRefusedAfterLogoutServerChangeDisableOrManualCode() = runBlocking {
    val changes: List<suspend (PampaSettingsStore) -> Unit> = listOf(
      { it.clearSyncSession() },
      { it.saveSyncConfig(url = "https://altro.example") },
      { it.setSyncEnabled(false) },
      { it.setSyncToken("codice-a-mano") },
    )
    for ((index, change) in changes.withIndex()) {
      val store = store()
      store.openPampaSession("vecchio")
      val snapshot = store.syncSessionSnapshot()
      change(store)
      val tokenAfterChange = store.syncToken()
      assertFalse("cambio $index", store.commitRefreshedSyncSession(snapshot, "nuovo", "pampa:acc_1", "acc_1", "Alessio"))
      assertEquals("cambio $index: niente scritto", tokenAfterChange, store.syncToken())
    }
  }

  @Test
  fun snapshot_neverPrintsTheToken() = runBlocking {
    val store = store()
    store.openPampaSession("segretissimo")
    val snapshot = store.syncSessionSnapshot()
    assertFalse(snapshot.toString().contains("segretissimo"))
    assertFalse(store.wipeAccountSession().toString().contains("segretissimo"))
  }

  // --- B2 · uscita da remoto -------------------------------------------------------------------

  @Test
  fun wipe_isOneTransaction_andIdempotent() = runBlocking {
    val store = store()
    store.openPampaSession()
    store.accountComputer()
    store.setArchiveEnabled(true)
    store.setMirrorEnabled(true)
    val generation = store.current().syncAuthGeneration

    val first = store.wipeAccountSession()
    assertTrue(first.clearedSyncSession)
    assertEquals("https://sync.example", first.previousServerUrl)
    assertEquals("sessione", first.previousToken)
    assertTrue(first.revokedComputerSecret)
    assertTrue(first.revokedAccountEndpoint)
    val after = store.current()
    assertFalse(after.syncViaPampa)
    assertFalse(after.syncEnabled)
    assertFalse(after.syncHasToken)
    assertFalse(after.endpointHasToken)
    assertFalse(after.endpointTokenFromAccount)
    assertFalse(after.archiveEnabled)
    assertFalse(after.mirrorEnabled)
    assertEquals("Gli indirizzi restano", "http://192.168.1.2:8765", after.endpointUrl)
    assertTrue(after.syncAuthGeneration > generation)

    val second = store.wipeAccountSession()
    assertFalse(second.clearedSyncSession)
    assertFalse(second.revokedComputerSecret)
    assertFalse(second.revokedAccountEndpoint)
    assertNull(second.previousToken)
    assertTrue("L'epoca cresce anche la seconda volta", store.current().syncAuthGeneration > after.syncAuthGeneration)
  }

  @Test
  fun wipe_withoutPampaSession_stillRevokesTheAccountComputer_butKeepsAManualSyncCode() = runBlocking {
    val store = store()
    // Uscita manuale (o un crash) a meta': il sync e' un codice scritto a mano, il token del PC e' ancora dell'account.
    store.saveSyncConfig(url = "https://mio.server", token = "codice-sync", enable = true)
    store.accountComputer()
    store.setArchiveEnabled(true)
    assertTrue(store.hasOrphanAccountComputer().not()) // c'e' una sessione: non e' un residuo orfano

    val wipe = store.wipeAccountSession()
    assertFalse(wipe.clearedSyncSession)
    assertTrue(wipe.revokedComputerSecret)
    assertEquals("Il codice del sync scritto a mano resta", "codice-sync", store.syncToken())
    assertFalse(store.current().endpointHasToken)
    assertFalse(store.current().archiveEnabled)
  }

  @Test
  fun orphanAccountComputer_isDetectedOnlyWithoutASyncSession() = runBlocking {
    val store = store()
    store.accountComputer()
    assertTrue(store.hasOrphanAccountComputer())
    store.openPampaSession()
    assertFalse(store.hasOrphanAccountComputer())
  }

  // --- B2 · provenienza del token del PC ---------------------------------------------------------

  @Test
  fun tokenProvenance_followsTheToken_notTheAddresses() = runBlocking {
    val store = store()
    store.accountComputer("pc-account")
    assertTrue(store.current().endpointTokenFromAccount)
    // Cambiare il nome a mano rende «mio» l'indirizzo, non il token dell'account.
    store.setEndpoint("http://192.168.1.2:8765", "Il mio PC", "")
    assertFalse(store.current().endpointFromAccount)
    assertTrue(store.current().endpointTokenFromAccount)
    val wipe = store.wipeAccountSession()
    assertTrue(wipe.revokedComputerSecret)
    assertFalse("Gli indirizzi erano diventati miei", wipe.revokedAccountEndpoint)
    assertFalse(store.current().endpointHasToken)

    // Un codice scritto a mano non e' dell'account.
    store.setEndpointToken("manuale")
    assertFalse(store.current().endpointTokenFromAccount)
  }

  @Test
  fun remoteConfigWithoutToken_neverAdoptsAManualToken() = runBlocking {
    val store = store()
    store.setEndpoint("http://192.168.1.3:8765", "PC di casa", "")
    store.setEndpointToken("codice-a-mano")
    store.accountComputer(token = null, updatedAt = store.current().endpointUpdatedAt + 1_000L)
    assertTrue(store.current().endpointFromAccount)
    assertFalse(store.current().endpointTokenFromAccount)
    val wipe = store.wipeAccountSession()
    assertFalse(wipe.revokedComputerSecret)
    assertEquals("codice-a-mano", store.endpointToken())
  }

  @Test
  fun legacyInstall_withAccountAddressesAndToken_isTreatedAsAccountToken() = runBlocking {
    val ds = dataStore()
    ds.edit {
      it[booleanPreferencesKey("endpoint_from_account")] = true
      it[stringPreferencesKey("endpoint_token")] = "enc:0:pc-di-prima"
      it[stringPreferencesKey("endpoint_url")] = "http://192.168.1.2:8765"
    }
    val store = store(ds)
    assertTrue(store.current().endpointTokenFromAccount)
    assertTrue(store.wipeAccountSession().revokedComputerSecret)
    assertNull(store.endpointToken())

    val manual = dataStore()
    manual.edit {
      it[booleanPreferencesKey("endpoint_from_account")] = false
      it[stringPreferencesKey("endpoint_token")] = "enc:0:a-mano"
    }
    assertFalse(store(manual).current().endpointTokenFromAccount)

    // Pre-migrazione fail-closed: se l'installazione e' legata ad Account Pampa (`sync_via_pampa = true`),
    // una vecchia rinomina a mano aveva spento `endpoint_from_account` lasciando il token dell'account.
    val legacyRenamed = dataStore()
    legacyRenamed.edit {
      it[booleanPreferencesKey("sync_via_pampa")] = true
      it[booleanPreferencesKey("endpoint_from_account")] = false
      it[stringPreferencesKey("endpoint_token")] = "enc:0:pc-account-rinominato"
    }
    val legacyStore = store(legacyRenamed)
    assertTrue(legacyStore.current().endpointTokenFromAccount)
    assertTrue(legacyStore.wipeAccountSession().revokedComputerSecret)
    assertNull(legacyStore.endpointToken())
  }

  @Test
  fun setSyncPampaSession_refusesCommitWhenGenerationChangedByConcurrentWipe() = runBlocking {
    val store = store()
    val beforeGen = store.current().syncAuthGeneration
    // Un wipe concorrente fa avanzare l'epoca mentre il login e' in volo.
    store.wipeAccountSession()
    assertFalse(
      store.setSyncPampaSession(
        token = "tardivo",
        ownerId = "pampa:acc_1",
        pampaAccountId = "acc_1",
        accountLabel = "Alessio",
        expectedServerUrl = "https://sync.example",
        enable = true,
        expectedGeneration = beforeGen,
      ),
    )
    assertNull(store.syncToken())
    assertFalse(store.current().syncEnabled)
  }

  @Test
  fun computerSync_pushBranchAbortsIfSessionChangesDuringGet_andMarkSyncedChecksSession() = runBlocking {
    val store = store()
    store.openPampaSession("vecchia")
    store.setEndpoint("http://192.168.1.5:8765", "PC", "")
    store.setEndpointToken("pc-nuovo")
    val session = store.syncSessionSnapshot()
    val api = mockk<SyncApi>()
    coEvery { api.getComputer("https://sync.example", "vecchia") } coAnswers {
      // Un wipe/cambio account avviene mentre la GET e' in volo.
      store.wipeAccountSession()
      null
    }
    val outcome = ComputerSync(api, store).sync(session, "device")
    assertEquals(ComputerSync.Outcome.UNCHANGED, outcome)
    coVerify(exactly = 0) { api.putComputer(any(), any(), any()) }

    // Anche `markEndpointSynced` ignora una risposta della sessione vecchia.
    val localAt = store.current().endpointUpdatedAt
    store.markEndpointSynced(expectedUpdatedAt = localAt, syncedAt = localAt + 50L, expectedSession = session)
    assertTrue("Resta sporco finche' non lo spinge la sessione corrente", store.current().endpointDirty)
  }

  // --- B2 · il computer che segue l'account -----------------------------------------------------

  @Test
  fun remoteEndpoint_isDroppedWhenTheSessionChangedMeanwhile() = runBlocking {
    val store = store()
    store.openPampaSession()
    val snapshot = store.syncSessionSnapshot()
    store.wipeAccountSession()
    assertFalse(
      store.applyRemoteEndpoint("http://192.168.1.9:8765", "", "PC", "", "pc-account", updatedAt = 20L, expectedSession = snapshot),
    )
    assertFalse(store.current().endpointHasToken)
    assertEquals("", store.current().endpointUrl)
  }

  @Test
  fun computerSync_discardsAResponseThatArrivesAfterAWipe() = runBlocking {
    val store = store()
    store.openPampaSession()
    val api = mockk<SyncApi>()
    coEvery { api.getComputer("https://sync.example", "sessione") } coAnswers {
      // L'account esce da remoto mentre la GET e' in volo.
      store.wipeAccountSession()
      AccountComputer(url = "http://192.168.1.9:8765", name = "PC", token = "pc-account", updatedAt = 30L)
    }
    val outcome = ComputerSync(api, store).sync("https://sync.example", "sessione", "device")
    assertEquals(ComputerSync.Outcome.UNCHANGED, outcome)
    assertFalse(store.current().endpointHasToken)
  }

  @Test
  fun computerSync_withCredentialsThatAreNoLongerCurrent_doesNotCallTheNetwork() = runBlocking {
    val store = store()
    store.openPampaSession("nuova")
    val api = mockk<SyncApi>()
    val outcome = ComputerSync(api, store).sync("https://sync.example", "vecchia", "device")
    assertEquals(ComputerSync.Outcome.UNCHANGED, outcome)
    coVerify(exactly = 0) { api.getComputer(any(), any()) }
  }

  @Test
  fun computerSync_appliesWhenTheSessionIsStillTheSame() = runBlocking {
    val store = store()
    store.openPampaSession()
    val api = mockk<SyncApi>()
    coEvery { api.getComputer("https://sync.example", "sessione") } returns
      AccountComputer(url = "http://192.168.1.9:8765", name = "PC", token = "pc-account", updatedAt = 30L)
    assertEquals(ComputerSync.Outcome.APPLIED, ComputerSync(api, store).sync("https://sync.example", "sessione", "device"))
    assertEquals("pc-account", store.endpointToken())
    assertTrue(store.current().endpointTokenFromAccount)
  }

  // --- B4 · errore strutturato e cambio di server ---------------------------------------------------

  @Test
  fun lastSyncErrorKind_isStoredAndClearedOnSuccess() = runBlocking {
    val store = store()
    store.setLastSync(1L, "risposta 401", SyncErrorKind.AUTH)
    assertEquals(SyncErrorKind.AUTH, store.current().lastSyncErrorKind)
    store.setLastSync(2L, "rete giu'")
    assertEquals(SyncErrorKind.OTHER, store.current().lastSyncErrorKind)
    store.setLastSync(3L, "")
    assertNull(store.current().lastSyncErrorKind)
  }

  @Test
  fun saveSyncConfig_reportsTheSessionItRemovedWithTheOldServer() = runBlocking {
    val store = store()
    store.openPampaSession("di-prima")
    val change = store.saveSyncConfig(url = "https://altro.example")
    assertTrue(change.serverChanged)
    assertEquals("https://sync.example", change.removedServerUrl)
    assertEquals("di-prima", change.removedToken)
    assertNull(store.syncToken())
    val same = store.saveSyncConfig(url = "https://altro.example/", deviceName = "Telefono")
    assertFalse(same.serverChanged)
    assertNull(same.removedToken)
  }
}

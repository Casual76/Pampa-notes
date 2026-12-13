package dev.pampa.pampanotes.ui.settings

import kotlinx.coroutines.CancellationException
import dev.pampa.pampanotes.core.sync.SyncApi
import dev.pampa.pampanotes.BuildConfig
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.antigravity.fluidengine.vault.VaultException
import dev.pampa.pampanotes.core.db.SyncDao
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.core.sync.SyncRepository
import dev.pampa.pampanotes.quaderno.InkClipboard
import dev.pampa.pampanotes.work.SyncWorker
import dev.pampa.pampanotes.work.WorkScheduler
import javax.inject.Inject
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** L'esito dell'ultimo giro finito, come l'ha lasciato il worker. */
data class SyncLast(val pushed: Int, val pulled: Int, val deleted: Int, val forked: Int, val rejected: Int, val error: String?, val tooLarge: Int = 0)

/** Stato del tasto «Sincronizza adesso», legato all'ID esatto del giro lanciato dall'utente. */
enum class SyncButtonState {
  IDLE,
  WORKING,
  SUCCEEDED,
  FAILED,
}

data class SyncUiState(
  val enabled: Boolean = false,
  val serverUrl: String = "",
  val hasToken: Boolean = false,
  val deviceName: String = "",
  val deviceId: String = "",
  /** Il nome dell'Account Pampa (o la vecchia email Google) collegato alla sessione di sincronizzazione. */
  val account: String = "",
  /** Vero se la sessione di sincronizzazione attiva e' stata aperta tramite Account Pampa. */
  val syncViaPampa: Boolean = false,
  /** L'indice compilato, che l'accesso con Account Pampa usa se [serverUrl] e' vuoto. */
  val defaultServerUrl: String = BuildConfig.DEFAULT_SYNC_URL,
  val authBusy: Boolean = false,
  val authFailure: PampaSignInFailure? = null,
  val authError: String? = null,
  val saveError: String? = null,
  val lastSyncAt: Long = 0L,
  val lastSyncError: String = "",
  /** Le modifiche locali che aspettano di salire. */
  val pending: Int = 0,
  val running: Boolean = false,
  val buttonState: SyncButtonState = SyncButtonState.IDLE,
  val last: SyncLast? = null,
  /**
   * Il giro si e' fermato: questo telefono ha note sincronizzate con un altro account. La pagina
   * propone [SyncViewModel.adoptAccount] — «portale in questo account» — accanto al rientro.
   */
  val foreignAccount: Boolean = false,
) {
  val configured: Boolean get() = serverUrl.isNotBlank() && hasToken
  val usesCustomServer: Boolean
    get() = serverUrl.isNotBlank() && !AccountSignIn.isOfficialSyncUrl(serverUrl, defaultServerUrl)
  val pampaConnected: Boolean get() = hasToken && syncViaPampa
  val isLegacyGoogleSession: Boolean
    get() = hasToken && account.isNotBlank() && !syncViaPampa && !usesCustomServer

  companion object {
    /**
     * B4 · Salvare [next] cambia davvero il server di [current]: le stesse regole di
     * `PampaSettingsStore.saveSyncConfig` (spazi e barra finale non contano). Un primo indirizzo, scritto
     * quando non ce n'era nessuno, non e' un cambio.
     */
    fun changesServer(current: String, next: String): Boolean {
      val before = current.trim().trimEnd('/')
      val after = next.trim().trimEnd('/')
      return before.isNotEmpty() && after != before
    }
  }
}

/**
 * La pagina Sincronizzazione: dove sta l'indice, con che accesso, e come sta andando.
 *
 * Il giro lo fa un worker e la pagina lo guarda da fuori (`WorkInfo`): un giro partito da qui
 * deve finire anche se la pagina si chiude a meta'.
 */
@HiltViewModel
class SyncViewModel private constructor(
  private val settingsStore: PampaSettingsStore,
  private val scheduler: WorkScheduler,
  private val alignment: dev.pampa.pampanotes.work.AlignmentScheduler,
  private val api: SyncApi,
  private val accountSignIn: AccountSignIn,
  private val repository: SyncRepository,
  sync: SyncDao,
  private val appContext: Context?,
) : ViewModel() {

  @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext appContext: Context,
    settingsStore: PampaSettingsStore,
    scheduler: WorkScheduler,
    alignment: dev.pampa.pampanotes.work.AlignmentScheduler,
    api: SyncApi,
    accountSignIn: AccountSignIn,
    repository: SyncRepository,
    sync: SyncDao,
  ) : this(settingsStore, scheduler, alignment, api, accountSignIn, repository, sync, appContext)

  @androidx.annotation.VisibleForTesting
  internal constructor(
    settingsStore: PampaSettingsStore,
    scheduler: WorkScheduler,
    alignment: dev.pampa.pampanotes.work.AlignmentScheduler,
    api: SyncApi,
    accountSignIn: AccountSignIn,
    repository: SyncRepository,
    sync: SyncDao,
  ) : this(settingsStore, scheduler, alignment, api, accountSignIn, repository, sync, null)

  private val _uiState = MutableStateFlow(SyncUiState())
  val uiState: StateFlow<SyncUiState> = _uiState.asStateFlow()
  private var manualSyncJob: Job? = null

  init {
    viewModelScope.launch {
      settingsStore.settings.collect { s ->
        _uiState.update {
          it.copy(
            enabled = s.syncEnabled, serverUrl = s.syncServerUrl, hasToken = s.syncHasToken,
            deviceName = s.syncDeviceName.ifBlank { android.os.Build.MODEL.orEmpty() }, deviceId = s.syncDeviceId,
            account = s.syncAccount, syncViaPampa = s.syncViaPampa,
            lastSyncAt = s.lastSyncAt, lastSyncError = s.lastSyncError,
          )
        }
      }
    }
    viewModelScope.launch { sync.observeOutboxCount().collect { n -> _uiState.update { it.copy(pending = n) } } }
    viewModelScope.launch { settingsStore.syncForeignOwner.collect { owner -> _uiState.update { it.copy(foreignAccount = owner.isNotBlank()) } } }
    viewModelScope.launch {
      scheduler.observeSync().collect { infos ->
        val running = infos.any { it.state == WorkInfo.State.RUNNING }
        val last = infos.filter { it.state == WorkInfo.State.SUCCEEDED && it.outputData.keyValueMap.isNotEmpty() }
          .maxByOrNull { it.outputData.getInt(SyncWorker.KEY_PUSHED, 0) + it.outputData.getInt(SyncWorker.KEY_PULLED, 0) }
          ?.outputData?.let {
            SyncLast(
              pushed = it.getInt(SyncWorker.KEY_PUSHED, 0), pulled = it.getInt(SyncWorker.KEY_PULLED, 0),
              deleted = it.getInt(SyncWorker.KEY_DELETED, 0), forked = it.getInt(SyncWorker.KEY_FORKED, 0),
              rejected = it.getInt(SyncWorker.KEY_REJECTED, 0), error = it.getString(SyncWorker.KEY_ERROR),
              tooLarge = it.getInt(SyncWorker.KEY_TOO_LARGE, 0),
            )
          }
        _uiState.update { it.copy(running = running, last = last) }
      }
    }
  }

  fun setServerUrl(url: String) = viewModelScope.launch { settingsStore.setSyncServerUrl(url) }
  fun setToken(token: String) = viewModelScope.launch {
    _uiState.update { it.copy(saveError = null) }
    try {
      settingsStore.setSyncToken(token)
    } catch (_: VaultException) {
      _uiState.update { it.copy(saveError = "vault_unavailable") }
    }
  }
  fun setDeviceName(name: String) = viewModelScope.launch { settingsStore.setSyncDeviceName(name) }

  /**
   * Salva atomicamente indirizzo, codice eventuale e nome del dispositivo, segnalando eventuali errori del Keystore.
   *
   * B4 · Passa da [AccountSignIn.applySyncServerConfig], la stessa strada del link `pampanotes://sync`: se
   * l'indirizzo cambia davvero la sessione del server di prima si chiude anche li' **prima** di scrivere quello
   * nuovo, in un contesto che tornare indietro non annulla; poi il sync periodico segue l'accesso che resta.
   * [onSaved] arriva solo a salvataggio fatto.
   */
  fun saveSettings(serverUrl: String, token: String?, deviceName: String, onSaved: () -> Unit = {}) = viewModelScope.launch {
    _uiState.update { it.copy(saveError = null) }
    try {
      accountSignIn.applySyncServerConfig(
        url = serverUrl,
        token = token?.takeIf { it.isNotBlank() },
        deviceName = deviceName,
      )
      onSaved()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: VaultException) {
      _uiState.update { it.copy(saveError = "vault_unavailable") }
    }
  }

  fun setEnabled(enabled: Boolean) {
    viewModelScope.launch {
      settingsStore.setSyncEnabled(enabled)
      scheduler.setPeriodicSync(enabled)
      if (enabled) {
        trackManualSync(scheduler.syncNow(force = true))
      } else {
        manualSyncJob?.cancel()
        manualSyncJob = null
        _uiState.update { it.copy(buttonState = SyncButtonState.IDLE) }
      }
    }
  }

  fun syncNow() {
    trackManualSync(scheduler.syncNow(force = true))
  }

  private fun trackManualSync(workId: UUID) {
    manualSyncJob?.cancel()
    _uiState.update { it.copy(buttonState = SyncButtonState.WORKING) }
    manualSyncJob = viewModelScope.launch {
      scheduler.observeWork(workId).collect { info ->
        val next = when (info?.state) {
          null, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED -> SyncButtonState.WORKING
          // Se WorkManager rimette in coda dopo un tentativo fallito (es. rete caduta), il giro
          // NON e' riuscito: non deve mai mostrare il successo del giro precedente.
          WorkInfo.State.ENQUEUED -> if (info.runAttemptCount > 0) SyncButtonState.FAILED else SyncButtonState.WORKING
          WorkInfo.State.SUCCEEDED -> {
            if (info.outputData.keyValueMap.isEmpty()) SyncButtonState.IDLE
            else if (info.outputData.getString(SyncWorker.KEY_ERROR).isNullOrBlank()) SyncButtonState.SUCCEEDED
            else SyncButtonState.FAILED
          }
          WorkInfo.State.FAILED -> SyncButtonState.FAILED
          WorkInfo.State.CANCELLED -> SyncButtonState.IDLE
        }
        _uiState.update { it.copy(buttonState = next) }
      }
    }
  }

  /**
   * Collega questo dispositivo al Worker tramite Account Pampa ([AccountSignIn]): sessione,
   * sincronizzazione accesa e primo giro gestito dal worker.
   */
  fun signInWithPampa(context: Context) {
    if (!accountSignIn.available || _uiState.value.authBusy) return
    viewModelScope.launch {
      _uiState.update { it.copy(authBusy = true, authFailure = null, authError = null) }
      try {
        accountSignIn.signIn(context, waitForFirstSync = false)
        _uiState.update { it.copy(authBusy = false) }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (pampaError: PampaAccountSignInException) {
        _uiState.update { it.copy(authBusy = false, authFailure = pampaError.failure, authError = pampaError.detail) }
      } catch (error: Exception) {
        _uiState.update { it.copy(authBusy = false, authFailure = null, authError = error.message ?: error::class.java.simpleName) }
      }
    }
  }

  /**
   * «Sono mie, portale in questo account»: le note di qui entrano nell'account con cui si e' entrati
   * adesso, come da un dispositivo nuovo, e parte un giro. Solo da un tocco esplicito, dopo un giro
   * fermato con [SyncUiState.foreignAccount].
   */
  fun adoptAccount() {
    viewModelScope.launch {
      try {
        repository.adoptAccount()
        trackManualSync(scheduler.syncNow(force = true))
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        _uiState.update { it.copy(authError = error.message ?: error::class.java.simpleName) }
      }
    }
  }

  /** Chiude la sessione sul server (se ci arriva) e dimentica il token: da qui la sincronizzazione si ferma. */
  fun signOut() {
    viewModelScope.launch {
      appContext?.let { runCatching { InkClipboard.clear(it) } }
      runCatching { alignment.stopAll() }
      val url = settingsStore.current().syncServerUrl
      val token = settingsStore.syncToken()
      if (url.isNotBlank() && token != null) runCatching { api.logout(url, token) }
      // Chi rientra e' un dispositivo nuovo per il server (SyncRepository.ensureIdentity). L'account
      // di prima (`SyncOwnerId`) invece resta ricordato: e' cosi' che ci si accorge se rientra qualcun altro.
      settingsStore.clearSyncSession()
      scheduler.setPeriodicSync(false)
      manualSyncJob?.cancel()
      manualSyncJob = null
      _uiState.update { it.copy(authFailure = null, authError = null, buttonState = SyncButtonState.IDLE) }
    }
  }
}

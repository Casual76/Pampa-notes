package dev.pampa.pampanotes.ui.more

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.antigravity.fluidengine.foundation.EngineBuild
import dev.pampa.pampanotes.BuildConfig
import dev.pampa.pampanotes.core.db.JobDao
import dev.pampa.pampanotes.core.repo.TranscriptionRepository
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.core.settings.TranscriptionProviderId
import dev.pampa.pampanotes.ui.home.SyncHealth
import dev.pampa.pampanotes.ui.home.SyncOfferState
import dev.pampa.pampanotes.ui.home.observeSyncHealth
import dev.pampa.pampanotes.ui.home.runSyncOffer
import dev.pampa.pampanotes.ui.jobs.actionableFailureCount
import dev.pampa.pampanotes.ui.settings.AccountSignIn
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class MoreUiState(
  val activeJobs: Int = 0,
  /**
   * Wave B · I falliti che la pagina Lavori mostra in vista ([dev.pampa.pampanotes.ui.jobs.actionableFailureCount]):
   * superati, registrazioni mute e sessioni cancellate stanno in cronologia e non accendono il segno.
   */
  val failedJobs: Int = 0,
  val versionName: String = BuildConfig.VERSION_NAME,
  val engineVersion: String = EngineBuild.VERSION,
  /** Chi trascrive adesso, per la riga «Chi trascrive». */
  val provider: TranscriptionProviderId = TranscriptionProviderId.GROQ,
  /** La lingua della trascrizione («auto» o un codice), per la riga «Lingua e vocabolario». */
  val language: String = "auto",
  /** C'e' un computer di casa collegato: la riga lo dice. */
  val hasEndpoint: Boolean = false,
  /** Per la riga dell'account: l'offerta della sincronizzazione a un tocco (Wave A, B4). */
  val sync: SyncHealth = SyncHealth(),
)

/**
 * Wave B · I dati della pagina Altro, che dalla 4.0 e' anche l'indice delle impostazioni (due livelli, non tre):
 * account e sincronizzazione, lavori, e le tre famiglie di impostazioni con lo stato in una parola.
 */
@HiltViewModel
class MoreViewModel @Inject constructor(
  jobs: JobDao,
  transcriptions: TranscriptionRepository,
  private val settingsStore: PampaSettingsStore,
  private val accountSignIn: AccountSignIn,
) : ViewModel() {

  @OptIn(ExperimentalCoroutinesApi::class)
  val uiState: StateFlow<MoreUiState> = combine(
    jobs.observeActiveCount(),
    // Lo stesso criterio di `JobsUiState.actionable`: il segno rosso c'e' solo se in Lavori c'e' un fallimento in vista.
    transcriptions.observeAll().mapLatest { all -> actionableFailureCount(all, transcriptions.failureStandings(all)) }
      .distinctUntilChanged(),
    settingsStore.settings,
    settingsStore.observeSyncHealth(),
  ) { active, failed, settings, sync ->
    MoreUiState(
      activeJobs = active,
      failedJobs = failed,
      provider = settings.transcriptionProvider,
      language = settings.language,
      hasEndpoint = settings.hasEndpoint,
      sync = sync,
    )
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MoreUiState())

  private val _syncOffer = MutableStateFlow(SyncOfferState())

  /** Come sta andando l'accensione della sincronizzazione con un tocco, da qui. */
  val syncOffer: StateFlow<SyncOfferState> = _syncOffer.asStateFlow()

  /** «Nascondi» sull'offerta: non torna, ne' qui ne' nella Home. */
  fun dismissSyncOffer() {
    viewModelScope.launch { settingsStore.setSyncOfferDismissed() }
  }

  /** B4 · La stessa accensione a un tocco della Home ([runSyncOffer]). */
  fun enableSync(context: Context) {
    if (_syncOffer.value.working || !accountSignIn.available) return
    _syncOffer.value = SyncOfferState(working = true)
    viewModelScope.launch { runSyncOffer(accountSignIn, context) { _syncOffer.value = it } }
  }
}

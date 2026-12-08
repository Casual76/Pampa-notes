package dev.pampa.pampanotes.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.core.sync.GuestInfo
import dev.pampa.pampanotes.core.sync.SyncApi
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** L'invito appena creato: il token si vede una volta sola, come una password. */
data class GuestInvite(
  val name: String,
  val token: String,
  /** L'indirizzo del computer che l'amico usera': quello da fuori casa, se c'e'. */
  val computerUrl: String,
)

data class GuestsUiState(
  val loading: Boolean = true,
  /** L'indice in cloud e' configurato: senza, gli ospiti non hanno dove vivere. */
  val configured: Boolean = true,
  /** Il server personale e' configurato: senza, non c'e' un computer da prestare. */
  val hasComputer: Boolean = false,
  val computerUrl: String = "",
  /** L'identificativo canonico per `config.json` del companion (`pampa:acc_...`, `google:...` o email). */
  val owner: String = "",
  /** L'etichetta leggibile del proprietario per il messaggio d'invito (nome Account Pampa o email). */
  val accountLabel: String = "",
  val indexUrl: String = "",
  /**
   * Il computer di casa e' arrivato dall'account (`endpoint_from_account`): conta solo quando il computer non
   * dice da se' se accetta ospiti ([companionGuests]).
   */
  val endpointFromAccount: Boolean = false,
  /**
   * B5 · Quello che dice il computer (`/health` → `guests`): vero se ha gia' `owner` e `index_url` e accetta
   * ospiti, falso se gli mancano, null se non si sa (non risponde, un companion di prima, nessun computer).
   */
  val companionGuests: Boolean? = null,
  val guests: List<GuestInfo> = emptyList(),
  val invite: GuestInvite? = null,
  val busy: Boolean = false,
  val error: String? = null,
) {
  /** B5 · Le due righe di `config.json` per gli ospiti servono a questo computer (vedi [showsCompanionConfig]). */
  val showsCompanionConfig: Boolean get() = showsCompanionConfig(hasComputer, companionGuests, endpointFromAccount)

  companion object {
    /**
     * B5 · Mostrare le istruzioni di `config.json` lo decide il computer: se dice `guests: true` ha gia' `owner`
     * e `index_url` e non c'e' niente da scrivere; se dice `false` mancano, anche se il computer e' arrivato
     * dall'account. Solo quando non lo dice (non risponde, un companion di prima) si ripiega sulla provenienza:
     * un computer collegato a mano probabilmente non le ha.
     */
    fun showsCompanionConfig(hasComputer: Boolean, companionGuests: Boolean?, endpointFromAccount: Boolean): Boolean = when {
      !hasComputer -> false
      companionGuests != null -> !companionGuests
      else -> !endpointFromAccount
    }
  }
}

/**
 * Gli ospiti del computer: chi puo' trascrivere col tuo PC oltre a te.
 *
 * Un ospite e' un nome e un token che il Worker emette e il companion verifica. Qui si crea, si
 * vede quanto ha usato, si revoca. Il token compare una volta sola, nel testo dell'invito.
 */
@HiltViewModel
class GuestsViewModel @Inject constructor(
  private val settingsStore: PampaSettingsStore,
  private val api: SyncApi,
  private val companion: dev.pampa.pampanotes.core.transcription.CompanionSettingsApi,
) : ViewModel() {

  private val _uiState = MutableStateFlow(GuestsUiState())
  val uiState: StateFlow<GuestsUiState> = _uiState.asStateFlow()

  init {
    load()
  }

  private suspend fun server(): Pair<String, String>? {
    val url = settingsStore.current().syncServerUrl.takeIf { it.isNotBlank() } ?: return null
    val token = settingsStore.syncToken() ?: return null
    return url to token
  }

  fun load() {
    viewModelScope.launch {
      val settings = settingsStore.current()
      val computer = settings.endpointRemoteUrl.ifBlank { settings.endpointUrl }
      _uiState.update {
        it.copy(
          loading = true, error = null,
          hasComputer = computer.isNotBlank(), computerUrl = computer,
          owner = settings.syncSessionOwnerId.ifBlank { settings.syncAccount },
          accountLabel = settings.syncAccount.ifBlank { settings.syncSessionOwnerId },
          indexUrl = settings.syncServerUrl,
          endpointFromAccount = settings.endpointFromAccount,
        )
      }
      // B5 · Se le due righe di `config.json` servono lo dice il computer stesso, non da dove e' arrivato.
      if (computer.isNotBlank()) {
        launch {
          val accepts = try {
            companion.acceptsGuests()
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            null
          }
          _uiState.update { it.copy(companionGuests = accepts) }
        }
      } else {
        _uiState.update { it.copy(companionGuests = null) }
      }
      val server = server()
      if (server == null) {
        _uiState.update { it.copy(loading = false, configured = false, guests = emptyList()) }
        return@launch
      }
      try {
        val guests = api.listGuests(server.first, server.second)
        _uiState.update { it.copy(loading = false, configured = true, guests = guests) }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        _uiState.update { it.copy(loading = false, configured = true, error = error.message ?: error::class.java.simpleName) }
      }
    }
  }

  fun invite(name: String) {
    val trimmed = name.trim()
    if (trimmed.isEmpty() || _uiState.value.busy) return
    viewModelScope.launch {
      val (url, token) = server() ?: return@launch
      _uiState.update { it.copy(busy = true, error = null) }
      try {
        val guest = api.createGuest(url, token, trimmed)
        val invite = GuestInvite(name = guest.name, token = guest.token.orEmpty(), computerUrl = _uiState.value.computerUrl)
        _uiState.update { s -> s.copy(busy = false, invite = invite, guests = listOf(guest.copy(token = null)) + s.guests) }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        _uiState.update { it.copy(busy = false, error = error.message ?: error::class.java.simpleName) }
      }
    }
  }

  fun dismissInvite() = _uiState.update { it.copy(invite = null) }

  fun revoke(guestId: String) {
    viewModelScope.launch {
      val (url, token) = server() ?: return@launch
      try {
        api.revokeGuest(url, token, guestId)
        _uiState.update { s -> s.copy(guests = s.guests.filterNot { it.guestId == guestId }, error = null) }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        _uiState.update { it.copy(error = error.message ?: error::class.java.simpleName) }
      }
    }
  }
}

package dev.pampa.pampanotes.ui.settings

import android.content.Context
import android.util.Base64
import androidx.annotation.VisibleForTesting
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.account.TokenResult
import dev.pampa.pampanotes.BuildConfig
import dev.pampa.pampanotes.core.db.NoteDao
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.core.settings.RemoteWipeResult
import dev.pampa.pampanotes.core.settings.SyncConfigChange
import dev.pampa.pampanotes.core.sync.SyncApi
import dev.pampa.pampanotes.core.sync.SyncException
import dev.pampa.pampanotes.core.sync.SyncReport
import dev.pampa.pampanotes.core.sync.SyncRepository
import dev.pampa.pampanotes.core.transcription.ComputerAuth
import dev.pampa.pampanotes.quaderno.InkClipboard
import dev.pampa.pampanotes.work.AlignmentScheduler
import dev.pampa.pampanotes.work.CloudRelayScheduler
import dev.pampa.pampanotes.work.WorkScheduler
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Motivo tipizzato di un accesso Account Pampa non riuscito (localizzato dalla UI). */
enum class PampaSignInFailure {
  SIGNED_OUT,
  NOT_ALLOWED,
  DISCONNECTED,
  OFFLINE,
  UNAVAILABLE,
  CUSTOM_SERVER,
  MIGRATION_CONFLICT,
}

class PampaAccountSignInException(
  val failure: PampaSignInFailure,
  val detail: String? = null,
) : IllegalStateException(detail ?: failure.name)

/**
 * Collegamento alla sincronizzazione cloud tramite **Account Pampa** (`engine-account`): una strada
 * sola dal primo avvio o dalla pagina Sincronizzazione.
 *
 * Chiede allo Store il JWT app (`aud = "notes"`, ambiti `notes.sync`, `notes.share`, `notes.relay`,
 * `notes.computer`), lo presenta a `POST /v1/auth/pampa` sul Worker (allegando l'eventuale sessione
 * precedente per la migrazione trasparente degli utenti `google:<sub>` in `owner_aliases`), salva
 * la sessione durevole del dispositivo, accende il sync periodico e lancia il primo giro.
 */
@Singleton
class AccountSignIn private constructor(
  private val settingsStore: PampaSettingsStore,
  private val api: SyncApi,
  private val repository: SyncRepository,
  private val scheduler: WorkScheduler,
  private val notes: NoteDao,
  private val relayScheduler: CloudRelayScheduler,
  private val alignment: AlignmentScheduler?,
  private val requestToken: suspend (Context, String, Set<String>) -> TokenResult,
  private val readAccountState: suspend (Context) -> AccountState,
  private val isOfficialUrl: (String) -> Boolean,
  private val defaultSyncUrl: String,
  private val computerAuth: ComputerAuth?,
  private val onSessionWiped: () -> Unit = {},
) {
  /** Serializza la sezione critica locale (verifica stato Store + commit/wipe) evitando corse al primo accesso. */
  private val sessionMutex = Mutex()

  @Inject
  constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext appContext: Context,
    settingsStore: PampaSettingsStore,
    api: SyncApi,
    repository: SyncRepository,
    scheduler: WorkScheduler,
    notes: NoteDao,
    relayScheduler: CloudRelayScheduler,
    alignment: AlignmentScheduler,
    computerAuth: ComputerAuth,
  ) : this(
    settingsStore = settingsStore,
    api = api,
    repository = repository,
    scheduler = scheduler,
    notes = notes,
    relayScheduler = relayScheduler,
    alignment = alignment,
    requestToken = { ctx, aud, scopes -> PampaAccount.token(ctx, aud, scopes) },
    readAccountState = { ctx -> PampaAccount.refresh(ctx) },
    isOfficialUrl = { url -> isOfficialSyncUrl(url, BuildConfig.DEFAULT_SYNC_URL) },
    defaultSyncUrl = BuildConfig.DEFAULT_SYNC_URL,
    computerAuth = computerAuth,
    onSessionWiped = { InkClipboard.clear(appContext) },
  )

  @VisibleForTesting
  internal constructor(
    settingsStore: PampaSettingsStore,
    api: SyncApi,
    repository: SyncRepository,
    scheduler: WorkScheduler,
    notes: NoteDao,
    relayScheduler: CloudRelayScheduler,
    requestToken: suspend (Context, String, Set<String>) -> TokenResult,
    readAccountState: suspend (Context) -> AccountState,
    defaultSyncUrl: String = BuildConfig.DEFAULT_SYNC_URL,
    isOfficialUrl: (String) -> Boolean = { url -> isOfficialSyncUrl(url, defaultSyncUrl) },
    computerAuth: ComputerAuth? = null,
  ) : this(
    settingsStore = settingsStore,
    api = api,
    repository = repository,
    scheduler = scheduler,
    notes = notes,
    relayScheduler = relayScheduler,
    alignment = null,
    requestToken = requestToken,
    readAccountState = readAccountState,
    isOfficialUrl = isOfficialUrl,
    defaultSyncUrl = defaultSyncUrl,
    computerAuth = computerAuth,
  )

  /** Com'e' andata: chi e' entrato, e — se si e' aspettato il primo giro — cosa ha portato. */
  data class Result(
    val account: String,
    /** `null` se il giro non si e' aspettato, o se non e' andato: lo rifara' il worker. */
    val report: SyncReport?,
    val notes: Int,
  )

  val available: Boolean get() = isOfficialUrl(defaultSyncUrl)

  /**
   * Collega questo dispositivo al Worker ufficiale tramite il JWT rilasciato da Pampa Store.
   *
   * Per sicurezza il JWT Account Pampa (e un'eventuale sessione precedente) non vengono mai
   * spediti a server personalizzati o su HTTP in chiaro: se l'utente ha configurato un proprio
   * Worker, l'accesso resta con codice manuale.
   *
   * @param waitForFirstSync il primo avvio aspetta il giro, per dire «sono arrivate 42 note» e
   *   per mostrare il computer gia' collegato nel passo dopo; la pagina Sincronizzazione lo lascia
   *   al worker e guarda quello.
   */
  suspend fun signIn(context: Context, waitForFirstSync: Boolean): Result {
    val appContext = context.applicationContext
    val before = settingsStore.current()
    val beforeGeneration = before.syncAuthGeneration
    val configuredUrl = before.syncServerUrl.trim()
    val targetUrl = if (configuredUrl.isBlank()) {
      if (!isOfficialUrl(defaultSyncUrl)) {
        throw PampaAccountSignInException(PampaSignInFailure.CUSTOM_SERVER)
      }
      defaultSyncUrl
    } else {
      if (!isOfficialUrl(configuredUrl)) {
        throw PampaAccountSignInException(PampaSignInFailure.CUSTOM_SERVER)
      }
      configuredUrl
    }

    val tokenResult = requestToken(appContext, AUDIENCE, SCOPES)
    val pampaJwt = when (tokenResult) {
      is TokenResult.Ok -> tokenResult.token
      TokenResult.SignedOut -> throw PampaAccountSignInException(PampaSignInFailure.SIGNED_OUT)
      TokenResult.NotAllowed -> throw PampaAccountSignInException(PampaSignInFailure.NOT_ALLOWED)
      TokenResult.Disconnected -> throw PampaAccountSignInException(PampaSignInFailure.DISCONNECTED)
      TokenResult.Offline -> throw PampaAccountSignInException(PampaSignInFailure.OFFLINE)
      is TokenResult.Unavailable -> throw PampaAccountSignInException(PampaSignInFailure.UNAVAILABLE, tokenResult.reason)
    }
    // L'identificativo esatto dell'Account Pampa che ha firmato questo JWT (mai sfasato da cambi
    // concorrenti nello Store mentre la chiamata di rete e' in volo).
    val jwtSub = extractJwtSub(pampaJwt).orEmpty()

    val settings = settingsStore.current()
    // Lettura atomica in un singolo snapshot DataStore: un token manuale scritto su un server custom
    // concorrente non puo' mai finire nel campo `legacySessionToken` verso il Worker ufficiale.
    val legacySessionToken = settingsStore.legacySyncTokenIfOfficial(isOfficialUrl)
    val login = try {
      api.loginWithPampa(
        baseUrl = targetUrl,
        pampaJwt = pampaJwt,
        deviceId = settingsStore.syncDeviceId(),
        deviceName = settings.syncDeviceName.ifBlank { android.os.Build.MODEL.orEmpty() },
        legacySessionToken = legacySessionToken,
      )
    } catch (syncError: SyncException) {
      if (syncError.code == 409) {
        throw PampaAccountSignInException(PampaSignInFailure.MIGRATION_CONFLICT, syncError.message)
      }
      throw syncError
    }

    var committed = false
    var switchedDuringCommit = false
    var account = ""
    withContext(NonCancellable) {
      sessionMutex.withLock {
        val accountState = runCatching { readAccountState(appContext) }.getOrNull()
        val profile = (accountState as? AccountState.SignedIn)?.profile
        // Se durante il login lo Store e' uscito o e' passato a un altro Account Pampa, revoca subito
        // la sessione appena emessa e annulla il salvataggio invece di associarla all'account sbagliato.
        switchedDuringCommit = when {
          accountState is AccountState.SignedOut -> true
          profile != null && jwtSub.isNotBlank() && profile.id != jwtSub -> true
          else -> false
        }
        if (switchedDuringCommit) return@withLock

        val effectivePampaId = jwtSub.ifBlank { profile?.id.orEmpty() }
        val displayName = profile?.takeIf { jwtSub.isBlank() || it.id == jwtSub }?.displayName?.takeIf { it.isNotBlank() }
        account = displayName ?: login.name ?: login.email ?: login.ownerId

        committed = try {
          settingsStore.setSyncPampaSession(
            token = login.token,
            ownerId = login.ownerId,
            pampaAccountId = effectivePampaId,
            accountLabel = account,
            expectedServerUrl = targetUrl,
            enable = true,
            expectedGeneration = beforeGeneration,
          )
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (error: Exception) {
          revokeQuietly(targetUrl, login.token)
          throw error
        }
        if (committed) {
          // Verifica finale dentro lo stesso lock prima di accendere i worker: se lo Store ha
          // cambiato account proprio durante il commit, revoca subito senza mai lasciare il sync acceso.
          val postCommitState = runCatching { readAccountState(appContext) }.getOrNull()
          val switchedAfterCommit = when (postCommitState) {
            AccountState.SignedOut -> true
            is AccountState.SignedIn -> jwtSub.isNotBlank() && postCommitState.profile.id != jwtSub
            else -> false
          }
          if (switchedAfterCommit) {
            wipeAccountLocalLocked()
            switchedDuringCommit = true
            committed = false
          } else {
            scheduler.setPeriodicSync(true)
          }
        }
      }
      if (switchedDuringCommit || !committed) {
        revokeQuietly(targetUrl, login.token)
      }
    }
    if (switchedDuringCommit) {
      throw PampaAccountSignInException(PampaSignInFailure.SIGNED_OUT)
    }
    if (!committed) {
      // Un server personalizzato o un'uscita/wipe concorrente hanno cambiato lo stato durante il login:
      // la sessione appena emessa e' gia' stata revocata.
      val latestUrl = settingsStore.current().syncServerUrl.trim()
      val reason = if (latestUrl.isNotBlank() && !isOfficialUrl(latestUrl)) {
        PampaSignInFailure.CUSTOM_SERVER
      } else {
        PampaSignInFailure.SIGNED_OUT
      }
      throw PampaAccountSignInException(reason)
    }

    if (!waitForFirstSync) {
      scheduler.syncNow(force = true)
      return Result(account, report = null, notes = notes.count())
    }
    val report = repository.syncNow()
    // Un giro andato male (rete, un archivio enorme interrotto) non fa fallire l'accesso: la
    // sessione c'e', e il worker ci riprova con i suoi tempi.
    if (!report.ok) scheduler.syncNow(force = true)
    else relayScheduler.kick()
    return Result(account, report = report.takeIf { it.ok }, notes = notes.count())
  }

  /**
   * Pulizia locale invocata su uscita da remoto dall'Account Pampa (`PampaAccount.onWiped`) o su
   * cambio/uscita dell'account in Pampa Store. La sessione del sync se ne va solo se era aperta con Account
   * Pampa (un Worker self-hosted con codice manuale non c'entra con lo Store, e le note locali restano).
   *
   * B2 · Non esce presto quando la sessione non e' (piu') Account Pampa: un'uscita manuale, un cambio di
   * server o un crash fra due scritture possono aver lasciato il token del companion arrivato dall'account.
   * Tutto in **una** transazione ([PampaSettingsStore.wipeAccountSession]): sessione del sync, token del PC
   * dell'account (un codice scritto a mano resta), archivio e mirror verso quel computer, epoca della
   * sessione. Poi i lavori dell'archivio e del mirror si fermano — periodici, in coda e al lavoro — il
   * biglietto in memoria si butta sempre ([ComputerAuth.invalidateAll]), e la sessione si chiude anche sul
   * server, al meglio e dopo, cosi' un server lento non tiene aperta qui una sessione gia' revocata.
   *
   * Idempotente: richiamata due volte di fila ripulisce quello che resta e invalida comunque il biglietto.
   *
   * @return quello che c'era da togliere.
   */
  private suspend fun wipeAccountLocalLocked(): RemoteWipeResult {
    val result = settingsStore.wipeAccountSession()
    computerAuth?.invalidateAll()
    runCatching { onSessionWiped() }
    if (result.clearedSyncSession) {
      runCatching { alignment?.stopAll() }
      scheduler.setPeriodicSync(false)
    }
    if (result.stopsComputerWork) scheduler.cancelArchiveAndMirror()
    return result
  }

  private suspend fun revokeWipedSession(wipe: RemoteWipeResult) {
    val previousToken = wipe.previousToken
    if (wipe.clearedSyncSession && wipe.previousServerUrl.isNotBlank() && !previousToken.isNullOrBlank()) {
      revokeQuietly(wipe.previousServerUrl, previousToken)
    }
  }

  suspend fun wipeRemoteSession(): RemoteWipeResult = withContext(NonCancellable) {
    val wipe = sessionMutex.withLock { wipeAccountLocalLocked() }
    revokeWipedSession(wipe)
    wipe
  }

  /**
   * B4 · Il Worker ha rifiutato (401) la sessione aperta con Account Pampa: se ne chiede una nuova in
   * silenzio, con un JWT fresco dallo Store, e la si salva al posto di quella vecchia. Si riprova il
   * giro solo se e' andata.
   *
   * La sessione che ha ricevuto il 401 si fotografa **prima** del login ([PampaSettingsStore.syncSessionSnapshot]:
   * server, account, token, modo, acceso, epoca) e il token nuovo si scrive solo se e' ancora quella
   * ([PampaSettingsStore.commitRefreshedSyncSession], nella stessa transazione). Un'uscita, un cambio di
   * server, la sincronizzazione spenta o un codice scritto a mano nel frattempo vincono: non si scrive
   * niente e la sessione appena aperta si chiude subito sul server.
   *
   * Non fa niente — e torna falso — con un codice scritto a mano, un server personalizzato (il JWT non
   * esce mai dal Worker ufficiale), lo Store uscito o passato a un **altro** Account Pampa (non si cambia
   * account in silenzio: ci pensa [reconcileStoreState]), o se il Worker rifiuta anche il JWT nuovo.
   * Lo stesso `deviceId`: per il server e' lo stesso dispositivo, e il giro non riparte da zero.
   *
   * @param rejectedGeneration l'epoca della sessione che ha preso il 401 ([SyncReport.sessionGeneration]): se
   *   intanto la sessione e' gia' cambiata non si apre niente, e si riprova con quella di adesso.
   * @return vero se c'e' una sessione nuova e vale la pena rifare il giro.
   */
  suspend fun refreshPampaSessionIfNeeded(context: Context, rejectedGeneration: Long? = null): Boolean {
    val snapshot = settingsStore.syncSessionSnapshot()
    if (rejectedGeneration != null && snapshot.generation != rejectedGeneration) {
      // Qualcun altro ha gia' cambiato la sessione dopo il 401: vale la pena riprovare con quella.
      return snapshot.viaPampa && snapshot.enabled && snapshot.hasToken
    }
    if (!snapshot.viaPampa || !snapshot.enabled || !snapshot.hasToken) return false
    val url = snapshot.serverUrl.trim()
    if (url.isEmpty() || !isOfficialUrl(url)) return false
    val pampaJwt = try {
      (requestToken(context.applicationContext, AUDIENCE, SCOPES) as? TokenResult.Ok)?.token
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      null
    } ?: return false
    val jwtSub = extractJwtSub(pampaJwt).orEmpty()
    val expectedAccount = snapshot.pampaAccountId
    if (expectedAccount.isNotBlank() && jwtSub.isNotBlank() && jwtSub != expectedAccount) return false
    val settings = settingsStore.current()
    val login = try {
      api.loginWithPampa(
        baseUrl = url,
        pampaJwt = pampaJwt,
        deviceId = settingsStore.syncDeviceId(),
        deviceName = settings.syncDeviceName.ifBlank { android.os.Build.MODEL.orEmpty() },
      )
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      return false
    }
    val committed = withContext(NonCancellable) {
      val saved = try {
        settingsStore.commitRefreshedSyncSession(
          expected = snapshot,
          token = login.token,
          ownerId = login.ownerId,
          pampaAccountId = jwtSub.ifBlank { expectedAccount },
          accountLabel = settings.syncAccount.ifBlank { login.name ?: login.email ?: login.ownerId },
        )
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        // Keystore / VaultException o errore di scrittura: revoca la sessione appena emessa e lascia
        // al chiamante (SyncWorker) il report originale del 401.
        false
      }
      // La sessione nel frattempo e' cambiata (o non si e' salvata): quella appena aperta non resta viva.
      if (!saved) revokeQuietly(url, login.token)
      saved
    }
    if (!committed) return false
    // Il biglietto per il PC era della sessione di prima.
    computerAuth?.invalidateAll()
    return true
  }

  /**
   * B4 · Cambio della configurazione del sync, la stessa strada per il modulo della pagina Sincronizzazione e
   * per il link `pampanotes://sync` confermato. Tutto in un contesto che la navigazione non annulla:
   *
   * 1. si fotografa la sessione di prima (server e token, in una lettura sola);
   * 2. se il server cambia, la sessione di prima si chiude **prima** di scrivere il nuovo, con un tetto di
   *    tempo breve (un server spento non blocca il cambio);
   * 3. si scrive la configurazione nuova; se nel frattempo un'altra sessione aveva preso il posto di quella
   *    chiusa (un rinnovo), anche lei si chiude sul server;
   * 4. il sync periodico segue: acceso con un accesso valido e la sincronizzazione accesa, spento altrimenti.
   *
   * @throws dev.antigravity.fluidengine.vault.VaultException se il Keystore non cifra il token: niente cambia.
   */
  suspend fun applySyncServerConfig(
    url: String,
    token: String?,
    deviceName: String?,
    enable: Boolean? = null,
  ): SyncConfigChange = withContext(NonCancellable) {
    // B4 · Cifra il nuovo token PRIMA di revocare la sessione sul vecchio server: se il Keystore
    // lancia VaultException, la configurazione locale e la sessione precedente restano intatte.
    val prepared = settingsStore.prepareSyncToken(token?.takeIf { it.isNotBlank() })
    val before = settingsStore.syncSessionSnapshot()
    val changing = SyncUiState.changesServer(before.serverUrl, url)
    val previousToken = before.token
    if (changing && !previousToken.isNullOrBlank()) {
      runCatching { alignment?.stopAll() }
      revokeQuietly(before.serverUrl, previousToken)
    }
    val change = settingsStore.saveSyncConfig(
      url = url,
      deviceName = deviceName,
      enable = enable,
      preparedToken = prepared,
    )
    val removed = change.removedToken
    if (change.serverChanged && !removed.isNullOrBlank() && removed != previousToken) {
      revokeQuietly(change.removedServerUrl, removed)
    }
    if (change.serverChanged) runCatching { onSessionWiped() }
    if (change.serverChanged || !token.isNullOrBlank()) computerAuth?.invalidateAll()
    val after = settingsStore.current()
    if (after.syncEnabled && after.syncHasToken) {
      scheduler.setPeriodicSync(true)
      if (change.serverChanged || !token.isNullOrBlank() || enable == true) scheduler.syncNow(force = true)
    } else {
      scheduler.setPeriodicSync(false)
    }
    change
  }

  /**
   * Mantiene allineata la sessione durevole allo stato corrente di Pampa Store: se la persona esce
   * dallo Store o passa a un altro Account Pampa, la sessione aperta con l'account precedente si
   * chiude subito. Non tocca sessioni self-hosted o legacy Google.
   *
   * B2 · Senza una sessione Account Pampa, con lo Store uscito, toglie solo i residui di un'uscita interrotta:
   * il computer dell'account rimasto senza nessuna sessione del sync che lo giustifichi.
   */
  suspend fun reconcileStoreState(state: AccountState) = withContext(NonCancellable) {
    // Verifica e wipe locale stanno dentro lo stesso lock: un `signIn` concorrente per l'account nuovo
    // non puo' mai inserirsi fra la decisione di revocare la sessione vecchia e l'esecuzione del wipe.
    val wiped = sessionMutex.withLock {
      val settings = settingsStore.current()
      val shouldWipe = if (!settings.syncViaPampa) {
        state == AccountState.SignedOut && settingsStore.hasOrphanAccountComputer()
      } else {
        when (state) {
          AccountState.SignedOut -> true
          is AccountState.SignedIn -> settings.syncPampaAccountId.isNotBlank() && state.profile.id != settings.syncPampaAccountId
          AccountState.NoStore, is AccountState.StoreTooOld -> false
        }
      }
      if (shouldWipe) wipeAccountLocalLocked() else null
    }
    if (wiped != null) {
      revokeWipedSession(wiped)
    }
  }

  /** Chiude una sessione sul server, al meglio e con un tetto: un server spento non ferma niente qui. */
  private suspend fun revokeQuietly(url: String, token: String) {
    withContext(NonCancellable) {
      withTimeoutOrNull(REVOKE_TIMEOUT_MS) {
        try {
          api.logout(url, token)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          // Al meglio: un server spento o una sessione gia' dimenticata non devono fermare niente.
        }
      }
    }
  }

  companion object {
    const val AUDIENCE = "notes"

    /** Quanto si aspetta il server per chiudere una sessione: poco, e' solo cortesia verso il server. */
    private const val REVOKE_TIMEOUT_MS = 8_000L
    val SCOPES: Set<String> = setOf("notes.sync", "notes.share", "notes.relay", "notes.computer")

    internal fun extractJwtSub(jwt: String): String? {
      val parts = jwt.split('.')
      if (parts.size != 3) return null
      return runCatching {
        val bytes = Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        val obj = Json.parseToJsonElement(String(bytes, Charsets.UTF_8)).jsonObject
        obj["sub"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
      }.getOrNull()
    }

    /**
     * Vero solo se [rawUrl] punta esattamente allo stesso server HTTPS ufficiale di [defaultUrl].
     * Impedisce l'invio del JWT Account Pampa su HTTP in chiaro o verso un server self-hosted.
     */
    fun isOfficialSyncUrl(rawUrl: String, defaultUrl: String = BuildConfig.DEFAULT_SYNC_URL): Boolean {
      val trimmedRaw = rawUrl.trim().trimEnd('/')
      val trimmedDefault = defaultUrl.trim().trimEnd('/')
      if (trimmedRaw.isEmpty() || trimmedDefault.isEmpty()) return false
      if (trimmedRaw.startsWith("http://", ignoreCase = true) || trimmedDefault.startsWith("http://", ignoreCase = true)) {
        return false
      }
      val normalizedRaw = if (trimmedRaw.startsWith("https://", ignoreCase = true)) trimmedRaw else "https://$trimmedRaw"
      val normalizedDefault = if (trimmedDefault.startsWith("https://", ignoreCase = true)) trimmedDefault else "https://$trimmedDefault"
      val uri = runCatching { URI(normalizedRaw) }.getOrNull() ?: return false
      val expected = runCatching { URI(normalizedDefault) }.getOrNull() ?: return false
      if (!uri.scheme.equals("https", ignoreCase = true) || !expected.scheme.equals("https", ignoreCase = true)) return false
      if (uri.userInfo != null || uri.query != null || uri.fragment != null) return false
      val host = uri.host?.takeIf { it.isNotBlank() } ?: return false
      val expectedHost = expected.host?.takeIf { it.isNotBlank() } ?: return false
      if (!host.equals(expectedHost, ignoreCase = true)) return false
      val port = if (uri.port > 0) uri.port else 443
      val expectedPort = if (expected.port > 0) expected.port else 443
      if (port != expectedPort) return false
      return (uri.path.orEmpty().trimEnd('/')) == (expected.path.orEmpty().trimEnd('/'))
    }
  }
}

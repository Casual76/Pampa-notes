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
import dev.pampa.pampanotes.core.sync.SyncApi
import dev.pampa.pampanotes.core.sync.SyncException
import dev.pampa.pampanotes.core.sync.SyncReport
import dev.pampa.pampanotes.core.sync.SyncRepository
import dev.pampa.pampanotes.work.AlignmentScheduler
import dev.pampa.pampanotes.work.CloudRelayScheduler
import dev.pampa.pampanotes.work.WorkScheduler
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton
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
) {

  @Inject
  constructor(
    settingsStore: PampaSettingsStore,
    api: SyncApi,
    repository: SyncRepository,
    scheduler: WorkScheduler,
    notes: NoteDao,
    relayScheduler: CloudRelayScheduler,
    alignment: AlignmentScheduler,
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

    val accountState = runCatching { readAccountState(appContext) }.getOrNull()
    val profile = (accountState as? AccountState.SignedIn)?.profile
    // Se durante il login lo Store e' uscito o e' passato a un altro Account Pampa, revoca subito
    // la sessione appena emessa e annulla il salvataggio invece di associarla all'account sbagliato.
    val switchedAccount = when {
      accountState is AccountState.SignedOut -> true
      profile != null && jwtSub.isNotBlank() && profile.id != jwtSub -> true
      else -> false
    }
    if (switchedAccount) {
      runCatching { api.logout(targetUrl, login.token) }
      throw PampaAccountSignInException(PampaSignInFailure.SIGNED_OUT)
    }

    val effectivePampaId = jwtSub.ifBlank { profile?.id.orEmpty() }
    val displayName = profile?.takeIf { jwtSub.isBlank() || it.id == jwtSub }?.displayName?.takeIf { it.isNotBlank() }
    val account = displayName ?: login.name ?: login.email ?: login.ownerId

    val committed = settingsStore.setSyncPampaSession(
      token = login.token,
      ownerId = login.ownerId,
      pampaAccountId = effectivePampaId,
      accountLabel = account,
      expectedServerUrl = targetUrl,
      enable = true,
    )
    if (!committed) {
      // Un server personalizzato e' stato salvato concorrentemente: mai associarvi la sessione ufficiale.
      runCatching { api.logout(targetUrl, login.token) }
      throw PampaAccountSignInException(PampaSignInFailure.CUSTOM_SERVER)
    }
    scheduler.setPeriodicSync(true)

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
   * cambio/uscita dell'account in Pampa Store: agisce solo se la sincronizzazione era autenticata
   * con Account Pampa (non tocca mai un Worker self-hosted con codice manuale ne' le note locali).
   */
  suspend fun wipeRemoteSession() {
    val settings = settingsStore.current()
    if (!settings.syncViaPampa) return
    runCatching { alignment?.stopAll() }
    val url = settings.syncServerUrl
    val token = settingsStore.syncToken()
    if (url.isNotBlank() && !token.isNullOrBlank()) {
      runCatching { api.logout(url, token) }
    }
    settingsStore.clearSyncSession()
    scheduler.setPeriodicSync(false)
  }

  /**
   * Mantiene allineata la sessione durevole allo stato corrente di Pampa Store: se la persona esce
   * dallo Store o passa a un altro Account Pampa, la sessione aperta con l'account precedente si
   * chiude subito. Non tocca sessioni self-hosted o legacy Google.
   */
  suspend fun reconcileStoreState(state: AccountState) {
    val settings = settingsStore.current()
    if (!settings.syncViaPampa) return
    val mismatch = when (state) {
      AccountState.SignedOut -> true
      is AccountState.SignedIn -> settings.syncPampaAccountId.isNotBlank() && state.profile.id != settings.syncPampaAccountId
      AccountState.NoStore, is AccountState.StoreTooOld -> false
    }
    if (mismatch) {
      wipeRemoteSession()
    }
  }

  companion object {
    const val AUDIENCE = "notes"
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

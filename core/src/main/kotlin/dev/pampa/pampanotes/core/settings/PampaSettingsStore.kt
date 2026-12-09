package dev.pampa.pampanotes.core.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.antigravity.fluidengine.ai.keys.KeystoreCipher
import dev.antigravity.fluidengine.ai.keys.SecretCipher
import dev.antigravity.fluidengine.vault.VaultException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

private val Context.pampaSettingsStore: DataStore<Preferences> by preferencesDataStore(name = "pampa_settings")

/** Quale servizio trascrive di default: Groq nel cloud, o il server personale in LAN. */
enum class TranscriptionProviderId(val id: String) {
  GROQ("groq"),
  OPENROUTER("openrouter"),
  MISTRAL("mistral"),
  CUSTOM("custom");

  companion object {
    fun fromId(id: String?): TranscriptionProviderId = entries.firstOrNull { it.id == id } ?: GROQ
  }
}

enum class RefinementPreset { CLEAN, STRUCTURED, CUSTOM }

/**
 * «Chi parla»: quando chiedere al computer di casa di separare le voci.
 *
 * Di serie solo per le Registrazioni ([PERSONAL]): una riunione o un'intervista hanno piu' voci, una
 * lezione ne ha una, e separarla costerebbe un minuto di scheda per scoprire che parlava il
 * professore. Il computer lo fa solo se ha il token di Hugging Face (`features` di `/health`).
 */
enum class SpeakerSeparation { PERSONAL, ALWAYS, NEVER }

/** B4 · Il tipo dell'errore dell'ultimo giro di sincronizzazione: l'accesso, o tutto il resto. */
enum class SyncErrorKind {
  /** Il server non accetta piu' l'accesso di questo dispositivo (401), o l'accesso non c'e'. */
  AUTH,
  OTHER,
}

/**
 * B2/B4 · La sessione del sync com'era in un istante, letta in un'unica lettura di DataStore: indirizzo,
 * token, modo (Account Pampa o codice), acceso, account e [generation]. Chi lavora con una sessione (il
 * rinnovo dopo un 401, il computer che segue l'account) la cattura prima della rete e scrive solo se e'
 * ancora quella ([PampaSettingsStore.commitRefreshedSyncSession], [PampaSettingsStore.applyRemoteEndpoint]).
 *
 * Non e' una `data class`: il token non deve finire in un `toString()` e da li' in un registro.
 */
class SyncSessionSnapshot internal constructor(
  val serverUrl: String,
  val token: String?,
  val viaPampa: Boolean,
  val enabled: Boolean,
  val pampaAccountId: String,
  val generation: Long,
  /** Il blob cifrato del token: due scritture diverse non hanno mai lo stesso. */
  internal val tokenBlob: String?,
) {
  val hasToken: Boolean get() = !token.isNullOrBlank()

  override fun toString(): String =
    "SyncSessionSnapshot(viaPampa=$viaPampa, enabled=$enabled, hasToken=$hasToken, generation=$generation)"
}

/**
 * B2 · Com'e' andata l'uscita da remoto ([PampaSettingsStore.wipeAccountSession]): cosa c'era da togliere.
 * Il token di prima serve solo a chiudere la sessione anche sul server, e non si stampa.
 */
class RemoteWipeResult internal constructor(
  /** C'era una sessione aperta con Account Pampa, e se n'e' andata. */
  val clearedSyncSession: Boolean,
  val previousServerUrl: String,
  val previousToken: String?,
  /** Il token del companion arrivato dall'account se n'e' andato. */
  val revokedComputerSecret: Boolean,
  /** Gli indirizzi del computer erano dell'account: archivio e «tieni tutto anche qui» spenti. */
  val revokedAccountEndpoint: Boolean,
) {
  /** Archivio e mirror parlavano a un computer dell'account: i loro lavori vanno fermati. */
  val stopsComputerWork: Boolean get() = revokedComputerSecret || revokedAccountEndpoint

  override fun toString(): String =
    "RemoteWipeResult(clearedSyncSession=$clearedSyncSession, revokedComputerSecret=$revokedComputerSecret, " +
      "revokedAccountEndpoint=$revokedAccountEndpoint)"
}

/**
 * B4 · Com'e' cambiata la configurazione del sync ([PampaSettingsStore.saveSyncConfig]): se il server e'
 * cambiato, il token che se n'e' andato con lui (da chiudere anche sul server di prima).
 */
class SyncConfigChange internal constructor(
  val serverChanged: Boolean,
  val removedServerUrl: String,
  val removedToken: String?,
  internal val removedTokenBlob: String?,
) {
  override fun toString(): String = "SyncConfigChange(serverChanged=$serverChanged, removedToken=${removedToken != null})"
}

/**
 * B4 · Un token del sync gia' cifrato con il Keystore prima di revocare la sessione sul server di prima:
 * se il Keystore fallisce, si esce senza aver ancora toccato il vecchio server.
 */
class PreparedSyncToken internal constructor(internal val encrypted: String) {
  override fun toString(): String = "PreparedSyncToken(redacted)"
}

/**
 * B2 · Fotografia atomica del computer di casa presa nella stessa lettura DataStore che verifica la sessione
 * del sync: impedisce al ramo `PUSH` di [dev.pampa.pampanotes.core.sync.ComputerSync] di spedire un token del
 * companion appena cambiato usando una sessione di sync gia' superata.
 */
class ComputerPushSnapshot internal constructor(
  val url: String,
  val remoteUrl: String,
  val name: String,
  val model: String,
  val token: String?,
  val hasEndpoint: Boolean,
) {
  override fun toString(): String = "ComputerPushSnapshot(hasEndpoint=$hasEndpoint, hasToken=${!token.isNullOrBlank()})"
}

/**
 * Le preferenze dell'app. Quelle del tema stanno nell'engine (`EngineSettingsStore`), le chiavi dei
 * provider in `AiKeyStore`: qui c'e' solo cio' che riguarda note, trascrizioni ed export.
 */
data class PampaSettings(
  val onboardingDone: Boolean = false,
  /** ISO 639-1 oppure "auto". */
  val language: String = "auto",
  /** Nomi propri, termini tecnici: il prompt di Whisper, uno per riga. */
  val vocabulary: String = "",
  val chunkMinutes: Int = 10,
  /** Il tetto di upload di Groq: 25 MB sul piano gratuito, 100 sul dev tier. */
  val groqMaxUploadMb: Int = 25,
  val groqTranscriptionModel: String = "whisper-large-v3-turbo",
  /**
   * I pezzi del computer di casa, in minuti; null (di serie) vuol dire il file intero. Piu' lungo e'
   * meglio per Whisper, che ha piu' contesto; si accorcia solo su un PC con poca memoria video.
   */
  val customMaxMinutes: Int? = null,
  /**
   * La durata dei pezzi la sceglie il computer prima di ogni lezione, da quanto va veloce
   * (`max_minutes=auto`): [customMaxMinutes] allora non conta. Di serie acceso, tranne per chi aveva
   * gia' scelto un tetto a mano: quella scelta resta sua.
   */
  val customChunkAuto: Boolean = true,
  /** L'ultima durata dei pezzi scelta dal computer, in minuti (0 = intera; null = mai). La mostra lo slider. */
  val customLastMaxMinutes: Int? = null,
  /** Dedicated STT model, independent of assistant/refinement chat models. No secret here. */
  val openRouterTranscriptionModel: String = "",
  val mistralTranscriptionModel: String = "voxtral-mini-transcribe-3",
  val preferredProvider: TranscriptionProviderId = TranscriptionProviderId.GROQ,
  /**
   * Mai con Groq: ogni trascrizione, anche quella automatica all'import, va al computer di casa e
   * lo aspetta se non risponde. E' la garanzia che serve per tenere accesa la trascrizione
   * automatica senza il rischio che una lezione finisca nel cloud per sbaglio.
   */
  val customOnly: Boolean = false,
  /** Trascrivi subito quando importi un audio, senza chiederlo. */
  val autoTranscribeOnImport: Boolean = false,
  /** «Separa le voci»: vedi [SpeakerSeparation]. */
  val speakerSeparation: SpeakerSeparation = SpeakerSeparation.PERSONAL,
  /**
   * «Testo» pulito o fedele per Cohere Transcribe 2 sul computer di casa: vedi
   * [dev.pampa.pampanotes.core.transcription.TranscriptMode]. Per dispositivo, non si sincronizza.
   */
  val transcriptMode: dev.pampa.pampanotes.core.transcription.TranscriptMode = dev.pampa.pampanotes.core.transcription.TranscriptMode.CLEAN,
  /** L'indirizzo di casa, sulla rete locale. */
  val endpointUrl: String = "",
  /** L'indirizzo che vale anche da fuori (Tailscale). Vuoto se non lo si usa. */
  val endpointRemoteUrl: String = "",
  val endpointName: String = "",
  val endpointModel: String = "",
  val endpointHasToken: Boolean = false,
  /** Quanto aspettare una risposta del server personale prima di arrendersi. */
  val endpointTimeoutMinutes: Int = 180,
  /**
   * Il computer segue l'account: quando e' stato scritto l'ultima volta (orologio di chi l'ha
   * scritto, qui o altrove) e se la modifica e' nata qui e non e' ancora salita. Vince l'ultimo
   * che ha scritto; `ComputerSync` fa il resto a ogni giro di sincronizzazione.
   */
  val endpointUpdatedAt: Long = 0L,
  val endpointDirty: Boolean = false,
  /** Arrivato dall'account e non ancora toccato qui: il primo avvio lo dice invece di chiederlo. */
  val endpointFromAccount: Boolean = false,
  /**
   * B2 · Il **token** del companion che c'e' adesso e' arrivato dall'account (non scritto a mano, non dal QR).
   * Separato da [endpointFromAccount], che parla degli indirizzi: cambiare nome o modello a mano non fa
   * diventare «mio» un token dell'account, e una configurazione arrivata senza token non fa diventare
   * «dell'account» un codice scritto qui. E' questo, e non [endpointFromAccount], a decidere cosa se ne va
   * quando l'account esce da remoto.
   */
  val endpointTokenFromAccount: Boolean = false,
  /** Caricare registrazioni e originali sul computer di casa, quando lo si raggiunge. */
  val archiveEnabled: Boolean = false,
  /** Solo su Wi-Fi: un `.sdocx` da mezzo giga sulla rete dati e' un errore che si paga in bolletta. */
  val archiveOnlyUnmetered: Boolean = true,
  val lastArchiveAt: Long = 0L,
  /**
   * Tieni tutto anche qui: i file registrati o importati su un altro dispositivo si scaricano dal
   * computer di casa appena l'indice li porta, non solo quando servono. Segue «solo su Wi-Fi»
   * dell'archivio: e' lo stesso volume nel verso opposto.
   */
  val mirrorEnabled: Boolean = false,
  /** L'indice in cloud: acceso, dove sta, e come si e' andati l'ultima volta. */
  val syncEnabled: Boolean = false,
  val syncServerUrl: String = "",
  val syncHasToken: Boolean = false,
  /** Un id per questo dispositivo, nato qui e mai nel backup: e' come il server ci distingue dal tablet. */
  val syncDeviceId: String = "",
  val syncDeviceName: String = "",
  /** L'etichetta dell'account con cui si e' aperta la sessione (nome Account Pampa o vecchia email Google). Vuoto con un codice. */
  val syncAccount: String = "",
  /** L'`ownerId` canonico della sessione attiva (`pampa:acc_...` o `google:...`), usato da companion e ospiti. */
  val syncSessionOwnerId: String = "",
  /** Vero solo quando la sessione di sincronizzazione attiva e' nata tramite Account Pampa. */
  val syncViaPampa: Boolean = false,
  /** L'`AccountProfile.id` di Pampa Store usato all'accesso, per rilevare cambi account nello Store. */
  val syncPampaAccountId: String = "",
  val lastSyncAt: Long = 0L,
  val lastSyncError: String = "",
  /**
   * B4 · Di che tipo era l'errore dell'ultimo giro: [SyncErrorKind.AUTH] quando il server non accetta piu'
   * l'accesso (401, nessun token). Null senza errore, o per un errore scritto da una versione di prima (allora
   * conta il testo, [lastSyncError]). Si azzera al primo giro riuscito.
   */
  val lastSyncErrorKind: SyncErrorKind? = null,
  /**
   * B2/B4 · L'epoca della sessione del sync: cresce a ogni cambio di sessione (accesso, rinnovo, uscita, cambio
   * di server o di codice, uscita da remoto). Chi ha cominciato un lavoro con la sessione di prima la
   * confronta prima di scrivere ([PampaSettingsStore.syncSessionSnapshot]).
   */
  val syncAuthGeneration: Long = 0L,
  val refinementEnabled: Boolean = false,
  val refinementModel: String = "",
  val refinementPreset: RefinementPreset = RefinementPreset.CLEAN,
  val refinementCustomPrompt: String = "",
  /** L'URI SAF della cartella di backup ed export, quando l'utente ne ha scelta una. */
  val backupFolderUri: String = "",
  val autoBackup: Boolean = false,
  val lastBackupAt: Long = 0L,
  val lastExportPresetId: String = "",
  /**
   * Le opzioni con cui si esporta, in JSON.
   *
   * Si riscrivono da sole dopo ogni export riuscito: chi esporta due volte di fila vuole quasi
   * sempre le stesse cose dentro, e ritoccare cinque interruttori ogni volta e' il tipo di attrito
   * per cui una funzione smette di essere usata.
   */
  val exportDefaultsJson: String = "",
  /** Il provider finto, solo nelle build di debug: la UI si prova senza spendere quota. */
  val fakeProviderEnabled: Boolean = false,
  /** Qualita' del registratore vocale nativo (`FluidRecordingQuality.id`: voice, standard, high, lossless). */
  val recordingQualityId: String = "standard",
  /** Taglia automaticamente i silenzi in testa e in coda nelle registrazioni vocali in-app. */
  val recordingTrimSilence: Boolean = false,
  /** Protegge con impronta/codice del telefono la sola sezione «Registrazioni». */
  val lockRecordingsSection: Boolean = false,
  /**
   * B5 · «Colore della materia anche col tema condiviso»: quando l'accento arriva da Pampa Store (il tema
   * condiviso, non una scelta fatta in quest'app) la materia colora lo stesso l'app. Acceso di serie: il
   * colore della materia e' quello che rende Pampa Notes riconoscibile, e chi ha solo seguito lo Store non
   * ha scelto di perderlo. Una tinta scelta qui resta sempre.
   */
  val subjectAccentOverride: Boolean = true,
) {
  val hasEndpoint: Boolean get() = endpointUrl.isNotBlank() || endpointRemoteUrl.isNotBlank()

  /** Chi trascrive davvero: con «solo il computer di casa» la preferenza non conta piu'. */
  val transcriptionProvider: TranscriptionProviderId
    get() = if (customOnly) TranscriptionProviderId.CUSTOM else preferredProvider
  /** Applies to queued/retried transcription jobs too; refinement is a separate consent. */
  fun providerForJob(providerId: String, transcription: Boolean): String =
    if (customOnly && transcription && providerId != TranscriptionProviderId.CUSTOM.id) TranscriptionProviderId.CUSTOM.id else providerId

  val languageOrNull: String? get() = language.takeIf { it != "auto" && it.isNotBlank() }
}

class PampaSettingsStore(
  private val store: DataStore<Preferences>,
  private val cipher: SecretCipher,
  /** Un alias suo per il token del cloud: una chiave del Keystore per segreto, come per l'endpoint. */
  private val syncCipher: SecretCipher = KeystoreCipher(alias = SYNC_ALIAS),
) {
  constructor(context: Context) : this(context.pampaSettingsStore, KeystoreCipher(alias = ENDPOINT_ALIAS))

  val settings: Flow<PampaSettings> = store.data.map { it.toSettings() }

  suspend fun current(): PampaSettings = settings.first()

  suspend fun setOnboardingDone(done: Boolean) = edit { it[OnboardingDone] = done }
  suspend fun setLanguage(language: String) = edit { it[Language] = language }
  suspend fun setVocabulary(vocabulary: String) = edit { it[Vocabulary] = vocabulary }
  suspend fun setChunkMinutes(minutes: Int) = edit { it[ChunkMinutes] = minutes.coerceIn(3, 20) }
  suspend fun setGroqMaxUploadMb(mb: Int) = edit { it[GroqMaxUploadMb] = mb.coerceIn(5, 100) }
  suspend fun setGroqTranscriptionModel(model: String) = edit {
    require(model in setOf("whisper-large-v3-turbo", "whisper-large-v3"))
    it[GroqTranscriptionModel] = model
  }
  suspend fun setOpenRouterTranscriptionModel(model: String) = edit { it[OpenRouterTranscriptionModel] = model.trim() }
  suspend fun setMistralTranscriptionModel(model: String) = edit {
    require(model in dev.pampa.pampanotes.core.transcription.MistralTranscriptionProvider.MODELS)
    it[MistralTranscriptionModel] = model
  }
  suspend fun setPreferredProvider(provider: TranscriptionProviderId) = edit { it[PreferredProvider] = provider.id }
  suspend fun setCustomOnly(only: Boolean) = edit { it[CustomOnly] = only }
  suspend fun setMirrorEnabled(enabled: Boolean) = edit { it[MirrorEnabled] = enabled }
  suspend fun setAutoTranscribeOnImport(enabled: Boolean) = edit { it[AutoTranscribe] = enabled }
  suspend fun setSpeakerSeparation(mode: SpeakerSeparation) = edit { it[SpeakerSeparationKey] = mode.name }
  suspend fun setTranscriptMode(mode: dev.pampa.pampanotes.core.transcription.TranscriptMode) = edit { it[TranscriptModeKey] = mode.wire }
  suspend fun setRecordingQualityId(id: String) = edit { it[RecordingQualityId] = id.trim().ifEmpty { "standard" } }
  suspend fun setRecordingTrimSilence(enabled: Boolean) = edit { it[RecordingTrimSilence] = enabled }
  suspend fun setLockRecordingsSection(enabled: Boolean) = edit { it[LockRecordingsSection] = enabled }
  suspend fun setSubjectAccentOverride(enabled: Boolean) = edit { it[SubjectAccentOverride] = enabled }
  /**
   * Il computer di casa, scritto da chi lo usa: se cambia qualcosa, la modifica e' nata qui e
   * deve salire all'account ([touchEndpoint]). `touch = false` per chi rimette un valore che non
   * e' una scelta di adesso — il ripristino di un backup, che puo' essere di marzo, non deve
   * vincere sull'indirizzo che l'account ha di oggi.
   */
  suspend fun setEndpoint(url: String, name: String, model: String, touch: Boolean = true) = edit {
    it.materializeTokenProvenance()
    val changed = it.setIfChanged(EndpointUrl, url.trim().trimEnd('/')) or
      it.setIfChanged(EndpointName, name.trim()) or
      it.setIfChanged(EndpointModel, model.trim())
    if (changed && touch) touchEndpoint(it)
  }
  suspend fun setEndpointRemoteUrl(url: String) = edit {
    it.materializeTokenProvenance()
    if (it.setIfChanged(EndpointRemoteUrl, url.trim().trimEnd('/'))) touchEndpoint(it)
  }

  /**
   * Il computer come l'ha scritto l'account. Non sporca: e' arrivato da li', non ha niente da
   * rimandare. Si rifiuta solo se nel frattempo qui e' nata una modifica piu' recente — quella
   * salira' al prossimo giro, e vincera' lei.
   *
   * `token` nullo vuol dire «l'account non ne ha uno» (o un server senza la chiave per
   * custodirlo): si tiene quello che c'e', tranne quando l'account dice che il computer non c'e'
   * piu' — senza indirizzi un token non apre niente.
   *
   * Se la preferenza del servizio non e' mai stata scelta, chi riceve un computer lo usa: e' il
   * caso del primo avvio, in cui l'accesso con Google viene prima della pagina «Chi trascrive».
   *
   * B2 · Con [expectedSession] (il computer che segue l'account, [dev.pampa.pampanotes.core.sync.ComputerSync]) si
   * scrive solo se la sessione del sync e' ancora quella con cui si e' chiesto: una risposta arrivata dopo
   * un'uscita da remoto, un cambio di server o un rinnovo non rimette sul telefono il token di un account
   * che non c'e' piu'. Il controllo sta nella stessa transazione della scrittura.
   *
   * La provenienza del token ([PampaSettings.endpointTokenFromAccount]) segue solo il token: diventa
   * «dall'account» quando l'account ne scrive uno, e resta com'era quando l'account non ne manda.
   *
   * @return se e' stato applicato.
   */
  suspend fun applyRemoteEndpoint(
    url: String,
    remoteUrl: String,
    name: String,
    model: String,
    token: String?,
    updatedAt: Long,
    expectedSession: SyncSessionSnapshot? = null,
  ): Boolean {
    var applied = false
    edit { prefs ->
      if (expectedSession != null && !prefs.sessionMatches(expectedSession)) return@edit
      prefs.materializeTokenProvenance()
      val dirty = prefs[EndpointDirty] ?: false
      if (dirty && (prefs[EndpointUpdatedAt] ?: 0L) > updatedAt) return@edit
      val present = url.isNotBlank() || remoteUrl.isNotBlank()
      val trimmedToken = token?.trim()?.takeIf { it.isNotEmpty() }
      val encryptedToken = if (trimmedToken != null) {
        try {
          withContext(Dispatchers.IO) { cipher.encrypt(trimmedToken) }
        } catch (_: VaultException) {
          // Non avanzare updatedAt ne' riscrivere gli indirizzi senza il token dell'account:
          // la revisione resta ritentabile al prossimo giro e computerIsForeign non si sblocca
          // con il token di un altro account.
          return@edit
        }
      } else {
        null
      }
      prefs[EndpointUrl] = url.trim().trimEnd('/')
      prefs[EndpointRemoteUrl] = remoteUrl.trim().trimEnd('/')
      prefs[EndpointName] = name.trim()
      prefs[EndpointModel] = model.trim()
      when {
        encryptedToken != null -> {
          prefs[EndpointTokenBlob] = encryptedToken
          prefs[EndpointTokenFromAccount] = true
        }
        !present -> {
          prefs.remove(EndpointTokenBlob)
          prefs[EndpointTokenFromAccount] = false
        }
        // Nessun token dall'account: quello che c'e' resta, con la sua provenienza.
      }
      if (present && prefs[PreferredProvider] == null) prefs[PreferredProvider] = TranscriptionProviderId.CUSTOM.id
      prefs[EndpointUpdatedAt] = updatedAt
      prefs[EndpointDirty] = false
      prefs[EndpointFromAccount] = present
      applied = true
    }
    return applied
  }

  /**
   * B2 · Uscita da remoto dall'Account Pampa (o cambio di account nello Store), in **una** transazione:
   *
   * - la sessione del sync se ne va, ma solo se era aperta con Account Pampa: un Worker self-hosted col
   *   codice scritto a mano non c'entra con lo Store;
   * - il token del companion arrivato dall'account ([PampaSettings.endpointTokenFromAccount]) se ne va; un
   *   codice scritto a mano qui (Impostazioni, QR, primo avvio) resta;
   * - se token o indirizzi erano dell'account, archivio e «tieni tutto anche qui» si spengono: senza
   *   quelle credenziali parlerebbero a un PC che non li riconosce. Gli indirizzi restano: senza token non
   *   aprono niente, e chi rientra li ritrova;
   * - l'epoca della sessione ([PampaSettings.syncAuthGeneration]) cresce, cosi' un giro o un rinnovo
   *   partiti prima non scrivono niente dopo.
   *
   * Idempotente: chiamata due volte toglie quello che resta (una scrittura a meta' di una versione di prima,
   * un crash fra due scritture) e la seconda volta non trova niente.
   */
  suspend fun wipeAccountSession(): RemoteWipeResult {
    var cleared = false
    var previousUrl = ""
    var previousBlob: String? = null
    var revokedSecret = false
    var revokedEndpoint = false
    edit { prefs ->
      cleared = false
      previousUrl = ""
      previousBlob = null
      // Letto prima di `removeSyncSession()` per la regola fail-closed sui token pre-migrazione.
      val tokenFromAccount = prefs.tokenFromAccount()
      if (prefs[SyncViaPampa] == true) {
        previousUrl = prefs[SyncServerUrl].orEmpty()
        previousBlob = prefs[SyncTokenBlob]
        prefs.removeSyncSession()
        prefs[SyncEnabled] = false
        cleared = true
      }
      revokedSecret = tokenFromAccount && prefs[EndpointTokenBlob] != null
      if (revokedSecret) prefs.remove(EndpointTokenBlob)
      // Materializzata a falso: senza, la regola di migrazione potrebbe rileggere come «dell'account»
      // un codice scritto a mano piu' avanti.
      prefs[EndpointTokenFromAccount] = if (revokedSecret) false else tokenFromAccount && prefs[EndpointTokenBlob] != null
      revokedEndpoint = prefs[EndpointFromAccount] == true
      if (revokedEndpoint) prefs.remove(EndpointFromAccount)
      if (revokedSecret || revokedEndpoint) {
        prefs[ArchiveEnabled] = false
        prefs[MirrorEnabled] = false
      }
      prefs.bumpSyncGeneration()
    }
    return RemoteWipeResult(
      clearedSyncSession = cleared,
      previousServerUrl = previousUrl,
      previousToken = previousBlob?.let { decryptSync(it) },
      revokedComputerSecret = revokedSecret,
      revokedAccountEndpoint = revokedEndpoint,
    )
  }

  /**
   * B2 · Resta qualcosa dell'account sul computer di casa (un token, gli indirizzi) senza una sessione del
   * sync che lo giustifichi: e' il residuo di un'uscita interrotta a meta'.
   */
  suspend fun hasOrphanAccountComputer(): Boolean {
    val prefs = store.data.first()
    if (prefs[SyncTokenBlob] != null) return false
    return (prefs.tokenFromAccount() && prefs[EndpointTokenBlob] != null) || prefs[EndpointFromAccount] == true
  }

  /**
   * B2 · Legge il computer di casa e il suo token in un solo snapshot DataStore, **solo** se la sessione del
   * sync corrisponde ancora a [expectedSession], il computer non e' marcato come di un altro account e la
   * revisione locale e' ancora [expectedUpdatedAt]. Restituisce `null` se nel frattempo la sessione o
   * l'endpoint sono cambiati: `ComputerSync` allora non fa nessuna PUT con credenziali miste.
   */
  suspend fun computerPushSnapshot(
    expectedSession: SyncSessionSnapshot,
    expectedUpdatedAt: Long,
  ): ComputerPushSnapshot? {
    val prefs = store.data.first()
    if (!prefs.sessionMatches(expectedSession)) return null
    if (prefs[ComputerForeign] == true) return null
    if ((prefs[EndpointUpdatedAt] ?: 0L) != expectedUpdatedAt) return null
    val url = prefs[EndpointUrl].orEmpty()
    val remoteUrl = prefs[EndpointRemoteUrl].orEmpty()
    val blob = prefs[EndpointTokenBlob]
    val secret = blob?.let {
      runCatching { withContext(Dispatchers.IO) { cipher.decrypt(it) } }.getOrNull()?.takeIf { plain -> plain.isNotBlank() }
    }
    return ComputerPushSnapshot(
      url = url,
      remoteUrl = remoteUrl,
      name = prefs[EndpointName].orEmpty(),
      model = prefs[EndpointModel].orEmpty(),
      token = secret,
      hasEndpoint = url.isNotBlank() || remoteUrl.isNotBlank(),
    )
  }

  /**
   * L'account ha preso la versione scritta a `expectedUpdatedAt`, ed e' diventata quella di
   * `syncedAt`. Pulita solo se nel frattempo non e' cambiato niente (ne' la revisione locale ne' la
   * sessione del sync [expectedSession]): una modifica fatta mentre la richiesta era in volo resta sporca
   * e sale al prossimo giro, e una risposta arrivata dopo un cambio di sessione non pulisce lo stato nuovo.
   */
  suspend fun markEndpointSynced(
    expectedUpdatedAt: Long,
    syncedAt: Long,
    expectedSession: SyncSessionSnapshot? = null,
  ) = edit { prefs ->
    if (expectedSession != null && !prefs.sessionMatches(expectedSession)) return@edit
    if ((prefs[EndpointUpdatedAt] ?: 0L) == expectedUpdatedAt) {
      prefs[EndpointUpdatedAt] = syncedAt
      prefs[EndpointDirty] = false
    }
  }

  /**
   * Una modifica nata qui: ora (mai prima dell'ultima nota), sporca, e non piu' «dall'account». Parla degli
   * indirizzi ([EndpointFromAccount]): la provenienza del token la cambia solo chi scrive il token.
   */
  private fun touchEndpoint(prefs: MutablePreferences) {
    prefs[EndpointUpdatedAt] = maxOf(System.currentTimeMillis(), (prefs[EndpointUpdatedAt] ?: 0L) + 1)
    prefs[EndpointDirty] = true
    prefs[EndpointFromAccount] = false
    // Scritto a mano qui: e' il computer di questo account, qualunque cosa ci fosse prima.
    prefs.remove(ComputerForeign)
  }

  private fun MutablePreferences.setIfChanged(key: Preferences.Key<String>, value: String): Boolean {
    if ((this[key] ?: "") == value) return false
    this[key] = value
    return true
  }
  suspend fun setSyncEnabled(enabled: Boolean) = edit { it[SyncEnabled] = enabled }
  /**
   * Cambiare servizio vuol dire ricominciare: un altro server non ha le nostre righe e non sa
   * niente della sequenza a cui eravamo. Si buttano l'id del dispositivo, il token e l'account, e
   * `SyncRepository.ensureIdentity` al primo giro riparte da zero — impronte azzerate e tutto
   * l'archivio nell'outbox. Chi passa dal Worker di prova a quello vero ci arriva con tutto.
   */
  suspend fun setSyncServerUrl(url: String) = edit { prefs ->
    val next = url.trim().trimEnd('/')
    val current = prefs[SyncServerUrl] ?: ""
    if (current.isNotEmpty() && next != current) {
      // Un altro server e' un altro mondo: l'account di la' non e' «un altro account» da rifiutare,
      // e chi passa dal Worker di prova a quello vero deve arrivarci con tutto.
      prefs.forgetServer()
    }
    prefs[SyncServerUrl] = next
  }
  suspend fun setSyncDeviceName(name: String) = edit { it[SyncDeviceName] = name.trim() }
  suspend fun setSyncAccount(account: String) = edit { it[SyncAccount] = account.trim() }
  /**
   * L'esito dell'ultimo giro. B4 · [kind] dice di che tipo era l'errore ([SyncErrorKind.AUTH] guida la riga
   * «ricollega l'account» della home); null senza errore.
   */
  suspend fun setLastSync(
    at: Long,
    error: String,
    kind: SyncErrorKind? = if (error.isBlank()) null else SyncErrorKind.OTHER,
  ) = edit {
    it[LastSyncAt] = at
    it[LastSyncError] = error
    if (error.isBlank() || kind == null) it.remove(LastSyncErrorKind) else it[LastSyncErrorKind] = kind.name
  }

  /** L'id di questo dispositivo, creato la prima volta che serve. Vive qui e non nel database: un backup ripristinato altrove non deve portarselo dietro. */
  /**
   * Il giro unico che ricava le pagine scritte a mano dalle note importate prima che l'app sapesse
   * leggere l'inchiostro. Non sta in [PampaSettings] perche' non e' una scelta dell'utente.
   */
  suspend fun handwritingBackfillDone(): Boolean = store.data.first()[HandwritingBackfillDone] ?: false

  suspend fun setHandwritingBackfillDone() = edit { it[HandwritingBackfillDone] = true }

  /**
   * Da quando la coda di [providerId] aspetta il computer di casa (ora del telefono, 0 se non
   * aspetta): decide il passo dei tentativi (`EndpointWait`). Qui e non nei dati del worker, perche'
   * deve sopravvivere al processo e a un riavvio, e un timer solo non si porta dietro niente.
   */
  suspend fun endpointWaitingSince(providerId: String): Long = store.data.first()[endpointWaitingKey(providerId)] ?: 0L

  /** Null: il computer ha risposto, e la prossima attesa ricomincia dal passo corto. */
  suspend fun setEndpointWaitingSince(providerId: String, at: Long?) = edit {
    if (at == null) it.remove(endpointWaitingKey(providerId)) else it[endpointWaitingKey(providerId)] = at
  }

  private fun endpointWaitingKey(providerId: String) = longPreferencesKey("endpoint_waiting_since_$providerId")

  /**
   * L'attesa (il suo [endpointWaitingSince]) per cui si e' gia' ricordato di accendere Tailscale con
   * una notifica: una per attesa, non una a ogni tentativo. 0: mai.
   */
  suspend fun tailscaleRemindedFor(): Long = store.data.first()[TailscaleRemindedFor] ?: 0L

  suspend fun setTailscaleRemindedFor(waitingSince: Long) = edit { it[TailscaleRemindedFor] = waitingSince }

  // --- date vere e «Riprendi ad ascoltare» -------------------------------------------------------

  /** L'ultima sessione ascoltata qui, o null. Vedi [LastListened]. */
  val lastListened: Flow<LastListened?> = store.data.map { LastListened.decode(it[LastListenedKey]) }

  suspend fun setLastListened(value: LastListened) = edit { it[LastListenedKey] = value.encode() }

  suspend fun clearLastListened() = edit { it.remove(LastListenedKey) }

  /**
   * Il giro che rida' le date vere alle note gia' importate: null finche' non e' mai passato su
   * tutto, poi le voci rimaste in attesa (il computer di casa spento). Vuoto: finito.
   */
  suspend fun realDatesPending(): Set<String>? = store.data.first()[RealDatesPending]

  suspend fun setRealDatesPending(keys: Set<String>) = edit { it[RealDatesPending] = keys }

  /**
   * I giri unici dell'avvio (date vere, pagine a mano, riparazione dei `.sdocx`) ripartono da capo. Serve dopo un
   * ripristino: il database di un backup vecchio non ha avuto nessuno dei due, e i segni di «fatto»
   * parlavano di quello che c'era prima.
   */
  suspend fun resetBackfills() = edit {
    it.remove(RealDatesPending)
    it.remove(HandwritingBackfillDone)
    it.remove(SdocxRepairPending)
    it.remove(SdocxRepairLastTry)
  }

  /**
   * Il giro che ripara le registrazioni delle note di Samsung Notes ([SdocxRepairer]): null finche'
   * non e' mai passato, poi le note rimaste in attesa (il `.sdocx` sta su un computer spento, una
   * trascrizione in corso). Vuoto: finito.
   */
  suspend fun sdocxRepairPending(): Set<String>? = store.data.first()[SdocxRepairPending]

  suspend fun setSdocxRepairPending(keys: Set<String>) = edit { it[SdocxRepairPending] = keys }

  /** Quando il giro ha riprovato l'ultima volta le note in attesa: non piu' di una volta ogni sei ore. */
  suspend fun sdocxRepairLastTry(): Long = store.data.first()[SdocxRepairLastTry] ?: 0L

  suspend fun setSdocxRepairLastTry(at: Long) = edit { it[SdocxRepairLastTry] = at }

  // --- Aggiornamenti dell'app, per dispositivo ---------------------------------------------------

  /** Quando si e' guardato l'ultima volta se c'e' una versione nuova: il controllo all'avvio e' al massimo due al giorno. */
  suspend fun updateLastCheck(): Long = store.data.first()[UpdateLastCheck] ?: 0L
  suspend fun setUpdateLastCheck(at: Long) = edit { it[UpdateLastCheck] = at }

  /** La versione a cui si e' detto «non ora»: la home non la propone piu', Informazioni si'. */
  val updateIgnored: Flow<String> = store.data.map { it[UpdateIgnored].orEmpty() }
  suspend fun setUpdateIgnored(version: String) = edit { it[UpdateIgnored] = version }

  /** Anche le beta: chi le vuole le prova prima, chi no resta sulle stabili. */
  val updateBeta: Flow<Boolean> = store.data.map { it[UpdateBeta] ?: false }
  suspend fun setUpdateBeta(on: Boolean) = edit { it[UpdateBeta] = on }

  suspend fun syncDeviceId(): String {
    val existing = store.data.first()[SyncDeviceId]
    if (!existing.isNullOrBlank()) return existing
    val fresh = java.util.UUID.randomUUID().toString()
    edit { it[SyncDeviceId] = fresh }
    return fresh
  }

  suspend fun syncToken(): String? {
    val blob = store.data.first()[SyncTokenBlob] ?: return null
    return decryptSync(blob)
  }

  /**
   * B2/B4 · La sessione del sync in un'unica lettura (vedi [SyncSessionSnapshot]): indirizzo e token non
   * possono arrivare da due momenti diversi.
   */
  suspend fun syncSessionSnapshot(): SyncSessionSnapshot {
    val prefs = store.data.first()
    val blob = prefs[SyncTokenBlob]
    return SyncSessionSnapshot(
      serverUrl = prefs[SyncServerUrl].orEmpty(),
      token = blob?.let { decryptSync(it) },
      viaPampa = prefs[SyncViaPampa] ?: false,
      enabled = prefs[SyncEnabled] ?: false,
      pampaAccountId = prefs[SyncPampaAccountId].orEmpty(),
      generation = prefs[SyncAuthGeneration] ?: 0L,
      tokenBlob = blob,
    )
  }

  /**
   * B4 · Il rinnovo silenzioso dopo un 401, scritto **solo** se la sessione e' ancora quella che ha ricevuto il
   * 401 ([expected]): stesso server, stesso token, stesso account, ancora Account Pampa, ancora accesa, stessa
   * epoca. Un'uscita, un cambio di server, la sincronizzazione spenta o un codice scritto a mano nel frattempo
   * vincono: non si scrive niente, e chi chiama chiude sul server la sessione appena aperta.
   *
   * @return vero se il token nuovo e' stato salvato.
   */
  suspend fun commitRefreshedSyncSession(
    expected: SyncSessionSnapshot,
    token: String,
    ownerId: String,
    pampaAccountId: String,
    accountLabel: String,
  ): Boolean {
    if (!expected.viaPampa) return false
    val encrypted = withContext(Dispatchers.IO) { syncCipher.encrypt(token.trim()) }
    var committed = false
    edit { prefs ->
      committed = false
      if (!prefs.sessionMatches(expected)) return@edit
      prefs[SyncTokenBlob] = encrypted
      if (ownerId.isNotBlank()) prefs[SyncSessionOwnerId] = ownerId.trim()
      if (pampaAccountId.isNotBlank()) prefs[SyncPampaAccountId] = pampaAccountId.trim()
      if (accountLabel.isNotBlank()) prefs[SyncAccount] = accountLabel.trim()
      prefs.bumpSyncGeneration()
      committed = true
    }
    return committed
  }

  /**
   * Legge in un singolo snapshot DataStore URL, modalita' e token: restituisce il token legacy
   * (Google 1.4.x) solo se appartiene davvero a un server ufficiale non ancora migrato ad Account
   * Pampa, evitando qualunque corsa fra cambio URL/codice manuale e lettura separata del token.
   */
  suspend fun legacySyncTokenIfOfficial(isOfficialUrl: (String) -> Boolean): String? {
    val prefs = store.data.first()
    if (prefs[SyncViaPampa] == true) return null
    if (prefs[SyncAccount].isNullOrBlank()) return null
    if (!isOfficialUrl(prefs[SyncServerUrl].orEmpty())) return null
    val blob = prefs[SyncTokenBlob] ?: return null
    return try {
      withContext(Dispatchers.IO) { syncCipher.decrypt(blob) }
    } catch (_: VaultException) {
      null
    }?.takeIf { it.isNotBlank() && !it.contains('.') }
  }

  suspend fun setSyncToken(token: String?) {
    val trimmed = token?.trim()
    edit { prefs ->
      if (trimmed.isNullOrEmpty()) {
        prefs.remove(SyncTokenBlob)
      } else {
        prefs[SyncTokenBlob] = withContext(Dispatchers.IO) { syncCipher.encrypt(trimmed) }
        // Un codice inserito a mano non e' una sessione Account Pampa.
        prefs.remove(SyncViaPampa)
        prefs.remove(SyncSessionOwnerId)
        prefs.remove(SyncPampaAccountId)
      }
      prefs.bumpSyncGeneration()
    }
  }

  /**
   * Salvataggio atomico di una sessione di sincronizzazione aperta con Account Pampa: cifra il
   * token prima di mutare le preferenze e registra `ownerId` canonico e `pampaAccountId`.
   *
   * Verifica dentro la transazione DataStore che [SyncServerUrl] sia ancora vuoto o uguale a
   * [expectedServerUrl]: se durante il login l'utente ha salvato un server personalizzato, rifiuta
   * la scrittura (restituendo `false`) cosi' il token ufficiale non finisce mai su un altro host.
   */
  suspend fun setSyncPampaSession(
    token: String,
    ownerId: String,
    pampaAccountId: String,
    accountLabel: String,
    expectedServerUrl: String,
    enable: Boolean = true,
    expectedGeneration: Long? = null,
  ): Boolean {
    val trimmedToken = token.trim()
    val normalizedExpected = expectedServerUrl.trim().trimEnd('/')
    val encrypted = withContext(Dispatchers.IO) { syncCipher.encrypt(trimmedToken) }
    var committed = false
    edit { prefs ->
      committed = false
      val currentUrl = prefs[SyncServerUrl]?.trim()?.trimEnd('/').orEmpty()
      if (currentUrl.isNotEmpty() && currentUrl != normalizedExpected) {
        return@edit
      }
      if (expectedGeneration != null && (prefs[SyncAuthGeneration] ?: 0L) != expectedGeneration) {
        return@edit
      }
      prefs[SyncServerUrl] = normalizedExpected
      prefs[SyncTokenBlob] = encrypted
      prefs[SyncAccount] = accountLabel.trim()
      prefs[SyncSessionOwnerId] = ownerId.trim()
      prefs[SyncViaPampa] = true
      if (pampaAccountId.isNotBlank()) prefs[SyncPampaAccountId] = pampaAccountId.trim() else prefs.remove(SyncPampaAccountId)
      prefs[SyncEnabled] = enable
      prefs.bumpSyncGeneration()
      committed = true
    }
    return committed
  }

  /**
   * Chiude localmente la sessione di sincronizzazione senza toccare [SyncOwnerId] (che resta per
   * riconoscere un cambio account al rientro).
   */
  suspend fun clearSyncSession() = edit { prefs ->
    prefs.removeSyncSession()
    prefs[SyncEnabled] = false
    prefs.bumpSyncGeneration()
  }

  /**
   * B4 · Cifra un nuovo token del sync **prima** di avviare la revoca sul vecchio server: se il Keystore
   * lancia [VaultException], non viene toccata ne' la sessione remota ne' la configurazione locale.
   */
  suspend fun prepareSyncToken(token: String?): PreparedSyncToken? {
    val trimmed = token?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val encrypted = withContext(Dispatchers.IO) { syncCipher.encrypt(trimmed) }
    return PreparedSyncToken(encrypted)
  }

  /**
   * Salvataggio atomico della configurazione di sincronizzazione (link QR o salvataggio manuale):
   * cifra il token prima di mutare qualsiasi preferenza, cosi' un [VaultException] lascia intatta
   * la configurazione precedente.
   *
   * B4 · Dice se il server e' cambiato e quale token se n'e' andato con lui, letto nella stessa transazione:
   * chi chiama ([dev.pampa.pampanotes.ui.settings.AccountSignIn]) chiude la sessione anche sul server di prima.
   */
  suspend fun saveSyncConfig(
    url: String,
    token: String? = null,
    deviceName: String? = null,
    enable: Boolean? = null,
    preparedToken: PreparedSyncToken? = null,
  ): SyncConfigChange {
    val nextUrl = url.trim().trimEnd('/')
    val encryptedToken = preparedToken?.encrypted ?: prepareSyncToken(token)?.encrypted
    val trimmedName = deviceName?.trim()
    var changed = false
    var removedUrl = ""
    var removedBlob: String? = null
    edit { prefs ->
      val currentUrl = prefs[SyncServerUrl] ?: ""
      changed = currentUrl.isNotEmpty() && nextUrl != currentUrl
      removedUrl = if (changed) currentUrl else ""
      removedBlob = if (changed) prefs[SyncTokenBlob] else null
      if (changed) prefs.forgetServer()
      prefs[SyncServerUrl] = nextUrl
      if (encryptedToken != null) {
        prefs[SyncTokenBlob] = encryptedToken
        prefs.remove(SyncViaPampa)
        prefs.remove(SyncSessionOwnerId)
        prefs.remove(SyncPampaAccountId)
        prefs.remove(SyncAccount)
      }
      if (trimmedName != null) prefs[SyncDeviceName] = trimmedName
      if (enable != null) prefs[SyncEnabled] = enable
      if (changed || encryptedToken != null) prefs.bumpSyncGeneration()
    }
    return SyncConfigChange(
      serverChanged = changed,
      removedServerUrl = removedUrl,
      removedToken = removedBlob?.let { decryptSync(it) },
      removedTokenBlob = removedBlob,
    )
  }

  // --- sincronizzazione: account, dispositivo, orfani (SyncRepository) ---------------------------

  /**
   * L'account con cui questo database e' stato sincronizzato l'ultima volta (`status.ownerId`).
   * Non si toglie all'uscita: e' proprio dopo un'uscita che serve, per accorgersi che chi rientra
   * e' un altro.
   */
  suspend fun syncOwnerId(): String? = store.data.first()[SyncOwnerId]?.takeIf { it.isNotBlank() }

  /** Questo database adesso e' di [ownerId]: e la richiesta di un altro account, se c'era, e' chiusa. */
  suspend fun setSyncOwnerId(ownerId: String) = edit {
    it[SyncOwnerId] = ownerId
    it.remove(SyncForeignOwner)
  }

  /**
   * L'account che ha provato a sincronizzare un database che non e' suo, rifiutato. Vuoto quando
   * non c'e' niente in sospeso: la pagina Sincronizzazione lo guarda per proporre la scelta.
   */
  val syncForeignOwner: Flow<String> = store.data.map { it[SyncForeignOwner] ?: "" }

  suspend fun setSyncForeignOwner(ownerId: String) = edit { it[SyncForeignOwner] = ownerId }

  /**
   * Chi esce dimentica anche l'id del dispositivo: chi rientra — lo stesso account o un altro — e'
   * un dispositivo nuovo per il server. Tenerlo vorrebbe dire presentarsi al server col nome di una
   * sessione chiusa. Con lo stesso account `ensureIdentity` tiene le impronte e il punto del pull
   * (cambia solo l'id); con un altro riparte da zero. Lo stesso dopo un ripristino di backup
   * (`SyncRepository.afterRestore`): le righe scritte con l'id di prima diventano «di un altro», e
   * il pull le riporta.
   */
  suspend fun forgetSyncDevice() = edit { it.remove(SyncDeviceId) }

  /** Quante volte ogni riga senza padre e' rimasta indietro in fondo a un pull (`tbl/id` -> giri). */
  suspend fun syncOrphanAttempts(): Map<String, Int> {
    val raw = store.data.first()[SyncOrphanAttempts] ?: return emptyMap()
    return runCatching { kotlinx.serialization.json.Json.decodeFromString(ORPHANS, raw) }.getOrDefault(emptyMap())
  }

  suspend fun setSyncOrphanAttempts(attempts: Map<String, Int>) = edit {
    if (attempts.isEmpty()) it.remove(SyncOrphanAttempts) else it[SyncOrphanAttempts] = kotlinx.serialization.json.Json.encodeToString(ORPHANS, attempts)
  }

  /**
   * Le righe (`tbl/id`) cancellate qui e rinate da un pull, i cui figli sono ancora da riportare
   * indietro prima del prossimo push (`SyncRepository.revive`). In DataStore e non in memoria: se
   * il giro si interrompe fra il pull e il riallineamento, il giro dopo deve ricordarselo, o i
   * tombstone dei figli salirebbero.
   */
  suspend fun syncReviveRoots(): Set<String> = store.data.first()[SyncReviveRoots].orEmpty()

  suspend fun addSyncReviveRoots(roots: Collection<String>) = edit {
    if (roots.isNotEmpty()) it[SyncReviveRoots] = it[SyncReviveRoots].orEmpty() + roots
  }

  /** Toglie solo quelle riallineate: una rinata nel frattempo aspetta il suo giro. */
  suspend fun clearSyncReviveRoots(done: Set<String>) = edit {
    val left = it[SyncReviveRoots].orEmpty() - done
    if (left.isEmpty()) it.remove(SyncReviveRoots) else it[SyncReviveRoots] = left
  }

  /** Il computer che c'e' qui e' arrivato da un altro account: non sale su questo. */
  suspend fun computerIsForeign(): Boolean = store.data.first()[ComputerForeign] ?: false

  /**
   * Cambio di account: il computer di prima resta configurato (serve ancora, se il PC e' lo stesso),
   * ma non e' una modifica di qui da mandare, e non deve salire sull'account nuovo — ha il token del
   * companion di qualcun altro. Lo sblocca una modifica fatta a mano ([touchEndpoint]) o il computer
   * dell'account nuovo, quando arriva.
   */
  suspend fun disownComputer() = edit {
    it[EndpointDirty] = false
    it[ComputerForeign] = true
  }

  suspend fun clearComputerForeign() = edit { it.remove(ComputerForeign) }

  suspend fun setArchiveEnabled(enabled: Boolean) = edit { it[ArchiveEnabled] = enabled }
  suspend fun setArchiveOnlyUnmetered(only: Boolean) = edit { it[ArchiveOnlyUnmetered] = only }
  suspend fun setLastArchiveAt(at: Long) = edit { it[LastArchiveAt] = at }
  suspend fun setEndpointTimeoutMinutes(minutes: Int) = edit { it[EndpointTimeout] = minutes.coerceIn(5, 720) }
  suspend fun setRefinementEnabled(enabled: Boolean) = edit { it[RefinementEnabled] = enabled }
  suspend fun setRefinementModel(model: String) = edit { it[RefinementModel] = model }
  suspend fun setRefinementPreset(preset: RefinementPreset) = edit { it[RefinementPresetKey] = preset.name }
  suspend fun setRefinementCustomPrompt(prompt: String) = edit { it[RefinementPrompt] = prompt }
  suspend fun setBackupFolderUri(uri: String) = edit { it[BackupFolder] = uri }
  suspend fun setAutoBackup(enabled: Boolean) = edit { it[AutoBackup] = enabled }
  suspend fun setLastBackupAt(atMillis: Long) = edit { it[LastBackupAt] = atMillis }
  suspend fun setLastExportPresetId(id: String) = edit { it[LastExportPreset] = id }
  suspend fun setExportDefaultsJson(json: String) = edit { it[ExportDefaults] = json }
  suspend fun setFakeProviderEnabled(enabled: Boolean) = edit { it[FakeProvider] = enabled }

  /** Il token in chiaro, decifrato al momento: non passa mai da un Flow. */
  suspend fun endpointToken(): String? {
    val blob = store.data.first()[EndpointTokenBlob] ?: return null
    return try {
      withContext(Dispatchers.IO) { cipher.decrypt(blob) }
    } catch (_: VaultException) {
      null
    }?.takeIf { it.isNotBlank() }
  }

  suspend fun setEndpointToken(token: String?) {
    val trimmed = token?.trim()
    edit { prefs ->
      prefs.materializeTokenProvenance()
      val encrypted = if (trimmed.isNullOrEmpty()) null else withContext(Dispatchers.IO) { cipher.encrypt(trimmed) }
      val before = prefs[EndpointTokenBlob]?.let { blob ->
        try {
          withContext(Dispatchers.IO) { cipher.decrypt(blob) }
        } catch (_: VaultException) {
          null
        }
      }.orEmpty()
      if (encrypted == null) {
        prefs.remove(EndpointTokenBlob)
      } else {
        prefs[EndpointTokenBlob] = encrypted
      }
      if (before != trimmed.orEmpty()) {
        // B2 · Scritto (o tolto) a mano: non e' piu' il token dell'account.
        prefs[EndpointTokenFromAccount] = false
        touchEndpoint(prefs)
      }
    }
  }

  /**
   * Salvataggio atomico dell'endpoint personale (salvataggio manuale, test o QR pairing):
   * cifra il token dentro la transazione prima di toccare gli indirizzi, cosi' un [VaultException]
   * non lascia mai i nuovi URL abbinati a un token vecchio o mancante.
   *
   * @param replaceToken se `true` (QR pairing), un [token] nullo o vuoto rimuove l'eventuale token
   *   precedente; se `false` (form manuale), un [token] vuoto lascia il token esistente.
   */
  suspend fun saveEndpointConfig(
    url: String,
    remoteUrl: String,
    name: String,
    model: String,
    token: String?,
    replaceToken: Boolean = false,
    preferredProvider: TranscriptionProviderId? = null,
  ) {
    val trimmedToken = token?.trim()
    edit { prefs ->
      prefs.materializeTokenProvenance()
      val shouldWriteToken = replaceToken || !trimmedToken.isNullOrEmpty()
      val encrypted = if (!trimmedToken.isNullOrEmpty()) withContext(Dispatchers.IO) { cipher.encrypt(trimmedToken) } else null
      val beforeToken = if (shouldWriteToken) {
        prefs[EndpointTokenBlob]?.let { blob ->
          try {
            withContext(Dispatchers.IO) { cipher.decrypt(blob) }
          } catch (_: VaultException) {
            null
          }
        }.orEmpty()
      } else {
        ""
      }
      var changed = prefs.setIfChanged(EndpointUrl, url.trim().trimEnd('/')) or
        prefs.setIfChanged(EndpointRemoteUrl, remoteUrl.trim().trimEnd('/')) or
        prefs.setIfChanged(EndpointName, name.trim()) or
        prefs.setIfChanged(EndpointModel, model.trim())
      if (shouldWriteToken) {
        if (encrypted == null) prefs.remove(EndpointTokenBlob) else prefs[EndpointTokenBlob] = encrypted
        if (beforeToken != trimmedToken.orEmpty()) {
          changed = true
          // B2 · Il token del QR o del modulo e' di chi l'ha scritto, non dell'account.
          prefs[EndpointTokenFromAccount] = false
        }
      }
      if (preferredProvider != null) prefs[PreferredProvider] = preferredProvider.id
      if (changed) touchEndpoint(prefs)
    }
  }

  // --- Trascrizione, coda e archivio -------------------------------------------------------------
  // Un blocco a parte: le chiavi della coda e del computer di casa, non quelle del sync.

  /** Null: il file intero. Fuori da 5–240 minuti un pezzo non ha senso, e si riporta dentro. */
  suspend fun setCustomMaxMinutes(minutes: Int?) = edit { prefs ->
    if (minutes == null) prefs.remove(CustomMaxMinutes) else prefs[CustomMaxMinutes] = minutes.coerceIn(5, 240)
  }

  suspend fun setCustomChunkAuto(on: Boolean) = edit { it[CustomChunkAuto] = on }

  /** Quello che il computer ha scelto per l'ultima lezione, da `max_minutes_used` (0 = intera). */
  suspend fun setCustomLastMaxMinutes(minutes: Int) = edit { it[CustomLastMaxMinutes] = minutes.coerceAtLeast(0) }

  /**
   * Il permesso delle notifiche si chiede una volta sola, al primo lavoro messo in coda: chi ha
   * detto di no non deve sentirselo richiedere a ogni lezione. Non sta in [PampaSettings] perche'
   * non e' una scelta dell'utente.
   */
  suspend fun notificationPermissionAsked(): Boolean = store.data.first()[NotificationPermissionAsked] ?: false

  suspend fun setNotificationPermissionAsked() = edit { it[NotificationPermissionAsked] = true }

  /**
   * Da quando il computer di casa dichiara «holes» (il companion che non perde piu' pezzi di parlato):
   * 0 finche' non lo si e' mai visto. Le lezioni trascritte dal computer prima di questo momento si
   * possono offrire da rifare (`RetranscribeOffer`). Si scrive una volta sola, la prima.
   */
  val holesSince: Flow<Long> = store.data.map { it[HolesSince] ?: 0L }

  suspend fun markHolesSince(at: Long) = edit { prefs ->
    if ((prefs[HolesSince] ?: 0L) <= 0L) prefs[HolesSince] = at
  }

  /** «Non ora» sull'offerta di ritrascrivere le lezioni di prima: non si ripropone. */
  val holesOfferDismissed: Flow<Boolean> = store.data.map { it[HolesOfferDismissed] ?: false }

  suspend fun setHolesOfferDismissed() = edit { it[HolesOfferDismissed] = true }

  /** B4 · «Nascondi» sulla riga della home che propone di accendere la sincronizzazione con Account Pampa. */
  val syncOfferDismissed: Flow<Boolean> = store.data.map { it[SyncOfferDismissed] ?: false }

  suspend fun setSyncOfferDismissed() = edit { it[SyncOfferDismissed] = true }

  /**
   * I file che il computer di casa ha rifiutato, con quante volte e l'ultima quando.
   *
   * Un file che il server rifiuta sempre (troppo grande, un nome che non gli piace) veniva
   * riprovato a ogni giro, per sempre, e il giro non finiva mai «bene». Qui si conta; l'archivio
   * lo salta dopo qualche rifiuto e ci riprova solo dopo qualche giorno. Una riga per impronta:
   * `sha|volte|millisecondi`.
   */
  suspend fun archiveFailures(): Map<String, ArchiveFailure> =
    (store.data.first()[ArchiveFailures] ?: emptySet()).mapNotNull(ArchiveFailure::decode).associateBy { it.sha256 }

  suspend fun setArchiveFailures(failures: Collection<ArchiveFailure>) = edit { prefs ->
    if (failures.isEmpty()) prefs.remove(ArchiveFailures) else prefs[ArchiveFailures] = failures.map { it.encode() }.toSet()
  }

  /**
   * «Solo sul computer»: le cartelle (con tutto quello che hanno dentro) e le note singole le cui
   * registrazioni e i cui originali non stanno su questo dispositivo. E' una scelta di questo
   * dispositivo — il telefono con poco spazio, non il tablet — quindi non sale sull'indice.
   */
  val computerOnlyFolders: Flow<Set<String>> = store.data.map { it[ComputerOnlyFolders] ?: emptySet() }
  val computerOnlyNotes: Flow<Set<String>> = store.data.map { it[ComputerOnlyNotes] ?: emptySet() }

  suspend fun setComputerOnlyFolder(folderId: String, on: Boolean) = edit { it.toggle(ComputerOnlyFolders, folderId, on) }
  suspend fun setComputerOnlyNote(noteId: String, on: Boolean) = edit { it.toggle(ComputerOnlyNotes, noteId, on) }
  suspend fun setComputerOnlyNotes(noteIds: Collection<String>, on: Boolean) = edit { prefs ->
    noteIds.forEach { prefs.toggle(ComputerOnlyNotes, it, on) }
  }

  /**
   * Le Registrazioni stanno di serie **solo sul computer**: sono l'audio lungo e personale che non si
   * riascolta in autobus, e diciannove ore su un telefono sono gigabyte. Acceso, questo dispositivo
   * le tiene anche qui (il tablet a casa, per esempio). Come le regole di sopra, e' di questo
   * dispositivo e non sale sull'indice.
   */
  val keepPersonalHere: Flow<Boolean> = store.data.map { it[KeepPersonalHere] ?: false }

  suspend fun setKeepPersonalHere(keep: Boolean) = edit { prefs ->
    if (keep) prefs[KeepPersonalHere] = true else prefs.remove(KeepPersonalHere)
  }

  /**
   * «Salta i silenzi» nel lettore (vedi `SilenceSkipper`). Di questo dispositivo e spento di serie:
   * un lettore che salta da solo sorprende chi non l'ha chiesto, e chi l'ha chiesto lo ritrova acceso
   * in ogni sessione — si accende per le registrazioni di ore, ma resta una preferenza di chi ascolta.
   */
  val skipSilence: Flow<Boolean> = store.data.map { it[SkipSilence] ?: false }

  suspend fun setSkipSilence(skip: Boolean) = edit { prefs ->
    if (skip) prefs[SkipSilence] = true else prefs.remove(SkipSilence)
  }

  private fun MutablePreferences.toggle(key: Preferences.Key<Set<String>>, id: String, on: Boolean) {
    val next = (this[key] ?: emptySet()).let { if (on) it + id else it - id }
    if (next.isEmpty()) remove(key) else this[key] = next
  }

  private suspend fun edit(block: suspend (MutablePreferences) -> Unit) {
    store.edit(block)
  }

  /** Un token del sync illeggibile (il Keystore di un altro telefono) vale come assente. */
  private suspend fun decryptSync(blob: String): String? = try {
    withContext(Dispatchers.IO) { syncCipher.decrypt(blob) }
  } catch (_: VaultException) {
    null
  }

  /** B2/B4 · La sessione di adesso e' ancora [expected] (vedi [SyncSessionSnapshot]). */
  private fun Preferences.sessionMatches(expected: SyncSessionSnapshot): Boolean =
    (this[SyncAuthGeneration] ?: 0L) == expected.generation &&
      this[SyncServerUrl].orEmpty() == expected.serverUrl &&
      this[SyncTokenBlob] == expected.tokenBlob &&
      (this[SyncViaPampa] ?: false) == expected.viaPampa &&
      (this[SyncEnabled] ?: false) == expected.enabled &&
      this[SyncPampaAccountId].orEmpty() == expected.pampaAccountId

  private fun MutablePreferences.bumpSyncGeneration() {
    this[SyncAuthGeneration] = (this[SyncAuthGeneration] ?: 0L) + 1
  }

  /** La sessione di questo dispositivo: token, account, modo e id. [SyncOwnerId] resta (vedi [clearSyncSession]). */
  private fun MutablePreferences.removeSyncSession() {
    remove(SyncTokenBlob)
    remove(SyncAccount)
    remove(SyncSessionOwnerId)
    remove(SyncViaPampa)
    remove(SyncPampaAccountId)
    remove(SyncDeviceId)
  }

  /** Un altro server: la sessione e tutto quello che si sapeva dell'account di la'. */
  private fun MutablePreferences.forgetServer() {
    removeSyncSession()
    remove(SyncOwnerId)
    remove(SyncForeignOwner)
    remove(SyncOrphanAttempts)
    remove(SyncReviveRoots)
    bumpSyncGeneration()
  }

  /**
   * B2 · Il token del companion e' arrivato dall'account.
   *
   * Dalla Wave A in poi [EndpointTokenFromAccount] viene scritto in modo esatto ogni volta che il token
   * nasce, cambia o si materializza. Solo per installazioni pre-migrazione prive della chiave (dove una
   * rinomina a mano poteva aver spento [EndpointFromAccount] conservando il token dell'account) vale la
   * regola **fail-closed**: se esiste un token e l'installazione e' associata all'account ([EndpointFromAccount]
   * o [SyncViaPampa]), un'uscita da remoto lo revoca invece di rischiare di lasciare credenziali attive.
   */
  private fun Preferences.tokenFromAccount(): Boolean =
    this[EndpointTokenFromAccount]
      ?: (this[EndpointTokenBlob] != null && (this[EndpointFromAccount] == true || this[SyncViaPampa] == true))

  /**
   * Scrive la provenienza del token prima di cambiare gli indirizzi: dopo, la regola di migrazione leggerebbe
   * un [EndpointFromAccount] che non parla piu' del token.
   */
  private fun MutablePreferences.materializeTokenProvenance() {
    if (this[EndpointTokenFromAccount] == null) this[EndpointTokenFromAccount] = tokenFromAccount()
  }

  private fun Preferences.toSettings(): PampaSettings = PampaSettings(
    onboardingDone = this[OnboardingDone] ?: false,
    language = this[Language] ?: "auto",
    vocabulary = this[Vocabulary] ?: "",
    chunkMinutes = this[ChunkMinutes] ?: 10,
    groqMaxUploadMb = this[GroqMaxUploadMb] ?: 25,
    customMaxMinutes = this[CustomMaxMinutes],
    customChunkAuto = this[CustomChunkAuto] ?: (this[CustomMaxMinutes] == null),
    customLastMaxMinutes = this[CustomLastMaxMinutes],
    openRouterTranscriptionModel = this[OpenRouterTranscriptionModel] ?: "",
    groqTranscriptionModel = this[GroqTranscriptionModel] ?: "whisper-large-v3-turbo",
    mistralTranscriptionModel = this[MistralTranscriptionModel] ?: "voxtral-mini-transcribe-3",
    preferredProvider = TranscriptionProviderId.fromId(this[PreferredProvider]),
    customOnly = this[CustomOnly] ?: false,
    // Missing preference is a fresh install, never implicit consent to paid uploads.
    autoTranscribeOnImport = this[AutoTranscribe] ?: false,
    speakerSeparation = this[SpeakerSeparationKey]?.let { runCatching { SpeakerSeparation.valueOf(it) }.getOrNull() }
      ?: SpeakerSeparation.PERSONAL,
    transcriptMode = dev.pampa.pampanotes.core.transcription.TranscriptMode.fromWire(this[TranscriptModeKey])
      ?: dev.pampa.pampanotes.core.transcription.TranscriptMode.CLEAN,
    endpointUrl = this[EndpointUrl] ?: "",
    endpointRemoteUrl = this[EndpointRemoteUrl] ?: "",
    endpointName = this[EndpointName] ?: "",
    endpointModel = this[EndpointModel] ?: "",
    endpointHasToken = this[EndpointTokenBlob] != null,
    endpointTimeoutMinutes = this[EndpointTimeout] ?: 180,
    endpointUpdatedAt = this[EndpointUpdatedAt] ?: 0L,
    endpointDirty = this[EndpointDirty] ?: false,
    endpointFromAccount = this[EndpointFromAccount] ?: false,
    endpointTokenFromAccount = this[EndpointTokenBlob] != null && tokenFromAccount(),
    archiveEnabled = this[ArchiveEnabled] ?: false,
    archiveOnlyUnmetered = this[ArchiveOnlyUnmetered] ?: true,
    lastArchiveAt = this[LastArchiveAt] ?: 0L,
    mirrorEnabled = this[MirrorEnabled] ?: false,
    syncEnabled = this[SyncEnabled] ?: false,
    syncServerUrl = this[SyncServerUrl] ?: "",
    syncHasToken = this[SyncTokenBlob] != null,
    syncDeviceId = this[SyncDeviceId] ?: "",
    syncDeviceName = this[SyncDeviceName] ?: "",
    syncAccount = this[SyncAccount] ?: "",
    syncSessionOwnerId = this[SyncSessionOwnerId] ?: "",
    syncViaPampa = this[SyncViaPampa] ?: false,
    syncPampaAccountId = this[SyncPampaAccountId] ?: "",
    lastSyncAt = this[LastSyncAt] ?: 0L,
    lastSyncError = this[LastSyncError] ?: "",
    lastSyncErrorKind = this[LastSyncErrorKind]?.let { runCatching { SyncErrorKind.valueOf(it) }.getOrNull() },
    syncAuthGeneration = this[SyncAuthGeneration] ?: 0L,
    refinementEnabled = this[RefinementEnabled] ?: false,
    refinementModel = this[RefinementModel] ?: "",
    refinementPreset = this[RefinementPresetKey]?.let { runCatching { RefinementPreset.valueOf(it) }.getOrNull() } ?: RefinementPreset.CLEAN,
    refinementCustomPrompt = this[RefinementPrompt] ?: "",
    backupFolderUri = this[BackupFolder] ?: "",
    autoBackup = this[AutoBackup] ?: false,
    lastBackupAt = this[LastBackupAt] ?: 0L,
    lastExportPresetId = this[LastExportPreset] ?: "",
    exportDefaultsJson = this[ExportDefaults] ?: "",
    fakeProviderEnabled = this[FakeProvider] ?: false,
    recordingQualityId = this[RecordingQualityId] ?: "standard",
    recordingTrimSilence = this[RecordingTrimSilence] ?: false,
    lockRecordingsSection = this[LockRecordingsSection] ?: false,
    subjectAccentOverride = this[SubjectAccentOverride] ?: true,
  )

  private companion object {
    const val ENDPOINT_ALIAS = "dev.pampa.pampanotes.endpoint"
    const val SYNC_ALIAS = "dev.pampa.pampanotes.sync"

    val OnboardingDone = booleanPreferencesKey("onboarding_done")
    val Language = stringPreferencesKey("language")
    val Vocabulary = stringPreferencesKey("vocabulary")
    val ChunkMinutes = intPreferencesKey("chunk_minutes")
    val OpenRouterTranscriptionModel = stringPreferencesKey("openrouter_transcription_model")
    val GroqTranscriptionModel = stringPreferencesKey("groq_transcription_model")
    val MistralTranscriptionModel = stringPreferencesKey("mistral_transcription_model")
    val GroqMaxUploadMb = intPreferencesKey("groq_max_upload_mb")
    val PreferredProvider = stringPreferencesKey("preferred_provider")
    val CustomOnly = booleanPreferencesKey("custom_only")
    val MirrorEnabled = booleanPreferencesKey("mirror_enabled")
    val AutoTranscribe = booleanPreferencesKey("auto_transcribe")
    val SpeakerSeparationKey = stringPreferencesKey("speaker_separation")
    val TranscriptModeKey = stringPreferencesKey("transcript_mode")
    val EndpointUrl = stringPreferencesKey("endpoint_url")
    val EndpointRemoteUrl = stringPreferencesKey("endpoint_remote_url")
    val EndpointName = stringPreferencesKey("endpoint_name")
    val EndpointModel = stringPreferencesKey("endpoint_model")
    val EndpointTokenBlob = stringPreferencesKey("endpoint_token")
    val EndpointTimeout = intPreferencesKey("endpoint_timeout_minutes")
    val EndpointUpdatedAt = longPreferencesKey("endpoint_updated_at")
    val EndpointDirty = booleanPreferencesKey("endpoint_dirty")
    val EndpointFromAccount = booleanPreferencesKey("endpoint_from_account")
    val EndpointTokenFromAccount = booleanPreferencesKey("endpoint_token_from_account")
    val ArchiveEnabled = booleanPreferencesKey("archive_enabled")
    val ArchiveOnlyUnmetered = booleanPreferencesKey("archive_only_unmetered")
    val LastArchiveAt = longPreferencesKey("last_archive_at")
    val SyncEnabled = booleanPreferencesKey("sync_enabled")
    val SyncServerUrl = stringPreferencesKey("sync_server_url")
    val SyncTokenBlob = stringPreferencesKey("sync_token")
    val SyncDeviceId = stringPreferencesKey("sync_device_id")
    val HandwritingBackfillDone = booleanPreferencesKey("handwriting_backfill_done")
    val TailscaleRemindedFor = longPreferencesKey("tailscale_reminded_for")
    val SyncDeviceName = stringPreferencesKey("sync_device_name")
    val SyncAccount = stringPreferencesKey("sync_account")
    val SyncSessionOwnerId = stringPreferencesKey("sync_session_owner_id")
    val SyncViaPampa = booleanPreferencesKey("sync_via_pampa")
    val SyncPampaAccountId = stringPreferencesKey("sync_pampa_account_id")
    val LastSyncAt = longPreferencesKey("last_sync_at")
    val LastSyncError = stringPreferencesKey("last_sync_error")
    val LastSyncErrorKind = stringPreferencesKey("last_sync_error_kind")
    val SyncAuthGeneration = longPreferencesKey("sync_auth_generation")
    val RefinementEnabled = booleanPreferencesKey("refinement_enabled")
    val RefinementModel = stringPreferencesKey("refinement_model")
    val RefinementPresetKey = stringPreferencesKey("refinement_preset")
    val RefinementPrompt = stringPreferencesKey("refinement_prompt")
    val BackupFolder = stringPreferencesKey("backup_folder")
    val AutoBackup = booleanPreferencesKey("auto_backup")
    val LastBackupAt = longPreferencesKey("last_backup_at")
    val LastExportPreset = stringPreferencesKey("last_export_preset")
    val ExportDefaults = stringPreferencesKey("export_defaults")
    val FakeProvider = booleanPreferencesKey("fake_provider")
    val RecordingQualityId = stringPreferencesKey("recording_quality_id")
    val RecordingTrimSilence = booleanPreferencesKey("recording_trim_silence")
    val LockRecordingsSection = booleanPreferencesKey("lock_recordings_section")
    val SubjectAccentOverride = booleanPreferencesKey("subject_accent_override")

    // --- sincronizzazione: account, orfani, computer di un altro account ---
    val SyncOwnerId = stringPreferencesKey("sync_owner_id")
    val SyncForeignOwner = stringPreferencesKey("sync_foreign_owner")
    val SyncOrphanAttempts = stringPreferencesKey("sync_orphan_attempts")
    val SyncReviveRoots = stringSetPreferencesKey("sync_revive_roots")
    val ComputerForeign = booleanPreferencesKey("computer_foreign")
    val ORPHANS = kotlinx.serialization.serializer<Map<String, Int>>()

    // Trascrizione, coda e archivio.
    val CustomMaxMinutes = intPreferencesKey("custom_max_minutes")
    val CustomChunkAuto = booleanPreferencesKey("custom_chunk_auto")
    val CustomLastMaxMinutes = intPreferencesKey("custom_last_max_minutes")
    val NotificationPermissionAsked = booleanPreferencesKey("notification_permission_asked")
    val ArchiveFailures = stringSetPreferencesKey("archive_failures")
    val HolesSince = longPreferencesKey("holes_since")
    val HolesOfferDismissed = booleanPreferencesKey("holes_offer_dismissed")
    val SyncOfferDismissed = booleanPreferencesKey("sync_offer_dismissed")

    // «Solo sul computer», per dispositivo.
    val ComputerOnlyFolders = stringSetPreferencesKey("computer_only_folders")
    val ComputerOnlyNotes = stringSetPreferencesKey("computer_only_notes")
    val KeepPersonalHere = booleanPreferencesKey("keep_personal_here")
    // Date vere e «Riprendi ad ascoltare».
    val LastListenedKey = stringPreferencesKey("last_listened")
    val SkipSilence = booleanPreferencesKey("skip_silence")
    // «_v2» (28/09): il primo giro aveva preso per vere le date che Samsung Notes riscrive
    // condividendo, e ci si ripassa una volta con la regola nuova ([RecordingDate.rewrittenAtShare]).
    val RealDatesPending = stringSetPreferencesKey("real_dates_pending_v2")
    val SdocxRepairPending = stringSetPreferencesKey("sdocx_repair_pending")
    val SdocxRepairLastTry = longPreferencesKey("sdocx_repair_last_try")
    // Aggiornamenti dell'app.
    val UpdateLastCheck = longPreferencesKey("update_last_check")
    val UpdateIgnored = stringPreferencesKey("update_ignored")
    val UpdateBeta = booleanPreferencesKey("update_beta")
  }
}

/** Un file che il computer di casa ha rifiutato: quante volte, e l'ultima quando. */
data class ArchiveFailure(val sha256: String, val count: Int, val lastAt: Long) {
  internal fun encode(): String = "$sha256|$count|$lastAt"

  companion object {
    internal fun decode(raw: String): ArchiveFailure? {
      val parts = raw.split('|')
      if (parts.size != 3) return null
      return ArchiveFailure(parts[0], parts[1].toIntOrNull() ?: return null, parts[2].toLongOrNull() ?: return null)
    }
  }
}

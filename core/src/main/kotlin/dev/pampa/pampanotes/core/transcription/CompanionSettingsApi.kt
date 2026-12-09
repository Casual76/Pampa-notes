package dev.pampa.pampanotes.core.transcription

import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** La scheda video del computer di casa, come la descrive `/health`. */
data class CompanionGpu(val name: String, val totalGb: Double?, val freeGb: Double?)

/** Quanta memoria video il companion pensa di usare, e con che cosa. */
data class VramEstimate(
  val estimateGb: Double,
  /** Il tetto: quello misurato (automatico) o quello indicato a mano. Null se il companion non lo dice. */
  val budgetGb: Double? = null,
  val batchSize: Int? = null,
  val model: String? = null,
  val computeType: String? = null,
  val mode: VramMode? = null,
) {
  /** La stima non ci sta: il companion dimezzera' i lotti, e alla peggio passera' al processore. */
  val exceedsBudget: Boolean get() = budgetGb != null && estimateGb > budgetGb
}

enum class VramMode(val wire: String) {
  /** La misura il computer, a ogni avvio del modello. */
  AUTO("auto"),

  /** La indica l'utente: per un PC dove la scheda serve anche ad altro. */
  MANUAL("manual");

  companion object {
    fun from(value: String?): VramMode? = entries.firstOrNull { it.wire.equals(value?.trim(), ignoreCase = true) }
  }
}

/**
 * Le impostazioni del companion che l'app sa cambiare.
 *
 * Quelle che non sa cambiare ([computeType], [batchSizeMax], [idleMinutes]) si rimandano come sono
 * arrivate: un POST che le omettesse potrebbe riportarle al default su un companion che non fa merge.
 */
data class CompanionSettings(
  val model: String,
  val computeType: String? = null,
  val vramMode: VramMode = VramMode.AUTO,
  val vramGb: Double? = null,
  val batchSizeMax: Int? = null,
  val idleMinutes: Int? = null,
  /**
   * Companion 1.2.0: il modo di serie di Cohere sul computer, il Whisper del ripiego e se rifare i
   * tempi con l'allineatore di WhisperX. Si leggono e basta: l'app non li cambia (il modo lo manda per
   * richiesta, vedi [TranscribeRequest.transcriptMode]) e non li rimanda ([CompanionSettingsJson.encode]).
   * Il companion che li conosce fonde le chiavi mandate con le sue, e rimandarle scriverebbe in
   * `config.json` i valori di serie di oggi; uno di prima rifiuterebbe le chiavi che non conosce.
   * Null quando il companion non li dice.
   */
  val transcriptMode: String? = null,
  val whisperModel: String? = null,
  val cohereRealign: Boolean? = null,
)

/** Cosa si sa del computer di casa, per la pagina Trascrizione. */
sealed interface CompanionStatus {
  /** Nessun indirizzo: non c'e' niente da chiedere. */
  data object Unconfigured : CompanionStatus

  /** Non risponde: spento, fuori rete, o Tailscale giu'. */
  data object Unreachable : CompanionStatus

  /** Risponde, ma e' un companion di prima: `/health` non parla di memoria video. */
  data object Unsupported : CompanionStatus

  /**
   * Risponde e dice tutto.
   *
   * @param gpu null quando trascrive col processore.
   * @param settings null quando le impostazioni non si possono leggere: chi parla non e' il
   *   proprietario (un ospite, un codice sbagliato), o l'amministrazione non c'e'. La scheda si
   *   mostra lo stesso, senza niente da cambiare ([canEdit] falso).
   */
  data class Ready(
    val gpu: CompanionGpu?,
    val vram: VramEstimate?,
    val settings: CompanionSettings?,
    val canEdit: Boolean,
    /** «Chi parla»: il computer sa separare le voci ([CompanionFeatures.DIARIZE], cioe' ha il token). */
    val diarize: Boolean = false,
    /**
     * Il companion sa che cos'e' «Chi parla» (`/health` ha `diarization`), anche senza token. Falso
     * per uno di prima: allora non serve un token, serve aggiornarlo, e la pagina lo dice.
     */
    val speakersKnown: Boolean = true,
    /** Accetta modello, memoria e lotto per una trascrizione sola ([CompanionFeatures.JOB_OPTIONS]). */
    val jobOptions: Boolean = false,
    /** Accetta «Testo» pulito o fedele per richiesta ([CompanionFeatures.TRANSCRIPT_MODE]). */
    val transcriptMode: Boolean = false,
    /** Cohere Transcribe 2 c'e' sul computer ([CompanionFeatures.COHERE], o `engines.cohere`). */
    val cohere: Boolean = false,
    /** I modelli che il computer accetta, dalle sue impostazioni (`models`); vuoto per un ospite. */
    val models: List<String> = emptyList(),
    /** Il modello che `/health` dice in uso: per chi non legge le impostazioni (un ospite). */
    val model: String? = null,
    /** I motori installati (`engines`), null per un companion di prima. */
    val engines: CompanionEngines? = null,
    /** Il modo di serie del computer (`transcript_mode` di `/health`), null se non lo dice. */
    val defaultTranscriptMode: TranscriptMode? = null,
  ) : CompanionStatus {
    /** Cohere Transcribe 2 si puo' scegliere come modello: il computer lo ha, o lo elenca. */
    val offersCohere: Boolean get() = cohere || CompanionModels.COHERE in models

    /**
     * Le lezioni le trascrive Cohere Transcribe 2: c'e', ed e' il modello scelto sul computer (dalle
     * impostazioni, o da `/health` per chi non le legge). Allora il Vocabolario non conta, se non per
     * Whisper quando fa da ripiego.
     */
    val usesCohere: Boolean get() = cohere && CompanionModels.isCohere(settings?.model ?: model)
  }
}

/** Com'e' andato un salvataggio. */
sealed interface CompanionSaveResult {
  data class Saved(val estimate: VramEstimate?) : CompanionSaveResult

  /** Il companion ha detto di no: le credenziali non sono del proprietario. */
  data object Forbidden : CompanionSaveResult

  data class Failed(val code: String) : CompanionSaveResult
}

/**
 * Le impostazioni della memoria video del computer di casa, lette e scritte dall'app.
 *
 * Il companion le tiene nel suo `config.json`; il posto in cui si decide pero' e' il telefono,
 * perche' e' li' che si vede il risultato — una lezione trascritta in dieci minuti o in quaranta —
 * e sul PC non c'e' una finestra da aprire. Tre chiamate:
 *
 * - `GET /health` (niente credenziali): `gpu` e `vram`, per la scheda «RTX 4070 Ti · 12 GB» e la
 *   stima di adesso. Un companion vecchio non li ha: la sezione non si mostra.
 * - `GET/POST /v1/admin/settings`: leggere e salvare, solo il proprietario.
 * - `POST /v1/admin/estimate`: la stessa stima per delle impostazioni non ancora salvate, cosi' la
 *   pagina dice «circa 3,1 GB» mentre si sceglie, prima di scrivere niente.
 *
 * Le credenziali sono quelle di una trascrizione ([ComputerAuth]: il biglietto dell'account o il
 * codice scritto a mano), e l'indirizzo lo sceglie [EndpointResolver] come per ogni altra chiamata.
 * Tutto quello che arriva e' tollerante: un campo che manca e' un campo che non si mostra.
 */
@Singleton
class CompanionSettingsApi @Inject constructor(
  private val http: TranscriptionHttp,
  private val resolver: EndpointResolver,
  private val settingsStore: PampaSettingsStore,
  private val auth: ComputerAuth,
) {

  suspend fun status(): CompanionStatus {
    val base = base() ?: return CompanionStatus.Unconfigured
    val health = try {
      http.getJson("${root(base)}/health", emptyMap(), readTimeoutMillis = TIMEOUT_MS)
    } catch (error: Throwable) {
      if (error is CancellationException) throw error
      return CompanionStatus.Unreachable
    }
    val features = OpenAiCompatProvider.parseFeatures(health)
    // Il companion che non perde piu' pezzi: la prima volta che lo si vede, da qui (vedi `holesSince`).
    if (CompanionFeatures.HOLES in features) settingsStore.markHolesSince(System.currentTimeMillis())
    val parsed = CompanionSettingsJson.parseHealth(health) ?: return CompanionStatus.Unsupported

    val answer = runCatching { authorized { headers -> http.getJson("$base/admin/settings", headers, readTimeoutMillis = TIMEOUT_MS) } }
      .onFailure { if (it is CancellationException) throw it }
      .getOrNull()
    val settings = answer?.let(CompanionSettingsJson::parseSettings)
    val engines = CompanionSettingsJson.parseEngines(health)
    return CompanionStatus.Ready(
      gpu = parsed.gpu, vram = parsed.vram, settings = settings, canEdit = settings != null,
      diarize = CompanionFeatures.DIARIZE in features,
      speakersKnown = (health as? JsonObject)?.containsKey("diarization") == true,
      jobOptions = CompanionFeatures.JOB_OPTIONS in features,
      transcriptMode = CompanionFeatures.TRANSCRIPT_MODE in features,
      cohere = CompanionFeatures.COHERE in features || engines?.cohere == true,
      models = settings?.let { CompanionSettingsJson.parseModels(answer) }.orEmpty(),
      model = CompanionSettingsJson.parseHealthModel(health),
      engines = engines,
      defaultTranscriptMode = CompanionSettingsJson.parseDefaultTranscriptMode(health),
    )
  }

  /**
   * B5 · Il computer di casa accetta ospiti adesso, come lo dice lui (`/health` → `guests`: ha `owner` e
   * `index_url` nel suo `config.json`). Null quando non si sa: nessun computer, non risponde, o un companion di
   * prima che non lo dichiara.
   */
  suspend fun acceptsGuests(): Boolean? {
    val base = base() ?: return null
    val health = try {
      http.getJson("${root(base)}/health", emptyMap(), readTimeoutMillis = TIMEOUT_MS)
    } catch (error: Throwable) {
      if (error is CancellationException) throw error
      return null
    }
    return CompanionSettingsJson.guestsCapability(health)
  }

  /** La stima per delle impostazioni non salvate. Null se il companion non sa farla. */
  suspend fun estimate(settings: CompanionSettings): VramEstimate? {
    val base = base() ?: return null
    return runCatching {
      authorized { headers -> http.postJson("$base/admin/estimate", headers, CompanionSettingsJson.encode(settings), readTimeoutMillis = TIMEOUT_MS) }
    }.onFailure { if (it is CancellationException) throw it }
      .getOrNull()
      ?.let(CompanionSettingsJson::parseEstimate)
  }

  suspend fun save(settings: CompanionSettings): CompanionSaveResult {
    val base = base() ?: return CompanionSaveResult.Failed("empty")
    return try {
      val body = authorized { headers -> http.postJson("$base/admin/settings", headers, CompanionSettingsJson.encode(settings), readTimeoutMillis = TIMEOUT_MS) }
      CompanionSaveResult.Saved(CompanionSettingsJson.parseEstimate(body))
    } catch (error: Throwable) {
      if (error is CancellationException) throw error
      when (val mapped = TranscriptionError.from(error)) {
        is TranscriptionError.Unauthorized -> CompanionSaveResult.Forbidden
        else -> CompanionSaveResult.Failed(mapped.code)
      }
    }
  }

  private suspend fun base(): String? {
    val settings = settingsStore.current()
    val endpoint = resolver.resolve(settings.endpointUrl, settings.endpointRemoteUrl) ?: return null
    return OpenAiCompatProvider.normalize(endpoint.url)
  }

  private fun root(base: String) = base.removeSuffix("/v1")

  private suspend fun <T> authorized(block: suspend (Map<String, String>) -> T): T = auth.call(
    isUnauthorized = { TranscriptionError.from(it) is TranscriptionError.Unauthorized },
    rejected = { TranscriptionError.Unauthorized(CompanionAuth.ACCOUNT_REJECTED) },
  ) { bearer ->
    block(bearer?.takeIf { it.isNotBlank() }?.let { mapOf("Authorization" to "Bearer $it") } ?: emptyMap())
  }

  private companion object {
    /** Domande piccole: se il PC non risponde in otto secondi, la pagina dice che non risponde. */
    const val TIMEOUT_MS = 8_000
  }
}

/**
 * Il JSON del companion, letto e scritto. Puro: si prova in JVM.
 *
 * Ogni lettura accetta la forma piatta e quella dentro un contenitore (`{"settings": {...}}`,
 * `{"vram": {...}}`, `{"estimate": {...}}`): il companion lo scrive un altro agente, e una forma
 * sola sarebbe una scommessa.
 */
object CompanionSettingsJson {

  data class Health(val gpu: CompanionGpu?, val vram: VramEstimate?)

  /** `gpu` e `vram` da `/health`. Null quando `vram` non c'e': un companion che non sa di memoria video. */
  /**
   * B5 · `guests` di `/health`: vero se il companion sa verificare gli ospiti col Worker. Null se il campo non
   * c'e' o non e' un booleano (un companion di prima, una risposta che non e' quella).
   */
  fun guestsCapability(element: JsonElement?): Boolean? {
    val value = (element as? JsonObject)?.get("guests") as? JsonPrimitive ?: return null
    if (value.isString) return null
    return value.content.toBooleanStrictOrNull()
  }

  fun parseHealth(element: JsonElement?): Health? {
    val root = element as? JsonObject ?: return null
    val vramElement = root["vram"]
    if (vramElement !is JsonObject) return null
    return Health(gpu = parseGpu(root["gpu"]), vram = parseEstimate(vramElement))
  }

  fun parseGpu(element: JsonElement?): CompanionGpu? {
    val gpu = element as? JsonObject ?: return null
    val name = gpu.string("name")?.takeIf { it.isNotBlank() } ?: return null
    return CompanionGpu(name = name, totalGb = gpu.double("total_gb"), freeGb = gpu.double("free_gb"))
  }

  fun parseEstimate(element: JsonElement?): VramEstimate? {
    val root = element as? JsonObject ?: return null
    val obj = listOf("vram", "estimate").firstNotNullOfOrNull { root[it] as? JsonObject } ?: root
    val estimate = obj.double("estimate_gb") ?: return null
    return VramEstimate(
      estimateGb = estimate,
      budgetGb = obj.double("budget_gb"),
      batchSize = obj.int("batch_size"),
      model = obj.string("model"),
      computeType = obj.string("compute_type"),
      mode = VramMode.from(obj.string("mode") ?: obj.string("vram_mode")),
    )
  }

  fun parseSettings(element: JsonElement?): CompanionSettings? {
    val root = element as? JsonObject ?: return null
    val obj = root["settings"] as? JsonObject ?: root
    val model = obj.string("model")?.takeIf { it.isNotBlank() } ?: return null
    return CompanionSettings(
      model = model,
      computeType = obj.string("compute_type"),
      vramMode = VramMode.from(obj.string("vram_mode")) ?: VramMode.AUTO,
      vramGb = obj.double("vram_gb"),
      batchSizeMax = obj.int("batch_size_max"),
      idleMinutes = obj.int("idle_minutes"),
      transcriptMode = obj.string("transcript_mode")?.takeIf { it.isNotBlank() },
      whisperModel = obj.string("whisper_model")?.takeIf { it.isNotBlank() },
      cohereRealign = obj.primitive("cohere_realign")?.takeUnless { it.isString }?.content?.toBooleanStrictOrNull(),
    )
  }

  /** I modelli che il computer accetta (`models` della risposta delle impostazioni); vuoto se non li dice. */
  fun parseModels(element: JsonElement?): List<String> {
    val array = (element as? JsonObject)?.get("models") as? JsonArray ?: return emptyList()
    return array.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim()?.takeIf(String::isNotEmpty) }
  }

  /** `engines` di `/health` (companion 1.2.0): i motori sul PC. Null per un companion di prima. */
  fun parseEngines(element: JsonElement?): CompanionEngines? {
    val engines = (element as? JsonObject)?.get("engines") as? JsonObject ?: return null
    return CompanionEngines(
      cohere = engines.primitive("cohere")?.takeUnless { it.isString }?.content?.toBooleanStrictOrNull() == true,
      whisper = engines.string("whisper")?.takeIf { it.isNotBlank() },
      whisperReady = engines.primitive("whisper_ready")?.takeUnless { it.isString }?.content?.toBooleanStrictOrNull(),
    )
  }

  /** Il modo di serie del computer (`transcript_mode` di `/health`); null se non c'e' o non si conosce. */
  fun parseDefaultTranscriptMode(element: JsonElement?): TranscriptMode? =
    TranscriptMode.fromWire((element as? JsonObject)?.string("transcript_mode"))

  /** Il modello che `/health` dice in uso (`model`); null se non c'e'. */
  fun parseHealthModel(element: JsonElement?): String? =
    (element as? JsonObject)?.string("model")?.takeIf { it.isNotBlank() }

  /** Il corpo di un POST: i campi che ci sono. In automatico `vram_gb` non si manda. */
  fun encode(settings: CompanionSettings): String = buildJsonObject {
    put("model", settings.model)
    settings.computeType?.let { put("compute_type", it) }
    put("vram_mode", settings.vramMode.wire)
    if (settings.vramMode == VramMode.MANUAL) settings.vramGb?.let { put("vram_gb", it) }
    settings.batchSizeMax?.let { put("batch_size_max", it) }
    settings.idleMinutes?.let { put("idle_minutes", it) }
    // `transcript_mode`, `whisper_model` e `cohere_realign` no: vedi [CompanionSettings.transcriptMode].
  }.toString()

  private fun JsonObject.primitive(key: String): JsonPrimitive? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }
  private fun JsonObject.string(key: String): String? = primitive(key)?.content
  private fun JsonObject.double(key: String): Double? = primitive(key)?.let { it.doubleOrNull ?: it.content.toDoubleOrNull() }
  private fun JsonObject.int(key: String): Int? = primitive(key)?.let { it.intOrNull ?: it.doubleOrNull?.toInt() }
}

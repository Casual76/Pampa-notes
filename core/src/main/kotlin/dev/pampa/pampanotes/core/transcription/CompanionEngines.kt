package dev.pampa.pampanotes.core.transcription

/**
 * Come scrive Cohere Transcribe 2 sul computer di casa (companion 1.2.0, `transcript_mode`).
 *
 * [CLEAN] toglie «ehm» e le parole ripetute **mentre ascolta**: e' il modello che trascrive cosi', non
 * un secondo modello che riscrive il testo, quindi i tempi delle parole restano veri. [VERBATIM] li
 * tiene. Di serie pulito (scelta di Alessio del 9/12). Whisper, quando fa da ripiego, non ha modi: la
 * risposta dice `transcript_mode: null`.
 */
enum class TranscriptMode(val wire: String) {
  CLEAN("clean"),
  VERBATIM("verbatim"),
  ;

  companion object {
    /** Null per un valore che l'app non conosce: un modo nuovo del companion non diventa un altro. */
    fun fromWire(value: String?): TranscriptMode? = entries.firstOrNull { it.wire == value?.trim()?.lowercase() }
  }
}

/** I nomi dei modelli del computer di casa che l'app tratta in modo speciale. */
object CompanionModels {
  /** Cohere Transcribe 2, come lo chiama il companion (`model`, `job_model`, `model_used`). */
  const val COHERE = "cohere-transcribe-2"

  /** La stessa regola del companion (`cohere_engine.is_cohere`): il nome comincia con «cohere». */
  fun isCohere(name: String?): Boolean = name?.trim()?.lowercase()?.startsWith("cohere") == true
}

/**
 * I motori installati sul computer, da `/health` → `engines` (companion 1.2.0): Cohere (venv e modello)
 * e il Whisper del ripiego, che si scarica solo quando serve ([whisperReady] falso finche' non c'e').
 */
data class CompanionEngines(
  val cohere: Boolean,
  /** Il nome del Whisper del ripiego (`large-v3`...), null se il companion non lo dice. */
  val whisper: String?,
  /** Il Whisper del ripiego e' gia' sul PC; null se il companion non lo dice. */
  val whisperReady: Boolean?,
)

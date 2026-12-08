package dev.pampa.pampanotes.core.importing

import dev.pampa.pampanotes.core.db.SourceKind

/**
 * B1 · Che cosa chiede un file per essere importato: un classificatore solo, per il foglio di condivisione
 * (`ShareInSaver`, che sceglie fra salvare subito e passare al wizard) e per il wizard (`ImportViewModel`,
 * che divide i lotti misti). Prima ognuno aveva il suo elenco di estensioni, e un `.oga` o un `.wma` finivano
 * salvati dal foglio come allegati invece di arrivare al wizard come registrazioni.
 *
 * Dal nome (e dal MIME dichiarato, quando c'e') con le stesse regole dell'importatore ([MimeSniffer]); dopo
 * l'ispezione, da quello che l'importatore ha davvero trovato ([of] su un [ImportCandidate]).
 */
object ImportFileKinds {

  enum class Kind {
    /** Un pacchetto Pampa Notes (`.pn`): anteprima, «aggiorna o copia», cartelle originali. */
    PAMPA_BUNDLE,

    /** Una nota di Samsung Notes (`.sdocx`): il percorso corto, e «Aggiorna» su una nota gia' importata. */
    SAMSUNG_NOTE,

    /** Una registrazione: sessioni, giorni, trascrizione. */
    AUDIO,

    /** Testo, PDF, DOCX, immagini: si salvano anche direttamente dal foglio. */
    DOCUMENT,
  }

  /** Dal nome, come lo legge l'importatore. */
  fun of(name: String, declaredMime: String? = null): Kind {
    if (MimeSniffer.isPampa(name, declaredMime)) return Kind.PAMPA_BUNDLE
    return when (MimeSniffer.sniff(name, declaredMime)) {
      SourceKind.SDOCX -> Kind.SAMSUNG_NOTE
      SourceKind.AUDIO -> Kind.AUDIO
      else -> Kind.DOCUMENT
    }
  }

  /** Da quello che l'ispezione ha trovato: un pacchetto riconosciuto dentro uno ZIP vale come pacchetto. */
  fun of(candidate: ImportCandidate): Kind = when {
    candidate.bundle != null -> Kind.PAMPA_BUNDLE
    candidate.kind == SourceKind.SDOCX || candidate.sdocx != null -> Kind.SAMSUNG_NOTE
    candidate.isAudio -> Kind.AUDIO
    else -> Kind.DOCUMENT
  }

  /** Il file chiede il wizard completo (pacchetti, Samsung Notes, registrazioni). */
  fun needsWizard(name: String, declaredMime: String? = null): Boolean = of(name, declaredMime) != Kind.DOCUMENT

  /**
   * Un pacchetto e una nota di Samsung Notes si importano uno per volta: il pacchetto ha la sua anteprima, e
   * «Aggiorna» vale solo per una nota Samsung da sola. Insieme ad altri file bloccavano il wizard o perdevano
   * l'aggiornamento.
   */
  fun handledAlone(kind: Kind): Boolean = kind == Kind.PAMPA_BUNDLE || kind == Kind.SAMSUNG_NOTE

  /**
   * Divide un lotto nei gruppi che il wizard sa prendere uno dopo l'altro: ogni pacchetto e ogni nota di Samsung
   * Notes da soli, tutto il resto insieme, nel posto del suo primo elemento. Un lotto che non ha bisogno di
   * essere diviso torna intero, in un gruppo solo; uno vuoto non ha gruppi.
   */
  fun <T> splitForWizard(items: List<T>, kindOf: (T) -> Kind): List<List<T>> {
    val groups = ArrayList<MutableList<T>>()
    var rest: MutableList<T>? = null
    for (item in items) {
      if (handledAlone(kindOf(item))) {
        groups += mutableListOf(item)
      } else {
        val together = rest ?: mutableListOf<T>().also { created ->
          rest = created
          groups += created
        }
        together += item
      }
    }
    return groups
  }
}

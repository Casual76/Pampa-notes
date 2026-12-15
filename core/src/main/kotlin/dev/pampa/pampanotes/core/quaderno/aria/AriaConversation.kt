package dev.pampa.pampanotes.core.quaderno.aria

/** Chiave di deduplica immutabile di una zona visiva tra i turni di una stessa conversazione Aria (T22). */
data class ZoneKey(
  val noteId: String,
  val revision: Long,
  val pageId: String,
  val area: SheetArea,
  val objects: Set<String> = emptySet(),
)

fun LightRegion.toZoneKey(): ZoneKey = ZoneKey(note.id, note.revision, pageId, area, objects)

enum class ConversationTurnKind { CHAT, SUMMARY, GRAMMAR, TRANSCRIPT }

/** Delta esatto di ciò che un turno aggiunge, riusa o invalida rispetto ai turni precedenti. */
data class TurnDelta(
  val newZones: List<LightRegion> = emptyList(),
  val reusedZones: List<LightRegion> = emptyList(),
  val invalidatedZones: List<LightRegion> = emptyList(),
  val transcriptCalls: Int = 0,
  val characters: Int = 0,
  val newPixels: Long = 0L,
)

/** Singolo turno registrato nella sessione locale Aria (vive in memoria sul ViewModel, mai su disco/Bundle). */
data class AriaTurn(
  val id: Int,
  val kind: ConversationTurnKind,
  val prompt: String,
  val revisions: Map<String, Long>,
  val delta: TurnDelta,
  val typed: TypedContext? = null,
  val transcript: TranscriptContext? = null,
  val stale: Boolean = false,
)

/**
 * Q10 (`LEZIONE.md` §2, T22) · Stato puro multi-turno di Aria:
 * - Deduplica le zone visive già acquisite sulla stessa `(noteId, revision, pageId, area, objects)` così i turni
 *   successivi non reinviano pixel già noti.
 * - Se una nota avanza di revisione tra un turno e l'altro, invalida esplicitamente tutte le zone della revisione
 *   precedente e marca i turni toccati come `stale = true` (mai riusare un'immagine obsoleta come attuale).
 * - Traccia in modo deterministico `totalTranscriptCalls` (`0` sui turni ordinari, `+1` solo su chiamata esplicita).
 */
class AriaConversationState {
  private val _turns = mutableListOf<AriaTurn>()
  private val knownZones = LinkedHashMap<ZoneKey, LightRegion>()
  private val knownRevisions = mutableMapOf<String, Long>()
  private var nextId = 1
  private var unrefreshedStale = false
  private var _totalTurns = 0
  private var _totalNewZones = 0
  private var _totalReusedZones = 0
  private var _totalInvalidatedZones = 0
  private var _totalTranscriptCalls = 0
  private var _totalCharacters = 0
  private var _totalNewPixels = 0L

  val turns: List<AriaTurn> get() = _turns.toList()
  val activeZoneKeys: Set<ZoneKey> get() = knownZones.keys.toSet()
  val totalTurns: Int get() = _totalTurns
  val totalNewZones: Int get() = _totalNewZones
  val totalReusedZones: Int get() = _totalReusedZones
  val totalInvalidatedZones: Int get() = _totalInvalidatedZones
  val totalTranscriptCalls: Int get() = _totalTranscriptCalls
  val totalCharacters: Int get() = _totalCharacters
  val totalNewPixels: Long get() = _totalNewPixels
  val hasStaleTurns: Boolean get() = _turns.any { it.stale }
  /** `true` solo finché esistono turni obsoleti non ancora riallineati con un aggiornamento esplicito del contesto. */
  val hasUnrefreshedStale: Boolean get() = unrefreshedStale

  fun markContextRefreshed() {
    unrefreshedStale = false
  }

  fun recordChatTurn(
    revisions: Map<String, Long>,
    chat: ChatContext,
    excluded: Set<LightRegion> = emptySet(),
    prompt: String = "",
  ): AriaTurn {
    val invalidated = invalidateChangedNotes(revisions)
    val included = chat.images.filterNot { it in excluded }
    val newZones = mutableListOf<LightRegion>()
    val reusedZones = mutableListOf<LightRegion>()
    for (region in included) {
      val key = region.toZoneKey()
      if (key in knownZones) {
        reusedZones += region
      } else {
        while (knownZones.size >= MAX_KNOWN_ZONES) {
          knownZones.entries.iterator().let { if (it.hasNext()) { it.next(); it.remove() } }
        }
        knownZones[key] = region
        newZones += region
      }
    }
    val newPixels = if (chat.images.isEmpty()) 0L else {
      val perImage = (chat.pixels / chat.images.size).coerceAtLeast(0L)
      perImage * newZones.size
    }
    val delta = TurnDelta(
      newZones = newZones,
      reusedZones = reusedZones,
      invalidatedZones = invalidated,
      transcriptCalls = 0,
      characters = chat.typed.utf16,
      newPixels = newPixels,
    )
    return appendTurn(
      AriaTurn(
        id = nextId++,
        kind = ConversationTurnKind.CHAT,
        prompt = prompt,
        revisions = revisions.toMap(),
        delta = delta,
        typed = chat.typed,
      ),
    )
  }

  fun recordShortcutTurn(
    revisions: Map<String, Long>,
    typed: TypedContext,
    kind: ConversationTurnKind,
    prompt: String = "",
  ): AriaTurn {
    require(kind == ConversationTurnKind.SUMMARY || kind == ConversationTurnKind.GRAMMAR)
    val invalidated = invalidateChangedNotes(revisions)
    val delta = TurnDelta(
      invalidatedZones = invalidated,
      transcriptCalls = 0,
      characters = typed.utf16,
      newPixels = 0L,
    )
    return appendTurn(
      AriaTurn(
        id = nextId++,
        kind = kind,
        prompt = prompt,
        revisions = revisions.toMap(),
        delta = delta,
        typed = typed,
      ),
    )
  }

  fun recordTranscriptTurn(
    transcript: TranscriptContext,
    prompt: String = "",
  ): AriaTurn {
    val revisions = mapOf(transcript.window.note.id to transcript.window.note.revision)
    val invalidated = invalidateChangedNotes(revisions)
    val delta = TurnDelta(
      invalidatedZones = invalidated,
      transcriptCalls = 1,
      characters = transcript.utf16,
      newPixels = 0L,
    )
    return appendTurn(
      AriaTurn(
        id = nextId++,
        kind = ConversationTurnKind.TRANSCRIPT,
        prompt = prompt,
        revisions = revisions,
        delta = delta,
        transcript = transcript,
      ),
    )
  }

  fun reset() {
    _turns.clear()
    knownZones.clear()
    knownRevisions.clear()
    nextId = 1
    unrefreshedStale = false
    _totalTurns = 0
    _totalNewZones = 0
    _totalReusedZones = 0
    _totalInvalidatedZones = 0
    _totalTranscriptCalls = 0
    _totalCharacters = 0
    _totalNewPixels = 0L
  }

  private fun invalidateChangedNotes(revisions: Map<String, Long>): List<LightRegion> {
    val changedNotes = hashSetOf<String>()
    for ((noteId, rev) in revisions) {
      val prior = knownRevisions[noteId]
      if (prior != null && prior != rev) {
        changedNotes += noteId
      }
      knownRevisions[noteId] = rev
    }
    if (changedNotes.isEmpty()) return emptyList()
    val invalidated = mutableListOf<LightRegion>()
    val iter = knownZones.entries.iterator()
    while (iter.hasNext()) {
      val (key, region) = iter.next()
      if (key.noteId in changedNotes && key.revision != revisions[key.noteId]) {
        invalidated += region
        iter.remove()
      }
    }
    var markedAny = false
    for (i in _turns.indices) {
      val turn = _turns[i]
      if (!turn.stale && turn.revisions.any { (nid, rev) -> nid in changedNotes && rev != revisions[nid] }) {
        _turns[i] = turn.copy(stale = true)
        markedAny = true
      }
    }
    if (markedAny) unrefreshedStale = true
    return invalidated
  }

  private fun appendTurn(turn: AriaTurn): AriaTurn {
    if (_turns.size >= MAX_TURNS) _turns.removeAt(0)
    _turns += turn
    _totalTurns++
    _totalNewZones += turn.delta.newZones.size
    _totalReusedZones += turn.delta.reusedZones.size
    _totalInvalidatedZones += turn.delta.invalidatedZones.size
    _totalTranscriptCalls += turn.delta.transcriptCalls
    _totalCharacters += turn.delta.characters
    _totalNewPixels += turn.delta.newPixels
    return turn
  }

  companion object {
    const val MAX_TURNS = 64
    const val MAX_KNOWN_ZONES = 256
  }
}

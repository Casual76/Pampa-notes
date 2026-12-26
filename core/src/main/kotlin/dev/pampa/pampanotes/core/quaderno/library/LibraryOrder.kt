package dev.pampa.pampanotes.core.quaderno.library

import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import java.text.Collator
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** N3/D55 · Ordinamento ricordato per cartella: creazione di serie (D55), oppure modifica o titolo. */
@Serializable
enum class NoteSort {
  CREATED,
  MODIFIED,
  TITLE,
}

/** D55 · In che ordine la biblioteca mostra le note. */
object LibraryOrder {
  /** Dentro una cartella: per data di creazione, la più recente prima. A parità (un'importazione a gruppi nello stesso
   * millisecondo) decide l'identità, così l'ordine non cambia con quello del catalogo. */
  fun byCreation(notes: List<NoteInfo>): List<NoteInfo> =
    notes.sortedWith(compareByDescending<NoteInfo> { it.createdAt }.thenBy { it.id })

  /** Per ultima modifica, dalla più recente. A parità decide l'identità. */
  fun byModified(notes: List<NoteInfo>): List<NoteInfo> =
    notes.sortedWith(compareByDescending<NoteInfo> { it.updatedAt }.thenBy { it.id })

  /** Per titolo (senza distinzione di maiuscole né accenti; le note senza titolo stanno in fondo). */
  fun byTitle(notes: List<NoteInfo>, locale: Locale = Locale.getDefault()): List<NoteInfo> {
    val collator = Collator.getInstance(locale).apply { strength = Collator.PRIMARY }
    return notes.sortedWith { a, b ->
      val ta = a.title.trim()
      val tb = b.title.trim()
      when {
        ta.isEmpty() && tb.isEmpty() -> compareValuesBy(b, a) { it.createdAt }.takeIf { it != 0 } ?: a.id.compareTo(b.id)
        ta.isEmpty() -> 1
        tb.isEmpty() -> -1
        else -> collator.compare(ta, tb).takeIf { it != 0 }
          ?: compareValuesBy(b, a) { it.createdAt }.takeIf { it != 0 }
          ?: a.id.compareTo(b.id)
      }
    }
  }

  fun sort(notes: List<NoteInfo>, mode: NoteSort, locale: Locale = Locale.getDefault()): List<NoteInfo> = when (mode) {
    NoteSort.CREATED -> byCreation(notes)
    NoteSort.MODIFIED -> byModified(notes)
    NoteSort.TITLE -> byTitle(notes, locale)
  }

  /** Lotto E · Ordinamento con direzione invertibile e opzione «Preferiti in cima». */
  fun sort(
    notes: List<NoteInfo>,
    mode: NoteSort,
    reversed: Boolean,
    pinnedFirst: Boolean,
    locale: Locale = Locale.getDefault(),
  ): List<NoteInfo> {
    fun ordered(items: List<NoteInfo>): List<NoteInfo> {
      if (!reversed) return sort(items, mode, locale)
      return when (mode) {
        NoteSort.CREATED -> items.sortedWith(compareBy<NoteInfo> { it.createdAt }.thenBy { it.id })
        NoteSort.MODIFIED -> items.sortedWith(compareBy<NoteInfo> { it.updatedAt }.thenBy { it.id })
        NoteSort.TITLE -> {
          val collator = Collator.getInstance(locale).apply { strength = Collator.PRIMARY }
          items.sortedWith { a, b ->
            val ta = a.title.trim()
            val tb = b.title.trim()
            when {
              ta.isEmpty() && tb.isEmpty() -> compareValuesBy(b, a) { it.createdAt }.takeIf { it != 0 } ?: a.id.compareTo(b.id)
              ta.isEmpty() -> 1
              tb.isEmpty() -> -1
              else -> collator.compare(tb, ta).takeIf { it != 0 }
                ?: compareValuesBy(b, a) { it.createdAt }.takeIf { it != 0 }
                ?: a.id.compareTo(b.id)
            }
          }
        }
      }
    }
    if (!pinnedFirst) return ordered(notes)
    val (pinned, rest) = notes.partition { it.pinned }
    return ordered(pinned) + ordered(rest)
  }

  /** «Tutte le note» e le altre viste fra le cartelle: per ultima apertura su questo dispositivo. Una nota mai
   * aperta qui (importata, arrivata da un altro dispositivo) conta dalla sua ultima modifica. */
  fun byLastOpened(notes: List<NoteInfo>, opened: Map<String, Long>): List<NoteInfo> =
    notes.sortedWith(compareByDescending<NoteInfo> { opened[it.id] ?: it.updatedAt }.thenBy { it.id })
}

/**
 * N3 · Titolo automatico dalla prima riga digitata di una nota ancora senza titolo. Ignora i segnaposto delle foto
 * in linea (`\uFFFC`) e i caratteri di controllo, riduce gli spazi e tronca senza spezzare una coppia surrogata UTF-16.
 */
object AutoTitle {
  const val MAX_LENGTH = 80

  fun derive(document: NotebookDocument): String {
    for (page in document.pages) {
      val candidate = firstLine(page.text.value)
      if (candidate.isNotEmpty()) return candidate
    }
    return ""
  }

  /** Something is written after the line which gives the title: whoever wrote it has gone on, and that line is finished. */
  fun isFinished(document: NotebookDocument): Boolean {
    var named = false
    for (page in document.pages) {
      var words = false
      for (ch in page.text.value) {
        if (isLineBreak(ch)) {
          named = named || words
          words = false
        } else if (!isBlank(ch)) {
          if (named) return true
          words = true
        }
      }
      named = named || words
    }
    return false
  }

  private fun isBlank(ch: Char) = ch == '\uFFFC' || ch.isISOControl() || ch.isWhitespace()

  private fun isLineBreak(ch: Char): Boolean =
    ch == '\n' || ch == '\r' || ch == '\u0085' || ch == '\u2028' || ch == '\u2029'

  fun firstLine(text: String): String {
    if (text.isEmpty()) return ""
    var i = 0
    val n = text.length
    val out = StringBuilder(MAX_LENGTH + 2)
    while (i < n) {
      out.setLength(0)
      var pendingSpace = false
      while (i < n && !isLineBreak(text[i]) && out.length < MAX_LENGTH) {
        val ch = text[i++]
        if (isBlank(ch)) {
          if (out.isNotEmpty()) pendingSpace = true
        } else {
          if (pendingSpace) {
            if (out.length < MAX_LENGTH) out.append(' ')
            pendingSpace = false
          }
          if (out.length < MAX_LENGTH) {
            out.append(ch)
          } else {
            // Bounded O(1) scan: once MAX_LENGTH chars are collected, stop scanning this line immediately.
            break
          }
        }
      }
      if (out.isNotEmpty()) {
        var end = out.length
        while (end > 0 && out[end - 1] == ' ') end--
        if (end > 0 && out[end - 1].isHighSurrogate()) end--
        while (end > 0 && out[end - 1] == ' ') end--
        if (end > 0) return out.substring(0, end)
      }
      while (i < n && !isLineBreak(text[i])) i++
      if (i < n) i++
    }
    return ""
  }
}

/**
 * Quando ogni nota è stata aperta l'ultima volta su questo dispositivo. Non entra nella nota: aprirla non è una
 * modifica, non cambia la revisione e non viaggia con la sincronizzazione.
 */
data class OpenedNotes(val at: Map<String, Long> = emptyMap(), val capacity: Int = DEFAULT_CAPACITY) {
  init {
    require(capacity in 1..MAX_CAPACITY)
  }

  /** La nota aperta adesso va in cima anche se l'orologio è tornato indietro. */
  fun record(id: String, now: Long): OpenedNotes {
    require(NotebookDocument.validId(id))
    val latest = at.values.maxOrNull()
    val moment = when {
      latest == null || now > latest -> now
      at[id] == latest -> latest
      else -> latest + 1
    }
    val updated = LinkedHashMap(at).apply {
      remove(id)
      put(id, moment)
    }
    while (updated.size > capacity) updated.remove(updated.entries.minBy { it.value }.key)
    return copy(at = updated)
  }

  /** Dalla più recente; [except] è di solito la nota aperta. */
  fun recent(except: String? = null): List<String> =
    at.entries.sortedByDescending { it.value }.map { it.key }.filter { it != except }

  fun retain(ids: Set<String>): OpenedNotes = if (at.keys.all { it in ids }) this else copy(at = at.filterKeys { it in ids })

  fun encode(): String = JsonArray(at.map { (id, moment) ->
    JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive(id), kotlinx.serialization.json.JsonPrimitive(moment)))
  }).toString()

  companion object {
    const val DEFAULT_CAPACITY = 2_000
    private const val MAX_CAPACITY = 10_000
    private const val MAX_TEXT = 512 * 1024

    /** Un file rovinato non deve mai impedire di arrivare alle note: si riparte da zero. */
    fun decode(text: String?, capacity: Int = DEFAULT_CAPACITY): OpenedNotes {
      if (text == null || text.length > MAX_TEXT) return OpenedNotes(capacity = capacity)
      val rows = runCatching { Json.parseToJsonElement(text).jsonArray }.getOrNull() ?: return OpenedNotes(capacity = capacity)
      val at = linkedMapOf<String, Long>()
      for (row in rows) {
        runCatching {
          val pair = row.jsonArray
          val name = pair[0].jsonPrimitive
          val moment = pair[1].jsonPrimitive.longOrNull
          if (pair.size == 2 && name.isString && moment != null && NotebookDocument.validId(name.content)) {
            at[name.content] = moment
          }
        }
      }
      val kept = at.entries.sortedByDescending { it.value }.take(capacity).associate { it.key to it.value }
      return OpenedNotes(LinkedHashMap(at.filterKeys { it in kept }), capacity)
    }
  }
}

/** D52 · Il cestino tiene una nota trenta giorni, come Samsung Notes, poi la toglie per sempre. */
object TrashPolicy {
  const val RETENTION_DAYS = 30
  val RETENTION_MS: Long = TimeUnit.DAYS.toMillis(RETENTION_DAYS.toLong())
  private val DAY_MS: Long = TimeUnit.DAYS.toMillis(1)

  /** Un momento nel futuro (l'orologio di un altro dispositivo avanti) non fa scadere niente prima del tempo. */
  fun expired(trashedAt: Long, now: Long): Boolean = now >= trashedAt && now - trashedAt >= RETENTION_MS

  /** I giorni interi che restano, arrotondati in su: «ancora 1 giorno» fino all'ultimo istante. */
  fun daysLeft(trashedAt: Long, now: Long): Int {
    val elapsed = (now - trashedAt).coerceAtLeast(0L)
    val left = RETENTION_MS - elapsed
    if (left <= 0L) return 0
    return ((left + DAY_MS - 1) / DAY_MS).toInt()
  }

  fun expiredNotes(notes: List<NoteInfo>, now: Long): List<NoteInfo> =
    notes.filter { note -> note.trashedAt?.let { expired(it, now) } == true }
}

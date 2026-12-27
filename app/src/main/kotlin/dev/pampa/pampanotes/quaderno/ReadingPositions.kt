package dev.pampa.pampanotes.quaderno

import android.content.SharedPreferences
import androidx.core.content.edit
import dev.pampa.pampanotes.core.quaderno.input.SheetTransform
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import org.json.JSONArray

/** Owned by the editor's main thread. A frame only updates three numbers in memory. */
internal class ReadingPositions(
  /** Null for places which last as long as whoever holds them. */
  private val preferences: SharedPreferences?,
  private val capacity: Int = 48,
) {
  private val positions = linkedMapOf<Pair<String, String>, DoubleArray>()
  /** D54 · The places of these notes live in memory only. */
  private val hidden = hashSetOf<String>()

  init {
    require(capacity in 1..128)
    // An interrupted or obsolete preference must never block access to the actual notes.
    val entries = runCatching {
      preferences?.getString(KEY, null)?.takeIf { it.length <= 64 * 1024 }?.let(::JSONArray)
    }.getOrNull()
    if (entries != null) for (i in maxOf(0, entries.length() - capacity) until entries.length()) {
      val row = entries.optJSONArray(i) ?: continue
      val note = row.optString(0, "")
      val page = row.optString(1, "")
      if (!NotebookDocument.validId(note) || !NotebookDocument.validId(page)) continue
      val view = DoubleArray(3) { row.optDouble(2 + it) }
      if (view.isValid()) positions[note to page] = view
    }
  }

  fun lastPage(note: NotebookDocument): String? {
    if (note.info.trashedAt != null) return null
    val pageId = positions.keys.lastOrNull { it.first == note.info.id }?.second ?: return null
    return pageId.takeIf { note.pages.any { page -> page.id == it } }
  }

  fun view(note: String, page: String): DoubleArray {
    val key = note to page
    positions[key]?.let { return it }
    val result = DoubleArray(3)
    if (positions.size >= capacity) {
      // Prefer a secondary page to the only remaining place in another recent note.
      // The incoming page itself will be the most recent one for this note.
      val latest = positions.keys.associate { it.first to it.second }
      val evict = positions.keys.firstOrNull { (id, pageId) -> id == note || latest[id] != pageId }
      positions.remove(evict ?: positions.keys.first())
    }
    positions[key] = result
    return result
  }

  /** Makes [page] the last one read of this note, in memory: cheap enough for every page which scrolls by. */
  fun visit(note: String, page: String) {
    val current = view(note, page)
    positions.remove(note to page)
    positions[note to page] = current
    // A view which hasn't been measured yet still remembers the active page.
    if (!current.isValid()) current.fill(0.0)
  }

  /** Writes every place. A [locked] note is remembered only until the process ends. */
  fun save(note: String, page: String, locked: Boolean = false) {
    visit(note, page)
    // The caller may hold an older copy of a note protected meanwhile: only the catalogue can say it is open again.
    if (locked) hidden += note
    write()
  }

  /**
   * What the catalogue says now. The places written before a note was [locked] leave the preferences. A note in neither
   * set is gone or unreadable: if it was protected, it stays so until the process ends.
   */
  fun protect(locked: Set<String>, open: Set<String>) {
    val written = positions.keys.any { (note, _) -> note in locked && note !in hidden }
    hidden -= open
    hidden += locked
    if (written) write()
  }

  private fun write() {
    if (preferences == null) return
    val entries = JSONArray()
    for ((key, position) in positions) {
      if (key.first in hidden || !position.isValid()) continue
      entries.put(JSONArray().put(key.first).put(key.second)
        .put(position[0]).put(position[1]).put(position[2]))
    }
    preferences.edit { putString(KEY, entries.toString()) }
  }

  /** N4b · Dimentica tutte le posizioni di lettura salvate su questo dispositivo. */
  fun clear() {
    positions.clear()
    preferences?.edit { remove(KEY) }
  }

  private fun DoubleArray.isValid() = this[0] in 0.0..8.0 && (this[0] == 0.0 || this[0] >= SheetTransform.MIN_ZOOM) &&
    this[1] in -10_000_000.0..10_000_000.0 && this[2] in -10_000_000.0..10_000_000.0

  private companion object { const val KEY = "places" }
}

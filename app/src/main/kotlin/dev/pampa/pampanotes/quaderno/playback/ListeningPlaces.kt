package dev.pampa.pampanotes.quaderno.playback

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.Recording
import dev.pampa.pampanotes.quaderno.editor.heardTime
import org.json.JSONArray

/** Where a recording was left: a part, and a point of its file. [heardMs] is the same point in the time of all of it, and [at] when it was. */
internal data class ListeningPlace(val noteId: String, val recordingId: String, val partId: String, val positionMs: Long, val heardMs: Long, val at: Long)

/**
 * Lotto CW · Where each recording was left, on this device: a lesson which was interrupted on the bus goes on from there. A note which is protected is
 * remembered until the app ends, and never written. Of the main thread.
 */
internal class ListeningPlaces(private val preferences: SharedPreferences, private val now: () -> Long = System::currentTimeMillis) {
  /** By recording: the last one is the one which was heard last. */
  private val places = LinkedHashMap<String, ListeningPlace>()
  private val hidden = hashSetOf<String>()
  private var written: ListeningPlace? = null
  /** For whoever shows them: one has been born, or has gone. */
  var version by mutableIntStateOf(0)
    private set

  init {
    // A damaged preference is a place which was forgotten, and nothing more.
    val rows = runCatching { preferences.getString(KEY, null)?.takeIf { it.length <= 64 * 1024 }?.let(::JSONArray) }.getOrNull()
    if (rows != null) for (i in maxOf(0, rows.length() - CAPACITY) until rows.length()) {
      val row = rows.optJSONArray(i) ?: continue
      val ids = List(3) { row.optString(it, "") }
      if (ids.any { !NotebookDocument.validId(it) }) continue
      places[ids[1]] = ListeningPlace(ids[0], ids[1], ids[2], row.optLong(3), row.optLong(4), row.optLong(5))
    }
  }

  /** What the player says, many times in a second. It is written now and then, and when the voice stops. */
  fun follow(note: NotebookDocument, playback: Playback) {
    val partId = playback.partId ?: return
    if (playback.loading || playback.failed) return
    val recording = note.recordings.firstOrNull { voice -> voice.parts.any { it.id == partId } } ?: return
    val heard = note.heardTime(recording, AudioAnchor(partId, playback.positionMs, playback.positionMs))
    val left = recording.parts.sumOf { it.effectiveDurationMs } - heard
    // At the beginning there is nothing to go back to, and at the end nothing is left.
    if (heard < LEAST_MS || left < LEAST_MS) {
      if (left < LEAST_MS && places.remove(recording.id) != null) { version++; write() }
      return
    }
    val fresh = recording.id !in places
    val place = ListeningPlace(note.info.id, recording.id, partId, playback.positionMs, heard, now())
    val before = places.remove(recording.id)
    places[recording.id] = place
    while (places.size > CAPACITY) places.remove(places.keys.first())
    if (note.info.locked) hidden += note.info.id
    val last = written
    if (fresh || last?.recordingId != recording.id || last.partId != partId || kotlin.math.abs(last.positionMs - place.positionMs) >= EVERY_MS ||
      !playback.playing && before != null && last.positionMs != place.positionMs) {
      written = place
      version++
      write()
    }
  }

  /** Null when there is nothing to go back to: it was never begun, it is over, or that part is not there any more. */
  fun of(note: NotebookDocument, recording: Recording): ListeningPlace? {
    val place = places[recording.id]?.takeIf { it.noteId == note.info.id } ?: return null
    val part = recording.parts.firstOrNull { it.id == place.partId } ?: return null
    if (part.needsReview || part.asset.sha256 in note.missingMedia || place.positionMs !in part.effectiveStartMs until part.effectiveEndMs) return null
    return place.copy(heardMs = note.heardTime(recording, AudioAnchor(part.id, place.positionMs, place.positionMs)))
  }

  /** From the last one which was heard. */
  fun newest(): List<ListeningPlace> = places.values.toList().asReversed()

  /** What the catalogue says now: the places of a protected note leave the preferences. */
  fun protect(locked: Set<String>, open: Set<String>) {
    val seen = places.values.any { it.noteId in locked && it.noteId !in hidden }
    hidden -= open
    hidden += locked
    if (seen) write()
  }

  fun clear() {
    places.clear()
    written = null
    version++
    preferences.edit { remove(KEY) }
  }

  private fun write() {
    val rows = JSONArray()
    for (place in places.values) if (place.noteId !in hidden) {
      rows.put(JSONArray().put(place.noteId).put(place.recordingId).put(place.partId).put(place.positionMs).put(place.heardMs).put(place.at))
    }
    preferences.edit { putString(KEY, rows.toString()) }
  }

  private companion object {
    const val KEY = "listening"
    const val CAPACITY = 64
    /** Nearer than this to the beginning or to the end it is not in the middle. */
    const val LEAST_MS = 15_000L
    const val EVERY_MS = 10_000L
  }
}

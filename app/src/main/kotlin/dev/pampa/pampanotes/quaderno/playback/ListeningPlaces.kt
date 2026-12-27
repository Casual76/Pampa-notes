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

/**
 * Where a recording was left: a part, and a point of its file. [heardMs] is the same point in the time of all of it, and [at] when it was. [away]: its file
 * is not on this device now, and can come back.
 */
internal data class ListeningPlace(val noteId: String, val recordingId: String, val partId: String, val positionMs: Long, val heardMs: Long, val at: Long, val away: Boolean = false)

/**
 * Lotto CW · Where each recording was left, on this device: a lesson which was interrupted on the bus goes on from there. A note which is protected is
 * remembered until the app ends, and never written. Of the main thread.
 */
internal class ListeningPlaces(private val preferences: SharedPreferences, private val now: () -> Long = System::currentTimeMillis) {
  /** By recording: the last one is the one which was heard last. */
  private val places = LinkedHashMap<String, ListeningPlace>()
  /** The ones of the protected notes: they do not take the place of the others, and nothing is written when they change. */
  private val secret = LinkedHashMap<String, ListeningPlace>()
  private val hidden = hashSetOf<String>()
  /** The last one which was said to whoever shows them, and what has changed since. */
  private var shown: ListeningPlace? = null
  private var unsaid = false
  private var unwritten = false
  /** For whoever shows them: one has been born, or has gone. */
  var version by mutableIntStateOf(0)
    private set

  init {
    // A damaged preference is a place which was forgotten, and nothing more.
    val rows = runCatching { preferences.getString(KEY, null)?.takeIf { it.length <= 64 * 1024 }?.let(::JSONArray) }.getOrNull()
    if (rows != null) for (i in maxOf(0, rows.length() - CAPACITY) until rows.length()) {
      val row = rows.optJSONArray(i)?.takeIf { it.length() in 6..7 } ?: continue
      val ids = List(3) { row.opt(it) as? String }.filterNotNull().filter(NotebookDocument::validId)
      val times = List(3) { row.opt(3 + it) as? Number }.filterNotNull().map { it.toLong() }
      if (ids.size != 3 || times.size != 3 || times[0] < 0 || times[1] < LEAST_MS || times[2] !in 1..LATEST) continue
      places[ids[1]] = ListeningPlace(ids[0], ids[1], ids[2], times[0], times[1], times[2], away = row.optBoolean(6))
    }
  }

  /** What the player says, many times in a second. It is written now and then, and when the voice stops. */
  fun follow(note: NotebookDocument, playback: Playback) {
    val partId = playback.partId ?: return flush()
    // It is still what was heard a moment ago in the note of before, and two notes can have the same parts.
    if (playback.noteId != null && playback.noteId != note.info.id) return
    if (playback.loading || playback.failed) return
    val recording = note.recordings.firstOrNull { voice -> voice.parts.any { it.id == partId } } ?: return
    val part = recording.parts.first { it.id == partId }
    hide(note)
    val locked = note.info.id in hidden
    val kept = if (locked) secret else places
    val heard = note.heardTime(recording, AudioAnchor(partId, playback.positionMs, playback.positionMs))
    val left = recording.parts.sumOf { it.effectiveDurationMs } - heard
    // At the beginning there is nothing to go back to.
    if (heard < LEAST_MS) return
    // At the end nothing is left. A file can be shorter than it says, and the part which follows can be missing.
    if (left < LEAST_MS || !playback.followed && playback.trimEndMs > 0 && playback.trimEndMs - playback.positionMs < LEAST_MS) {
      if (kept.remove(recording.id) != null) { version++; if (!locked) write() }
      return
    }
    // Between a part and the next one.
    if (playback.positionMs !in part.effectiveStartMs until part.effectiveEndMs) return
    val before = kept[recording.id]
    val samePaused = !playback.playing && before != null &&
      before.noteId == note.info.id && before.partId == partId && before.positionMs == playback.positionMs
    val place = ListeningPlace(note.info.id, recording.id, partId, playback.positionMs, heard, if (samePaused) before.at else now())
    val last = kept.keys.lastOrNull() == recording.id
    kept.remove(recording.id)
    kept[recording.id] = place
    while (kept.size > CAPACITY) kept.remove(kept.keys.first())
    val changed = !last || before?.positionMs != place.positionMs || before.partId != partId
    unsaid = unsaid || changed
    unwritten = unwritten || changed && !locked
    val said = shown
    if (before == null || said?.recordingId != recording.id || said.partId != partId || kotlin.math.abs(said.positionMs - place.positionMs) >= EVERY_MS || !playback.playing) {
      shown = place
      flush()
    }
  }

  /** The voice has stopped, or the app may be closed from here on. */
  fun flush() {
    if (unsaid) version++
    unsaid = false
    if (unwritten) write()
  }

  /** What is known of a note which is found protected leaves the disk at once. */
  private fun hide(note: NotebookDocument) {
    if (note.info.locked && note.info.id !in hidden) protect(setOf(note.info.id), emptySet())
  }

  /** Null when there is nothing to go back to: it was never begun, it is over, or that part is not there any more. */
  fun of(note: NotebookDocument, recording: Recording): ListeningPlace? {
    val place = (secret[recording.id] ?: places[recording.id])?.takeIf { it.noteId == note.info.id } ?: return null
    val part = recording.parts.firstOrNull { it.id == place.partId } ?: return null
    if (part.needsReview || part.asset.sha256 in note.missingMedia || place.positionMs !in part.effectiveStartMs until part.effectiveEndMs) return null
    val heard = note.heardTime(recording, AudioAnchor(part.id, place.positionMs, place.positionMs))
    if (heard < LEAST_MS || recording.parts.sumOf { it.effectiveDurationMs } - heard < LEAST_MS) return null
    return place.copy(heardMs = heard)
  }

  /** From the last one which was heard. None of a protected note. */
  fun newest(): List<ListeningPlace> = places.values.toList().asReversed()

  /** The note as it is on the disk: since they were heard, its recordings can be cut or gone. */
  fun settle(note: NotebookDocument) {
    hide(note)
    change { kept -> settle(note, kept) }
  }

  private fun settle(note: NotebookDocument, kept: MutableMap<String, ListeningPlace>) {
    for (place in kept.values.filter { it.noteId == note.info.id }) {
      val recording = note.recordings.firstOrNull { it.id == place.recordingId }
      val part = recording?.parts?.firstOrNull { it.id == place.partId }
      val now = when {
        part == null -> null
        part.needsReview || part.asset.sha256 in note.missingMedia -> place.copy(away = true)
        else -> of(note, recording)?.copy(away = false)
      }
      if (now == null) kept.remove(place.recordingId) else kept[place.recordingId] = now
    }
  }

  /** [before] is in [target] now, the last one of its recordings, and there it has another name, and its parts too. */
  fun moved(before: Recording, target: NotebookDocument, id: String) {
    val old = secret[before.id] ?: places[before.id] ?: return
    val locked = target.info.locked
    val there = target.recordings.firstOrNull { it.id == id }
    val part = there?.parts?.getOrNull(before.parts.indexOfFirst { it.id == old.partId })
    if (locked) hidden += target.info.id
    change { kept ->
      kept.remove(before.id)
      if (part != null && (kept === secret) == locked) kept.add(old.copy(noteId = target.info.id, recordingId = id, partId = part.id))
    }
  }

  /** The other notes are not in the library any more. */
  fun keepOnly(notes: Set<String>) = change { kept -> kept.values.removeAll { it.noteId !in notes } }

  /** What the catalogue says now: the places of a protected note leave the preferences, and come back when it is not. */
  fun protect(locked: Set<String>, open: Set<String>) {
    hidden -= open
    hidden += locked
    val leaving = places.values.filter { it.noteId in locked }
    val back = secret.values.filter { it.noteId in open }
    if (leaving.isEmpty() && back.isEmpty()) return
    change { kept ->
      val (gone, come) = if (kept === places) leaving to back else back to leaving
      gone.forEach { kept.remove(it.recordingId) }
      come.forEach { kept.add(it) }
    }
  }

  fun clear() {
    places.clear()
    secret.clear()
    shown = null
    unsaid = false
    unwritten = false
    version++
    preferences.edit { remove(KEY) }
  }

  /** In its place by when it was heard. */
  private fun LinkedHashMap<String, ListeningPlace>.add(place: ListeningPlace) {
    val all = (values + place).sortedBy { it.at }.takeLast(CAPACITY)
    clear()
    all.forEach { put(it.recordingId, it) }
  }

  private fun change(action: (LinkedHashMap<String, ListeningPlace>) -> Unit) {
    val before = places.values.toList()
    val hiddenBefore = secret.values.toList()
    action(places)
    action(secret)
    val changed = places.values.toList() != before
    if (changed || secret.values.toList() != hiddenBefore) version++
    if (changed) write()
  }

  private fun write() {
    unwritten = false
    val rows = JSONArray()
    for (place in places.values) rows.put(JSONArray().put(place.noteId).put(place.recordingId).put(place.partId).put(place.positionMs).put(place.heardMs).put(place.at).apply { if (place.away) put(true) })
    preferences.edit { putString(KEY, rows.toString()) }
  }

  private companion object {
    const val KEY = "listening"
    const val CAPACITY = 64
    /** Nearer than this to the beginning or to the end it is not in the middle. */
    const val LEAST_MS = 15_000L
    const val EVERY_MS = 10_000L
    /** The clock of a device can be wrong for a while, but not by a century. */
    const val LATEST = 4_102_444_800_000L
  }
}

package dev.pampa.pampanotes.core.quaderno.merge

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.replica.resolveReferences
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.StaleRevision
import dev.pampa.pampanotes.core.quaderno.transcription.fingerprint
import java.io.File
import java.text.Normalizer

sealed interface MergeResult {
  data class Merged(val note: NotebookDocument) : MergeResult
  data class Conflict(
    val first: NotebookDocument,
    val second: NotebookDocument,
    val conflicts: List<String>,
  ) : MergeResult
}

object NotebookMerge {
  fun publish(
    store: NotebookStore,
    base: NotebookDocument,
    local: NotebookDocument,
    remote: NotebookDocument,
    received: Map<String, File> = emptyMap(),
  ): MergeResult {
    if (local.revision <= 0L || store.load(local.info.id) != local) throw StaleRevision()
    val result = reconcile(base, local, remote)
    if (result !is MergeResult.Merged) return result
    val known = local.assets().mapTo(hashSetOf()) { it.sha256 } - local.missingMedia
    val required = result.note.assets().mapTo(hashSetOf()) { it.sha256 }
    val missing = required - known - received.keys
    val candidate = result.note.copy(revision = local.revision, missingMedia = missing)
    return MergeResult.Merged(store.save(candidate, received))
  }

  fun reconcile(base: NotebookDocument, first: NotebookDocument, second: NotebookDocument): MergeResult =
    reconcile(base, first, second, preferFirst = null)

  /** Apply a user's preference to disputed fields only. An unresolved structural
   * conflict still returns both branches instead of silently choosing a document. */
  internal fun reconcile(
    base: NotebookDocument, first: NotebookDocument, second: NotebookDocument, preferFirst: Boolean?,
  ): MergeResult {
    val merge = Reconciliation(preferFirst)
    val lengths = hashMapOf<String, Long>()
    for (note in listOf(base, first, second)) {
      require(note.info.id == base.info.id && note.draft == null)
      note.validate()
      require(note.recordings.none { it.manuallySelected && it.currentVersion == null })
      for (asset in note.assets()) {
        val known = lengths.putIfAbsent(asset.sha256, asset.bytes)
        if (known != null && known != asset.bytes) merge.conflicts.add("assets")
      }
    }

    val all = listOf(base, first, second)
    val deferred = all.flatMap { it.recordings }.filter { it.deferred.isNotEmpty() }.mapTo(hashSetOf()) { it.id }
    val versions = all.flatMap { it.recordings }.filter { it.id in deferred }.groupBy { it.id }
      .mapValues { (_, entries) -> entries.flatMap { it.versions }.associateBy { it.id to it.fingerprint() } }
    fun resolved(note: NotebookDocument) = note.copy(
      missingMedia = emptySet(),
      recordings = note.recordings.map { it.resolveReferences(versions[it.id].orEmpty()) },
    )
    val content = merge.document(resolved(base), resolved(first), resolved(second))
    if (merge.conflicts.isEmpty()) {
      try {
        val references = content.assets().mapTo(hashSetOf()) { it.sha256 }
        val absent = (first.missingMedia + second.missingMedia).intersect(references)
        val candidate = content.copy(missingMedia = absent)
        candidate.validate()
        return MergeResult.Merged(candidate)
      } catch (_: IllegalArgumentException) {
        merge.conflicts.add("document")
      }
    }
    return MergeResult.Conflict(first, second, merge.conflicts.toList())
  }
}

private class Reconciliation(private val preferFirst: Boolean?) {
  val conflicts = sortedSetOf<String>()

  private fun <T> choose(path: String, base: T, a: T, b: T): T = when {
    a == b || b == base -> a
    a == base -> b
    preferFirst != null -> if (preferFirst) a else b
    else -> {
      conflicts.add(path)
      base
    }
  }

  fun document(base: NotebookDocument, first: NotebookDocument, second: NotebookDocument): NotebookDocument {
    fun content(note: NotebookDocument) = note.copy(
      revision = base.revision, info = note.info.copy(updatedAt = base.info.updatedAt))
    val a = content(first)
    val b = content(second)
    val merged = when {
      a == b -> a
      base.info.trashedAt != null && a.info.trashedAt != b.info.trashedAt -> {
        conflicts.add("info/trashedAt")
        base
      }
      a == base -> b
      b == base -> a
      a.info.trashedAt != null || b.info.trashedAt != null -> {
        conflicts.add("info/trashedAt")
        base
      }
      else -> {
        checkIdentities(base, a, b)
        base.copy(
          info = info(base.info, a.info, b.info),
          paginated = choose("paginated", base.paginated, a.paginated, b.paginated),
          pages = items("pages", base.pages, a.pages, b.pages, NotePage::id) { original, left, right ->
            page(original, left, right, continuous = !base.paginated && !a.paginated && !b.paginated)
          },
          recordings = items("recordings", base.recordings, a.recordings, b.recordings, Recording::id),
          originals = choose("originals", base.originals, a.originals, b.originals),
        )
      }
    }
    return merged.copy(
      revision = 0,
      info = merged.info.copy(updatedAt = maxOf(first.info.updatedAt, second.info.updatedAt)),
    )
  }

  private fun info(base: NoteInfo, a: NoteInfo, b: NoteInfo): NoteInfo {
    if (base.kind != a.kind || base.kind != b.kind) conflicts.add("info/kind")
    return base.copy(
      title = choose("info/title", base.title, a.title, b.title),
      folderId = choose("info/folderId", base.folderId, a.folderId, b.folderId),
      createdAt = choose("info/createdAt", base.createdAt, a.createdAt, b.createdAt),
      pinned = choose("info/pinned", base.pinned, a.pinned, b.pinned),
      tags = tags(base.tags, a.tags, b.tags),
      cover = choose("info/cover", base.cover, a.cover, b.cover),
      conversion = choose("info/conversion", base.conversion, a.conversion, b.conversion),
      trashedAt = choose("info/trashedAt", base.trashedAt, a.trashedAt, b.trashedAt),
      locked = choose("info/locked", base.locked, a.locked, b.locked),
    )
  }

  private fun tags(base: Set<String>, a: Set<String>, b: Set<String>): Set<String> {
    fun disputed() = choose("info/tags", base, a, b)
    if (a == b || a == base || b == base) return disputed()
    // Resolve each spelling independently. Imported aliases stay together, and
    // choosing a contested name must not discard additions to other groups.
    val groups = (base + a + b).groupByTo(java.util.TreeMap(String.CASE_INSENSITIVE_ORDER)) {
      Normalizer.normalize(it.trim(), Normalizer.Form.NFC)
    }
    val combined = linkedSetOf<String>()
    for (spellings in groups.values) {
      fun inVersion(version: Set<String>) = spellings.filterTo(linkedSetOf(), version::contains)
      combined.addAll(choose("info/tags", inVersion(base), inVersion(a), inVersion(b)))
    }
    if (combined.size > 256) return disputed()
    return base.intersect(combined) + (combined - base).sorted()
  }

  private fun page(original: NotePage, first: NotePage, second: NotePage, continuous: Boolean): NotePage {
    val path = "pages/${original.id}"
    var base = original
    // Turned in the same way by both, it is as if it had always been so. Otherwise a line which one of them has put back where it was
    // before the turn would look like a line which nobody has touched.
    if (first.pdf == base.pdf && second.pdf == base.pdf && first.pdfTurns == second.pdfTurns) while (base.pdfTurns != first.pdfTurns) {
      base = base.turnedClockwise() ?: run {
        conflicts.add("$path/surface")
        return original
      }
    }
    val a = first.unturned(base)
    val b = second.unturned(base)
    val grows = continuous && base.pdf == null && a.pdf == null && a.height >= base.height && b.height >= base.height
    // Upside down it has the same size, but what the other wrote is not in its place.
    if (a.pdf != b.pdf || a.pdfTurns != b.pdfTurns || a.width != b.width || a.height != b.height && !grows) {
      conflicts.add("$path/surface")
      return base
    }
    val separate = a.text != b.text && a.text != base.text && b.text != base.text
    // Two changes before a linked picture require a fresh typography pass. Never
    // combine them while retaining an image position computed on only one branch.
    val text = if (separate && base.text.figures.none { it.imageId != null })
      mergeIndependentText(base.text, a.text, b.text) else null
    return a.copy(
      height = maxOf(a.height, b.height),
      paper = choose("$path/paper", base.paper, a.paper, b.paper),
      attributes = choose("$path/attributes", base.attributes, a.attributes, b.attributes),
      text = text ?: choose("$path/text", base.text, a.text, b.text),
      strokes = items("$path/strokes", base.strokes, a.strokes, b.strokes, PenStroke::id, ::stroke),
      images = items("$path/images", base.images, a.images, b.images, PageImage::id),
    )
  }

  private fun stroke(base: PenStroke, a: PenStroke, b: PenStroke): PenStroke {
    val path = "strokes/${base.id}"
    if (a.copy(color = base.color, points = base.points) != base ||
      b.copy(color = base.color, points = base.points) != base ||
      !isTranslation(base.points, a.points) || !isTranslation(base.points, b.points)) {
      conflicts.add(path)
      return base
    }
    return base.copy(
      color = choose("$path/color", base.color, a.color, b.color),
      points = choose("$path/geometry", base.points, a.points, b.points),
    )
  }

  private fun isTranslation(a: InkPoints, b: InkPoints): Boolean {
    if (a === b) return true
    if (a.size != b.size) return false
    val dx = b.x(0) - a.x(0)
    val dy = b.y(0) - a.y(0)
    fun same(expected: Float, actual: Float) = kotlin.math.abs(expected - actual) <= 2 * Math.ulp(maxOf(
      kotlin.math.abs(expected), kotlin.math.abs(actual), 1f))
    return (0 until a.size).all {
      a.timeMs(it) == b.timeMs(it) && a.pressure(it) == b.pressure(it) &&
        a.tilt(it) == b.tilt(it) && a.orientation(it) == b.orientation(it) &&
        same(a.x(it) + dx, b.x(it)) && same(a.y(it) + dy, b.y(it))
    }
  }

  private fun <T : Any> items(
    path: String, base: List<T>, first: List<T>, second: List<T>, id: (T) -> String,
    combine: ((T, T, T) -> T)? = null,
  ): List<T> {
    if (first == second || second == base) return first
    if (first == base) return second
    val before = base.associateBy(id)
    val a = first.associateBy(id)
    val b = second.associateBy(id)
    val order = order(path, before.keys.toList(), a.keys, b.keys)
    for ((key, old) in before) {
      val left = a[key]
      val right = b[key]
      if ((left == null) != (right == null) && (left ?: right) != old) {
        conflicts.add("$path/$key")
      }
    }
    return order.mapNotNull { key ->
      val old = before[key]
      val left = a[key]
      val right = b[key]
      when {
        left == right || right == old -> left
        left == old -> right
        old != null && left != null && right != null && combine != null -> combine(old, left, right)
        else -> {
          conflicts.add("$path/$key")
          null
        }
      }
    }
  }

  private fun order(path: String, base: List<String>, first: Set<String>, second: Set<String>): List<String> {
    val a = first.toList()
    val b = second.toList()
    if (a == b || b == base) return a
    if (a == base) return b
    val result = mutableListOf<String>()
    var i = 0
    var j = 0
    for (id in base) {
      val inFirst = id in first
      val inSecond = id in second
      if (inFirst && a[i] != id || inSecond && b[j] != id) {
        conflicts.add("$path/order")
        return emptyList()
      }
      if (inFirst) i++
      if (inSecond) j++
      if (inFirst && inSecond) result.add(id)
    }
    while (i < a.size && j < b.size) {
      val left = a[i]
      val right = b[j]
      when {
        left == right -> {
          result.add(left)
          i++
          j++
        }
        left in second && right in first -> {
          conflicts.add("$path/order")
          return emptyList()
        }
        left in second || right !in first && right < left -> result.add(b[j++])
        else -> result.add(a[i++])
      }
    }
    result.addAll(a.subList(i, a.size))
    result.addAll(b.subList(j, b.size))
    return result
  }

  private fun checkIdentities(base: NotebookDocument, first: NotebookDocument, second: NotebookDocument) {
    val owners = hashMapOf<String, String>()
    val parts = hashMapOf<String, RecordingPart>()
    for (note in listOf(base, first, second)) {
      fun child(id: String, parent: String) {
        val old = owners.putIfAbsent(id, parent)
        if (old != null && old != parent) conflicts.add("identity/$id")
      }
      for (page in note.pages) {
        child(page.id, "pages")
        val strokes = "strokes/${page.id}"
        page.strokes.forEach { child(it.id, strokes) }
        page.images.forEach { child(it.id, "images/${page.id}") }
      }
      for (recording in note.recordings) {
        child(recording.id, "recordings")
        recording.bookmarks.forEach { child(it.id, "bookmarks/${recording.id}") }
        recording.versions.forEach { child(it.id, "versions/${recording.id}") }
        for (part in recording.parts) {
          child(part.id, "parts/${recording.id}")
          val normalized = part.copy(trimStartMs = 0L, trimEndMs = null)
          val old = parts.putIfAbsent(part.id, normalized)
          if (old != null && old != normalized) conflicts.add("parts/${part.id}")
        }
      }
    }
  }
}

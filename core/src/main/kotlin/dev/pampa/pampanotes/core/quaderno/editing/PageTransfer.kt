package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.text.linkedAs
import dev.pampa.pampanotes.core.quaderno.text.withTextJoint
import dev.pampa.pampanotes.core.quaderno.text.withoutSourcePage
import dev.pampa.pampanotes.core.importing.PampaNoteContainer
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.ink.transferRadius
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import java.nio.charset.CharacterCodingException
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

internal class PageTransfer(val document: NotebookDocument, val index: Int)

internal fun EditingState.prepareDuplicate(expected: NotePage): PageTransfer? {
  if (!document.paginated || page !== expected || document.pages.size >= NotebookDocument.MAX_PAGES ||
    !document.hasRoomFor(expected.strokes)) return null
  val pages = document.pages.toMutableList()
  pages.add(index + 1, expected.duplicated())
  return document.copy(pages = pages).checkedTransfer(index + 1)
}

/** N2a · Più pagine dalla griglia: ogni copia subito dopo il suo originale. Si apre la prima copia (D64). */
internal fun EditingState.prepareDuplicates(ids: List<String>): PageTransfer? {
  val chosen = ids.toSet()
  val originals = document.pages.filter { it.id in chosen }
  if (!document.paginated || originals.isEmpty() || originals.size != chosen.size ||
    document.pages.size + originals.size > NotebookDocument.MAX_PAGES ||
    !document.hasRoomFor(originals.flatMap { it.strokes })) return null
  val pages = document.pages.flatMap { if (it.id in chosen) listOf(it, it.duplicated()) else listOf(it) }
  return document.copy(pages = pages).checkedTransfer(pages.indexOfFirst { it.id == originals.first().id } + 1)
}

/** These pages, taken from [among], as other ones: with the text which goes through them, if they were one after the other. */
internal fun List<NotePage>.duplicated(among: List<NotePage> = this, voices: Map<String, String> = emptyMap()): List<NotePage> =
  map { it.duplicated(voices) }.linkedAs(this, among)

/** The same page as another one: nothing in it has the name of before, and the voice stays with the first, unless it goes along with one of the names in [voices]. */
internal fun NotePage.duplicated(voices: Map<String, String> = emptyMap()): NotePage {
  val photos = images.associate { it.id to newId() }
  fun AudioAnchor.there() = voices[partId]?.let { copy(partId = it) }
  return copy(
    id = newId(),
    text = text.copy(anchors = text.anchors.mapNotNull { link -> link.audio.there()?.let { link.copy(audio = it) } },
      figures = text.figures.map { it.copy(imageId = it.imageId?.let(photos::getValue)) },
      tables = text.tables.map { it.copy(id = newId()) }),
    strokes = strokes.map { it.copy(id = newId(), audio = it.audio?.there()) },
    images = images.map { it.copy(id = photos.getValue(it.id)) },
  ).withoutSourcePage().let { it.withTextJoint(null) ?: it }
}

internal fun EditingState.prepareSelection(
  expected: NotePage,
  ids: Set<String>,
  targetId: String,
  copy: Boolean,
): PageTransfer? {
  if (!document.paginated || page !== expected || ids.isEmpty() || targetId == expected.id) return null
  val destination = document.pages.indexOfFirst { it.id == targetId }
  val target = document.pages.getOrNull(destination) ?: return null
  if (ids.size > expected.strokes.size.toLong() + expected.images.size ||
    expected.strokes.size > NotebookDocument.editableStrokes) return null
  val selected = ids.toHashSet()
  val strokes = expected.strokes.filter { it.id in selected }
  val images = expected.images.filter { it.id in selected }
  if (strokes.size + images.size != selected.size || images.any { it.locked } ||
    !document.hasRoomFor(if (copy) strokes else emptyList())) return null

  if (target.width !in 1f..100_000f || target.height !in 1f..10_000_000f) return null
  val x = Axis(target.width)
  val y = Axis(target.height)
  for (stroke in strokes) {
    if (stroke.width !in .01f..1024f) return null
    val points = stroke.points
    for (i in 0 until points.size) {
      val radius = stroke.transferRadius(i)
      x.include(points.x(i), points.x(i), radius)
      y.include(points.y(i), points.y(i), radius)
    }
  }
  for (image in images) {
    if (image.left !in -100_000f..100_000f || image.top !in -100_000f..10_000_000f) return null
    // Crop is relative to the asset. The frame on paper already represents the cropped area.
    val degrees = image.rotation.toDouble() % 180.0
    val radians = Math.toRadians(degrees)
    val c = if (abs(degrees) == 90.0) 0.0 else abs(cos(radians))
    val s = abs(sin(radians))
    val w = image.width * .5
    val h = image.height * .5
    x.include(image.left, image.left, c * w + s * h, w)
    y.include(image.top, image.top, s * w + c * h, h)
  }
  val dx = x.offset() ?: return null
  val dy = y.offset() ?: return null
  val shift = dx != 0.0 || dy != 0.0
  val pages = document.pages.toMutableList()
  if (!copy) {
    pages[index] = expected.copy(
      text = expected.text.pinPhotos(selected),
      strokes = if (strokes.isEmpty()) expected.strokes else expected.strokes.filterNot { it.id in selected },
      images = if (images.isEmpty()) expected.images else expected.images.filterNot { it.id in selected },
    )
  }
  pages[destination] = target.copy(
    strokes = if (strokes.isEmpty()) target.strokes else target.strokes + strokes.map { stroke ->
      val points = if (shift) stroke.points.shifted(dx, dy) else stroke.points
      when {
        copy -> stroke.copy(id = newId(), points = points, audio = null)
        shift -> stroke.copy(points = points)
        else -> stroke
      }
    },
    images = if (images.isEmpty()) target.images else target.images + images.map { image ->
      if (!copy && !shift) image else image.copy(
        id = if (copy) newId() else image.id,
        left = (image.left + dx).toFloat(),
        top = (image.top + dy).toFloat(),
      )
    },
  )
  return document.copy(pages = pages).checkedTransfer(destination)
}

// Check the whole document before allocating IDs or copying any point buffers.
private fun NotebookDocument.hasRoomFor(extra: List<PenStroke>): Boolean {
  if (pages.sumOf { it.strokes.size.toLong() } + extra.size > NotebookDocument.editableStrokes) return false
  var room = NotebookDocument.editablePoints.toLong() - extra.sumOf { it.points.size.toLong() }
  for (page in pages) {
    room -= page.strokes.sumOf { it.points.size.toLong() }
    if (room < 0) return false
  }
  return true
}

private fun NotebookDocument.checkedTransfer(index: Int): PageTransfer? {
  if (pages.sumOf { it.text.value.length.toLong() } >= NotebookArchive.MAX_METADATA) return null
  return try {
    if (smallMetadata()) validate() else NotebookArchive.Plan(listOf(this), NotebookArchive.Profile.PRIVATE)
    PageTransfer(this, index)
  } catch (_: IllegalArgumentException) {
    null
  } catch (_: CharacterCodingException) {
    null
  } catch (_: ArithmeticException) {
    null
  }
}

// Avoid encoding all the ink just to check the metadata of an ordinary note. Reserve the full
// index, 2 KiB per bounded record (including escaped MIME, IDs and styles), six bytes per free
// UTF-16 unit and one digest per stroke. Near the limit the archive planner makes the decision.
private fun NotebookDocument.smallMetadata(): Boolean {
  var records = 1L + pages.size + originals.size + missingMedia.size
  var chars = 0L
  var ink = 0L
  for (page in pages) {
    records += page.images.size.toLong() + page.text.spans.size + page.text.anchors.size + page.text.paragraphs.size +
      page.text.figures.size + page.text.tables.size
    chars += page.text.value.length + page.text.tables.sumOf { table ->
      table.rows.sumOf { row -> row.sumOf { it.length.toLong() } }
    }
    ink += page.strokes.size
  }
  draft?.let {
    records += 1L + it.bookmarks.size
    chars += it.title.length + it.bookmarks.sumOf { mark -> mark.label.length.toLong() }
  }
  for (recording in recordings) {
    records += 1L + recording.parts.size + recording.bookmarks.size + recording.deferred.size
    chars += recording.title.length + recording.bookmarks.sumOf { it.label.length.toLong() }
    for (version in recording.versions) {
      records += 1L + version.anchors.size + version.voices.size
      chars += version.text.length.toLong() + version.model.length
    }
  }
  return PampaNoteContainer.CHUNK_BYTES + 2048 * records + 6 * chars + 67 * ink <= NotebookArchive.MAX_METADATA
}

/** Intersect the permitted translations of all objects, then choose the one closest to zero. */
private class Axis(private val extent: Float) {
  private var lower = Double.NEGATIVE_INFINITY
  private var upper = Double.POSITIVE_INFINITY

  fun include(first: Float, last: Float, radius: Double, center: Double = 0.0) {
    // Round the allowed stored coordinates inward, including on very tall pages.
    val start = radius - center
    val end = extent - radius - center
    val min = start.toFloat().let { if (it < start) Math.nextUp(it) else it }
    val max = end.toFloat().let { if (it > end) Math.nextDown(it) else it }
    lower = maxOf(lower, min.toDouble() - first)
    upper = minOf(upper, max.toDouble() - last)
  }

  fun offset(): Double? = if (lower <= upper) 0.0.coerceIn(lower, upper) else null
}

private fun InkPoints.shifted(dx: Double, dy: Double): InkPoints {
  if (dx == dx.toFloat().toDouble() && dy == dy.toFloat().toDouble()) return translated(dx.toFloat(), dy.toFloat())
  // A large Float offset can lose the last fraction of a unit and leave the outer edge clipped.
  val result = InkPoints.Builder(size)
  for (i in 0 until size) {
    result.add((x(i) + dx).toFloat(), (y(i) + dy).toFloat(), timeMs(i), pressure(i), tilt(i), orientation(i))
  }
  return result.build()
}

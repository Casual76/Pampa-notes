package dev.pampa.pampanotes.core.quaderno.conversion

import dev.pampa.pampanotes.core.quaderno.conversion.SamsungArea.*
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.continuesText
import dev.pampa.pampanotes.core.quaderno.text.linkedAs
import dev.pampa.pampanotes.core.quaderno.text.textJoint

enum class SamsungArea { TITLE, PAPER, SIZE, TEXT, INK, IMAGES, PDF, AUDIO, PAGES, UNRESOLVED }

data class SamsungChanges(
  val source: Set<SamsungArea>,
  val local: Set<SamsungArea>,
  val conflicts: Set<SamsungArea>,
  val changedPages: Set<Int>,
  val merged: NotebookDocument?,
)

/** The caller establishes the correspondence of sheets from the two Samsung indices: [base] and [incoming] have the
 * same Samsung pages in the same order. Local pages pair with the base by ID, never by position (N2a review): a page
 * reordered, duplicated or deleted here never receives the content of another. The candidate is a new, unsaved copy
 * in the local order; pages born here keep their content under a fresh ID. */
internal fun samsungChanges(
  base: NotebookDocument,
  local: NotebookDocument,
  incoming: NotebookDocument,
  /** The pages of [local] on which there were words, before its text was put together. */
  written: Set<String> = emptySet(),
  checkCancelled: () -> Unit = {},
): SamsungChanges {
  checkCancelled()
  val changes = Comparison()
  val changedPages = linkedSetOf<Int>()
  fun result(copy: NotebookDocument? = null) =
    SamsungChanges(changes.source, changes.local, changes.conflicts, changedPages, copy)

  if (base.pages.size != incoming.pages.size) {
    changes.conflicts.add(UNRESOLVED)
    return result()
  }
  for (note in listOf(base, local, incoming)) {
    checkCancelled()
    val incompleteAudio = note.recordings.any {
      it.deferred.isNotEmpty() || it.manuallySelected && it.currentVersion == null
    }
    if (note.draft != null || note.missingMedia.isNotEmpty() || note.info.trashedAt != null ||
      incompleteAudio || !note.isValid()) {
      changes.conflicts.add(UNRESOLVED)
      return result()
    }
    // Equal totals cannot tell us whether the same objects were skipped. Uncertain
    // timing alone loses no media and the converter never manufactures anchors.
    val notice = note.info.conversion
    if (notice != null && (notice.missingImages > 0 || notice.skippedObjects > 0)) {
      changes.conflicts.add(UNRESOLVED)
    }
  }
  if (!sameConversion(incoming.info.conversion, base.info.conversion)) changes.source.add(UNRESOLVED)
  if (!sameConversion(local.info.conversion, base.info.conversion)) changes.local.add(UNRESOLVED)
  if (incoming.paginated != base.paginated || local.paginated != base.paginated) changes.conflicts.add(SIZE)

  val title = changes.choose(TITLE, base.info.title, local.info.title, incoming.info.title)
  val recordings = changes.choose(AUDIO, base.recordings, local.recordings, incoming.recordings) { a, b ->
    sameItems(a, b, checkCancelled) { first, second ->
      first.copy(id = second.id, parts = second.parts) == second &&
        sameItems(first.parts, second.parts, checkCancelled) { x, y -> x.copy(id = y.id) == y }
    }
  }
  val positions = base.pages.withIndex().associate { it.value.id to it.index }
  if (local.pages.map { it.id } != base.pages.map { it.id }) {
    changes.local.add(PAGES)
    // The single continuous sheet has no page operations: the caller binds its ID.
    if (!base.paginated) changes.conflicts.add(UNRESOLVED)
  }
  val kept = local.pages.mapNotNullTo(hashSetOf()) { positions[it.id] }
  for (index in base.pages.indices) {
    if (index in kept) continue
    checkCancelled()
    // Deleted here: it stays deleted only if the new file left it as it was.
    val old = base.pages[index]
    val sheet = Comparison()
    sheet.page(old, old, incoming.pages[index], base.paginated, checkCancelled)
    if (sheet.source.isNotEmpty() || sheet.conflicts.isNotEmpty()) {
      changes.source.addAll(sheet.source)
      changes.conflicts.add(PAGES)
      changedPages.add(index)
    }
  }
  val sharedRemoval = mutableSetOf<SamsungArea>()
  val differentDestinations = mutableSetOf<SamsungArea>()
  var underWords = false
  val pages = local.pages.map { edited ->
    checkCancelled()
    val mine = positions[edited.id]?.let { edited.unturned(base.pages[it]) } ?: edited
    // Even a coincidentally reused part ID cannot establish that the audio is the same.
    if (AUDIO in changes.source && (mine.text.anchors.isNotEmpty() || mine.strokes.any { it.audio != null })) {
      changes.conflicts.add(AUDIO)
    }
    val index = positions[mine.id]
    if (index == null) {
      // Added or duplicated here. Objects moved into it count as a local destination, as on any other sheet.
      if (mine.strokes.isNotEmpty()) differentDestinations += INK
      if (mine.images.isNotEmpty()) differentDestinations += IMAGES
      return@map mine.copy(id = newId())
    }
    val sheet = Comparison()
    val page = sheet.page(base.pages[index], mine, incoming.pages[index], base.paginated, checkCancelled)
    // Both branches can agree on deleting an object here yet disagree on
    // whether it was moved, or on its destination. Regenerated Samsung IDs
    // cannot identify the moved object in a different sheet.
    for (area in listOf(INK, IMAGES)) {
      if ((area in sheet.source) != (area in sheet.local)) differentDestinations += area
      if (area !in sheet.source || area !in sheet.local) continue
      val old = base.pages[index]
      val lost = when (area) {
        INK -> !sameItems(old.strokes, mine.strokes.take(old.strokes.size), checkCancelled) { a, b ->
          a.copy(id = b.id) == b
        }
        else -> !sameItems(old.images, mine.images.take(old.images.size), checkCancelled) { a, b ->
          a.copy(id = b.id) == b
        }
      }
      if (lost) sharedRemoval.add(area)
    }
    if (edited.id in written && base.pages[index].pdf != incoming.pages[index].pdf) underWords = true
    if (sheet.source.isNotEmpty()) changedPages.add(index)
    changes.source.addAll(sheet.source)
    changes.local.addAll(sheet.local)
    changes.conflicts.addAll(sheet.conflicts)
    page
  }.linkedAs(local.pages)
  checkCancelled()
  // One text of the file is in pieces here, and the pages where they are have gone apart: nobody can say which piece has changed there.
  val apart = local.pages.withIndex().any { (i, page) ->
    page.text.value.isNotEmpty() && page.textJoint != null && (i == 0 || !page.continuesText(local.pages[i - 1]))
  }
  if (apart && TEXT in changes.source) changes.conflicts.add(TEXT)
  // What was written here over a handout is about that one, and not about the one which has taken its place.
  if (underWords && TEXT in changes.local) changes.conflicts.add(PDF)
  changes.conflicts.addAll(sharedRemoval.intersect(differentDestinations))
  if (changes.conflicts.isNotEmpty()) return result()
  val copy = incoming.copy(
    info = incoming.info.copy(title = title, folderId = local.info.folderId, pinned = local.info.pinned,
      tags = local.info.tags, cover = local.info.cover),
    revision = 0, pages = pages, recordings = recordings,
  )
  if (!copy.isValid()) changes.conflicts.add(UNRESOLVED)
  checkCancelled()
  return result(copy.takeIf { changes.conflicts.isEmpty() })
}

private fun NotebookDocument.isValid() = try {
  validate()
  true
} catch (_: IllegalArgumentException) {
  false
}

private inline fun <T> sameItems(
  a: List<T>, b: List<T>, checkCancelled: () -> Unit, same: (T, T) -> Boolean,
): Boolean {
  if (a === b) return true
  if (a.size != b.size) return false
  for (i in a.indices) {
    if (i % 256 == 0) checkCancelled()
    if (!same(a[i], b[i])) return false
  }
  return true
}

// Compare the relation to the ordered image list, never the freshly generated ID.
// The actual text and images will always come from a single snapshot if linked.
private fun NotePage.comparableText(): PageText {
  if (text.figures.none { it.imageId != null }) return text
  val positions = images.withIndex().associate { it.value.id to it.index.toString() }
  return text.copy(figures = text.figures.map { it.copy(imageId = it.imageId?.let(positions::getValue)) })
}

private class Comparison {
  val source = linkedSetOf<SamsungArea>()
  val local = linkedSetOf<SamsungArea>()
  val conflicts = linkedSetOf<SamsungArea>()

  fun <T> choose(
    area: SamsungArea, base: T, mine: T, incoming: T, same: (T, T) -> Boolean = { a, b -> a == b },
  ): T {
    if (!same(base, mine)) local.add(area)
    if (same(base, incoming)) return mine
    source.add(area)
    if (area !in local) return incoming
    if (!same(mine, incoming)) conflicts.add(area)
    return mine
  }

  fun page(
    base: NotePage, mine: NotePage, incoming: NotePage, paginated: Boolean, checkCancelled: () -> Unit,
  ): NotePage {
    val paper = choose(PAPER, base.paper, mine.paper, incoming.paper)
    val pdf = choose(PDF, base.pdf, mine.pdf, incoming.pdf)
    var text = choose(TEXT, base, mine, incoming) { a, b -> a.comparableText() == b.comparableText() }.text
    val ink = choose(INK, base.strokes, mine.strokes, incoming.strokes) { a, b ->
      sameItems(a, b, checkCancelled) { x, y -> x.copy(id = y.id) == y }
    }
    var images = choose(IMAGES, base.images, mine.images, incoming.images) { a, b ->
      sameItems(a, b, checkCancelled) { x, y -> x.copy(id = y.id) == y }
    }
    if (text.figures.any { it.imageId != null }) {
      val needsSource = TEXT in source && TEXT !in local || IMAGES in source && IMAGES !in local
      val needsLocal = TEXT in local && TEXT !in source || IMAGES in local && IMAGES !in source
      if (needsSource && needsLocal) conflicts.add(IMAGES)
      val linked = if (needsSource) incoming else mine
      text = linked.text
      images = linked.images
    }

    val growing = !paginated && base.pdf == null && mine.pdf == null && incoming.pdf == null &&
      mine.width == base.width && incoming.width == base.width &&
      mine.height >= base.height && incoming.height >= base.height
    val size = if (growing) {
      if (mine.height > base.height) local.add(SIZE)
      if (incoming.height > base.height) source.add(SIZE)
      base.width to maxOf(mine.height, incoming.height)
    } else choose(SIZE, base.width to base.height, mine.width to mine.height, incoming.width to incoming.height)
    // Validation permits off-sheet geometry and cannot establish the height of laid out text.
    if ((incoming.width < base.width || incoming.height < base.height) &&
      (ink.isNotEmpty() || images.isNotEmpty() || text.value.isNotEmpty())) conflicts.add(SIZE)
    val differentSize = mine.width != incoming.width || mine.height != incoming.height
    fun Set<SamsungArea>.annotations() = TEXT in this || INK in this || IMAGES in this
    if (!growing && differentSize && (SIZE in source && local.annotations() || SIZE in local && source.annotations())) {
      conflicts.add(SIZE)
    }
    // A page turned here has everything elsewhere on it: nothing of the other version can be put on it, nor the other page under it.
    if (mine.pdfTurns != incoming.pdfTurns && (source.annotations() || SIZE in source || PDF in source)) conflicts.add(SIZE)
    val retained = INK !in source && ink.isNotEmpty() || IMAGES !in source && images.isNotEmpty() ||
      TEXT !in source && text.value.isNotEmpty()
    if (mine.pdf != incoming.pdf && (PDF in source && (retained || local.annotations() || SIZE in local) ||
        PDF in local && (source.annotations() || SIZE in source))) {
      conflicts.add(PDF)
    }
    return incoming.copy(
      width = size.first, height = size.second,
      paper = paper, pdf = pdf, text = text, strokes = ink, images = images,
      // N2a · Samsung non scrive attributi di pagina: restano quelli scelti qui (il passo delle righe).
      attributes = mine.attributes,
    )
  }
}

private fun sameConversion(a: ConversionNotice?, b: ConversionNotice?): Boolean {
  if (a == null && b == null) return true
  if (a == null || b == null) return false
  if (!a.equivalentTotals(b)) return false
  if (a.pages.isEmpty() || b.pages.isEmpty()) return true
  return a.pages.map { Triple(it.pageIndex, it.missingImages, it.skippedObjects) } ==
    b.pages.map { Triple(it.pageIndex, it.missingImages, it.skippedObjects) }
}

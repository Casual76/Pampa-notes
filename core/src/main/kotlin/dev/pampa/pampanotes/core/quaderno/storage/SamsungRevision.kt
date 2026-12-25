package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.conversion.ImportBudget
import dev.pampa.pampanotes.core.quaderno.conversion.PreparedSamsung
import dev.pampa.pampanotes.core.quaderno.conversion.SamsungArea
import dev.pampa.pampanotes.core.quaderno.conversion.SamsungChanges
import dev.pampa.pampanotes.core.quaderno.conversion.SamsungImport
import dev.pampa.pampanotes.core.quaderno.conversion.samsungChanges
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.linkedAs
import dev.pampa.pampanotes.core.quaderno.text.unflowed
import java.io.Closeable
import java.io.File
import java.io.FilterInputStream

/** A list only for an explicitly selected folder. Never infer identity from a title or a date. */
fun NotebookStore.samsungTargets(
  folder: String, checkCancelled: () -> Unit = {}, allowed: (NoteInfo) -> Boolean,
): List<SamsungTarget> {
  require(NotebookDocument.validId(folder))
  val catalog = catalog(checkCancelled)
  return catalog.notes.mapNotNull { info ->
    checkCancelled()
    if (info.id in catalog.unsupported || !DocumentKind.isSupported(info.kind) ||
      info.trashedAt != null || info.locked || info.folderId != folder || info.conversion == null ||
      info.id in catalog.recordingDrafts || !allowed(info)) return@mapNotNull null
    val revision = catalog.revisions.getValue(info.id)
    samsungSnapshot(info, revision, allowed).use { zip ->
      val previous = NotebookArchive.samsungSources(zip, info.id, checkCancelled).singleOrNull() ?: return@use null
      SamsungTarget(this, info, revision, previous)
    }
  }
}

class SamsungTarget internal constructor(
  private val store: NotebookStore,
  val info: NoteInfo,
  private val revision: Long,
  private val original: Asset,
) {
  /** Reconvert the verified original privately and compare only the same ordered set of Samsung pages. The note
   * may have reordered, duplicated or deleted pages since: they pair by ID (N2a review). Older multi-page imports
   * without a binding to the original share no page ID with it and cannot be compared. */
  fun compare(
    incoming: PreparedSamsung, checkCancelled: () -> Unit = {},
    /** Puts the typed text on the pages where it has room. */
    layout: (NotebookDocument) -> NotebookDocument = { it }, allowed: (NoteInfo) -> Boolean,
  ): SamsungUpdate? {
    fun check() {
      checkCancelled()
      if (!allowed(info)) throw SecurityException()
    }
    check()
    val pages = incoming.pageKeys ?: return null
    val selected = incoming.document
    if (selected.originals.singleOrNull()?.mime != "application/sdocx" ||
      selected.originals.single() == original) return null
    val result = store.pinRevision(info.id, revision).use { pin ->
      // Use the ordinary abandoned-import cleanup if the process exits during conversion.
      store.beginBatch().use { temp ->
        val snapshot = File(temp.location, "previous.sdocx")
        val budget = NotebookArchive.ReadBudget()
        val kept = store.samsungSnapshot(info, revision, allowed).use { zip ->
          require(NotebookArchive.samsungSources(zip, info.id, ::check).singleOrNull() == original)
          snapshot.outputStream().use { NotebookArchive.copyAsset(zip, original, it, ::check) }
          val note = NotebookArchive.read(zip, NotebookArchive.Profile.PRIVATE, false, budget, ::check).single()
          if (!note.paginated && note.pages.size != pages.size || note.originals.singleOrNull() != original ||
            note.draft != null || note.missingMedia.isNotEmpty()) return null
          note
        }
        // A handout of one page was kept as a roll by the versions before. It is a page, as it is converted now.
        val local = if (!kept.paginated && kept.pages.single().pdf != null) kept.copy(paginated = true) else kept
        check()
        val remaining = budget.ink.points + NotebookDocument.editablePoints -
          selected.pages.sumOf { page -> page.strokes.sumOf { it.points.size } }
        if (remaining < 0) return null
        val old = SamsungImport.decode(snapshot, original, temp.location,
          ImportBudget(maxPoints = minOf(remaining, NotebookDocument.editablePoints)), ::check)
        if (old.pageKeys != pages || old.document.paginated != local.paginated) return null
        val base = when {
          // The single continuous sheet has no reorder, insert or delete-page operations.
          !kept.paginated -> old.document.copy(pages = listOf(old.document.pages.single().copy(id = local.pages.single().id)))
          local.pages.mapTo(hashSetOf()) { it.id }.let { ids -> old.document.pages.none { it.id in ids } } -> return null
          else -> old.document
        }
        // In the file of Samsung Notes the typed text is one, and says nothing about the pages: so does ours, for this.
        val written = local.pages.filter { it.text.value.isNotBlank() || it.text.tables.isNotEmpty() || it.text.figures.isNotEmpty() }.mapTo(hashSetOf()) { it.id }
        val changes = samsungChanges(base, local.copy(pages = local.pages.unflowed()), selected, written, ::check)
          .let { it.copy(merged = it.merged?.let(layout)) }.independentCopy()
        pin.deliver { check() }
        SamsungUpdate(store, this, changes, incoming, local.copy(originals = emptyList()).assets().toSet())
      }
    }
    return result
  }

  internal fun snapshot(allowed: (NoteInfo) -> Boolean) = store.samsungSnapshot(info, revision, allowed)

  internal fun requireCurrent(allowed: (NoteInfo) -> Boolean) {
    if (store.revisions(listOf(info.id), allowed).getValue(info.id) != revision) throw StaleRevision()
  }
}

/** The page IDs bind this new copy to its own SDOCX. All nested identities and
 * their references must be independent of both source notes. Validate the
 * writer's actual limits before offering the action in the review. */
internal fun SamsungChanges.independentCopy(): SamsungChanges {
  val note = merged ?: return this
  val independent = note.duplicateContent(note.info.title)
  val candidate = independent.copy(
    info = independent.info.copy(pinned = note.info.pinned), revision = 1,
    pages = independent.pages.mapIndexed { i, page -> page.copy(id = note.pages[i].id) }.linkedAs(note.pages),
  )
  return try {
    NotebookArchive.Plan(listOf(candidate), NotebookArchive.Profile.PRIVATE)
    copy(merged = candidate)
  } catch (_: IllegalArgumentException) {
    copy(merged = null, conflicts = conflicts + SamsungArea.UNRESOLVED)
  }
}

class SamsungUpdate internal constructor(
  private val store: NotebookStore,
  val target: SamsungTarget,
  val changes: SamsungChanges,
  private val incoming: PreparedSamsung,
  private val retained: Set<Asset>,
) {
  val canCombine get() = changes.merged != null && changes.source.isNotEmpty() && changes.conflicts.isEmpty()

  /** Always a distinct note. No background transcription is implied by reconciling earlier audio. */
  fun commit(
    checkCancelled: () -> Unit = {}, allowed: (NoteInfo) -> Boolean,
  ): NotebookDocument = stage(checkCancelled, allowed).use { it.publish(allowed) }

  /** Do expensive projection first. The caller can serialize publication
   * with the current folder authorization, even after a long preparation. */
  fun stage(
    checkCancelled: () -> Unit = {}, allowed: (NoteInfo) -> Boolean,
  ): StagedSamsung {
    check(canCombine)
    val copy = requireNotNull(changes.merged)
    require(copy.info.folderId == target.info.folderId)
    fun check() {
      checkCancelled()
      if (!allowed(target.info)) throw SecurityException()
    }
    check()
    val pending = store.beginBatch()
    try {
      target.snapshot(allowed).use { zip ->
        store.stageSamsungUpdate(pending, copy, ::check) { asset ->
          val file = incoming.assets[asset.sha256]
          val input = if (file != null) file.inputStream() else {
            // Never carry a blob from the previous private source by digest alone.
            require(asset in retained)
            zip.getInputStream(requireNotNull(zip.getEntry(NotebookArchive.blob(asset.sha256))))
          }
          object : FilterInputStream(input) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
              check()
              return super.read(buffer, offset, length)
            }
          }
        }
      }
      check()
      return StagedSamsung(store, pending, target, copy, checkCancelled)
    } catch (failure: Throwable) {
      pending.close()
      throw failure
    }
  }
}

class StagedSamsung internal constructor(
  private val store: NotebookStore,
  private val batch: NotebookBatch,
  private val target: SamsungTarget,
  private val copy: NotebookDocument,
  private val checkCancelled: () -> Unit,
) : Closeable {
  @Synchronized fun publish(allowed: (NoteInfo) -> Boolean): NotebookDocument {
    target.requireCurrent(allowed)
    store.publishSamsungUpdate(batch, copy, checkCancelled) { target.requireCurrent(allowed) }
    return copy
  }

  @Synchronized override fun close() = batch.close()
}

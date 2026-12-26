package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.ink.PageEraser
import dev.pampa.pampanotes.core.quaderno.ink.ErasedStrokes
import dev.pampa.pampanotes.core.quaderno.text.PendingTextEdits
import dev.pampa.pampanotes.core.quaderno.aria.GrammarEdit
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.InkRecorder
import dev.pampa.pampanotes.core.quaderno.storage.inkAddition
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.StaleRevision
import dev.pampa.pampanotes.core.quaderno.storage.SupersededInkSnapshot
import dev.pampa.pampanotes.core.quaderno.storage.UnconfirmedPublication
import dev.pampa.pampanotes.core.quaderno.text.replaceWords
import dev.pampa.pampanotes.core.quaderno.search.SearchText
import dev.pampa.pampanotes.core.quaderno.text.CutWords
import dev.pampa.pampanotes.core.quaderno.text.FlowedText
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.TextCaret
import dev.pampa.pampanotes.core.quaderno.text.TextJoint
import dev.pampa.pampanotes.core.quaderno.text.TextStretch
import dev.pampa.pampanotes.core.quaderno.text.blockAt
import dev.pampa.pampanotes.core.quaderno.text.canBeKept
import dev.pampa.pampanotes.core.quaderno.text.canBeOne
import dev.pampa.pampanotes.core.quaderno.text.continuesText
import dev.pampa.pampanotes.core.quaderno.text.cutAt
import dev.pampa.pampanotes.core.quaderno.text.flowText
import dev.pampa.pampanotes.core.quaderno.text.flowsFrom
import dev.pampa.pampanotes.core.quaderno.text.Held
import dev.pampa.pampanotes.core.quaderno.text.held
import dev.pampa.pampanotes.core.quaderno.text.isValidUtf16
import dev.pampa.pampanotes.core.quaderno.text.joined
import dev.pampa.pampanotes.core.quaderno.text.nextForText
import dev.pampa.pampanotes.core.quaderno.text.pageFor
import dev.pampa.pampanotes.core.quaderno.text.paragraphsForLayout
import dev.pampa.pampanotes.core.quaderno.text.takesText
import dev.pampa.pampanotes.core.quaderno.text.textOf
import dev.pampa.pampanotes.core.quaderno.text.voiceLengths
import dev.pampa.pampanotes.core.quaderno.text.withLineBegun
import dev.pampa.pampanotes.core.quaderno.text.withNumbersBelow
import dev.pampa.pampanotes.core.quaderno.text.withParagraphAsIn
import dev.pampa.pampanotes.core.quaderno.text.withTextJoint
import dev.pampa.pampanotes.core.quaderno.text.withWordsBack
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.core.quaderno.voice.CaptureEnd
import dev.pampa.pampanotes.core.quaderno.voice.TranscriptCorrections
import dev.pampa.pampanotes.core.quaderno.voice.attachCapture
import java.io.File
import java.lang.ref.WeakReference
import java.text.Normalizer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

enum class SaveState { SAVED, SAVING, FAILED, CONFLICT }

class LocalChanges internal constructor(
  val document: NotebookDocument, val files: Map<String, File>,
  /** The parts which were recorded here and are in no note yet: [files] has their only copy. */
  val voices: Set<String> = emptySet(),
)

data class EditingState(
  val document: NotebookDocument,
  val index: Int = 0,
  val save: SaveState = SaveState.SAVED,
  val canUndo: Boolean = false,
  val canRedo: Boolean = false,
  /** A page command may arrive after a round trip or Undo restored the very same page instances. */
  val pageVersion: Long = 0,
  /** Every change to the note, but not going back and forth among them. */
  val steps: Long = 0,
) {
  val page: NotePage get() = document.pages[index]
}

/**
 * Tempi monotoni di un tentativo. La sequenza conta i comandi accettati solo in questa sessione.
 * Lo store misura PREPARED con System.nanoTime(). La sessione usa un orologio iniettabile che di
 * serie coincide con quello dello store. Per confrontare i tempi serve la stessa origine.
 */
data class SaveTiming(
  val sequence: Long,
  val firstCommandNs: Long,
  val lastCommandNs: Long,
  val startedNs: Long,
  val preparedNs: Long?,
  val savedNs: Long?,
)

class NotebookSession private constructor(
  initial: NotebookDocument,
  private val historyInkBytes: Long,
  private val layout: (NotePage, Boolean) -> NotePage,
  private val save: (NotebookDocument, Map<String, File>, (Long) -> Unit) -> NotebookDocument,
  private val observeSave: ((SaveTiming) -> Unit)? = null,
  private val nanoTime: () -> Long = System::nanoTime,
  private val inkRecorder: InkRecorder? = null,
) {
  internal constructor(
    initial: NotebookDocument, layout: (NotePage, Boolean) -> NotePage, store: NotebookStore,
    observeSave: (SaveTiming) -> Unit, inkRecorder: InkRecorder?,
  ) : this(initial, defaultHistoryBudget, layout, store::saveObserved, observeSave, inkRecorder = inkRecorder)

  constructor(initial: NotebookDocument, save: (NotebookDocument, Map<String, File>) -> NotebookDocument) :
    this(initial, defaultHistoryBudget, { page, _ -> page }, { doc, files, _ -> save(doc, files) })

  internal constructor(initial: NotebookDocument, historyInkBytes: Long,
    save: (NotebookDocument, Map<String, File>) -> NotebookDocument) :
    this(initial, historyInkBytes, { page, _ -> page }, { doc, files, _ -> save(doc, files) })

  constructor(initial: NotebookDocument, layout: (NotePage, Boolean) -> NotePage,
    save: (NotebookDocument, Map<String, File>) -> NotebookDocument) :
    this(initial, defaultHistoryBudget, layout, { doc, files, _ -> save(doc, files) })

  constructor(
    initial: NotebookDocument,
    layout: (NotePage, Boolean) -> NotePage,
    save: (NotebookDocument, Map<String, File>, (Long) -> Unit) -> NotebookDocument,
    observeSave: (SaveTiming) -> Unit,
    nanoTime: () -> Long = System::nanoTime,
  ) : this(initial, defaultHistoryBudget, layout, save, observeSave, nanoTime)

  private val photoPlacement = PhotoPlacement(layout)
  private fun position(page: NotePage, paginated: Boolean, prior: NotePage): NotePage =
    photoPlacement.position(page, paginated, prior).onItsPaper(prior, paginated)

  /**
   * Also in a note which is not made of pages, as the ones which came from another app with a handout of one page: the PDF
   * fills its paper, and on a longer one it would be drawn away from what has been written on it.
   */
  private fun NotePage.onItsPaper(prior: NotePage, paginated: Boolean): NotePage =
    if (!paginated && pdf != null && pdf == prior.pdf && width == prior.width && height > prior.height) copy(height = prior.height) else this

  val noteId = initial.info.id
  private val current = MutableStateFlow(EditingState(initial))
  val state: StateFlow<EditingState> = current.asStateFlow()
  private val undo = ArrayDeque<Snapshot>()
  private val redo = ArrayDeque<Snapshot>()
  private val pendingFiles = mutableMapOf<String, File>()
  private val pendingCleanup = mutableMapOf<String, () -> Unit>()
  /** What the file of the note has for certain. */
  private val confirmed = initial.assets().mapTo(hashSetOf()) { it.sha256 }.apply { removeAll(initial.missingMedia) }
  private val retained = initial.assets().associateByTo(linkedMapOf()) { it.sha256 }
  private val writer = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private var lastGroup: String? = null
  private var provisional: WeakReference<PendingTextEdits.Publication>? = null
  private var editTime = 0L
  private var writing = false
  private var finished = false
  /** The note is saved and nothing else can enter: every change from now on is refused. */
  val closed: Boolean @Synchronized get() = finished
  private var changes = 0L
  private var firstPendingNs: Long? = null
  private var lastPendingNs = 0L
  private var unconfirmed: Attempt? = null

  private data class Attempt(
    val number: Long,
    val document: NotebookDocument,
    val files: Map<String, File>,
    val committed: Map<String, () -> Unit>,
    val firstCommandNs: Long,
    val lastCommandNs: Long,
    // Solo lo scrittore modifica il tentativo. La riconciliazione può confermarlo senza ripubblicare.
    var preparedNs: Long? = null,
  )

  private data class Snapshot(
    val document: NotebookDocument, val index: Int, val changedVoice: String? = null,
    val inkBytes: Long = 0, val inverseInkBytes: Long = 0,
  )

  private fun rememberStep(next: NotebookDocument, voice: String?) {
    val old = current.value
    if (undo.size >= MAX_HISTORY) undo.removeFirst()
    undo.addLast(Snapshot(old.document, old.index, voice,
      old.document.retainedInkBytes(next), next.retainedInkBytes(old.document)))

    // A paste initially retains very little old ink. Going back over it can
    // cost the entire group. Budget every possible cursor in the chain now,
    // so Undo never has to throw away the latest version to make room.
    var peak = 0L
    var reversed = 0L
    for (i in undo.lastIndex downTo 0) {
      val step = undo[i]
      reversed += step.inverseInkBytes
      // Before this step all newer steps are in Redo. At any later cursor
      // the older snapshot stays in Undo alongside the peak of that suffix.
      peak = maxOf(reversed, step.inkBytes + peak)
      if (peak > historyInkBytes) {
        // Keep at least the immediate inverse, even for one oversized change.
        repeat(minOf(i + 1, undo.size - 1)) { undo.removeFirst() }
        break
      }
    }
  }

  // User intent survives a failed write and retry for the lifetime of the session.
  @Volatile var titleEdited = false
    private set

  @Synchronized fun rename(title: String) {
    if (finished || title.length > 2048 || title == current.value.document.info.title) return
    titleEdited = true
    setTitle(title)
  }

  /**
   * [quietly]: while somebody is still writing. It belongs to what was written last, so that going back takes away the words and
   * not only their title; and with something to redo it waits, or that would be lost.
   */
  @Synchronized fun suggestTitle(title: String, quietly: Boolean = false) {
    if (finished || titleEdited || title.length > 2048 || quietly && (undo.isEmpty() || redo.isNotEmpty())) return
    val note = current.value.document
    if (!note.info.locked && title != note.info.title) setTitle(title, quietly)
  }

  private fun setTitle(title: String, amend: Boolean = false) {
    val note = current.value.document
    replace(note.copy(info = note.info.copy(title = title)), "title", amend = amend)
  }

  @Synchronized fun favorite(pinned: Boolean) {
    val note = current.value.document
    if (finished || note.info.pinned == pinned) return
    replace(note.copy(info = note.info.copy(pinned = pinned)), sameAssets = true)
  }

  data class LockPublication(val published: Boolean?, val commandSaved: Boolean)

  private class LockCommand(
    val sequence: Long, val target: Boolean, val matches: (NotebookDocument) -> Boolean, val readPublished: () -> Boolean,
  ) {
    val result = CompletableDeferred<LockPublication>()
  }

  private var pendingLock: LockCommand? = null
  private class Unverified(val candidate: NotebookDocument, val matches: (NotebookDocument) -> Boolean)
  private var unverified: Unverified? = null

  /**
   * D54 · La rimozione è visibile solo allo scrittore finché non è confermata. La risposta riguarda
   * la prima pubblicazione che comprende il comando, anche se una modifica successiva fallisce.
   * In caso di errore lo stesso scrittore rilegge il flag prima di accettare qualunque riprova.
   */
  suspend fun changeLock(
    enabled: Boolean, matches: (NotebookDocument) -> Boolean = { false }, readPublished: () -> Boolean,
  ): LockPublication {
    val command = synchronized(this) {
      val old = current.value
      if (finished || old.save == SaveState.CONFLICT || pendingLock != null) {
        return LockPublication(old.document.info.locked, false)
      }
      if (old.document.info.locked == enabled) return LockPublication(enabled, old.save == SaveState.SAVED)
      LockCommand(changes + 1, enabled, matches, readPublished).also {
        pendingLock = it
        apply(Snapshot(old.document.withProtection(true), old.index), sameAssets = true)
      }
    }
    return command.result.await()
  }

  private fun NotebookDocument.withProtection(locked: Boolean): NotebookDocument =
    if (info.locked == locked) this else copy(info = info.copy(locked = locked))

  @Synchronized fun addTag(value: String): Boolean {
    if (finished || value.any { it in "\r\n\u000B\u000C\u0085\u2028\u2029" }) return false
    val tag = value.trim()
    if (tag.isEmpty() || tag.length > 256 || !tag.isValidUtf16()) return false
    val note = current.value.document
    val tags = note.info.tags
    if (tags.size >= 256) return false
    val normalized = Normalizer.normalize(tag, Normalizer.Form.NFC)
    if (normalized.length > 256 || tags.any { Normalizer.normalize(it.trim(), Normalizer.Form.NFC).equals(normalized, ignoreCase = true) })
      return false
    replace(note.copy(info = note.info.copy(tags = tags + normalized)), sameAssets = true)
    return true
  }

  /** Existing imported names retain their spelling, including any leading spaces. */
  @Synchronized fun removeTag(value: String): Boolean {
    val note = current.value.document
    if (finished || value !in note.info.tags) return false
    replace(note.copy(info = note.info.copy(tags = note.info.tags - value)), sameAssets = true)
    return true
  }

  @Synchronized fun edit(page: NotePage, now: Long = System.nanoTime() / 1_000_000) {
    val before = current.value.page
    if (page.id == before.id) editFrom(before, page, now)
  }

  /** D41 · Tutte le pagine raggiunte dalla gomma cambiano nello stesso passo di storia e di salvataggio. */
  fun erasePages(pass: PageEraser): List<NotePage>? =
    erasePages(pass, NotebookDocument.editableStrokes, NotebookDocument.editablePoints)

  @Synchronized internal fun erasePages(pass: PageEraser, maxStrokes: Int, maxPoints: Int): List<NotePage>? {
    val old = current.value
    val note = old.document
    if (finished || old.index != pass.origin ||
      !pass.holds(note.pages, note.paginated, pass.strip.continuousScroll, old.index)) return null
    val edits = pass.gestures.filterValues { it.changed }
    if (edits.isEmpty()) return note.pages
    val results = edits.mapValues { it.value.result() }
    val incoming = hashSetOf<String>()
    for (result in results.values) (result.strokes as? ErasedStrokes)?.let { incoming.addAll(it.parents.keys) }
    val ids = if (incoming.isEmpty()) null else FragmentIds(note, incoming)
    val pages = note.pages.toMutableList()
    var changed = false
    for ((index, gesture) in edits) {
      val before = gesture.base
      val current = pages[index]
      if (current.id != before.id || current.width != before.width) return null
      // The eraser takes ink away and nothing else: a sheet which got shorter again stays short.
      val updated = note.applyPageChange(current, before, results.getValue(index), batch = null, fragmentIds = ids)
        .let { if (it.height == current.height) it else it.copy(height = current.height) }
      if (updated != current) {
        pages[index] = updated
        changed = true
      }
    }
    if (!changed) return note.pages
    if (edits.values.any { it.canSplit } &&
      (pages.sumOf { it.strokes.size.toLong() } > minOf(maxStrokes, NotebookDocument.editableStrokes) ||
        pages.sumOf { p -> p.strokes.sumOf { it.points.size.toLong() } } > minOf(maxPoints, NotebookDocument.editablePoints))) {
      pass.limitReached = true
      return null
    }
    replace(note.copy(pages = pages), sameAssets = true)
    return pages
  }

  /** Un taglio differito non può eliminare una selezione modificata durante la copia delle foto. */
  @Synchronized fun cutFrom(before: NotePage, edited: NotePage, missingMedia: Set<String>): NotePage? =
    if (current.value.page === before && current.value.document.missingMedia == missingMedia) {
      editFrom(before, edited)
    } else null

  // Adjust only the text projection. Geometry, pen strokes and paper can
  // change independently while Android still owns the original word.
  private fun PendingTextEdits.Publication.sourceFor(page: NotePage): NotePage? {
    val last = accepted ?: return null
    val original = source ?: return null
    if (last === page) return original
    if (last.id != page.id || last.text != page.text || last.images != page.images) return null
    return page.copy(text = original.text, images = original.images)
  }

  fun editFrom(before: NotePage, edited: NotePage, now: Long = System.nanoTime() / 1_000_000): NotePage? =
    editFrom(before, edited, null, now)

  @Synchronized fun editFrom(
    before: NotePage, edited: NotePage, batch: PendingTextEdits.Batch?, now: Long = System.nanoTime() / 1_000_000,
  ): NotePage? {
    if (finished || before.id != edited.id) return null
    val old = current.value
    val index = if (before.id == old.page.id) old.index else old.document.pages.indexOfFirst { it.id == before.id }
    val previous = old.document.pages.getOrNull(index) ?: return null
    if (before.pdfTurns != previous.pdfTurns) return addTurned(previous, before, edited, now)
    val publication = batch?.publication
    val original = publication?.sourceFor(previous)
    // A photo or another edit can arrive after the provisional word was saved.
    // In that case the new page contains the provisional word already. Only
    // replay commands that came later, using the IME's coordinates on that word.
    val resume = if (original == null) publication?.visible else null
    val commands = if (resume != null && publication != null) publication.later.batch(resume.text.value) else batch
    val source = original ?: previous
    val input = if (original == null) resume ?: before else publication.input ?: before
    val result = if (input === before) edited else input.copy(text = edited.text)
    val updatedPage = old.document.applyPageChange(source, input, result, commands).reconcilePhotos(source, input)
    val page = (if (updatedPage.text === previous.text && updatedPage.images === previous.images) updatedPage
      else position(updatedPage, old.document.paginated, source)).onItsPaper(previous, old.document.paginated)
    val unchanged = page == previous
    if (publication != null) {
      publication.source = source.takeIf { resume == null }
      publication.input = input.takeIf { resume == null }
      publication.visible = result
      publication.accepted = if (unchanged) previous else page
      publication.later = PendingTextEdits()
      provisional = if (publication.commands == null) null else WeakReference(publication)
    }
    if (unchanged) return previous
    val pages = old.document.pages.toMutableList().apply { set(index, page) }
    // The same words to be seen in another way: a paragraph which began on the pages before is all like that.
    val restyled = page.text.value == previous.text.value && page.text.paragraphs != previous.text.paragraphs
    val updated = old.document.copy(pages = (if (restyled) pages.withParagraphAsIn(index) else pages.withLineBegun(index, previous.text)).withNumbersBelow(index, previous.text))
    if (!old.document.paginated && page.height > previous.height && page.copy(height = previous.height) == previous) {
      apply(Snapshot(updated, old.index))
      return page
    }
    // Reflowing existing photos is part of typing; adding a new one (or adding/removing a table) is its own undo step.
    val textOnly = page.text.value != previous.text.value && page.strokes === previous.strokes &&
      page.images.size == previous.images.size && page.paper == previous.paper &&
      page.text.tables.size == previous.text.tables.size
    val addition = if (inkRecorder != null && old.document.inkAddition(previous, page) != null) page else null
    // Going through every page and attachment at each stroke is not needed when neither a photo nor the paper changed.
    replace(updated, if (textOnly) page.id else null, now, append = addition,
      sameAssets = page.images === previous.images && page.pdf == previous.pdf)
    return page
  }

  /**
   * The sheet still showed [before] when the page turned. A line which has just been written on it turns too, and stays on its words.
   * Of anything else it cannot be said where it should go, and nothing changes.
   */
  private fun addTurned(previous: NotePage, before: NotePage, edited: NotePage, now: Long): NotePage? {
    val line = edited.strokes.lastOrNull() ?: return null
    if (before.pdf != previous.pdf || edited.strokes.size != before.strokes.size + 1 || previous.strokes.any { it.id == line.id } ||
      edited.copy(strokes = before.strokes) != before || before.strokes.indices.any { edited.strokes[it] !== before.strokes[it] }) return null
    var turned = line
    var width = before.width
    var height = before.height
    repeat((previous.pdfTurns - before.pdfTurns).mod(4)) {
      turned = turned.turnedClockwise(height) ?: return null
      width = height.also { height = width }
    }
    return editFrom(previous, previous.copy(strokes = StrokeAppend(previous.strokes, turned)), null, now)
  }

  @Synchronized fun endTypingGroup() {
    lastGroup = null
  }

  fun addImage(pageId: String, image: PageImage, source: File, onSaved: () -> Unit = {}): Boolean =
    addImages(pageId, listOf(image to source)) { onSaved() }

  /**
   * Photos which arrived together: all of them or none, in one step of Undo. A continuous sheet grows with them.
   * [onSaved] is called for each file, when the note on the disk has it.
   */
  @Synchronized fun addImages(pageId: String, photos: List<Pair<PageImage, File>>, onSaved: (File) -> Unit = {}): Boolean {
    if (finished || photos.isEmpty()) return false
    val document = current.value.document
    val index = document.pages.indexOfFirst { it.id == pageId }
    val page = document.pages.getOrNull(index) ?: return false
    val images = photos.map { it.first }
    val next = images.fold(page) { sheet, image -> sheet.reaching(image, document.paginated) }.copy(images = page.images + images)
    try {
      document.copy(pages = document.pages.toMutableList().apply { set(index, next) }).validate()
    } catch (_: IllegalArgumentException) {
      return false
    }
    for ((image, source) in photos) {
      pendingFiles[image.asset.sha256] = source
      pendingCleanup[image.id] = { onSaved(source) }
      retained[image.asset.sha256] = image.asset
    }
    editFrom(page, next)
    lastGroup = null
    return true
  }

  /**
   * The pages of a PDF after the page [after], or after the one which is shown if that has gone: all of them or none, in one step of Undo.
   * [source] is their file until the note on the disk has it, and then [onSaved] is called. Only among pages: a sheet which goes on has none.
   */
  @Synchronized fun insertPdf(after: String, pages: List<NotePage>, source: File, onSaved: () -> Unit = {}): Boolean {
    val old = current.value
    val asset = pages.firstOrNull()?.pdf?.asset ?: return false
    if (finished || !old.document.paginated || pages.any { it.pdf?.asset != asset } || source.length() != asset.bytes) return false
    val place = old.document.pages.indexOfFirst { it.id == after }.let { if (it >= 0) it else old.index } + 1
    val next = old.document.copy(pages = old.document.pages.toMutableList().apply { addAll(place, pages) })
    try {
      next.validate()
    } catch (_: IllegalArgumentException) {
      return false
    }
    pendingFiles[asset.sha256] = source
    pendingCleanup[pages.first().id] = onSaved
    retained[asset.sha256] = asset
    lastGroup = null
    replace(next, index = place)
    return true
  }

  /** A copy a little further down, whole: on a continuous sheet the paper follows it. */
  @Synchronized fun duplicatePicture(pageId: String, source: PageImage): Boolean {
    val document = current.value.document
    val page = document.pages.firstOrNull { it.id == pageId } ?: return false
    if (finished || page.images.size >= 10_000) return false
    // Turned, a photo takes a room of its own: what counts is what is seen of it. One larger than the paper is made to fit.
    val paper = if (document.paginated) page.height.toDouble() else MAX_SHEET
    val fit = minOf(1.0, page.width / 2.0 / source.halfReach(across = true), paper / 2.0 / source.halfReach())
    val whole = if (fit == 1.0) source else source.copy(width = (source.width * fit).toFloat(), height = (source.height * fit).toFloat())
    // Thinner than this the note could no longer be saved, with all that is written after it.
    if (whole.width < MIN_PHOTO_SIDE || whole.height < MIN_PHOTO_SIDE) return false
    fun moved(from: Float, size: Float, reach: Double, room: Double): Float {
      val least = reach - size / 2.0
      val most = room - reach - size / 2.0
      return (if (least >= most) (least + most) / 2 else (from + 32.0).coerceIn(least, most)).toFloat()
    }
    val copy = whole.copy(
      id = java.util.UUID.randomUUID().toString(),
      left = moved(source.left, whole.width, whole.halfReach(across = true), page.width.toDouble()),
      top = moved(source.top, whole.height, whole.halfReach(), paper),
      locked = false,
    )
    val sheet = page.reaching(copy, document.paginated)
    return editFrom(page, sheet.copy(images = sheet.images + copy)) != null
  }

  /**
   * N1 · Incolla tratti e foto in un passo solo di storia. Le foto il cui contenuto questa nota non ha ancora arrivano
   * da [files] (gli appunti dell'app li tengono): restano dove sono, [onSaved] decide se toglierle.
   */
  @Synchronized fun paste(
    pageId: String, strokes: List<PenStroke>, images: List<PageImage>, files: Map<String, File>,
    maxStrokes: Int = NotebookDocument.editableStrokes, maxPoints: Int = NotebookDocument.editablePoints,
    onSaved: () -> Unit = {},
  ): PasteResult {
    if (finished || (strokes.isEmpty() && images.isEmpty())) return PasteResult.INVALID
    val state = current.value
    val index = state.document.pages.indexOfFirst { it.id == pageId }
    val page = state.document.pages.getOrNull(index) ?: return PasteResult.NO_PAGE
    // Lo stesso budget di modifica di «Duplica» e del trasferimento fra pagine: tutta la nota, più quello che arriva.
    var strokeCount = strokes.size.toLong()
    var pointCount = strokes.sumOf { it.points.size.toLong() }
    for (sheet in state.document.pages) {
      strokeCount += sheet.strokes.size
      for (stroke in sheet.strokes) pointCount += stroke.points.size
    }
    if (strokeCount > minOf(maxStrokes, NotebookDocument.editableStrokes) ||
      pointCount > minOf(maxPoints, NotebookDocument.editablePoints)) return PasteResult.LIMIT
    val missing = images.map { it.asset }.distinctBy { it.sha256 }.filterNot { retains(it.sha256) }
    if (missing.any { asset ->
        val file = files[asset.sha256]
        file == null || !file.isFile || file.length() != asset.bytes
      }) return PasteResult.MISSING_FILES
    val next = page.copy(strokes = page.strokes + strokes, images = page.images + images)
    try {
      state.document.copy(pages = state.document.pages.toMutableList().apply { set(index, next) }).validate()
    } catch (_: IllegalArgumentException) {
      return PasteResult.INVALID
    }
    // I file servono già al primo salvataggio che `editFrom` avvia; se la modifica non passa, si tolgono.
    for (asset in missing) {
      pendingFiles[asset.sha256] = files.getValue(asset.sha256)
      retained[asset.sha256] = asset
    }
    val cleanup = images.firstOrNull()?.id
    if (cleanup != null) pendingCleanup[cleanup] = onSaved
    if (editFrom(page, next) == null) {
      for (asset in missing) {
        pendingFiles.remove(asset.sha256)
        if (asset.sha256 !in state.document.missingMedia) retained.remove(asset.sha256)
      }
      if (cleanup != null) pendingCleanup.remove(cleanup)
      return PasteResult.INVALID
    }
    lastGroup = null
    return PasteResult.PASTED
  }

  /**
   * The note on the disk has [asset] and can be read now. While a stroke is being saved it waits. After a save which did
   * not succeed only what it had before is there.
   */
  fun canRead(asset: Asset): Boolean = when (current.value.save) {
    SaveState.SAVED -> true
    SaveState.FAILED -> synchronized(this) { asset.sha256 in confirmed }
    SaveState.SAVING, SaveState.CONFLICT -> false
  }

  /** N1 · La nota ha già il contenuto di questa foto (nel documento o nella sua storia): incollarla non chiede file. */
  @Synchronized fun retains(sha256: String): Boolean {
    val asset = retained[sha256] ?: return false
    if (sha256 in current.value.document.missingMedia) return false
    val pending = pendingFiles[sha256] ?: return true
    return pending.isFile && pending.length() == asset.bytes
  }

  @Synchronized fun addTextPhoto(
    pageId: String,
    image: PageImage,
    source: File,
    cursor: PhotoCursor,
    onSaved: () -> Unit = {},
  ): Boolean {
    if (finished) return false
    val state = current.value
    val page = state.document.pages.firstOrNull { it.id == pageId } ?: return false
    // If the photo was pasted before a provisional save, its cursor still belongs to
    // the original word. Apply it there before replaying the IME's current projection.
    val input = provisional?.get()?.takeIf { it.commands != null }
    val start = input?.input
    val visible = input?.visible
    val sourceWithPhoto = if (start != null && cursor.startedIn(start.text.value)) {
      input.sourceFor(page)?.insertPhoto(cursor, image)
    } else null
    val next = if (sourceWithPhoto != null && visible != null && start != null) {
      state.document.applyPageChange(sourceWithPhoto, start, visible, input.commands)
        .reconcilePhotos(sourceWithPhoto, start)
    } else page.insertPhoto(cursor, image) ?: return false
    val positioned = position(next, state.document.paginated, page)
    val pages = state.document.pages.toMutableList()
    pages[pages.indexOfFirst { it.id == pageId }] = positioned
    val updated = state.document.copy(pages = pages)
    updated.validate()
    pendingFiles[image.asset.sha256] = source
    pendingCleanup[image.id] = onSaved
    retained[image.asset.sha256] = image.asset
    if (sourceWithPhoto != null && input != null) {
      input.source = sourceWithPhoto
      input.accepted = positioned
    }
    replace(updated)
    return true
  }

  @Synchronized fun reframePicture(
    pageId: String, expected: PageImage, replacement: PageImage?, pin: Boolean,
  ): Boolean {
    if (finished) return false
    val page = current.value.page
    if (page.id != pageId) return false
    val edited = page.changePhoto(expected, replacement) ?: return false
    // Applying a crop/rotation and pinning in the same gesture should produce
    // exactly the same geometry as doing the two commands individually.
    // Locking an inline photo also pins it so text reflow cannot move a locked image.
    val effectivePin = pin || (replacement?.locked == true)
    val next = if (effectivePin && edited.text.figures.any { it.imageId == expected.id }) {
      // Pin the position of this photo only. editFrom lays out the other lines once.
      val image = if (expected == replacement) expected else
        position(edited, current.value.document.paginated, page).images.first { it.id == expected.id }
      edited.copy(images = edited.images.map { if (it.id == image.id) image else it },
        text = edited.text.pinPhotos(setOf(expected.id)))
    } else edited
    return editFrom(page, next) != null
  }

  @Synchronized fun reserveRecording(draft: CaptureDraft): Boolean {
    val current = current.value
    if (finished || current.document.draft != null ||
      current.save == SaveState.CONFLICT || current.save == SaveState.FAILED) return false
    val note = current.document.copy(draft = draft)
    note.validate()
    if (draft.append) skipPendingRemoval(draft.recordingId)
    lastGroup = null
    apply(Snapshot(note, current.index), aboutVoice = true)
    return true
  }

  /** Resuming a recording supersedes a pending removal of that same
   * recording. A later edit to an unrelated page is still reversible.
   * Stop at the first state that would replace a page with stripped links. */
  private fun skipPendingRemoval(id: String) {
    val index = redo.indexOfLast { step ->
      step.changedVoice == id && step.document.recordings.none { it.id == id }
    }
    if (index < 0) return
    val removed = redo.removeAt(index).document
    if (index == 0) return
    val prior = redo.getOrNull(index)?.document ?: current.value.document
    val voice = prior.recordings.indexOfFirst { it.id == id }
    val original = prior.pages.associateBy { it.id }
    val stripped = removed.pages.filter { original[it.id] !== it }.associateBy { it.id }
    val retired = removed.originals.toSet() - prior.originals.toSet()
    for (i in index - 1 downTo 0) {
      val next = redo[i].document
      val byId = next.pages.associateBy { it.id }
      if (voice < 0 || next.recordings.any { it.id == id } || stripped.values.any { byId[it.id] !== it }) {
        repeat(i + 1) { redo.removeFirst() }
        break
      }
      val pages = next.pages.map { page ->
        if (stripped[page.id] === page) original.getValue(page.id) else page
      }
      val voices = next.recordings.toMutableList().apply { add(minOf(voice, size), prior.recordings[voice]) }
      redo[i] = redo[i].copy(document = next.copy(pages = pages, recordings = voices,
        originals = next.originals.filterNot { it in retired }))
    }
  }

  @Synchronized fun mark(partId: String, timeMs: Long, label: String = ""): Boolean {
    val current = current.value
    val draft = current.document.draft ?: return false
    if (finished || draft.partId != partId || timeMs !in 0L..86_400_000L || label.length > 512) return false
    val mark = Bookmark(label = label, audio = AudioAnchor(partId, timeMs))
    val updated = draft.copy(bookmarks = draft.bookmarks + mark)
    apply(Snapshot(current.document.copy(draft = updated), current.index), aboutVoice = true)
    return true
  }

  @Synchronized fun finishRecording(
    partId: String,
    part: RecordingPart?,
    file: File?,
    onSaved: () -> Unit = {},
  ): Boolean {
    val current = current.value
    val draft = current.document.draft ?: return false
    if (finished || draft.partId != partId) return false
    if (part != null) requireNotNull(file)
    // Preserve the sharing between all retained pen lifts. Otherwise
    // Redo retains a full list per page after an audio correction.
    val end = CaptureEnd(draft, part)
    end.prepare(undo.asSequence().map { it.document } + current.document + redo.asSequence().map { it.document })
    fun Snapshot.settle() = if (document.draft?.partId == partId)
      copy(document = end.finish(document)) else this
    for (i in undo.indices) undo[i] = undo[i].settle()
    val completed = end.finish(current.document)
    for (i in redo.indices.reversed()) redo[i] = redo[i].settle()
    if (part != null) {
      pendingFiles[part.asset.sha256] = requireNotNull(file)
      retained[part.asset.sha256] = part.asset
    }
    pendingCleanup[partId] = onSaved
    lastGroup = null
    apply(Snapshot(completed, current.index), aboutVoice = true)
    return true
  }

  /**
   * The words of a recording which arrive from outside while its note is open. Nobody has done it on the page: Undo does not take them
   * away, and going back to a step before them keeps them. [parts] is what has been heard.
   */
  suspend fun receiveTranscript(
    id: String, parts: List<RecordingPart>, version: RecordingVersion,
    /** Asked at the last moment, where the words are put: something may have begun in the meantime, as protecting the note. */
    allowed: () -> Boolean = { true },
    /** Whether somebody still waits for them. It may read the disk. */
    wanted: () -> Boolean = { true },
  ): Reception {
    fun NotebookDocument.heard() = copy(recordings = recordings.map {
      if (it.id != id || it.parts != parts || it.versions.any { old -> old.id == version.id }) it
      else it.copy(versions = it.versions + version, currentVersion = it.currentVersion ?: version.id)
    })
    /** Null when it can be taken. */
    fun refused(): Reception? {
      val state = current.value
      if (finished || !allowed() || pendingLock != null || state.document.draft != null || state.document.info.locked || state.document.info.trashedAt != null ||
        state.save == SaveState.CONFLICT || state.save == SaveState.FAILED) return Reception.LATER
      val recording = state.document.recordings.firstOrNull { it.id == id }
      return if (recording == null || recording.parts != parts) Reception.GONE else null
    }
    repeat(3) {
      val (note, number) = synchronized(this) { refused()?.let { return it }; current.value.document to changes }
      // The whole retained history is looked at before touching the note or the steps: what a file cannot hold would stay in all of them.
      val fits = withContext(Dispatchers.Default) {
        val fits = try { note.heard().let { it.validate(); NotebookArchive.checkCorrection(it) }; true } catch (_: IllegalArgumentException) { false }
        if (wanted()) fits else null
      } ?: return Reception.GONE
      synchronized(this) {
        refused()?.let { return it }
        if (number == changes) {
          if (!fits) return Reception.TOO_LARGE
          for (i in undo.indices) undo[i] = undo[i].copy(document = undo[i].document.heard())
          for (i in redo.indices) redo[i] = redo[i].copy(document = redo[i].document.heard())
          lastGroup = null
          val state = current.value
          val next = state.document.heard()
          apply(Snapshot(next, state.index), aboutVoice = true)
          return if (next.recordings.first { it.id == id }.currentVersion == version.id) Reception.TAKEN else Reception.BESIDE
        }
      }
    }
    // Somebody is writing without ever stopping.
    return Reception.LATER
  }

  /** [BESIDE]: another version was in use, and still is. [GONE]: the recording is not the one which was heard. */
  enum class Reception { TAKEN, BESIDE, LATER, GONE, TOO_LARGE }

  @Synchronized fun renameRecording(id: String, title: String) {
    val name = title.trim()
    if (name.length !in 1..512) return
    changeVoice(id) { it.copy(title = name) }
  }

  @Synchronized fun selectTranscript(id: String, versionId: String) {
    changeVoice(id) { recording ->
      if (recording.versions.none { it.id == versionId }) recording else recording.copy(currentVersion = versionId, manuallySelected = true)
    }
  }

  @Synchronized fun removeRecording(id: String) {
    changeVoice(id) { null }
  }

  /** Q7 (`LEZIONE.md` §1) · Aggiunge un segnalibro a una registrazione esistente con supporto Undo/Redo. */
  @Synchronized fun addBookmark(
    recordingId: String,
    partId: String,
    timeMs: Long,
    label: String = "",
  ): Boolean {
    val cleanLabel = label.trim()
    if (finished || cleanLabel.length > 512 || !cleanLabel.isValidUtf16()) return false
    var added = false
    changeVoice(recordingId) { rec ->
      val part = rec.parts.firstOrNull { it.id == partId } ?: return@changeVoice rec
      if (timeMs !in 0L..part.durationMs || rec.bookmarks.size >= 1_000) return@changeVoice rec
      added = true
      val mark = Bookmark(label = cleanLabel, audio = AudioAnchor(partId, timeMs))
      rec.copy(bookmarks = (rec.bookmarks + mark).sortedWith(compareBy({ partOrder(rec, it.audio.partId) }, { it.audio.startMs })))
    }
    return added
  }

  /** Q7 (`LEZIONE.md` §1) · Rinomina un segnalibro esistente con supporto Undo/Redo. */
  @Synchronized fun renameBookmark(
    recordingId: String,
    bookmarkId: String,
    label: String,
  ): Boolean {
    val cleanLabel = label.trim()
    if (finished || cleanLabel.length > 512 || !cleanLabel.isValidUtf16()) return false
    var changed = false
    changeVoice(recordingId) { rec ->
      val currentMark = rec.bookmarks.firstOrNull { it.id == bookmarkId } ?: return@changeVoice rec
      if (currentMark.label == cleanLabel) return@changeVoice rec
      changed = true
      rec.copy(bookmarks = rec.bookmarks.map { if (it.id == bookmarkId) it.copy(label = cleanLabel) else it })
    }
    return changed
  }

  /** Q7 (`LEZIONE.md` §1) · Elimina un segnalibro esistente con supporto Undo/Redo. */
  @Synchronized fun removeBookmark(
    recordingId: String,
    bookmarkId: String,
  ): Boolean {
    if (finished) return false
    var removed = false
    changeVoice(recordingId) { rec ->
      if (rec.bookmarks.none { it.id == bookmarkId }) return@changeVoice rec
      removed = true
      rec.copy(bookmarks = rec.bookmarks.filterNot { it.id == bookmarkId })
    }
    return removed
  }

  /**
   * Lotto F (T24) · Applica un ritaglio non distruttivo (`trimStartMs..trimEndMs`) alla parte [partId] in 1 passo Undo.
   * L'audio originale resta intatto nel `.pn` privato e nei backup; l'export pulito (`CurrentCopy`/`CurrentAudio`)
   * materializza solo l'intervallo visibile. Rifiutato se è attiva una bozza di registrazione.
   */
  @Synchronized fun trimRecordingPart(
    recordingId: String,
    partId: String,
    startMs: Long,
    endMs: Long?,
  ): Boolean {
    val snap = current.value
    if (finished || snap.save == SaveState.CONFLICT || snap.document.draft != null) return false
    val missing = snap.document.missingMedia
    var applied = false
    changeVoice(recordingId) { rec ->
      val idx = rec.parts.indexOfFirst { it.id == partId }
      if (idx < 0) return@changeVoice rec
      val part = rec.parts[idx]
      if (part.durationMs <= 0L || part.needsReview || part.asset.sha256 in missing) return@changeVoice rec
      val minWindow = minOf(500L, part.durationMs)
      val cleanStart = startMs.coerceIn(0L, (part.durationMs - minWindow).coerceAtLeast(0L))
      val rawEnd = (endMs ?: part.durationMs).coerceIn(cleanStart + minWindow, part.durationMs)
      if (rawEnd - cleanStart < minWindow) return@changeVoice rec
      val normalizedEnd = rawEnd.takeIf { it < part.durationMs }
      val updated = part.copy(trimStartMs = cleanStart, trimEndMs = normalizedEnd)
      if (updated == part) return@changeVoice rec
      applied = true
      val nextParts = rec.parts.toMutableList().apply { this[idx] = updated }
      rec.copy(parts = nextParts)
    }
    return applied
  }

  /** Lotto F (T24) · Ripristina l'audio completo non ritagliato della parte [partId] (o di tutte le parti) in 1 passo Undo. */
  @Synchronized fun resetRecordingTrim(
    recordingId: String,
    partId: String? = null,
  ): Boolean {
    val snap = current.value
    if (finished || snap.save == SaveState.CONFLICT || snap.document.draft != null) return false
    var reset = false
    changeVoice(recordingId) { rec ->
      val nextParts = rec.parts.map { part ->
        if ((partId == null || part.id == partId) && part.isTrimmed) {
          reset = true
          part.copy(trimStartMs = 0L, trimEndMs = null)
        } else part
      }
      if (!reset) rec else rec.copy(parts = nextParts)
    }
    return reset
  }

  private fun partOrder(recording: Recording, partId: String): Int =
    recording.parts.indexOfFirst { it.id == partId }.let { if (it >= 0) it else Int.MAX_VALUE }

  suspend fun correctWords(id: String, expected: RecordingVersion, start: Int, end: Int, replacement: String) =
    correctVersion(id, expected) { TranscriptCorrections.replace(it, start, end, replacement) }

  suspend fun correctSpeaker(id: String, expected: RecordingVersion, from: String, to: String) =
    correctVersion(id, expected) { TranscriptCorrections.renameSpeaker(it, from, to) }

  suspend fun correctSpeaker(id: String, expected: RecordingVersion, partId: String, from: String, to: String) =
    correctVersion(id, expected) { TranscriptCorrections.renameSpeaker(it, partId, from, to) }

  private suspend fun correctVersion(
    id: String, expected: RecordingVersion, edit: (RecordingVersion) -> RecordingVersion?,
  ): Boolean {
    val (note, number) = synchronized(this) {
      val state = current.value
      if (finished || state.document.draft != null || state.save == SaveState.CONFLICT) return false
      state.document to changes
    }
    val corrected = withContext(Dispatchers.Default) {
      val original = note.recordings.firstOrNull { it.id == id } ?: return@withContext null
      if (original.currentVersion != expected.id || original.versions.singleOrNull { it.id == expected.id } != expected)
        return@withContext null
      val version = edit(expected) ?: return@withContext null
      val voice = original.copy(versions = original.versions + version, currentVersion = version.id, manuallySelected = true)
      val candidate = note.copy(recordings = note.recordings.map { if (it.id == id) voice else it })
      // Check the whole retained history before touching the note or undo stack.
      val units = candidate.recordings.sumOf { entry -> entry.versions.sumOf { it.text.length.toLong() } }
      if (units >= NotebookArchive.MAX_METADATA) return@withContext null
      try {
        NotebookArchive.checkCorrection(candidate)
        candidate
      } catch (_: IllegalArgumentException) {
        null
      }
    } ?: return false
    return synchronized(this) {
      if (finished || number != changes || current.value.save == SaveState.CONFLICT) return false
      replace(corrected, voice = id)
      true
    }
  }

  private fun changeVoice(id: String, change: (Recording) -> Recording?) {
    val document = current.value.document
    if (document.draft != null) return
    val current = document.recordings.firstOrNull { it.id == id } ?: return
    val replacement = change(current)
    if (current == replacement) return
    val recordings = document.recordings.mapNotNull { if (it.id == id) replacement else it }
    val pages = if (replacement != null) document.pages else {
      val removed = current.parts.mapTo(hashSetOf()) { it.id }
      document.pages.map { page ->
        val anchors = page.text.anchors
        val text = if (anchors.none { it.audio.partId in removed }) page.text else
          page.text.copy(anchors = anchors.filterNot { it.audio.partId in removed })
        val strokes = if (page.strokes.none { it.audio?.partId in removed }) page.strokes else
          page.strokes.map { if (it.audio?.partId in removed) it.copy(audio = null) else it }
        if (text === page.text && strokes === page.strokes) page else page.copy(text = text, strokes = strokes)
      }
    }
    replace(document.copy(recordings = recordings, pages = pages), voice = id)
  }

  enum class Replacement { APPLIED, STALE, TOO_LARGE }

  private class PreparedText(
    val result: Replacement, val updates: Map<Int, NotePage> = emptyMap(), val show: Int = 0,
  )

  @Synchronized fun replaceTyped(matches: List<TextMatch>, text: String): Boolean {
    if (finished) return false
    return applyText(prepareText(current.value.document, matches, text)) == Replacement.APPLIED
  }

  /** Keep large text transformations and PN capacity checks outside the UI thread
   * and the session lock. A later command invalidates the whole prepared change. */
  suspend fun replaceTypedResult(matches: List<TextMatch>, text: String): Replacement {
    if (matches.size !in 1..500) return Replacement.STALE
    val (source, number) = synchronized(this) {
      if (finished) return Replacement.STALE
      current.value.document to changes
    }
    val ranges = matches.toList()
    val plan = withContext(Dispatchers.Default) { prepareText(source, ranges, text) { ensureActive() } }
    val context = currentCoroutineContext()
    return synchronized(this) {
      context.ensureActive()
      if (finished || number != changes) Replacement.STALE else applyText(plan)
    }
  }

  private fun applyText(plan: PreparedText): Replacement {
    if (plan.updates.isEmpty()) return plan.result
    val previous = current.value.document
    val pages = previous.pages.toMutableList()
    for ((index, page) in plan.updates) pages[index] = page
    replace(previous.copy(pages = pages), index = plan.show)
    return Replacement.APPLIED
  }

  private fun prepareText(
    document: NotebookDocument, matches: List<TextMatch>, text: String, checkCancelled: () -> Unit = {},
  ): PreparedText {
    if (matches.size !in 1..500 || text.length > 512 || !text.isValidUtf16()) return PreparedText(Replacement.STALE)
    val ordered = matches.groupBy { it.index }.mapValues { (index, occurrences) ->
      val page = document.pages.getOrNull(index) ?: return PreparedText(Replacement.STALE)
      // findTyped has already checked its own ranges against this immutable
      // source. Avoid rescanning the entire prefix on the UI thread.
      val boundaries by lazy { SearchText.Graphemes(page.text.value) }
      var cursor = 0
      occurrences.sortedBy { it.start }.map { hit ->
        if (hit.pageId != page.id || hit.source != page.text || hit.crossesBlock ||
          hit.start < cursor || hit.start >= hit.end || hit.end > page.text.value.length ||
          !hit.checkedByFind && (!boundaries.isBoundary(hit.start) || !boundaries.isBoundary(hit.end))) return PreparedText(Replacement.STALE)
        cursor = hit.end
        hit.start until hit.end
      }
    }
    // Some words go through more pages. They are replaced as in one text, and the new ones are on the page of their beginning.
    val cut = hashMapOf<Int, PageText>()
    val taken = hashMapOf<Int, Int>()
    for (rest in matches.flatMap { it.rests }) {
      val page = document.pages.getOrNull(rest.index) ?: return PreparedText(Replacement.STALE)
      if (rest.pageId != page.id || rest.source != page.text || rest.end !in 1..page.text.value.length ||
        ordered[rest.index].orEmpty().any { it.first < rest.end } || taken.put(rest.index, rest.end) != null) return PreparedText(Replacement.STALE)
    }
    // What each page had, next to a cut which is already right: only what goes away after that can leave a line without its beginning.
    val uncut = hashMapOf<Int, PageText>()
    val across = matches.filter { it.rests.isNotEmpty() }.sortedByDescending { it.index }
    for (hit in across) {
      checkCancelled()
      if (hit.end != hit.source.value.length || hit.rests.first().index <= hit.index) return PreparedText(Replacement.STALE)
      val on = listOf(hit.index) + hit.rests.map { it.index }
      val texts = on.map { cut[it] ?: document.pages[it].text }
      if (!texts.canBeOne()) return PreparedText(Replacement.TOO_LARGE)
      val end = texts.dropLast(1).sumOf { it.value.length } + hit.rests.last().end
      val whole = texts.reduce(PageText::joined).replaceWords(listOf(hit.start until end), text) ?: return PreparedText(Replacement.TOO_LARGE)
      val parts = whole.cutAt(hit.start + text.length)
      for (index in on) cut[index] = PageText()
      for (rest in hit.rests.dropLast(1)) uncut[rest.index] = PageText()
      if (hit.start + text.length > 0) cut[hit.index] = parts.head
      cut[on.last()] = parts.tail
      uncut[hit.index] = parts.head
    }
    val renewed = document.pages.toMutableList()
    val placement = PhotoPlacement(layout)
    var anchorCount = 0L
    val touched = (ordered.keys + taken.keys).sorted()
    val longer = across.associate { it.index to it.start }
    for (index in touched) {
      checkCancelled()
      val gone = taken[index] ?: 0
      val ranges = ordered[index].orEmpty().filter { it.first != longer[index] }.map { it.first - gone..it.last - gone }
      val page = renewed[index]
      // Even the mandatory field names of a PN text anchor take more than
      // 48 bytes. Stop before a heavily overlapping input allocates millions
      // of fragments that could never fit. Check the real archive below.
      val remaining = NotebookArchive.MAX_METADATA / 48 - anchorCount
      val old = cut[index] ?: page.text
      val updated = (if (ranges.isEmpty()) old else old.replaceWords(ranges, text, remaining.toInt())) ?: return PreparedText(Replacement.TOO_LARGE)
      anchorCount += updated.anchors.size
      if (updated != page.text) renewed[index] = placement.position(page.copy(text = updated), document.paginated, page).onItsPaper(page, document.paginated)
    }
    // From the last one: a line can lose its beginning on more pages, and the first of them says how it is.
    val pages = touched.asReversed().fold(renewed.toList()) { all, index ->
      val before = uncut[index] ?: document.pages[index].text
      all.withLineBegun(index, before).withNumbersBelow(index, before)
    }
    if (document.pages == pages) return PreparedText(Replacement.APPLIED)
    checkCancelled()
    // Paragraphs and even a few long recording identifiers can exhaust the
    // budget long before the maximum possible number of fragments is reached.
    try {
      NotebookArchive.checkTextReplacement(document.copy(pages = pages))
    } catch (_: NotebookArchive.MetadataCapacity) {
      return PreparedText(Replacement.TOO_LARGE)
    }
    return PreparedText(Replacement.APPLIED, pages.indices.filter { pages[it] !== document.pages[it] }.associateWith { pages[it] }, matches.first().index)
  }

  /**
   * Q10 (`LEZIONE.md` §2) · Applica in 1 solo passo atomico di Undo un insieme ordinato di correzioni Grammar Diff,
   * verificando la revisione corrente, il testo atteso, i confini di grafema e preservando `TextSpan` e `TextAnchor`.
   */
  @Synchronized fun applyGrammarEdits(
    expectedRevision: Long,
    pageId: String,
    expectedText: PageText,
    edits: List<GrammarEdit>,
  ): Boolean {
    if (finished || edits.isEmpty() || edits.size > 500) return false
    val previous = current.value
    if (previous.save == SaveState.CONFLICT || previous.document.draft != null) return false
    if (previous.document.revision != expectedRevision) return false
    val pageIndex = previous.document.pages.indexOfFirst { it.id == pageId }
    if (pageIndex < 0) return false
    val page = previous.document.pages[pageIndex]
    if (page.text != expectedText) return false
    val raw = page.text.value
    val boundaries = java.text.BreakIterator.getCharacterInstance(java.util.Locale.ROOT).apply { setText(raw) }
    val sorted = edits.sortedBy { it.start }
    var prevEnd = 0
    for (edit in sorted) {
      if (edit.start < prevEnd || edit.end > raw.length) return false
      if (!boundaries.isBoundary(edit.start) || !boundaries.isBoundary(edit.end)) return false
      if (raw.substring(edit.start, edit.end) != edit.original) return false
      if (page.text.figures.any { it.offset in edit.start until edit.end } ||
        page.text.tables.any { it.offset in edit.start until edit.end }) return false
      prevEnd = edit.end
    }
    val editor = PageTextEditor(page.text)
    for (edit in sorted.asReversed()) {
      if (!editor.replacePreservingAnchors(edit.start, edit.end, edit.replacement)) return false
    }
    val updatedPage = position(page.copy(text = editor.page), previous.document.paginated, page)
    val pages = previous.document.pages.toMutableList()
    pages[pageIndex] = updatedPage
    val candidate = previous.document.copy(pages = pages)
    try {
      candidate.validate()
      NotebookArchive.checkTextReplacement(candidate)
    } catch (_: IllegalArgumentException) {
      return false
    } catch (_: NotebookArchive.MetadataCapacity) {
      return false
    }
    lastGroup = null
    replace(candidate, group = null, index = pageIndex)
    return true
  }

  @Synchronized fun showPage(index: Int) {
    if (finished || index !in current.value.document.pages.indices) return
    lastGroup = null
    val old = current.value
    if (old.index != index) current.value = old.copy(index = index, pageVersion = old.pageVersion + 1)
  }

  /** [fill] writes on the new page in the same step: one Undo takes away both. False when there is no place for a page. */
  @Synchronized fun insertPage(fill: (NotePage) -> NotePage = { it }): Boolean {
    val previous = current.value
    val pages = previous.document.pages.toMutableList()
    if (finished || pages.size >= NotebookDocument.MAX_PAGES) return false
    val next = previous.index + 1
    val page = previous.page
    // NUCLEO §5.2 · Su una nota a pagine si conserva il formato e l'orientamento della pagina corrente (A4
    // orizzontale, Letter, 16:9, PDF); solo convertendo un rotolo continuo in pagine si usa la proporzione di serie.
    val nextHeight = if (previous.document.paginated) page.height.coerceAtMost(100_000f)
    else pageSize(PageFormat.A4, PageOrientation.PORTRAIT, shortSide = page.width).height
    pages.add(next, fill(NotePage(width = page.width, height = nextHeight, paper = page.paper).sameRuling(page)))
    replace(previous.document.copy(paginated = true, pages = pages), index = next)
    return true
  }

  /** N2a · Una pagina nuova del formato scelto dopo quella mostrata, con la sua carta e il suo passo delle righe. */
  @Synchronized fun insertPage(size: PageSize): Boolean {
    val previous = current.value
    val pages = previous.document.pages.toMutableList()
    if (finished || pages.size >= NotebookDocument.MAX_PAGES ||
      size.width !in 1f..100_000f || size.height !in 1f..100_000f) return false
    val next = previous.index + 1
    val page = previous.page
    pages.add(next, NotePage(width = size.width, height = size.height, paper = page.paper).sameRuling(page)
      .withShortSideRuling())
    replace(previous.document.copy(paginated = true, pages = pages), index = next)
    return true
  }

  /** Lotto E · Inserisce una pagina nuova prima della pagina [index], conservando formato, carta, tinta e modello. */
  @Synchronized fun insertPageBefore(index: Int = current.value.index): Boolean {
    val previous = current.value
    val pages = previous.document.pages.toMutableList()
    if (finished || !previous.document.paginated || pages.size >= NotebookDocument.MAX_PAGES || index !in pages.indices) {
      return false
    }
    val page = pages[index]
    val nextHeight = page.height.coerceAtMost(100_000f)
    pages.add(index, NotePage(width = page.width, height = nextHeight, paper = page.paper).sameRuling(page))
    replace(previous.document.copy(paginated = true, pages = pages), index = index)
    return true
  }

  /**
   * Lotto E · Ruota di 90° la pagina [index] (Verticale <-> Orizzontale) scambiando `width` e `height` in 1 passo Undo.
   * Mantiene il formato se il cambio taglierebbe contenuti o altererebbe uno sfondo PDF o fotografico.
   */
  @Synchronized fun rotatePage(index: Int = current.value.index): Boolean {
    val page = current.value.document.pages.getOrNull(index) ?: return false
    val turned = orientation(page) ?: return false
    return page.keepsGraphicsAfterTurn(turned) && applyOrientation(index, page, turned)
  }

  /** Scan the ink outside the UI thread and the session monitor. Only the exact page can accept the result. */
  suspend fun rotatePageAsync(index: Int, expected: NotePage): Boolean {
    val before = current.value
    val turned = synchronized(this) {
      if (before.document.pages.getOrNull(index) !== expected) return false
      orientation(expected)
    } ?: return false
    if (!withContext(Dispatchers.Default) { expected.keepsGraphicsAfterTurn(turned) }) return false
    return synchronized(this) {
      current.value.pageVersion == before.pageVersion && applyOrientation(index, expected, turned)
    }
  }

  /** These pages of a PDF a quarter clockwise with what is on them, in one step: all of them, or none if one cannot. */
  @Synchronized fun turnPdfPages(ids: Set<String>): Boolean {
    val document = current.value.document
    return turnPdfPages(document.pages, document.turned(ids) ?: return false)
  }

  /** As [turnPdfPages], for many pages at once: they are turned aside, while nothing can be written on them. */
  suspend fun turnPdfPagesAsync(ids: Set<String>): Boolean {
    val document = current.value.document
    return turnPdfPages(document.pages, withContext(Dispatchers.Default) { document.turned(ids) } ?: return false)
  }

  @Synchronized private fun turnPdfPages(before: List<NotePage>, turned: List<NotePage>): Boolean {
    if (finished || current.value.document.pages !== before) return false
    lastGroup = null
    replace(current.value.document.copy(pages = turned), index = current.value.index, sameAssets = true)
    return true
  }

  private fun NotebookDocument.turned(ids: Set<String>): List<NotePage>? {
    if (ids.isEmpty() || !paginated || pages.count { it.id in ids } != ids.size) return null
    return pages.map { page -> if (page.id in ids) page.turnedClockwise() ?: return null else page }
  }

  private fun orientation(page: NotePage): NotePage? {
    if (finished || !current.value.document.paginated || page.pdf != null || page.width == page.height) return null
    if (page.height !in 1f..100_000f || page.width !in 1f..100_000f) return null
    val rotated = page.copy(width = page.height, height = page.width).withShortSideRuling()
    if (rotated.attributes.size > NotebookDocument.MAX_PAGE_ATTRIBUTES) return null
    return position(rotated, true, page)
  }

  @Synchronized private fun applyOrientation(index: Int, expected: NotePage, turned: NotePage): Boolean {
    val previous = current.value
    val pages = previous.document.pages
    if (finished || !previous.document.paginated || pages.getOrNull(index) !== expected) return false
    val updated = pages.toMutableList().apply { this[index] = turned }
    replace(previous.document.copy(pages = updated), index = previous.index, sameAssets = true)
    return true
  }

  /**
   * Lotto E · Applica carta, passo delle righe, tinta e modello a tutte le pagine non-PDF della nota in 1 passo Undo.
   */
  @Synchronized fun applyPaperToAllPages(
    paper: Paper,
    spacing: Int = current.value.page.paperSpacing,
    tint: PaperTint = current.value.page.paperTint,
    template: PaperTemplate = current.value.page.paperTemplate,
  ): Boolean {
    val previous = current.value
    if (finished || spacing !in PaperSpacing.STEPS) return false
    val updated = previous.document.pages.map { page ->
      if (page.pdf != null) page
      else {
        val next = page.copy(paper = paper)
          .withPaperSpacing(spacing)
          .withPaperTint(tint)
          .withPaperTemplate(template)
        if (next.attributes.size > NotebookDocument.MAX_PAGE_ATTRIBUTES) return false
        next
      }
    }
    if (updated == previous.document.pages) return false
    replace(previous.document.copy(pages = updated), index = previous.index, sameAssets = true)
    return true
  }

  /**
   * Lotto E · Attiva/disattiva o aggiorna il segnalibro di pagina (`page.bookmark`) in 1 passo Undo.
   * Se [bookmarked] è null, inverte lo stato corrente della pagina [index].
   */
  @Synchronized fun setPageBookmark(
    index: Int = current.value.index,
    bookmarked: Boolean? = null,
    label: String? = null,
  ): Boolean {
    val previous = current.value
    val pages = previous.document.pages
    if (finished || index !in pages.indices) return false
    val page = pages[index]
    val nextFlag = bookmarked ?: !page.isBookmarked
    val updatedPage = page.withPageBookmark(nextFlag, label)
    if (updatedPage == page || updatedPage.attributes.size > NotebookDocument.MAX_PAGE_ATTRIBUTES) return false
    val updated = pages.toMutableList().apply { this[index] = updatedPage }
    replace(previous.document.copy(pages = updated), index = previous.index, sameAssets = true)
    return true
  }

  /**
   * Lotto E · Inserisce o riduce spazio verticale sotto la quota [y] sulla pagina [pageIndex] in 1 solo passo Undo.
   * Sposta tutti i tratti con `minY >= y` e tutte le immagini NON bloccate con `top >= y`.
   * - Rifiutato su pagine PDF per non disallineare le annotazioni dallo sfondo PDF.
   * - Con [deltaY] negativo (riduzione spazio), limita lo spostamento così nessun elemento sale sopra `max(0f, y)`.
   * - Su foglio continuo cresce automaticamente l'altezza della pagina se un elemento spostato si avvicina al fondo.
   */
  @Synchronized fun insertVerticalSpace(pageIndex: Int, y: Float, deltaY: Float): Boolean {
    val previous = current.value
    val pages = previous.document.pages
    if (finished || pageIndex !in pages.indices || !y.isFinite() || !deltaY.isFinite() || kotlin.math.abs(deltaY) < 1f) {
      return false
    }
    val page = pages[pageIndex]
    if (page.pdf != null) return false
    val cutoff = y.coerceAtLeast(0f)

    val movedStrokeIndices = HashSet<Int>()
    var minMovedTop = Float.POSITIVE_INFINITY
    var maxMovedBottom = Float.NEGATIVE_INFINITY

    for ((idx, stroke) in page.strokes.withIndex()) {
      var sMin = Float.POSITIVE_INFINITY
      var sMax = Float.NEGATIVE_INFINITY
      for (i in 0 until stroke.points.size) {
        val py = stroke.points.y(i)
        if (py < sMin) sMin = py
        if (py > sMax) sMax = py
      }
      if (sMin >= cutoff) {
        movedStrokeIndices += idx
        if (sMin < minMovedTop) minMovedTop = sMin
        if (sMax > maxMovedBottom) maxMovedBottom = sMax
      }
    }

    val inlineImageIds = page.text.figures.mapNotNullTo(hashSetOf()) { it.imageId }
    val movedImageIndices = HashSet<Int>()
    for ((idx, img) in page.images.withIndex()) {
      // As it is seen: a photo which has been turned reaches higher and lower than its own sides.
      val middle = img.top + img.height / 2.0
      val top = (middle - img.halfReach()).toFloat()
      if (!img.locked && img.id !in inlineImageIds && top >= cutoff) {
        movedImageIndices += idx
        if (top < minMovedTop) minMovedTop = top
        val bottom = (middle + img.halfReach()).toFloat()
        if (bottom > maxMovedBottom) maxMovedBottom = bottom
      }
    }

    if (movedStrokeIndices.isEmpty() && movedImageIndices.isEmpty()) {
      // Su foglio continuo consenti comunque di aggiungere spazio bianco in fondo quando deltaY > 0.
      if (previous.document.paginated || page.pdf != null || deltaY <= 0f) return false
      val grown = (page.height + deltaY).coerceAtMost(10_000_000f)
      if (grown <= page.height) return false
      val updated = pages.toMutableList().apply { this[pageIndex] = page.copy(height = grown) }
      replace(previous.document.copy(pages = updated), index = pageIndex, sameAssets = true)
      return true
    }

    val maxHeightLimit = if (previous.document.paginated || page.pdf != null) page.height else 10_000_000f
    val effectiveDelta = if (deltaY < 0f) {
      val minAllowedShift = (cutoff - minMovedTop).coerceAtMost(0f)
      deltaY.coerceAtLeast(minAllowedShift)
    } else {
      val maxAllowedShift = (maxHeightLimit - maxMovedBottom).coerceAtLeast(0f)
      deltaY.coerceAtMost(maxAllowedShift)
    }
    if (!effectiveDelta.isFinite() || kotlin.math.abs(effectiveDelta) < 1f) return false

    val nextStrokes = page.strokes.mapIndexed { idx, stroke ->
      if (idx in movedStrokeIndices) stroke.copy(points = stroke.points.translated(0f, effectiveDelta)) else stroke
    }
    val nextImages = page.images.mapIndexed { idx, img ->
      if (idx in movedImageIndices) img.copy(top = img.top + effectiveDelta) else img
    }
    val nextHeight = if (!previous.document.paginated && page.pdf == null) {
      maxOf(page.height, (maxMovedBottom + effectiveDelta + 320f).coerceAtMost(maxHeightLimit))
    } else page.height

    val updatedPage = page.copy(height = nextHeight, strokes = nextStrokes, images = nextImages)
    if (updatedPage == page) return false
    val updated = pages.toMutableList().apply { this[pageIndex] = updatedPage }
    replace(previous.document.copy(pages = updated), index = pageIndex, sameAssets = true)
    return true
  }

  /** N2a · Sposta [ids] nel loro ordine perché la prima finisca in [target] nell'elenco risultante: un trascinamento
   * dalla griglia o «Sposta in posizione». Un solo passo di Annulla; resta mostrata la stessa pagina.
   */
  @Synchronized fun movePages(ids: Set<String>, target: Int): Boolean {
    val old = current.value
    if (finished || !old.document.paginated) return false
    val pages = old.document.pages.movingPages(ids, target) ?: return false
    val shown = old.page.id
    replace(old.document.copy(pages = pages), index = pages.indexOfFirst { it.id == shown })
    return true
  }

  /**
   * D79 · A change to words which are on more than one page, in one step: [change] sees them as one text, with them selected. What is
   * written is on the page where they began. Null when nothing could be done, otherwise the same words, or what has taken their place.
   */
  @Synchronized fun changeStretch(stretch: TextStretch, change: PageTextEditor.() -> Unit): TextStretch? {
    val old = current.value
    val document = old.document
    if (finished) return null
    val text = document.textOf(stretch) ?: return null
    val editor = PageTextEditor(text.whole)
    editor.select(text.start, text.end)
    editor.change()
    val now = editor.page
    if (now == text.whole) return stretch
    val first = text.parts.first().index
    val renewed = document.pages.toMutableList()
    val placement = PhotoPlacement(layout)
    for ((n, words) in text.cutAgain(now).withIndex()) {
      val page = renewed[first + n]
      if (words != page.text) renewed[first + n] = placement.position(page.copy(text = words), document.paginated, page).onItsPaper(page, document.paginated)
    }
    val last = text.parts.last().index
    // Only another look: a line which began on the page before is all like that.
    val styled = if (now.value == text.whole.value && renewed[first].text.paragraphs != document.pages[first].text.paragraphs) renewed.withParagraphAsIn(first) else renewed
    val pages = styled.withLineBegun(last, document.pages[last].text).withNumbersBelow(last, text.whole, now, first)
    val updated = document.copy(pages = pages)
    if (!updated.canBeKept()) return null
    lastGroup = null
    val time = System.nanoTime() / 1_000_000
    replace(updated, now = time, index = if (now.value == text.whole.value) old.index else first, sameAssets = true)
    // The words are gone and nothing is there yet: the letters which take their place are the same step.
    lastGroup = pages[first].id.takeIf { now.value.length == text.whole.value.length - (text.end - text.start) }
    return stretch.copy(end = stretch.end + now.value.length - text.whole.value.length)
  }

  /**
   * Words which were cut from the page [pageId] and cannot be pasted any more go back into the note. Not if they are in it more
   * times than when they were cut, which is [held]: they have been pasted, or the cut has been undone.
   */
  @Synchronized fun putBack(pageId: String, cut: CutWords, held: Held): Boolean {
    val old = current.value
    if (finished || old.document.held(cut).let { it.words > held.words || it.around > held.around }) return false
    val page = old.document.pages[old.document.pageFor(cut, pageId, old.index)]
    val whole = page.withWordsBack(cut, old.document.voiceLengths()) ?: return false
    endTypingGroup()
    val written = editFrom(page, whole)
    endTypingGroup()
    return written != null
  }

  /** N2a · Elimina più pagine insieme, mai tutte. Si resta sulla pagina che prende il posto di quella mostrata. */
  @Synchronized fun removePages(ids: Set<String>): Boolean {
    val old = current.value
    val pages = old.document.pages
    if (finished || !old.document.paginated) return false
    val kept = pages.filterNot { it.id in ids }
    if (kept.isEmpty() || kept.size == pages.size) return false
    val shown = kept.indexOfFirst { it.id == old.page.id }
    val index = if (shown >= 0) shown else pages.take(old.index).count { it.id !in ids }.coerceAtMost(kept.lastIndex)
    replace(old.document.copy(pages = kept), index = index)
    return true
  }

  /** N2a · Duplica più pagine, ognuna subito dopo l'originale. Calcolato fuori dal thread della UI. */
  suspend fun duplicatePagesAsync(ids: List<String>): Boolean = prepareTransfer { it.prepareDuplicates(ids) }

  /** Synchronous entry point. Use [duplicatePageAsync] from the editor. */
  @Synchronized fun duplicatePage(expected: NotePage): Boolean =
    !finished && commitTransfer(current.value.prepareDuplicate(expected))

  /** Synchronous entry point. Use [transferSelectionAsync] from the editor. */
  @Synchronized fun transferSelection(expected: NotePage, ids: Set<String>, targetId: String, copy: Boolean): Boolean =
    !finished && commitTransfer(current.value.prepareSelection(expected, ids, targetId, copy))

  /** Computes off the UI thread. A concurrent edit or a change of active page invalidates the result. */
  suspend fun duplicatePageAsync(expected: NotePage): Boolean =
    prepareTransfer { it.prepareDuplicate(expected) }

  /** Pass a stable selection. A save acknowledgment alone does not invalidate the operation. */
  suspend fun transferSelectionAsync(expected: NotePage, ids: Set<String>, targetId: String, copy: Boolean): Boolean =
    prepareTransfer { it.prepareSelection(expected, ids, targetId, copy) }

  private suspend fun prepareTransfer(prepare: (EditingState) -> PageTransfer?): Boolean {
    val (before, number) = synchronized(this) {
      if (finished) return false
      current.value to changes
    }
    val transfer = withContext(Dispatchers.Default) { prepare(before) } ?: return false
    return synchronized(this) {
      !finished && number == changes && current.value.pageVersion == before.pageVersion &&
        current.value.page === before.page && commitTransfer(transfer)
    }
  }

  private fun commitTransfer(transfer: PageTransfer?): Boolean {
    if (transfer == null) return false
    replace(transfer.document, index = transfer.index, sameAssets = true)
    return true
  }

  @Synchronized fun movePage(targetIndex: Int) {
    val old = current.value
    if (!old.document.paginated || old.index == targetIndex || targetIndex !in old.document.pages.indices) return
    val pages = old.document.pages.toMutableList()
    pages.add(targetIndex, pages.removeAt(old.index))
    replace(old.document.copy(pages = pages), index = targetIndex)
  }

  @Synchronized fun removePage() {
    val old = current.value
    if (!old.document.paginated || old.document.pages.size == 1) return
    val pages = old.document.pages.toMutableList().apply { removeAt(old.index) }
    replace(old.document.copy(pages = pages), index = old.index.coerceAtMost(pages.lastIndex))
  }

  @Synchronized fun continueText(offset: Int) {
    val previous = current.value
    val original = previous.page
    val body = original.text
    val length = body.value.length
    if (!previous.document.paginated || offset !in 0..length || body.value.getOrNull(offset)?.isLowSurrogate() == true ||
      previous.document.pages.size == NotebookDocument.MAX_PAGES) return
    // The bar of a quote is drawn, and printed, also on its empty line.
    if (offset == length) body.paragraphsForLayout().lastOrNull()?.takeIf {
      it.start == length && length != 0 && (it.marker.isNotEmpty() || it.span.style.quote)
    } ?: return
    val cut = body.cutAt(offset)
    val pages = previous.document.pages.toMutableList()
    val moved = cut.tail.figures.mapNotNullTo(hashSetOf()) { it.imageId }
    val (following, fixed) = original.images.partition { it.id in moved }
    pages[previous.index] = position(original.copy(text = cut.head, images = fixed), true, original)
    // NUCLEO §5.2 · Il testo che prosegue oltre il fondo conserva formato e orientamento della pagina corrente;
    // solo se neppure la prima riga/figura entra (`offset == 0`) si adotta l'altezza verticale di serie.
    val nextHeight = if (offset == 0) maxOf(original.height, pageSize(PageFormat.A4, PageOrientation.PORTRAIT, shortSide = original.width).height)
    else original.height
    val next = NotePage(width = original.width, height = nextHeight,
      paper = original.paper, text = cut.tail, images = following).sameRuling(original)
    if (offset == 0 && next.height <= original.height) return // Would only insert an empty page.
    val joined = if (offset == 0) next else next.withTextJoint(TextJoint(original.id, own = true)) ?: next
    pages.add(previous.index + 1, position(joined, true, original))
    val divided = previous.document.copy(pages = pages)
    if (divided.canBeKept()) replace(divided, index = previous.index + 1)
  }

  /**
   * D78 · What was written on [pageId] and has no more room goes on by itself on the next page, and what has room again
   * comes back. So do the other pages which the last change has touched. It is part of that change: one Undo takes away
   * both. Without [pageId] it is the whole text of the page which is shown, and a step of its own. The answer says where
   * the caret is now. Null when nothing had to move.
   */
  @Synchronized fun flowText(pageId: String?, caret: TextCaret?, end: (NotePage, caret: Int?) -> Int?): FlowedText? =
    flowText(pageId?.let(::setOf), caret, end)

  @Synchronized fun flowText(written: Set<String>?, caret: TextCaret?, end: (NotePage, caret: Int?) -> Int?): FlowedText? {
    val request = flowRequest(written, caret) ?: return null
    return accept(request, request.answer(end))
  }

  /**
   * As [flowText], for a long text: laid out aside, and put in only if nobody has changed the note in the meantime and
   * [still], asked in the same moment, says that who writes is where they were.
   */
  suspend fun flowTextAsync(
    written: Set<String>?, caret: TextCaret?, still: () -> Boolean, end: (NotePage, caret: Int?) -> Int?,
  ): FlowAside {
    val request = flowRequest(written, caret) ?: return FlowAside(null, true)
    val answer = withContext(Dispatchers.Default) {
      val task = currentCoroutineContext()
      request.answer { page, at -> task.ensureActive(); end(page, at) }
    }
    return synchronized(this) {
      if (changes != request.number || !still()) FlowAside(null, false) else FlowAside(accept(request, answer), true)
    }
  }

  /** [moved] is what has changed place, if something had to. Not [settled]: somebody has gone on in the meantime, and it has to be asked again. */
  class FlowAside(val moved: FlowedText?, val settled: Boolean)

  private inner class FlowRequest(
    val document: NotebookDocument, val changed: List<String?>, val caret: TextCaret?, val amend: Boolean, val number: Long,
  ) {
    fun answer(end: (NotePage, caret: Int?) -> Int?): FlowedText? {
      var pages = document.pages
      var caret = caret
      for (id in changed) {
        val at = if (id == null) pages.indexOfFirst { it.id == caret?.page } else pages.indexOfFirst { it.id == id }
        if (at < 0) continue
        // What is at the top of a page can have room on the one before. Looking at all of them, from the first one of the text.
        var from = at
        while (from > 0 && pages[from].flowsFrom(pages[from - 1])) {
          from--
          if (id != null) break
        }
        try {
          val flowed = pages.flowText(from, id, caret, { here, next -> next.takesText(here, document.info.conversion != null) }, NotePage::nextForText, end)
          pages = flowed?.pages ?: pages
          caret = flowed?.caret ?: caret
        } catch (_: IllegalArgumentException) {
          // More than a page or a note can hold: it stays where it is.
        }
      }
      if (pages === document.pages) return if (caret != this.caret) FlowedText(pages, caret) else null
      val before = document.pages.associateBy { it.id }
      val placed = pages.map { page ->
        if (page === before[page.id]) return@map page
        val photo = page.text.figures.firstNotNullOfOrNull { it.imageId } ?: return@map page
        // Where the photo was: it can have been put a little to the side of its line. The other thread has its own rule for it.
        PhotoPlacement(layout).position(page, true, document.pages.firstOrNull { old -> old.images.any { it.id == photo } } ?: page)
      }
      return FlowedText(placed, caret).takeIf { document.copy(pages = placed).canBeKept() }
    }
  }

  @Synchronized private fun flowRequest(written: Set<String>?, caret: TextCaret?): FlowRequest? {
    val old = current.value
    val pages = old.document.pages
    if (finished || !old.document.paginated) return null
    if (written == null) return FlowRequest(old.document, listOf(null), caret ?: TextCaret(old.page.id, 0, 0), amend = false, changes)
    val last = undo.lastOrNull()?.document?.pages
    // The pages of the last change, by their words and by the room they have.
    val touched = linkedSetOf<String>()
    if (last != null && last !== pages) {
      val was = if (last.size == pages.size && last.indices.all { last[it].id == pages[it].id }) null else last.associateBy { it.id }
      for ((i, page) in pages.withIndex()) {
        val before = if (was == null) last[i] else was[page.id]
        if (before === page) continue
        if (before == null) {
          // Born with its words, from another app or from the clipboard.
          if (page.text.value.isNotEmpty()) touched += page.id
        } else if (before.text != page.text || before.width != page.width || before.height != page.height) {
          touched += page.id
        }
      }
    }
    if (touched.isEmpty() && pages.none { it.id in written }) return null
    return FlowRequest(old.document, (written + touched).toList(), caret, amend = written.any { it in touched }, changes)
  }

  private fun accept(request: FlowRequest, answer: FlowedText?): FlowedText? {
    if (answer == null || finished) return null
    val shown = answer.caret?.page ?: current.value.page.id
    val index = answer.pages.indexOfFirst { it.id == shown }.let { if (it < 0) minOf(current.value.index, answer.pages.lastIndex) else it }
    // Who writes has only gone to the next line: nothing has changed.
    if (answer.pages === request.document.pages) showPage(index)
    else replace(current.value.document.copy(pages = answer.pages), index = index, sameAssets = true, amend = request.amend)
    return answer
  }

  /**
   * Backspace at the beginning of a page whose text is the rest of the page before, or Delete at the end of that one ([forward]).
   * The return between the two goes away, or the letter which is on the other side. [written] is where the caret has gone since. Null when there is nothing to take away.
   */
  @Synchronized fun eraseBetweenPages(
    pageId: String, forward: Boolean, written: TextCaret? = null, end: (NotePage, caret: Int?) -> Int?,
  ): FlowedText? {
    val document = current.value.document
    val pages = document.pages
    val here = pages.indexOfFirst { it.id == pageId }
    val below = if (forward) here + 1 else here
    if (finished || !document.paginated || here < 0 || below !in 1..pages.lastIndex || !pages[below].continuesText(pages[below - 1])) return null
    val at = if (forward) below else below - 1
    val target = pages[at]
    val text = target.text.value
    // A photo or a table does not go away with one key.
    if (text.isEmpty() || target.text.blockAt(if (forward) 0 else text.lastIndex)) return null
    val letters = java.text.BreakIterator.getCharacterInstance(java.util.Locale.ROOT).apply { setText(text) }
    val editor = PageTextEditor(target.text)
    if (forward) editor.replace(0, letters.following(0), "") else editor.replace(letters.preceding(text.length), text.length, "")
    val changed = pages.toMutableList().apply { this[at] = target.copy(text = editor.page) }
    val length = changed[below - 1].text.value.length
    // With other letters written in the meantime, the caret is after them.
    val caret = written ?: if (forward) TextCaret(pageId, length, length) else TextCaret(pageId, 0, 0)
    lastGroup = null
    replace(document.copy(pages = changed), index = here, sameAssets = true)
    lastGroup = null
    return flowText(target.id, caret, end) ?: FlowedText(changed, caret)
  }

  @Synchronized fun undo() = restore(undo, redo)
  @Synchronized fun redo() = restore(redo, undo)

  private fun restore(from: ArrayDeque<Snapshot>, to: ArrayDeque<Snapshot>) {
    if (finished) return
    val previous = from.removeLastOrNull() ?: return
    val now = current.value
    to.addLast(Snapshot(now.document, now.index, previous.changedVoice, previous.inverseInkBytes, previous.inkBytes))
    lastGroup = null
    val latest = current.value.document
    val historical = previous.document
    val formerDraft = historical.draft?.partId
    val restored = if (formerDraft != null && formerDraft != latest.draft?.partId) {
      val completed = latest.recordings.firstNotNullOfOrNull { it.parts.find { part -> part.id == formerDraft } }
      historical.attachCapture(completed)
    } else historical
    val id = previous.changedVoice
    val voices = if (id == null) latest.recordings else if (
      latest.draft?.recordingId == id && restored.recordings.none { it.id == id }
    ) {
      // B2 · Do not remove the recording while a new part is being captured.
      latest.recordings
    } else {
      val liveRec = latest.recordings.firstOrNull { it.id == id }
      val updated = latest.recordings.filterNot { it.id == id }.toMutableList()
      val index = restored.recordings.indexOfFirst { it.id == id }
      if (index >= 0) {
        val candidate = restored.recordings[index]
        val preserved = if (liveRec != null) {
          // B2 · Conserva eventuali parti audio aggiunte dopo lo snapshot così Undo non cancella mai audio registrato.
          val candidatePartIds = candidate.parts.mapTo(hashSetOf()) { it.id }
          val appendedParts = liveRec.parts.filter { it.id !in candidatePartIds }
          if (appendedParts.isEmpty()) candidate else {
            val appendedPartIds = appendedParts.mapTo(hashSetOf()) { it.id }
            val appendedMarks = liveRec.bookmarks.filter { it.audio.partId in appendedPartIds }
            candidate.copy(
              parts = candidate.parts + appendedParts,
              bookmarks = (candidate.bookmarks + appendedMarks).distinctBy { it.id },
            )
          }
        } else candidate
        updated.add(minOf(index, updated.size), preserved)
      }
      updated
    }
    apply(previous.copy(document = restored.copy(
      info = restored.info.copy(locked = latest.info.locked),
      recordings = voices,
      draft = latest.draft,
    )))
  }

  private fun replace(
    next: NotebookDocument,
    group: String? = null,
    now: Long = System.nanoTime() / 1_000_000,
    index: Int = current.value.index,
    voice: String? = null,
    sameAssets: Boolean = false,
    append: NotePage? = null,
    /** The rest of the change which is the last step already. */
    amend: Boolean = false,
  ) {
    if (finished) return
    redo.clear()
    if (!amend || undo.isEmpty()) {
      if (group == null || group != lastGroup || now - editTime !in 0L..600L) {
        rememberStep(next, voice)
      }
      lastGroup = group
      editTime = now
    }
    apply(Snapshot(next, index), sameAssets, append, step = true)
  }

  /** [aboutVoice]: the recording begins, gets a mark or ends. No stroke comes, goes or moves. */
  private fun apply(
    snapshot: Snapshot, sameAssets: Boolean = false, append: NotePage? = null, aboutVoice: Boolean = false, step: Boolean = false,
  ) {
    val old = current.value
    val info = snapshot.document.info.copy(updatedAt = System.currentTimeMillis())
    // Local availability is not part of undo. A paste can supply a blob the replica was waiting for.
    // Keep it pending in every save attempt until the writer confirms the actual bytes.
    val missing = old.document.missingMedia
    val document = snapshot.document.copy(info = info, revision = old.document.revision,
      missingMedia = if (missing.isEmpty() || pendingFiles.isEmpty()) missing else missing - pendingFiles.keys)
    // Moving or reusing existing objects never changes the set of media retained for history.
    val originals = if (sameAssets) document.originals else {
      val used = document.assets().mapTo(hashSetOf()) { it.sha256 }
      document.originals + retained.values.filterNot { it.sha256 in used }
    }
    changes++
    if (observeSave != null) {
      lastPendingNs = nanoTime()
      if (firstPendingNs == null) firstPendingNs = lastPendingNs
    }
    val status = if (old.save == SaveState.CONFLICT) SaveState.CONFLICT else SaveState.SAVING
    if (status == SaveState.SAVING) inkRecorder?.accepted(writer, changes, document, append, lastPendingNs, aboutVoice)
    val moved = old.index != snapshot.index || old.document.pages !== document.pages
    current.value = EditingState(document.copy(originals = originals), snapshot.index,
      status, undo.isNotEmpty(), redo.isNotEmpty(), if (moved) old.pageVersion + 1 else old.pageVersion,
      if (step) old.steps + 1 else old.steps)
    if (status == SaveState.SAVING) schedule()
  }

  @Synchronized fun retry() {
    if (current.value.save == SaveState.FAILED) {
      current.value = current.value.copy(save = SaveState.SAVING)
      schedule()
    }
  }

  suspend fun flush(): Boolean = state.first { it.save != SaveState.SAVING }.save == SaveState.SAVED

  @Synchronized fun localChanges(): LocalChanges? {
    val latest = current.value
    if (finished || writing || latest.save != SaveState.CONFLICT || latest.document.draft != null) return null
    val parts = latest.document.recordings.flatMapTo(hashSetOf()) { recording -> recording.parts.map { it.id } }
    return LocalChanges(latest.document, pendingFiles.toMap(), pendingCleanup.keys.filterTo(hashSetOf()) { it in parts })
  }

  /** [leave]: the voices which are not in the copy either. Their files stay where they are. */
  @Synchronized fun finishAfterCopy(copied: LocalChanges, leave: Set<String> = emptySet()): Boolean {
    if (finished || writing || current.value.save != SaveState.CONFLICT || current.value.document !== copied.document) {
      return false
    }
    finished = true
    inkCopied = true
    if (inkRecorder != null) writer.launch { inkRecorder.release(retire = true); writer.cancel() }
    else writer.cancel()
    for ((part, clean) in pendingCleanup) if (part !in leave) runCatching { clean() }
    pendingCleanup.clear()
    return true
  }

  @Synchronized fun finishIfSaved(revision: Long, leaveDraft: Boolean = false): Boolean {
    val latest = current.value
    if (latest.document.revision != revision || latest.save != SaveState.SAVED || writing ||
      latest.document.draft != null && !leaveDraft) return false
    finished = true
    writer.cancel()
    return true
  }

  /** The strokes are in a copy already: whoever lets go of the journal first must not leave them to be offered again. */
  @Volatile private var inkCopied = false

  /** Called by the owner after detaching the editor. It can outlive the UI during the last write. */
  suspend fun releaseInk() {
    val ink = inkRecorder ?: return
    withContext(Dispatchers.IO) {
      flush()
      ink.release(retire = inkCopied)
    }
  }

  private fun write(attempt: Attempt): NotebookDocument {
    val observer = observeSave ?: return save(attempt.document, attempt.files) {}
    val started = nanoTime()
    var saved: Long? = null
    try {
      val prepared: (Long) -> Unit = { attempt.preparedNs = it }
      val result = inkRecorder?.save(attempt.number, attempt.document, attempt.files, prepared)
        ?: save(attempt.document, attempt.files, prepared)
      saved = nanoTime()
      return result
    } finally {
      // La diagnostica gira sullo scrittore, fuori dal monitor della sessione. Non può far fallire il salvataggio.
      runCatching {
        observer(SaveTiming(attempt.number, attempt.firstCommandNs, attempt.lastCommandNs, started, attempt.preparedNs, saved))
      }
    }
  }

  /** Chiamata sotto il monitor. Nessuna riprova può ripubblicare uno sblocco smentito o non verificabile. */
  private fun failWrite(attempt: Attempt, error: Exception, protection: Boolean? = null) {
    if (error is UnconfirmedPublication) unconfirmed = attempt
    if (error is StaleRevision || (protection != null && unconfirmed?.document?.info?.locked != protection)) {
      unconfirmed = null
    }
    if (unconfirmed == null && observeSave != null) firstPendingNs = attempt.firstCommandNs
    val latest = current.value
    writing = false
    current.value = latest.copy(
      document = if (protection != null) latest.document.withProtection(protection) else latest.document,
      save = if (error is StaleRevision) SaveState.CONFLICT else SaveState.FAILED,
    )
  }

  /**
   * Se anche la rilettura è fallita, la vecchia richiesta di sblocco non può più essere eseguita.
   * Alla riprova riconosciamo il file già installato solo se coincide integralmente, compresa la
   * revisione. Ogni altro cambiamento resta soggetto al controllo di concorrenza dello store.
   */
  private fun reconcileBeforeWrite(attempt: Attempt): Attempt {
    val check = unverified ?: return attempt
    val matches = check.matches(check.candidate)
    val revision = check.candidate.revision
    if (matches) inkRecorder?.reconcile(revision)
    unverified = null
    if (!matches) return attempt
    synchronized(this) {
      val latest = current.value
      current.value = latest.copy(document = latest.document.copy(revision = revision))
    }
    return attempt.copy(document = attempt.document.copy(revision = revision))
  }

  private fun schedule() {
    if (writing) return
    writing = true
    writer.launch {
      while (true) {
        var attempt = synchronized(this@NotebookSession) {
          // Un tentativo incerto va riconciliato da solo. I comandi arrivati dopo restano nella finestra seguente.
          val doc = current.value.document
          unconfirmed ?: Attempt(changes, pendingLock?.let { doc.withProtection(it.target) } ?: doc,
            pendingFiles.toMap(), pendingCleanup.toMap(),
            firstPendingNs ?: lastPendingNs, lastPendingNs).also { firstPendingNs = null }
        }
        val (number, _, files, committed) = attempt
        try {
          attempt = reconcileBeforeWrite(attempt)
          val stored = write(attempt)
          for (cleanup in committed.values) runCatching { cleanup() }
          val (completed, caughtUp) = synchronized(this@NotebookSession) {
            unconfirmed = null
            committed.forEach { (id, cleanup) -> pendingCleanup.remove(id, cleanup) }
            files.forEach { (digest, source) -> pendingFiles.remove(digest, source) }
            confirmed += files.keys
            val latest = current.value
            val completed = pendingLock?.takeIf { it.sequence <= number }
            if (completed != null) pendingLock = null
            val caughtUp = number == changes
            if (caughtUp) writing = false
            val doc = if (completed != null) latest.document.withProtection(stored.info.locked) else latest.document
            current.value = latest.copy(
              document = doc.copy(revision = stored.revision),
              save = if (caughtUp) SaveState.SAVED else SaveState.SAVING,
            )
            completed to caughtUp
          }
          completed?.result?.complete(LockPublication(stored.info.locked, true))
          if (caughtUp) return@launch
        } catch (error: Exception) {
          if (error is SupersededInkSnapshot && synchronized(this@NotebookSession) {
              // No intent was published. Include the already durable tail in a fresh snapshot.
              (number < changes && unconfirmed == null).also { newer ->
                if (newer) firstPendingNs = attempt.firstCommandNs
              }
            }) continue
          val command = synchronized(this@NotebookSession) {
            pendingLock ?: run {
              failWrite(attempt, error)
              return@launch
            }
          }
          // Lettura fuori dal monitor. Le modifiche ricevute intanto restano in memoria.
          val published = try { command.readPublished() } catch (_: Exception) { null }
          synchronized(this@NotebookSession) {
            pendingLock = null
            if (published == null && error is UnconfirmedPublication && !attempt.document.info.locked) {
              unverified = Unverified(attempt.document.copy(revision = attempt.document.revision + 1), command.matches)
            }
            failWrite(attempt, error, protection = published != false)
          }
          command.result.complete(LockPublication(published, false))
          return@launch
        }
      }
    }
  }

  private companion object {
    val defaultHistoryBudget get() = minOf(256L shl 20, Runtime.getRuntime().maxMemory() / 5)
    const val MAX_HISTORY = 64
  }
}

/** N1 · L'esito di [NotebookSession.paste]. */
enum class PasteResult { PASTED, NO_PAGE, MISSING_FILES, LIMIT, INVALID }

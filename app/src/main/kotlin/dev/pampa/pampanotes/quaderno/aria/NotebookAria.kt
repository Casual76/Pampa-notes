package dev.pampa.pampanotes.quaderno.aria

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import dev.pampa.pampanotes.core.quaderno.aria.*
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.search.NotebookSearchIndex
import dev.pampa.pampanotes.core.quaderno.storage.IncompleteSearch
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.StaleRevision
import dev.pampa.pampanotes.quaderno.output.AriaGraphic
import java.text.BreakIterator
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class AriaFocus(
  val pageId: String,
  val selection: TextRange?,
  val area: SheetArea?,
  val visibleText: TextRange?,
  val sourceText: String? = null,
  val objects: Set<String> = emptySet(),
)

/**
 * Q10 (`LEZIONE.md` §2, T15/T22) · Revisione on-demand offline dei contenuti idonei:
 * - Ricerca cablata sull'indice veloce `NotebookSearchIndex` (`writtenOnly = true`, D54-safe) con ripiego a `store.searchWritten`.
 * - Conversazione multi-turno con deduplica zone `(noteId, revision, pageId, area, objects)` e invalidazione esplicita al cambio revisione.
 * - Trascrizione solo on-demand (`requestTranscript`) con 0 chiamate automatiche nei turni ordinari.
 * - Grammar Diff controllato con accettazione singola/totale in 1 passo Undo e guardia di revisione.
 */
internal class NotebookAria(
  private val scope: CoroutineScope,
  private val store: NotebookStore,
  private val searchIndex: NotebookSearchIndex? = null,
  private val graphic: AriaGraphic? = null,
  private val access: suspend () -> (NoteInfo) -> Boolean,
) {
  constructor(
    scope: CoroutineScope,
    store: NotebookStore,
    access: suspend () -> (NoteInfo) -> Boolean,
  ) : this(scope, store, null, null, access)

  constructor(
    scope: CoroutineScope,
    store: NotebookStore,
    searchIndex: NotebookSearchIndex?,
    access: suspend () -> (NoteInfo) -> Boolean,
  ) : this(scope, store, searchIndex, null, access)

  private val ui = MutableStateFlow<AriaReview?>(null)
  val state = ui.asStateFlow()
  internal val conversation = AriaConversationState()
  private val thumbnailCache = object : LinkedHashMap<LightRegion, Bitmap>(MAX_THUMBNAIL_CACHE + 1, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<LightRegion, Bitmap>?): Boolean =
      size > MAX_THUMBNAIL_CACHE
  }
  private var operation: Job? = null
  private var sequence = 0L
  private var ids = emptyList<String>()
  private var focus: AriaFocus? = null
  private var session: NotebookSession? = null
  private var versions: Map<String, Long>? = null
  private val excluded = mutableSetOf<LightRegion>()
  private var lastChatContext: ChatContext? = null
  private var lastTypedContext: TypedContext? = null
  private var lastConfirmedRevisions: Map<String, Long> = emptyMap()

  fun show(noteIds: List<String>, at: AriaFocus? = null, active: NotebookSession? = null) {
    dismiss()
    ids = noteIds.distinct()
    focus = at
    session = active
    ui.value = AriaReview(notes = ids.size)
    select(if (ids.isEmpty()) AriaAction.SEARCH else AriaAction.CHAT)
  }

  fun dismiss() {
    sequence++
    operation?.cancel()
    operation = null
    ids = emptyList()
    focus = null
    versions = null
    session = null
    excluded.clear()
    synchronized(thumbnailCache) { thumbnailCache.clear() }
    lastChatContext = null
    lastTypedContext = null
    lastConfirmedRevisions = emptyMap()
    conversation.reset()
    ui.value = null
  }

  /**
   * Lotto F (Q10) · Rende e ridimensiona in cache LRU la miniatura di una regione visiva selezionata da `AriaGraphic`.
   * D54 fail-closed: riverifica autorizzazione e stato blocco prima e dopo il render; svuotato sempre in [dismiss].
   */
  suspend fun loadRegionThumbnail(region: LightRegion): Bitmap? {
    val renderer = graphic ?: return null
    val activeUi = ui.value ?: return null
    if (region.note.id !in ids || activeUi.action != AriaAction.CHAT) return null
    val ticket = sequence
    val allowed = access()
    // M5 · Riverifica D54/cestino/autorizzazione anche in caso di cache hit (evict se revocata).
    val cached = synchronized(thumbnailCache) { thumbnailCache[region] }
    if (cached != null) {
      val stillAuthorized = withContext(Dispatchers.IO) {
        val info = runCatching { store.inspect(region.note.id).info }.getOrNull()
        info != null && !info.locked && info.trashedAt == null && allowed(info)
      }
      if (stillAuthorized && sequence == ticket && ui.value != null && region.note.id in ids) return cached
      synchronized(thumbnailCache) { thumbnailCache.remove(region) }
      return null
    }
    var decoded: Bitmap? = null
    try {
      val bitmap = withContext(Dispatchers.IO) {
        val info = runCatching { store.inspect(region.note.id).info }.getOrNull() ?: return@withContext null
        if (info.locked || info.trashedAt != null || !allowed(info)) return@withContext null
        val png = try {
          renderer.prepare(region) { target ->
            val currentInfo = runCatching { store.inspect(target.note.id).info }.getOrNull() ?: return@prepare false
            !currentInfo.locked && currentInfo.trashedAt == null && allowed(currentInfo)
          }
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          null
        } ?: return@withContext null
        decodeBoundedBitmap(png, THUMBNAIL_MAX_PX)?.also { decoded = it }
      } ?: return null
      val latestAllowed = access()
      val stillSafe = withContext(Dispatchers.IO) {
        val info = runCatching { store.inspect(region.note.id).info }.getOrNull()
        info != null && !info.locked && info.trashedAt == null && latestAllowed(info)
      }
      if (!stillSafe || sequence != ticket || ui.value == null || region.note.id !in ids) {
        decoded = null
        bitmap.recycle()
        return null
      }
      synchronized(thumbnailCache) { thumbnailCache.put(region, bitmap) }
      decoded = null
      return bitmap
    } catch (failure: Throwable) {
      decoded?.recycle()
      throw failure
    }
  }

  fun toggleImage(index: Int) {
    val current = ui.value ?: return
    val image = current.images.getOrNull(index) ?: return
    if (image.included) excluded.add(image.area) else excluded.remove(image.area)
    select(AriaAction.CHAT)
  }

  /** Q10 (T22) · Registra esplicitamente il turno corrente nella conversazione deduplicando le zone già inviate. */
  fun recordCurrentTurn(prompt: String = "") {
    val current = ui.value ?: return
    if (current.busy || current.issue != null || lastConfirmedRevisions.isEmpty()) return
    when (current.action) {
      AriaAction.CHAT -> {
        val chat = lastChatContext ?: return
        conversation.recordChatTurn(lastConfirmedRevisions, chat, excluded.toSet(), prompt)
      }
      AriaAction.SUMMARY -> {
        val typed = lastTypedContext ?: return
        conversation.recordShortcutTurn(lastConfirmedRevisions, typed, ConversationTurnKind.SUMMARY, prompt)
      }
      AriaAction.GRAMMAR -> {
        val typed = lastTypedContext ?: return
        conversation.recordShortcutTurn(lastConfirmedRevisions, typed, ConversationTurnKind.GRAMMAR, prompt)
      }
      AriaAction.SEARCH -> return
    }
    ui.value = current.withConversationMetrics()
  }

  /** Q10 (T22) · Aggiorna le revisioni attese dopo una modifica della nota (invalidando le zone obsolete al turno successivo). */
  fun refreshAfterChange() {
    val current = ui.value ?: return
    versions = null
    conversation.markContextRefreshed()
    val active = session
    if (active != null && focus != null) {
      val s = active.state.value
      focus = focus?.copy(pageId = s.page.id, sourceText = s.page.text.value, selection = null)
    }
    ui.value = current.copy(transcriptExcerpt = "", transcriptRequested = false).withConversationMetrics()
    select(current.action)
  }

  /** Q10 · Richiede esplicitamente la lettura on-demand di una finestra di trascrizione (mai automatica). */
  fun requestTranscript(candidateIndex: Int) {
    val current = ui.value ?: return
    val candidate = current.transcriptCandidates.getOrNull(candidateIndex) ?: return
    val active = session
    var loadedSpoken: TranscriptContext? = null
    update(
      request = current.copy(issue = null),
      accept = {
        loadedSpoken?.let { spoken ->
          conversation.recordTranscriptTurn(spoken, candidate.recordingTitle)
        }
      },
      finalize = { result -> result.withConversationMetrics() },
    ) { started ->
      if (active != null && !active.flush()) throw StaleRevision()
      val allowed = access()
      val spoken = store.transcriptContext(candidate.window, TRANSCRIPT_UTF16_LIMIT, allowed)
      val latest = access()
      val info = store.inspect(candidate.window.note.id).info
      if (info.locked || info.trashedAt != null || !latest(info)) throw SecurityException()
      if (store.revisions(listOf(candidate.window.note.id))[candidate.window.note.id] != candidate.window.note.revision) {
        throw StaleRevision()
      }
      loadedSpoken = spoken
      val text = spoken.excerpts.joinToString("\n") { it.text }.trim()
      started.copy(
        transcriptExcerpt = text,
        transcriptRequested = true,
      )
    }
  }

  /** Q10 · Ignora una singola proposta Grammar Diff senza toccare la nota. */
  fun ignoreGrammarEdit(editId: String) {
    val current = ui.value ?: return
    ui.value = current.copy(dismissedGrammarIds = current.dismissedGrammarIds + editId)
  }

  /** Q10 · Accetta una singola proposta Grammar Diff in 1 passo Undo verificando revisione e testo sorgente. */
  fun acceptGrammarEdit(editId: String): Boolean {
    val current = ui.value ?: return false
    val proposal = current.grammarProposal ?: return false
    val edit = proposal.edits.firstOrNull { it.id == editId && it.id !in current.dismissedGrammarIds } ?: return false
    return applyGrammarSelection(current, proposal, listOf(edit))
  }

  /** Q10 · Accetta tutte le proposte Grammar Diff visibili in 1 solo passo atomico di Undo. */
  fun acceptAllGrammarEdits(): Boolean {
    val current = ui.value ?: return false
    val proposal = current.grammarProposal ?: return false
    val pending = proposal.edits.filterNot { it.id in current.dismissedGrammarIds }
    if (pending.isEmpty()) return false
    return applyGrammarSelection(current, proposal, pending)
  }

  private fun applyGrammarSelection(
    current: AriaReview,
    proposal: GrammarProposal,
    chosen: List<GrammarEdit>,
  ): Boolean {
    if (current.busy) return false
    val active = session ?: return false
    val applied = active.applyGrammarEdits(
      expectedRevision = proposal.note.revision,
      pageId = proposal.pageId,
      expectedText = proposal.sourceText,
      edits = chosen,
    )
    if (!applied) {
      ui.value = current.copy(issue = AriaIssue.CHANGED, grammarProposal = null)
      return false
    }
    // Ricorda il contenuto delle proposte già ignorate così il ricalcolo post-flush non le resuscita.
    val dismissedSignatures = proposal.edits
      .filter { it.id in current.dismissedGrammarIds }
      .mapTo(hashSetOf()) { Triple(it.reason, it.original, it.replacement) }
    val updatedState = active.state.value
    val nextPage = updatedState.page
    val nextRevision = updatedState.document.revision
    val savedSelection = focus?.selection?.let { sel ->
      val delta = nextPage.text.value.length - proposal.sourceText.value.length
      val newEnd = (sel.end + delta).coerceIn(sel.start.coerceAtMost(nextPage.text.value.length), nextPage.text.value.length)
      val newStart = sel.start.coerceIn(0, newEnd)
      if (newEnd > newStart) TextRange(newStart, newEnd) else null
    }
    versions = null
    focus = focus?.copy(pageId = nextPage.id, sourceText = nextPage.text.value, selection = savedSelection)
    val immediateRemaining = LocalGrammarChecker.analyze(
      NoteRevision(updatedState.document.info.id, nextRevision),
      nextPage,
      savedSelection,
    )
    val remappedDismissed = immediateRemaining.edits
      .filter { Triple(it.reason, it.original, it.replacement) in dismissedSignatures }
      .mapTo(hashSetOf()) { it.id }
    val appliedTotal = current.grammarAppliedCount + chosen.size
    ui.value = current.copy(
      busy = true,
      issue = null,
      grammarProposal = immediateRemaining,
      dismissedGrammarIds = remappedDismissed,
      grammarAppliedCount = appliedTotal,
      excerpt = safeExcerpt(nextPage.text.value),
      characters = nextPage.text.value.length,
    ).withConversationMetrics()
    // Attende il flush su disco tenendo `busy = true` così un 2° tap rapido non può mai leggere la revisione N prima di N+1.
    val ticket = ++sequence
    operation?.cancel()
    operation = scope.launch {
      val flushed = withContext(Dispatchers.IO) { active.flush() }
      ensureActive()
      if (sequence != ticket) return@launch
      val latestUi = ui.value ?: return@launch
      if (!flushed) {
        ui.value = latestUi.copy(busy = false, issue = AriaIssue.CHANGED, grammarProposal = null)
        return@launch
      }
      // Unisce anche eventuali proposte ignorate durante la breve finestra di flush.
      val latestDismissedSigs = dismissedSignatures + latestUi.grammarProposal?.edits.orEmpty()
        .filter { it.id in latestUi.dismissedGrammarIds }
        .map { Triple(it.reason, it.original, it.replacement) }
      val s = active.state.value
      val rev = s.document.revision
      val noteId = s.document.info.id
      val flushedPage = s.page
      val refreshedProposal = LocalGrammarChecker.analyze(NoteRevision(noteId, rev), flushedPage, savedSelection)
      val refreshedDismissed = refreshedProposal.edits
        .filter { Triple(it.reason, it.original, it.replacement) in latestDismissedSigs }
        .mapTo(hashSetOf()) { it.id }
      versions = mapOf(noteId to rev)
      lastConfirmedRevisions = mapOf(noteId to rev)
      lastTypedContext = TypedContext(
        listOf(TypedExcerpt(NoteRevision(noteId, rev), flushedPage.id, 0, flushedPage.text.value)),
        flushedPage.text.value.length,
        false,
      )
      focus = focus?.copy(pageId = flushedPage.id, sourceText = flushedPage.text.value, selection = savedSelection)
      ui.value = latestUi.copy(
        busy = false,
        grammarProposal = refreshedProposal,
        dismissedGrammarIds = refreshedDismissed,
        excerpt = safeExcerpt(flushedPage.text.value),
        characters = flushedPage.text.value.length,
      ).withConversationMetrics()
    }
    return true
  }

  fun search(query: String) {
    if (ui.value == null) return
    val text = query.take(512).trimEnd { it.isHighSurrogate() }
    update(AriaReview(notes = ids.size, query = text).withConversationMetrics()) { request ->
      if (text.isBlank()) return@update request
      delay(150)
      val allowed = access()
      val job = currentCoroutineContext()
      var incomplete = false
      val found = try {
        val idx = searchIndex
        if (idx != null) {
          idx.searchSyncedIds(store, text, allowed, writtenOnly = true, checkCancelled = job::ensureActive)
        } else {
          store.searchWritten(text, allowed, job::ensureActive)
        }
      } catch (error: IncompleteSearch) {
        incomplete = true
        error.matches
      }
      val latest = access()
      val catalog = store.catalog()
      if (catalog.unreadable > 0) incomplete = true
      val results = catalog.notes.asSequence()
        .filter { it.id in found && it.id !in catalog.recordingDrafts && it.trashedAt == null && !it.locked && latest(it) }
        .map { AriaSearchResult(it.id, it.title) }.toList()
      request.copy(results = results, issue = if (incomplete) AriaIssue.INCOMPLETE_SEARCH else null)
        .withConversationMetrics()
    }
  }

  fun select(action: AriaAction) {
    val current = ui.value ?: return
    if (action == AriaAction.SEARCH || ids.isEmpty()) return search(current.query)
    val target = ids
    val area = focus
    val active = session
    val prior = versions
    val omitted = excluded.toSet()
    val selectedObjects = !area?.objects.isNullOrEmpty()
    val request = AriaReview(
      action = action,
      notes = target.size,
      selectedText = area?.selection != null,
      selectedObjects = selectedObjects,
      visibleArea = !selectedObjects && action == AriaAction.CHAT && area?.area != null && area.selection == null,
      query = current.query,
      transcriptExcerpt = current.transcriptExcerpt,
      transcriptRequested = current.transcriptRequested,
    ).withConversationMetrics()
    var confirmed = prior
    var computedChat: ChatContext? = null
    var computedTyped: TypedContext? = null
    update(request, accept = {
      versions = confirmed
      lastConfirmedRevisions = confirmed.orEmpty()
      lastChatContext = computedChat
      lastTypedContext = computedTyped
    }) { started ->
      if (target.size > 1000) return@update started.copy(issue = AriaIssue.LIMIT)
      if (selectedObjects && action != AriaAction.CHAT) return@update started.copy(issue = AriaIssue.EMPTY)
      if (active != null && !active.flush()) throw StaleRevision()
      val allowed = access()
      val catalog = store.catalog()
      val byId = catalog.notes.associateBy { it.id }
      val chosen = target.map { id -> byId[id]?.takeIf { it.trashedAt == null && !it.locked && allowed(it) } ?: throw SecurityException() }
      if (chosen.any { it.id in catalog.recordingDrafts }) return@update started.copy(issue = AriaIssue.DRAFT)
      val expected = prior ?: store.revisions(target)
      if (prior != null && store.revisions(target) != prior) throw StaleRevision()
      if (active != null) {
        val state = active.state.value
        if (state.save != SaveState.SAVED || expected[state.document.info.id] != state.document.revision ||
          state.page.id != area?.pageId || area.sourceText != null && area.sourceText != state.page.text.value) {
          throw StaleRevision()
        }
      }
      val selections = target.map { id ->
        val reference = NoteRevision(id, expected.getValue(id))
        when {
          area?.selection != null -> NoteSelection(reference, area.pageId, text = area.selection)
          area != null && action == AriaAction.CHAT ->
            NoteSelection(reference, area.pageId, text = area.visibleText, area = area.area, objects = area.objects)
          else -> NoteSelection(reference)
        }
      }
      val transcriptTitles = LinkedHashMap<String, String>()
      val candidates = if (action == AriaAction.CHAT) {
        buildList {
          for (noteId in target.take(MAX_MULTI_TRANSCRIPT_NOTES)) {
            currentCoroutineContext().ensureActive()
            val ref = NoteRevision(noteId, expected.getValue(noteId))
            val isSingleFocused = target.size == 1
            val found = runCatching {
              store.transcriptCandidates(
                ref,
                if (isSingleFocused) area?.pageId else null,
                if (isSingleFocused) area?.selection else null,
                if (isSingleFocused) area?.objects.orEmpty() else emptySet(),
                allowed,
              )
            }.getOrDefault(emptyList())
            if (found.isNotEmpty()) {
              transcriptTitles[noteId] = byId.getValue(noteId).title
              addAll(found)
            }
          }
        }
      } else emptyList()

      val review = if (action == AriaAction.CHAT && area?.selection == null) {
        val reviewed = store.visualContext(selections, budget, allowed)
        val context = reviewed.chat
        computedChat = context
        computedTyped = context.typed
        val images = context.images.map { region ->
          AriaPageImage(region, byId.getValue(region.note.id).title, reviewed.pageNumbers.getValue(region),
            included = region !in omitted)
        }
        started.copy(
          images = images,
          omittedImages = context.omittedImages,
          unavailableImages = context.unavailableImages,
          transcriptCandidates = candidates,
          transcriptNoteTitles = transcriptTitles,
        ).withText(context.typed)
      } else {
        val excerpts = mutableListOf<TypedExcerpt>()
        var count = 0
        var limited = false
        for (selection in selections) {
          currentCoroutineContext().ensureActive()
          val text = store.writtenContext(selection, budget.maxUtf16 - count, allowed)
          excerpts.addAll(text.excerpts)
          count += text.utf16
          if (text.truncated) {
            limited = true
            break
          }
        }
        val typed = TypedContext(excerpts, count, limited)
        computedTyped = typed
        val grammar = if (action == AriaAction.GRAMMAR && target.size == 1) {
          val noteId = target.single()
          val rev = NoteRevision(noteId, expected.getValue(noteId))
          val targetPage = active?.state?.value?.page ?: store.load(noteId).pages.firstOrNull {
            area?.pageId == null || it.id == area.pageId
          }
          targetPage?.let { LocalGrammarChecker.analyze(rev, it, area?.selection) }
        } else null
        val multiGrammar = if (action == AriaAction.GRAMMAR && target.size > 1) {
          analyzeMultiNoteGrammar(target, expected, byId, allowed)
        } else emptyList()
        val summary = if (action == AriaAction.SUMMARY && area?.selection == null) {
          buildStructuredSummary(target, active, allowed)
        } else null
        started.copy(
          transcriptCandidates = candidates,
          transcriptNoteTitles = transcriptTitles,
          grammarProposal = grammar,
          grammarNotes = multiGrammar,
          structuredSummary = summary,
          dismissedGrammarIds = emptySet(),
        ).withText(typed)
      }
      currentCoroutineContext().ensureActive()
      val latest = access()
      if (!chosen.all(latest)) throw SecurityException()
      if (store.revisions(target) != expected || active != null && active.state.value.save != SaveState.SAVED) {
        throw StaleRevision()
      }
      confirmed = expected
      review.withConversationMetrics()
    }
  }

  private fun AriaReview.withConversationMetrics(): AriaReview = copy(
    turnCount = conversation.totalTurns,
    newZoneCount = conversation.totalNewZones,
    reusedZoneCount = conversation.totalReusedZones,
    transcriptCalls = conversation.totalTranscriptCalls,
    hasStaleTurns = conversation.hasUnrefreshedStale,
    canApplyGrammar = session != null,
  )

  private fun safeExcerpt(body: String): String {
    if (body.length <= 320) return body
    val end = BreakIterator.getCharacterInstance(Locale.ROOT).run {
      setText(body)
      preceding(321).coerceAtLeast(0)
    }
    return body.take(end).trimEnd { it.isHighSurrogate() }
  }

  private suspend fun analyzeMultiNoteGrammar(
    target: List<String>,
    expected: Map<String, Long>,
    byId: Map<String, NoteInfo>,
    allowed: (NoteInfo) -> Boolean,
  ): List<AriaGrammarNote> {
    val result = mutableListOf<AriaGrammarNote>()
    var remainingEdits = MAX_MULTI_GRAMMAR_EDITS
    for (noteId in target.take(MAX_MULTI_GRAMMAR_NOTES)) {
      currentCoroutineContext().ensureActive()
      if (remainingEdits <= 0) break
      val info = byId[noteId] ?: continue
      if (info.locked || info.trashedAt != null || !allowed(info)) throw SecurityException()
      val doc = store.load(noteId)
      if (doc.info.locked || doc.info.trashedAt != null || !allowed(doc.info)) throw SecurityException()
      val rev = NoteRevision(noteId, expected.getValue(noteId))
      for ((index, page) in doc.pages.withIndex()) {
        currentCoroutineContext().ensureActive()
        if (remainingEdits <= 0) break
        if (page.text.value.isBlank()) continue
        val proposal = LocalGrammarChecker.analyze(rev, page, range = null, limit = remainingEdits)
        if (proposal.edits.isNotEmpty()) {
          remainingEdits -= proposal.edits.size
          result += AriaGrammarNote(
            noteId = noteId,
            noteTitle = doc.info.title,
            pageNumber = index + 1,
            proposal = proposal,
          )
        }
      }
    }
    return result
  }

  private suspend fun buildStructuredSummary(
    target: List<String>,
    active: NotebookSession?,
    allowed: (NoteInfo) -> Boolean,
  ): AriaStructuredSummary {
    val docs = ArrayList<NotebookDocument>(minOf(target.size, MAX_SUMMARY_DOCS))
    for (noteId in target.take(MAX_SUMMARY_DOCS)) {
      currentCoroutineContext().ensureActive()
      val doc = if (active != null && active.noteId == noteId) active.state.value.document else store.load(noteId)
      if (doc.info.locked || doc.info.trashedAt != null || !allowed(doc.info)) throw SecurityException()
      docs += doc
    }
    return LocalNoteSummary.build(
      documents = docs,
      truncatedNotes = (target.size - docs.size).coerceAtLeast(0),
    )
  }

  private fun decodeBoundedBitmap(png: ByteArray, maxDimension: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(png, 0, png.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / sample > maxDimension * 2 || bounds.outHeight / sample > maxDimension * 2) {
      sample *= 2
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(png, 0, png.size, opts)
  }

  private fun AriaReview.withText(text: TypedContext): AriaReview {
    val body = text.excerpts.joinToString("\n") { it.text }
    val hasStructured = structuredSummary?.hasAnyContent == true
    return copy(characters = text.utf16, excerpt = safeExcerpt(body), truncated = text.truncated,
      issue = if (text.utf16 == 0 && images.isEmpty() && omittedImages == 0 && !hasStructured) AriaIssue.EMPTY else null)
  }

  private fun update(
    request: AriaReview,
    accept: () -> Unit = {},
    finalize: (AriaReview) -> AriaReview = { it },
    compute: suspend (AriaReview) -> AriaReview,
  ) {
    val ticket = ++sequence
    operation?.cancel()
    val started = request.copy(busy = true)
    ui.value = started
    operation = scope.launch {
      val result = try {
        withContext(Dispatchers.IO) { compute(started) }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: StaleRevision) {
        synchronized(thumbnailCache) { thumbnailCache.clear() }
        request.copy(issue = AriaIssue.CHANGED)
      } catch (_: SecurityException) {
        synchronized(thumbnailCache) { thumbnailCache.clear() }
        request.copy(issue = AriaIssue.UNAVAILABLE)
      } catch (_: IllegalArgumentException) {
        request.copy(issue = AriaIssue.LIMIT)
      } catch (_: Exception) {
        request.copy(issue = AriaIssue.UNREADABLE)
      }
      ensureActive()
      if (sequence == ticket) {
        accept()
        ui.value = finalize(result).copy(busy = false)
      }
    }
  }

  private companion object {
    val budget = ContextBudget(maxUtf16 = 2400, maxImages = 4, maxPixels = 8_000_000L)
    const val TRANSCRIPT_UTF16_LIMIT = 1_600
    const val MAX_THUMBNAIL_CACHE = 16
    const val THUMBNAIL_MAX_PX = 160
    const val MAX_MULTI_TRANSCRIPT_NOTES = 8
    const val MAX_MULTI_GRAMMAR_NOTES = 12
    const val MAX_MULTI_GRAMMAR_EDITS = 64
    const val MAX_SUMMARY_DOCS = 24
  }
}

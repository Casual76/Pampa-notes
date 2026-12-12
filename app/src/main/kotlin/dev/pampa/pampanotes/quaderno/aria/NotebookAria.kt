package dev.pampa.pampanotes.quaderno.aria

import dev.pampa.pampanotes.core.quaderno.aria.*
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.storage.IncompleteSearch
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.StaleRevision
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

/** On-demand review of eligible content. This component has no network or assistant client. */
internal class NotebookAria(
  private val scope: CoroutineScope,
  private val store: NotebookStore,
  private val access: suspend () -> (NoteInfo) -> Boolean,
) {
  private val ui = MutableStateFlow<AriaReview?>(null)
  val state = ui.asStateFlow()
  private var operation: Job? = null
  private var sequence = 0L
  private var ids = emptyList<String>()
  private var focus: AriaFocus? = null
  private var session: NotebookSession? = null
  private var versions: Map<String, Long>? = null
  private val excluded = mutableSetOf<LightRegion>()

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
    ui.value = null
  }

  fun toggleImage(index: Int) {
    val current = ui.value ?: return
    val image = current.images.getOrNull(index) ?: return
    if (image.included) excluded.add(image.area) else excluded.remove(image.area)
    select(AriaAction.CHAT)
  }

  fun search(query: String) {
    if (ui.value == null) return
    val text = query.take(512).trimEnd { it.isHighSurrogate() }
    update(AriaReview(notes = ids.size, query = text)) { request ->
      if (text.isBlank()) return@update request
      delay(150)
      val allowed = access()
      val job = currentCoroutineContext()
      var incomplete = false
      val found = try {
        store.searchWritten(text, allowed, job::ensureActive)
      } catch (error: IncompleteSearch) {
        incomplete = true
        error.matches
      }
      val latest = access()
      val catalog = store.catalog()
      val results = catalog.notes.asSequence()
        .filter { it.id in found && it.id !in catalog.recordingDrafts && it.trashedAt == null && latest(it) }
        .map { AriaSearchResult(it.id, it.title) }.toList()
      request.copy(results = results, issue = if (incomplete) AriaIssue.INCOMPLETE_SEARCH else null)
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
    val request = AriaReview(action, target.size, selectedText = area?.selection != null, selectedObjects = selectedObjects,
      visibleArea = !selectedObjects && action == AriaAction.CHAT && area?.area != null && area.selection == null, query = current.query)
    var confirmed = prior
    update(request, accept = { versions = confirmed }) { started ->
      if (target.size > 1000) return@update started.copy(issue = AriaIssue.LIMIT)
      if (selectedObjects && action != AriaAction.CHAT) return@update started.copy(issue = AriaIssue.EMPTY)
      if (active != null && !active.flush()) throw StaleRevision()
      val allowed = access()
      val catalog = store.catalog()
      val byId = catalog.notes.associateBy { it.id }
      val chosen = target.map { id -> byId[id]?.takeIf { it.trashedAt == null && allowed(it) } ?: throw SecurityException() }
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
      val review = if (action == AriaAction.CHAT && area?.selection == null) {
        val reviewed = store.visualContext(selections, budget, allowed)
        val context = reviewed.chat
        val images = context.images.map { region ->
          AriaPageImage(region, byId.getValue(region.note.id).title, reviewed.pageNumbers.getValue(region),
            included = region !in omitted)
        }
        started.copy(images = images, omittedImages = context.omittedImages, unavailableImages = context.unavailableImages)
          .withText(context.typed)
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
        started.withText(TypedContext(excerpts, count, limited))
      }
      currentCoroutineContext().ensureActive()
      val latest = access()
      if (!chosen.all(latest)) throw SecurityException()
      if (store.revisions(target) != expected || active != null && active.state.value.save != SaveState.SAVED) {
        throw StaleRevision()
      }
      confirmed = expected
      review
    }
  }

  private fun AriaReview.withText(text: TypedContext): AriaReview {
    val body = text.excerpts.joinToString("\n") { it.text }
    val end = if (body.length <= 320) body.length else BreakIterator.getCharacterInstance(Locale.ROOT).run {
      setText(body)
      preceding(321).coerceAtLeast(0)
    }
    return copy(characters = text.utf16, excerpt = body.take(end), truncated = text.truncated,
      issue = if (text.utf16 == 0 && images.isEmpty() && omittedImages == 0) AriaIssue.EMPTY else null)
  }

  private fun update(
    request: AriaReview,
    accept: () -> Unit = {},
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
        request.copy(issue = AriaIssue.CHANGED)
      } catch (_: SecurityException) {
        request.copy(issue = AriaIssue.UNAVAILABLE)
      } catch (_: IllegalArgumentException) {
        request.copy(issue = AriaIssue.LIMIT)
      } catch (_: Exception) {
        request.copy(issue = AriaIssue.UNREADABLE)
      }
      ensureActive()
      if (sequence == ticket) {
        accept()
        ui.value = result.copy(busy = false)
      }
    }
  }

  private companion object {
    val budget = ContextBudget(maxUtf16 = 2400, maxImages = 4, maxPixels = 8_000_000L)
  }
}

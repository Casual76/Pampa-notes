package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.textMatchAt
import dev.pampa.pampanotes.core.quaderno.search.SearchFieldKind
import dev.pampa.pampanotes.core.quaderno.search.SearchSource
import dev.pampa.pampanotes.core.quaderno.search.SearchText
import dev.pampa.pampanotes.quaderno.SearchJump
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Consume the request only after the actual sheet (or voice panel) has accepted it.
 * A suspended old search must yield to navigation, typing, lock changes and a newer request. */
@Composable
internal fun LibraryHitVisit(
  jump: SearchJump?,
  session: NotebookSession,
  canvas: NotebookSheet?,
  foreground: Boolean,
  cache: SheetBitmaps,
  tint: Int,
  current: (SearchJump) -> Boolean,
  banner: (String, Boolean?, SearchSource.Cell?) -> Unit,
  showVoice: (VoiceSearchMark) -> Unit,
  notice: (Int) -> Unit,
  consume: (SearchJump) -> Unit,
) {
  LaunchedEffect(jump, session, canvas, foreground) {
    if (jump == null || canvas == null || !foreground || jump.noteId != session.noteId) return@LaunchedEffect
    val initial = session.state.value
    val doc = initial.document
    fun stillHere(): Boolean {
      val state = session.state.value
      return current(jump) && state.document === doc && state.index == initial.index &&
        !doc.info.locked && doc.info.trashedAt == null
    }
    fun changed() {
      if (current(jump)) notice(R.string.qn_find_changed)
      consume(jump)
    }
    if (!stillHere() || jump.query.isBlank() || jump.query.length > SearchText.MAX_QUERY_LENGTH) {
      changed()
      return@LaunchedEffect
    }
    // The session has already restored the matching page by ID. Never reuse its old ordinal.
    val page = initial.page
    if (jump.pageId != null && page.id != jump.pageId) {
      changed()
      return@LaunchedEffect
    }
    val position = jump.position
    if (position != null && position.source !is SearchSource.Pdf) {
      val valid = withContext(Dispatchers.Default) { position.appliesTo(doc) }
      if (!valid || !stillHere() || !cache.pdf.verifySupportingPages(doc, position) || !stillHere()) {
        changed()
        return@LaunchedEffect
      }
      val source = position.source
      if (source is SearchSource.Voice) {
        showVoice(VoiceSearchMark(source.recordingId, source.versionId, source.bookmarkId, position.start, position.end))
      } else {
        banner(jump.query, false, source as? SearchSource.Cell)
        withFrameNanos { }
        if (!stillHere() || canvas.page.id != page.id) {
          consume(jump)
          return@LaunchedEffect
        }
        when (source) {
          is SearchSource.Body -> page.textMatchAt(initial.index, position.start, position.end)?.let {
            canvas.readingMark.visit(it, tint, fromLibrary = true)
          }
          is SearchSource.Cell -> canvas.readingMark.visitCell(
            source.pageId, page.text, source.tableId, source.row, source.column, position.start, position.end, tint,
          )
          else -> Unit
        }
      }
    } else when (jump.field) {
      SearchFieldKind.PDF -> {
        val match = try {
          if (position != null) {
            cache.pdf.findOnPage(doc, initial.index, jump.query, expected = position).matches.singleOrNull()
          } else {
            // Compatibility with explicit page jumps without an indexed address.
            val terms = listOf(jump.query) + SearchText.queryWords(SearchText.normalizeQuery(jump.query))
            terms.distinct().filter { it.length <= SearchText.MAX_QUERY_LENGTH }.firstNotNullOfOrNull { term ->
              cache.pdf.findOnPage(doc, initial.index, term).matches.firstOrNull()
            }
          }
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          null
        }
        if (match == null || !stillHere() || !match.page.matches(doc)) {
          changed()
          return@LaunchedEffect
        }
        banner(jump.query, true, null)
        withFrameNanos { }
        if (stillHere() && canvas.page.id == page.id) canvas.pdfNavigation.visit(PdfJump(match.page, match.bounds), tint)
      }
      SearchFieldKind.TITLE, SearchFieldKind.TAG -> banner(jump.query, null, null)
      else -> {
        changed()
        return@LaunchedEffect
      }
    }
    consume(jump)
  }
}

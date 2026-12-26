package dev.pampa.pampanotes.quaderno.editor

import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.TextTable
import dev.pampa.pampanotes.quaderno.NoteClipboardScope
import dev.pampa.pampanotes.quaderno.NoteTextClipboard
import dev.pampa.pampanotes.quaderno.SearchJump
import dev.pampa.pampanotes.quaderno.text.KeptWords
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * H2 · Bozze in memoria della nota aperta (tabelle, ricerca nel testo), di proprietà del `ViewModel`:
 * sopravvivono alle rotazioni e allo split-screen senza scrivere mai testo in `SavedInstanceState` (`Bundle` IPC),
 * azzerandosi subito alla chiusura o al riblocco D54 in background ed evitando `TransactionTooLargeException`.
 */
internal class EditorDrafts(private val refreshSuggestion: (NotebookSession) -> Unit = {}) {
  // On the main thread. During navigation the outgoing view may outlive the session and
  // a replacement view may attach before its predecessor leaves. Never retain an Activity.
  private val inputs = WeakHashMap<NotebookSession, WeakReference<NotebookTextView>>()

  fun attach(session: NotebookSession, view: NotebookTextView) {
    val previous = inputs[session]?.get()
    if (previous != null && previous !== view) {
      previous.finishEditing()
      previous.invalidatePageInput()
    }
    inputs[session] = WeakReference(view)
  }

  fun detach(session: NotebookSession, view: NotebookTextView) {
    if (inputs[session]?.get() === view) inputs.remove(session)
  }

  fun cancelWheelPen(session: NotebookSession) {
    (inputs[session]?.get()?.parent as? NotebookSheet)?.cancelWheelPen()
  }

  fun idleWheelExit(session: NotebookSession, time: Long) =
    (inputs[session]?.get()?.parent as? NotebookSheet)?.idleWheelExit(time)

  fun pressedOnWheel(session: NotebookSession, pointer: Int): Boolean {
    val sheet = inputs[session]?.get()?.parent as? NotebookSheet ?: return false
    return sheet.pressedOnWheel(pointer)
  }

  fun stationaryButton(session: NotebookSession, event: android.view.MotionEvent): Boolean {
    val sheet = inputs[session]?.get()?.parent as? NotebookSheet ?: return false
    return sheet.stationaryButton(event)
  }

  /** The page is about to leave with a contact still on it: the mark belongs to the note where it began. */
  fun finishInk(session: NotebookSession) {
    (inputs[session]?.get()?.parent as? NotebookSheet)?.closeMark(leaving = true)
  }

  /** A mark still under the pen: whoever is not asked to leave waits for it instead of cutting it. */
  fun marking(session: NotebookSession): Boolean =
    (inputs[session]?.get()?.parent as? NotebookSheet)?.marking == true

  /** Anything on the glass, also before one can tell what it is. */
  fun touched(session: NotebookSession): Boolean =
    (inputs[session]?.get()?.parent as? NotebookSheet)?.touched == true

  fun finishInput(session: NotebookSession) {
    val field = inputs[session]?.get() ?: return
    field.publishBeforeLeaving()
    (field.parent as? NotebookSheet)?.flowText()
  }

  fun retrySave(session: NotebookSession) {
    finishInput(session)
    session.retry()
    // A previous attempt to leave may already have supplied an automatic title.
    if (session.state.value.document.info.title.isNotBlank()) refreshSuggestion(session)
  }

  fun retireInput(session: NotebookSession) {
    inputs.remove(session)?.get()?.invalidatePageInput()
  }

  /** What was cut from the open note and is only in the clipboard. It outlives the view and the cover of a protected note. */
  var cutWords: KeptWords? = null

  /** The table which is open in its sheet, as page and table: the sheet comes back after a rotation, with its draft. */
  var editingTable by mutableStateOf<Pair<String, String>?>(null)
  var table: TableDraft? = null
    private set

  /** The same draft for the same table, wherever it has gone along the page. */
  fun draftOf(table: TextTable): TableDraft =
    this.table?.takeIf { it.id == table.id } ?: TableDraft(table).also { this.table = it }

  // Only for reconstructing the active sheet on rotation. No note text enters saved state.
  var libraryVisit: SearchJump? = null
  var findNoteId: String? = null
  var findQuery by mutableStateOf("")
  var findReplacement by mutableStateOf("")
  var findPdf by mutableStateOf<Boolean?>(null)
  var findHeard: Boolean? = null
  var prefillFindQuery by mutableStateOf("")
  var prefillFindPdf by mutableStateOf<Boolean?>(null)
  var prefillFindHeard by mutableStateOf(false)
  var lastAppliedInitialQuery: String? = null
  var lastAppliedInitialPdf: Boolean? = null

  /** A table which was put aside while its note was covered, with the reason for which it is still to be saved. */
  fun bringBack(ids: Pair<String, String>, draft: TableDraft) {
    table = draft
    editingTable = ids
  }

  fun clearTable() {
    table = null
  }

  fun clearFind() {
    libraryVisit = null
    findNoteId = null
    findQuery = ""
    findReplacement = ""
    findPdf = null
    findHeard = null
    prefillFindQuery = ""
    prefillFindPdf = null
    prefillFindHeard = false
    lastAppliedInitialQuery = null
    lastAppliedInitialPdf = null
  }

  fun clear() {
    editingTable = null
    clearTable()
    clearFind()
  }
}

/**
 * A table while it is being written. The sheet which shows it writes here and nowhere else: once [EditorDrafts] lets it go,
 * at the end or when the note is covered, nothing brings it back.
 */
internal class TableDraft(table: TextTable) {
  val id = table.id
  var rows by mutableStateOf(table.rows)
  var headerRow by mutableStateOf(table.headerRow)
  /** The cell written last: rows and columns are added, moved and taken away around it. At first it is the last one. */
  var cell by mutableStateOf(table.rows.lastIndex to table.rows.first().lastIndex)
  /** The note changed under these cells, which had already been touched: applied, they would take the place of the new ones. */
  var passed by mutableStateOf(false)
    private set
  private var failure by mutableStateOf<Triple<Int, List<List<String>>, Boolean>?>(null)
  /** Why it could not be saved as it is now. With the next change it is another table, and may be. */
  var problem: Int?
    get() = failure?.takeIf { it.second == rows && it.third == headerRow }?.first
    set(value) { failure = value?.let { Triple(it, rows, headerRow) } }
  private var began = table.rows to table.headerRow
  private var followed = began
  /** Something has been written which the note does not have. */
  val touched get() = rows to headerRow != began

  fun change(next: List<List<String>>, row: Int = cell.first, column: Int = cell.second) {
    rows = next
    cell = row.coerceIn(next.indices) to column.coerceIn(next.first().indices)
  }

  /** What the note has now, which can change under the sheet with an undo. Cells which nobody touched follow it. */
  fun follow(table: TextTable) {
    val note = table.rows to table.headerRow
    if (note == followed) return
    followed = note
    val here = rows to headerRow
    if (note != began && here != began && here != note) {
      passed = true
      return
    }
    passed = false
    if (note == began) return
    began = note
    headerRow = note.second
    change(note.first)
  }
}

/**
 * Il portale Fluid compone il contenuto alla radice dell'app. Portiamo nel foglio solo gli
 * appunti dell'editor che lo ha aperto, anche durante l'animazione di uscita o un cambio nota.
 */
@Composable
internal fun editorSheetContent(
  content: @Composable ColumnScope.() -> Unit,
): @Composable ColumnScope.() -> Unit {
  val clipboard = LocalClipboard.current
  return { CompositionLocalProvider(LocalClipboard provides clipboard) { content() } }
}

@Composable
internal fun <T> editorItemContent(
  content: @Composable ColumnScope.(T) -> Unit,
): @Composable ColumnScope.(T) -> Unit {
  val clipboard = LocalClipboard.current
  return { item -> CompositionLocalProvider(LocalClipboard provides clipboard) { content(item) } }
}

private class SensitiveClipboard(private val delegate: Clipboard) : Clipboard {
  override suspend fun getClipEntry(): ClipEntry? = delegate.getClipEntry()

  override suspend fun setClipEntry(clipEntry: ClipEntry?) {
    if (clipEntry != null) {
      val extras = clipEntry.clipData.description.extras ?: PersistableBundle()
      extras.putBoolean("android.content.extra.IS_SENSITIVE", true)
      clipEntry.clipData.description.extras = extras
    }
    delegate.setClipEntry(clipEntry)
  }

  override val nativeClipboard: ClipboardManager
    get() = delegate.nativeClipboard
}

/**
 * M2 · `SelectionContainer` che contrassegna ogni copia manuale con `android.content.extra.IS_SENSITIVE = true`
 * quando [sensitive] è attivo (note bloccate D54 e trascrizioni vocali).
 */
@Composable
internal fun SensitiveSelectionContainer(
  sensitive: Boolean,
  noteId: String? = null,
  content: @Composable () -> Unit,
) {
  val outer = LocalClipboard.current
  if (noteId != null && outer !is NoteTextClipboard.Scoped) {
    NoteClipboardScope(noteId, { sensitive }) { SelectionContainer(content = content) }
    return
  }
  if (!sensitive) {
    SelectionContainer(content = content)
    return
  }
  val wrapped = remember(outer) { SensitiveClipboard(outer) }
  CompositionLocalProvider(LocalClipboard provides wrapped) {
    SelectionContainer(content = content)
  }
}

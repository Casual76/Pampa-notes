package dev.pampa.pampanotes.quaderno.editor

import android.content.ClipboardManager
import android.os.PersistableBundle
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

/**
 * H2 · Bozze in memoria della nota aperta (tabelle, ricerca nel testo), di proprietà del `ViewModel`:
 * sopravvivono alle rotazioni e allo split-screen senza scrivere mai testo in `SavedInstanceState` (`Bundle` IPC),
 * azzerandosi subito alla chiusura o al riblocco D54 in background ed evitando `TransactionTooLargeException`.
 */
internal class EditorDrafts {
  var tableKey: Any? = null
  var tableRows by mutableStateOf<List<List<String>>?>(null)
  var tableHeaderRow by mutableStateOf<Boolean?>(null)

  var findNoteId: String? = null
  var findQuery by mutableStateOf("")
  var findReplacement by mutableStateOf("")
  var findPdf by mutableStateOf<Boolean?>(null)
  var prefillFindQuery by mutableStateOf("")
  var prefillFindPdf by mutableStateOf<Boolean?>(null)
  var lastAppliedInitialQuery: String? = null
  var lastAppliedInitialPdf: Boolean? = null

  fun clearTable() {
    tableKey = null
    tableRows = null
    tableHeaderRow = null
  }

  fun clearFind() {
    findNoteId = null
    findQuery = ""
    findReplacement = ""
    findPdf = null
    prefillFindQuery = ""
    prefillFindPdf = null
    lastAppliedInitialQuery = null
    lastAppliedInitialPdf = null
  }

  fun clear() {
    clearTable()
    clearFind()
  }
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
  content: @Composable () -> Unit,
) {
  if (!sensitive) {
    SelectionContainer(content = content)
    return
  }
  val outer = LocalClipboard.current
  val wrapped = remember(outer) { SensitiveClipboard(outer) }
  CompositionLocalProvider(LocalClipboard provides wrapped) {
    SelectionContainer(content = content)
  }
}

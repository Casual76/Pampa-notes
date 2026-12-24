package dev.pampa.pampanotes.quaderno.editor

import android.content.Context
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.TextTable
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.TableEdits
import dev.pampa.pampanotes.quaderno.text.TextTableRenderer
import dev.pampa.pampanotes.quaderno.tools.InkSymbols

/** N6 · Foglio per creare una nuova tabella semplice scegliendo righe, colonne e riga di intestazione. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TableCreateSheet(
  visible: Boolean,
  onDismiss: () -> Unit,
  onCreate: (rows: Int, cols: Int, headerRow: Boolean) -> Unit,
) {
  val title = stringResource(R.string.qn6_table_new_title)
  FluidGlassModalPortal(
    visible = visible,
    onDismissRequest = onDismiss,
    presentation = FluidGlassModalPresentation.Sheet,
    paneTitle = title,
  ) {
    var rows by rememberSaveable { mutableIntStateOf(3) }
    var cols by rememberSaveable { mutableIntStateOf(4) }
    var headerRow by rememberSaveable { mutableStateOf(true) }
    FluidSheetScaffold(
      title = title,
      modifier = Modifier.dismissPageSheetOnEscape(onDismiss),
      actions = {
        FluidButton(
          text = stringResource(R.string.qn6_table_insert_action),
          onClick = { onCreate(rows, cols, headerRow) },
          fillWidth = true,
        )
        FluidButton(
          text = stringResource(R.string.qn_cancel),
          onClick = onDismiss,
          style = FluidButtonStyle.Plain,
          fillWidth = true,
        )
      },
    ) {
      FlowRow(
        modifier = Modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
        verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
      ) {
        for ((r, c) in listOf(2 to 2, 3 to 3, 3 to 4, 4 to 4)) {
          val presetDesc = "${stringResource(R.string.qn6_table_rows, r)}, ${stringResource(R.string.qn6_table_cols, c)}"
          FluidChip(
            label = "${r}×${c}",
            selected = rows == r && cols == c,
            onClick = { rows = r; cols = c },
            modifier = Modifier.semantics { contentDescription = presetDesc },
          )
        }
      }
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
      ) {
        Text(
          stringResource(R.string.qn6_table_rows, rows),
          style = MaterialTheme.typography.titleSmall,
          modifier = Modifier.weight(1f),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing)) {
          FluidBarAction(
            icon = InkSymbols.minus,
            contentDescription = stringResource(R.string.qn6_table_remove_row),
            onClick = { if (rows > 1) rows-- },
            enabled = rows > 1,
          )
          FluidBarAction(
            icon = FluidIcons.Add,
            contentDescription = stringResource(R.string.qn6_table_add_row),
            onClick = { if (rows < CREATE_MAX_ROWS) rows++ },
            enabled = rows < CREATE_MAX_ROWS,
          )
        }
      }
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
      ) {
        Text(
          stringResource(R.string.qn6_table_cols, cols),
          style = MaterialTheme.typography.titleSmall,
          modifier = Modifier.weight(1f),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing)) {
          FluidBarAction(
            icon = InkSymbols.minus,
            contentDescription = stringResource(R.string.qn6_table_remove_col),
            onClick = { if (cols > 1) cols-- },
            enabled = cols > 1,
          )
          FluidBarAction(
            icon = FluidIcons.Add,
            contentDescription = stringResource(R.string.qn6_table_add_col),
            onClick = { if (cols < CREATE_MAX_COLS) cols++ },
            enabled = cols < CREATE_MAX_COLS,
          )
        }
      }
      // L2 · FluidToggleRow espone etichetta e stato switch uniti per TalkBack.
      FluidToggleRow(
        title = stringResource(R.string.qn6_table_header_row),
        checked = headerRow,
        onCheckedChange = { headerRow = it },
      )
    }
  }
}

/** H4 · Works on the live page and table, never on what the sheet was opened with. Null when the table was written. */
internal fun NotebookSession.writeTable(
  context: Context, ids: Pair<String, String>, rows: List<List<String>>, headerRow: Boolean,
): Int? = runCatching {
  val document = state.value.document
  val page = document.pages.firstOrNull { it.id == ids.first } ?: return null
  val editor = PageTextEditor(page.text)
  if (!editor.updateTable(ids.second, rows, headerRow)) return null
  val table = editor.page.tables.filter { it.id == ids.second }
  val was = page.text.tables.first { it.id == ids.second }
  TextTableRenderer.problem(context, page.copy(text = editor.page), table, document.paginated, was)?.let { return it }
  endTypingGroup()
  val written = editFrom(page, page.copy(text = editor.page))
  endTypingGroup()
  if (written == null) R.string.qn_write_failed else null
}.getOrElse { R.string.qn_write_failed }

/** N6 · Foglio per modificare celle, righe, colonne e intestazione di una [TextTable] in un solo passo Annulla. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TableEditSheet(
  table: TextTable?,
  onDismiss: () -> Unit,
  /** Why it could not be saved, or null when it was: only then the sheet closes and its draft goes. */
  onSave: (rows: List<List<String>>, headerRow: Boolean) -> Int?,
  onDelete: () -> Unit,
  drafts: EditorDrafts? = null,
) {
  val title = stringResource(R.string.qn6_table_edit_title)
  val content = editorItemContent<TextTable> { active ->
    // H2 · Bozze in memoria sul ViewModel (`drafts`) anziché `rememberSaveable`: sopravvive alla rotazione senza
    // scrivere mai fino a 100k caratteri o testi D54 nel Bundle di SavedInstanceState (`TransactionTooLargeException`).
    // It is the same table also when something which is put before it moves it along the page: its draft stays.
    val saved = drafts?.takeIf { it.tableKey == active.id && it.tableRows != null }
    var rows by remember(active.id) { mutableStateOf(saved?.tableRows ?: active.rows) }
    var headerRow by remember(active.id) { mutableStateOf(saved?.tableHeaderRow ?: active.headerRow) }
    var problem by remember(active.id) { mutableStateOf<Int?>(null) }
    // The cell written last: rows and columns are added, moved and taken away around it. At first it is the last one.
    var here by remember(active.id) { mutableStateOf(saved?.tableCell ?: (rows.lastIndex to rows.first().lastIndex)) }
    val at = here.first.coerceIn(rows.indices) to here.second.coerceIn(rows.first().indices)
    // What did not enter is not lost in silence. The next change which does enter takes the message away.
    var full by remember(active.id) { mutableStateOf(false) }
    // The note itself can change under the sheet, with an undo from the keyboard. Cells which nobody touched follow it.
    // The others stay as they were written, and it is said that they would take the place of the new ones.
    var began by remember(active.id) { mutableStateOf(saved?.tableBegan ?: (active.rows to active.headerRow)) }
    val note = active.rows to active.headerRow
    val draft = rows to headerRow
    LaunchedEffect(note) {
      if (note != began && (draft == began || draft == note)) {
        rows = note.first
        headerRow = note.second
        began = note
      }
    }
    LaunchedEffect(active.id, rows, headerRow) {
      problem = null
      full = false
    }
    LaunchedEffect(active.id, rows, headerRow, began, at) {
      if (drafts != null) {
        drafts.tableKey = active.id
        drafts.tableRows = rows
        drafts.tableHeaderRow = headerRow
        drafts.tableBegan = began
        drafts.tableCell = at
      }
    }
    fun change(next: List<List<String>>, row: Int, column: Int) {
      rows = next
      here = row.coerceIn(next.indices) to column.coerceIn(next.first().indices)
    }
    val cols = rows.firstOrNull()?.size ?: 1
    FluidSheetScaffold(
      title = title,
      modifier = Modifier.dismissPageSheetOnEscape {
        drafts?.clearTable()
        onDismiss()
      },
      actions = {
        FluidButton(
          text = stringResource(R.string.qn_apply),
          onClick = {
            problem = onSave(sanitizeTableRows(rows), headerRow)
            if (problem == null) {
              drafts?.clearTable()
              onDismiss()
            }
          },
          fillWidth = true,
        )
        FluidButton(
          text = stringResource(R.string.qn_cancel),
          onClick = {
            drafts?.clearTable()
            onDismiss()
          },
          style = FluidButtonStyle.Plain,
          fillWidth = true,
        )
      },
    ) {
      Text(
        "${stringResource(R.string.qn6_table_rows, rows.size)} · ${stringResource(R.string.qn6_table_cols, cols)}",
        style = MaterialTheme.typography.labelLarge,
      )
      problem?.let {
        FluidInlineMessage(
          message = stringResource(it),
          tone = FluidTone.Danger,
          modifier = Modifier.testTag("qtable:problem").semantics { liveRegion = LiveRegionMode.Assertive },
        )
      }
      if (note != began && draft != began && draft != note) FluidInlineMessage(
        message = stringResource(R.string.qlottobs_table_changed),
        tone = FluidTone.Warning,
        modifier = Modifier.testTag("qtable:changed").semantics { liveRegion = LiveRegionMode.Polite },
      )
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
        verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
      ) {
        FluidChip(
          label = stringResource(R.string.qn6_table_add_row),
          selected = false,
          enabled = rows.size < TextTable.MAX_ROWS,
          onClick = { rows = TableEdits.insertRow(rows, rows.size) },
        )
        FluidChip(
          label = stringResource(R.string.qn6_table_add_col),
          selected = false,
          enabled = cols < TextTable.MAX_COLS,
          onClick = { rows = TableEdits.insertColumn(rows, cols) },
        )
        TableLineMenu(
          label = stringResource(R.string.qlottobs_row, at.first + 1),
          name = stringResource(R.string.qlottobs_row_actions, at.first + 1),
          before = R.string.qlottobs_row_above, after = R.string.qlottobs_row_below,
          back = R.string.qlottobs_row_up, forth = R.string.qlottobs_row_down, remove = R.string.qlottobs_row_remove,
          at = at.first, count = rows.size, most = TextTable.MAX_ROWS,
          onInsert = { change(TableEdits.insertRow(rows, it), it, at.second) },
          onMove = { change(TableEdits.moveRow(rows, at.first, it), it, at.second) },
          onRemove = { change(TableEdits.removeRow(rows, at.first), at.first, at.second) },
        )
        TableLineMenu(
          label = stringResource(R.string.qlottobs_column, at.second + 1),
          name = stringResource(R.string.qlottobs_column_actions, at.second + 1),
          before = R.string.qlottobs_column_before, after = R.string.qlottobs_column_after,
          back = R.string.qlottobs_column_back, forth = R.string.qlottobs_column_forth, remove = R.string.qlottobs_column_remove,
          at = at.second, count = cols, most = TextTable.MAX_COLS,
          onInsert = { change(TableEdits.insertColumn(rows, it), at.first, it) },
          onMove = { change(TableEdits.moveColumn(rows, at.second, it), at.first, it) },
          onRemove = { change(TableEdits.removeColumn(rows, at.second), at.first, at.second) },
        )
      }
      FluidToggleRow(
        title = stringResource(R.string.qn6_table_header_row),
        checked = headerRow,
        onCheckedChange = { headerRow = it },
      )
      if (full) FluidInlineMessage(
        message = stringResource(R.string.qlottobs_cell_full),
        tone = FluidTone.Warning,
        modifier = Modifier.testTag("qtable:full").semantics { liveRegion = LiveRegionMode.Polite },
      )
      val hScroll = rememberScrollState()
      Column(
        modifier = Modifier.fillMaxWidth().horizontalScroll(hScroll),
        verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
      ) {
        rows.forEachIndexed { rIdx, row ->
          Row(horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing)) {
            row.forEachIndexed { cIdx, cell ->
              val cellLabel = stringResource(R.string.qn6_table_cell_label, rIdx + 1, cIdx + 1)
              FluidTextField(
                value = cell,
                onValueChange = { updated ->
                  // H5 · Rispetta sia il limite per cella sia il tetto totale MAX_TABLE_CHARS prima di salvare.
                  val clean = sanitizeUtf16(updated)
                  here = rIdx to cIdx
                  val totalWithoutCell = rows.sumOf { r -> r.sumOf { it.length } } - cell.length
                  if (clean.length <= TextTable.MAX_CELL_CHARS &&
                    totalWithoutCell + clean.length <= TextTable.MAX_TABLE_CHARS
                  ) {
                    rows = rows.mapIndexed { ri, r ->
                      if (ri != rIdx) r else r.mapIndexed { ci, c -> if (ci == cIdx) clean else c }
                    }
                  } else full = true
                },
                placeholder = cellLabel,
                showClearButton = false,
                modifier = Modifier.width(156.dp).onFocusChanged { if (it.isFocused) here = rIdx to cIdx }
                  .semantics { contentDescription = cellLabel },
              )
            }
          }
        }
      }
      FluidButton(
        text = stringResource(R.string.qn6_table_delete),
        onClick = {
          drafts?.clearTable()
          onDelete()
        },
        style = FluidButtonStyle.Destructive,
        fillWidth = true,
        grip = FluidPressGrip.YieldsToScroll,
      )
    }
  }
  // M6 · FluidGlassModalPortal(item = ...) mantiene il contenuto durante l'animazione di uscita senza lampi vuoti.
  FluidGlassModalPortal(
    item = table,
    onDismissRequest = {
      drafts?.clearTable()
      onDismiss()
    },
    presentation = FluidGlassModalPresentation.Sheet,
    paneTitle = title,
    content = content,
  )
}

/** What can be done with the row or the column of the cell which was written last. */
@Composable
private fun TableLineMenu(
  label: String, name: String, before: Int, after: Int, back: Int, forth: Int, remove: Int, at: Int, count: Int, most: Int,
  onInsert: (Int) -> Unit, onMove: (Int) -> Unit, onRemove: () -> Unit,
) {
  val words = listOf(before, after, back, forth, remove).map { stringResource(it) }
  FluidBarAction(
    contentDescription = name,
    onClick = {},
    opensOn = FluidMenuOpensOn.Tap,
    actions = {
      listOf(
        FluidContextAction(words[0], enabled = count < most) { onInsert(at) },
        FluidContextAction(words[1], enabled = count < most) { onInsert(at + 1) },
        FluidContextAction(words[2], enabled = at > 0, startsSection = true) { onMove(at - 1) },
        FluidContextAction(words[3], enabled = at < count - 1) { onMove(at + 1) },
        FluidContextAction(words[4], enabled = count > 1, destructive = true, startsSection = true) { onRemove() },
      )
    },
  ) {
    Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(label, style = MaterialTheme.typography.labelLarge)
      FluidIcon(FluidIcons.ExpandMore, contentDescription = null)
    }
  }
}

private fun sanitizeTableRows(rows: List<List<String>>): List<List<String>> {
  var remaining = TextTable.MAX_TABLE_CHARS
  return rows.map { row ->
    row.map { raw ->
      val limit = minOf(TextTable.MAX_CELL_CHARS.toLong(), remaining.coerceAtLeast(0L)).toInt()
      val clean = sanitizeUtf16(raw).take(limit).trimEnd { it.isHighSurrogate() }
      remaining -= clean.length
      clean
    }
  }
}

private fun sanitizeUtf16(value: String): String {
  var i = 0
  var needsClean = false
  while (i < value.length) {
    val c = value[i]
    if (c.isHighSurrogate()) {
      if (i + 1 < value.length && value[i + 1].isLowSurrogate()) {
        i += 2
        continue
      }
      needsClean = true
      break
    }
    if (c.isLowSurrogate()) {
      needsClean = true
      break
    }
    i++
  }
  if (!needsClean) return value
  val out = StringBuilder(value.length)
  var idx = 0
  while (idx < value.length) {
    val c = value[idx]
    if (c.isHighSurrogate() && idx + 1 < value.length && value[idx + 1].isLowSurrogate()) {
      out.append(c).append(value[idx + 1])
      idx += 2
    } else if (!c.isSurrogate()) {
      out.append(c)
      idx++
    } else {
      idx++
    }
  }
  return out.toString()
}

private const val CREATE_MAX_ROWS = 20
private const val CREATE_MAX_COLS = 10

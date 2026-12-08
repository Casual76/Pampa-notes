package dev.pampa.pampanotes.ui.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Title
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.revisions.FluidVersion
import dev.antigravity.fluidengine.revisions.FluidVersionChoice
import dev.antigravity.fluidengine.revisions.FluidVersionChoiceSheet
import dev.antigravity.fluidengine.revisions.FluidVersionDecision
import dev.antigravity.fluidengine.revisions.FluidVersionLabels
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidBackHandler
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.fluid.FluidGlassTabs
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidTextEdit
import dev.antigravity.fluidengine.ui.fluid.FluidTextField
import dev.antigravity.fluidengine.ui.fluid.FluidTransitionSource
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.antigravity.fluidengine.ui.fluid.fluidTransitionSource
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassNamespace
import dev.antigravity.fluidengine.ui.fluid.icons.Code
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.FormatBold
import dev.antigravity.fluidengine.ui.fluid.icons.FormatListBulleted
import dev.antigravity.fluidengine.ui.fluid.icons.FormatQuote
import dev.antigravity.fluidengine.ui.theme.FluidCard
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.ui.common.MarkdownText

@Composable
fun EditorRoute(
  onDone: () -> Unit,
  viewModel: EditorViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  // A2 · Una bozza senza niente da cui ricavare un titolo si chiama cosi', nella lingua dell'app.
  val untitled = androidx.compose.ui.res.stringResource(R.string.note_untitled)
  androidx.compose.runtime.LaunchedEffect(untitled) { viewModel.setUntitledLabel(untitled) }
  val closeAndSave = {
    viewModel.saveNow()
    onDone()
  }
  dev.pampa.pampanotes.security.PersonalNoteLockGuard(
    noteId = state.noteId,
    onBack = closeAndSave,
  ) {
    EditorScreen(
      noteId = state.noteId,
      title = state.title,
      body = state.body,
      updatedAt = state.updatedAt,
      currentRevisionToken = state.currentRevisionToken,
      saving = state.saving,
      conflictTitle = state.conflictTitle,
      conflicts = state.conflicts,
      onTitleChange = viewModel::setTitle,
      onBodyChange = viewModel::setBody,
      onRefreshConflicts = viewModel::refreshConflicts,
      onResolveConflict = viewModel::resolveConflict,
      onDone = closeAndSave,
    )
  }
}

@Composable
internal fun EditorScreen(
  noteId: String,
  title: String,
  body: String,
  updatedAt: Long,
  currentRevisionToken: String = noteRevisionToken(noteId, updatedAt, body),
  saving: Boolean,
  conflictTitle: String?,
  conflicts: List<EditorConflict>,
  onTitleChange: (String) -> Unit,
  onBodyChange: (String) -> Unit,
  onRefreshConflicts: () -> Unit = {},
  onResolveConflict: (FluidVersionDecision, () -> Unit) -> Unit,
  onDone: () -> Unit,
) {
  // Il tasto indietro del sistema passa dallo stesso posto della freccia: salva, poi chiude. Senza,
  // chiudeva e basta, e il salvataggio col timer moriva col ViewModel.
  FluidBackHandler(onBack = onDone)
  var preview by remember { mutableStateOf(false) }
  var resolvingConflict by rememberSaveable { mutableStateOf(false) }
  // Wave B · La barra della tastiera vale per il corpo: col fuoco sul titolo non c'e'.
  var bodyFocused by remember { mutableStateOf(false) }
  // Wave B · Invio (o «Avanti») nel titolo porta il cursore qui, nel corpo.
  val bodyFocus = remember { FocusRequester() }
  val focusManager = LocalFocusManager.current
  val focusBody: () -> Unit = {
    // Il corpo e' un elemento della lista: se non e' composto (anteprima, o fuori dallo schermo) la richiesta fallisce,
    // e allora il fuoco scende al campo dopo, come farebbe il tasto «Avanti» della tastiera.
    val moved = !preview && runCatching { bodyFocus.requestFocus() }.isSuccess
    if (!moved) focusManager.moveFocus(FocusDirection.Down)
  }
  val tools = markdownTools()
  val previewLabel = stringResource(R.string.editor_preview)
  val writeLabel = stringResource(R.string.editor_write)
  val thisDeviceLabel = stringResource(R.string.editor_conflict_this_device)
  val elsewhereLabel = stringResource(R.string.editor_conflict_elsewhere)
  val untitledFallback = stringResource(R.string.note_untitled)
  val resolveNamespace = rememberFluidGlassNamespace()
  val resolveSource = remember(resolveNamespace) { FluidTransitionSource("editor-conflict-resolve", resolveNamespace) }

  // Il cursore vive qui: il ViewModel conosce il testo, non dove si sta scrivendo. Il testo del
  // ViewModel vince solo quando cambia per conto suo — il caricamento o la scelta di una versione
  // dal foglio dei conflitti — e non quando e' l'eco di quello che si e' appena battuto.
  var bodyValue by remember { mutableStateOf(TextFieldValue(body, TextRange(body.length))) }
  var knownBody by remember { mutableStateOf(body) }
  if (body != knownBody) {
    knownBody = body
    if (bodyValue.text != body) bodyValue = TextFieldValue(body, TextRange(body.length))
  }
  val updateBody: (TextFieldValue) -> Unit = { value ->
    bodyValue = value
    if (value.text != knownBody) {
      knownBody = value.text
      onBodyChange(value.text)
    }
  }

  val saveLabel = stringResource(R.string.action_save)
  val versionChoice = remember(resolvingConflict, noteId, title, body, updatedAt, currentRevisionToken, conflicts, thisDeviceLabel, elsewhereLabel, untitledFallback) {
    if (!resolvingConflict || conflicts.isEmpty()) return@remember null
    val currentId = currentRevisionToken.ifEmpty { noteRevisionToken(noteId, updatedAt, body) }
    val versions = buildList {
      add(
        FluidVersion(
          id = currentId,
          source = thisDeviceLabel,
          timeMillis = updatedAt.takeIf { it > 0L } ?: conflicts.last().currentUpdatedAt,
          text = body,
          current = true,
        ),
      )
      conflicts.forEach { conflict ->
        add(
          FluidVersion(
            id = conflict.revisionToken,
            source = conflict.sourceLabel ?: elsewhereLabel,
            timeMillis = conflict.otherUpdatedAt,
            text = conflict.otherBody,
            current = false,
          ),
        )
      }
    }
    FluidVersionChoice(
      title = title.trim().ifEmpty { untitledFallback },
      versions = versions,
      key = noteId,
    )
  }

  FluidScreen(
    title = stringResource(R.string.editor_title),
    subtitle = if (saving) stringResource(R.string.editor_saving) else stringResource(R.string.editor_saved),
    onBack = onDone,
    ambient = FluidAmbient(tone = FluidHeroTone.Secondary),
    toolbar = {
      confirm(onClick = onDone, label = saveLabel)
      // Wave B · I segni del Markdown nella barra della tastiera dell'engine (`FluidKeyboardBar`): icone con un nome
      // per TalkBack, sopra la tastiera mentre si scrive il corpo, invece di una fila di «##» e «**» nella pagina.
      if (!preview) {
        keyboard(context = "editor-markdown", fieldFocused = bodyFocused) {
          tools.forEach { tool ->
            button(
              id = tool.id,
              icon = tool.icon,
              label = tool.label,
              onClick = { updateBody(tool.apply(bodyValue)) },
            )
          }
        }
      }
    },
  ) {
    conflictTitle?.let { copy ->
      item(key = "conflict") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          FluidInlineMessage(
            title = stringResource(R.string.editor_conflict_title),
            message = stringResource(R.string.editor_conflict_message, copy),
            tone = FluidTone.Warning,
          )
          if (conflicts.isNotEmpty()) {
            FluidButton(
              text = stringResource(R.string.editor_conflict_resolve),
              onClick = {
                onRefreshConflicts()
                resolvingConflict = true
              },
              style = FluidButtonStyle.Tinted,
              fillWidth = true,
              modifier = Modifier
                .fluidTransitionSource("editor-conflict-resolve", resolveNamespace, FluidCapsuleShape)
                .fillMaxWidth(),
            )
          }
        }
      }
    }
    item(key = "title") {
      DocumentTitleField(title = title, onTitleChange = onTitleChange, onNext = focusBody)
    }

    item {
      FluidGlassTabs(
        options = listOf(false, true),
        selected = preview,
        onSelect = { preview = it },
        label = { if (it) previewLabel else writeLabel },
      )
    }

    if (preview) {
      item {
        FluidCard {
          if (body.isBlank()) {
            FluidSectionFootnote(text = stringResource(R.string.editor_preview_empty))
          } else {
            MarkdownText(markdown = body, modifier = Modifier.fillMaxWidth())
          }
        }
      }
    } else {
      item {
        // Il corpo resta Markdown puro: quello che si scrive e' quello che si salva (e che `SdocxUpdate.mergeBody`
        // ritrova), senza un editor «ricco» che trasformerebbe i «#» in stili.
        FluidTextField(
          value = bodyValue,
          onValueChange = updateBody,
          placeholder = stringResource(R.string.editor_body_placeholder),
          singleLine = false,
          minLines = 16,
          showClearButton = false,
          modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 320.dp)
            .focusRequester(bodyFocus)
            .onFocusChanged { bodyFocused = it.hasFocus }
            .testTag(EDITOR_BODY_TAG),
        )
      }
      item { FluidSectionFootnote(text = stringResource(R.string.editor_markdown_hint)) }
    }
  }

  val contentLocked = dev.pampa.pampanotes.security.LocalPersonalContentLocked.current
  FluidVersionChoiceSheet(
    choice = if (contentLocked) null else versionChoice,
    onDecision = { decision -> onResolveConflict(decision) { resolvingConflict = false } },
    onDismissRequest = { resolvingConflict = false },
    source = resolveSource,
    labels = FluidVersionLabels.of(fluidLanguage()),
  )
}

/** Wave B · I tag di prova dell'editor. */
const val EDITOR_TITLE_TAG = "editor-title"
const val EDITOR_BODY_TAG = "editor-body"

/** Wave B · Il titolo dopo una modifica: una riga sola, e se c'era un a capo il cursore passa al corpo. */
internal data class TitleEdit(val title: String, val moveToBody: Boolean)

/**
 * Wave B · Il titolo va a capo da se' (fino a tre righe) ma resta **una riga** di testo: un Invio della tastiera, o un
 * incolla su piu' righe, non deve finire nel titolo — nel Markdown esportato e nel nome dei file un `\n` rompe tutto.
 * Gli a capo in fondo (l'Invio appena battuto) se ne vanno, quelli in mezzo diventano uno spazio, i `\r` spariscono.
 * Pura.
 */
internal fun documentTitleEdit(raw: String): TitleEdit {
  if ('\n' !in raw && '\r' !in raw) return TitleEdit(raw, moveToBody = false)
  val cleaned = raw.replace("\r", "").trimEnd('\n').replace("\n", " ")
  return TitleEdit(cleaned, moveToBody = true)
}

/**
 * Wave B · Il titolo come in un documento: grande, senza bordo ne' etichetta sopra, il segnaposto «Titolo» finche' e'
 * vuoto. Per TalkBack il campo ha il suo nome («Titolo»), anche quando il segnaposto non si vede piu'. Invio e «Avanti»
 * portano al corpo ([onNext]); nel titolo non entra mai un a capo ([documentTitleEdit]).
 */
@Composable
internal fun DocumentTitleField(title: String, onTitleChange: (String) -> Unit, onNext: () -> Unit) {
  val label = stringResource(R.string.editor_note_title)
  val style = MaterialTheme.typography.headlineMedium.copy(color = MaterialTheme.colorScheme.onSurface)
  // Il valore col cursore vive qui, come quello del corpo: cosi' ogni Invio arriva a `onValueChange`, anche il secondo
  // nello stesso punto (con il campo a stringa l'eco uguale all'ultima non arrivava, e il cursore restava nel titolo).
  var value by remember { mutableStateOf(TextFieldValue(title, TextRange(title.length))) }
  var known by remember { mutableStateOf(title) }
  if (title != known) {
    known = title
    if (value.text != title) value = TextFieldValue(title, TextRange(title.length))
  }
  BasicTextField(
    value = value,
    onValueChange = { next ->
      val edit = documentTitleEdit(next.text)
      value = if (edit.moveToBody) {
        TextFieldValue(edit.title, TextRange(next.selection.start.coerceIn(0, edit.title.length)))
      } else {
        next
      }
      if (edit.title != known) {
        known = edit.title
        onTitleChange(edit.title)
      }
      if (edit.moveToBody) onNext()
    },
    textStyle = style,
    singleLine = false,
    maxLines = 3,
    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
    keyboardActions = KeyboardActions(onNext = { onNext() }),
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 4.dp, vertical = 8.dp)
      .semantics { contentDescription = label }
      .testTag(EDITOR_TITLE_TAG),
    decorationBox = { inner ->
      Box {
        if (value.text.isEmpty()) {
          Text(text = label, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        inner()
      }
    },
  )
}

/** Un segno Markdown, la sua icona e il suo nome, e cosa fa al testo dal cursore in poi. */
internal class MarkdownTool(val id: String, val icon: ImageVector, val label: String, val apply: (TextFieldValue) -> TextFieldValue)

/**
 * I segni che servono davvero mentre si sistema un testo importato. Quelli di riga (titolo, elenco, citazione) vanno a
 * inizio riga e si tolgono con un secondo tocco; quelli di parola (grassetto, codice) avvolgono la selezione. Il testo
 * resta Markdown: `## `, `- `, `**`, `> `, `` ` ``.
 */
@Composable
internal fun markdownTools(): List<MarkdownTool> {
  val heading = stringResource(R.string.editor_tool_heading)
  val bold = stringResource(R.string.editor_tool_bold)
  val list = stringResource(R.string.editor_tool_list)
  val quote = stringResource(R.string.editor_tool_quote)
  val code = stringResource(R.string.editor_tool_code)
  return remember(heading, bold, list, quote, code) {
    listOf(
      MarkdownTool("heading", Icons.Rounded.Title, heading) { FluidTextEdit.toggleLinePrefix(it, "## ") },
      MarkdownTool("bold", FluidIcons.FormatBold, bold) { FluidTextEdit.wrap(it, "**") },
      MarkdownTool("list", FluidIcons.FormatListBulleted, list) { FluidTextEdit.toggleLinePrefix(it, "- ") },
      MarkdownTool("quote", FluidIcons.FormatQuote, quote) { FluidTextEdit.toggleLinePrefix(it, "> ") },
      MarkdownTool("code", FluidIcons.Code, code) { FluidTextEdit.wrap(it, "`") },
    )
  }
}

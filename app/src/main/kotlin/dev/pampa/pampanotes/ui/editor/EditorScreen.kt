package dev.pampa.pampanotes.ui.editor

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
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
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButtonGroup
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButtonGroupItem
import dev.antigravity.fluidengine.ui.fluid.FluidGlassTabs
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidPressGrip
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidTextEdit
import dev.antigravity.fluidengine.ui.fluid.FluidTextField
import dev.antigravity.fluidengine.ui.fluid.FluidTransitionSource
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.antigravity.fluidengine.ui.fluid.fluidTransitionSource
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassNamespace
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
    item {
      FluidTextField(
        value = title,
        onValueChange = onTitleChange,
        label = stringResource(R.string.editor_note_title),
        modifier = Modifier.fillMaxWidth(),
      )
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
        MarkdownToolbar(onEdit = { edit -> updateBody(edit(bodyValue)) })
      }
      item {
        FluidTextField(
          value = bodyValue,
          onValueChange = updateBody,
          placeholder = stringResource(R.string.editor_body_placeholder),
          singleLine = false,
          minLines = 16,
          showClearButton = false,
          modifier = Modifier.fillMaxWidth().heightIn(min = 320.dp),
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

/** Un segno Markdown e cosa fa al testo, dal cursore in poi. */
private class MarkdownTool(val label: String, val apply: (TextFieldValue) -> TextFieldValue)

/**
 * I cinque segni che servono davvero mentre si sistema un testo importato. Quelli di riga (titolo,
 * elenco, citazione) vanno a inizio riga e si tolgono con un secondo tocco; quelli di parola
 * (grassetto, codice) avvolgono la selezione.
 */
private val markdownTools = listOf(
  MarkdownTool("##") { FluidTextEdit.toggleLinePrefix(it, "## ") },
  MarkdownTool("-") { FluidTextEdit.toggleLinePrefix(it, "- ") },
  MarkdownTool("**") { FluidTextEdit.wrap(it, "**") },
  MarkdownTool(">") { FluidTextEdit.toggleLinePrefix(it, "> ") },
  MarkdownTool("`") { FluidTextEdit.wrap(it, "`") },
)

@Composable
private fun MarkdownToolbar(onEdit: ((TextFieldValue) -> TextFieldValue) -> Unit) {
  val scroll = rememberScrollState()
  Box(modifier = Modifier.fillMaxWidth().horizontalScroll(scroll)) {
    FluidGlassButtonGroup {
      markdownTools.forEach { tool ->
        FluidGlassButtonGroupItem(
          text = tool.label,
          onClick = { onEdit(tool.apply) },
          grip = FluidPressGrip.YieldsToScroll,
        )
      }
    }
  }
}

package dev.pampa.pampanotes.quaderno.editor

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.Close
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import java.text.Normalizer

// NotebookDocument checks both bounds on NoteInfo, in UTF-16 code units for each string.
private const val MaxTags = 256
private const val MaxTagLength = 256

private data class TagEntry(val name: String? = null, @get:StringRes val error: Int? = null)

private fun String.tagName() = Normalizer.normalize(trim(), Normalizer.Form.NFC)

private fun TextFieldValue.entry(existing: List<String>): TagEntry {
  if (existing.size >= MaxTags) return TagEntry(error = R.string.qn_tags_full)
  if (composition != null) return TagEntry()
  // Check before trimming so a pasted line ending cannot silently disappear.
  if (text.any { it in "\r\n\u000B\u000C\u0085\u2028\u2029" }) return TagEntry(error = R.string.qn_tags_line)
  val trimmed = text.trim()
  if (trimmed.isEmpty()) return TagEntry()
  if (trimmed.length > MaxTagLength) return TagEntry(error = R.string.qn_tags_long)
  if (!Charsets.UTF_8.newEncoder().canEncode(trimmed)) return TagEntry(error = R.string.qn_tags_incomplete)
  val name = trimmed.tagName()
  return when {
    name.length > MaxTagLength -> TagEntry(error = R.string.qn_tags_long)
    existing.any { it.equals(name, ignoreCase = true) } -> TagEntry(error = R.string.qn_tags_duplicate)
    else -> TagEntry(name)
  }
}

@Composable
internal fun NotebookTags(
  tags: Set<String>,
  add: (String) -> Unit,
  remove: (String) -> Unit,
  close: () -> Unit,
  suggestions: List<String> = emptyList(),
) {
  val title = stringResource(R.string.qn_tags)
  FluidGlassSheet(visible = true, onDismissRequest = close, paneTitle = title, content = editorSheetContent {
    val names = tags.toList()
    val existing = remember(names) { names.map { it.tagName() } }
    var draft by remember { mutableStateOf(TextFieldValue()) }
    val entry by remember(existing) { derivedStateOf { draft.entry(existing) } }
    val focus = remember { FocusRequester() }
    val closeFocus = remember { FocusRequester() }
    fun submit() {
      val name = entry.name ?: return
      // Consume once, even if a second IME action arrives before the next frame.
      draft = TextFieldValue()
      focus.requestFocus()
      add(name)
    }

    var firstFocus by remember { mutableStateOf(true) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
      // A keyboard in landscape can leave less room than a fixed title and
      // footer together. Keep the same list and focus as the viewport shrinks.
      val narrowHeight = maxHeight < 240.dp
      FluidSheetScaffold(
        title = title,
        modifier = Modifier.dismissPageSheetOnEscape(close),
        scrollable = false,
        insetBottom = false,
        contentPadding = if (narrowHeight) PaddingValues(horizontal = FluidSheetScaffoldDefaults.BodyGap)
          else FluidSheetScaffoldDefaults.ContentPadding,
        actions = if (narrowHeight) null else ({
          FluidButton(stringResource(R.string.qn_close), close, Modifier.focusRequester(closeFocus),
            style = FluidButtonStyle.Plain, fillWidth = true)
        }),
      ) {
        Row(Modifier.fillMaxSize()) {
          // Neither the draft nor item keys containing tag names belong in saved instance state.
          CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
            LazyColumn(Modifier.weight(1f).fillMaxHeight()) {
              item {
                if (firstFocus) LaunchedEffect(focus) {
                  focus.requestFocus()
                  firstFocus = false
                }
                val problem = when (val error = entry.error) {
                  null -> null
                  R.string.qn_tags_full -> stringResource(error, MaxTags)
                  else -> stringResource(error)
                }
                val gap = FluidSheetScaffoldDefaults.BodyGap
                Column(Modifier.padding(bottom = gap), verticalArrangement = Arrangement.spacedBy(gap)) {
                  FluidTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.focusRequester(focus).semantics {
                      if (problem != null) {
                        error(problem)
                        liveRegion = LiveRegionMode.Polite
                      }
                    },
                    label = stringResource(R.string.qn_tags_new),
                    minHeight = FluidMetrics.TouchTarget,
                    isError = problem != null,
                    supportingText = problem,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, autoCorrectEnabled = false),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                  )
                  FluidButton(stringResource(R.string.qn_tags_add), ::submit, enabled = entry.name != null,
                    fillWidth = true, grip = FluidPressGrip.YieldsToScroll)
                  val query = draft.text.trim()
                  val matchingSuggestions = remember(suggestions, existing, query) {
                    suggestions.asSequence()
                      .filter { candidate ->
                        val norm = candidate.tagName()
                        norm !in existing && (query.isEmpty() || candidate.contains(query, ignoreCase = true))
                      }
                      .take(12)
                      .toList()
                  }
                  if (matchingSuggestions.isNotEmpty() && existing.size < MaxTags) {
                    Text(
                      text = stringResource(R.string.qlottoe_tags_suggestions),
                      style = MaterialTheme.typography.labelMedium,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(
                      modifier = Modifier.fillMaxWidth(),
                      horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
                      verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing / 2),
                    ) {
                      for (suggested in matchingSuggestions) {
                        FluidChip(
                          label = suggested,
                          selected = false,
                          onClick = {
                            draft = TextFieldValue()
                            add(suggested)
                          },
                        )
                      }
                    }
                  }
                }
              }
              fluidGroupedItems(names, key = { it }, animateItems = false) { tag ->
                TagRow(tag, closeFocus, remove)
              }
            }
          }
          if (narrowHeight) FluidBarAction(FluidIcons.Close, stringResource(R.string.qn_close),
            close, Modifier.focusRequester(closeFocus))
        }
      }
    }
  })
}

@Composable
private fun TagRow(tag: String, closeFocus: FocusRequester, remove: (String) -> Unit) {
  FluidListRow(
    title = tag,
    subtitle = "",
    trailingAlignment = Alignment.Top,
    badge = {
      var focused by remember { mutableStateOf(false) }
      Box(
        Modifier.size(FluidMetrics.TouchTarget)
          .onFocusChanged { focused = it.isFocused }
          .fluidPressable(
            onClick = {
              // Keep Escape and Tab inside the sheet when the focused row disappears.
              if (focused) closeFocus.requestFocus()
              remove(tag)
            },
            role = Role.Button,
            grip = FluidPressGrip.YieldsToScroll,
            focusShape = FluidCapsuleShape,
          ),
        contentAlignment = Alignment.Center,
      ) {
        Icon(FluidIcons.Close, stringResource(R.string.qn_tags_remove, tag))
      }
    },
  )
}

package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.*
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Composable
internal fun NotebookFindPanel(
  note: NotebookDocument,
  session: NotebookSession,
  visible: Boolean,
  close: () -> Unit,
  jump: (TextMatch) -> Unit,
) {
  val title = stringResource(R.string.qn_find)
  FluidGlassModalPortal(visible = visible, onDismissRequest = close,
    presentation = FluidGlassModalPresentation.Sheet, paneTitle = title) {
    var query by rememberSaveable { mutableStateOf("") }
    var replacement by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable(query) { mutableIntStateOf(0) }
    var changed by remember(query) { mutableStateOf(false) }
    var result by remember(query, note.pages) { mutableStateOf<MatchSet?>(null) }
    LaunchedEffect(query, note.pages) {
      if (query.isNotEmpty()) {
        result = withContext(Dispatchers.Default) {
          val job = currentCoroutineContext()
          note.findTyped(query) { job.ensureActive() }
        }
      }
    }
    val found = result?.matches.orEmpty()
    val index = selected.coerceAtMost(found.lastIndex)
    val hit = found.getOrNull(index)
    FluidSheetScaffold(title = title) {
      FluidTextField(
        value = query, onValueChange = { if (it.length <= 512) query = it },
        label = stringResource(R.string.qn_find_term), modifier = Modifier.fillMaxWidth(),
      )
      if (changed) Text(stringResource(R.string.qn_find_changed), color = MaterialTheme.colorScheme.error)
      if (query.isNotEmpty() && result == null) Text(stringResource(R.string.qn_working))
      if (result != null && found.isEmpty()) Text(stringResource(R.string.qn_find_empty))
      if (hit != null) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
          Text(stringResource(R.string.qn_find_count, index + 1, found.size, hit.index + 1),
            style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
          FluidBarAction(FluidIcons.ChevronLeft, stringResource(R.string.qn_find_prev),
            { selected = (index + found.size - 1) % found.size }, enabled = found.size > 1)
          FluidBarAction(FluidIcons.ChevronRight, stringResource(R.string.qn_find_next),
            { selected = (index + 1) % found.size }, enabled = found.size > 1)
        }
        Text(hit.snippet, style = MaterialTheme.typography.bodyMedium)
        FluidButton(stringResource(R.string.qn_find_show), { jump(hit) }, fillWidth = true)
        FluidTextField(
          value = replacement, onValueChange = { if (it.length <= 512) replacement = it },
          label = stringResource(R.string.qn_find_replacement), modifier = Modifier.fillMaxWidth(),
        )
        FluidButton(stringResource(R.string.qn_find_replace), {
          changed = !session.replaceTyped(listOf(hit), replacement)
        }, style = FluidButtonStyle.Tinted, fillWidth = true)
        if (result?.truncated == true) {
          Text(stringResource(R.string.qn_find_more), style = MaterialTheme.typography.bodySmall)
        } else if (found.size > 1) {
          FluidButton(stringResource(R.string.qn_find_replace_all, found.size), {
            changed = !session.replaceTyped(found, replacement)
            if (!changed) close()
          }, style = FluidButtonStyle.Tinted, fillWidth = true)
        }
      }
      FluidButton(stringResource(R.string.qn_close), close, style = FluidButtonStyle.Plain, fillWidth = true)
    }
  }
}

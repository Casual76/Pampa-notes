package dev.pampa.pampanotes.quaderno

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.ArrowDownward
import dev.antigravity.fluidengine.ui.fluid.icons.ArrowUpward
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import kotlinx.coroutines.launch

@Composable
internal fun DeliveryOrder(
  ids: List<String>,
  notes: List<NoteInfo>,
  cancel: () -> Unit,
  save: (List<String>) -> Unit,
) {
  val title = stringResource(R.string.qn_merge_order)
  val names = remember(notes) { notes.associate { it.id to it.title } }
  var order by rememberSaveable(ids) { mutableStateOf<List<String>>(ids.toList()) }
  val list = rememberLazyListState()
  val scope = rememberCoroutineScope()
  fun move(from: Int, to: Int) {
    if (from !in order.indices || to !in order.indices) return
    order = ArrayList(order).apply { add(to, removeAt(from)) }
    val visible = list.layoutInfo.visibleItemsInfo
    if (visible.none { it.index == to }) scope.launch { list.scrollToItem(to) }
  }
  FluidGlassModalPortal(visible = true, onDismissRequest = cancel,
    presentation = FluidGlassModalPresentation.Sheet, paneTitle = title) {
    FluidSheetScaffold(title = title, scrollable = false) {
      LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), state = list) {
        itemsIndexed(order, key = { _, id -> id }) { index, id ->
          val name = names[id]?.takeIf { it.isNotBlank() } ?: stringResource(R.string.note_untitled)
          Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("${index + 1}  $name", modifier = Modifier.weight(1f),
              style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            FluidBarAction(FluidIcons.ArrowUpward, stringResource(R.string.qn_merge_up, name),
              { move(index, index - 1) }, enabled = index > 0)
            FluidBarAction(FluidIcons.ArrowDownward, stringResource(R.string.qn_merge_down, name),
              { move(index, index + 1) }, enabled = index < order.lastIndex)
          }
        }
      }
      FluidButton(stringResource(R.string.qn_merge_save), { save(order) }, fillWidth = true)
      FluidButton(stringResource(R.string.qn_cancel), cancel, fillWidth = true, style = FluidButtonStyle.Plain)
    }
  }
}

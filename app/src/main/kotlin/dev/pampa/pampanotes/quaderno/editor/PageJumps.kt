package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import dev.antigravity.fluidengine.ui.fluid.FluidTextField
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.EditingState
import kotlin.math.abs

/** Lotto DA · Fewer pages than this are turned back one by one. */
internal const val LONG_JUMP = 5
/** Up to here the pages are all in sight, and nobody needs their number. */
internal const val FEW_PAGES = 10

/**
 * Lotto DA · Where one was before a long jump. «Page 214», says the teacher; the theorem is on page 18; and then back to 214, which nobody
 * remembers. It is offered until one is there again, or leaves the note.
 */
@Stable
internal class WayBack {
  var page by mutableStateOf<String?>(null)
    private set
  private var steps = -1L

  /** From the page which is open in [from] to the one at [to]. */
  fun jumped(from: EditingState, to: Int) {
    if (to !in from.document.pages.indices || abs(to - from.index) < LONG_JUMP) return
    // Going back is not leaving: otherwise the two places would offer each other for ever.
    if (from.document.pages[to].id == page) return
    // Whoever looks for something in more than one place wants to go back to where the work was, not to the last place.
    val looking = steps == from.steps && from.document.pages.any { it.id == page }
    if (!looking) page = from.page.id
    steps = from.steps
  }

  /** The open page is now [id]. */
  fun reached(id: String) {
    if (id == page) page = null
  }

  /** Where it is now: the pages can have been moved, or that one thrown away. */
  fun place(state: EditingState): Int? =
    page?.let { id -> state.document.pages.indexOfFirst { it.id == id } }?.takeIf { it >= 0 && it != state.index }
}

/**
 * Lotto DA · The number of a page of a long note, on the keys for numbers. [room] changes when the keyboard leaves less of it
 * to a sheet that scrolls: the number being written is brought back in sight.
 */
@Composable
internal fun GoToPage(count: Int, room: Dp? = null, modifier: Modifier = Modifier, go: (Int) -> Unit) {
  val sight = remember { BringIntoViewRequester() }
  var writing by remember { mutableStateOf(false) }
  LaunchedEffect(room, writing) {
    if (room == null || !writing) return@LaunchedEffect
    // The new height is laid out first: before, it would go to where the number was.
    withFrameNanos { }
    sight.bringIntoView()
  }
  var typed by rememberSaveable { mutableStateOf("") }
  var refused by rememberSaveable { mutableStateOf(false) }
  var refusals by remember { mutableIntStateOf(0) }
  val range = stringResource(R.string.qlottoda_range, count)
  FluidTextField(
    value = typed,
    onValueChange = { value ->
      // The label of a page can be pasted whole.
      typed = value.filter(Char::isDigit).take(6)
      refused = false
    },
    modifier = modifier.fillMaxWidth().bringIntoViewRequester(sight).onFocusChanged { writing = it.hasFocus }.testTag("qpage:goto").semantics { if (refused) { error(range); liveRegion = LiveRegionMode.Polite } },
    label = stringResource(R.string.qlottoda_go),
    isError = refused,
    supportingText = if (refused) range else null,
    errorTrigger = refusals,
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
    keyboardActions = KeyboardActions(onGo = {
      val page = typed.toIntOrNull() ?: return@KeyboardActions
      if (page in 1..count) go(page - 1) else {
        refused = true
        refusals++
      }
    }),
  )
}

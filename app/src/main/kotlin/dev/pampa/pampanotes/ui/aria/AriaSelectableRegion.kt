package dev.pampa.pampanotes.ui.aria

import android.content.ClipboardManager
import android.os.SystemClock
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuSession
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.foundation.text.contextmenu.modifier.filterTextContextMenuComponents
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaStage
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaState
import kotlinx.coroutines.flow.drop

/**
 * Wave C · La selezione **vera** del testo per «Chiedi ad Aria».
 *
 * Il testo di una nota (e la trascrizione ripulita) e' Markdown dell'engine dentro un `SelectionContainer`, che non dice
 * a nessuno cosa e' selezionato. Il menu della selezione (`Copia`, `Seleziona tutto`…) invece si', a chi lo chiede: qui
 * si aggiunge la voce «Chiedi ad Aria» e, toccata, si usa la `Copia` del menu verso un appunti **di Pampa Notes**
 * ([AriaCapturingClipboard]) invece di quelli di sistema: cosi' Aria riceve esattamente il testo scelto, e gli appunti
 * del telefono restano come erano. Senza quel tocco [text] e' null e `AiAssistPage.selection` resta vuota: la pagina
 * passa solo cio' che e' in vista, mai il testo intero come se fosse stato scelto.
 *
 * Il «Copia» normale continua ad andare negli appunti di sistema: la cattura vale solo se [arm] e' appena stata chiamata
 * (una finestra di [ARM_WINDOW_MS]), e una volta sola.
 */
@Stable
class AriaSelectionCapture(private val clock: () -> Long = SystemClock::uptimeMillis) {
  /** La selezione presa con «Chiedi ad Aria», pulita ([AriaSelection.clean]); null senza. */
  var text: String? by mutableStateOf(null)
    private set

  /** La «Copia» del menu della selezione aperto adesso (la registra il filtro del menu). */
  internal var copyAction: ((TextContextMenuSession) -> Unit)? = null

  private var armedAt: Long = NOT_ARMED

  /** Nuova costruzione del menu: dimentica una `Copia` di un menu precedente. */
  internal fun resetMenuBuild() {
    copyAction = null
  }

  /** La prossima scrittura negli appunti, entro [ARM_WINDOW_MS], e' la selezione per Aria. */
  fun arm() {
    armedAt = clock()
  }

  /** Chiude subito la finestra di cattura (es. se `copy(session)` esce senza scrivere nulla). */
  internal fun disarm() {
    armedAt = NOT_ARMED
  }

  /**
   * Offre ad Aria un testo in arrivo negli appunti. Vero se era la selezione attesa (allora **non** va negli appunti di
   * sistema), falso per una copia normale.
   */
  fun offerText(raw: String?): Boolean {
    val armed = armedAt
    if (armed == NOT_ARMED) return false
    armedAt = NOT_ARMED
    if (clock() - armed > ARM_WINDOW_MS) return false
    text = AriaSelection.clean(raw)
    return true
  }

  internal fun offer(entry: ClipEntry?): Boolean {
    if (armedAt == NOT_ARMED) return false
    val data = entry?.clipData
    val raw = if (data != null && data.itemCount > 0) data.getItemAt(0)?.text?.toString() else null
    return offerText(raw)
  }

  /** Aria si chiude, o la selezione non vale piu': si dimentica. */
  fun clear() {
    text = null
    armedAt = NOT_ARMED
  }

  companion object {
    const val ARM_WINDOW_MS = 2_000L
    private const val NOT_ARMED = Long.MIN_VALUE
  }
}

/** Gli appunti dentro una [AriaSelectableRegion]: tutto passa a quelli veri, tranne la selezione chiesta da Aria. */
internal class AriaCapturingClipboard(
  private val delegate: Clipboard,
  private val capture: AriaSelectionCapture,
) : Clipboard {
  override suspend fun getClipEntry(): ClipEntry? = delegate.getClipEntry()

  override suspend fun setClipEntry(clipEntry: ClipEntry?) {
    if (!capture.offer(clipEntry)) delegate.setClipEntry(clipEntry)
  }

  override val nativeClipboard: ClipboardManager
    get() = delegate.nativeClipboard
}

/** La chiave della voce «Chiedi ad Aria» nel menu della selezione. */
private object AriaMenuKey

/**
 * Un testo selezionabile da cui si puo' «Chiedere ad Aria»: [label] e' la voce del menu della selezione (le parole
 * dell'engine, `FluidAskAriaStrings.ask`), [onAsk] apre Aria. La selezione arriva in [capture] subito dopo.
 */
@Composable
fun AriaSelectableRegion(
  capture: AriaSelectionCapture,
  label: String,
  onAsk: () -> Unit,
  modifier: Modifier = Modifier,
  content: @Composable () -> Unit,
) {
  val outer = LocalClipboard.current
  val clipboard = remember(outer, capture) { AriaCapturingClipboard(outer, capture) }
  val latestAsk by rememberUpdatedState(onAsk)
  val askAria: (TextContextMenuSession) -> Unit = remember(capture) {
    { session ->
      val copy = capture.copyAction
      if (copy != null) {
        capture.arm()
        try {
          copy(session)
        } finally {
          capture.disarm()
        }
      }
      session.close()
      latestAsk()
    }
  }
  val keepCopy: (androidx.compose.foundation.text.contextmenu.data.TextContextMenuComponent) -> Boolean = remember(capture) {
    { component ->
      if (component is TextContextMenuItem && component.key == TextContextMenuKeys.CopyKey) {
        capture.copyAction = component.onClick
      }
      if (component is TextContextMenuItem && component.key == AriaMenuKey) {
        return@remember capture.copyAction != null
      }
      true
    }
  }
  Box(
    modifier
      .appendTextContextMenuComponents {
        capture.resetMenuBuild()
        item(key = AriaMenuKey, label = label, onClick = askAria)
      }
      .filterTextContextMenuComponents(keepCopy),
  ) {
    CompositionLocalProvider(LocalClipboard provides clipboard) {
      content()
    }
  }
}

/**
 * La selezione per Aria di una pagina: si dimentica quando Aria si chiude (inclusa la chiusura del motivo di
 * indisponibilita'), cosi' una domanda dopo non porta con se' un testo scelto per quella prima.
 */
@Composable
fun rememberAriaSelectionCapture(aria: FluidAskAriaState): AriaSelectionCapture {
  val capture = remember { AriaSelectionCapture() }
  LaunchedEffect(aria, capture) {
    snapshotFlow { aria.isOpen || aria.showsWhy }.drop(1).collect { active -> if (!active) capture.clear() }
  }
  return capture
}

/** «Chiedi ad Aria» dal menu della selezione: apre Aria se e' chiusa (con la goccia spenta mostra il perche'). */
fun FluidAskAriaState.openForSelection() {
  if (stage == FluidAskAriaStage.Closed) onHome()
}

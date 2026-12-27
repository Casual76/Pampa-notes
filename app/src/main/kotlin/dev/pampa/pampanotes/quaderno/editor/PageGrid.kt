package dev.pampa.pampanotes.quaderno.editor

import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.antigravity.fluidengine.ui.fluid.ContinuousCornerShape
import dev.antigravity.fluidengine.ui.fluid.FluidColumnsDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidMetrics
import dev.antigravity.fluidengine.ui.fluid.FluidMotion
import dev.antigravity.fluidengine.ui.fluid.FluidRadius
import dev.antigravity.fluidengine.ui.fluid.FluidSelectionMark
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.fluidClip
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Star
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.isBookmarked
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * N2a · L'ordine delle pagine mentre un dito ne trascina una: la pagina segue il dito, le altre si spostano per farle
 * posto, e solo al rilascio la sessione riceve un solo spostamento (un passo di Annulla). Pura: si prova senza Compose.
 */
internal class PageDrag(ids: List<String>) {
  var order: List<String> = ids
    private set
  var dragged: String? = null
    private set
  private var from = -1

  fun start(id: String): Boolean {
    from = order.indexOf(id)
    if (from < 0) return false
    dragged = id
    return true
  }

  /** La pagina trascinata va al posto di [over]: le altre scorrono di uno. */
  fun hover(over: String): Boolean {
    val id = dragged ?: return false
    val at = order.indexOf(over)
    val now = order.indexOf(id)
    if (at < 0 || at == now) return false
    order = order.toMutableList().apply { add(at, removeAt(now)) }
    return true
  }

  /** Al rilascio: la pagina e la posizione in cui deve finire, o null se è tornata dov'era. */
  fun finish(): Pair<String, Int>? {
    val id = dragged ?: return null
    dragged = null
    val target = order.indexOf(id)
    return if (target == from) null else id to target
  }

  fun cancel(ids: List<String>) {
    dragged = null
    order = ids
  }
}

@Composable
internal fun PageGrid(
  pages: List<NotePage>,
  current: Int,
  thumbnails: PageThumbnails,
  selecting: Boolean,
  chosen: List<String>,
  /** Spostare e scegliere: in sola lettura non si offre né l'uno né l'altro. */
  editable: Boolean,
  /** Pages can be chosen: always where they can be moved, and also where they can only be given to somebody. */
  choosable: Boolean = editable,
  commandKey: Any? = null,
  onOpen: (Int) -> Unit,
  onToggle: (String) -> Unit,
  onStartSelection: (String) -> Unit,
  /** Le pagine da spostare, nel loro ordine, e la posizione della prima fra quelle che restano. */
  onMove: (Set<String>, Int) -> Unit,
  /** What stands over the grid, when the window is low: the keys take it away and back as the finger does. */
  over: OverPages? = null,
) {
  val ids = remember(pages) { pages.map { it.id } }
  val byId = remember(pages) { pages.associateBy { it.id } }
  val drag = remember(ids) { PageDrag(ids) }
  var order by remember(ids) { mutableStateOf(ids) }
  var dragged by remember(ids) { mutableStateOf<String?>(null) }
  var group by remember(ids) { mutableStateOf(emptySet<String>()) }
  var lifted by remember { mutableStateOf(IntSize.Zero) }
  var pointer by remember { mutableStateOf(Offset.Zero) }
  var grab by remember { mutableStateOf(Offset.Zero) }
  // Recensione N2a · Si apre sulla pagina mostrata, poi resta dove la porta chi scorre: spostare o eliminare cambia il
  // numero della pagina mostrata, e la griglia non deve tornarci da sola.
  val grid = rememberLazyGridState(initialFirstVisibleItemIndex = current.coerceAtLeast(0))
  val scope = rememberCoroutineScope()
  val density = LocalDensity.current
  val edge = with(density) { FluidMetrics.TouchTarget.toPx() }
  val reduced = LocalFluidMotionPolicy.current.reducedMotion
  val latestOpen by rememberUpdatedState(onOpen)
  val latestToggle by rememberUpdatedState(onToggle)
  val latestSelecting by rememberUpdatedState(selecting)
  val latestChosen by rememberUpdatedState(chosen)
  val latestStart by rememberUpdatedState(onStartSelection)
  val latestMove by rememberUpdatedState(onMove)

  fun itemAt(at: Offset): LazyGridItemInfo? = grid.layoutInfo.visibleItemsInfo.firstOrNull { info ->
    at.x >= info.offset.x && at.x < info.offset.x + info.size.width &&
      at.y >= info.offset.y && at.y < info.offset.y + info.size.height
  }

  /** La pagina trascinata prende il posto di quella sotto il dito. */
  fun hoverAt(at: Offset) {
    val id = dragged ?: return
    val over = itemAt(at)?.key as? String ?: return
    if (over != id && drag.hover(over)) order = drag.order
  }

  fun settle() {
    dragged = null
    group = emptySet()
    drag.cancel(ids)
    order = ids
  }

  // Il tocco fuori, il trascinamento dentro: nel passaggio principale chi trascina vede per primo il sollevamento
  // e sa se la pagina si è mossa (senza, si comincia a scegliere).
  val taps = Modifier.pointerInput(ids, selecting, chosen, editable, choosable, commandKey) {
    detectTapGestures(onLongPress = { at ->
      // Where nothing can be moved, holding only begins to choose.
      if (!editable && choosable) (itemAt(at)?.key as? String)?.let { latestStart(it) }
    }, onTap = { at ->
      val id = itemAt(at)?.key as? String ?: return@detectTapGestures
      val index = ids.indexOf(id)
      if (latestSelecting) latestToggle(id) else if (index >= 0) latestOpen(index)
    })
  }
  // D47 · Un trascinamento vale per la scelta con cui è cominciato: se la scelta cambia (una pagina tolta, «Fine»)
  // il gesto si ritira e la pagina torna al suo posto. Al rilascio si chiamano i comandi presi all'inizio, che il
  // chiamante rifiuta se nel frattempo qualcosa è cambiato.
  val gestures = if (!editable) taps else taps.pointerInput(ids, selecting, chosen, commandKey) {
    var moved = false
    var travel = Offset.Zero
    var scrolling: Job? = null
    var move: ((Set<String>, Int) -> Unit)? = null
    var choose: ((String) -> Unit)? = null
    detectDragGesturesAfterLongPress(
      onDragStart = { at ->
        val info = itemAt(at) ?: return@detectDragGesturesAfterLongPress
        val id = info.key as? String ?: return@detectDragGesturesAfterLongPress
        if (!drag.start(id)) return@detectDragGesturesAfterLongPress
        moved = false
        travel = Offset.Zero
        move = latestMove
        choose = latestStart
        dragged = id
        // Scegliendo, una pagina scelta porta con sé tutto il gruppo; una non scelta va da sola.
        group = if (latestSelecting && id in latestChosen) latestChosen.toSet() else setOf(id)
        lifted = info.size
        pointer = at
        grab = at - Offset(info.offset.x.toFloat(), info.offset.y.toFloat())
        // Ai bordi la griglia scorre da sola finché il dito resta lì, e il posto sotto il dito fermo si ricalcola.
        scrolling = scope.launch {
          while (isActive && dragged != null) {
            val height = grid.layoutInfo.viewportSize.height
            // A grid lower than two edges still scrolls both ways.
            val edge = minOf(edge, height / 3f)
            val step = when {
              !moved -> 0f
              pointer.y < edge -> -edge / 4
              pointer.y > height - edge -> edge / 4
              else -> 0f
            }
            if (step != 0f) {
              grid.scrollBy(step)
              hoverAt(pointer)
            }
            withFrameNanos { }
          }
        }
      },
      onDrag = { change, amount ->
        if (dragged == null) return@detectDragGesturesAfterLongPress
        change.consume()
        pointer += amount
        travel += amount
        // Un tremito sotto la soglia del tocco non è uno spostamento: rilasciando si comincia a scegliere.
        if (!moved && travel.getDistance() <= viewConfiguration.touchSlop) return@detectDragGesturesAfterLongPress
        moved = true
        hoverAt(pointer)
      },
      onDragEnd = {
        scrolling?.cancel()
        val id = dragged
        val moving = group
        val result = drag.finish()
        val landed = drag.order
        settle()
        val started = choose
        val dropped = move
        move = null
        choose = null
        when {
          id == null -> Unit
          !moved -> started?.invoke(id)
          // Il gruppo si posa dove è caduta la pagina trascinata, fra quelle che non si spostano.
          result != null -> dropped?.invoke(moving, landed.takeWhile { it != id }.count { it !in moving })
        }
      },
      onDragCancel = {
        scrolling?.cancel()
        move = null
        choose = null
        settle()
      },
    )
  }

  // TalkBack goes back to the first page without a finger, and what stands over the pages would not come back with it.
  // For everybody else it stays where the finger left it: over the pages it would cover the one about to be touched.
  val context = LocalContext.current
  val spoken = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
  val carrying by rememberUpdatedState(dragged != null)
  if (over != null) LaunchedEffect(grid, over) {
    var away = false
    snapshotFlow { grid.canScrollBackward to grid.isScrollInProgress }.collect { (below, moving) ->
      if (below) away = true else if (away && !moving) {
        away = false
        // Pages that are all in sight came back because the buttons went away, not because somebody went up.
        if (spoken?.isTouchExplorationEnabled == true && !carrying && grid.canScrollForward) over.back(arriving = true)
      }
    }
  }

  // Il foglio mette il fuoco su un vicino: la griglia lo prende, così Esc chiude e Inizio, Fine, Pagina su e giù
  // scorrono prima del primo Tab, come faceva l'elenco. Tab entra nelle pagine.
  val focus = remember { FocusRequester() }
  LaunchedEffect(focus) { focus.requestFocus() }
  val keys = Modifier.onKeyEvent { event ->
    if (event.type != KeyEventType.KeyDown || ids.isEmpty()) return@onKeyEvent false
    val height = grid.layoutInfo.viewportSize.height.toFloat()
    when (event.key) {
      Key.MoveHome -> scope.launch { over?.back(arriving = grid.canScrollBackward); grid.scrollToItem(0) }
      Key.MoveEnd -> scope.launch { over?.hide(); grid.scrollToItem(ids.lastIndex) }
      Key.PageUp -> scope.launch {
        val below = grid.canScrollBackward
        grid.scrollBy(-height)
        if (!grid.canScrollBackward) over?.back(arriving = below)
      }
      Key.PageDown -> scope.launch { grid.scrollBy(height); over?.hide() }
      else -> return@onKeyEvent false
    }
    true
  }.focusRequester(focus).focusable()
  Box(Modifier.fillMaxWidth()) {
    LazyVerticalGrid(
      columns = GridCells.Adaptive(FluidMetrics.TouchTarget * 2),
      state = grid,
      modifier = Modifier.fillMaxWidth().then(keys).then(gestures),
      horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
      verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
    ) {
      items(order, key = { it }) { id ->
        val page = byId[id] ?: return@items
        val position = order.indexOf(id)
        val held = id == dragged
        val companion = !held && dragged != null && id in group
        val placement = if (reduced || held) null else FluidMotion.standard<IntOffset>()
        PageTile(
          page = page,
          number = position + 1,
          count = order.size,
          current = position == current && dragged == null,
          selected = if (selecting) id in chosen else null,
          choosable = choosable,
          thumbnails = thumbnails,
          // Il posto della pagina sollevata resta vuoto; le compagne del gruppo si attenuano.
          modifier = Modifier
            .animateItem(fadeInSpec = null, fadeOutSpec = null, placementSpec = placement)
            .graphicsLayer { alpha = if (held) 0f else if (companion) COMPANION_ALPHA else 1f },
          onOpen = { onOpen(ids.indexOf(id)) },
          onToggle = { onToggle(id) },
          onSelect = { onStartSelection(id) },
          onEarlier = if (editable && position > 0) ({ onMove(setOf(id), position - 1) }) else null,
          onLater = if (editable && position < order.lastIndex) ({ onMove(setOf(id), position + 1) }) else null,
        )
      }
    }
    // Recensione N2a · La pagina sollevata sta sopra la griglia, fuori dagli elementi pigri: scorrendo, il suo posto
    // può uscire dallo schermo e lei resta sotto il dito. La posizione si legge nel posizionamento, non nella
    // composizione.
    val held = dragged?.let(byId::get)
    if (held != null) {
      // T16 RTL · Coordinate fisiche assolute: mai specchiate rispetto a pointer/grab LTR.
      Box(
        Modifier
          .align(AbsoluteAlignment.TopLeft)
          .absoluteOffset { IntOffset((pointer.x - grab.x).roundToInt(), (pointer.y - grab.y).roundToInt()) }
          .size(with(density) { DpSize(lifted.width.toDp(), lifted.height.toDp()) })
          .zIndex(1f)
          .graphicsLayer { shadowElevation = edge / 4 }
          .clearAndSetSemantics { },
      ) {
        TileFace(held, order.indexOf(held.id) + 1, current = false,
          selected = if (selecting) held.id in chosen else null, focused = false, thumbnails = thumbnails)
      }
    }
  }
}

@Composable
private fun PageTile(
  page: NotePage,
  number: Int,
  count: Int,
  current: Boolean,
  selected: Boolean?,
  choosable: Boolean,
  thumbnails: PageThumbnails,
  modifier: Modifier,
  onOpen: () -> Unit,
  onToggle: () -> Unit,
  onSelect: () -> Unit,
  onEarlier: (() -> Unit)?,
  onLater: (() -> Unit)?,
) {
  val label = stringResource(R.string.qn_page, number, count)
  val open = stringResource(R.string.qpage_go)
  val earlier = stringResource(R.string.qpage_move_earlier)
  val later = stringResource(R.string.qpage_move_later)
  val select = stringResource(R.string.qpage_select)
  val here = stringResource(R.string.qpage_current)
  val bookmark = stringResource(R.string.qlottoe_page_bookmark_badge)
  val marks = listOfNotNull(here.takeIf { current }, bookmark.takeIf { page.isBookmarked }).joinToString(", ")
  val interaction = remember { MutableInteractionSource() }
  val focused by interaction.collectIsFocusedAsState()
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  Box(
    modifier = modifier
      .fillMaxWidth()
      .heightIn(min = FluidMetrics.TouchTarget)
      // Recensione N2a · Da tastiera: Invio o Spazio aprono (scegliendo, segnano), Ctrl+frecce spostano.
      .onKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
        val back = if (rtl) Key.DirectionRight else Key.DirectionLeft
        val forward = if (rtl) Key.DirectionLeft else Key.DirectionRight
        val move = when {
          !event.isCtrlPressed -> null
          event.key == Key.DirectionUp || event.key == back -> onEarlier
          event.key == Key.DirectionDown || event.key == forward -> onLater
          else -> null
        }
        when {
          event.key == Key.Enter || event.key == Key.NumPadEnter || event.key == Key.Spacebar -> {
            if (selected == null) onOpen() else onToggle()
            true
          }
          move != null -> {
            move()
            true
          }
          else -> false
        }
      }
      // Prima della semantica: il fuoco resta nel nodo della pagina, che poi la dice a TalkBack.
      .focusable(interactionSource = interaction)
      .clearAndSetSemantics {
        // While choosing, the state is whether the page is chosen: the rest goes with its name.
        contentDescription = if (selected == null || marks.isEmpty()) label else "$label, $marks"
        if (selected == null) {
          if (marks.isNotEmpty()) stateDescription = marks
          role = Role.Button
          onClick(open) { onOpen(); true }
          if (choosable) onLongClick(select) { onSelect(); true }
          customActions = buildList {
            onEarlier?.let { add(CustomAccessibilityAction(earlier) { it(); true }) }
            onLater?.let { add(CustomAccessibilityAction(later) { it(); true }) }
            add(CustomAccessibilityAction(open) { onOpen(); true })
          }
        } else {
          role = Role.Checkbox
          toggleableState = ToggleableState(selected)
          this.selected = selected
          onClick { onToggle(); true }
        }
      },
  ) {
    TileFace(page, number, current, selected, focused, thumbnails)
  }
}

/** La miniatura col suo numero: quello che si vede di una pagina, nella griglia e sotto il dito. */
@Composable
private fun TileFace(
  page: NotePage,
  number: Int,
  current: Boolean,
  selected: Boolean?,
  focused: Boolean,
  thumbnails: PageThumbnails,
) {
  val shape = ContinuousCornerShape(FluidRadius.Card)
  val edge = with(LocalDensity.current) { FluidColumnsDefaults.MinCard.roundToPx() }.coerceAtMost(MAX_EDGE)
  val bitmap by produceState(thumbnails.cached(page), page) {
    // Esce dallo schermo: la composizione se ne va e il disegno si annulla con lei.
    value = try {
      thumbnails.load(page, edge)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      null
    }
  }
  Column(
    modifier = Modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing / 2),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    val strong = selected == true || current || focused
    val outline = when {
      focused -> MaterialTheme.colorScheme.onSurface
      selected == true || current -> MaterialTheme.colorScheme.primary
      else -> MaterialTheme.colorScheme.outlineVariant
    }
    Box(
      Modifier
        .fillMaxWidth()
        .aspectRatio((page.width / page.height).coerceIn(MIN_RATIO, MAX_RATIO))
        .background(MaterialTheme.colorScheme.surfaceContainerHigh, shape)
        .border(if (strong) FluidMetrics.GlassSpacing / 4 else FluidMetrics.GlassSpacing / 8, outline, shape)
        .fluidClip(shape),
    ) {
      bitmap?.let { ready ->
        Image(ready.asImageBitmap(), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
      }
      if (page.isBookmarked) {
        Icon(
          imageVector = FluidIcons.Filled.Star,
          contentDescription = stringResource(R.string.qlottoe_page_bookmark_badge),
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier
            .align(Alignment.TopStart)
            .padding(FluidMetrics.GlassSpacing / 2)
            .size(18.dp),
        )
      }
      if (selected != null) {
        FluidSelectionMark(selected = selected, onPhoto = true, contentDescription = null,
          modifier = Modifier.align(Alignment.TopEnd).padding(FluidMetrics.GlassSpacing))
      }
    }
    Text(
      text = number.toString(),
      style = MaterialTheme.typography.labelLarge,
      color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}

private const val MAX_EDGE = 256
private const val MIN_RATIO = 0.25f
private const val MAX_RATIO = 4f
/** Le altre pagine del gruppo mentre se ne trascina una. */
private const val COMPANION_ALPHA = 0.4f

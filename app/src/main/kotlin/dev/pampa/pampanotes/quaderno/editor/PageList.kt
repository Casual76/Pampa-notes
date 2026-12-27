package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.animation.core.animate
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import dev.pampa.pampanotes.core.quaderno.model.isTyped
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.input.key.*
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.EditingState
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.isBookmarked
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.snapshots.Snapshot
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** When a command was drawn: what had happened outside, to the chosen pages and to the dialogs. */
private data class PageStamp(val outside: Int, val choice: Int, val dialogs: Int)

/** A toggle names a single page. Other commands depend on the complete selection and panel. */
private enum class PageReach { Page, Sheet }

/**
 * Lifespan of one visible grid. The host can keep the outgoing controls composed while closing the sheet.
 *
 * D47 · Every command the grid composes carries the [stamp] of the moment it was drawn, and acts only if nothing it
 * depends on has happened since: a write to the caller's state or a dismissal for all of them, a change of the chosen
 * pages for the commands that act on them, a dialog opened or closed for the sheet's buttons and confirmations. A late
 * tap, a TalkBack action or a drop aimed at what the grid showed one change ago is retired, not redirected to what it
 * shows now.
 */
private class PageVisit {
  val pending = SelectionWork()
  /** The asynchronous copy or rotation in flight: a write to the caller's state cancels it before the commit. */
  @Volatile var job: Job? = null
  /** Read in composition so that our own changes redraw the commands with a new stamp. */
  private var drawn by mutableIntStateOf(0)
  /** Bumped from any thread, also by the write observer, which must not write snapshot state. */
  private val outside = AtomicInteger()
  private val choice = AtomicInteger()
  private val dialogs = AtomicInteger()
  /** The caller's state objects read by its gates. */
  @Volatile var watched: Set<Any> = emptySet()
  /** Closed and not redrawn yet: a second Escape or tap must not close a sheet the caller has already reopened. */
  @Volatile var closing = false
  var retired = false
    private set

  fun stamp(): PageStamp {
    drawn
    return PageStamp(outside.get(), choice.get(), dialogs.get())
  }

  private var seen = 0

  /** True once after each change seen from outside: the next composition starts the visit over. */
  fun movedOutside(): Boolean {
    val now = outside.get()
    if (now == seen) return false
    seen = now
    return true
  }

  fun fresh(stamp: PageStamp, reach: PageReach) = !retired && stamp.outside == outside.get() &&
    (reach == PageReach.Page || stamp.choice == choice.get()) &&
    (reach != PageReach.Sheet || stamp.dialogs == dialogs.get())

  /** The chosen pages changed: what was drawn for the old ones is out of date. */
  fun chose() {
    choice.incrementAndGet()
    job?.cancel()
    drawn++
  }

  /** A dialog opened or closed: the buttons and confirmations drawn before are out of date. */
  fun turned() {
    dialogs.incrementAndGet()
    drawn++
  }

  /** Something changed outside, possibly before any frame: retire without touching snapshot state. */
  fun revoke() {
    outside.incrementAndGet()
    job?.cancel()
  }

  /** The sheet closed itself: also redraw, in case the caller reopens it before the next frame. */
  fun dismissed() {
    revoke()
    drawn++
  }

  fun retire() {
    retired = true
    revoke()
    pending.cancel()
  }
}

/** Only a keyboard action which just replaced its own button can hand focus to its successor. */
private class PageButtonFocus {
  val target = FocusRequester()
  var focused = false
  var requested = false

  fun bind(modifier: Modifier) = modifier.focusRequester(target).onFocusChanged { focused = it.isFocused }

  fun resume() {
    if (!requested) return
    requested = false
    target.requestFocus()
  }
}

/**
 * N2a · La panoramica delle pagine: una griglia di miniature. Un tocco porta alla pagina; tenendo premuto e
 * trascinando la si sposta (un passo di Annulla); tenendo premuto senza trascinare si scelgono più pagine da eliminare,
 * duplicare (si apre la prima copia, D64) o spostare in un punto. Scegliendo, tenere premuto aggiunge una pagina e
 * trascinarne una scelta sposta tutto il gruppo. Con TalkBack ogni pagina ha «Sposta prima», «Sposta dopo» e «Vai alla
 * pagina»; da tastiera Tab arriva alle pagine, Invio o Spazio aprono, Ctrl+frecce spostano.
 *
 * D47 · [visible] e [readingOnly] sono quelli dell'ultima composizione. Chi li tiene in uno stato di Compose passi anche
 * [isOpen] e [isReadingOnly], che li leggono adesso: ogni comando li rilegge prima di agire, e una scrittura su quello
 * stato (anche chiudere e riaprire, o bloccare e sbloccare, prima del fotogramma) ritira conferme, trascinamenti e la
 * copia o la rotazione in corso prima che la sessione la registri.
 */
@Composable
internal fun PageList(
  state: EditingState,
  session: NotebookSession,
  visible: Boolean,
  media: NotebookMedia,
  readingOnly: Boolean = false,
  onNotice: (Int) -> Unit = {},
  thumbnails: PageThumbnails? = null,
  onJump: (Int) -> Unit = {},
  /** Said before the open page changes because somebody chose another one. */
  onLeave: (Int) -> Unit = {},
  isOpen: (() -> Boolean)? = null,
  isReadingOnly: (() -> Boolean)? = null,
  onSend: ((Set<String>, Boolean) -> Unit)? = null,
  onShare: ((Set<String>) -> Unit)? = null,
  close: () -> Unit,
) {
  val pages = state.document.pages
  val view = LocalView.current
  val resources = LocalResources.current
  fun refusal(ids: Set<String>) = if (session.state.value.document.pages.any { it.id in ids && it.isTyped }) R.string.qlottocd_turn_refused
    else R.string.qlottocd_turn_failed
  val title = stringResource(R.string.qn_pages)
  val context = LocalContext.current
  val missing by rememberUpdatedState(state.document.missingMedia)
  // Recensione N2a / Lotto BH · Una copia verificata di ogni PDF per griglia; `markClosed` immediato su dispose
  // e chiusura effettiva (`PdfPages.close` + delete file) sempre su `Dispatchers.IO`, mai sul main thread.
  val sources = remember(session, media) { ThumbnailSources(session.noteId, media) }
  DisposableEffect(sources) {
    onDispose {
      sources.markClosed()
      CoroutineScope(Dispatchers.IO).launch { sources.release() }
    }
  }
  val pictures = thumbnails ?: remember(sources) {
    PageThumbnails { page, edge -> renderPageThumbnail(context, page, missing, sources, edge) }
  }
  if (visible) sources.resume()
  LaunchedEffect(visible, sources) {
    if (visible) {
      sources.resume()
    } else {
      pictures.clear()
      withContext(NonCancellable + Dispatchers.IO) { sources.pause() }
    }
  }
  val visit = remember(session, visible, readingOnly) { PageVisit() }
  // Read here, so that a write to the caller's state redraws the commands even when our parameters stay the same.
  val shownOpen = visible && isOpen?.invoke() != false
  val shownReadingOnly = readingOnly || isReadingOnly?.invoke() == true
  val gateOpen by rememberUpdatedState(isOpen)
  val gateReading by rememberUpdatedState(isReadingOnly)
  SideEffect {
    // Only the caller's state, and only while the sheet is up: the gates are taken out of their holders first.
    val open = gateOpen
    val reading = gateReading
    val read = HashSet<Any>()
    if (visible && (open != null || reading != null)) Snapshot.observe(readObserver = { read += it }) {
      open?.invoke()
      reading?.invoke()
    }
    if (read != visit.watched) visit.watched = read
    visit.closing = false
    // A write observed outside cancelled the job; let the buttons show it at once instead of when the worker returns.
    if (visit.job?.isCancelled == true) visit.pending.cancel()
  }
  DisposableEffect(visit) {
    // Only while the grid is visible. Retire a pending command at the write itself, even if
    // a close and reopen come before the same frame and leave the final value unchanged.
    val writes = if (visible && (gateOpen != null || gateReading != null)) {
      Snapshot.registerGlobalWriteObserver { changed -> if (changed in visit.watched) visit.revoke() }
    } else null
    // Explicit mutable snapshots publish a set of changes instead of a global write.
    val applied = if (writes != null) Snapshot.registerApplyObserver { changes, _ ->
      if (visit.watched.any { it in changes }) visit.revoke()
    } else null
    onDispose {
      applied?.dispose()
      writes?.dispose()
      visit.retire()
    }
  }
  val editable = shownOpen && !shownReadingOnly
  /** While reading, pages can still be chosen to give them to somebody: nothing of the note changes. */
  val giving = shownOpen && shownReadingOnly && onShare != null
  var selecting by rememberSaveable(session.noteId, editable, giving) { mutableStateOf(false) }
  var chosen by rememberSaveable(session.noteId, editable, giving) { mutableStateOf(listOf<String>()) }
  SideEffect {
    // Closed and reopened, or locked and unlocked, before a frame: like the same change seen by a frame, the selection
    // starts over.
    if (visit.movedOutside() && (selecting || chosen.isNotEmpty())) {
      selecting = false
      chosen = emptyList()
      visit.chose()
    }
  }
  // These identities change even when adding and removing a page in the same frame
  // gives the same final list of ids. An old dialog must never become current again.
  val stamp = visit.stamp()
  val request = remember(visit, state.pageVersion, stamp.outside, stamp.choice) { Any() }
  val controls = remember(request, stamp.dialogs) { Any() }
  var deleting by remember(request) { mutableStateOf(false) }
  var formats by remember(request) { mutableStateOf(false) }
  var moving by remember(request) { mutableStateOf(false) }
  val work = visit.pending
  val busy = work.busy
  val scope = rememberCoroutineScope()
  LaunchedEffect(visit, pages) {
    val present = pages.mapTo(hashSetOf()) { it.id }
    if (chosen.any { it !in present }) {
      chosen = chosen.filter { it in present }
      visit.chose()
    }
  }
  fun open() = visible && gateOpen?.invoke() != false
  fun writable() = !readingOnly && gateReading?.invoke() != true
  /** The grid on screen is still the one [stamp] was drawn on, as far as [reach] goes: same pages, same open page. */
  fun current(reach: PageReach): Boolean {
    val now = session.state.value
    return open() && visit.fresh(stamp, reach) && now.pageVersion == state.pageVersion &&
      now.document.pages === pages && now.index == state.index
  }
  fun canEdit(reach: PageReach = PageReach.Sheet) = editable && writable() && current(reach)
  fun canChoose(reach: PageReach) = canEdit(reach) || giving && current(reach)
  fun onGrid() = !moving && !formats && !deleting
  fun active() = onGrid() && canEdit()
  fun leaveSelection() {
    work.cancel()
    selecting = false
    chosen = emptyList()
    visit.chose()
  }
  fun dismiss() {
    if (visit.retired || visit.closing) return
    // Retires this visit's commands. If the caller reopens before redrawing, the next composition draws fresh ones.
    visit.closing = true
    work.cancel()
    selecting = false
    chosen = emptyList()
    visit.dismissed()
    close()
  }
  val glass = rememberFluidGlassNamespace()
  fun id(name: String) = Modifier.fluidGlassId(name, glass)
  val sheetOpen = shownOpen && !moving && !formats
  FluidGlassModalPortal(visible = sheetOpen, onDismissRequest = ::dismiss,
    presentation = FluidGlassModalPresentation.Sheet, paneTitle = title) {
    val heading = if ((editable || giving) && selecting) pluralStringResource(R.plurals.qpage_selected, chosen.size, chosen.size) else title
    val numbered = pages.size > FEW_PAGES && !selecting
    // It lives as long as the sheet is on screen: while it goes down nothing jumps back.
    val over = remember(numbered) { OverPages() }
    fun goTo(at: Int) {
      if (!session.closed && onGrid() && current(PageReach.Sheet)) {
        onLeave(at)
        session.showPage(at)
        onJump(at)
        dismiss()
      }
    }
    FluidSheetScaffold(title = heading, modifier = Modifier.dismissPageSheetOnEscape(::dismiss), scrollable = false) { PagesRoom(over, numbered, {
      // Scegliendo le pagine «Duplica» e l'ultimo tasto restano gli stessi vetri; gli altri vi rientrano o ne nascono.
      if (giving && onShare != null) FluidGlassContainer(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing, Alignment.CenterHorizontally)) {
          if (selecting) FluidBarAction(FluidIcons.Share, stringResource(R.string.qlottoby_share), {
            if (onGrid() && canChoose(PageReach.Sheet) && chosen.isNotEmpty()) {
              val pages = chosen.toSet()
              dismiss()
              onShare(pages)
            }
          }, id("give"), enabled = chosen.isNotEmpty())
          FluidBarAction(if (selecting) FluidIcons.Check else FluidIcons.CheckCircle,
            stringResource(if (selecting) R.string.qpage_done else R.string.qpage_select), {
              if (onGrid() && canChoose(PageReach.Sheet)) {
                if (selecting) leaveSelection() else {
                  selecting = true
                  chosen = listOf(state.page.id)
                  visit.chose()
                }
              }
            }, id("choose"))
        }
      }
      if (editable) FluidGlassContainer(Modifier.fillMaxWidth()) {
        // What these buttons were drawn for. A late press acts on this, or not at all.
        val many = selecting
        val requested = if (many) chosen.toSet() else setOf(state.page.id)
        val page = state.page
        val index = state.index
        val elsewhere = selecting && (onSend != null || onShare != null || pages.any { it.pdf != null })
        val count = if (elsewhere) 5 else if (selecting) 4 else 6
        val bookmarkFocus = remember(visit, index) { PageButtonFocus() }
        val selectFocus = remember(visit, index) { PageButtonFocus() }
        Row(
          Modifier.fillMaxWidth().wrapContentWidth()
            .widthIn(max = FluidMetrics.TouchTarget * count + FluidMetrics.GlassSpacing * (count - 1)).fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          // Keep the glass ids for R38, but retire already pressed controls and the old
          // semantics callbacks when their target or dialog changes.
          key(controls) {
            if (!selecting) {
              FluidBarAction(FluidIcons.Add, stringResource(R.string.qn_add_page), {
                if (active()) {
                  work.cancel()
                  visit.turned()
                  formats = true
                }
              }, id("add"))
              FluidBarAction(FluidIcons.ArrowUpward, stringResource(R.string.qlottoe_page_insert_before), {
                if (!active()) return@FluidBarAction
                work.cancel()
                if (session.insertPageBefore(index)) {
                  onJump(index)
                  dismiss()
                }
              }, id("before"))
            }
            FluidBarAction(FluidIcons.ContentCopy,
              stringResource(if (selecting) R.string.qpage_duplicate else R.string.qlottoe_page_duplicate_current), {
                if (!active() || work.busy) return@FluidBarAction
                visit.job = work.transfer(scope, requested, { targets ->
                  if (!active()) false
                  else if (many) session.duplicatePagesAsync(targets.toList())
                  else session.duplicatePageAsync(page)
                }) { done ->
                  // D64 · The first copy becomes the active page.
                  if (done) dismiss() else if (active()) onNotice(R.string.qn_page_duplicate_refused)
                }
              }, id("duplicate"), enabled = !busy && (!selecting || chosen.isNotEmpty()))
            if (!selecting) {
              FluidBarAction(FluidIcons.RotateRight, stringResource(R.string.qlottoe_page_rotate), {
                if (!active() || work.busy) return@FluidBarAction
                visit.job = work.transfer(scope, setOf(page.id), {
                  // Of a PDF the page itself turns, with all that is on it: of paper only its shape.
                  active() && if (page.pdf != null) session.turnPdfPagesAsync(it) else session.rotatePageAsync(index, page)
                }) { rotated ->
                  // Done, it is seen: there is nothing to say, but to who does not see it.
                  if (rotated) view.announceForAccessibility(resources.getQuantityString(R.plurals.qlottocd_turned, 1, 1))
                  else if (active()) onNotice(if (page.pdf == null) R.string.qlottoz_page_rotate_blocked else refusal(setOf(page.id)))
                }
              }, id("rotate"), enabled = !busy && (page.pdf != null || page.width != page.height))
              FluidBarAction(
                if (page.isBookmarked) FluidIcons.Filled.Star else FluidIcons.Star,
                stringResource(if (page.isBookmarked) R.string.qlottoe_page_bookmark_remove else R.string.qlottoe_page_bookmark_add),
                {
                  if (!active()) return@FluidBarAction
                  work.cancel()
                  val willBookmark = !page.isBookmarked
                  if (session.setPageBookmark(index, willBookmark)) {
                    bookmarkFocus.requested = bookmarkFocus.focused
                    onNotice(if (willBookmark) R.string.qlottoe_page_bookmarked_notice else R.string.qlottoe_page_bookmark_removed_notice)
                  }
                },
                bookmarkFocus.bind(id("bookmark")),
              )
              LaunchedEffect(controls) { bookmarkFocus.resume() }
            } else {
              FluidBarAction(FluidIcons.DriveFileMove, stringResource(R.string.qpage_move), {
                if (active()) {
                  work.cancel()
                  visit.turned()
                  moving = true
                }
              }, id("move"), enabled = chosen.isNotEmpty() && chosen.size < pages.size)
              FluidBarAction(FluidIcons.Delete, stringResource(R.string.qpage_delete), {
                if (active()) {
                  work.cancel()
                  visit.turned()
                  deleting = true
                }
              }, id("delete"), enabled = chosen.isNotEmpty() && chosen.size < pages.size)
              if (elsewhere) {
                val words = listOf(R.string.qlottoby_share, R.string.qlottoby_copy, R.string.qlottoby_move).map { stringResource(it) }
                val turn = pluralStringResource(R.plurals.qlottocd_turn, requested.size, requested.size)
                val turns = remember(pages, requested) { pages.all { it.id !in requested || it.pdf != null } }
                fun leave(act: () -> Unit) {
                  if (!active()) return
                  work.cancel()
                  dismiss()
                  act()
                }
                FluidBarAction(FluidIcons.MoreHoriz, stringResource(R.string.qlibrary_more), {}, id("elsewhere"),
                  enabled = chosen.isNotEmpty() && !busy && (onSend != null || onShare != null || turns), opensOn = FluidMenuOpensOn.Tap, actions = {
                    buildList {
                      if (onShare != null) add(FluidContextAction(words[0], icon = FluidIcons.Share) { leave { onShare(requested) } })
                      if (onSend != null) {
                        add(FluidContextAction(words[1], icon = FluidIcons.ContentCopy, startsSection = onShare != null) { leave { onSend(requested, false) } })
                        add(FluidContextAction(words[2], icon = FluidIcons.DriveFileMove, enabled = requested.size < pages.size) { leave { onSend(requested, true) } })
                      }
                      // A scan is on its side from the first page to the last.
                      if (turns) add(FluidContextAction(turn, icon = FluidIcons.RotateRight, startsSection = onSend != null || onShare != null) {
                        if (active() && !work.busy) visit.job = work.transfer(scope, requested, { active() && session.turnPdfPagesAsync(it) }) { done ->
                          if (done) view.announceForAccessibility(resources.getQuantityString(R.plurals.qlottocd_turned, requested.size, requested.size))
                          else if (active()) onNotice(refusal(requested))
                        }
                      })
                    }
                  })
              }
            }
            FluidBarAction(if (selecting) FluidIcons.Check else FluidIcons.CheckCircle,
              stringResource(if (selecting) R.string.qpage_done else R.string.qpage_select), {
                if (!active()) return@FluidBarAction
                selectFocus.requested = selectFocus.focused
                if (many) leaveSelection() else {
                  work.cancel()
                  selecting = true
                  chosen = listOf(page.id)
                  visit.chose()
                }
              }, selectFocus.bind(id("select")))
            LaunchedEffect(controls) { selectFocus.resume() }
          }
        }
      }
      // Opened again it is empty: the number of before is of another moment.
      if (numbered) key(visit) { GoToPage(pages.size, writing = { over.written(it) }, go = { goTo(it) }) }
    }) {
      PageGrid(
        over = over,
        pages = pages,
        current = state.index,
        thumbnails = pictures,
        selecting = (editable || giving) && selecting,
        chosen = if (editable || giving) chosen else emptyList(),
        editable = editable,
        choosable = editable || giving,
        commandKey = controls,
        // Not a reference: Compose would keep the one of an earlier visit, which opens nothing any more.
        onOpen = { goTo(it) },
        onToggle = { id ->
          if (canChoose(PageReach.Page) && selecting) {
            work.cancel()
            chosen = if (id in chosen) chosen - id else chosen + id
            visit.chose()
          }
        },
        // Tenere premuto: comincia a scegliere, o aggiunge una pagina alla scelta (mai la sostituisce).
        onStartSelection = { id ->
          if (onGrid() && canChoose(PageReach.Sheet)) {
            work.cancel()
            if (!selecting) chosen = listOf(id) else if (id !in chosen) chosen = chosen + id
            selecting = true
            visit.chose()
          }
        },
        // A drop, a TalkBack action or Ctrl+arrow: for the pages chosen when it was drawn.
        onMove = { ids, target ->
          if (active()) {
            work.cancel()
            session.movePages(ids, target)
          }
        },
      )
    } }
  }
  FluidGlassModalPortal(visible = editable && moving, onDismissRequest = {
    if (moving) {
      moving = false
      visit.turned()
    }
  }, presentation = FluidGlassModalPresentation.Sheet, paneTitle = stringResource(R.string.qpage_move_title)) {
    FluidSheetScaffold(title = stringResource(R.string.qpage_move_title), scrollable = false) {
      val requested = chosen.toSet()
      key(controls) {
        PagePositions(pages, requested) { target ->
          if (!moving || !canEdit() || requested != chosen.toSet()) return@PagePositions
          session.movePages(requested, target)
          moving = false
          leaveSelection()
        }
      }
    }
  }
  PageFormatDialog(editable && formats, state.page, onPick = { size ->
    if (!formats || !canEdit()) return@PageFormatDialog
    formats = false
    if (session.insertPage(size)) dismiss()
  }, onDismiss = {
    if (formats) {
      formats = false
      visit.turned()
    }
  }, notePages = state.document.pages)
  if (editable && deleting) {
    val requested = chosen.toSet()
    FluidAlert(
      onDismissRequest = {
        if (deleting) {
          deleting = false
          visit.turned()
        }
      },
      title = pluralStringResource(R.plurals.qpage_delete_title, chosen.size, chosen.size),
      message = stringResource(R.string.qn_page_remove_detail),
      actions = listOf(
        FluidAlertAction(stringResource(R.string.qn_cancel), {
          if (deleting) {
            deleting = false
            visit.turned()
          }
        }),
        FluidAlertAction(stringResource(R.string.qpage_delete), {
          if (deleting && canEdit() && requested == chosen.toSet()) {
            deleting = false
            if (session.removePages(requested)) leaveSelection()
          }
        }, FluidAlertAction.Emphasis.Destructive),
      ),
    )
  }
}

/**
 * Lotto DG · What stands over the pages: the buttons, the number. In a low window it goes up with them, and comes back at the
 * first page: on a phone on its side, or over the keyboard, it would leave them no room.
 */
@Stable
internal class OverPages {
  /** How much of it has gone up, in pixels. */
  var hidden by mutableFloatStateOf(0f)
    private set
  /** Its number is being written: whatever is left of the window shows that. */
  var writing by mutableStateOf(false)
    private set
  /** The pages need its room. */
  var low by mutableStateOf(false)
    private set
  internal var still = false
  private var height = 0
  private var beside = false
  /** Each command and each finger ends the settling of before. */
  private var turn = 0
  /** Where it is settling, zero or all its height. */
  private var goal = -1f

  /** Its height can change while it is away: a reason that appears, a window that turns. */
  fun measured(now: Int, scarce: Boolean, beside: Boolean) {
    this.beside = beside
    val away = height > 0 && (if (goal >= 0f) goal > 0f else hidden >= height)
    if (goal >= 0f && (now != height || !scarce)) {
      // It was going there: with another height it is there at once.
      turn++
      if (goal == 0f) hidden = 0f
      goal = -1f
    } else if (goal >= 0f) return
    height = now
    val place = if (!scarce) 0f else if (away) now.toFloat() else minOf(hidden, now.toFloat())
    if (place != hidden) hidden = place
  }
  fun needed(now: Boolean) { if (now != low) low = now }

  fun show() { stop(); hidden = 0f }
  /** Whoever is [arriving] at the first page came for that one: where it would cover it, it waits to be asked again. */
  fun back(arriving: Boolean) { if (beside || !arriving) show() }
  fun hide() { stop(); if (low) hidden = height.toFloat() }
  private fun stop() { turn++; goal = -1f }
  fun written(now: Boolean) {
    writing = now
    if (now) show()
  }

  /** Up when [by] is negative. Says how much of it was used. */
  private fun move(by: Float): Offset {
    if (!low) return Offset.Zero
    stop()
    val before = hidden
    hidden = (before - by).coerceIn(0f, height.toFloat())
    return Offset(0f, before - hidden)
  }

  val scrolling = object : NestedScrollConnection {
    override fun onPreScroll(available: Offset, source: NestedScrollSource) = if (available.y < 0f) move(available.y) else Offset.Zero
    /** A fling that ends at the first page does not cover it: where there is no room beside, only a finger brings it back. */
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) =
      if (available.y > 0f && (beside || source == NestedScrollSource.UserInput)) move(available.y) else Offset.Zero

    /** Never left cut in half. */
    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
      val from = hidden
      if (!low || from <= 0f || from >= height) return Velocity.Zero
      val to = if (from * 2 < height) 0f else height.toFloat()
      stop()
      if (still) hidden = to else {
        val mine = turn
        goal = to
        try {
          animate(from, to, animationSpec = FluidMotion.pixels()) { value, _ -> if (mine == turn) hidden = value.coerceIn(0f, height.toFloat()) }
        } finally {
          if (mine == turn) goal = -1f
        }
      }
      return Velocity.Zero
    }
  }
}

/** [head] always has the height it asks for, and the pages what is left: a field with less than its own height closes the app. */
@Composable
private fun PagesRoom(over: OverPages, numbered: Boolean, head: @Composable ColumnScope.() -> Unit, pages: @Composable () -> Unit) {
  var cut by remember { mutableStateOf(false) }
  over.still = LocalFluidMotionPolicy.current.reducedMotion
  // It can be all there is to see: the finger that pushes it up finds the pages. What it does not use closes the sheet, as elsewhere.
  val push = rememberScrollableState { 0f }
  Layout(
    contents = listOf(
      {
        Column(Modifier.fillMaxWidth()
          .onFocusChanged { if (it.hasFocus) over.show() }
          // The key that would press a button gone up brings it back, and presses nothing: nobody presses what cannot be seen.
          .onPreviewKeyEvent { event ->
            if (over.hidden <= 0f || event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            over.show()
            !over.writing && (event.key == Key.Enter || event.key == Key.NumPadEnter || event.key == Key.Spacebar || event.key == Key.DirectionCenter)
          }
          .scrollable(push, Orientation.Vertical, enabled = over.low),
          verticalArrangement = Arrangement.spacedBy(FluidSheetScaffoldDefaults.BodyGap), content = head)
      },
      pages,
    ),
    modifier = Modifier.fillMaxWidth().graphicsLayer { clip = cut; shape = AboveAndBelow }.nestedScroll(over.scrolling),
  ) { (heads, grids), constraints ->
    val room = constraints.maxHeight
    val top = heads.single().measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
    val whole = if (top.height == 0) 0 else top.height + FluidSheetScaffoldDefaults.BodyGap.roundToPx()
    val scarce = numbered && room - whole < PAGES_ROW.roundToPx()
    over.measured(whole, scarce, beside = room - whole >= FluidMetrics.TouchTarget.roundToPx())
    val up = if (scarce) maxOf(over.hidden.roundToInt(), if (over.writing) top.height - room else 0).coerceIn(0, whole) else 0
    val left = (room - whole + up).coerceAtLeast(0)
    val grid = grids.single().measure(constraints.copy(minHeight = 0, maxHeight = left))
    // Pages that are all in sight need nothing more.
    over.needed(scarce && (up > 0 || grid.height >= left))
    cut = up > 0 || whole > room
    // Its room is not taken from the sheet, which would go down under the finger that goes up.
    val tall = if (up > 0) minOf(whole + grid.height, room) else whole + grid.height
    layout(constraints.maxWidth, maxOf(tall, whole - up + grid.height).coerceIn(constraints.minHeight, room)) {
      top.placeRelative(0, -up)
      grid.placeRelative(0, whole - up)
    }
  }
}

/** Cuts what goes up under the title, and not the glass that swells at the sides. */
private val AboveAndBelow = object : Shape {
  override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
    with(density) { FluidMetrics.TouchTarget.toPx() }.let { Outline.Rectangle(Rect(-it, 0f, size.width + it, size.height)) }
}

/** A row of pages with their numbers. With less than this, what stands over them goes up. */
private val PAGES_ROW = 168.dp

/** Dove possono andare le pagine scelte: prima di una delle altre, o in fondo. */
@Composable
private fun PagePositions(pages: List<NotePage>, chosen: Set<String>, onTarget: (Int) -> Unit) {
  val rest = remember(pages, chosen) { pages.withIndex().filter { it.value.id !in chosen } }
  LazyColumn(Modifier.fillMaxWidth()) {
    fluidGroupedItems(rest.size + 1, key = { if (it < rest.size) rest[it].value.id else "end" }, animateItems = false) { row ->
      FluidListRow(
        title = if (row < rest.size) stringResource(R.string.qpage_before, rest[row].index + 1)
          else stringResource(R.string.qpage_at_end),
        subtitle = "",
        disclosure = false,
        onClick = { onTarget(row) },
      )
    }
  }
}

internal fun Modifier.dismissPageSheetOnEscape(close: () -> Unit) = onPreviewKeyEvent {
  if (it.key != Key.Escape || it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
  close()
  true
}

@Composable
internal fun PageRows(
  pages: List<NotePage>,
  list: LazyListState,
  selectedId: String?,
  excludeIndex: Int = -1,
  onSelect: (Int) -> Unit,
) {
  // The destination list skips the source but keeps the notebook's page numbers.
  fun pageIndex(row: Int) = if (excludeIndex in 0..row) row + 1 else row
  val count = if (excludeIndex < 0) pages.size else pages.size - 1
  val scope = rememberCoroutineScope()
  // The host initially focuses a sibling of the sheet. Let Escape and paging work before the first Tab.
  val focus = remember { FocusRequester() }
  LaunchedEffect(focus) { focus.requestFocus() }
  LazyColumn(Modifier.fillMaxWidth().onKeyEvent {
    if (it.type != KeyEventType.KeyDown || count == 0) return@onKeyEvent false
    val height = list.layoutInfo.viewportSize.height.toFloat()
    when (it.key) {
      Key.MoveHome -> scope.launch { list.scrollToItem(0) }
      Key.MoveEnd -> scope.launch { list.scrollToItem(count - 1) }
      Key.PageUp -> scope.launch { list.scrollBy(-height) }
      Key.PageDown -> scope.launch { list.scrollBy(height) }
      else -> return@onKeyEvent false
    }
    true
  }.focusRequester(focus).focusable(), state = list) {
    fluidGroupedItems(count, key = { pages[pageIndex(it)].id }, animateItems = false) { row ->
      val index = pageIndex(row)
      val page = pages[index]
      val selected = selectedId == page.id
      val icon = when {
        selected && excludeIndex >= 0 -> FluidIcons.Check
        page.pdf != null -> FluidIcons.PictureAsPdf
        else -> FluidIcons.Description
      }
      FluidListRow(
        title = stringResource(R.string.qn_page, index + 1, pages.size),
        subtitle = pageLabel(page),
        selected = selected,
        disclosure = excludeIndex < 0,
        leading = { Icon(icon, null) },
        onClick = { onSelect(index) },
      )
    }
  }
}

@Composable
private fun pageLabel(page: NotePage): String {
  val subject = remember(page.text.value) {
    page.text.value.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
      .trimStart().take(80).trimEnd { it.isHighSurrogate() }
  }
  val pdf = page.pdf?.let { stringResource(R.string.qn_page_pdf, it.index + 1) }
  return when {
    pdf != null && subject.isNotBlank() -> "$pdf\n$subject"
    pdf != null -> pdf
    subject.isNotBlank() -> subject
    page.strokes.isEmpty() && page.images.isEmpty() -> stringResource(R.string.qn_page_notes)
    else -> stringResource(R.string.qn_page_annotation, page.strokes.size, page.images.size)
  }
}

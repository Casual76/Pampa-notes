package dev.pampa.pampanotes.quaderno.editor

import android.os.Build
import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import dev.antigravity.fluidengine.ui.fluid.FluidBarAction
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.FluidMetrics
import dev.antigravity.fluidengine.ui.fluid.FluidScreenDefaults
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.fluidPressable
import dev.antigravity.fluidengine.ui.fluid.icons.ChevronLeft
import dev.antigravity.fluidengine.ui.fluid.icons.ChevronRight
import dev.antigravity.fluidengine.ui.fluid.icons.Close
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.MenuBook
import dev.antigravity.fluidengine.ui.fluid.icons.Nightlight
import dev.antigravity.fluidengine.ui.fluid.icons.SwapHoriz
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.quaderno.NoteTextClipboard
import dev.pampa.pampanotes.quaderno.PageScrollMode
import dev.pampa.pampanotes.quaderno.ReadingPositions
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.text.openExternalLink
import dev.pampa.pampanotes.quaderno.tools.DockCapsule
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import kotlinx.coroutines.awaitCancellation

/**
 * NUCLEO §1.7 · Pannello affiancato in sola lettura per consultare una seconda nota (es. formulario,
 * PDF di riferimento o lezione precedente) accanto all'editor attivo sul tablet, senza conflitti di scrittura.
 * With [itself] it is another place of the note which is being written, and what is written shows here too.
 */
@Composable
internal fun ReferenceNotePane(
  document: NotebookDocument,
  /** The editor's own memory: a note has one place, whichever half shows it. */
  reading: ReadingPositions,
  media: NotebookMedia,
  dark: Boolean,
  onDark: (Boolean) -> Unit,
  pageScrollMode: PageScrollMode,
  leftHanded: Boolean,
  onSwap: () -> Unit,
  onClose: () -> Unit,
  onNotice: (Int) -> Unit,
  onOpenLink: ((String) -> Unit)? = null,
  onPickAnother: (() -> Unit)? = null,
  modifier: Modifier = Modifier,
  clipboardAllowed: () -> Boolean = { true },
  words: BesideWords = remember { BesideWords() },
  revealedTapes: Map<String, Set<String>> = emptyMap(),
  onRevealedTapes: (Map<String, Set<String>>) -> Unit = {},
  itself: Boolean = false,
  /** The file already has it. What has just been put into the note itself gets there with the next save. */
  canRead: (Asset) -> Boolean = { true },
  settled: Boolean = true,
) {
  val info = document.info
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val cache = remember(info.id) {
    val budget = minOf(24L shl 20, Runtime.getRuntime().maxMemory() / 10).toInt().coerceAtLeast(4 shl 20)
    SheetBitmaps(info.id, media, scope, maxBytes = budget)
  }
  LaunchedEffect(cache) {
    try { awaitCancellation() } finally { cache.pdf.dispose() }
  }
  DisposableEffect(cache) { onDispose { cache.dispose() } }

  var pageIndex by remember(info.id) {
    mutableIntStateOf(reading.lastPage(document)?.let { id -> document.pages.indexOfFirst { it.id == id } } ?: 0)
  }
  // Pages can be added or moved while it is open: the page stays, not its number.
  var pageId by remember(info.id) { mutableStateOf(document.pages[pageIndex].id) }
  val found = document.pages.indexOfFirst { it.id == pageId }
  val safeIndex = if (found >= 0) found else pageIndex.coerceIn(0, document.pages.lastIndex)
  // If it is thrown away, what comes after it is where it was the last time.
  SideEffect { if (found >= 0) pageIndex = found }
  val page = document.pages[safeIndex]
  // Remembered before the next event: a swap right after a page change opens the editor there.
  fun showPage(index: Int) {
    pageIndex = index.coerceIn(0, document.pages.lastIndex.coerceAtLeast(0))
    pageId = document.pages[pageIndex].id
    reading.visit(info.id, pageId)
  }
  // One holder per note: choosing another one must not write its page under the note which leaves.
  val place = remember(info.id) { mutableStateOf(page.id to info.locked) }
  SideEffect { place.value = page.id to info.locked }
  DisposableEffect(reading, place) { onDispose { place.value.let { (page, locked) -> reading.save(info.id, page, locked) } } }
  LifecycleEventEffect(Lifecycle.Event.ON_STOP) { reading.save(info.id, page.id, info.locked) }
  val shown by rememberUpdatedState(document)
  val readPrinted = remember(cache) { scope.printedReader(cache.pdf) { shown } }
  var loadError by remember(info.id, page.id, page.pdf, document.missingMedia) { mutableStateOf(false) }
  var canvas by remember { mutableStateOf<NotebookSheet?>(null) }

  fun copyWords() {
    val printed = canvas?.printed ?: return
    val chosen = printed.chosen ?: return
    when {
      !clipboardAllowed() -> printed.clear()
      NoteTextClipboard.copy(context, info.id, chosen.text, info.locked) -> {
        printed.clear()
        if (Build.VERSION.SDK_INT < 33) onNotice(R.string.qn_pdf_copied)
      }
      else -> onNotice(R.string.qn_clipboard_failed)
    }
  }
  SideEffect { words.copy = ::copyWords }

  val retryLoadOnStart by rememberUpdatedState {
    if (loadError && cache.retryOnce(canRead) && !cache.hasFailures) loadError = false
  }
  LifecycleStartEffect(cache) {
    cache.resume()
    retryLoadOnStart()
    canvas?.invalidate()
    onStopOrDispose { cache.pause() }
  }

  val surround = MaterialTheme.colorScheme.surfaceContainerHigh
  val scrollColor = MaterialTheme.colorScheme.outline
  val accent = MaterialTheme.colorScheme.primary.toArgb()
  val reducedMotion = LocalFluidMotionPolicy.current.reducedMotion
  val readOnlyTools = remember { NotebookTools(selected = EditorTool.PEN, drawWithFinger = false) }
  val displayTitle = info.title.ifBlank { stringResource(R.string.note_untitled) }
  val paneDesc = stringResource(R.string.qlotto6_split_pane_desc, displayTitle)

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.background)
      .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.End + WindowInsetsSides.Top))
      .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
      .onPreviewKeyEvent { key ->
        val event = key.nativeKeyEvent
        val printed = canvas?.printed?.takeIf { it.chosen != null }
        val command = event.isCtrlPressed || event.isMetaPressed
        when {
          printed == null || event.action != KeyEvent.ACTION_DOWN || event.isAltPressed -> false
          event.keyCode == KeyEvent.KEYCODE_ESCAPE && !command -> { printed.clear(); true }
          event.keyCode == KeyEvent.KEYCODE_C && command -> { copyWords(); true }
          event.keyCode == KeyEvent.KEYCODE_A && command -> { printed.everything(); true }
          else -> false
        }
      }
      .testTag("qsplit:pane"),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .refusePalm()
        .padding(start = 8.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      FluidIcon(
        FluidIcons.MenuBook,
        contentDescription = null,
        modifier = Modifier.padding(end = 6.dp),
      )
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = displayTitle,
          style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.semantics { heading() },
        )
        Text(
          text = stringResource(if (itself) R.string.qlottodr_badge else R.string.qlotto6_split_readonly_badge),
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      FluidBarAction(
        icon = FluidIcons.Nightlight,
        contentDescription = stringResource(if (dark) R.string.qn_light else R.string.qn_dark),
        onClick = { onDark(!dark) },
      )
      if (onPickAnother != null) {
        FluidBarAction(
          icon = FluidIcons.MenuBook,
          contentDescription = stringResource(R.string.qlottoe_ref_change_note),
          onClick = onPickAnother,
          modifier = Modifier.testTag("qsplit:change"),
        )
      }
      FluidBarAction(
        icon = FluidIcons.SwapHoriz,
        contentDescription = stringResource(if (itself) R.string.qlottodr_swap else R.string.qlotto6_split_swap),
        onClick = onSwap,
      )
      FluidBarAction(
        icon = FluidIcons.Close,
        contentDescription = stringResource(R.string.qlotto6_split_close),
        onClick = onClose,
      )
    }

    if (document.paginated && document.pages.size > 1) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        FluidBarAction(
          icon = FluidIcons.ChevronLeft,
          contentDescription = stringResource(R.string.qn_prev),
          onClick = {
            val prev = (safeIndex - 1).coerceAtLeast(0)
            showPage(prev)
            canvas?.scrollToPage(prev)
          },
          enabled = safeIndex > 0,
        )
        Text(
          text = stringResource(R.string.qn_page, safeIndex + 1, document.pages.size),
          style = MaterialTheme.typography.labelLarge,
          modifier = Modifier.padding(horizontal = FluidMetrics.GlassSpacing),
        )
        FluidBarAction(
          icon = FluidIcons.ChevronRight,
          contentDescription = stringResource(R.string.qn_next),
          onClick = {
            val next = (safeIndex + 1).coerceAtMost(document.pages.lastIndex)
            showPage(next)
            canvas?.scrollToPage(next)
          },
          enabled = safeIndex + 1 < document.pages.size,
        )
      }
    }

    WaitingMedia(page, document.missingMedia)
    if (loadError) {
      val retryLabel = stringResource(R.string.qn_retry)
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(min = FluidMetrics.TouchTarget)
          .semantics {
            liveRegion = LiveRegionMode.Polite
            onClick(label = retryLabel, action = null)
          }
          .fluidPressable(
            onClick = {
              cache.retry()
              loadError = false
              canvas?.invalidate()
            },
            role = Role.Button,
          )
          .padding(horizontal = FluidScreenDefaults.HorizontalPadding, vertical = FluidMetrics.GlassSpacing),
        contentAlignment = Alignment.CenterStart,
      ) {
        Text(
          text = stringResource(R.string.qn_media_error),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.error,
        )
      }
    }

    Box(
      modifier = Modifier
        .fillMaxWidth()
        .weight(1f)
        // The sheet fills all that it is given: without this, on a real screen, also the editor and the bars around it.
        .clipToBounds()
        .background(surround),
    ) {
      key(info.id) {
        AndroidView(
          modifier = Modifier
            .fillMaxSize()
            .semantics { contentDescription = paneDesc },
          factory = { ctx ->
            NotebookSheet(ctx).also { sheet ->
              canvas = sheet
              words.printed = sheet.printed
              words.reading = sheet
              sheet.focusForReading = false
              sheet.readingOnly = true
              sheet.wet.enabled = false
            }
          },
          update = { sheet ->
            sheet.contentDescription = paneDesc
            cache.onFailure = { loadError = true }
            sheet.bitmap = { asset, index -> cache.get(sheet, asset, index, canRead(asset)) }
            sheet.readPrinted = readPrinted
            sheet.onCopyPrinted = ::copyWords
            sheet.onActivePage = ::showPage
            sheet.onReadingView = { pageId, zoom, x, y ->
              reading.view(info.id, pageId).also {
                it[0] = zoom
                it[1] = x
                it[2] = y
              }
            }
            sheet.lastViewPageId = page.id
            sheet.lastView = reading.view(info.id, page.id)
            sheet.onVisiblePages = { visible, prefetch ->
              cache.bindVisible(visible, prefetch, document.missingMedia, sheet, allowPrefetch = settled)
            }
            sheet.onOpenLink = { url ->
              if (onOpenLink != null) onOpenLink(url)
              else if (!openExternalLink(context, url)) onNotice(R.string.qn6_link_open_failed)
            }
            sheet.surround = surround.toArgb()
            sheet.scroll.color = scrollColor.toArgb()
            sheet.accentColor = accent
            sheet.reducedMotion = reducedMotion
            sheet.noteId = info.id
            sheet.readingOnly = true
            sheet.leftHanded = leftHanded
            sheet.rulerVisible = false
            sheet.eyedropperActive = false
            sheet.offersPicture = !info.locked
            sheet.editor.sensitiveClipboard = info.locked
            sheet.editor.clipboardNoteId = info.id
            sheet.editor.clipboardProtected = { info.locked }
            sheet.editor.clipboardAllowed = clipboardAllowed
            sheet.missingMedia = document.missingMedia
            sheet.bind(
              document.pages,
              safeIndex,
              readOnlyTools,
              dark,
              document.paginated,
              horizontalPaging = pageScrollMode == PageScrollMode.HORIZONTAL,
            )
            if (!sheet.study.synced && sheet.page === page) {
              sheet.study.synced = true
              if (revealedTapes.isNotEmpty()) {
                sheet.study.restore(revealedTapes, document.pages, page.id, sheet.strip.continuous)
              }
              onRevealedTapes(sheet.study.snapshot())
            }
            sheet.study.onRevealed = onRevealedTapes
            cache.bindVisible(sheet.visiblePages(), sheet.prefetchPages(), document.missingMedia, sheet, allowPrefetch = settled)
            if (settled) cache.takePutOff()
            sheet.invalidate()
          },
          onReset = null,
          onRelease = {
            it.study.onRevealed = null
            it.editor.finishEditing()
            if (words.reading === it) words.reading = null
            if (words.printed === it.printed) {
              words.printed = null
              words.copy = {}
            }
            canvas = null
          },
        )
      }
      DockCapsule(Modifier.align(Alignment.BottomCenter)) {
        canvas?.printed?.let { printed ->
          printed.chosen?.let { printedDock(it, ::copyWords, everything = printed::everything, dismiss = printed::clear) }
        }
      }
      if (document.paginated) {
        Box(modifier = Modifier.align(Alignment.TopCenter)) {
          PageIndicator(safeIndex, document.pages.size)
        }
      }
    }
  }
}

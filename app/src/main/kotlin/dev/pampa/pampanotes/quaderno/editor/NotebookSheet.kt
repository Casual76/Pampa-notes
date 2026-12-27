package dev.pampa.pampanotes.quaderno.editor

import android.content.ClipData
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.view.DragEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withClip
import androidx.core.graphics.withSave
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.PhotoCursor
import dev.pampa.pampanotes.core.quaderno.ink.InkEdits
import dev.pampa.pampanotes.core.quaderno.ink.PageEraser
import dev.pampa.pampanotes.core.quaderno.ink.SelectionEdits
import dev.pampa.pampanotes.core.quaderno.input.*
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.TextStretch
import dev.pampa.pampanotes.core.quaderno.text.continuesText
import dev.pampa.pampanotes.quaderno.DroppedFiles
import dev.pampa.pampanotes.quaderno.InkClipboard
import dev.pampa.pampanotes.quaderno.SharedContent
import dev.pampa.pampanotes.quaderno.SharedText
import dev.pampa.pampanotes.quaderno.SharedTextTooLong
import dev.pampa.pampanotes.quaderno.ink.ColdDrawStats
import dev.pampa.pampanotes.quaderno.ink.InkIndex
import dev.pampa.pampanotes.quaderno.ink.InkViewport
import dev.pampa.pampanotes.quaderno.ink.NotebookInkRenderer
import dev.pampa.pampanotes.quaderno.media.IncomingPhoto
import dev.pampa.pampanotes.quaderno.media.PrintedLink
import dev.pampa.pampanotes.quaderno.output.PrintText
import dev.pampa.pampanotes.quaderno.output.isTallerThanAnImage
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import dev.pampa.pampanotes.quaderno.text.TextEdge
import dev.pampa.pampanotes.quaderno.text.showsFrom
import dev.pampa.pampanotes.quaderno.text.TextTableRenderer
import dev.pampa.pampanotes.quaderno.text.textBottom
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Job

internal open class NotebookSheet(
  context: Context,
) : ViewGroup(context) {
  val editor = NotebookTextView(context)
  var readingOnly = false
    set(value) {
      if (field == value) return
      commands.invalidateAccess()
      touch.reset()
      wet.handoff()
      readingMark.clear()
      dragTarget = null
      cancelTextContact()
      if (value) {
        eyedropperActive = false
        touch.cancelRuler()
        releaseEyedropperSnapshot()
        editor.finishEditing()
        editor.invalidatePageInput()
        editor.clearFocus()
        if (focusForReading) {
          context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
        }
      }
      field = value
      editor.isEnabled = !value
      editor.isFocusableInTouchMode = !value
      editor.isFocusable = !value
      editor.isCursorVisible = !value
      if (value && focusForReading) requestFocus()
      invalidate()
      if (currentHoverPoint != null) invalidateHover()
    }
  /** Reading moves the focus from the text to the paper and closes the keyboard. A companion sheet must do neither. */
  var focusForReading = true
  var onGestureStart: () -> Unit = {}
  var onChange: (NotePage) -> Unit = {}
  var commitErase: ((PageEraser) -> List<NotePage>?)? = null
  var commitPage: ((NotePage, NotePage) -> NotePage?)? = null
  var commitCut: ((NotePage, NotePage) -> NotePage?)? = null
  var selectionAllowed: (protectedNote: Boolean) -> Boolean = { true }
  var copySelectionAsset: (suspend (String, Asset, File) -> Unit)? = null
  var onPictureNotice: (Int) -> Unit = {}
  internal val commands = SelectionCommands(this)
  var onWheel: (WheelPlacement?) -> Unit = {}
  var wheelOpen: () -> Boolean = { false }
  var onSelection: (Set<String>) -> Unit = {}
  var onImage: (PageImage) -> Unit = {}
  var onIncomingPhoto: (String, SheetPoint, IncomingPhoto) -> Boolean = { _, _, _ -> false }
  var onDroppedFiles: (SharedContent) -> Unit = {}
  /** False while a panel lies over the page: text dropped on it is not for the note below. */
  var acceptsDroppedText = true
  var onOverflow: (Int?) -> Unit = {}
  /** A finger moved the sheet while a pen, the eraser or the lasso was chosen. */
  var onFingerScrolls: () -> Unit = {}
  var onPen: () -> Unit = {}
  /** N1 · Col lazo, tenendo fermo sulla carta con qualcosa negli appunti: dove offrire «Incolla». */
  var onPasteHere: (SheetPoint, ScreenPoint) -> Unit = { _, _ -> }
  /** N1 · Ctrl+V con i tratti negli appunti: incollali al centro di quello che si vede. `false` se non si può. */
  var onPasteInk: () -> Boolean = { false }
  /** N1 · Una copia nuova negli appunti: chi conosce l'archivio della nota ci aggiunge i file delle foto. */
  var onCopied: (InkClipboard.Entry) -> Unit = {}
  /** La nota del foglio, per gli appunti. */
  var noteId: String = ""
    set(value) {
      if (field != value) {
        commands.invalidateAccess()
        field = value
        readingMark.clear()
        acknowledgedMissingPdfPages.clear()
      }
    }
  /** Q9c (`SYNC.md:9`) · Avviso esplicito prima del primo tratto su pagina con sfondo PDF mancante. */
  var onMissingPdfDrawAttempt: ((String) -> Unit)? = null
  private val acknowledgedMissingPdfPages = mutableSetOf<String>()

  internal fun acknowledgeMissingPdfDraw(pageId: String) {
    acknowledgedMissingPdfPages.add(pageId)
  }

  internal fun needsMissingPdfDrawWarning(target: NotePage = this.page): Boolean {
    val pdf = target.pdf ?: return false
    return pdf.asset.sha256 in missingMedia && target.id !in acknowledgedMissingPdfPages
  }
  /** D54 · In una nota protetta gli appunti rimangono interni anche durante lo sblocco. */
  var offersPicture = true
    set(value) {
      if (field == value) return
      commands.invalidateAccess()
      field = value
    }
  /** N1 · Un taglio ha lasciato al loro posto tante foto quante dice il numero: non si sono potute copiare. */
  var onCutKept: (Int) -> Unit = {}
  /** N2b · Lo scorrimento continuo o un tocco ha portato in primo piano un'altra pagina della nota. */
  var onActivePage: (Int) -> Unit = {}
  /** N2b · Le pagine attualmente in vista e quelle subito adiacenti da preparare in memoria (PDF e foto). */
  var onVisiblePages: (List<NotePage>, List<NotePage>) -> Unit = { _, _ -> }
  /** N2b (M1) · Aggiorna la posizione di lettura direttamente per l'id della pagina, senza corrompere la precedente. */
  var onReadingView: ((String, Double, Double, Double) -> Unit)? = null
  /** N6 · Invocato al tocco su un URL sicuro nel testo (anche in sola lettura o con la penna). */
  var onOpenLink: (String) -> Unit = {}
  /** N6 · Invocato al tocco su una tabella nel testo (`pageId`, `tableId`) per modificarla. */
  var onEditTable: (String, String) -> Unit = { _, _ -> }
  /** N6b · Gesti rapidi con 2 o 3 dita (Annulla / Ripeti). */
  var onUndoGesture: () -> Unit = {}
  var onRedoGesture: () -> Unit = {}
  /** N6b · Invocato quando un tratto appena posato è stato raddrizzato in forma (`pageId`, originale, raddrizzato). */
  var onShapeStraightened: (String, PenStroke, PenStroke) -> Unit = { _, _, _ -> }
  /** N6b · Abilita i tocchi rapidi con 2/3 dita per Annulla/Ripeti. */
  var fingerTapUndo: Boolean = true
  /** U02 · Modalità mancini: barra a sinistra e ruota posizionata senza coprire la punta. */
  var leftHanded: Boolean = false
    set(value) {
      if (field == value) return
      field = value
      scroll.leftSide = value
    }
  /** D46 / D41 · Colore di accento del tema per lazo e selezione (null = blu predefinito adattato a chiaro/scuro). */
  var accentColor: Int? = null
    set(value) {
      if (field == value) return
      field = value
      invalidate()
      if (currentHoverPoint != null) invalidateHover()
    }
  /** D46 / T16 · Rispetta la preferenza di movimento ridotto per animazioni sul foglio (lazo, guida, nastro, laser). */
  var reducedMotion: Boolean = false
    set(value) {
      if (field == value) return
      field = value
      if (value) {
        writing.snapAnimations()
        study.snapAnimations()
      }
      invalidate()
      if (currentHoverPoint != null) invalidateHover()
    }
  /** U05 · Mostra o nasconde il righello virtuale interattivo sul foglio (mai salvato né stampato). */
  var rulerVisible: Boolean = false
    set(value) {
      if (field == value) return
      field = value
      if (value) {
        if (ruler == null && width > 0 && height > 0) {
          val w = width.toDouble()
          val h = height.toDouble()
          ruler = savedRuler?.let { prev ->
            prev.copy(
              cx = prev.cx.coerceIn(0.0, w),
              cy = prev.cy.coerceIn(0.0, h),
            )
          } ?: SheetRuler.centeredIn(w, h, resources.displayMetrics.density.toDouble())
        }
      } else {
        ruler?.let { savedRuler = it }
        touch.cancelRuler()
        ruler = null
      }
      if (isAttachedToWindow) sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
      invalidate()
    }
  internal var ruler: SheetRuler? = null
  private var savedRuler: SheetRuler? = null

  /** Lotto E · Quota Y sul foglio corrispondente alla metà verticale dell'area visibile della pagina attiva. */
  fun visibleMidpointSheetY(): Float {
    val midScreen = ScreenPoint(width * 0.5, height * 0.5)
    val sheetPt = screenToPage(midScreen)
    return sheetPt.y.toFloat().coerceIn(0f, page.height)
  }

  /** Lotto E · Ingrandisce o riduce lo zoom rispetto al centro del foglio (scorciatoie tastiera Ctrl+ / Ctrl−). */
  fun zoomStep(factor: Double) {
    val current = transform ?: return
    listening.onPan()
    scroll.reset()
    val center = ScreenPoint(width * 0.5, height * 0.5)
    display(current.zoomBy(factor, center, center), fromScroll = true)
  }

  /** Lotto E · Ripristina lo zoom al 100% centrato (scorciatoia tastiera Ctrl+0). */
  fun resetZoom() {
    val current = transform ?: return
    listening.onPan()
    if (current.zoom > 0.01) zoomStep(1.0 / current.zoom)
  }
  /** Lotto 5 · Invocato al passaggio su un angolo magnetico del righello per annunci TalkBack puntuali. */
  var onRulerSnap: (Int) -> Unit = {}
  internal val effectiveRuler: SheetRuler? get() = if (rulerVisible && !readingOnly && !eyedropperActive) ruler else null
  /** Lotto 4 · Contagocce live sul foglio: tocca/trascina per prelevare un colore dalla scena pulita. */
  var eyedropperActive: Boolean = false
    set(value) {
      if (field == value) return
      field = value
      cancelTextContact()
      touch.cancel()
      if (value) {
        scroll.reset()
        wet.handoff()
        editor.finishEditing()
        editor.clearFocus()
      }
      invalidate()
      if (currentHoverPoint != null) invalidateHover()
    }
  var onColorPicked: (Int) -> Unit = {}
  private var eyedropperSnapshot: Bitmap? = null
  private var eyedropperSnapshotAttempted: Boolean = false
  private val rulerOverlay = SheetRulerOverlay()
  private val accentHsl = FloatArray(3)
  private var cachedAccentRaw: Int = 0
  private var cachedAccentDark: Boolean = false
  private var cachedAccentAdapted: Int = 0
  private var hasCachedAccent: Boolean = false

  /**
   * H1 · Adatta il colore di accento dell'app alla polarità effettiva della carta (`darkPaper`), così lazo e selezione
   * restano ad alto contrasto anche con PDF chiari in tema scuro o foglio scuro in tema chiaro (zero allocazioni).
   */
  internal fun sheetAccent(darkPaper: Boolean): Int {
    val raw = accentColor ?: return if (darkPaper) DEFAULT_DARK_ACCENT else DEFAULT_LIGHT_ACCENT
    val opaque = raw or 0xff000000.toInt()
    if (hasCachedAccent && cachedAccentRaw == opaque && cachedAccentDark == darkPaper) {
      return cachedAccentAdapted
    }
    ColorUtils.colorToHSL(opaque, accentHsl)
    if (accentHsl[1] > 0.05f) {
      accentHsl[1] = accentHsl[1].coerceAtLeast(0.45f)
    }
    accentHsl[2] = if (darkPaper) {
      accentHsl[2].coerceIn(0.66f, 0.82f)
    } else {
      accentHsl[2].coerceIn(0.32f, 0.48f)
    }
    val adapted = ColorUtils.HSLToColor(accentHsl) or 0xff000000.toInt()
    cachedAccentRaw = opaque
    cachedAccentDark = darkPaper
    cachedAccentAdapted = adapted
    hasCachedAccent = true
    return adapted
  }
  /** D49 · Sfoglio orizzontale «a libro» su note a pagine (alternativo allo scorrimento verticale continuo). */
  var horizontalPaging: Boolean = false
    private set
  internal val currentHoverPoint: ScreenPoint? get() = touch.currentHoverPoint
  val writing = WritingLine(this)
  val study = TapeStudy(this)
  val placer = TapePlacer(this)
  val listening = SheetListening(this)
  val pdfNavigation = PdfNavigation(this)
  val printed = PrintedChoice(this)
  /** The words printed on a page of a PDF, read by who knows the note. Null: here they cannot be chosen. */
  var readPrinted: ((NotePage, (PrintedWords?) -> Unit) -> Job)? = null
  /** Where a page of a PDF leads to. Without it a touch there is only a touch. */
  var readLinks: ((NotePage, (List<PrintedLink>) -> Unit) -> Job)? = null
  var onPrintedLink: (PrintedLink) -> Unit = {}
  internal val links = PrintedLinks(this)
  /** Two fingers have asked for another size, and the zoom has been locked. */
  var onZoomKept: () -> Unit = {}
  /** The title is being written, or a panel lies over the page. */
  var writesElsewhere: () -> Boolean = { false }
  /** Ctrl+C with some of them chosen. */
  var onCopyPrinted: () -> Unit = {}
  val readingMark = ReadingMatch(this)
  var recordingTime: () -> AudioAnchor? = { null }
  var recordedSince: (AudioAnchor) -> AudioAnchor? = { null }
  var bitmap: AssetBitmap = { _, _ -> null }
  var missingMedia: Set<String> = emptySet()
    set(value) {
      if (field == value) return
      commands.invalidateAccess()
      field = value
      invalidate()
      if (currentHoverPoint != null) invalidateHover()
    }
  var pages: List<NotePage> = listOf(NotePage())
    private set
  var activeIndex: Int = 0
    private set
  val page: NotePage get() = pages[activeIndex]
  var strip: PageStrip = PageStrip(pages, paginated = false)
    private set
  var tools = NotebookTools()
    private set
  var dark = false
    private set
  var paginated = false
    private set
  var transform: SheetTransform? = null
    private set
  private val toScreen = Matrix()
  private val slotMatrix = Matrix()
  private val slotRect = RectF()
  private val inkViewport = InkViewport()
  private class PageInk {
    val index = InkIndex()
    val renderer = NotebookInkRenderer(index, cachePaths = true)
  }
  private class CachedText(val width: Float, val text: PageText, val dark: Boolean, val layout: PrintText?)
  private var evictedInkBuilds = 0
  private var evictedTapeBuilds = 0
  private val pageInks = LinkedHashMap<String, PageInk>(8, 0.75f, true)
  private val pageTexts = LinkedHashMap<String, CachedText>(8, 0.75f, true)
  private val paper = PaperRenderer()
  private val touch = SheetTouch(this)
  /** Tratto in corso esposto alle prove del foglio. */
  internal val liveStroke: PenStroke? get() = touch.live()
  /** N1 · La selezione del lazo, con le maniglie e il disegno dal vivo. */
  val selection = SheetSelection(this)
  /** N1 · Inerzia, barra di scorrimento, rotellina e tasti. */
  val scroll = SheetScroll(this)
  private var pendingSelection: Set<String>? = null
  internal var selectionTurn = 0L
    private set
  /** D40 · Lo strato a bassa latenza del tratto in corso. */
  val wet = SheetWetInk(this)
  private var wetView: android.view.View? = null
  /** Contenitore opzionale esterno a `glassBackdropSource` per ospitare la SurfaceView fuori dal layer Offscreen. */
  private var wetHost: ViewGroup? = null
  /** Callback esterno per invalidare solo l'overlay leggero del cursore hover S Pen senza ridisegnare il foglio. */
  internal var onHoverInvalidate: (() -> Unit)? = null
  /** Segnala quando un gesto attivo (scrittura, scorrimento, zoom, gomma, lazo, righello) congela il backdrop vetro. */
  var onInteractingChange: (Boolean) -> Unit = {}
  private var interacting = false
  /**
   * D43 · Il colore fuori dal foglio (un grigio chiaro del tema, scuro in tema scuro). `null` è il colore della carta,
   * come quando il foglio non scendeva sotto la larghezza dello schermo.
   */
  var surround: Int? = null
    set(value) {
      if (field == value) return
      field = value
      invalidate()
      if (currentHoverPoint != null) invalidateHover()
    }
  private val paperFill = Paint()
  private var lastWidth = 0
  private var lastHeight = 0
  private var textTouch = false
  /** A closed note keeps nothing more: a contact on it while its page leaves must not draw, tap or scroll. */
  internal var noteClosed: () -> Boolean = { false }
  private var contactRefused = false
  /** Something is on the paper, also a palm which is not listened to. */
  private var handDown = false
  private var dragTarget: String? = null
  private var originalTouch: MotionEvent? = null
  private var selectionStart = 0
  private var selectionEnd = 0
  private val slop = ViewConfiguration.get(context).scaledTouchSlop
  private var overflow: Int? = null

  /**
   * D78 · Puts what has been written on these pages where it has room, with the caret: now, or also in a while if it is
   * long. False when nothing had to move.
   */
  internal var onFlowText: ((written: Set<String>, now: Boolean) -> Boolean)? = null
  /** Backspace at the beginning of a page, or Delete at its end, where the text goes through both. False when it does not. */
  internal var onEraseBetweenPages: ((forward: Boolean) -> Boolean)? = null
  /** The pages which were written last, until it is known that their text has room there. */
  private val writtenPages = linkedSetOf<String>()
  /** The ones of a change before that: their lines still to be moved are not part of what is being written now. */
  private val earlierPages = linkedSetOf<String>()
  /** What was written goes on by itself: the page changes under who writes, and the keyboard and the view stay. */
  private var keepsWriting = false
  private val flow = Runnable { flowText(now = false) }
  /** A long text which is being laid out while the screen goes on, and its pages. */
  internal var flowingAside: kotlinx.coroutines.Job? = null
  internal val pagesAside = linkedSetOf<String>()

  /** [now]: not in a moment, because the note is about to be closed, printed or shown somewhere else. */
  internal fun flowText(now: Boolean = true) {
    removeCallbacks(flow)
    if (now && flowingAside?.isActive == true) {
      flowingAside?.cancel()
      writtenPages += pagesAside
      pagesAside.clear()
    }
    if (writtenPages.isEmpty() && earlierPages.isEmpty()) return
    if (readingOnly || !paginated || onFlowText == null) {
      earlierPages.clear()
      writtenPages.clear()
      return
    }
    // The word which the keyboard still holds is not in the note yet. It asks again when it is.
    if (!editor.settled) return
    val groups = listOf(earlierPages.toSet(), writtenPages.toSet()).filter { it.isNotEmpty() }
    earlierPages.clear()
    writtenPages.clear()
    val moved = groups.count { onFlowText?.invoke(it, now) == true }
    if (moved == 0 && groups.any { page.id in it }) {
      // It stays where it is: its first line alone is taller than the page, or the note cannot have more of them.
      val end = overflowStart()
      if (end != overflow) {
        overflow = end
        onOverflow(end)
      }
    }
  }

  /** It could not be done yet: with the next change, or when the note is left. */
  internal fun flowLater(ids: Collection<String>) { earlierPages += ids }

  private fun textWritten(ids: Collection<String>) {
    if (!paginated || onFlowText == null || ids.isEmpty()) return
    writtenPages += ids
    removeCallbacks(flow)
    postDelayed(flow, FLOW_DELAY)
  }

  /** The page before or after, with the caret where the key would have taken it in one text. */
  internal fun crossPage(edge: TextEdge): Boolean {
    val up = edge == TextEdge.ABOVE || edge == TextEdge.BEFORE
    val id = pages.getOrNull(activeIndex + if (up) -1 else 1)?.id
    if (!paginated || readingOnly || id == null) return false
    val x = editor.layout?.getPrimaryHorizontal(editor.selectionEnd) ?: 0f
    // Before leaving, what was written has gone where it goes: the page is found by its name.
    flowText()
    val target = pages.indexOfFirst { it.id == id }
    if (target < 0) return true
    if (!goToPage(target)) return false
    val lines = editor.layout
    val last = editor.shownEnd
    editor.setSelection(when {
      edge == TextEdge.BEFORE -> last
      edge == TextEdge.AFTER -> 0
      lines == null || lines.text.length != editor.length() -> if (up) last else 0
      else -> lines.getOffsetForHorizontal(if (up) lines.getLineForOffset(last) else 0, x).coerceAtMost(last)
    })
    return true
  }

  /** The page [target] is the one which is being written, with its lines already there to be counted. */
  internal fun goToPage(target: Int): Boolean {
    val id = pages.getOrNull(target)?.id ?: return false
    if (target == activeIndex) return true
    if (strip.continuous) return activatePage(target, layoutTextNow = true)
    onActivePage(target)
    if (page.id != id) return false
    layOutText(page)
    requestLayout()
    return true
  }

  /** The lines of [target] now, and not when the screen is drawn. */
  private fun layOutText(target: NotePage) {
    editor.measure(MeasureSpec.makeMeasureSpec(target.width.roundToInt(), MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
    editor.layout(0, 0, editor.measuredWidth, editor.measuredHeight)
  }

  /** D79 · Words of the same text on more pages than this one. */
  internal val across = AcrossPages(this)
  internal var changeStretch: ((TextStretch, PageTextEditor.() -> Unit) -> TextStretch?)? = null

  private var seenPages: List<NotePage> = emptyList()
  private var seenSteps = 0L

  /** Words can also come from a command, as a table or a photo between two lines, or have less room on a page which was turned. */
  internal fun followText(steps: Long) {
    val before = seenPages
    val now = pages
    val changed = steps != seenSteps && before !== now && before.isNotEmpty() && paginated
    seenPages = now
    seenSteps = steps
    if (!changed) return
    val was = if (before.size == now.size && now.indices.all { before[it].id == now[it].id }) null else before.associateBy { it.id }
    textWritten(now.withIndex().filter { (i, page) ->
      val old = if (was == null) before[i] else was[page.id]
      if (old == null) page.text.value.isNotEmpty()
      else old !== page && (old.text != page.text || page.text.value.isNotEmpty() && (old.width != page.width || old.height != page.height))
    }.map { it.value.id })
  }

  /** Going back to how the note was is not writing: nothing goes on by itself from there. */
  internal fun forgetWritten(steps: Long) {
    removeCallbacks(flow)
    flowingAside?.cancel()
    pagesAside.clear()
    earlierPages.clear()
    writtenPages.clear()
    alreadyFollowed(steps)
  }

  /** The pages as they are now have nothing which has still to move. */
  internal fun alreadyFollowed(steps: Long) {
    seenPages = pages
    seenSteps = steps
  }

  internal fun keepWriting(change: () -> Unit) {
    keepsWriting = true
    try { across.holding(change) } finally { keepsWriting = false }
  }

  var lastView: DoubleArray? = null
  var lastViewPageId: String = ""
  var savedSelection: IntArray? = null
  var savedSelectionPageId: String = ""
  internal var pageCursor: PageCursor? = null

  /** The text can be shorter than when the cursor was put there. */
  private fun bringIntoText(cursor: IntArray) {
    val text = editor.text ?: return
    for (i in cursor.indices) {
      val at = cursor[i].coerceIn(0, text.length)
      cursor[i] = if (at in 1 until text.length && text[at].isLowSurrogate() && text[at - 1].isHighSurrogate()) at - 1 else at
    }
  }

  private fun useCursor(id: String) {
    val cursor = pageCursor ?: return
    savedSelection = cursor.forPage(id)
    savedSelectionPageId = id
  }
  private var revealCursor = false
  private var pageNeedsLayout = false
  private var resumeOnLayout = false
  private var switchingPage = false
  private var jumpPending: Int? = null
  private var lastVisibleSignature: List<Any>? = null
  private val visibleSignature = ArrayList<Any>()
  private val grow = Runnable {
    if (!paginated && editor.height > page.height && page.height < 10_000_000f) {
      change(page.copy(height = (editor.height + page.width / 2f).coerceAtMost(10_000_000f)))
    }
  }

  init {
    setWillNotDraw(false)
    editor.beyond = across
    editor.customSelectionActionModeCallback = object : android.view.ActionMode.Callback {
      override fun onCreateActionMode(mode: android.view.ActionMode, menu: android.view.Menu): Boolean { across.offer(menu); return true }
      override fun onPrepareActionMode(mode: android.view.ActionMode, menu: android.view.Menu): Boolean { across.offer(menu); return true }
      override fun onActionItemClicked(mode: android.view.ActionMode, item: android.view.MenuItem) = across.chosen(item) { mode.finish() }
      override fun onDestroyActionMode(mode: android.view.ActionMode) = Unit
    }
    isSaveEnabled = false
    isFocusableInTouchMode = true
    if (Build.VERSION.SDK_INT >= 33) editor.isAutoHandwritingEnabled = false
    addView(editor)
    editor.pivotX = 0f
    editor.pivotY = 0f
    editor.recordingTime = { recordingTime() }
    editor.onIncomingPhoto = receive@{ photo ->
      if (readingOnly) return@receive false
      if (tools.selected == EditorTool.TEXT || editor.isFocused) {
        val text = editor.pageText.value
        val offset = editor.selectionEnd
        if (offset !in 0..text.length || text.getOrNull(offset)?.isLowSurrogate() == true) return@receive false
        photo.cursor = PhotoCursor(text, offset)
      }
      onIncomingPhoto(page.id, visibleCenter(), photo)
    }
    editor.onChange = { text ->
      // Forward delete can edit the word under a stationary caret.
      if (text.value != page.text.value && editor.hasFocus() && !switchingPage && !readingOnly) {
        revealCursor = true
      }
      if (editor.publishingComposition) {
        // The provisional text is for the writer. Keep this view on the IME's
        // original page until Android confirms or changes the word.
        if (!readingOnly) commitPage?.invoke(page, page.copy(text = text))
      } else if (text != page.text || editor.inputBatch?.reconciling == true) {
        val id = page.id
        change(page.copy(text = text))
        if (writtenPages.isNotEmpty() && id !in writtenPages) {
          earlierPages += writtenPages
          writtenPages.clear()
        }
        textWritten(listOf(id))
      }
    }
    // Equal text can still move a photo that arrived during a delete + reinsert batch.
    editor.onUnchangedTextMoved = {
      if (commitPage != null) applyChange(page, commitPage, true, false)
    }
    editor.onOpenLink = { url -> onOpenLink(url) }
    editor.goesOn = {
      paginated && pages.getOrNull(activeIndex + 1)?.continuesText(page) == true && editor.layout?.let { lines ->
        // Where there is still room for it, the line after the return is a line like the others.
        lines.getLineBottom(lines.lineCount - 1) > page.height.toInt() - editor.totalPaddingTop - editor.totalPaddingBottom
      } != false
    }
    editor.goingOn = { page.id in writtenPages }
    editor.hasTextBeyond = { edge ->
      paginated && if (edge == TextEdge.ERASE_BEFORE) pages.getOrNull(activeIndex - 1)?.let(page::continuesText) == true
      else pages.getOrNull(activeIndex + 1)?.continuesText(page) == true
    }
    editor.comesFromAbove = {
      val above = pages.getOrNull(activeIndex - 1)
      paginated && above != null && page.continuesText(above) && above.text.value.isNotEmpty() && !above.text.value.endsWith('\n')
    }
    editor.onTextEdge = { edge ->
      if (readingOnly || !paginated) false else when (edge) {
        TextEdge.ERASE_BEFORE, TextEdge.ERASE_AFTER -> onEraseBetweenPages?.invoke(edge == TextEdge.ERASE_AFTER) == true
        else -> crossPage(edge)
      }
    }
    editor.tableProblem = { text, tables -> TextTableRenderer.problem(context, page.copy(text = text), tables, paginated) }
    editor.onEditTable = { table -> if (!readingOnly) onEditTable(page.id, table.id) }
    editor.onFocusChangeListener = OnFocusChangeListener { _, focused -> pageCursor?.focused = focused }
    editor.onCursorChange = { start, end ->
      readingMark.clear()
      if (!switchingPage && (savedSelectionPageId.isEmpty() || savedSelectionPageId == page.id)) {
        savedSelection?.let {
          it[0] = start
          it[1] = end
        }
      }
      if (editor.hasFocus()) {
        revealCursor = true
        requestLayout()
      }
    }
  }

  internal var drawStats: ColdDrawStats? = null
    set(value) {
      field = value
      paper.stats = value
      for (ink in pageInks.values) ink.index.stats = value
    }

  private fun inkFor(pageId: String): PageInk = pageInks.getOrPut(pageId) {
    PageInk().also { it.index.stats = drawStats }
  }

  private fun activeInk(): PageInk = inkFor(page.id)

  internal fun forgetTapePreview() {
    for (ink in pageInks.values) ink.renderer.forgetTapePreview()
  }

  private fun clearInkCaches() {
    for (entry in pageInks.values) {
      evictedInkBuilds += entry.renderer.geometryBuilds
      evictedTapeBuilds += entry.renderer.tapeBuilds
      entry.renderer.clear()
    }
    pageInks.clear()
    pageTexts.clear()
  }

  private fun pageTextFor(target: NotePage, darkInk: Boolean): PrintText? {
    if ((target.text.value.isBlank() && target.text.paragraphs.isEmpty() && target.text.tables.isEmpty()) ||
      target.width.roundToInt() <= 2 * NotebookTextView.MARGIN) return null
    val cached = pageTexts[target.id]
    if (cached != null && cached.width == target.width && cached.dark == darkInk &&
      (cached.text === target.text || cached.text == target.text)) {
      return cached.layout
    }
    val built = runCatching { PrintText(context, target, dark = darkInk) }.getOrNull()
    pageTexts[target.id] = CachedText(target.width, target.text, darkInk, built)
    return built
  }

  /** N2b (H3) · Trova una casella di controllo su una pagina visibile non attiva senza cambiare pagina al tocco giù. */
  internal fun checkboxAtOnPage(pageIndex: Int, point: SheetPoint): Int? {
    val target = pages.getOrNull(pageIndex) ?: return null
    return pageTextFor(target, dark && target.paperFollowsTheme)?.checkboxAt(point.x.toFloat(), point.y.toFloat())
  }

  /** N6 · Trova un URL sicuro su una pagina visibile non attiva. */
  internal fun linkAtOnPage(pageIndex: Int, point: SheetPoint): String? {
    val target = pages.getOrNull(pageIndex) ?: return null
    return pageTextFor(target, dark && target.paperFollowsTheme)?.linkAt(point.x.toFloat(), point.y.toFloat())
  }

  /** N6 · Trova una tabella su una pagina visibile non attiva. */
  internal fun tableAtOnPage(pageIndex: Int, point: SheetPoint): dev.pampa.pampanotes.core.quaderno.model.TextTable? {
    val target = pages.getOrNull(pageIndex) ?: return null
    return pageTextFor(target, dark && target.paperFollowsTheme)?.tableAt(point.x.toFloat(), point.y.toFloat())
  }

  /** N2b (M9) · Layout statico della pagina per toccare parole legate all'audio anche fuori dalla pagina attiva. */
  internal fun staticLayoutFor(target: NotePage): android.text.StaticLayout? =
    pageTextFor(target, dark && target.paperFollowsTheme)?.staticLayout

  /** N2b (M5) · Mantiene limitati i pool di inchiostro e testo senza sfrattare mai pagine attualmente visibili. */
  private fun prunePageCaches(visible: IntRange) {
    val visibleCount = if (visible.isEmpty()) 0 else visible.last - visible.first + 1
    val inkLimit = maxOf(MAX_CACHED_PAGE_INKS, visibleCount + 2)
    if (pageInks.size > inkLimit) {
      val keep = HashSet<String>(visibleCount + 1)
      keep += page.id
      for (i in visible) keep += pages[i].id
      val it = pageInks.entries.iterator()
      while (it.hasNext() && pageInks.size > inkLimit) {
        val entry = it.next()
        if (entry.key !in keep) {
          evictedInkBuilds += entry.value.renderer.geometryBuilds
          evictedTapeBuilds += entry.value.renderer.tapeBuilds
          entry.value.renderer.clear()
          it.remove()
        }
      }
    }
    val textLimit = maxOf(MAX_CACHED_PAGE_TEXTS, visibleCount + 2)
    if (pageTexts.size > textLimit) {
      val keep = HashSet<String>(visibleCount)
      for (i in visible) keep += pages[i].id
      val it = pageTexts.entries.iterator()
      while (it.hasNext() && pageTexts.size > textLimit) {
        val entry = it.next()
        if (entry.key !in keep) it.remove()
      }
    }
  }

  internal fun activeSlot(): PageStrip.Slot = strip.slot(activeIndex)

  internal fun pageScale(slot: PageStrip.Slot = activeSlot()): Double =
    (transform?.scale ?: 1.0) * slot.scale

  internal fun pageOrigin(slot: PageStrip.Slot = activeSlot()): ScreenPoint {
    val view = transform ?: return ScreenPoint(0.0, 0.0)
    return ScreenPoint(view.origin.x, view.origin.y + slot.top * view.scale)
  }

  internal fun pageToScreen(point: SheetPoint, slot: PageStrip.Slot = activeSlot()): ScreenPoint {
    val view = transform ?: return ScreenPoint(point.x, point.y)
    val s = view.scale * slot.scale
    return ScreenPoint(view.origin.x + point.x * s, view.origin.y + slot.top * view.scale + point.y * s)
  }

  internal fun screenToPage(point: ScreenPoint, slot: PageStrip.Slot = activeSlot()): SheetPoint {
    val view = transform ?: return SheetPoint(point.x, point.y)
    val s = view.scale * slot.scale
    return SheetPoint((point.x - view.origin.x) / s, (point.y - (view.origin.y + slot.top * view.scale)) / s)
  }

  internal fun pageMatrix(slot: PageStrip.Slot = activeSlot(), out: Matrix = Matrix()): Matrix {
    val view = transform
    if (view == null) {
      out.reset()
      return out
    }
    val s = (view.scale * slot.scale).toFloat()
    out.setScale(s, s)
    out.postTranslate(view.origin.x.toFloat(), (view.origin.y + slot.top * view.scale).toFloat())
    return out
  }

  internal fun pageScreenRect(slot: PageStrip.Slot = activeSlot(), out: RectF = RectF()): RectF {
    val view = transform
    if (view == null) {
      out.setEmpty()
      return out
    }
    val s = (view.scale * slot.scale).toFloat()
    val left = view.origin.x.toFloat()
    val top = (view.origin.y + slot.top * view.scale).toFloat()
    out.set(left, top, left + slot.pageWidth * s, top + slot.pageHeight * s)
    return out
  }

  internal fun slotAtScreen(point: ScreenPoint): PageStrip.Slot? {
    val view = transform ?: return null
    if (!strip.continuous) return activeSlot()
    val pt = view.toSheet(point)
    // M7 · Al 75% (D43) toccare la fascia grigia a sinistra o destra non colpisce nessuna pagina.
    if (pt.x !in 0.0..strip.width) return null
    return strip.pageAt(pt.y)
  }

  internal fun nearestSlotAtScreen(point: ScreenPoint): PageStrip.Slot {
    val view = transform ?: return activeSlot()
    if (!strip.continuous) return activeSlot()
    return strip.nearestPage(view.toSheet(point).y)
  }

  internal fun pagePointAt(point: ScreenPoint): Pair<NotePage, SheetPoint>? {
    val slot = slotAtScreen(point) ?: return null
    return pages[slot.index] to screenToPage(point, slot)
  }

  internal fun visiblePageRange(): IntRange {
    val view = transform
    if (!strip.continuous || view == null) return activeIndex..activeIndex
    val topY = (view.viewport.topPx - view.origin.y) / view.scale
    val bottomY = (view.viewport.topPx + view.viewport.heightPx - view.origin.y) / view.scale
    return strip.visibleRange(topY, bottomY)
  }

  internal fun visiblePages(): List<NotePage> {
    val range = visiblePageRange()
    if (range.isEmpty()) return listOf(page)
    return List(range.last - range.first + 1) { pages[range.first + it] }
  }

  internal fun prefetchPages(): List<NotePage> {
    if (!strip.continuous) {
      if (!paginated || !horizontalPaging || pages.size <= 1) return emptyList()
      val adjacent = ArrayList<NotePage>(2)
      if (activeIndex > 0) adjacent += pages[activeIndex - 1]
      if (activeIndex + 1 < pages.size) adjacent += pages[activeIndex + 1]
      return adjacent
    }
    val range = visiblePageRange()
    if (range.isEmpty()) return emptyList()
    val result = ArrayList<NotePage>(2)
    if (range.first > 0) result += pages[range.first - 1]
    if (range.last + 1 < pages.size) result += pages[range.last + 1]
    return result
  }

  internal fun onScrollSettled() {
    if (width > 0 && height > 0 && transform != null) notifyVisiblePages(force = true)
  }

  internal var visibleImageAssets: Set<Asset> = emptySet()
    private set
  internal var loadableImageAssets: Set<Asset> = emptySet()
    private set
  internal var wantedImageAssets: Set<Asset> = emptySet()
    private set
  private val visiblePhotos = HashSet<Asset>()
  private val wantedPhotos = HashSet<Asset>()
  private val photoClip = RectF()
  private val photoViewport = RectF()
  private val photoArea = RectF()
  private val photoPage = Matrix()
  private val photoPlacement = Matrix()
  private val photoInverse = Matrix()
  private val localClip = RectF()

  // Dopo il test sugli assi dello schermo, controlla anche i due assi locali della foto.
  // Il solo rettangolo circoscritto include angoli vuoti quando la foto è ruotata.
  private fun intersectsPhoto(image: PageImage): Boolean {
    localClip.set(photoClip)
    if (!localClip.intersect(photoViewport) || !photoPlacement.invert(photoInverse)) return false
    photoInverse.mapRect(localClip)
    return localClip.intersects(image.left, image.top, image.left + image.width, image.top + image.height)
  }

  /** La fascia aggiuntiva trattiene le richieste al bordo. Solo il disegno e le anteprime ne avviano di nuove. */
  private fun updateImageAssets() {
    visiblePhotos.clear()
    wantedPhotos.clear()
    val view = transform
    if (view != null) {
      val viewport = view.viewport
      photoViewport.set(viewport.leftPx.toFloat(), viewport.topPx.toFloat(),
        (viewport.leftPx + viewport.widthPx).toFloat(), (viewport.topPx + viewport.heightPx).toFloat())
      val dx = photoViewport.width() / 2
      val dy = photoViewport.height() / 2
      val range = if (!strip.continuous) activeIndex..activeIndex else strip.visibleRange(
        (photoViewport.top - dy - view.origin.y) / view.scale, (photoViewport.bottom + dy - view.origin.y) / view.scale)
      for (index in range) {
        val current = pages[index]
        if (current.images.isEmpty()) continue
        val slot = strip.slot(index)
        pageScreenRect(slot, photoClip)
        val left = photoClip.left
        val top = photoClip.top
        val scale = (view.scale * slot.scale).toFloat()
        if (!photoClip.intersect(photoViewport.left - dx, photoViewport.top - dy,
            photoViewport.right + dx, photoViewport.bottom + dy)) continue
        val live = if (index == activeIndex) selection.live() else null
        var matrixReady = false
        for (image in current.images) {
          val lifted = if (live != null && image.id in live.lifted.ids) live.matrix else null
          if (image.rotation == 0f && lifted == null) {
            photoArea.set(left + image.left * scale, top + image.top * scale,
              left + (image.left + image.width) * scale, top + (image.top + image.height) * scale)
          } else {
            // Stesso ordine di PaperRenderer: pagina, selezione sollevata, rotazione della foto.
            if (!matrixReady) {
              pageMatrix(slot, photoPage)
              matrixReady = true
            }
            photoArea.set(image.left, image.top, image.left + image.width, image.top + image.height)
            photoPlacement.set(photoPage)
            if (lifted != null) photoPlacement.preConcat(lifted)
            if (image.rotation != 0f) photoPlacement.preRotate(image.rotation, photoArea.centerX(), photoArea.centerY())
            photoPlacement.mapRect(photoArea)
          }
          if (!photoArea.intersect(photoClip)) continue
          wantedPhotos += image.asset
          if (RectF.intersects(photoViewport, photoArea) &&
            (image.rotation == 0f && lifted == null || intersectsPhoto(image))) visiblePhotos += image.asset
        }
      }
    }
    // Le copie pubblicate sono immutabili per chi conserva la firma o la usa nella LRU.
    if (visiblePhotos != visibleImageAssets) visibleImageAssets = visiblePhotos.toSet()
    // Solo la selezione può avviare letture fuori vista, anche dopo aver scorso via la pagina.
    if (view != null && selection.ids.isNotEmpty()) for (image in page.images) {
      if (image.id in selection.ids) {
        visiblePhotos += image.asset
        wantedPhotos += image.asset
      }
    }
    if (visiblePhotos == visibleImageAssets) loadableImageAssets = visibleImageAssets
    else if (visiblePhotos != loadableImageAssets) loadableImageAssets = visiblePhotos.toSet()
    if (wantedPhotos != wantedImageAssets) wantedImageAssets = wantedPhotos.toSet()
  }

  internal fun onPhotoTransformChanged(force: Boolean = false) {
    if (transform != null) notifyVisiblePages(force)
  }

  private fun notifyVisiblePages(force: Boolean = false) {
    val visible = visiblePages()
    val prefetch = prefetchPages()
    val signature = visibleSignature
    signature.clear()
    for (p in visible) {
      signature.add(p.id)
      p.pdf?.let { signature.add(it) }
    }
    updateImageAssets()
    signature.add(visibleImageAssets)
    signature.add(wantedImageAssets)
    signature.add(loadableImageAssets)
    signature.add("|")
    for (p in prefetch) {
      signature.add(p.id)
      p.pdf?.let { signature.add(it) }
    }
    if (!force && signature == lastVisibleSignature) return
    lastVisibleSignature = signature.toList()
    onVisiblePages(visible, prefetch)
  }

  fun bind(page: NotePage, tools: NotebookTools, dark: Boolean, paginated: Boolean) {
    bind(listOf(page), 0, tools, dark, paginated)
  }

  /**
   * N2b (D49) · Lega l'intera lista delle pagine e la pagina attiva [index].
   * Sulle note a più pagine (`paginated && pages.size > 1`), cambiare pagina verso un'altra pagina della stessa nota
   * conserva lo zoom e scorre la striscia alla pagina chiesta; se la lista cambia attorno alla pagina attiva
   * (riordino, inserimento, sync) la vista resta ancorata allo stesso punto locale della pagina attiva.
   * Impostare [fromLibrary] già al primo bind del salto per evitare il focus automatico di Tastiera.
   */
  fun bind(
    pages: List<NotePage>,
    index: Int,
    tools: NotebookTools,
    dark: Boolean,
    paginated: Boolean,
    horizontalPaging: Boolean = false,
    fromLibrary: Boolean = false,
  ) {
    require(pages.isNotEmpty())
    editor.onSettled = null
    val safeIndex = index.coerceIn(pages.indices)
    val page = pages[safeIndex]
    val oldPage = this.page
    if (oldPage !== page) commands.cancelCut()
    val oldStrip = this.strip
    val oldView = this.transform
    val sameNote = pages.any { oldStrip.slotById(it.id) != null }
    val continuousScroll = !horizontalPaging
    val replaced = page.id != oldPage.id || page.width != oldPage.width || page.pdfTurns != oldPage.pdfTurns
    if (replaced) across.pageChanged()
    val geometryChanged = !oldStrip.matchesGeometry(pages, paginated, continuousScroll, safeIndex)
    if (geometryChanged) touch.checkErasing(pages, paginated, continuousScroll, safeIndex)
    val nextStrip = if (geometryChanged) {
      PageStrip(pages, paginated, continuousScroll = continuousScroll, activeIndex = safeIndex)
    } else oldStrip
    val writingOn = keepsWriting && sameNote
    val continuousJump = replaced && nextStrip.continuous && sameNote && oldView != null && !writingOn
    val stays = replaced && writingOn && oldView != null
    // display() can populate an initially empty view before the first layout.
    val restoring = replaced && !continuousJump && !writingOn && hasReadingPoint(page.id)
    // A history command may bind a different page before Compose has replaced its
    // saveable state. Never apply the previous page's highlighted range to this text.
    if (replaced) useCursor(page.id)
    val cursor = savedSelection?.takeIf {
      replaced && (savedSelectionPageId.isEmpty() || savedSelectionPageId == page.id)
    }?.copyOf()
    if (this.tools.drawWithFinger && !tools.drawWithFinger) touch.cancelFingerDrawing()
    val switched = this.tools.selected != tools.selected
    val leavingText = switched && this.tools.selected == EditorTool.TEXT
    if (leavingText) across.leave()
    if (replaced || switched || page.pdf != oldPage.pdf) {
      pdfNavigation.clear()
      printed.clear()
    }
    if (replaced || switched || page.text != oldPage.text) readingMark.clear()
    if (replaced || switched || dark != this.dark || oldPage !== page || tools != this.tools) wet.handoff()
    if (replaced || switched) {
      cancelTextContact()
      touch.reset()
      study.cancel()
      if (replaced) scroll.reset()
    }
    if (replaced || switched || !tools.writingGuide || page.strokes !== oldPage.strokes) writing.reset()
    val toolsChanged = tools != this.tools
    val darkChanged = dark != this.dark
    if (darkChanged || replaced) releaseEyedropperSnapshot()
    if (toolsChanged) invalidate()
    if (replaced) {
      overflow = null
      if (stays) Unit
      else if (!continuousJump) {
        transform = null
        pageNeedsLayout = true
        resumeOnLayout = restoring
        clearInkCaches()
      } else {
        jumpPending = safeIndex
      }
      clearSelection()
      editor.finishEditing()
      // The keys which are already on their way are for the same text, which is on this page now.
      if (writingOn) editor.movePageInput() else editor.invalidatePageInput()
    }
    val pagesIdentical = this.pages === pages ||
      (this.pages.size == pages.size && pages.indices.all { this.pages[it] === pages[it] })
    if (pagesIdentical && this.pages !== pages) this.pages = pages
    val listChanged = !pagesIdentical || this.activeIndex != safeIndex || geometryChanged
    if (oldPage !== page || dark != this.dark || listChanged) {
      val bound = if (replaced) {
        switchingPage = true
        try { editor.bind(page.text, dark && page.paperFollowsTheme) } finally { switchingPage = false }
      } else editor.bind(page.text, dark && page.paperFollowsTheme)
      if (bound) {
        if (geometryChanged && !replaced) scroll.reset()
        study.bind(oldPage, page, sameNote = sameNote && nextStrip.continuous)
        if (sameNote && !pagesIdentical) study.prunePages(pages, page.id)
        this.pages = pages
        this.activeIndex = safeIndex
        this.strip = nextStrip
        touch.rebaseErasing()
        if (!sameNote) clearInkCaches()
        if (!replaced) selection.refresh(page)
        pendingSelection?.let { ids ->
          if (page.holds(ids)) {
            pendingSelection = null
            if (!selection.active && !touch.isInteracting) selection.select(ids, page)
          }
        }
      } else if (!replaced) {
        // M6 · Finché il batch IME è aperto non aggiorniamo strip o vista: riproveremo appena il batch finisce.
        this.paginated = paginated
        this.horizontalPaging = horizontalPaging
        this.dark = dark
        this.tools = tools
        editor.onSettled = { bind(pages, safeIndex, tools, dark, paginated, horizontalPaging, fromLibrary) }
        return
      } else {
        post { if (this.page.id != page.id) requestLayout() }
        return
      }
      val needsLayout = geometryChanged || dark != this.dark ||
        oldPage.width != page.width || oldPage.height != page.height || oldPage.text != page.text
      if (needsLayout) requestLayout()
      invalidate()
    }
    this.paginated = paginated
    this.horizontalPaging = horizontalPaging
    this.dark = dark
    val reschedule = tools.keepGuide != this.tools.keepGuide
    this.tools = tools
    if (reschedule) writing.schedule()
    if ((toolsChanged || darkChanged || replaced) && currentHoverPoint != null) invalidateHover()
    if (!replaced && geometryChanged && oldView != null && sameNote && (oldStrip.continuous || nextStrip.continuous)) {
      val anchored = anchorView(oldStrip, nextStrip, oldView, page.id)
      if (anchored != null && width > 0 && height > 0) display(anchored)
    } else if (stays) {
      // The paper does not move: the caret is on the page below, and is brought into sight if it is not.
      val anchor = (if (pages.any { it.id == oldPage.id }) oldPage else page).id
      if (width > 0 && height > 0) display((if (nextStrip.continuous || oldStrip.continuous) anchorView(oldStrip, nextStrip, oldView!!, anchor) else null)
        // A page at a time: the other one is at its top, as large as this one was.
        ?: rebuiltForJump(nextStrip, safeIndex, if (nextStrip.continuous) nextStrip.height else shownHeight(), viewport(), oldView!!))
    } else if (continuousJump) {
      if (width > 0 && height > 0) {
        jumpPending = null
        display(rebuiltForJump(nextStrip, safeIndex, nextStrip.height, viewport(), oldView!!))
        // H3 · In scorrimento continuo su pagine di pari dimensioni `onLayout` può non rieseguirsi: aggiorna l'evidenziazione.
        listening.laidOut()
      }
    } else if (replaced) {
      cursor?.let(::bringIntoText)
      editor.setSelection(cursor?.get(0) ?: 0, cursor?.get(1) ?: 0)
      if (width > 0 && height > 0) display(initialView(if (nextStrip.continuous) nextStrip.height else page.height.toDouble()))
    } else if (listChanged && width > 0 && height > 0) {
      notifyVisiblePages()
    }
    if (!replaced) transform?.let(::writeLastView)
    if (replaced && (continuousJump || stays)) {
      cursor?.let(::bringIntoText)
      editor.setSelection(cursor?.get(0) ?: 0, cursor?.get(1) ?: 0)
    }
    if (writingOn && !replaced && page.text != oldPage.text) {
      editor.movePageInput()
      if (editor.isFocused) context.getSystemService(InputMethodManager::class.java)?.restartInput(editor)
    }
    if (writingOn && replaced && !switched) {
      if (editor.isFocused) context.getSystemService(InputMethodManager::class.java)?.restartInput(editor)
    } else if (switched || replaced) {
      if (tools.selected == EditorTool.TEXT) {
        if (replaced && editor.isFocused) context.getSystemService(InputMethodManager::class.java)?.restartInput(editor)
        // La visita dalla biblioteca arriva dopo il bind. Non anticiparla aprendo la tastiera.
        if (!fromLibrary) editor.focusForTyping()
      } else if (leavingText || editor.hasFocus()) {
        // Compose may have cleared focus already, while Android still serves the old connection.
        editor.finishEditing()
        editor.invalidatePageInput()
        editor.clearFocus()
        requestFocus()
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
      }
    }
    if (replaced && !fromLibrary && !writingOn) pageCursor?.resumeTyping(this, cursor)
    // Rebinding a saved selection can request a cursor reveal as if it were user input.
    // Once the page is bound, a new tap, key or change of selection can request it again.
    if (restoring) revealCursor = false
    if (!across.moving) across.sync()
  }

  /** N2b (H5) · Ricostruisce la vista ancorata alla stessa pagina anche al passaggio 2→1 pagine. */
  private fun anchorView(oldStrip: PageStrip, nextStrip: PageStrip, oldView: SheetTransform, activeId: String): SheetTransform? {
    val anchored = nextStrip.anchorFrom(oldStrip, oldView, activeId) ?: return null
    if (nextStrip.continuous) return anchored
    val extent = shownHeight()
    return if (extent == anchored.sheetHeight) anchored
      else SheetTransform(nextStrip.width, extent, anchored.viewport, anchored.maxZoom, anchored.zoom, anchored.readingPoint)
  }

  /** N2b (H5) · Ricostruisce la vista per un salto esplicito calcolando la scala rispetto a [targetStrip]. */
  private fun rebuiltForJump(
    targetStrip: PageStrip, targetIndex: Int, extent: Double, vp: Viewport, base: SheetTransform,
  ): SheetTransform {
    val nextScale = ((vp.widthPx - 2.0 * vp.marginPx) / targetStrip.width) * base.zoom
    val targetPoint = targetStrip.readingPointForTop(targetIndex, vp.heightPx / nextScale)
    return SheetTransform(targetStrip.width, extent, vp, base.maxZoom, base.zoom, targetPoint)
  }

  private fun rebuiltForWidth(targetStrip: PageStrip, extent: Double, vp: Viewport, base: SheetTransform): SheetTransform =
    SheetTransform(targetStrip.width, extent, vp, base.maxZoom, base.zoom,
      SheetPoint(base.readingPoint.x.coerceIn(0.0, targetStrip.width), base.readingPoint.y.coerceIn(0.0, extent)))

  /**
   * N2b · Attiva una pagina già visibile nella striscia (per scorrimento o per un tocco diretto su di essa)
   * senza spostare la vista e senza fermare un eventuale lancio o la barra di scorrimento.
   */
  internal fun activatePage(targetIndex: Int, notifySession: Boolean = true, layoutTextNow: Boolean = false): Boolean {
    if (targetIndex !in pages.indices || targetIndex == activeIndex) return false
    across.pageChanged()
    cancelTextContact()
    touch.coordinatesChanging(leavingPage = true)
    val oldPage = page
    val target = pages[targetIndex]
    wet.handoff()
    touch.clearLaser()
    pdfNavigation.clear()
    readingMark.clear()
    writing.reset()
    clearSelection()
    overflow = null
    editor.finishEditing()
    editor.invalidatePageInput()
    switchingPage = true
    val bound = try {
      editor.bind(target.text, dark && target.paperFollowsTheme)
    } finally {
      switchingPage = false
    }
    if (!bound) return false
    study.bind(oldPage, target, sameNote = strip.continuous)
    activeIndex = targetIndex
    useCursor(target.id)
    if (!strip.continuous) {
      strip = PageStrip(pages, paginated, continuousScroll = !horizontalPaging, activeIndex = targetIndex)
    }
    val length = editor.length()
    switchingPage = true
    try { editor.setSelection(0, 0.coerceAtMost(length)) } finally { switchingPage = false }
    // H2 · Dopo `invalidatePageInput()` la vecchia `InputConnection` è ritirata: se l'editor ha ancora il fuoco
    // dobbiamo riaprirla sulla nuova pagina perché la tastiera continui a scrivere.
    if (editor.isFocused) {
      context.getSystemService(InputMethodManager::class.java)?.restartInput(editor)
    }
    if (layoutTextNow) layOutText(target)
    transform?.let { view ->
      placeActive(view)
      writeLastView(view)
    }
    if (layoutTextNow || oldPage.width != target.width || oldPage.text != target.text) requestLayout()
    invalidate()
    if (notifySession) onActivePage(targetIndex)
    return true
  }

  /** N2b / D49 · Porta esplicitamente la cima della pagina [index] in cima alla vista (griglia, frecce, salto). */
  fun scrollToPage(index: Int) {
    readingMark.clear()
    val safe = index.coerceIn(pages.indices)
    scroll.reset()
    wet.handoff()
    if (safe != activeIndex) activatePage(safe, notifySession = true)
    val view = transform
    if (width > 0 && height > 0 && view != null) {
      jumpPending = null
      val extent = if (strip.continuous) strip.height else shownHeight()
      display(rebuiltForJump(strip, safe, extent, view.viewport, view))
    } else {
      jumpPending = safe
      requestLayout()
    }
  }

  /** The page, how large it is and which of its points is being read. */
  internal fun placeNow(): Pair<String, DoubleArray>? = transform?.let { view ->
    val point = activeSlot().toPage(view.readingPoint)
    page.id to doubleArrayOf(view.zoom, point.x, point.y)
  }

  internal fun canLookAt(page: String): Boolean =
    width > 0 && height > 0 && !touch.contact && !touch.isInteracting && pages.any { it.id == page }

  /** Shows a place which another sheet of the same note was showing. */
  internal fun lookAt(place: Pair<String, DoubleArray>) {
    val (id, at) = place
    val index = pages.indexOfFirst { it.id == id }
    if (index < 0) return
    readingMark.clear()
    scroll.reset()
    wet.handoff()
    if (index != activeIndex && !activatePage(index)) return
    display(SheetTransform(strip.width, if (strip.continuous) strip.height else shownHeight(), viewport(), zoom = at[0],
      readingPoint = activeSlot().toStrip(SheetPoint(at[1], at[2]))))
  }

  /** D49 · Cambia pagina avanti/indietro nello sfoglio orizzontale a libro. */
  internal fun flipPage(delta: Int): Boolean {
    if (!paginated || pages.size <= 1) return false
    val target = activeIndex + delta
    if (target !in pages.indices) return false
    scroll.stop()
    wet.handoff()
    onActivePage(target)
    return true
  }

  internal fun change(next: NotePage, invalidateNow: Boolean = true, forcePhotoUpdate: Boolean = false) =
    applyChange(next, commitPage, invalidateNow, forcePhotoUpdate)

  internal fun erase(pass: PageEraser) {
    if (readingOnly) return
    val commit = commitErase
    if (commit == null) {
      // A standalone sheet may have only the single-page callback.
      pass.preview(page)?.takeIf { it.changed }?.let { change(it.result()) }
      return
    }
    val accepted = commit(pass) ?: return
    if (accepted !== pages) {
      bind(accepted, activeIndex, tools, dark, paginated, horizontalPaging)
      onChange(page)
    }
  }

  internal fun cut(next: NotePage) = applyChange(next, commitCut ?: commitPage, true, false)

  private fun applyChange(
    next: NotePage, commit: ((NotePage, NotePage) -> NotePage?)?, invalidateNow: Boolean, forcePhotoUpdate: Boolean,
  ) {
    if (readingOnly || (next == page && editor.inputBatch?.shiftsOffsets != true && editor.inputBatch?.reconciling != true)) return
    val accepted = if (commit == null) next else commit(page, next) ?: return
    if (accepted === page) return
    commands.cancelCut()
    val before = page
    editor.onSettled = null
    val updated = pages.toMutableList().apply { set(activeIndex, accepted) }
    if (accepted.text != next.text && !editor.bind(accepted.text, dark && accepted.paperFollowsTheme)) {
      // A height or ink change can return a newly arrived photo. Never advance
      // the sheet's text past the editable while it still owns an IME batch.
      editor.onSettled = { bind(updated, activeIndex, tools, dark, paginated, horizontalPaging) }
      onChange(accepted)
      return
    }
    study.bind(before, accepted, sameNote = strip.continuous)
    pages = updated
    val sizeChanged = accepted.width != before.width || accepted.height != before.height
    if (sizeChanged) {
      scroll.reset()
      strip = PageStrip(pages, paginated, continuousScroll = !horizontalPaging, activeIndex = activeIndex)
    }
    selection.refresh(accepted)
    if (forcePhotoUpdate || before.images !== accepted.images) onPhotoTransformChanged(forcePhotoUpdate)
    val textChanged = accepted.text != before.text
    if (textChanged || accepted.id != before.id || accepted.width != before.width) readingMark.clear()
    val layoutChanged = sizeChanged || textChanged
    if (layoutChanged) requestLayout()
    if (invalidateNow || layoutChanged) invalidate()
    onChange(accepted)
  }

  private fun retirePendingSelection() {
    selectionTurn++
    pendingSelection = null
  }

  fun clearSelection() {
    if (!across.moving) across.clear()
    retirePendingSelection()
    selection.clear()
    printed.clear()
  }

  fun selectedObjects(): Pair<Set<String>, RectF>? =
    if (selection.ids.isEmpty()) null else selection.ids.toSet() to RectF(selection.area)

  /** N1 · Sceglie gli oggetti appena incollati, anche se la pagina che li contiene non è ancora arrivata al foglio. */
  fun selectWhenShown(ids: Set<String>) {
    if (ids.isEmpty() || selection.active || touch.isInteracting) return
    if (page.holds(ids)) {
      pendingSelection = null
      selection.select(ids)
    } else pendingSelection = ids
  }

  private fun NotePage.holds(ids: Set<String>): Boolean {
    val present = HashSet<String>(strokes.size + images.size)
    strokes.forEach { present += it.id }
    images.forEach { present += it.id }
    return present.containsAll(ids)
  }

  fun showWheel(at: ScreenPoint? = null) {
    if (readingOnly || eyedropperActive) return
    // MEDIUM #12 · Rifiuta sempre rilasci fuori dalla viewport prima di applicare lo spostamento mancino.
    if (at != null && (at.x !in 0.0..width.toDouble() || at.y !in 0.0..height.toDouble())) return
    wet.handoff()
    val dp = resources.displayMetrics.density
    val radius = dp * 136.0
    // Keep the release itself in the neutral centre even in left-handed mode.
    val target = when {
      at == null -> ScreenPoint(if (leftHanded) width * 0.28 else width / 2.0, height / 2.0)
      leftHanded -> ScreenPoint((at.x + dp * 14).coerceIn(0.0, width.toDouble()), at.y)
      else -> at
    }
    val placement = transform?.placeWheel(target, radius) ?: return
    touch.interruptWheel()
    onWheel(if (at == null) placement else placement.copy(anchor = at))
  }

  /** The tool dock and the sheet can have different horizontal insets. */
  fun showWheelFromDock(windowX: Float) {
    if (!windowX.isFinite() || height == 0) return showWheel()
    val location = IntArray(2)
    getLocationInWindow(location)
    showWheel(ScreenPoint((windowX - location[0]).toDouble().coerceIn(0.0, width.toDouble()), height.toDouble()))
  }

  fun visibleCenter(): SheetPoint = transform?.let {
    val point = screenToPage(it.viewport.center)
    if (strip.continuous) SheetPoint(
      point.x.coerceIn(0.0, page.width.toDouble()),
      point.y.coerceIn(0.0, page.height.toDouble()),
    ) else point
  } ?: SheetPoint(page.width / 2.0, page.height / 2.0)

  /** What is seen of the page, in its own units. */
  fun visibleArea(): RectF? = transform?.viewport?.let { view ->
    val from = screenToPage(ScreenPoint(view.leftPx, view.topPx))
    val to = screenToPage(ScreenPoint(view.leftPx + view.widthPx, view.topPx + view.heightPx))
    RectF(from.x.toFloat(), from.y.toFloat(), to.x.toFloat(), to.y.toFloat()).takeIf { it.intersect(0f, 0f, page.width, if (paginated) page.height else shownHeight().toFloat()) }
  }

  /** Also when it is long because of its words, before the paper has grown under them. */
  val isTallerThanAnImage get() = page.copy(height = shownHeight().toFloat()).isTallerThanAnImage

  fun restore(point: SheetPoint, zoom: Double) {
    scroll.reset()
    if (width <= 0 || height <= 0) return
    val extent = if (strip.continuous) strip.height else shownHeight()
    display(SheetTransform(strip.width, extent, viewport(), zoom = zoom, readingPoint = activeSlot().toStrip(point)))
  }

  private fun viewport() = Viewport(width.toDouble(), height.toDouble())

  // The slot and the scroll offset can move in opposite directions during reflow.
  // Compare the actual page-to-screen mapping last applied to the editor.
  private fun movesPaper(view: SheetTransform): Boolean {
    val slot = activeSlot()
    return editor.scaleX != (view.scale * slot.scale).toFloat() ||
      abs(editor.translationX - view.origin.x.toFloat()) > .001f ||
      abs(editor.translationY - (view.origin.y + slot.top * view.scale).toFloat()) > .001f
  }

  private fun placeActive(view: SheetTransform) {
    val slot = activeSlot()
    val scale = (view.scale * slot.scale).toFloat()
    val originX = view.origin.x.toFloat()
    val originY = (view.origin.y + slot.top * view.scale).toFloat()
    if (movesPaper(view)) {
      cancelTextContact()
      touch.coordinatesChanging()
    }
    toScreen.setScale(scale, scale)
    toScreen.postTranslate(originX, originY)
    editor.scaleX = scale
    editor.scaleY = scale
    editor.translationX = originX
    editor.translationY = originY
  }

  private fun writeLastView(view: SheetTransform) {
    val local = activeSlot().toPage(view.readingPoint)
    val x = local.x.coerceIn(-10_000_000.0, 10_000_000.0)
    val y = local.y.coerceIn(-10_000_000.0, 10_000_000.0)
    val sink = onReadingView
    if (sink != null) {
      sink(page.id, view.zoom, x, y)
    } else if (lastViewPageId.isEmpty() || lastViewPageId == page.id) {
      lastView?.let {
        it[0] = view.zoom
        it[1] = x
        it[2] = y
      }
    }
  }

  internal fun syncActivePageFromScroll(view: SheetTransform) {
    if (!strip.continuous || pages.size <= 1) return
    val topY = (view.viewport.topPx - view.origin.y) / view.scale
    val bottomY = (view.viewport.topPx + view.viewport.heightPx - view.origin.y) / view.scale
    if (editor.hasFocus() && tools.selected == EditorTool.TEXT) {
      val current = activeSlot()
      if (current.bottom > topY && current.top < bottomY) return
      editor.finishEditing()
      editor.invalidatePageInput()
      editor.clearFocus()
      requestFocus()
      context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
    }
    val target = strip.activeIndex(topY, bottomY, activeIndex)
    if (target != activeIndex) activatePage(target, notifySession = true)
  }

  internal fun display(requested: SheetTransform, fromScroll: Boolean = false) {
    val view = touch.viewForDisplay(requested)
    if (view !== transform) study.frame = null
    val before = transform
    val viewMoved = before != null && (before.scale != view.scale || before.origin != view.origin)
    if (viewMoved) wet.handoff()
    transform = view
    if (fromScroll) {
      listening.onPan()
      syncActivePageFromScroll(view)
    }
    placeActive(view)
    writeLastView(view)
    notifyVisiblePages()
    if (before != null && before.origin != view.origin) announceScroll()
    invalidate()
    if (viewMoved && currentHoverPoint != null) invalidateHover()
  }

  private var scrollAnnounced = false
  private val scrolled = Runnable {
    scrollAnnounced = false
    val view = transform ?: return@Runnable
    @Suppress("DEPRECATION")
    val event = if (Build.VERSION.SDK_INT >= 30) AccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED)
      else AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_SCROLLED)
    onInitializeAccessibilityEvent(event)
    event.scrollY = (view.viewport.topPx - view.origin.y).roundToInt().coerceAtLeast(0)
    event.maxScrollY = (view.sheetHeight * view.scale - view.viewport.heightPx).roundToInt().coerceAtLeast(0)
    event.scrollX = (view.viewport.leftPx - view.origin.x).roundToInt().coerceAtLeast(0)
    event.maxScrollX = (view.sheetWidth * view.scale - view.viewport.widthPx).roundToInt().coerceAtLeast(0)
    sendAccessibilityEventUnchecked(event)
  }

  /** N1 · TalkBack sente che la nota è scorsa (al più un annuncio ogni 100 ms, come le liste). */
  private fun announceScroll() {
    if (scrollAnnounced || context.getSystemService(AccessibilityManager::class.java)?.isEnabled != true) return
    scrollAnnounced = true
    postDelayed(scrolled, SCROLL_ANNOUNCE_MS)
  }

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
    wetView?.takeIf { it.parent === this }?.measure(
      MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY),
    )
    editor.measure(MeasureSpec.makeMeasureSpec(page.width.roundToInt(), MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
  }

  private fun hasReadingPoint(id: String) = (lastViewPageId.isEmpty() || lastViewPageId == id) &&
    (lastView?.get(0) ?: 0.0) > 0

  private fun initialView(extent: Double): SheetTransform {
    lastView?.takeIf { hasReadingPoint(page.id) }?.let {
      return SheetTransform(strip.width, extent, viewport(), zoom = it[0],
        readingPoint = activeSlot().toStrip(SheetPoint(it[1], it[2])))
    }
    val base = SheetTransform(strip.width, extent, viewport())
    if (!strip.continuous || activeIndex == 0) return base
    val target = strip.readingPointForTop(activeIndex, viewport().heightPx / base.scale)
    return SheetTransform(strip.width, extent, viewport(), readingPoint = target)
  }

  /** The button may still show the previous layout when finishing a composition. */
  internal fun measuredOverflow(): Int? {
    editor.measure(MeasureSpec.makeMeasureSpec(page.width.roundToInt(), MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
    return overflowStart()
  }

  /** The paper, with what comes out of it below if there is something to see: not for the return which begins the next page. */
  private fun shownHeight(): Double =
    if (editor.measuredHeight <= page.height || paginated && !spills()) page.height.toDouble() else editor.measuredHeight.toDouble()

  /** Some words are out of the page, or who writes is. */
  private fun spills(): Boolean {
    if (!paginated || editor.measuredHeight <= page.height) return false
    val start = firstLineOut() ?: return false
    return page.text.showsFrom(start) || editor.hasFocus() && editor.selectionEnd >= start && !(editor.goesOn() && editor.selectionEnd == editor.length())
  }

  private fun overflowStart(): Int? = firstLineOut()?.takeIf { page.text.showsFrom(it) }

  private fun firstLineOut(): Int? {
    if (!paginated || editor.measuredHeight <= page.height || editor.length() == 0) return null
    val lines = editor.layout ?: return null
    val room = (page.height.toInt() - editor.totalPaddingTop - editor.totalPaddingBottom).coerceAtLeast(0)
    val lastLine = lines.getLineForVertical(room)
    return if (lines.getLineBottom(lastLine) <= room) null else lines.getLineStart(lastLine)
  }

  override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
    val resized = width != lastWidth || height != lastHeight
    if (resized) scroll.reset()
    if (width <= 0 || height <= 0) return
    editor.layout(0, 0, editor.measuredWidth, editor.measuredHeight)
    wetView?.takeIf { it.parent === this }?.layout(0, 0, width, height)
    val extent = if (strip.continuous) strip.height else shownHeight()
    // The true height of overflowing text is only known at this point. Applying the old
    // nominal bottom first would overwrite the user's saved reading point.
    val resuming = pageNeedsLayout && resumeOnLayout
    resumeOnLayout = false
    var next = if (pageNeedsLayout) initialView(extent) else transform ?: initialView(extent)
    pageNeedsLayout = false
    if (resized) {
      releaseEyedropperSnapshot()
      next = next.withViewport(viewport())
      lastWidth = width
      lastHeight = height
      ruler = ruler?.resizedForViewport(width.toDouble(), height.toDouble(), resources.displayMetrics.density.toDouble())
    }
    if (rulerVisible && ruler == null) {
      ruler = SheetRuler.centeredIn(width.toDouble(), height.toDouble(), resources.displayMetrics.density.toDouble())
    }
    // Il testo può aver cambiato l'altezza scorrevole senza modificare la carta.
    if (next.sheetWidth != strip.width || next.sheetHeight != extent) {
      scroll.reset()
      next = if (next.sheetWidth != strip.width) rebuiltForWidth(strip, extent, viewport(), next)
        else next.withSheetHeight(extent)
    }
    jumpPending?.let { targetIndex ->
      jumpPending = null
      next = rebuiltForJump(strip, targetIndex, extent, next.viewport, next)
    }
    val textEnd = overflowStart()
    if (writtenPages.isNotEmpty() && onFlowText != null) {
      // Out of the page nobody sees what is written: it goes on at once. What has room again can wait for a pause.
      if (page.id in writtenPages && spills()) {
        removeCallbacks(flow)
        post(flow)
      }
    } else if (overflow != textEnd) {
      overflow = textEnd
      post { onOverflow(overflow) }
    }
    if (editor.hasFocus() && (revealCursor || resized && !resuming)) {
      editor.cursorRect()?.let { cursor ->
        val old = transform
        val slot = activeSlot()
        // Resizing for the dock or immersive mode must not drag a manually scrolled
        // page back to a distant caret. New typing still always reveals the caret.
        if (!revealCursor && old != null) {
          val oldScale = old.scale * slot.scale
          val oldOriginX = old.origin.x
          val oldOriginY = old.origin.y + slot.top * old.scale
          if (oldOriginY + cursor.bottom * oldScale < 0 ||
            oldOriginY + cursor.top * oldScale > old.viewport.heightPx ||
            oldOriginX + cursor.right * oldScale < 0 ||
            oldOriginX + cursor.left * oldScale > old.viewport.widthPx) return@let
        }
        val padding = minOf(height / 6.0, width / 12.0)
        fun distance(start: Double, end: Double, size: Int) = when {
          end + padding > size -> size - padding - end
          start < padding -> padding - start
          else -> 0.0
        }
        val pageScale = next.scale * slot.scale
        val pageOriginX = next.origin.x
        val pageOriginY = next.origin.y + slot.top * next.scale
        next = next.panBy(
          distance(pageOriginX + cursor.left * pageScale, pageOriginX + cursor.right * pageScale, width),
          distance(pageOriginY + cursor.top * pageScale, pageOriginY + cursor.bottom * pageScale, height),
        )
      }
    }
    revealCursor = false
    // The eraser reaches as far as the window it started in, so it also ends when only the height changes.
    val cut = movesPaper(next) || touch.isErasing && transform?.viewport != next.viewport
    if (resized && transform != null && cut && closeMark(leaving = false)) {
      // The mark can lengthen the page. Measure the longer paper in the pass after this one.
      val paper = if (strip.continuous) strip.height else shownHeight()
      if (next.sheetHeight != paper) {
        next = next.withSheetHeight(paper)
        post { requestLayout() }
      }
    }
    display(next)
    listening.laidOut()
    pdfNavigation.laidOut()
    readingMark.laidOut()
    removeCallbacks(grow)
    if (!paginated && editor.height > page.height && page.height < 10_000_000f) post(grow)
  }

  override fun onDraw(canvas: Canvas) {
    val view = transform ?: return
    val paperColor = if (page.paperFollowsTheme) page.paperTint.backgroundArgb(dark) else Color.WHITE
    val gapFallback = if (dark) 0xFF1C1C1E.toInt() else 0xFFE5E5EA.toInt()
    canvas.drawColor(surround ?: if (strip.continuous) gapFallback else paperColor)
    if (!strip.continuous && surround != null) {
      // La carta occupa tutta la striscia, anche il testo che scende oltre l'altezza nominale.
      paperFill.color = paperColor
      canvas.drawRect(view.origin.x.toFloat(), view.origin.y.toFloat(), (view.origin.x + page.width * view.scale).toFloat(),
        (view.origin.y + view.sheetHeight * view.scale).toFloat(), paperFill)
    }
    val visible = visiblePageRange()
    val onScreen = canvas.isHardwareAccelerated
    for (i in visible) {
      val current = pages[i]
      val slot = strip.slot(i)
      val isActive = i == activeIndex
      pageMatrix(slot, slotMatrix)
      pageScreenRect(slot, slotRect)
      val pageInk = inkFor(current.id)
      val lifted = if (isActive) selection.live() else null
      paper.draw(canvas, touch.paperForDrawing(current), slotMatrix, dark, bitmap, missingMedia, lifted?.lifted?.ids ?: emptySet())
      if (lifted != null) paper.drawImages(canvas, current, lifted.images, slotMatrix, lifted.matrix, dark, bitmap, missingMedia)
      if (isActive) pdfNavigation.draw(canvas, slotMatrix)
      if (isActive) printed.draw(canvas, slotMatrix)
      canvas.withClip(slotRect) {
        if (isActive) writing.draw(canvas, view)
        val live = if (isActive) touch.live() else null
        val darkInk = dark && current.paperFollowsTheme
        val hasTape = if (isActive) study.count > 0 else study.hasRevealedAny || study.animating
        inkViewport.set(slotRect.left, slotRect.top, width, height, pageScale(slot).toFloat(),
          if (hasTape) resources.displayMetrics.density else 0f)
        pageInk.renderer.drawSnapshot(canvas, current.strokes, slotMatrix, darkInk, deferTape = true,
          uncovered = if (hasTape) study::reveal else null,
          skip = if (isActive && onScreen) wet.pending else emptySet(),
          pieces = erasedPieces(current), lifted = lifted?.lifted, viewport = inkViewport,
          marker = live?.takeIf { it.brush == Brush.HIGHLIGHTER })
        if (isActive) study.frame = pageInk.index
        // Sullo schermo il tratto in corso e quelli appena finiti li mostra lo strato bagnato (D40); in una copia no.
        if (live != null && live.brush != Brush.HIGHLIGHTER && live.brush != Brush.TAPE && !(onScreen && wet.drawing)) {
          pageInk.renderer.drawLive(canvas, live, slotMatrix, darkInk)
        }
      }
    }
  }

  override fun dispatchDraw(canvas: Canvas) {
    val view = transform
    canvas.withSave {
      if (view != null) {
        if (strip.continuous) {
          canvas.clipRect(pageScreenRect(activeSlot(), slotRect))
        } else {
          canvas.clipRect(view.origin.x.toFloat(), view.origin.y.toFloat(),
            (view.origin.x + page.width * view.scale).toFloat(), (view.origin.y + view.sheetHeight * view.scale).toFloat())
        }
      }
      super.dispatchDraw(canvas)
      // Lo sfondo della tabella è opaco. Il nastro di ripasso deve ancora coprire la risposta.
      if (view != null) readingMark.draw(canvas, toScreen)
    }
    if (view != null) {
      val visible = visiblePageRange()
      if (strip.continuous) {
        for (i in visible) {
          if (i == activeIndex) continue
          val current = pages[i]
          val printed = pageTextFor(current, dark && current.paperFollowsTheme) ?: continue
          val slot = strip.slot(i)
          pageMatrix(slot, slotMatrix)
          pageScreenRect(slot, slotRect)
          canvas.withClip(slotRect) {
            if (across.visible) across.draw(canvas, i, slotMatrix, printed.staticLayout)
            canvas.withSave {
              canvas.concat(slotMatrix)
              printed.draw(canvas)
            }
          }
        }
      }
      listening.draw(canvas, toScreen)
      var animatingStudy = false
      for (i in visible) {
        val current = pages[i]
        val isActive = i == activeIndex
        val live = if (isActive) touch.live() else null
        val lifted = if (isActive) selection.live()?.lifted else null
        val pageInk = inkFor(current.id)
        val hasForeground = (isActive && (study.count > 0 || live?.brush == Brush.TAPE ||
          lifted?.strokes?.any { it.brush == Brush.TAPE } == true)) ||
          (!isActive && pageInk.index.hasVisibleTapes)
        if (hasForeground) {
          val slot = strip.slot(i)
          pageMatrix(slot, slotMatrix)
          pageScreenRect(slot, slotRect)
          val darkInk = dark && current.paperFollowsTheme
          val unit = resources.displayMetrics.density / (view.scale * slot.scale).toFloat()
          canvas.withClip(slotRect) {
            pageInk.renderer.foreground(canvas, slotMatrix, darkInk, study::reveal, unit,
              erasedPieces(current), lifted)
            if (live?.brush == Brush.TAPE) pageInk.renderer.drawLive(canvas, live, slotMatrix, darkInk)
          }
          if (study.animating) animatingStudy = true
        }
      }
      if (animatingStudy) postInvalidateOnAnimation()
      prunePageCaches(visible)
    }
    touch.drawOverlay(canvas, toScreen)
    if (view != null) selection.drawOverlay(canvas, view, dark && page.paperFollowsTheme)
    if (view != null) printed.drawEnds(canvas)
    effectiveRuler?.let { activeRuler ->
      val darkPaper = dark && page.paperFollowsTheme
      rulerOverlay.draw(
        canvas = canvas,
        ruler = activeRuler,
        density = resources.displayMetrics.density,
        darkPaper = darkPaper,
        accent = sheetAccent(darkPaper),
        activeEdgeSide = touch.activeRulerEdgeSide(),
        dragging = touch.isManipulatingRuler(),
        segmentLengthUnits = touch.activeRulerSegmentUnits(),
      )
    }
    scroll.draw(canvas)
  }

  /** Lotto 4 · Prepara uno snapshot limitato della scena pulita (senza righello, lazo o overlay) per il contagocce. */
  internal fun prepareEyedropperSnapshot() {
    releaseEyedropperSnapshot()
    eyedropperSnapshotAttempted = true
    if (width <= 0 || height <= 0 || transform == null) return
    wet.handoff()
    val maxDim = maxOf(width, height).toFloat()
    val scale = minOf(1f, EYEDROPPER_MAX_EDGE / maxDim)
    val bw = (width * scale).roundToInt().coerceAtLeast(1)
    val bh = (height * scale).roundToInt().coerceAtLeast(1)
    var bmp: Bitmap? = null
    try {
      bmp = createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
      val canvas = Canvas(bmp)
      canvas.scale(bw.toFloat() / width.toFloat(), bh.toFloat() / height.toFloat())
      renderCleanScene(canvas)
      eyedropperSnapshot = bmp
      bmp = null
    } catch (_: Throwable) {
      bmp?.recycle()
    }
  }

  internal fun sampleEyedropperColor(point: ScreenPoint): Int? {
    if (eyedropperSnapshot == null && !eyedropperSnapshotAttempted) prepareEyedropperSnapshot()
    val bmp = eyedropperSnapshot ?: return null
    if (bmp.isRecycled || width <= 0 || height <= 0) return null
    val sx = (point.x * bmp.width / width).roundToInt().coerceIn(0, bmp.width - 1)
    val sy = (point.y * bmp.height / height).roundToInt().coerceIn(0, bmp.height - 1)
    return bmp.getPixel(sx, sy) or 0xFF000000.toInt()
  }

  internal fun releaseEyedropperSnapshot() {
    eyedropperSnapshot?.let { if (!it.isRecycled) it.recycle() }
    eyedropperSnapshot = null
    eyedropperSnapshotAttempted = false
  }

  /** Disegna la scena visibile pulita (carta, PDF, foto, inchiostro, testo, nastri) senza overlay temporanei. */
  private fun renderCleanScene(canvas: Canvas) {
    val view = transform ?: return
    val paperColor = if (page.paperFollowsTheme) page.paperTint.backgroundArgb(dark) else Color.WHITE
    val gapFallback = if (dark) 0xFF1C1C1E.toInt() else 0xFFE5E5EA.toInt()
    canvas.drawColor(surround ?: if (strip.continuous) gapFallback else paperColor)
    if (!strip.continuous && surround != null) {
      paperFill.color = paperColor
      canvas.drawRect(
        view.origin.x.toFloat(), view.origin.y.toFloat(),
        (view.origin.x + page.width * view.scale).toFloat(),
        (view.origin.y + view.sheetHeight * view.scale).toFloat(),
        paperFill,
      )
    }
    val visible = visiblePageRange()
    for (i in visible) {
      val current = pages[i]
      val slot = strip.slot(i)
      pageMatrix(slot, slotMatrix)
      pageScreenRect(slot, slotRect)
      val pageInk = inkFor(current.id)
      paper.draw(canvas, touch.paperForDrawing(current), slotMatrix, dark, bitmap, missingMedia)
      canvas.withClip(slotRect) {
        val darkInk = dark && current.paperFollowsTheme
        val hasTape = if (i == activeIndex) study.count > 0 else study.hasRevealedAny || study.animating
        pageInk.renderer.drawSnapshot(
          canvas, current.strokes, slotMatrix, darkInk, deferTape = true,
          uncovered = if (hasTape) study::reveal else null,
        )
      }
    }
    canvas.withSave {
      if (strip.continuous) {
        canvas.clipRect(pageScreenRect(activeSlot(), slotRect))
      } else {
        canvas.clipRect(
          view.origin.x.toFloat(), view.origin.y.toFloat(),
          (view.origin.x + page.width * view.scale).toFloat(),
          (view.origin.y + view.sheetHeight * view.scale).toFloat(),
        )
      }
      canvas.concat(toScreen)
      editor.draw(canvas)
    }
    if (strip.continuous) {
      for (i in visible) {
        if (i == activeIndex) continue
        val current = pages[i]
        val printed = pageTextFor(current, dark && current.paperFollowsTheme) ?: continue
        val slot = strip.slot(i)
        pageMatrix(slot, slotMatrix)
        pageScreenRect(slot, slotRect)
        canvas.withClip(slotRect) {
          canvas.withSave {
            canvas.concat(slotMatrix)
            printed.draw(canvas)
          }
        }
      }
    }
    for (i in visible) {
      val current = pages[i]
      val isActive = i == activeIndex
      val pageInk = inkFor(current.id)
      val hasForeground = (isActive && study.count > 0) || (!isActive && pageInk.index.hasVisibleTapes)
      if (hasForeground) {
        val slot = strip.slot(i)
        pageMatrix(slot, slotMatrix)
        pageScreenRect(slot, slotRect)
        val darkInk = dark && current.paperFollowsTheme
        val unit = resources.displayMetrics.density / (view.scale * slot.scale).toFloat()
        canvas.withClip(slotRect) {
          pageInk.renderer.foreground(canvas, slotMatrix, darkInk, study::reveal, unit)
        }
      }
    }
  }

  private var cover: WheelCover? = null

  internal fun wheelCover(bounds: androidx.compose.ui.geometry.Rect, compact: Boolean) {
    getLocationInWindow(hoverOrigin)
    cover = WheelCover(bounds.translate(-hoverOrigin[0].toFloat(), -hoverOrigin[1].toFloat()), compact)
  }

  internal fun underWheel(from: SheetPoint, to: SheetPoint, radius: Float): Boolean =
    cover?.crosses(pageToScreen(from), pageToScreen(to), radius * pageScale()) ?: true

  internal fun wheelPenOnPaper(event: MotionEvent) {
    if (!touch.wheelEraser && !touch.canTakeWheelEraser(event)) return
    if (!wheelOpen() || !isShown || !hasWindowFocus() || readingOnly || eyedropperActive) {
      cancelWheelPen()
      return
    }
    getLocationOnScreen(hoverOrigin)
    val local = MotionEvent.obtain(event)
    try {
      local.setLocation(event.rawX - hoverOrigin[0], event.rawY - hoverOrigin[1])
      if (touch.wheelEraser) {
        touch.consume(local)
        if (!touch.wheelEraser) onWheel(null)
      } else {
        scroll.stop()
        readingMark.clear()
        retirePendingSelection()
        onGestureStart()
        listening.cancelTap()
        listening.onPan()
        touch.takeWheelEraser(local)
      }
    } finally { local.recycle() }
  }

  internal fun cancelWheelPen() {
    if (touch.wheelEraser) touch.cancel()
  }

  internal fun idleWheelExit(time: Long): MotionEvent? =
    if (wheelOpen() && !readingOnly && isShown && hasWindowFocus()) touch.idleWheelExit(time) else null

  internal fun pressedOnWheel(id: Int) = wheelOpen() && touch.pressedOnWheel(id)

  internal fun stationaryButton(event: MotionEvent): Boolean {
    if (readingOnly || !isShown || !hasWindowFocus()) return false
    val previous = touch.changedButtonAtRest(event) ?: return false
    getLocationOnScreen(hoverOrigin)
    val x = event.rawX - hoverOrigin[0]
    val y = event.rawY - hoverOrigin[1]
    if (kotlin.math.abs(x - previous.x) > .01 || kotlin.math.abs(y - previous.y) > .01) return false
    val local = MotionEvent.obtain(event)
    try {
      local.setLocation(x, y)
      return touch.generic(local, fromWindow = true)
    } finally { local.recycle() }
  }

  // A hover directly above a button belongs to Compose. Feed the same pen
  // cycle as on the paper, in coordinates local to this Android view.
  fun wheelHover(event: MotionEvent): Boolean {
    if (readingOnly || !wheelOpen()) return true
    // When the finger leaves first, Compose can send the next sample to
    // the glass instead of the sheet. Finish the same eraser contact there.
    if (touch.wheelEraser && event.pointerCount == 1 && event.isStylus(0) &&
      (event.actionMasked == MotionEvent.ACTION_MOVE || event.actionMasked == MotionEvent.ACTION_UP)) {
      wheelPenOnPaper(event)
      return true
    }
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_MOVE,
      MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> return touch.blockWheelCommand(event)
      MotionEvent.ACTION_CANCEL -> touch.cancel()
      MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_HOVER_EXIT,
      MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE -> {
        if (event.pointerCount != 1 || (event.getToolType(0) != MotionEvent.TOOL_TYPE_STYLUS &&
          event.getToolType(0) != MotionEvent.TOOL_TYPE_ERASER)) return false
        getLocationOnScreen(hoverOrigin)
        val local = MotionEvent.obtain(event)
        try {
          local.setLocation(event.rawX - hoverOrigin[0], event.rawY - hoverOrigin[1])
          touch.generic(local)
        } finally { local.recycle() }
      }
    }
    return false
  }

  private val hoverOrigin = IntArray(2)

  override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
    touch.penNear(event)
    return scroll.wheel(event) || (!readingOnly && touch.generic(event)) || super.dispatchGenericMotionEvent(event)
  }

  /** A Text touch can later be replayed as a pan. Retire both the child and its
   * saved DOWN before the gesture could be delivered to a different tool or page. */
  private fun cancelTextContact() {
    val down = originalTouch ?: return
    originalTouch = null
    textTouch = false
    down.action = MotionEvent.ACTION_CANCEL
    try { super.dispatchTouchEvent(down) } finally { down.recycle() }
  }

  override fun dispatchTouchEvent(event: MotionEvent): Boolean {
    if (event.actionMasked == MotionEvent.ACTION_DOWN) handDown = true
    else if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) handDown = false
    val handled = takeContact(event)
    // Whoever puts something on the paper to write, also only a hand, does not want it to go away with the voice. To uncover an answer
    // is to study, and the voice goes on.
    if (!readingOnly && !contactRefused && !study.pending &&
      (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN)) listening.onPan()
    return handled
  }

  private fun takeContact(event: MotionEvent): Boolean {
    val closed = noteClosed()
    if (event.actionMasked == MotionEvent.ACTION_DOWN) contactRefused = closed
    else if (closed && !contactRefused) {
      // A hand which was already here, and whatever lands next to it: what it had done is in the note by now.
      contactRefused = true
      cancelTextContact()
      if (scroll.dragging) scroll.reset()
      touch.cancel()
    }
    if (contactRefused) return true
    if (scroll.dragging) scroll.checkHand(event)
    // CANCEL belongs to the whole gesture, even if a child or the thumb owns the finger.
    if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
      cancelTextContact()
      if (scroll.dragging) scroll.reset()
      touch.platformCancel(event)
      return true
    }
    if (touch.interceptPalm(event)) {
      cancelTextContact()
      if (scroll.dragging) scroll.reset()
      return true
    }
    if (!touch.acceptsContact(event) && !scroll.dragging) return true
    var stoppedFling = false
    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
      if (wheelOpen() && !touch.startsErasing(event)) {
        onWheel(null)
        scroll.stop()
        touch.dismissWheel(event)
        return true
      }
      // MEDIUM #7 · Spegne subito il cursore hover anche su tocchi diretti verso l'editor testo.
      touch.clearHover()
      readingMark.clear()
      retirePendingSelection()
      onGestureStart()
      stoppedFling = scroll.moving
      scroll.stop()
    }
    // Lotto 4 · In modalità contagocce ogni tocco campiona il colore della scena senza scorrere o aprire la tastiera.
    if (eyedropperActive && !readingOnly) {
      if (event.actionMasked == MotionEvent.ACTION_DOWN) {
        parent?.requestDisallowInterceptTouchEvent(true)
        textTouch = false
        originalTouch?.recycle()
        originalTouch = null
        listening.cancelTap()
        onWheel(null)
      }
      return touch.consume(event, stoppedFling)
    }
    // N1 · La barra di scorrimento visibile prende il dito (o il mouse) prima del foglio.
    if (scroll.touch(event)) {
      if (event.actionMasked == MotionEvent.ACTION_DOWN) {
        parent?.requestDisallowInterceptTouchEvent(true)
        textTouch = false
        touch.cancel()
      }
      return true
    }
    if (event.actionMasked == MotionEvent.ACTION_DOWN) listening.cancelTap()
    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
      pdfNavigation.clear()
      onWheel(null)
      parent?.requestDisallowInterceptTouchEvent(true)
      val hitsRuler = effectiveRuler?.let { r ->
        val d = resources.displayMetrics.density
        r.hitTest(
          ScreenPoint(event.x.toDouble(), event.y.toDouble()),
          SheetRulerOverlay.handleInsetPx(d),
          SheetRulerOverlay.handleRadiusPx(d),
        ) != null
      } == true
      if (strip.continuous && !readingOnly && !stoppedFling && !hitsRuler && tools.selected == EditorTool.TEXT && !event.isStylus(0)) {
        val hit = slotAtScreen(ScreenPoint(event.x.toDouble(), event.y.toDouble()))
        if (hit != null && hit.index != activeIndex) {
          activatePage(hit.index, notifySession = true, layoutTextNow = true)
        }
      }
      textTouch = !readingOnly && !stoppedFling && !hitsRuler && tools.selected == EditorTool.TEXT && !event.isStylus(0) && !touch.onInlineImage(event)
      originalTouch?.recycle()
      originalTouch = if (textTouch) MotionEvent.obtain(event) else null
      selectionStart = editor.selectionStart
      selectionEnd = editor.selectionEnd
    }
    val start = originalTouch
    if (textTouch && start != null) {
      listening.input(event)
      if (originalTouch !== start) return true
      // Dragging with a mouse selects, as in every text. It has its wheel to scroll.
      val scroll = event.actionMasked == MotionEvent.ACTION_MOVE && start.getToolType(0) != MotionEvent.TOOL_TYPE_MOUSE &&
        event.eventTime - start.downTime < ViewConfiguration.getLongPressTimeout() &&
        kotlin.math.hypot(event.x - start.x, event.y - start.y) > slop
      if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN || scroll) {
        val cancel = MotionEvent.obtain(event)
        cancel.action = MotionEvent.ACTION_CANCEL
        try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
        if (originalTouch !== start) return true
        if (selectionStart >= 0 && selectionEnd >= 0) {
          editor.setSelection(selectionStart.coerceAtMost(editor.length()), selectionEnd.coerceAtMost(editor.length()))
        }
        revealCursor = false
        textTouch = false
        originalTouch = null
        try { touch.consume(start) } finally { start.recycle() }
      } else {
        val handled = super.dispatchTouchEvent(event)
        if (originalTouch !== start) return true
        if (event.actionMasked == MotionEvent.ACTION_UP && !handled) {
          editor.setSelection(editor.length())
          editor.focusForTyping()
        }
        if (event.actionMasked == MotionEvent.ACTION_UP) {
          start.recycle()
          originalTouch = null
          textTouch = false
        }
        return true
      }
    }
    val wasRuler = touch.isManipulatingRuler()
    val handled = touch.consume(event, stoppedFling)
    if (study.pending || stoppedFling || wasRuler || touch.isManipulatingRuler()) {
      listening.cancelTap()
      if (stoppedFling || wasRuler || touch.isManipulatingRuler()) listening.onPan()
    } else {
      listening.input(event)
    }
    return handled
  }

  override fun dispatchKeyEvent(event: KeyEvent): Boolean {
    // N1 · Pag↓, Pag↑, Inizio e Fine scorrono la nota quando non si sta scrivendo testo (anche in lettura).
    if (!editor.isFocused && event.action == KeyEvent.ACTION_DOWN && !event.isAltPressed && scroll.key(event.keyCode)) {
      return true
    }
    val command = !event.isAltPressed && (event.isCtrlPressed || event.isMetaPressed)
    if (printed.chosen != null && !editor.isFocused && event.action == KeyEvent.ACTION_DOWN && command &&
      (event.keyCode == KeyEvent.KEYCODE_C || event.keyCode == KeyEvent.KEYCODE_A)) {
      if (event.repeatCount == 0) { if (event.keyCode == KeyEvent.KEYCODE_C) onCopyPrinted() else printed.everything() }
      return true
    }
    if (readingOnly) return super.dispatchKeyEvent(event)
    if (!editor.isFocused && event.action == KeyEvent.ACTION_DOWN && command && selection.ids.isNotEmpty() &&
      (event.keyCode == KeyEvent.KEYCODE_C || event.keyCode == KeyEvent.KEYCODE_X)) {
      if (event.repeatCount == 0) copySelection(cut = event.keyCode == KeyEvent.KEYCODE_X)
      return true
    }
    if (!editor.isFocused && event.action == KeyEvent.ACTION_DOWN && !command && !event.isAltPressed && selection.ids.isNotEmpty() &&
      (event.keyCode == KeyEvent.KEYCODE_DEL || event.keyCode == KeyEvent.KEYCODE_FORWARD_DEL)) {
      if (event.repeatCount == 0) deleteSelection()
      return true
    }
    if (!editor.isFocused && event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_V && command) {
      // N1 · Se gli appunti di sistema hanno ancora i nostri tratti, si incollano quelli; altrimenti una foto, come prima.
      // Words go where the first letter which is typed would go.
      // With Shift only the words are wanted.
      if (event.repeatCount == 0 && (event.isShiftPressed || !(InkClipboard.preferred(context) && onPasteInk()))) editor.pasteOnSheet(event.isShiftPressed)
      return true
    }
    if (!editor.isFocused && event.action == KeyEvent.ACTION_DOWN && event.isPrintingKey &&
      !event.isAltPressed && !event.isCtrlPressed && !event.isMetaPressed) editor.focusForTyping(false)
    return super.dispatchKeyEvent(event)
  }

  override fun dispatchDragEvent(event: DragEvent): Boolean {
    if (readingOnly) return false
    if (event.action == DragEvent.ACTION_DRAG_STARTED) {
      val photo = event.clipDescription?.hasMimeType(IncomingPhoto.MIME) == true
      if (!photo && !acceptsDroppedText && event.localState == null) {
        // Under something which is open, the text field must not take it by itself either.
        dragTarget = null
        return false
      }
      // Text moved inside this window is still a matter of the text field.
      dragTarget = page.id.takeIf {
        photo || event.localState == null && event.clipDescription?.hasMimeType("text/*") == true
      }
    }
    val target = dragTarget ?: return super.dispatchDragEvent(event)
    if (event.action == DragEvent.ACTION_DRAG_ENDED) dragTarget = null
    if (event.action != DragEvent.ACTION_DROP) return true
    if (!event.x.isFinite() || !event.y.isFinite()) return false
    val dropScreen = ScreenPoint(event.x.toDouble(), event.y.toDouble())
    val slot = if (strip.continuous) slotAtScreen(dropScreen) ?: return false else activeSlot()
    val targetPage = pages[slot.index]
    if (!strip.continuous && target != targetPage.id) return false
    val point = screenToPage(dropScreen, slot)
    if (point.x !in 0.0..targetPage.width.toDouble() || point.y !in 0.0..targetPage.height.toDouble()) return false
    val clip = event.clipData ?: return false
    if (IncomingPhoto.fromClip(clip) == null) {
      // Several photos, or a text file: they ask for a note, as when they are shared.
      if (DroppedFiles.files(clip).isEmpty()) return dropText(slot.index, point, clip)
      if (!acceptsDroppedText) return false
      onDroppedFiles(DroppedFiles.take(context, event) ?: return false)
      return true
    }
    val photo = IncomingPhoto.fromDrop(context, event) ?: return false
    return photo.offer {
      editor.finishEditing()
      onIncomingPhoto(targetPage.id, point, it)
    }
  }

  /** Text from another window enters where it falls: among the words already there, or below them. One step of Undo. */
  private fun dropText(index: Int, point: SheetPoint, clip: ClipData): Boolean {
    if (!acceptsDroppedText) return false
    val text = try {
      SharedText.of(clip)
    } catch (_: SharedTextTooLong) {
      onPictureNotice(R.string.qnav_share_text_long)
      null
    } ?: return false
    if (index != activeIndex && (marking || !activatePage(index, layoutTextNow = true))) return false
    editor.finishEditing()
    val lines = editor.layout ?: return false
    val before = page.text
    val y = point.y.toFloat() - editor.totalPaddingTop
    val next = if (editor.length() > 0 && y < lines.height) {
      val line = lines.getLineForVertical(y.toInt())
      val intoSpace = y - lines.textBottom(line)
      if (intoSpace < 0f) {
        editor.setSelection(editor.getOffsetForPosition(point.x.toFloat(), point.y.toFloat()))
        return editor.replaceSelection(text)
      }
      SharedText.within(context, page, text, lines.getLineEnd(line) - 1, intoSpace, recordingTime())
    } else {
      SharedText.append(context, page, text, point.y.toFloat(), recordingTime())
    } ?: return false
    editor.endTypingGroup()
    try { change(page.copy(text = next)) } finally { editor.endTypingGroup() }
    return page.text != before && editor.bind(page.text, dark && page.paperFollowsTheme)
  }

  override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
    super.onWindowFocusChanged(hasWindowFocus)
    commands.windowFocusChanged(hasWindowFocus)
    across.covered(!hasWindowFocus)
    if (!hasWindowFocus) {
      scroll.reset()
      cancelTextContact()
      // First: a touch on a tape which was about to uncover it is not a new tape.
      keepStroke(inView = true)
      study.cancel()
      touch.cancel()
      wet.handoff()
    } else wet.resume()
  }

  /** D40 · Una pagina sopra, una transizione, il foglio nascosto: i tratti dello strato tornano al foglio. */
  override fun onVisibilityAggregated(isVisible: Boolean) {
    super.onVisibilityAggregated(isVisible)
    if (!isVisible) {
      across.covered(true)
      scroll.reset()
      commands.invalidateAccess()
      cancelTextContact()
      keepStroke(inView = false)
      touch.cancel()
      wet.handoff(immediate = true)
      setInteracting(false)
    }
  }

  /**
   * D40 · Qualcosa sta per comparire sopra il foglio (un pannello, un menu, i comandi a schermo intero, una barra di
   * avanzamento, la pagina dopo): lo strato bagnato, che sta sopra a tutta la finestra, passa i tratti al foglio.
   */
  fun settleInk() = wet.handoff()

  /** Something is being drawn or erased and is not in the note yet. */
  internal val marking: Boolean get() = !readingOnly && touch.marking
  internal val touched: Boolean get() = touch.contact

  /** Keeps the mark under the pen as it is now. [leaving] also settles a finger's one, before its note goes away. */
  internal fun closeMark(leaving: Boolean): Boolean = !readingOnly && touch.closeMark(leaving)

  /** What is under the pen when the sheet is about to go out of view: see [SheetTouch.keepStroke]. */
  internal fun keepStroke(inView: Boolean = false) {
    if (!readingOnly) touch.keepStroke(inView)
  }

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    // Un figlio si aggiunge dopo, non mentre la finestra si sta attaccando.
    post { if (isAttachedToWindow) wet.attach() }
  }

  override fun onDetachedFromWindow() {
    across.leave()
    commands.invalidateAccess()
    wet.detach()
    readingMark.clear()
    scroll.reset()
    // Staccare la finestra non è una deselezione.
    touch.reset(keepSelection = true)
    touch.release()
    releaseEyedropperSnapshot()
    study.detach()
    dragTarget = null
    cancelTextContact()
    removeCallbacks(grow)
    removeCallbacks(scrolled)
    scrollAnnounced = false
    setInteracting(false)
    clearInkCaches()
    super.onDetachedFromWindow()
  }

  /** D41 · Quello che la gomma ha lasciato di un tratto mentre passa, o `null` se è intatto. */
  private fun erasedPieces(target: NotePage = page): ((PenStroke) -> List<PenStroke>?)? =
    touch.erasing(target)?.takeIf { it.changed }?.let { gesture -> gesture::piecesOf }

  /** I tratti come si vedono adesso: la pagina, con il lavoro della gomma ancora in corso. */
  internal fun displayedStrokes(): List<PenStroke> {
    val pieces = erasedPieces() ?: return page.strokes
    return page.strokes.flatMap { pieces(it) ?: listOf(it) }
  }

  /** A tape placed before the first frame should not create a renderer just to look for an index. */
  internal val renderedInkIndex: InkIndex? get() = pageInks[page.id]?.index
  internal val inkIndex: InkIndex get() = activeInk().index

  /** Interroga i blocchi anche fuori schermo. Lazo e immagini conservano la geometria esatta di InkEdits. */
  internal fun lasso(polygon: List<SheetPoint>, tools: NotebookTools): Set<String> {
    if (polygon.size < 3) return emptySet()
    val candidates = if (tools.lassoPens || tools.lassoHighlighters || tools.lassoTapes) {
      strokesNear(polygon.minOf { it.x }, polygon.minOf { it.y }, polygon.maxOf { it.x }, polygon.maxOf { it.y })
    } else emptyList()
    return InkEdits.select(page.copy(strokes = candidates), polygon, tools.lassoPens, tools.lassoHighlighters,
      tools.lassoImages, tools.lassoPartial, tools.lassoTapes)
  }

  /** D41 · I tratti della pagina vicini a un rettangolo del foglio, dall'indice spaziale del disegno. */
  internal fun strokesNear(left: Double, top: Double, right: Double, bottom: Double): List<PenStroke> =
    strokesNear(page, left, top, right, bottom)

  internal fun strokesNear(page: NotePage, left: Double, top: Double, right: Double, bottom: Double): List<PenStroke> {
    val found = ArrayList<PenStroke>()
    inkFor(page.id).index.near(page.strokes, left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat()) { found += it }
    return found
  }

  /** N1 · Il riquadro della selezione sullo schermo, come si vede adesso (anche durante un gesto). */
  internal fun selectionOutline(): RectF? = transform?.let { selection.outline(it) }

  internal fun gripCenter(grip: Grip): ScreenPoint? = transform?.let { selection.center(grip, it) }

  internal fun gripAt(point: ScreenPoint): Grip? = transform?.let { selection.gripAt(point, it) }

  internal fun captureSelectionBitmap(): (() -> Bitmap?)? = commands.captureForShare()

  internal fun copySelection(cut: Boolean): Boolean = commands.copy(cut)

  /** As the command of the dock: a photo which is locked stays. */
  private fun deleteSelection() {
    val ids = selection.ids
    if (readingOnly || selection.active || ids.isEmpty()) return
    change(page.copy(strokes = page.strokes.filterNot { it.id in ids }, images = page.images.filterNot { it.id in ids && !it.locked }))
  }

  /** N1 · TalkBack, Switch Access e tastiere: ingrandisci, riduci, ruota la selezione; avanti e indietro di uno schermo. */
  private fun transformSelection(scale: Float, degrees: Float): Boolean {
    val ids = selection.ids
    if (ids.isEmpty() || readingOnly) return false
    val next = SelectionEdits.adjust(page, ids, scale, degrees, null) ?: return false
    change(next)
    return true
  }

  override fun onInitializeAccessibilityEvent(event: AccessibilityEvent) {
    super.onInitializeAccessibilityEvent(event)
    event.isScrollable = scroll.canScroll(true) || scroll.canScroll(false)
  }

  override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
    super.onInitializeAccessibilityNodeInfo(info)
    val forward = scroll.canScroll(true)
    val backward = scroll.canScroll(false)
    info.isScrollable = forward || backward
    if (forward) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
    if (backward) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    if (selection.ids.isNotEmpty() && !readingOnly) for (action in SELECTION_ACTIONS) {
      info.addAction(AccessibilityNodeInfo.AccessibilityAction(action, context.getString(action)))
    }
    if (effectiveRuler != null) for (action in RULER_ACTIONS) {
      info.addAction(AccessibilityNodeInfo.AccessibilityAction(action, context.getString(action)))
    }
    val checks = if (readingOnly) emptyList() else checklist()
    offeredChecks = checks.map { page.id to it }
    for ((index, item) in checks.withIndex()) {
      val label = context.getString(if (item.second) R.string.qn_uncheck_item else R.string.qn_check_item, item.third.spokenLabel())
      info.addAction(AccessibilityNodeInfo.AccessibilityAction(CHECK_ACTION + index, label))
    }
    // A table is drawn over the page and nothing else says that it is there: here it is opened, or read aloud.
    for ((index, table) in page.text.tables.withIndex()) {
      val words = table.rows.first().filter { it.isNotBlank() }.joinToString(", ").spokenLabel()
      val label = context.getString(if (readingOnly) R.string.qlottobs_read_table else R.string.qlottobs_open_table,
        index + 1, table.rows.size, table.rows.first().size, words)
      info.addAction(AccessibilityNodeInfo.AccessibilityAction(TABLE_ACTION + index, label.trim().trimEnd('.', ':')))
    }
  }

  /** The whole table, a row at a time: with its number, as it is read in the sheet which edits it. */
  private fun spoken(table: TextTable): String = table.rows.withIndex().joinToString("\n") { (index, row) ->
    context.getString(R.string.qlottobs_table_row, index + 1,
      row.joinToString("; ") { cell -> cell.ifBlank { context.getString(R.string.qlottobs_empty_cell) } })
  }

  /** The boxes which were offered last, with their page: each action is about what it said, or about nothing. */
  private var offeredChecks = emptyList<Pair<String, Triple<Int, Boolean, String>>>()

  /** N1 · Le caselle della pagina per TalkBack: inizio del paragrafo, spuntata, le sue prime parole. Le più vicine a quello che si vede. */
  private fun checklist(): List<Triple<Int, Boolean, String>> {
    val text = page.text
    val all = text.paragraphs.filter { it.style.list == ParagraphList.CHECKLIST }
    val lines = editor.layout
    val near = if (all.size <= CHECK_ACTIONS || lines == null) all.take(CHECK_ACTIONS) else {
      val middle = visibleCenter().y
      all.sortedBy { item ->
        val line = lines.getLineForOffset(item.start.coerceIn(0, lines.text.length))
        abs(editor.totalPaddingTop + (lines.getLineTop(line) + lines.getLineBottom(line)) / 2.0 - middle)
      }.take(CHECK_ACTIONS).sortedBy { it.start }
    }
    return near.map { page.check(it) }
  }

  private fun NotePage.check(paragraph: ParagraphSpan): Triple<Int, Boolean, String> {
    // Its own line only: the paragraphs below may have no style, and then they are not in the list.
    val start = paragraph.start.coerceIn(0, text.value.length)
    val end = text.value.indexOf('\n', start).let { if (it < 0) text.value.length else it }
    return Triple(paragraph.start, paragraph.style.checked, text.value.substring(start, end).trim())
  }

  private fun adjustRuler(action: Int): Boolean {
    val active = effectiveRuler ?: return false
    if (noteClosed() || touch.contact || touch.isManipulatingRuler()) return false
    val step = 8.0 * resources.displayMetrics.density
    fun move(dx: Double, dy: Double) = active.moveBy(dx, dy, width.toDouble(), height.toDouble())
    val next = when (action) {
      R.string.qlottodf_ruler_left -> move(-step, 0.0)
      R.string.qlottodf_ruler_right -> move(step, 0.0)
      R.string.qlottodf_ruler_up -> move(0.0, -step)
      R.string.qlottodf_ruler_down -> move(0.0, step)
      R.string.qlottodf_ruler_turn_left -> active.rotatedTo(active.degrees - 5.0)
      R.string.qlottodf_ruler_turn_right -> active.rotatedTo(active.degrees + 5.0)
      else -> return false
    }
    if (next == active) return false
    listening.onPan()
    ruler = next
    if (next.snapped && next.displayDegrees != active.displayDegrees) onRulerSnap(next.displayDegrees)
    invalidate()
    return true
  }

  override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
    if (action in RULER_ACTIONS) return adjustRuler(action)
    if (action in CHECK_ACTION until CHECK_ACTION + CHECK_ACTIONS) {
      if (readingOnly) return false
      val (pageId, item) = offeredChecks.getOrNull(action - CHECK_ACTION) ?: return false
      if (pageId != page.id || page.text.paragraphs.none { it.start == item.first && it.style.list == ParagraphList.CHECKLIST && page.check(it) == item }) return false
      editor.toggleCheckbox(item.first)
      return true
    }
    if (action in TABLE_ACTION until TABLE_ACTION + TextTable.MAX_TABLES_PER_PAGE) {
      val table = page.text.tables.getOrNull(action - TABLE_ACTION) ?: return false
      if (readingOnly) announceForAccessibility(spoken(table)) else onEditTable(page.id, table.id)
      return true
    }
    return when (action) {
      AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> scroll.page(true)
      AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> scroll.page(false)
      R.string.qn_selection_enlarge -> transformSelection(ENLARGE, 0f)
      R.string.qn_selection_shrink -> transformSelection(1f / ENLARGE, 0f)
      R.string.qn_selection_turn -> transformSelection(1f, 90f)
      R.string.qn_copy_selection -> copySelection(cut = false)
      R.string.qn_cut_selection -> copySelection(cut = true)
      else -> super.performAccessibilityAction(action, arguments)
    }
  }

  internal fun screenMatrix(): Matrix = toScreen

  /** Per le prove: quante geometrie d'inchiostro il foglio ha costruito finora. */
  internal val inkGeometryBuilds: Int get() = evictedInkBuilds + pageInks.values.sumOf { it.renderer.geometryBuilds }

  internal val inkTapeBuilds: Int get() = evictedTapeBuilds + pageInks.values.sumOf { it.renderer.tapeBuilds }

  /** D40 · I nastri che coprono la carta in vista: lo strato bagnato resta sotto di loro. */
  internal fun coveringTapes(): List<PenStroke> = activeInk().index.visibleTapes().filter { study.reveal(it.id) <= 0f }

  internal fun setWetHost(host: ViewGroup?) {
    if (wetHost === host) return
    wetHost = host
    val view = wetView ?: return
    if (host == null && !isAttachedToWindow) {
      (view.parent as? ViewGroup)?.removeView(view)
      return
    }
    val target: ViewGroup = host ?: this
    if (view.parent === target) return
    wet.handoff()
    (view.parent as? ViewGroup)?.removeView(view)
    if (target === this) {
      addView(view)
    } else {
      target.addView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }
  }

  internal fun addWetView(view: android.view.View) {
    wetView = view
    val host = wetHost
    if (host != null) {
      host.addView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    } else {
      addView(view)
    }
  }

  internal fun removeWetView(view: android.view.View) {
    if (wetView === view) wetView = null
    (view.parent as? ViewGroup)?.removeView(view)
  }

  internal fun invalidateHover() {
    val external = onHoverInvalidate
    if (external != null) external() else invalidate()
  }

  internal fun drawHoverOverlay(canvas: Canvas) {
    touch.drawHoverOverlay(canvas)
  }

  internal fun isBusyWriting(): Boolean = isBusyTouching() || !readingOnly && touch.penRecentlySeen()

  /** A pen which is only near can have come to press «play»: it stops the paper, and does not refuse the voice. */
  internal fun isBusyTouching(): Boolean =
    handDown ||
      touch.contact ||
      touch.isInteracting ||
      scroll.dragging ||
      scroll.moving ||
      selection.active ||
      study.pending ||
      printed.chosen != null ||
      !readingOnly && (touch.isManipulatingRuler() ||
        touch.activeRulerEdgeSide() != 0 ||
        touch.wheelEraser ||
        textTouch ||
        editor.hasFocus() ||
        !editor.settled)

  internal fun clearRecentPenForFollow() {
    touch.clearRecentPen()
  }

  internal fun updateInteracting() {
    setInteracting(touch.isInteracting || scroll.moving || scroll.dragging)
  }

  private fun setInteracting(next: Boolean) {
    if (interacting == next) return
    interacting = next
    onInteractingChange(next)
  }

  internal fun extendAt(position: Double): NotePage {
    if (paginated || position < page.height - page.width / 4) return page
    return page.copy(height = max(page.height, (position + page.width * .75).toFloat()).coerceAtMost(10_000_000f))
  }
}

private const val EYEDROPPER_MAX_EDGE = 720f
private const val SCROLL_ANNOUNCE_MS = 100L
private const val MAX_CACHED_PAGE_INKS = 8
private const val MAX_CACHED_PAGE_TEXTS = 6
/** Le azioni delle caselle: un intervallo che non tocca quelle di Android (bit e `android.R.id`) né le risorse dell'app. */
/** Words which have room again on the page before come back when who writes stops for a moment, and not at each letter. */
private const val FLOW_DELAY = 400L
private const val CHECK_ACTION = 0x51000000
private const val CHECK_ACTIONS = 20
private const val TABLE_ACTION = 0x52000000
private const val CHECK_LABEL = 40
private const val ENLARGE = 1.1f
private const val DEFAULT_LIGHT_ACCENT = 0xff2563eb.toInt()
private const val DEFAULT_DARK_ACCENT = 0xff7cb3ff.toInt()
private val RULER_ACTIONS = intArrayOf(R.string.qlottodf_ruler_left, R.string.qlottodf_ruler_right,
  R.string.qlottodf_ruler_up, R.string.qlottodf_ruler_down, R.string.qlottodf_ruler_turn_left, R.string.qlottodf_ruler_turn_right)
private val SELECTION_ACTIONS = intArrayOf(R.string.qn_selection_enlarge, R.string.qn_selection_shrink,
  R.string.qn_selection_turn, R.string.qn_copy_selection, R.string.qn_cut_selection)

/** The first words of a line, never cut in the middle of a character which takes two places. */
private fun String.spokenLabel() = take(CHECK_LABEL).trimEnd { it.isHighSurrogate() }

internal fun MotionEvent.isStylus(index: Int) =
  getToolType(index) == MotionEvent.TOOL_TYPE_STYLUS || getToolType(index) == MotionEvent.TOOL_TYPE_ERASER

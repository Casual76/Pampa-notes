package dev.pampa.pampanotes.quaderno.editor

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
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withClip
import androidx.core.graphics.withSave
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.PhotoCursor
import dev.pampa.pampanotes.core.quaderno.ink.InkClip
import dev.pampa.pampanotes.core.quaderno.ink.SelectionEdits
import dev.pampa.pampanotes.core.quaderno.input.*
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.InkClipboard
import dev.pampa.pampanotes.quaderno.ink.InkIndex
import dev.pampa.pampanotes.quaderno.ink.NotebookInkRenderer
import dev.pampa.pampanotes.quaderno.media.IncomingPhoto
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import kotlin.math.max
import kotlin.math.roundToInt

internal class NotebookSheet(context: Context) : ViewGroup(context) {
  val editor = NotebookTextView(context)
  var readingOnly = false
    set(value) {
      if (field == value) return
      touch.reset()
      wet.handoff()
      readingMark.clear()
      dragTarget = null
      textTouch = false
      originalTouch?.recycle()
      originalTouch = null
      if (value) {
        editor.finishEditing()
        editor.invalidatePageInput()
        editor.clearFocus()
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
      }
      field = value
      editor.isEnabled = !value
      editor.isFocusableInTouchMode = !value
      editor.isFocusable = !value
      editor.isCursorVisible = !value
      if (value) requestFocus()
      invalidate()
    }
  var onGestureStart: () -> Unit = {}
  var onChange: (NotePage) -> Unit = {}
  var commitPage: ((NotePage, NotePage) -> NotePage?)? = null
  var onWheel: (WheelPlacement?) -> Unit = {}
  var onSelection: (Set<String>) -> Unit = {}
  var onImage: (PageImage) -> Unit = {}
  var onIncomingPhoto: (String, SheetPoint, IncomingPhoto) -> Boolean = { _, _, _ -> false }
  var onOverflow: (Int?) -> Unit = {}
  /** N1 · Col lazo, tenendo fermo sulla carta con qualcosa negli appunti: dove offrire «Incolla». */
  var onPasteHere: (SheetPoint, ScreenPoint) -> Unit = { _, _ -> }
  /** N1 · Ctrl+V con i tratti negli appunti: incollali al centro di quello che si vede. `false` se non si può. */
  var onPasteInk: () -> Boolean = { false }
  /** N1 · Una copia nuova negli appunti: chi conosce l'archivio della nota ci aggiunge i file delle foto. */
  var onCopied: (InkClipboard.Entry) -> Unit = {}
  /** La nota del foglio, per gli appunti. */
  var noteId: String = ""
  /**
   * N1 · Mettere negli appunti di sistema l'immagine dei tratti copiati. Una nota bloccata (D54, quando ci sarà) la
   * spegne: i tratti si copiano solo dentro l'app, e gli appunti di sistema si svuotano.
   */
  var offersPicture = true
  /** N1 · Un taglio ha lasciato al loro posto tante foto quante dice il numero: non si sono potute copiare. */
  var onCutKept: (Int) -> Unit = {}
  private val main = android.os.Handler(android.os.Looper.getMainLooper())
  val writing = WritingLine(this)
  val study = TapeStudy(this)
  val placer = TapePlacer(this)
  val listening = SheetListening(this)
  val pdfNavigation = PdfNavigation(this)
  val readingMark = ReadingMatch(this)
  var recordingTime: () -> AudioAnchor? = { null }
  var bitmap: AssetBitmap = { _, _ -> null }
  var missingMedia: Set<String> = emptySet()
  var page = NotePage()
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
  private val inkIndex = InkIndex()
  private val ink = NotebookInkRenderer(inkIndex, cachePaths = true)
  private val paper = PaperRenderer()
  private val touch = SheetTouch(this)
  /** N1 · La selezione del lazo, con le maniglie e il disegno dal vivo. */
  val selection = SheetSelection(this)
  /** N1 · Inerzia, barra di scorrimento, rotellina e tasti. */
  val scroll = SheetScroll(this)
  private var pendingSelection: Set<String>? = null
  /** D40 · Lo strato a bassa latenza del tratto in corso. */
  val wet = SheetWetInk(this)
  private var wetView: android.view.View? = null
  /**
   * D43 · Il colore fuori dal foglio (un grigio chiaro del tema, scuro in tema scuro). `null` è il colore della carta,
   * come quando il foglio non scendeva sotto la larghezza dello schermo.
   */
  var surround: Int? = null
    set(value) {
      if (field == value) return
      field = value
      invalidate()
    }
  private val paperFill = Paint()
  private var lastWidth = 0
  private var lastHeight = 0
  private var textTouch = false
  private var dragTarget: String? = null
  private var originalTouch: MotionEvent? = null
  private var selectionStart = 0
  private var selectionEnd = 0
  private val slop = ViewConfiguration.get(context).scaledTouchSlop
  private var overflow: Int? = null
  var lastView: DoubleArray? = null
  var savedSelection: IntArray? = null
  private var revealCursor = false
  private var pageNeedsLayout = false
  private val grow = Runnable {
    if (!paginated && editor.height > page.height && page.height < 10_000_000f) {
      change(page.copy(height = (editor.height + page.width / 2f).coerceAtMost(10_000_000f)))
    }
  }

  init {
    setWillNotDraw(false)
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
      if (text != page.text) change(page.copy(text = text))
    }
    editor.onCursorChange = { start, end ->
      savedSelection?.let {
        it[0] = start
        it[1] = end
      }
      if (editor.hasFocus()) {
        revealCursor = true
        requestLayout()
      }
    }
  }

  fun bind(page: NotePage, tools: NotebookTools, dark: Boolean, paginated: Boolean) {
    editor.onSettled = null
    val replaced = page.id != this.page.id || page.width != this.page.width
    val cursor = if (replaced) savedSelection?.copyOf() else null
    val switched = this.tools.selected != tools.selected
    val leavingText = switched && this.tools.selected == EditorTool.TEXT
    if (replaced || switched || page.pdf != this.page.pdf) pdfNavigation.clear()
    if (replaced || switched || page.text != this.page.text) readingMark.clear()
    if (replaced || switched || dark != this.dark || this.page !== page || tools != this.tools) wet.handoff()
    if (replaced || switched) {
      touch.reset()
      study.cancel()
      if (replaced) scroll.reset()
    }
    if (replaced || switched || !tools.writingGuide || page.strokes !== this.page.strokes) writing.reset()
    if (tools != this.tools) invalidate()
    if (replaced) {
      transform = null
      pageNeedsLayout = true
      ink.clear()
      editor.finishEditing()
      editor.invalidatePageInput()
    }
    if (this.page !== page || dark != this.dark) {
      if (editor.bind(page.text, dark && page.paperFollowsTheme)) {
        study.bind(this.page, page)
        this.page = page
        if (!replaced) selection.refresh(page)
        pendingSelection?.let { ids ->
          if (page.holds(ids)) {
            pendingSelection = null
            selection.select(ids, page)
          }
        }
      } else if (!replaced) {
        // The current IME batch might be empty. In that case onChange will never
        // fire, so install the deferred model once it is safe to replace the text.
        editor.onSettled = { bind(page, tools, dark, paginated) }
      }
      else {
        post { if (this.page.id != page.id) requestLayout() }
        return
      }
      requestLayout()
      invalidate()
    }
    this.paginated = paginated
    this.dark = dark
    val reschedule = tools.keepGuide != this.tools.keepGuide
    this.tools = tools
    if (reschedule) writing.schedule()
    if (replaced) {
      val length = editor.length()
      val saved = cursor?.takeIf { it.all { offset -> offset in 0..length } }
      editor.setSelection(saved?.get(0) ?: 0, saved?.get(1) ?: 0)
      if (width > 0 && height > 0) display(initialView(page.height.toDouble()))
    }
    if (switched || replaced) {
      if (tools.selected == EditorTool.TEXT) {
        if (replaced && editor.isFocused) context.getSystemService(InputMethodManager::class.java)?.restartInput(editor)
        editor.focusForTyping()
      } else if (leavingText || editor.hasFocus()) {
        // Compose may have cleared focus already, while Android still serves the old connection.
        editor.finishEditing()
        editor.invalidatePageInput()
        editor.clearFocus()
        requestFocus()
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
      }
    }
  }

  internal fun change(next: NotePage) {
    if (readingOnly || next === page || next == page) return
    val commit = commitPage
    val accepted = if (commit == null) next else commit(page, next) ?: return
    editor.onSettled = null
    study.bind(page, accepted)
    page = accepted
    selection.refresh(accepted)
    if (accepted.text != next.text) editor.bind(accepted.text, dark && accepted.paperFollowsTheme)
    requestLayout()
    invalidate()
    onChange(accepted)
  }

  fun clearSelection() {
    pendingSelection = null
    selection.clear()
  }

  fun selectedObjects(): Pair<Set<String>, RectF>? =
    if (selection.ids.isEmpty()) null else selection.ids.toSet() to RectF(selection.area)

  /** N1 · Sceglie gli oggetti appena incollati, anche se la pagina che li contiene non è ancora arrivata al foglio. */
  fun selectWhenShown(ids: Set<String>) {
    if (ids.isEmpty()) return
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

  fun showWheel(at: ScreenPoint = ScreenPoint(width / 2.0, height / 2.0)) {
    if (readingOnly) return
    wet.handoff()
    val placement = transform?.placeWheel(at, resources.displayMetrics.density * 116.0)
    if (placement != null) onWheel(placement)
  }

  fun visibleCenter(): SheetPoint = transform?.let { it.toSheet(it.viewport.center) }
    ?: SheetPoint(page.width / 2.0, page.height / 2.0)

  fun restore(point: SheetPoint, zoom: Double) {
    if (width <= 0 || height <= 0) return
    display(SheetTransform(page.width.toDouble(), page.height.toDouble(), viewport(), zoom = zoom, readingPoint = point))
  }

  private fun viewport() = Viewport(width.toDouble(), height.toDouble())

  internal fun display(view: SheetTransform) {
    if (view !== transform) study.frame = null
    val before = transform
    if (before != null && (before.scale != view.scale || before.origin != view.origin)) wet.handoff()
    transform = view
    val scale = view.scale.toFloat()
    toScreen.setScale(scale, scale)
    toScreen.postTranslate(view.origin.x.toFloat(), view.origin.y.toFloat())
    editor.scaleX = scale
    editor.scaleY = scale
    editor.translationX = view.origin.x.toFloat()
    editor.translationY = view.origin.y.toFloat()
    lastView?.let {
      it[0] = view.zoom
      it[1] = view.readingPoint.x
      it[2] = view.readingPoint.y
    }
    if (before != null && before.origin != view.origin) announceScroll()
    invalidate()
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
    wetView?.measure(MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY))
    editor.measure(MeasureSpec.makeMeasureSpec(page.width.roundToInt(), MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
  }

  private fun initialView(extent: Double) = lastView?.takeIf { it[0] > 0 }?.let {
    SheetTransform(page.width.toDouble(), extent, viewport(), zoom = it[0], readingPoint = SheetPoint(it[1], it[2]))
  } ?: SheetTransform(page.width.toDouble(), extent, viewport())

  override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
    if (width <= 0 || height <= 0) return
    editor.layout(0, 0, editor.measuredWidth, editor.measuredHeight)
    wetView?.layout(0, 0, width, height)
    val extent = max(page.height.toDouble(), editor.measuredHeight.toDouble())
    // The true height of overflowing text is only known at this point. Applying the old
    // nominal bottom first would overwrite the user's saved reading point.
    var next = if (pageNeedsLayout) initialView(extent) else transform ?: initialView(extent)
    pageNeedsLayout = false
    val resized = width != lastWidth || height != lastHeight
    if (resized) {
      next = next.withViewport(viewport())
      lastWidth = width
      lastHeight = height
    }
    if (next.sheetHeight != extent) next = next.withSheetHeight(extent)
    val textEnd = if (paginated && editor.height > page.height && editor.length() > 0) {
      editor.layout?.let { lines ->
        val room = (page.height.toInt() - editor.totalPaddingTop - editor.totalPaddingBottom).coerceAtLeast(0)
        val lastLine = lines.getLineForVertical(room)
        val start = lines.getLineStart(lastLine)
        if (lines.getLineBottom(lastLine) > room &&
          (start < editor.length() || page.text.paragraphs.lastOrNull()?.start == start)) start else null
      }
    } else null
    if (overflow != textEnd) {
      overflow = textEnd
      post { onOverflow(overflow) }
    }
    if (editor.hasFocus() && (revealCursor || resized)) {
      editor.cursorRect()?.let { cursor ->
        val old = transform
        // Resizing for the dock or immersive mode must not drag a manually scrolled
        // page back to a distant caret. New typing still always reveals the caret.
        if (!revealCursor && old != null && (old.origin.y + cursor.bottom * old.scale < 0 ||
            old.origin.y + cursor.top * old.scale > old.viewport.heightPx ||
            old.origin.x + cursor.right * old.scale < 0 ||
            old.origin.x + cursor.left * old.scale > old.viewport.widthPx)) return@let
        val padding = minOf(height / 6.0, width / 12.0)
        fun distance(start: Double, end: Double, size: Int) = when {
          end + padding > size -> size - padding - end
          start < padding -> padding - start
          else -> 0.0
        }
        val origin = next.origin
        val scale = next.scale
        next = next.panBy(
          distance(origin.x + cursor.left * scale, origin.x + cursor.right * scale, width),
          distance(origin.y + cursor.top * scale, origin.y + cursor.bottom * scale, height),
        )
      }
    }
    revealCursor = false
    display(next)
    listening.laidOut()
    pdfNavigation.laidOut()
    readingMark.laidOut()
    removeCallbacks(grow)
    if (!paginated && editor.height > page.height && page.height < 10_000_000f) post(grow)
  }

  override fun onDraw(canvas: Canvas) {
    val view = transform ?: return
    val paperColor = if (dark && page.paperFollowsTheme) Color.BLACK else Color.WHITE
    canvas.drawColor(surround ?: paperColor)
    if (surround != null) {
      // La carta occupa tutta la striscia, anche il testo che scende oltre l'altezza nominale.
      paperFill.color = paperColor
      canvas.drawRect(view.origin.x.toFloat(), view.origin.y.toFloat(), (view.origin.x + page.width * view.scale).toFloat(),
        (view.origin.y + view.sheetHeight * view.scale).toFloat(), paperFill)
    }
    val lifted = selection.live()
    paper.draw(canvas, page, toScreen, dark, bitmap, missingMedia, lifted?.lifted?.ids ?: emptySet())
    if (lifted != null) paper.drawImages(canvas, page, lifted.images, toScreen, lifted.matrix, dark, bitmap, missingMedia)
    pdfNavigation.draw(canvas, toScreen)
    readingMark.draw(canvas, toScreen)
    canvas.withClip(view.origin.x.toFloat(), view.origin.y.toFloat(),
      (view.origin.x + page.width * view.scale).toFloat(), (view.origin.y + page.height * view.scale).toFloat()) {
      writing.draw(canvas, view)
      val live = touch.live()
      val darkInk = dark && page.paperFollowsTheme
      // Sullo schermo il tratto in corso e quelli appena finiti li mostra lo strato bagnato (D40); in una copia no.
      val onScreen = canvas.isHardwareAccelerated
      if (live?.brush == Brush.HIGHLIGHTER) ink.drawLive(canvas, live, toScreen, darkInk)
      ink.drawSnapshot(canvas, page.strokes, toScreen, darkInk, deferTape = true,
        uncovered = if (study.count > 0) study::reveal else null,
        skip = if (onScreen) wet.pending else emptySet(), pieces = erasedPieces(), lifted = lifted?.lifted)
      study.frame = inkIndex
      if (live != null && live.brush != Brush.HIGHLIGHTER && live.brush != Brush.TAPE && !(onScreen && wet.drawing)) {
        ink.drawLive(canvas, live, toScreen, darkInk)
      }
    }
  }

  override fun dispatchDraw(canvas: Canvas) {
    canvas.withSave {
      transform?.let { view ->
        canvas.clipRect(view.origin.x.toFloat(), view.origin.y.toFloat(),
          (view.origin.x + page.width * view.scale).toFloat(), (view.origin.y + view.sheetHeight * view.scale).toFloat())
      }
      super.dispatchDraw(canvas)
    }
    listening.draw(canvas, toScreen)
    transform?.let { view ->
      val live = touch.live()
      val lifted = selection.live()?.lifted
      if (study.count > 0 || live?.brush == Brush.TAPE || lifted?.strokes?.any { it.brush == Brush.TAPE } == true) {
        canvas.withClip(view.origin.x.toFloat(), view.origin.y.toFloat(),
          (view.origin.x + page.width * view.scale).toFloat(), (view.origin.y + page.height * view.scale).toFloat()) {
          val darkInk = dark && page.paperFollowsTheme
          ink.foreground(canvas, toScreen, darkInk, study::reveal, resources.displayMetrics.density / view.scale.toFloat(),
            erasedPieces(), lifted)
          if (live?.brush == Brush.TAPE) ink.drawLive(canvas, live, toScreen, darkInk)
        }
        if (study.animating) postInvalidateOnAnimation()
      }
    }
    touch.drawOverlay(canvas, toScreen)
    transform?.let { selection.drawOverlay(canvas, it, dark && page.paperFollowsTheme) }
    scroll.draw(canvas)
  }

  override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
    scroll.wheel(event) || (!readingOnly && touch.generic(event)) || super.dispatchGenericMotionEvent(event)

  override fun dispatchTouchEvent(event: MotionEvent): Boolean {
    var stoppedFling = false
    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
      onGestureStart()
      stoppedFling = scroll.moving
      scroll.stop()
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
      readingMark.clear()
      onWheel(null)
      parent?.requestDisallowInterceptTouchEvent(true)
      textTouch = !readingOnly && !stoppedFling && tools.selected == EditorTool.TEXT && !event.isStylus(0) && !touch.onInlineImage(event)
      originalTouch?.recycle()
      originalTouch = if (textTouch) MotionEvent.obtain(event) else null
      selectionStart = editor.selectionStart
      selectionEnd = editor.selectionEnd
    }
    val start = originalTouch
    if (textTouch && start != null) {
      listening.input(event)
      val scroll = event.actionMasked == MotionEvent.ACTION_MOVE &&
        event.eventTime - start.downTime < ViewConfiguration.getLongPressTimeout() &&
        kotlin.math.hypot(event.x - start.x, event.y - start.y) > slop
      if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN || scroll) {
        val cancel = MotionEvent.obtain(event)
        cancel.action = MotionEvent.ACTION_CANCEL
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
        if (selectionStart >= 0 && selectionEnd >= 0) {
          editor.setSelection(selectionStart.coerceAtMost(editor.length()), selectionEnd.coerceAtMost(editor.length()))
        }
        revealCursor = false
        textTouch = false
        touch.consume(start)
        start.recycle()
        originalTouch = null
      } else {
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP && !handled) {
          editor.setSelection(editor.length())
          editor.focusForTyping()
        }
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
          start.recycle()
          originalTouch = null
          textTouch = false
        }
        return true
      }
    }
    val handled = touch.consume(event, stoppedFling)
    if (study.pending) listening.cancelTap() else listening.input(event)
    return handled
  }

  override fun dispatchKeyEvent(event: KeyEvent): Boolean {
    // N1 · Pag↓, Pag↑, Inizio e Fine scorrono la nota quando non si sta scrivendo testo (anche in lettura).
    if (!editor.isFocused && event.action == KeyEvent.ACTION_DOWN && !event.isAltPressed && scroll.key(event.keyCode)) {
      return true
    }
    if (readingOnly) return super.dispatchKeyEvent(event)
    val command = !event.isAltPressed && (event.isCtrlPressed || event.isMetaPressed)
    if (!editor.isFocused && event.action == KeyEvent.ACTION_DOWN && command && selection.ids.isNotEmpty() &&
      (event.keyCode == KeyEvent.KEYCODE_C || event.keyCode == KeyEvent.KEYCODE_X)) {
      if (event.repeatCount == 0) copySelection(cut = event.keyCode == KeyEvent.KEYCODE_X)
      return true
    }
    if (!editor.isFocused && event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_V && command) {
      // N1 · Se gli appunti di sistema hanno ancora i nostri tratti, si incollano quelli; altrimenti una foto, come prima.
      if (event.repeatCount == 0 && !(InkClipboard.preferred(context) && onPasteInk()) && !editor.pastePhoto()) {
        editor.clipboardError()
      }
      return true
    }
    if (!editor.isFocused && event.action == KeyEvent.ACTION_DOWN && event.isPrintingKey &&
      !event.isAltPressed && !event.isCtrlPressed && !event.isMetaPressed) editor.focusForTyping(false)
    return super.dispatchKeyEvent(event)
  }

  override fun dispatchDragEvent(event: DragEvent): Boolean {
    if (readingOnly) return false
    if (event.action == DragEvent.ACTION_DRAG_STARTED) {
      dragTarget = page.id.takeIf { event.clipDescription?.hasMimeType(IncomingPhoto.MIME) == true }
    }
    val target = dragTarget ?: return super.dispatchDragEvent(event)
    if (event.action == DragEvent.ACTION_DRAG_ENDED) dragTarget = null
    if (event.action != DragEvent.ACTION_DROP) return true
    if (target != page.id || !event.x.isFinite() || !event.y.isFinite()) return false
    val point = transform?.toSheet(ScreenPoint(event.x.toDouble(), event.y.toDouble())) ?: return false
    if (point.x !in 0.0..page.width.toDouble() || point.y !in 0.0..page.height.toDouble()) return false
    val photo = IncomingPhoto.fromDrop(context, event) ?: return false
    return photo.offer {
      editor.finishEditing()
      onIncomingPhoto(target, point, it)
    }
  }

  override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
    super.onWindowFocusChanged(hasWindowFocus)
    if (!hasWindowFocus) {
      study.cancel()
      touch.cancel()
      wet.handoff()
    } else wet.resume()
  }

  /** D40 · Una pagina sopra, una transizione, il foglio nascosto: i tratti dello strato tornano al foglio. */
  override fun onVisibilityAggregated(isVisible: Boolean) {
    super.onVisibilityAggregated(isVisible)
    if (!isVisible) wet.handoff()
  }

  /**
   * D40 · Qualcosa sta per comparire sopra il foglio (un pannello, un menu, i comandi a schermo intero, una barra di
   * avanzamento, la pagina dopo): lo strato bagnato, che sta sopra a tutta la finestra, passa i tratti al foglio.
   */
  fun settleInk() = wet.handoff()

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    // Un figlio si aggiunge dopo, non mentre la finestra si sta attaccando.
    post { if (isAttachedToWindow) wet.attach() }
  }

  override fun onDetachedFromWindow() {
    wet.detach()
    scroll.reset()
    touch.reset()
    touch.release()
    study.cancel()
    study.coverAll()
    dragTarget = null
    originalTouch?.recycle()
    originalTouch = null
    removeCallbacks(grow)
    removeCallbacks(scrolled)
    scrollAnnounced = false
    ink.clear()
    super.onDetachedFromWindow()
  }

  /** D41 · Quello che la gomma ha lasciato di un tratto mentre passa, o `null` se è intatto. */
  private fun erasedPieces(): ((PenStroke) -> List<PenStroke>?)? =
    touch.erasing()?.takeIf { it.base === page && it.changed }?.let { gesture -> gesture::piecesOf }

  /** I tratti come si vedono adesso: la pagina, con il lavoro della gomma ancora in corso. */
  internal fun displayedStrokes(): List<PenStroke> {
    val pieces = erasedPieces() ?: return page.strokes
    return page.strokes.flatMap { pieces(it) ?: listOf(it) }
  }

  /** D41 · I tratti della pagina vicini a un rettangolo del foglio, dall'indice spaziale del disegno. */
  internal fun strokesNear(left: Double, top: Double, right: Double, bottom: Double): List<PenStroke> {
    val found = ArrayList<PenStroke>()
    inkIndex.near(page.strokes, left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat()) { found += it }
    return found
  }

  /** N1 · Il riquadro della selezione sullo schermo, come si vede adesso (anche durante un gesto). */
  internal fun selectionOutline(): RectF? = transform?.let { selection.outline(it) }

  internal fun gripCenter(grip: Grip): ScreenPoint? = transform?.let { selection.center(grip, it) }

  internal fun gripAt(point: ScreenPoint): Grip? = transform?.let { selection.gripAt(point, it) }

  /**
   * N1 · Copia (o taglia, in un passo di storia) la selezione negli appunti dell'app, con un'immagine PNG in quelli di
   * sistema per le altre app.
   */
  internal fun copySelection(cut: Boolean): Boolean {
    val ids = selection.ids
    if (ids.isEmpty()) return false
    val content = InkClip.capture(page, ids) ?: return false
    val entry = InkClipboard.copy(context, noteId, content, if (offersPicture) picture(content) else null)
    onCopied(entry)
    if (cut && !readingOnly) {
      if (content.images.isEmpty()) removeCut(ids, null)
      else {
        // Le foto si tolgono solo quando sono negli appunti: una foto che non si copia resta qui, e lo si dice.
        val pageId = page.id
        entry.whenSettled(main) { if (isAttachedToWindow && page.id == pageId) removeCut(ids, entry) }
      }
    }
    return true
  }

  private fun removeCut(ids: Set<String>, entry: InkClipboard.Entry?) {
    val kept = page.images.filter { image ->
      image.id in ids && !image.locked && entry != null && entry.files[image.asset.sha256]?.isFile != true
    }.mapTo(HashSet()) { it.id }
    val before = page
    change(page.copy(strokes = page.strokes.filterNot { it.id in ids },
      images = page.images.filterNot { it.id in ids && !it.locked && it.id !in kept }))
    if (page !== before) {
      if (kept.isEmpty()) clearSelection() else selection.select(kept)
    }
    if (kept.isNotEmpty()) onCutKept(kept.size)
  }

  /**
   * La selezione disegnata su carta bianca, al più [CLIP_PIXELS] di lato: quello che un'altra app riceve. Le foto si
   * prendono adesso dalla cache del foglio; il disegno e la PNG si fanno fuori dal thread principale.
   */
  private fun picture(content: InkClip.Content): (() -> Bitmap?)? {
    if (content.width <= 0f || content.height <= 0f) return null
    val photos = HashMap<String, Bitmap?>()
    for (image in content.images) photos.getOrPut(image.asset.sha256) { bitmap(image.asset, null) }
    val missing = missingMedia
    val paper = NotePage(width = page.width, height = page.height)
    return {
      val margin = 8f
      val scale = minOf(2f, CLIP_PIXELS / (maxOf(content.width, content.height) + 2 * margin))
      val width = ((content.width + 2 * margin) * scale).roundToInt().coerceAtLeast(1)
      val height = ((content.height + 2 * margin) * scale).roundToInt().coerceAtLeast(1)
      val bitmap = createBitmap(width, height)
      val canvas = Canvas(bitmap)
      canvas.drawColor(Color.WHITE)
      val matrix = Matrix().apply {
        setTranslate(margin - content.left, margin - content.top)
        postScale(scale, scale)
      }
      PaperRenderer().drawImages(canvas, paper, content.images, matrix, null, false,
        bitmap = { asset, _ -> photos[asset.sha256]?.takeUnless { it.isRecycled } }, missingMedia = missing)
      NotebookInkRenderer().draw(canvas, content.strokes, matrix, dark = false)
      bitmap
    }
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
    if (!readingOnly) for ((index, item) in checklist().withIndex()) {
      val label = context.getString(if (item.second) R.string.qn_uncheck_item else R.string.qn_check_item, item.third)
      info.addAction(AccessibilityNodeInfo.AccessibilityAction(CHECK_ACTION + index, label))
    }
  }

  /** N1 · Le caselle della pagina per TalkBack: inizio del paragrafo, spuntata, le sue prime parole. */
  private fun checklist(): List<Triple<Int, Boolean, String>> {
    val text = page.text
    val paragraphs = text.paragraphs
    val items = ArrayList<Triple<Int, Boolean, String>>()
    for ((index, paragraph) in paragraphs.withIndex()) {
      if (paragraph.style.list != ParagraphList.CHECKLIST) continue
      val end = paragraphs.getOrNull(index + 1)?.start ?: text.value.length
      val words = text.value.substring(paragraph.start.coerceIn(0, text.value.length), end.coerceIn(0, text.value.length))
        .trim().take(CHECK_LABEL)
      items += Triple(paragraph.start, paragraph.style.checked, words)
      if (items.size == CHECK_ACTIONS) break
    }
    return items
  }

  override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
    if (action in CHECK_ACTION until CHECK_ACTION + CHECK_ACTIONS) {
      if (readingOnly) return false
      val item = checklist().getOrNull(action - CHECK_ACTION) ?: return false
      editor.toggleCheckbox(item.first)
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
  internal val inkGeometryBuilds: Int get() = ink.geometryBuilds

  /** D40 · I nastri che coprono la carta in vista: lo strato bagnato resta sotto di loro. */
  internal fun coveringTapes(): List<PenStroke> = inkIndex.visibleTapes().filter { study.reveal(it.id) <= 0f }

  internal fun addWetView(view: android.view.View) {
    wetView = view
    addView(view)
  }

  internal fun removeWetView(view: android.view.View) {
    if (wetView === view) wetView = null
    removeView(view)
  }

  internal fun extendAt(position: Double): NotePage {
    if (paginated || position < page.height - page.width / 4) return page
    return page.copy(height = max(page.height, (position + page.width * .75).toFloat()).coerceAtMost(10_000_000f))
  }
}

private const val CLIP_PIXELS = 2048f
private const val SCROLL_ANNOUNCE_MS = 100L
/** Le azioni delle caselle: un intervallo che non tocca quelle di Android (bit e `android.R.id`) né le risorse dell'app. */
private const val CHECK_ACTION = 0x51000000
private const val CHECK_ACTIONS = 20
private const val CHECK_LABEL = 40
private const val ENLARGE = 1.1f
private val SELECTION_ACTIONS = intArrayOf(R.string.qn_selection_enlarge, R.string.qn_selection_shrink,
  R.string.qn_selection_turn, R.string.qn_copy_selection, R.string.qn_cut_selection)

internal fun MotionEvent.isStylus(index: Int) =
  getToolType(index) == MotionEvent.TOOL_TYPE_STYLUS || getToolType(index) == MotionEvent.TOOL_TYPE_ERASER

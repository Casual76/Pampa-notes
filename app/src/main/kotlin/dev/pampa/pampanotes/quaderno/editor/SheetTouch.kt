package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import dev.pampa.pampanotes.core.quaderno.ink.TapePlacement
import dev.pampa.pampanotes.core.quaderno.ink.EraseGesture
import dev.pampa.pampanotes.core.quaderno.ink.InkEdits
import dev.pampa.pampanotes.core.quaderno.ink.PageEraser
import dev.pampa.pampanotes.core.quaderno.ink.StudyTape
import dev.pampa.pampanotes.core.quaderno.ink.transferRadius
import dev.pampa.pampanotes.core.quaderno.input.*
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.visibleTextColor
import dev.pampa.pampanotes.quaderno.InkClipboard
import dev.pampa.pampanotes.quaderno.ink.TapeShape
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import kotlin.math.*

internal class SheetTouch(private val sheet: NotebookSheet) {
  private val button = StylusButton()
  private var pointer = -1
  private var awaitingContact = false
  private var movingView = false
  private val fingers = FingerMotion(sheet)
  private var ignoredHands = 0
  private class MarkPair(
    val first: ScreenPoint, val second: ScreenPoint, val page: NotePage,
    val origin: ScreenPoint, val scale: Double, val other: Int,
  ) {
    var zooming = false
    var lifted = false
    var finish: AudioAnchor? = null
    fun position(point: ScreenPoint) = SheetPoint((point.x - origin.x) / scale, (point.y - origin.y) / scale)
  }
  private var pair: MarkPair? = null
  private var fingerInterrupted = false
  /** A finger's mark whose samples ended with a resize. Android can still withdraw the contact before it lifts. */
  private class ClosedMark(val page: String, val finish: AudioAnchor?)
  private var closed: ClosedMark? = null

  private fun beyondDrift() = travelled > minOf(slop.toDouble(), resourcesPx(FINGER_STROKE_DP).toDouble())

  internal fun paperForDrawing(page: NotePage) = fingers.paperForDrawing(page)
  internal fun viewForDisplay(view: SheetTransform) = if (movingView) view else fingers.onPaper(view)
  private var stylus = false
  private var last: ScreenPoint? = null
  private var focus: ScreenPoint? = null
  private var distance = 0.0
  /** How much the two fingers have opened or closed while the zoom is kept as it is. */
  private var widened = 1.0
  private var first = SheetPoint(0.0, 0.0)
  private var latest = first
  private var downTime = 0L
  private var current = NotebookTools()
  private var drawing: InkPoints.Builder? = null
  /** When the stroke which is being drawn began: later than the touch, if the pen has been out of the paper. */
  private var inkTime = 0L
  /** Where the pen is while it is out of the paper, and how far from it has been. */
  private var outside: SheetPoint? = null
  private var strayed = 0.0
  private var live: PenStroke? = null
  private var shape: PenStroke? = null
  private val pause = ShapePause()
  private var lastSampleTime = 0
  private var gestureId = ""
  private var anchor: AudioAnchor? = null
  private var suppressed = false
  private var panning = false
  /** N1 · Il gesto tiene una maniglia della selezione (o il suo interno, per spostarla). */
  private var manipulating = false
  /** M3 · Maniglia (o interno) toccata ma ancora entro la soglia di sistema: un tocco fermo non modifica niente. */
  private var pendingGrip: Grip? = null
  /** L1/L2 · Contatto largo (palmo): non spunta caselle, non prende maniglie, non sposta. */
  private var palm = false
  /** N1 · La casella di una lista sotto il primo punto: un tocco la spunta, con qualunque strumento ([TAP_TOOLS]). */
  private var tapBox: Int? = null
  /** N2b (H3) · Indice della pagina che contiene [tapBox], se toccata col dito mentre era visibile ma non attiva. */
  private var tapBoxPage: Int = -1
  /** N6 · URL sicuro toccato: un tocco breve e fermo lo apre senza lasciare segni sul foglio. */
  private var tapLink: String? = null
  /** N6 · Tabella toccata (`pageId`, `tableId`): un tocco breve e fermo apre il foglio di modifica. */
  private var tapTable: Pair<String, String>? = null
  private var down = ScreenPoint(0.0, 0.0)
  private var travelled = 0.0
  /** N1 · La velocità del dito che trascina la carta, per il lancio. Un pizzico nel gesto lo esclude. */
  private var velocity: VelocityTracker? = null
  private var pinched = false
  private val trace = mutableListOf<SheetPoint>()
  /** D41 · La gomma in corso, e i punti del gesto che non ha ancora fatto passare. */
  private var erasing: PageEraser? = null
  private val fresh = ArrayList<SheetPoint>()
  private var traced: SheetPoint? = null
  /** D40 · Il tratto in corso sta sullo strato bagnato. */
  private var wet = false
  /** Una forma riconosciuta è stata lasciata (la penna si è mossa ancora): lo strato ridisegna tutto. */
  private var shapeDropped = false
  private val slop = ViewConfiguration.get(sheet.context).scaledTouchSlop
  private val doubleTapTimeout = ViewConfiguration.getDoubleTapTimeout().toLong()
  private val doubleTapSlop = ViewConfiguration.get(sheet.context).scaledDoubleTapSlop.toDouble()
  private val minFlingVelocity = ViewConfiguration.get(sheet.context).scaledMinimumFlingVelocity.toFloat()
  private val overlay = Paint(Paint.ANTI_ALIAS_FLAG)
  private val overlayHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
  }
  private val lassoFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
  private val hoverFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
  private val hoverStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
  private val hoverRect = RectF()
  private val loupeShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
  private val loupeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
  private val loupeRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
  private val loupeBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
  private enum class RulerMode { NONE, DRAG, ROTATE_HANDLE, TWO_FINGER }
  private var rulerMode = RulerMode.NONE
  private var rulerRawAngle = 0.0
  private var rulerRotateStartPointerAngle = 0.0
  private var rulerTwoId0 = -1
  private var rulerTwoId1 = -1
  private var rulerTwoFocus = ScreenPoint(0.0, 0.0)
  private var rulerTwoAngle = 0.0
  private var rulerEdgeLock: RulerEdgeLock? = null
  private var rulerSheetOrigin: SheetPoint? = null
  private var rulerSheetDirX = 0.0
  private var rulerSheetDirY = 0.0
  private var rulerDragTravelled = 0.0
  /** The fingers which were holding the ruler when the pen came down, and still are. Null when the pen found nobody. */
  private var rulerHolders: List<Int>? = null
  private var rulerHeldAs = RulerMode.NONE
  private var lastRulerBadgeTapMs = 0L
  private var eyedropping = false
  private var eyedropperPoint: ScreenPoint? = null
  private var eyedropperColor: Int = Color.BLACK
  /**
   * Congela `glassBackdropSource` durante tutti i gesti che ridisegnano il foglio (pan, pinch, gomma, lazo, righello,
   * contagocce, tratti non-wet o con guida attiva), lasciandolo fermo sui tratti puri sul front buffer (che non
   * invalidano il foglio) per evitare ri-registrazioni offscreen a ogni sollevamento penna.
   */
  internal val isInteracting: Boolean
    get() = rulerMode != RulerMode.NONE ||
      eyedropping ||
      focus != null ||
      (pointer != -1 && !suppressed && !palm && (!wet || !sheet.wet.drawing || sheet.writing.animating))
  internal fun activeRulerEdgeSide(): Int = rulerEdgeLock?.side ?: 0
  internal fun isManipulatingRuler(): Boolean = rulerMode != RulerMode.NONE
  /** Lotto E · Lunghezza in unità foglio del segmento in corso lungo il bordo del righello. */
  internal fun activeRulerSegmentUnits(): Int? {
    if (rulerEdgeLock == null) return null
    val origin = rulerSheetOrigin ?: return null
    val cur = latest ?: return null
    val dist = hypot(cur.x - origin.x, cur.y - origin.y).roundToInt()
    return dist.takeIf { it >= 5 }
  }
  internal fun cancelRuler(notify: Boolean = true) {
    val wasActive = rulerMode != RulerMode.NONE
    rulerMode = RulerMode.NONE
    rulerTwoId0 = -1
    rulerTwoId1 = -1
    rulerEdgeLock = null
    rulerSheetOrigin = null
    if (wasActive) {
      pointer = -1
      stylus = false
      last = null
      if (notify) sheet.updateInteracting()
    }
  }
  internal fun cancelEyedropper(notify: Boolean = true) {
    val wasActive = eyedropping
    eyedropping = false
    eyedropperPoint = null
    sheet.releaseEyedropperSnapshot()
    if (wasActive) {
      pointer = -1
      stylus = false
      last = null
      if (notify) sheet.updateInteracting()
    }
  }
  private val lassoDashRing = arrayOfNulls<DashPathEffect>(LASSO_DASH_FRAMES)
  private var lassoDashScale = Float.NaN
  private var lassoDashDensity = Float.NaN
  private var lassoTickScheduled = false
  private val lassoTick = Runnable {
    lassoTickScheduled = false
    if (trace.isNotEmpty() && current.selected == EditorTool.LASSO && !sheet.reducedMotion && sheet.isAttachedToWindow) {
      sheet.invalidate()
    }
  }
  private var hoverLassoDash: DashPathEffect? = null
  private var hoverLassoDensity = Float.NaN
  private val contour = Path()
  private val laserClip = RectF()
  private var pointerLight: LaserPointer? = null
  /** N6b · Anteprima live in hover S Pen (coordinate schermo, zero allocazioni in disegno). */
  private var hoverPoint: ScreenPoint? = null
  private var hoverButtonDown = false
  private var hoverPointer = -1
  private var hoverDevice = 0
  private var hoverSource = 0
  // The actual hover sample can be closer than the minimum step for redrawing the cursor.
  private var lastHover: ScreenPoint? = null
  private var stationaryEdge = false
  private var wheelAllowed = false
  private var wheelTip = -1
  private var eraserReachedWheel = false
  var wheelEraser = false
    private set
  private var hoverTailEraser = false
  internal val currentHoverPoint: ScreenPoint? get() = hoverPoint
  /** N6b · Stato doppio tocco dito per alternare zoom 100% ↔ 175%. */
  private var lastTapTime = 0L
  private var lastTapPoint = ScreenPoint(0.0, 0.0)
  private var stoppedFlingDown = false
  /** HIGH #4 · Stato bordi e zoom catturati al tocco giù prima che il pan modifichi `transform`. */
  private var downAtLeftEdge = false
  private var downAtRightEdge = false
  private var downZoom = 1.0
  /** N6b · Stato tocco rapido con 2/3 dita (Annulla/Ripeti), separato da [stopGesture] così funziona anche con drawWithFinger. */
  private var multiTapActive = false
  private var multiTapStartTime = 0L
  private var multiTapMaxCount = 0
  private var multiTapTracked = 0
  private val multiTapIds = IntArray(3)
  private val multiTapDownX = DoubleArray(3)
  private val multiTapDownY = DoubleArray(3)
  private val align = Runnable {
    val points = drawing ?: return@Runnable
    val raw = live() ?: return@Runnable
    // Tiny oscillations at rest should not lengthen the path used for recognition.
    val fitting = pause.forRecognition(raw.points, points) ?: return@Runnable
    val stroke = if (fitting === raw.points) raw else raw.copy(points = fitting)
    val straight = InkEdits.straighten(stroke)
    if (straight !== stroke) {
      shape = straight
      if (wet && !sheet.wet.drawing) {
        wet = false
        sheet.updateInteracting()
      }
      if (wet) sheet.wet.replace(straight)
      sheet.invalidate()
    } else pause.notRecognized()
  }

  private val inspect = Runnable {
    val slot = sheet.slotAtScreen(down) ?: return@Runnable
    val targetPage = sheet.pages[slot.index]
    val at = sheet.screenToPage(down, slot)
    val image = targetPage.images.lastOrNull { !it.locked && it.contains(at) } ?: return@Runnable
    suppressed = true
    drawing = null
    live = null
    if (wet) sheet.wet.drop()
    wet = false
    if (slot.index != sheet.activeIndex) sheet.activatePage(slot.index, notifySession = true)
    sheet.invalidate()
    sheet.writing.cancel()
    sheet.onImage(image)
  }
  /** What a finger touched, and how the sheet was then: [image] is null where there was no photo. */
  private class PhotoTouch(
    val page: String?, val image: String?, val tool: EditorTool, val active: String, val zoom: Double, val at: ScreenPoint,
  )
  private var photoTouch: PhotoTouch? = null

  /** A photo touched with a finger is chosen, to move it or make it smaller without the lasso, and a touch elsewhere lets it go.
   * After the time of a second touch, which zooms. If in the meantime the sheet has moved or the tool is another, nothing happens. */
  private val choosePhoto = Runnable {
    val touch = photoTouch ?: return@Runnable
    photoTouch = null
    val view = sheet.transform ?: return@Runnable
    if (sheet.readingOnly || isInteracting || sheet.tools.selected != touch.tool || sheet.page.id != touch.active || view.zoom != touch.zoom || view.origin != touch.at) return@Runnable
    if (touch.image == null) {
      if (sheet.selection.byFinger) sheet.clearSelection()
      return@Runnable
    }
    val index = sheet.pages.indexOfFirst { it.id == touch.page }
    if (index < 0 || sheet.pages[index].images.none { it.id == touch.image && !it.locked }) return@Runnable
    if (index != sheet.activeIndex) sheet.activatePage(index, notifySession = true)
    sheet.editor.finishEditing()
    sheet.selection.select(setOf(touch.image))
    sheet.selection.byFinger = true
  }
  /** Who may be choosing the words of a PDF, from the touch until the words are read: also after the lift. */
  private var wordPress: Any? = null
  /** The contact is taking the words it passes over, or carries one end of the choice. */
  private var choosing = false
  /** The contact which has chosen, until the next one: the system can still say that it was a hand. */
  private var chooser = -1
  /** When the pen was last seen, on the glass or above it: a hand which rests near it does not choose words. */
  private var penSeen = Long.MIN_VALUE / 2
  private var penSeenUptime = -1L
  /** Also where the pen does nothing else, as in reading. */
  fun penNear(event: MotionEvent) {
    for (i in 0 until event.pointerCount) {
      if (event.isStylus(i)) {
        penSeen = event.eventTime
        penSeenUptime = SystemClock.uptimeMillis()
        return
      }
    }
  }
  internal fun penRecentlySeen(): Boolean =
    hoverPoint != null || (penSeenUptime >= 0L && (SystemClock.uptimeMillis() - penSeenUptime) in 0L..PEN_AWAY_MS)
  internal fun clearRecentPen() { penSeenUptime = -1L }
  private val chooseWord = Runnable {
    val press = wordPress ?: return@Runnable
    val byPen = stylus
    val landed = downTime
    fun hand() = !byPen && (lastHover != null || penSeen > landed)
    if (hand()) return@Runnable
    val at = last ?: return@Runnable
    val view = sheet.transform ?: return@Runnable
    val slot = sheet.slotAtScreen(at) ?: return@Runnable
    val page = sheet.pages[slot.index]
    sheet.printed.press(page, sheet.screenToPage(at, slot),
      wanted = { wordPress === press && !suppressed && !hand() && sheet.transform?.zoom == view.zoom },
      activate = { fromContact { sheet.activatePage(it, notifySession = true) } },
      held = {
        wordPress = null
        choosing = pointer != -1
        chooser = pointer
        if (choosing && !panning) {
          // The finger draws, and until now it was drawing a dot.
          drawing = null
          live = null
          if (wet) sheet.wet.drop()
          wet = false
          sheet.writing.cancel()
        }
        choosing
      })
  }

  /** The finger has gone away from the word: it scrolls, or zooms. */
  private fun leaveWord() {
    sheet.removeCallbacks(chooseWord)
    wordPress = null
    sheet.printed.forget()
    sheet.links.forget()
  }
  /** The finger is on the photo it has chosen: farther than a touch, it moves that and not the sheet. */
  private var held = false
  /** N1 · Col lazo, tenere fermo sulla carta offre di incollare lì quello che si è copiato. */
  private val pasteHere = Runnable {
    if (InkClipboard.entry == null || drawing != null) return@Runnable
    val at = last ?: return@Runnable
    suppressed = true
    trace.clear()
    sheet.invalidate()
    sheet.onPasteHere(first, at)
  }

  /** Compose may include a hovering pen in the changes of a fresh finger
   * DOWN on the same command. End only an idle hover on this wheel, never
   * a pressed button or an unfinished pen contact. */
  fun idleWheelExit(time: Long): MotionEvent? {
    val at = lastHover ?: return null
    if (!button.idleInAir || hoverTailEraser || wheelTip != -1) return null
    val origin = IntArray(2)
    sheet.getLocationInWindow(origin)
    val tip = MotionEvent.PointerProperties().apply {
      id = hoverPointer
      toolType = MotionEvent.TOOL_TYPE_STYLUS
    }
    val point = MotionEvent.PointerCoords().apply {
      x = at.x.toFloat() + origin[0]
      y = at.y.toFloat() + origin[1]
    }
    return MotionEvent.obtain(time, time, MotionEvent.ACTION_HOVER_EXIT, 1, arrayOf(tip), arrayOf(point),
      0, 0, 1f, 1f, hoverDevice, 0, hoverSource, 0)
  }

  fun changedButtonAtRest(event: MotionEvent): ScreenPoint? =
    if (hoverPointer == event.getPointerId(0) && hoverButtonDown != event.pressed()) lastHover else null

  fun generic(event: MotionEvent, fromWindow: Boolean = false): Boolean {
    if (sheet.eyedropperActive) return false
    val index = event.actionIndex
    if (index >= event.pointerCount || !event.isStylus(index)) return false
    penNear(event)
    val action = when (event.actionMasked) {
      MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
        val nextPoint = event.screen(index)
        val nextButton = event.pressed()
        val nextTail = event.getToolType(index) == MotionEvent.TOOL_TYPE_ERASER
        val prev = hoverPoint
        // Layout can replay the previous MOVE after a dedicated button event
        // or a stationary edge only the window received. Neither one was a MOVE.
        if (stationaryEdge && !fromWindow && hoverPointer == event.getPointerId(index) && lastHover == nextPoint) return true
        stationaryEdge = fromWindow
        lastHover = nextPoint
        if (prev == null && event.isStylus(index)) sheet.onPen()
        val minStep = resourcesPx(HOVER_MIN_STEP_DP).toDouble()
        hoverPointer = event.getPointerId(index)
        hoverDevice = event.deviceId
        hoverSource = event.source
        val moved = prev == null || hypot(nextPoint.x - prev.x, nextPoint.y - prev.y) >= minStep ||
          hoverButtonDown != nextButton || hoverTailEraser != nextTail
        if (moved) {
          hoverPoint = nextPoint
          hoverButtonDown = nextButton
          hoverTailEraser = nextTail
          sheet.invalidateHover()
        }
        StylusButton.Action.HOVER
      }
      MotionEvent.ACTION_HOVER_EXIT -> {
        clearHover()
        StylusButton.Action.HOVER_EXIT
      }
      MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE -> {
        if (event.actionButton != MotionEvent.BUTTON_STYLUS_PRIMARY) return false
        stationaryEdge = hoverPointer == event.getPointerId(index) && lastHover != null
        if (wheelTip == event.getPointerId(index)) wheelAllowed = false
        // PRESS can precede the high bit. A stationary low HOVER right
        // afterwards must still reach the button through the window.
        val nextButton = event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS || event.pressed()
        if (hoverButtonDown != nextButton) {
          hoverButtonDown = nextButton
          if (hoverPoint != null) sheet.invalidateHover()
        }
        if (event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS) StylusButton.Action.BUTTON_PRESS
        else StylusButton.Action.BUTTON_RELEASE
      }
      else -> return false
    }
    val effect = button.onEvent(event.getPointerId(index), action, event.pressed())
    if (effect == StylusButton.Effect.SHOW_OR_MOVE_WHEEL && !stylus) sheet.showWheel(event.screen(index))
    return true
  }

  private fun clearMultiTap() {
    multiTapActive = false
    multiTapMaxCount = 0
    multiTapTracked = 0
  }

  internal fun clearHover() {
    stationaryEdge = false
    lastHover = null
    val had = hoverPoint != null
    hoverPoint = null
    hoverButtonDown = false
    hoverTailEraser = false
    if (had) sheet.invalidateHover()
  }

  private fun MotionEvent.pressed() = buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY != 0
  private fun MotionEvent.screen(index: Int) = ScreenPoint(getX(index).toDouble(), getY(index).toDouble())

  fun onInlineImage(event: MotionEvent): Boolean {
    val page = sheet.page
    if (page.text.figures.isEmpty()) return false
    val point = sheet.screenToPage(event.screen(0))
    val image = page.images.lastOrNull { !it.locked && it.contains(point) } ?: return false
    return page.text.figures.any { it.imageId == image.id }
  }

  fun startsErasing(event: MotionEvent): Boolean =
    event.isStylus(0) && (event.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER ||
      button.erasesOnDown(event.getPointerId(0), event.pressed()))

  fun interruptWheel() {
    if (wheelEraser) eraserReachedWheel = true
    wheelAllowed = false
  }

  fun pressedOnWheel(id: Int): Boolean {
    if (wheelTip != id) return false
    interruptWheel()
    return true
  }

  /** A command owns a single uninterrupted contact. Keep sending the pen events
   * to the side-button state machine until the actual lift, including a pen
   * that lands while another pointer is already touching the glass. */
  fun blockWheelCommand(event: MotionEvent): Boolean {
    if (wheelEraser) return true
    val index = event.actionIndex
    val id = event.getPointerId(index)
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
        wheelAllowed = event.actionMasked == MotionEvent.ACTION_DOWN
        if (wheelAllowed) wheelTip = -1
        if (event.isStylus(index)) {
          wheelTip = id
          clearHover()
          val effect = button.onEvent(id, StylusButton.Action.DOWN, event.pressed())
          if (effect == StylusButton.Effect.TEMPORARY_ERASER ||
            event.getToolType(index) == MotionEvent.TOOL_TYPE_ERASER) wheelAllowed = false
        }
      }
      MotionEvent.ACTION_MOVE -> if (wheelTip != -1) {
        button.onEvent(wheelTip, StylusButton.Action.MOVE, event.pressed())
        if (event.pressed()) wheelAllowed = false
      }
      MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> if (id == wheelTip) {
        button.onEvent(id, StylusButton.Action.UP, event.pressed())
        wheelTip = -1
        if (event.pressed()) wheelAllowed = false
      }
    }
    return !wheelAllowed
  }

  fun canTakeWheelEraser(event: MotionEvent): Boolean =
    event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && pointer == -1 &&
      event.isStylus(event.actionIndex) && event.getPointerId(event.actionIndex) == wheelTip &&
      (button.isErasing || event.getToolType(event.actionIndex) == MotionEvent.TOOL_TYPE_ERASER) &&
      (0 until event.pointerCount).none { it != event.actionIndex && event.isStylus(it) }

  fun takeWheelEraser(event: MotionEvent) {
    penNear(event)
    wheelTip = -1
    awaitingContact = false
    clearMultiTap()
    begin(event, event.actionIndex, stoppedFling = false, fromWheel = true)
  }

  // A finger closing the wheel is independent of the pen. In particular it
  // cannot undo a dedicated release whose high button bit is still pending.
  fun dismissWheel(event: MotionEvent) {
    blockWheelCommand(event)
    interruptWheel()
    awaitingContact = true
    sheet.listening.cancelTap()
    clearMultiTap()
    lastTapTime = 0L
    lastRulerBadgeTapMs = 0L
  }

  // Check before routing the event to text, listening, the eyedropper or the canvas.
  fun acceptsContact(event: MotionEvent): Boolean {
    // When the tip dismissed the wheel, carry its button cycle to the real
    // UP even though the rest of the gesture no longer draws on this page.
    if (awaitingContact && wheelTip >= 0 && event.actionMasked != MotionEvent.ACTION_DOWN) {
      blockWheelCommand(event)
      return false
    }
    if (event.actionMasked == MotionEvent.ACTION_DOWN) wheelTip = -1
    if (event.actionMasked == MotionEvent.ACTION_DOWN ||
      (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && event.isStylus(event.actionIndex))) {
      awaitingContact = false
    }
    return !awaitingContact
  }

  private fun stillTapping(event: MotionEvent): Boolean {
    if (event.flags and MotionEvent.FLAG_CANCELED != 0 || event.eventTime - multiTapStartTime > MULTI_TAP_MS) return false
    val maxDrift = slop * 1.25
    for (p in 0 until event.pointerCount) {
      // The new pointer gets its own origin below. Every other pointer already has one.
      if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && p == event.actionIndex) continue
      val pid = event.getPointerId(p)
      val slot = (0 until multiTapTracked).firstOrNull { multiTapIds[it] == pid } ?: return false
      val x = multiTapDownX[slot]
      val y = multiTapDownY[slot]
      if (event.isStylus(p) || isPalm(event, p, MULTI_CONTACT_DP) || hypot(event.getX(p) - x, event.getY(p) - y) > maxDrift) return false
      for (sample in 0 until event.historySize) {
        if (hypot(event.getHistoricalX(p, sample) - x, event.getHistoricalY(p, sample) - y) > maxDrift) return false
      }
    }
    return true
  }

  private fun trackTap(event: MotionEvent, index: Int) {
    if (multiTapActive) {
      val isFinger = !event.isStylus(index) && event.getToolType(index) != MotionEvent.TOOL_TYPE_MOUSE &&
        !isPalm(event, index, MULTI_CONTACT_DP)
      if (!isFinger || event.pointerCount > 3 || multiTapTracked >= 3) {
        clearMultiTap()
      } else {
        val slot = multiTapTracked++
        multiTapIds[slot] = event.getPointerId(index)
        multiTapDownX[slot] = event.getX(index).toDouble()
        multiTapDownY[slot] = event.getY(index).toDouble()
        multiTapMaxCount = maxOf(multiTapMaxCount, event.pointerCount)
      }
    }
  }

  fun consume(event: MotionEvent, stoppedFling: Boolean = false): Boolean {
    if (sheet.transform == null) return false
    val index = event.actionIndex
    if (sheet.eyedropperActive && !sheet.readingOnly) {
      return consumeEyedropper(event, index)
    }
    penNear(event)
    val tracker = velocity ?: VelocityTracker.obtain().also { velocity = it }
    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
      tracker.clear()
      pinched = false
    }
    if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) pinched = true
    tracker.addMovement(event)
    if (stylus) rulerHolders = rulerHolders?.filter { id ->
      // A finger which left does not come back with its number, and a hand is not a finger any more.
      val at = event.findPointerIndex(id)
      at >= 0 && !isPalm(event, at) && !(at == index && event.actionMasked == MotionEvent.ACTION_POINTER_UP)
    }
    // Android also reports the pen's position in the transition events of other
    // pointers. Connect the real bends instead of cutting straight across them.
    if (stylus && event.getPointerId(index) != pointer &&
      (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_UP)
    ) {
      val pen = event.findPointerIndex(pointer)
      if (pen >= 0 && !panning && rulerMode == RulerMode.NONE) move(event, pen)
      return true
    }
    if (multiTapActive && event.actionMasked != MotionEvent.ACTION_DOWN && !stillTapping(event)) clearMultiTap()
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        clearHover()
        rulerHolders = null
        val isFinger = !event.isStylus(index) && event.getToolType(index) != MotionEvent.TOOL_TYPE_MOUSE &&
          !isPalm(event, index, MULTI_CONTACT_DP)
        val downPt = event.screen(index)
        val onRuler = sheet.effectiveRuler?.let { r ->
          val d = sheet.resources.displayMetrics.density
          r.hitTest(downPt, SheetRulerOverlay.handleInsetPx(d), SheetRulerOverlay.handleRadiusPx(d)) != null
        } == true
        if (sheet.fingerTapUndo && !sheet.readingOnly && isFinger && !onRuler) {
          multiTapActive = true
          multiTapStartTime = event.eventTime
          multiTapMaxCount = 1
          multiTapTracked = 1
          multiTapIds[0] = event.getPointerId(index)
          multiTapDownX[0] = event.getX(index).toDouble()
          multiTapDownY[0] = event.getY(index).toDouble()
        } else {
          clearMultiTap()
        }
        begin(event, index, stoppedFling)
      }
      MotionEvent.ACTION_POINTER_DOWN -> {
        lastTapTime = 0L
        // The hand holds the ruler and the pen draws along it, however many fingers hold it.
        if ((rulerMode == RulerMode.TWO_FINGER || rulerMode == RulerMode.ROTATE_HANDLE) && !event.isStylus(index)) {
          return true
        }
        val activeRuler = sheet.effectiveRuler
        if (rulerMode == RulerMode.DRAG && !event.isStylus(index) &&
          (isPalm(event, index) || event.pointerCount > 2 || isPalm(event, 0) || isPalm(event, 1))) {
          return true
        }
        if (activeRuler != null && !stylus && !palm && event.pointerCount == 2 &&
          !event.isStylus(0) && !event.isStylus(1) && !isPalm(event, 0) && !isPalm(event, 1)) {
          val p0 = event.screen(0)
          val p1 = event.screen(1)
          val d = sheet.resources.displayMetrics.density
          val inset = SheetRulerOverlay.handleInsetPx(d)
          val radius = SheetRulerOverlay.handleRadiusPx(d)
          val pad = 18.0 * d
          val touchesRuler = rulerMode != RulerMode.NONE ||
            activeRuler.hitTest(p0, inset, radius, pad) != null ||
            activeRuler.hitTest(p1, inset, radius, pad) != null
          if (touchesRuler) {
            clearMultiTap()
            stopGesture(notify = false)
            holdRuler(event, 0, 1, activeRuler)
            sheet.updateInteracting()
            sheet.invalidate()
            return true
          }
        }
        trackTap(event, index)
        if (stylus) return true
        val holding = when {
          !event.isStylus(index) -> null
          rulerMode == RulerMode.TWO_FINGER -> listOf(rulerTwoId0, rulerTwoId1)
          rulerMode != RulerMode.NONE -> listOf(pointer)
          else -> null
        }
        rulerHeldAs = rulerMode
        stopGesture(notify = false)
        if (event.isStylus(index)) begin(event, index, stoppedFling = false) else pinch(event)
        rulerHolders = holding
      }
      MotionEvent.ACTION_MOVE -> {
        if (rulerMode == RulerMode.TWO_FINGER) {
          moveRulerTwoFinger(event)
          return true
        }
        if (rulerMode == RulerMode.DRAG || rulerMode == RulerMode.ROTATE_HANDLE) {
          event.findPointerIndex(pointer).takeIf { it >= 0 }?.let { moveRulerSingle(event, it) }
          return true
        }
        if (!stylus && event.pointerCount >= 2) {
          if (!multiTapActive) pinch(event)
        } else event.findPointerIndex(pointer).takeIf { it >= 0 }?.let { move(event, it) }
      }
      MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
        if (rulerMode != RulerMode.NONE) {
          if (rulerMode == RulerMode.TWO_FINGER && event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
            val liftedId = event.getPointerId(index)
            if (liftedId == rulerTwoId0 || liftedId == rulerTwoId1) {
              val otherId = if (liftedId == rulerTwoId0) rulerTwoId1 else rulerTwoId0
              val remainingIdx = event.findPointerIndex(otherId)
              val ruler = sheet.effectiveRuler
              if (ruler != null && remainingIdx >= 0 && !isPalm(event, remainingIdx)) {
                holdRuler(event, remainingIdx, ruler, RulerMode.DRAG)
                sheet.invalidate()
                return true
              } else {
                cancelRuler()
                pointer = -1
                last = null
                stylus = false
                sheet.updateInteracting()
                sheet.invalidate()
                return true
              }
            } else {
              return true
            }
          }
          if (event.actionMasked == MotionEvent.ACTION_UP || event.getPointerId(index) == pointer) {
            // Lotto E · Doppio tocco sul badge centrale del righello: cicla rapidamente 0° -> 45° -> 90° -> 0°.
            sheet.listening.cancelTap()
            val activeRuler = sheet.effectiveRuler
            if (rulerMode == RulerMode.DRAG && activeRuler != null && rulerDragTravelled <= slop) {
              val pt = event.screen(index)
              val d = sheet.resources.displayMetrics.density
              if (hypot(pt.x - activeRuler.cx, pt.y - activeRuler.cy) <= 32.0 * d) {
                val now = event.eventTime
                if (now - lastRulerBadgeTapMs in 1L..350L) {
                  val cur = activeRuler.displayDegrees
                  val nextDeg = when {
                    cur < 23 || cur >= 135 -> 45
                    cur < 68 -> 90
                    else -> 0
                  }
                  sheet.ruler = activeRuler.rotatedTo(nextDeg.toDouble())
                  sheet.onRulerSnap(nextDeg)
                  lastRulerBadgeTapMs = 0L
                } else {
                  lastRulerBadgeTapMs = now
                }
              }
            }
            if (stylus && !sheet.readingOnly) button.onEvent(pointer, StylusButton.Action.UP, event.pressed())
            val wasStylus = stylus
            cancelRuler()
            pointer = -1
            last = null
            stylus = false
            // The tip had missed the edge and taken the ruler itself.
            if (wasStylus) takeRulerBack(event, index)
            sheet.updateInteracting()
            sheet.invalidate()
          }
          return true
        }
        if (event.actionMasked == MotionEvent.ACTION_UP) {
          val multiCount = if (multiTapActive && multiTapMaxCount in 2..3) multiTapMaxCount else 0
          clearMultiTap()
          if (multiCount == 2 || multiCount == 3) {
            lastTapTime = 0L
            stopGesture()
            if (multiCount == 2) sheet.onUndoGesture() else sheet.onRedoGesture()
            sheet.invalidate()
            return true
          }
        }
        // HIGH #6 · Finché il tocco multi-dito resta candidato, non passare in pan né invocare end() sul sollevamento intermedio.
        if (multiTapActive && event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
          focus = null
          sheet.updateInteracting()
        } else {
          val wasStylus = stylus
          if (event.getPointerId(index) == pointer) {
            if (event.flags and MotionEvent.FLAG_CANCELED != 0) {
              // Only this contact is withdrawn: who holds the ruler is still there.
              val holders = rulerHolders
              cancel()
              rulerHolders = holders
            } else end(event, index)
          }
          focus = null
          if (wasStylus && !stylus) takeRulerBack(event, index)
          if (!wasStylus && !stylus && event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
            val next = if (index == 0) 1 else 0
            if (!event.isStylus(next)) {
              panning = true
              pointer = event.getPointerId(next)
              last = event.screen(next)
            }
          }
          sheet.updateInteracting()
        }
      }
    }
    return true
  }

  private fun isPalm(
    event: MotionEvent, index: Int, limit: Float = PALM_DP,
  ): Boolean = event.isPalm(index, resourcesPx(limit))

  private fun begin(event: MotionEvent, index: Int, stoppedFling: Boolean, fromWheel: Boolean = false) {
    stopGesture(notify = false)
    leaveWord()
    val view = sheet.transform ?: run {
      sheet.updateInteracting()
      return
    }
    // A presenter's earlier marks stay while the laser keeps pointing (D42).
    if (sheet.tools.selected != EditorTool.LASER) pointerLight?.cancel()
    live = null
    pointer = event.getPointerId(index)
    sheet.removeCallbacks(choosePhoto)
    photoTouch = null
    stylus = event.isStylus(index)
    if (stylus) sheet.onPen()
    palm = isPalm(event, index)
    last = event.screen(index)
    down = last!!
    travelled = 0.0
    downTime = event.eventTime
    stoppedFlingDown = stoppedFling
    downZoom = view.zoom
    downAtLeftEdge = view.origin.x >= view.viewport.leftPx - 2.0
    downAtRightEdge = view.origin.x + view.sheetWidth * view.scale <= view.viewport.leftPx + view.viewport.widthPx + 2.0
    current = sheet.tools
    if (stylus || palm) lastTapTime = 0L
    if (palm) {
      first = sheet.screenToPage(last!!)
      latest = first
      suppressed = true
      sheet.updateInteracting()
      return
    }
    if (stylus && !sheet.readingOnly) {
      // The glass saw the shared pointer event first and already consumed
      // the button DOWN, including a press whose bit rose with the contact.
      wheelEraser = fromWheel
      val effect = if (fromWheel) StylusButton.Effect.TEMPORARY_ERASER
        else button.onEvent(pointer, StylusButton.Action.DOWN, event.pressed())
      if (effect == StylusButton.Effect.TEMPORARY_ERASER || event.getToolType(index) == MotionEvent.TOOL_TYPE_ERASER) {
        // In presentation mode even the eraser end is only a pointer.
        if (current.selected != EditorTool.LASER) current = current.copy(selected = EditorTool.ERASER)
      } else if (current.selected == EditorTool.TEXT) current = current.copy(selected = EditorTool.PEN)
      sheet.requestUnbufferedDispatch(event)
    }
    // L2 · Prima la regola del dito: senza «disegna col dito», un dito dentro la selezione scorre la nota invece di
    // spostarla; sulle maniglie le prende (mai un palmo, già fermato sopra).
    panning = sheet.readingOnly || !stylus && (current.selected == EditorTool.TEXT ||
      fingerGesture(1, false, current.drawWithFinger) == FingerGesture.PAN)
    // U05 · Righello interattivo: maniglie rotazione, aggancio bordo per tratti dritti, o trascinamento corpo.
    val activeRuler = sheet.effectiveRuler
    if (activeRuler != null) {
      val d = sheet.resources.displayMetrics.density
      val pt = last!!
      val hit = activeRuler.hitTest(pt, SheetRulerOverlay.handleInsetPx(d), SheetRulerOverlay.handleRadiusPx(d))
      if (hit == RulerHit.ROTATE_START || hit == RulerHit.ROTATE_END) {
        clearMultiTap()
        sheet.wet.handoff()
        sheet.editor.finishEditing()
        sheet.listening.cancelTap()
        rulerMode = RulerMode.ROTATE_HANDLE
        rulerRawAngle = activeRuler.normalizedDegrees
        rulerRotateStartPointerAngle = SheetRuler.angleBetween(ScreenPoint(activeRuler.cx, activeRuler.cy), pt)
        panning = false
        sheet.updateInteracting()
        sheet.invalidate()
        return
      }
      val canInkAlongRuler = !panning &&
        (current.selected == EditorTool.PEN || current.selected == EditorTool.HIGHLIGHTER || current.selected == EditorTool.TAPE)
      val edgeLock = if (canInkAlongRuler) {
        activeRuler.lockEdge(pt, SheetRulerOverlay.outerSnapMarginPx(d), SheetRulerOverlay.innerSnapTolerancePx(d))
      } else null
      if (edgeLock != null) {
        clearMultiTap()
        rulerEdgeLock = edgeLock
      } else if (hit == RulerHit.BODY && !(stylus && current.selected == EditorTool.ERASER)) {
        clearMultiTap()
        sheet.wet.handoff()
        sheet.editor.finishEditing()
        sheet.listening.cancelTap()
        rulerMode = RulerMode.DRAG
        rulerDragTravelled = 0.0
        panning = false
        sheet.updateInteracting()
        sheet.invalidate()
        return
      }
    }
    // The pen writes, also next to them.
    val choice = if (stylus && !sheet.readingOnly) null else sheet.printed.endAt(last!!)
    if (choice != null) {
      rulerEdgeLock = null
      rulerSheetOrigin = null
      first = sheet.screenToPage(last!!)
      latest = first
      tapBox = null
      panning = false
      choosing = true
      chooser = pointer
      sheet.printed.hold(choice, last!!)
      sheet.updateInteracting()
      return
    }
    val selection = sheet.selection
    held = false
    if (!sheet.readingOnly && selection.ids.isNotEmpty() && current.selected != EditorTool.ERASER &&
      current.selected != EditorTool.LASER) {
      val grip = selection.gripAt(last!!, view)
      // Still, it is a touch like any other: twice it zooms, and it opens the tape over the photo.
      held = grip == Grip.MOVE && panning && selection.byFinger
      if (grip != null && (grip != Grip.MOVE || !panning)) {
        // M3 · Aspetta la soglia del sistema prima di iniziare il gesto sulla selezione: un tocco fermo non cambia niente.
        rulerEdgeLock = null
        rulerSheetOrigin = null
        first = sheet.screenToPage(last!!)
        latest = first
        pendingGrip = grip
        tapBox = null
        panning = false
        sheet.updateInteracting()
        return
      }
    }
    val projectedDown = rulerEdgeLock?.project(last!!) ?: last!!
    // N2b · Nello scorrimento continuo, iniziare a scrivere, cancellare o usare il lazo su un'altra pagina visibile
    // la attiva subito sul posto, senza spostare la vista.
    if (sheet.strip.continuous && !panning) {
      val hitSlot = sheet.slotAtScreen(projectedDown) ?: sheet.slotAtScreen(last!!) ?: if (current.selected == EditorTool.ERASER || current.selected == EditorTool.LASSO) {
        sheet.nearestSlotAtScreen(projectedDown)
      } else null
      if (hitSlot != null && hitSlot.index != sheet.activeIndex) {
        val hitPage = sheet.pages[hitSlot.index]
        val needsText = hitPage.text.value.isNotEmpty() || hitPage.text.paragraphs.isNotEmpty()
        fromContact { sheet.activatePage(hitSlot.index, notifySession = true, layoutTextNow = needsText) }
      }
    }
    first = sheet.screenToPage(projectedDown)
    rulerEdgeLock?.let { lock ->
      val o = sheet.screenToPage(ScreenPoint(lock.originX, lock.originY))
      val p1 = sheet.screenToPage(ScreenPoint(lock.originX + lock.dirX * 100.0, lock.originY + lock.dirY * 100.0))
      rulerSheetOrigin = o
      rulerSheetDirX = p1.x - o.x
      rulerSheetDirY = p1.y - o.y
    }
    latest = first
    tapBox = null
    tapBoxPage = -1
    tapLink = null
    tapTable = null
    if (!stoppedFling) {
      val hitSlot = if (sheet.strip.continuous && (panning || sheet.readingOnly)) sheet.slotAtScreen(last!!) else sheet.activeSlot()
      if (hitSlot != null) {
        if (!sheet.readingOnly && current.selected in TAP_TOOLS) {
          if (hitSlot.index == sheet.activeIndex) {
            tapBox = sheet.editor.checkboxAt(first)
            tapBoxPage = sheet.activeIndex
          } else {
            val hitPage = sheet.pages[hitSlot.index]
            if (hitPage.text.paragraphs.any { it.style.list == ParagraphList.CHECKLIST }) {
              val at = sheet.screenToPage(last!!, hitSlot)
              tapBox = sheet.checkboxAtOnPage(hitSlot.index, at)
              if (tapBox != null) tapBoxPage = hitSlot.index
            }
          }
        }
        if (tapBox == null && (sheet.readingOnly || current.selected in TAP_TOOLS)) {
          // L4 · Non apre TableEditSheet su tocchi rapidi con stilo (punti penna/gomma sopra una tabella): solo dito/panning o lazo.
          val allowTableTap = !sheet.readingOnly && (!stylus || panning || current.selected == EditorTool.LASSO)
          if (hitSlot.index == sheet.activeIndex) {
            tapLink = sheet.editor.linkAt(first)
            if (tapLink == null && allowTableTap) {
              sheet.editor.tableAt(first)?.let { tapTable = sheet.page.id to it.id }
            }
          } else {
            val hitPage = sheet.pages[hitSlot.index]
            val at = sheet.screenToPage(last!!, hitSlot)
            tapLink = sheet.linkAtOnPage(hitSlot.index, at)
            if (tapLink == null && allowTableTap && hitPage.text.tables.isNotEmpty()) {
              sheet.tableAtOnPage(hitSlot.index, at)?.let { tapTable = hitPage.id to it.id }
            }
          }
        }
      }
    }
    val isDrawingTool = !panning && current.selected != EditorTool.ERASER &&
      current.selected != EditorTool.LASSO && current.selected != EditorTool.LASER &&
      current.selected != EditorTool.TEXT
    val tappingExistingTape = current.selected == EditorTool.TAPE && sheet.study.hitsTapeAt(first, stylus)
    if (isDrawingTool && !tappingExistingTape && sheet.needsMissingPdfDrawWarning()) {
      rulerEdgeLock = null
      rulerSheetOrigin = null
      suppressed = true
      sheet.updateInteracting()
      sheet.onMissingPdfDrawAttempt?.invoke(sheet.page.id)
      return
    }
    if ((panning && current.selected != EditorTool.TEXT) || current.selected == EditorTool.TAPE) {
      val hitSlot = if (sheet.strip.continuous && panning) sheet.slotAtScreen(last!!) else sheet.activeSlot()
      if (hitSlot != null && hitSlot.index != sheet.activeIndex) {
        sheet.study.startOnPage(last!!, hitSlot.index, sheet.screenToPage(last!!, hitSlot), stylus)
      } else {
        sheet.study.start(last!!, first, stylus)
      }
    }
    if (!sheet.readingOnly && current.selected != EditorTool.LASER && !sheet.study.pending &&
      (panning || current.selected == EditorTool.PEN)) {
      val hitSlot = sheet.slotAtScreen(last!!)
      val hitPage = hitSlot?.let { sheet.pages[it.index] }
      val hitPoint = hitSlot?.let { sheet.screenToPage(last!!, it) }
      if (hitPage != null && hitPoint != null && hitPage.images.any { !it.locked && it.contains(hitPoint) }) {
        sheet.postDelayed(inspect, ViewConfiguration.getLongPressTimeout().toLong())
      }
    }
    // Also where the finger draws, as on a phone: still on a word, it is not drawing.
    if (!stoppedFling && !sheet.study.pending && sheet.readPrinted != null && (stylus || downTime - penSeen > PEN_AWAY_MS) && (sheet.readingOnly ||
      if (panning) current.selected != EditorTool.TEXT && current.selected != EditorTool.LASER
      else !stylus && rulerEdgeLock == null && (current.selected == EditorTool.PEN || current.selected == EditorTool.HIGHLIGHTER))) {
      val hitSlot = sheet.slotAtScreen(last!!)
      val hitPage = hitSlot?.let { sheet.pages[it.index] }
      val pdf = hitPage?.pdf
      if (pdf != null && pdf.asset.sha256 !in sheet.missingMedia &&
        sheet.screenToPage(last!!, hitSlot).let { at -> hitPage.images.none { it.contains(at) } }) {
        wordPress = Any()
        // Lifting makes a dot here, and does not wait: the words of the page are asked for at once, and are read once.
        if (!panning) sheet.printed.prepare(hitPage)
        sheet.postDelayed(chooseWord, ViewConfiguration.getLongPressTimeout().toLong())
      }
    }
    // D40: solo un tratto di penna libero (non agganciato al righello) resta con lo strato bagnato; ogni altro gesto prima gli fa passare la mano.
    if (panning || rulerEdgeLock != null || current.selected != EditorTool.PEN || current.activePen.brush == Brush.HIGHLIGHTER ||
      current.activePen.brush == Brush.TAPE) sheet.wet.handoff()
    if (panning) {
      sheet.updateInteracting()
      return
    }
    if (current.selected != EditorTool.PEN) sheet.writing.cancel()
    if (current.selected != EditorTool.LASER) sheet.editor.finishEditing()
    // D43: al 75% il margine grigio è largo. Gomma e lazo possono partire da lì: la gomma resta dove passa davvero (sul
    // grigio non trova niente, e non pulisce il bordo per proiezione), il lazo si ferma sul bordo come la penna.
    if (first.x !in 0.0..sheet.page.width.toDouble() || first.y !in 0.0..sheet.page.height.toDouble()) {
      if (current.selected != EditorTool.ERASER && current.selected != EditorTool.LASSO) {
        rulerEdgeLock = null
        rulerSheetOrigin = null
        suppressed = true
        sheet.updateInteracting()
        return
      }
    }
    if (current.selected == EditorTool.LASSO) first = first.onSheet()
    clearSelection()
    if (current.selected == EditorTool.LASSO && InkClipboard.entry != null &&
      sheet.page.images.none { it.contains(first) }) {
      sheet.postDelayed(pasteHere, ViewConfiguration.getLongPressTimeout().toLong())
    }
    var writingChanged = false
    if (current.selected == EditorTool.ERASER || current.selected == EditorTool.LASSO) {
      trace.add(first)
      traced = first
      if (current.selected == EditorTool.ERASER) {
        erasing = PageEraser(sheet.strip, sheet.activeIndex, view, current.eraserRadius,
          current.eraseHighlighterOnly, current.wholeStroke, current.eraseTapeOnly)
        eraserReachedWheel = wheelEraser && sheet.underWheel(first, first, current.eraserRadius)
        if (!eraserReachedWheel) fresh.add(first)
        erase()
      }
    } else if (current.selected == EditorTool.LASER) {
      val light = pointerLight ?: LaserPointer(sheet).also { pointerLight = it }
      light.begin(current)
      sample(event, index)
    } else {
      gestureId = newId()
      drawing = InkPoints.Builder()
      inkTime = downTime
      outside = null
      lastSampleTime = 0
      anchor = sheet.recordingTime()
      if (current.selected == EditorTool.PEN) writingChanged = sheet.writing.begin(first, current.pen.width)
      if (sample(event, index)) writingChanged = true
      val brush = current.activePen.brush
      wet = rulerEdgeLock == null && current.selected == EditorTool.PEN && brush != Brush.HIGHLIGHTER && brush != Brush.TAPE &&
        sheet.wet.begin(event, pointer, sheet.dark && sheet.page.paperFollowsTheme)
      if (wet) live()?.let { sheet.wet.update(it, null) }
    }
    sheet.updateInteracting()
    if (!wet || writingChanged) sheet.invalidate()
  }

  private fun pinch(event: MotionEvent) {
    sheet.scroll.stop()
    val first = event.screen(0)
    val second = event.screen(1)
    val center = ScreenPoint((first.x + second.x) / 2, (first.y + second.y) / 2)
    val span = hypot(first.x - second.x, first.y - second.y)
    val prior = focus
    // Other fingers, or the first moment of these ones.
    if (prior == null) widened = 1.0
    if (prior != null && span > 0.1 && distance > 0.1) {
      sheet.transform?.let { view ->
        // Keep the writer's page active while the second contact is provisional.
        if (sheet.tools.keepZoom) {
          widened *= span / distance
          if (widened !in 1 / ZOOM_ASKED..ZOOM_ASKED) sheet.onZoomKept()
        }
        movePaper(view) { sheet.display(view.zoomBy(if (sheet.tools.keepZoom) 1.0 else span / distance, prior, center), fromScroll = pair == null) }
      }
    }
    focus = center
    distance = span
    sheet.updateInteracting()
  }

  private fun move(event: MotionEvent, index: Int) {
    if (suppressed) return
    val view = sheet.transform ?: return
    val target = event.screen(index)
    if (isPalm(event, index)) {
      // The first small contact may not have been classified as a palm yet.
      rejectPalm()
      return
    }
    sheet.study.update(event, index)
    val previous = last ?: return
    if (stylus && !sheet.readingOnly) button.onEvent(pointer, StylusButton.Action.MOVE, event.pressed())
    last = target
    travelled = max(travelled, hypot(target.x - down.x, target.y - down.y))
    if (choosing) {
      if (travelled > slop) sheet.printed.drag(target)
      return
    }
    if (travelled > slop) leaveWord()
    if (held && !suppressed && event.pointerCount == 1) {
      if (travelled <= gripSlop()) return
      sheet.removeCallbacks(inspect)
      pendingGrip = Grip.MOVE
      panning = false
    }
    held = false
    val waiting = pendingGrip
    if (waiting != null) {
      if (travelled <= gripSlop()) return
      pendingGrip = null
      manipulating = true
      sheet.wet.handoff()
      sheet.writing.cancel()
      sheet.editor.finishEditing()
      sheet.selection.begin(waiting, first)
      sheet.updateInteracting()
    }
    if (manipulating) {
      latest = sheet.screenToPage(target)
      sheet.selection.drag(latest)
      sheet.invalidate()
      return
    }
    if (panning) {
      if (target != previous && !sheet.study.pending) {
        sheet.removeCallbacks(inspect)
        sheet.removeCallbacks(pasteHere)
        val dx = target.x - previous.x
        val dy = target.y - previous.y
        val moved = fingers.pan(view, dx, dy, !sheet.readingOnly && current.selected != EditorTool.LASER, slop)
        movePaper(view) {
          // The viewport can be clamped but the last pen tap may have selected a neighbouring page.
          if (!sheet.scroll.moveTo(view, moved)) sheet.syncActivePageFromScroll(view)
        }
      }
      return
    }
    latest = sheet.screenToPage(target)
    if (current.selected == EditorTool.LASSO) latest = latest.onSheet()
    if (hypot(first.x - latest.x, first.y - latest.y) * sheet.pageScale() > slop) {
      sheet.removeCallbacks(inspect)
      sheet.removeCallbacks(pasteHere)
    }
    val fellBack = wet && !sheet.wet.drawing
    if (fellBack) {
      wet = false
      sheet.updateInteracting()
    }
    var writingChanged = false
    if (drawing != null || pointerLight?.drawing == true) {
      val oldCount = drawing?.size ?: 0
      val oldStroke = gestureId
      writingChanged = sample(event, index)
      // A repeated MOVE at the same position does not change the ordinary pen preview.
      // Keep predictions, guide changes, handoffs and aligned shapes on their own path.
      if (!wet && !fellBack && !writingChanged && oldCount > 0 && drawing?.size == oldCount && gestureId == oldStroke &&
        current.selected == EditorTool.PEN && rulerEdgeLock == null && !palm && !shapeDropped) return
      if (writingChanged) sheet.updateInteracting()
      // Out of the paper there is nothing to draw, and nothing to foresee.
      val again = gestureId != oldStroke
      if (wet && (outside == null || shapeDropped || again || drawing?.size != oldCount)) live()?.let {
        // The layer has already heard of this event, when the stroke began with it.
        if (shapeDropped) sheet.wet.replace(it) else sheet.wet.update(it, event.takeIf { outside == null && !again })
      }
      shapeDropped = false
    } else {
      sampleTrace(event, index)
      erase()
    }
    if (!wet || writingChanged) sheet.invalidate()
  }

  private fun sampleTrace(event: MotionEvent, index: Int) {
    val lasso = current.selected == EditorTool.LASSO
    for (history in 0..event.historySize) {
      val sampled = if (history == event.historySize) latest else sheet.screenToPage(ScreenPoint(
        event.getHistoricalX(index, history).toDouble(), event.getHistoricalY(index, history).toDouble()))
      val point = if (lasso) sampled.onSheet() else sampled
      if (point == traced) continue
      if (wheelEraser && !lasso &&
        (eraserReachedWheel || sheet.underWheel(traced ?: first, point, current.eraserRadius))) {
        eraserReachedWheel = true
        return
      }
      traced = point
      // La gomma lavora mentre passa e non ha bisogno del percorso intero (nemmeno per una pagina cambiata).
      if (erasing != null) {
        fresh.add(point)
        continue
      }
      if (trace.size == MAX_GESTURE_POINTS) {
        suppressed = true
        trace.clear()
        return
      }
      trace.add(point)
    }
  }

  private fun SheetPoint.onSheet() =
    SheetPoint(x.coerceIn(0.0, sheet.page.width.toDouble()), y.coerceIn(0.0, sheet.page.height.toDouble()))

  /**
   * D41 · Fa passare la gomma sui punti nuovi, solo sui tratti vicini dell'indice spaziale. Se nel frattempo la pagina
   * è cambiata (una sincronizzazione), riparte da quella con i pezzi dei tratti rimasti uguali, senza ripassare il
   * percorso: quello che è sparito resta sparito.
   */
  private fun erase() {
    val pass = erasing ?: return
    if (pass.extend(sheet.pages, fresh, sheet::strokesNear)) sheet.invalidate()
    fresh.clear()
  }

  fun erasing(page: NotePage): EraseGesture? = erasing?.preview(page)

  fun rebaseErasing() { erasing?.rebase(sheet.pages) }

  val isErasing: Boolean get() = erasing != null

  /** Other pages, or the same ones somewhere else: the pass is over and nothing of it remains. */
  fun checkErasing(pages: List<NotePage>, paginated: Boolean, continuousScroll: Boolean, activeIndex: Int) {
    if (erasing?.holds(pages, paginated, continuousScroll, activeIndex) == false) cancel()
  }

  private fun sample(event: MotionEvent, index: Int, pending: MarkPair? = null): Boolean {
    if (sheet.transform == null) return false
    var points = drawing
    val light = pointerLight?.takeIf { it.drawing }
    // Tapes are straight, and a finger may still turn out to be a hand, or to have come to zoom: they stop at the edge as they always did.
    val free = current.selected == EditorTool.PEN || current.selected == EditorTool.HIGHLIGHTER && !current.markerStraight
    val edges = stylus && pending == null && light == null && rulerEdgeLock == null && free
    if (!edges) outside = null
    val recognize = pending == null && points != null && rulerEdgeLock == null && current.shapes && free
    val tolerance = if (recognize) resourcesPx(1.5f) else 0f
    var restart = false
    var writingChanged = false
    for (history in 0..event.historySize) {
      if (points?.size == InkPoints.MAX_POINTS) break
      val present = history == event.historySize
      fun axis(key: Int) = if (present) event.getAxisValue(key, index) else event.getHistoricalAxisValue(key, index, history)
      val screenSample = ScreenPoint(axis(MotionEvent.AXIS_X).toDouble(), axis(MotionEvent.AXIS_Y).toDouble())
      if (!stylus && !present && travelled <= slop * 1.25) {
        travelled = max(travelled, hypot(screenSample.x - down.x, screenSample.y - down.y))
      }
      val lock = rulerEdgeLock
      val lockedOrigin = rulerSheetOrigin
      val posX: Float
      val posY: Float
      val time = if (present) event.eventTime else event.getHistoricalEventTime(history)
      var entry: SheetPoint? = null
      if (lock != null && lockedOrigin != null) {
        val rawPage = sheet.screenToPage(lock.project(screenSample))
        val clipped = RulerEdgeLock.clipToSheetBounds(
          lockedOrigin, rulerSheetDirX, rulerSheetDirY, rawPage,
          sheet.page.width.toDouble(), sheet.page.height.toDouble(),
        ) ?: continue
        posX = clipped.x.toFloat()
        posY = clipped.y.toFloat()
      } else {
        var point = pending?.position(screenSample) ?: sheet.screenToPage(screenSample)
        val paper = pending?.page ?: sheet.page
        if (edges && points != null && points.size > 0) {
          val away = paper.distanceTo(point)
          val before = outside
          if (away > 0.0) {
            strayed = if (before == null) away else max(strayed, away)
            outside = point
            if (before != null) continue
            // A shape is drawn on the paper.
            sheet.removeCallbacks(align)
            pause.clear()
            if (shape != null) {
              shape = null
              shapeDropped = true
            }
            point = paper.edgeBetween(SheetPoint(sampleX.toDouble(), sampleY.toDouble()), point)
          } else if (before != null) {
            entry = paper.edgeBetween(point, before)
            outside = null
            // As far as the tip is wide, or while it is still only a touch, the pen has just gone along the edge.
            if (strayed > current.activePen.width && travelled > slop) {
              if (beginAgain(event, entry, time)) writingChanged = true
              points = drawing
            }
          }
        }
        posX = point.x.coerceIn(0.0, paper.width.toDouble()).toFloat()
        posY = point.y.coerceIn(0.0, paper.height.toDouble()).toFloat()
      }
      if (light != null) {
        light.point(posX, posY, time)
        continue
      }
      if (points == null) return writingChanged
      val still = points.size > 0 && posX == sampleX && posY == sampleY
      if (recognize && outside == null && pause.moved(screenSample, tolerance, points.size)) {
        restart = true
        if (shape != null) {
          shapeDropped = true
          shape = null
        }
      }
      if (still && !stylus) continue
      lastSampleTime = maxOf(lastSampleTime, (time - inkTime).coerceIn(0L, 16_777_215L).toInt())
      val pressure = if (stylus) axis(MotionEvent.AXIS_PRESSURE).takeIf { it.isFinite() }?.coerceIn(0f, 1f) else null
      val tilt = if (stylus) axis(MotionEvent.AXIS_TILT).takeIf { it.isFinite() }?.coerceIn(0f, 1.571f) else null
      val orientation = if (stylus) axis(MotionEvent.AXIS_ORIENTATION).takeIf { it.isFinite() }?.coerceIn(-6.284f, 6.284f) else null
      if (still) {
        // The same physical sample may be delivered alone or as history in a
        // later MOVE. Retain the sensor changes either way, even during a pause.
        val seen = points.snapshot()
        val last = seen.size - 1
        if (seen.pressure(last) == pressure && seen.tilt(last) == tilt && seen.orientation(last) == orientation) continue
      }
      entry?.takeIf { (it.x.toFloat() != posX || it.y.toFloat() != posY) && points.size < InkPoints.MAX_POINTS - 1 }
        ?.let { points.add(it.x.toFloat(), it.y.toFloat(), lastSampleTime, pressure, tilt, orientation) }
      points.add(posX, posY, lastSampleTime, pressure, tilt, orientation)
      if (pending == null && !still && sheet.writing.sample(posX, posY)) writingChanged = true
      sampleX = posX
      sampleY = posY
      live = null
    }
    if (restart) {
      sheet.removeCallbacks(align)
      sheet.postDelayed(align, 500L)
    }
    return writingChanged
  }

  /**
   * The stroke ended where it left the paper: it enters the note as when the pen is lifted, and another one begins at [at], where the pen
   * comes back. A line along the edge is not something which was drawn. True when the guide of the writing has changed.
   */
  private fun beginAgain(event: MotionEvent, at: SheetPoint, time: Long): Boolean {
    val moment = sheet.recordingTime()
    val before = sheet.page
    if (!finishInk(before, false, moment)) sheet.invalidate()
    gestureId = newId()
    anchor = moment
    live = null
    shape = null
    shapeDropped = false
    pause.clear()
    inkTime = time
    lastSampleTime = 0
    drawing = InkPoints.Builder()
    // The note has not taken the first one, and would not take this one either.
    suppressed = sheet.page === before
    val pen = current.selected == EditorTool.PEN && !suppressed
    val line = pen && sheet.writing.begin(at, current.pen.width)
    val brush = current.activePen.brush
    wet = pen && brush != Brush.HIGHLIGHTER && brush != Brush.TAPE && sheet.wet.begin(event, pointer, sheet.dark && sheet.page.paperFollowsTheme)
    sheet.updateInteracting()
    return line
  }

  private fun NotePage.distanceTo(at: SheetPoint): Double =
    maxOf(0.0, maxOf(-at.x, at.x - width), maxOf(-at.y, at.y - height))

  /** Where the way from [from], which is on the paper, to [to] crosses its edge. */
  private fun NotePage.edgeBetween(from: SheetPoint, to: SheetPoint): SheetPoint {
    fun part(a: Double, b: Double, most: Double) = when {
      b < 0.0 -> a / (a - b)
      b > most -> (most - a) / (b - a)
      else -> 1.0
    }
    val reach = minOf(part(from.x, to.x, width.toDouble()), part(from.y, to.y, height.toDouble())).coerceIn(0.0, 1.0)
    return SheetPoint((from.x + (to.x - from.x) * reach).coerceIn(0.0, width.toDouble()), (from.y + (to.y - from.y) * reach).coerceIn(0.0, height.toDouble()))
  }

  private var sampleX = 0f
  private var sampleY = 0f

  /** A finger or a pen is on the glass, whatever it will turn out to be: also the dot which is only known when it lifts. */
  val contact: Boolean get() = pointer != -1
  val marking: Boolean get() = !suppressed && (erasing != null || manipulating || live() != null && (stylus || travelled > slop))

  fun live(): PenStroke? {
    if (pair?.zooming == true) return null
    // Do not flash a phantom new tape while a tap on an existing tape is still pending disambiguation.
    if (current.selected == EditorTool.TAPE && sheet.study.pending) return null
    shape?.let { return it }
    live?.let { return it }
    val points = drawing ?: return null
    if (points.size == 0) return null
    val pen = current.activePen
    return PenStroke(
      id = gestureId,
      brush = pen.brush,
      color = pen.color,
      width = pen.width,
      points = points.snapshot(),
      audio = anchor,
    ).let {
      if (current.selected == EditorTool.TAPE) {
        if (rulerEdgeLock != null) {
          // M5 / L4 · Lungo il righello virtuale mantiene esattamente l'angolo del bordo ma collassa i campioni
          // collineari ai 2 estremi così al rilascio non scatta Path.Op.UNION O(K²) su centinaia di segmenti.
          val pts = it.points
          val compact = if (pts.size > 2) {
            InkPoints.Builder(2).apply {
              add(pts.x(0), pts.y(0), pts.timeMs(0), pts.pressure(0), pts.tilt(0), pts.orientation(0))
              val last = pts.size - 1
              add(pts.x(last), pts.y(last), pts.timeMs(last), pts.pressure(last), pts.tilt(last), pts.orientation(last))
            }.buildOwned()
          } else pts
          val pattern = current.tapePattern
          it.copy(points = compact, tape = if (pattern != TapePattern.PLAIN) TapeStyle(pattern) else null)
        } else {
          sheet.placer.place(it, current)
        }
      } else if (current.selected == EditorTool.HIGHLIGHTER && current.markerStraight && rulerEdgeLock == null) {
        it.copy(points = TapePlacement.straighten(it.points))
      } else it
    }.also { live = it }
  }

  private fun end(event: MotionEvent, index: Int) {
    val previous = sheet.page
    if (stylus && !sheet.readingOnly) button.onEvent(pointer, StylusButton.Action.UP, event.pressed())
    if (isPalm(event, index)) {
      rejectPalm()
      return
    }
    travelled = max(travelled, hypot(event.getX(index) - down.x, event.getY(index) - down.y))
    if (choosing) {
      if (travelled > slop) sheet.printed.drag(event.screen(index))
      choosing = false
      sheet.printed.release()
      lastTapTime = 0L
      stopGesture()
      sheet.invalidate()
      return
    }
    // The words of a big page can arrive after the finger has lifted.
    val reading = wordPress?.takeIf { panning && !suppressed && !palm && !pinched && travelled <= slop && event.eventTime - downTime > TAP_MS }
    if (fingerInterrupted && !beyondDrift()) {
      // The one remaining fingertip never went on to write. A little drift
      // before a rejected second contact is not a request to add a dot.
      stopGesture()
      sheet.invalidate()
      return
    }
    if (!suppressed && sheet.study.finish(event, index)) {
      lastTapTime = 0L
      stopGesture()
      return
    }
    // N1 · Un tocco fermo e breve su una casella la spunta, con la penna, l'evidenziatore, la gomma o il lazo: il punto,
    // la cancellatura o il lazo del tocco non restano. Un tratto che parte da lì si è mosso oltre la soglia e disegna.
    val tapped = tapBox?.takeIf { !palm && !suppressed && travelled <= slop && event.eventTime - downTime <= TAP_MS }
    val tappedPage = tapBoxPage
    if (tapped != null) {
      lastTapTime = 0L
      sheet.listening.cancelTap()
      sheet.writing.cancel()
      stopGesture()
      if (tappedPage >= 0 && tappedPage != sheet.activeIndex) {
        sheet.activatePage(tappedPage, notifySession = true, layoutTextNow = true)
      }
      sheet.editor.toggleCheckbox(tapped)
      sheet.invalidate()
      return
    }
    val tappedUrl = tapLink?.takeIf { !palm && !suppressed && travelled <= slop && event.eventTime - downTime <= TAP_MS }
    if (tappedUrl != null) {
      lastTapTime = 0L
      sheet.listening.cancelTap()
      sheet.writing.cancel()
      stopGesture()
      sheet.onOpenLink(tappedUrl)
      sheet.invalidate()
      return
    }
    val tappedTbl = tapTable?.takeIf { !palm && !suppressed && travelled <= slop && event.eventTime - downTime <= TAP_MS }
    if (tappedTbl != null) {
      lastTapTime = 0L
      sheet.listening.cancelTap()
      sheet.writing.cancel()
      stopGesture()
      sheet.onEditTable(tappedTbl.first, tappedTbl.second)
      sheet.invalidate()
      return
    }
    if (sheet.printed.active && panning && !suppressed && !palm && !pinched && !stoppedFlingDown && travelled <= slop &&
      event.eventTime - downTime <= TAP_MS) {
      lastTapTime = 0L
      sheet.listening.cancelTap()
      sheet.printed.clear()
      stopGesture()
      return
    }
    // The first and only sign of a short pull can be the end of it.
    if (held && !suppressed && !palm && !pinched && travelled > gripSlop()) {
      pendingGrip = Grip.MOVE
      panning = false
    }
    held = false
    val waiting = pendingGrip
    if (waiting != null) {
      lastTapTime = 0L
      pendingGrip = null
      sheet.listening.cancelTap()
      if (!palm && !suppressed && travelled > gripSlop()) {
        manipulating = true
        sheet.wet.handoff()
        sheet.writing.cancel()
        sheet.editor.finishEditing()
        sheet.selection.begin(waiting, first)
      } else {
        stopGesture()
        return
      }
    }
    // With the pen near, a finger which touches the handout is the hand which writes. A voice under it comes first, and so does letting go
    // of what was chosen.
    val follows = !suppressed && !manipulating && panning && !pinched && !palm && !stoppedFlingDown && travelled <= slop && event.eventTime - downTime <= TAP_MS &&
      (sheet.readingOnly || current.selected != EditorTool.TEXT && current.selected != EditorTool.LASER && downTime - penSeen > PEN_AWAY_MS) &&
      sheet.selection.ids.isEmpty() && !sheet.listening.hitsAnchorAt(down)
    if (manipulating) {
      lastTapTime = 0L
      if (sheet.transform != null) sheet.selection.drag(sheet.screenToPage(event.screen(index)), notify = false)
      sheet.selection.finish()
    } else if (!suppressed && panning && !pinched && travelled > slop) {
      if (event.getToolType(index) == MotionEvent.TOOL_TYPE_FINGER && !sheet.readingOnly && current.selected != EditorTool.TEXT) sheet.onFingerScrolls()
      fingers.commitPull()
      lastTapTime = 0L
      val vx: Float
      val vy: Float
      val tracker = velocity
      if (tracker != null) {
        tracker.computeCurrentVelocity(1000)
        vx = tracker.getXVelocity(pointer)
        vy = tracker.getYVelocity(pointer)
      } else {
        vx = 0f
        vy = 0f
      }
      val dx = event.getX(index) - down.x
      val dy = event.getY(index) - down.y
      if (!tryHorizontalFlip(dx, dy, vx, vy) && tracker != null) {
        sheet.scroll.fling(vx, vy)
      }
    } else if (!suppressed && panning && !pinched && !palm && !stylus && !stoppedFlingDown &&
      event.getToolType(index) == MotionEvent.TOOL_TYPE_FINGER &&
      travelled <= slop && event.eventTime - downTime <= TAP_MS && !sheet.listening.hitsAnchorAt(down)) {
      // N6b · Doppio tocco col dito alterna fra zoom 100% (adattato alla larghezza) e 175% centrato sul tocco.
      val dt = downTime - lastTapTime
      if (!sheet.tools.keepZoom && lastTapTime > 0L && dt in 0L..doubleTapTimeout &&
        hypot(down.x - lastTapPoint.x, down.y - lastTapPoint.y) <= doubleTapSlop) {
        lastTapTime = 0L
        sheet.transform?.let { view ->
          val targetZoom = if (abs(view.zoom - 1.0) > 0.08) 1.0 else DOUBLE_TAP_ZOOM
          fromContact { sheet.display(view.zoomBy(targetZoom / view.zoom, down), fromScroll = true) }
        }
      } else {
        lastTapTime = event.eventTime
        lastTapPoint = down
        // Two touches are to enlarge, also over the bar which some handouts have on every page.
        if (follows) sheet.links.follow(down, wait = if (sheet.tools.keepZoom) 0L else doubleTapTimeout)
        // The eraser and the pointer do not hold anything, and in the text a touch is for the cursor.
        if (!sheet.readingOnly && current.selected != EditorTool.LASER && current.selected != EditorTool.TEXT &&
          current.selected != EditorTool.ERASER) sheet.transform?.let { view ->
          val slot = sheet.slotAtScreen(down)
          val page = slot?.let { sheet.pages[it.index] }
          val image = slot?.let { sheet.screenToPage(down, it) }?.let { at -> page!!.images.lastOrNull { !it.locked && it.contains(at) } }
          photoTouch = PhotoTouch(page?.id, image?.id, current.selected, sheet.page.id, view.zoom, view.origin)
          sheet.postDelayed(choosePhoto, doubleTapTimeout)
        }
      }
    } else {
      lastTapTime = 0L
      // The pen while one only reads, and the mouse.
      if (follows) sheet.links.follow(down)
    }
    var skipSheetInvalidate = false
    if (!suppressed && !panning && !manipulating) {
      latest = sheet.screenToPage(event.screen(index))
      if (current.selected == EditorTool.LASSO) latest = latest.onSheet()
      if (drawing == null && current.selected != EditorTool.LASER) sampleTrace(event, index)
      when {
        suppressed -> Unit
        current.selected == EditorTool.LASER -> {
          sample(event, index)
          pointerLight?.finish()
        }
        current.selected == EditorTool.ERASER -> {
          // Un solo passo di storia per tutto il gesto (D41): la pagina finale di quello che si è visto sparire.
          erase()
          settle(previous, null)
        }
        current.selected == EditorTool.LASSO -> {
          val polygon = if (current.rectangle) corners() else trace
          val ids = sheet.lasso(polygon, current)
          if (ids.isNotEmpty()) sheet.selection.select(ids)
        }
        else -> {
          // The up event may carry the first turn that gives the writing guide its baseline.
          val guideOnUp = sample(event, index)
          // Coming back with the last sample the first part of it has already entered: from there on it is another page.
          skipSheetInvalidate = !suppressed && finishInk(sheet.page, guideOnUp, sheet.recordingTime())
        }
      }
    }
    stopGesture()
    wordPress = reading
    if (!skipSheetInvalidate) sheet.invalidate()
  }

  /** What this contact has done until now enters the note, as a single step. */
  private fun settle(previous: NotePage, finish: AudioAnchor?) {
    val pass = erasing
    when {
      manipulating -> sheet.selection.finish()
      pass != null -> {
        sheet.erase(pass)
        if (sheet.page.strokes !== previous.strokes) sheet.writing.reset()
      }
      else -> finishInk(previous, false, finish)
    }
  }

  private fun finishInk(previous: NotePage, guideOnUp: Boolean, finish: AudioAnchor?): Boolean {
    var skipSheetInvalidate = false
    val realignedOnUp = shapeDropped
    // Un tratto di penna disegnato dal foglio: dopo un po', uno strato spento dal ripiego si riprova.
    if (!wet && current.selected == EditorTool.PEN) sheet.wet.sheetStroke()
    // A real pause may still contain pressure or position changes after
    // the preview. Offer the entire original at lift, including its tail.
    val rawOriginal = shape?.copy(points = checkNotNull(drawing).snapshot())
    live()?.let { stroke ->
      val start = anchor
      val audio = if (start != null && finish?.partId == start.partId) {
        start.copy(endMs = max(start.startMs, finish.endMs))
      } else start?.let(sheet.recordedSince)
      val committed = stroke.copy(audio = audio, points = stroke.points.compacted())
      // The lowest point and not the last one: a «u» ends higher than where it went.
      val next = sheet.extendAt((0 until committed.points.size).maxOf { committed.points.y(it) }.toDouble())
      val wetActive = wet && sheet.wet.drawing
      // Layout changes invalidate immediately. Otherwise use this gesture's single final redraw below.
      sheet.change(next.copy(strokes = StrokeAppend(next.strokes, committed)), invalidateNow = false)
      val writingChanged = if (shape != null || sheet.page === previous) sheet.writing.cancel() else sheet.writing.finish()
      if (wetActive) {
        // Lo strato tiene il tratto finché non passa al foglio; se il documento l'ha rifiutato o se finish() ha
        // consegnato subito al foglio (MAX_HELD / WetGuard), il foglio deve invalidarsi subito.
        val heldOnWet = if (sheet.page !== previous) sheet.wet.finish(committed, realignedOnUp) else {
          sheet.wet.drop()
          false
        }
        skipSheetInvalidate = heldOnWet && !guideOnUp && !writingChanged
      }
      // A resized sheet already requested layout and a redraw inside change().
      if (sheet.page.height != previous.height || sheet.page.width != previous.width) skipSheetInvalidate = true
      wet = false
      if (rawOriginal != null && sheet.page !== previous && sheet.page.strokes.any { it.id == committed.id }) {
        val original = rawOriginal.copy(audio = audio, points = rawOriginal.points.compacted())
        sheet.onShapeStraightened(sheet.page.id, original, committed)
      }
    }
    return skipSheetInvalidate
  }

  private fun tryHorizontalFlip(dx: Double, dy: Double, vx: Float, vy: Float): Boolean {
    if (!sheet.horizontalPaging || !sheet.paginated || sheet.pages.size <= 1 || stylus || palm) return false
    if (sheet.transform == null) return false
    if (abs(dx) <= abs(dy) * 1.5) return false
    val distOk = abs(dx) >= maxOf(slop * 3.0, sheet.width * 0.16)
    val velOk = vx * dx > 0 && abs(vx) >= minFlingVelocity * 1.5f && abs(dx) >= slop * 1.5 && abs(vx) > abs(vy) * 1.5f
    if (!distOk && !velOk) return false
    // HIGH #4 · Verifica che il foglio fosse già al bordo PRIMA del pan (non dopo che il pan lo ha raggiunto).
    val atStartEdge = downZoom <= 1.05 || (if (dx < 0) downAtRightEdge else downAtLeftEdge)
    if (!atStartEdge) return false
    // LOW #14 · Rispetta la direzione di lettura RTL nello sfoglio a libro.
    val isRtl = sheet.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL
    val delta = if ((dx < 0) != isRtl) 1 else -1
    val target = sheet.activeIndex + delta
    if (target !in sheet.pages.indices) return false
    return sheet.flipPage(delta)
  }

  private fun corners() = listOf(first, SheetPoint(latest.x, first.y), latest, SheetPoint(first.x, latest.y))

  fun clearSelection() {
    sheet.selection.clear()
    sheet.printed.clear()
  }

  /** N2b (M2) · Cambiare pagina nello scorrimento continuo cancella la scia del laser della pagina precedente. */
  fun clearLaser() { pointerLight?.cancel() }

  fun drawOverlay(canvas: Canvas, matrix: Matrix) {
    val light = pointerLight
    if (light != null && light.retained > 0) {
      if (sheet.transform == null) return
      val save = canvas.save()
      try {
        canvas.clipRect(sheet.pageScreenRect(out = laserClip))
        light.draw(canvas, matrix)
      } finally { canvas.restoreToCount(save) }
    }
    if (eyedropping && eyedropperPoint != null) {
      drawEyedropperLoupe(canvas, eyedropperPoint!!, eyedropperColor)
      return
    }
    if (trace.isEmpty()) {
      if (sheet.onHoverInvalidate == null) drawHover(canvas)
      return
    }
    val saved = canvas.save()
    try {
      if (sheet.transform == null) return
      val scale = sheet.pageScale().toFloat()
      if (!scale.isFinite() || scale <= 0f) return
      canvas.concat(matrix)
      val darkInk = sheet.dark && sheet.page.paperFollowsTheme
      if (current.selected == EditorTool.ERASER && trace.isNotEmpty()) {
        overlay.pathEffect = null
        overlay.style = Paint.Style.STROKE
        overlay.strokeWidth = minOf(current.eraserRadius, resourcesPx(1.5f) / scale)
        overlay.color = if (darkInk) Color.WHITE else Color.BLACK
        lassoFill.color = if (darkInk) Color.argb(30, 255, 255, 255) else Color.argb(24, 0, 0, 0)
        canvas.drawCircle(latest.x.toFloat(), latest.y.toFloat(), current.eraserRadius, lassoFill)
        canvas.drawCircle(latest.x.toFloat(), latest.y.toFloat(), current.eraserRadius, overlay)
        return
      }
      // D41 / D46 · Lazo curato: velatura morbida nel perimetro + contorno a doppio contrasto con tratteggio scorrevole.
      val accent = sheet.sheetAccent(darkInk)
      val haloColor = if (darkInk) Color.argb(175, 16, 18, 24) else Color.argb(190, 255, 255, 255)
      contour.rewind()
      if (current.rectangle) {
        val x0 = first.x.toFloat()
        val y0 = first.y.toFloat()
        val x1 = latest.x.toFloat()
        val y1 = latest.y.toFloat()
        contour.moveTo(x0, y0)
        contour.lineTo(x1, y0)
        contour.lineTo(x1, y1)
        contour.lineTo(x0, y1)
      } else {
        contour.moveTo(trace[0].x.toFloat(), trace[0].y.toFloat())
        for (i in 1 until trace.size) {
          val pt = trace[i]
          contour.lineTo(pt.x.toFloat(), pt.y.toFloat())
        }
      }
      contour.close()
      lassoFill.color = (accent and 0x00ffffff) or ((if (darkInk) 42 else 28) shl 24)
      canvas.drawPath(contour, lassoFill)
      overlayHalo.color = haloColor
      overlayHalo.strokeWidth = resourcesPx(3.0f) / scale
      overlayHalo.pathEffect = null
      canvas.drawPath(contour, overlayHalo)
      overlay.style = Paint.Style.STROKE
      overlay.strokeCap = Paint.Cap.ROUND
      overlay.strokeJoin = Paint.Join.ROUND
      overlay.color = accent
      overlay.strokeWidth = resourcesPx(1.8f) / scale
      val now = SystemClock.uptimeMillis()
      val frame = if (sheet.reducedMotion) 0 else ((now / LASSO_STEP_MS) % LASSO_DASH_FRAMES).toInt()
      overlay.pathEffect = lassoDashEffect(scale, frame)
      canvas.drawPath(contour, overlay)
      if (!sheet.reducedMotion && sheet.isAttachedToWindow && !lassoTickScheduled) {
        lassoTickScheduled = true
        val delayMs = (LASSO_STEP_MS - (now % LASSO_STEP_MS)).coerceAtLeast(1L)
        sheet.postOnAnimationDelayed(lassoTick, delayMs)
      }
    } finally { canvas.restoreToCount(saved) }
  }

  private fun lassoDashEffect(scale: Float, frame: Int): DashPathEffect {
    val density = sheet.resources.displayMetrics.density
    if (lassoDashScale != scale || lassoDashDensity != density || lassoDashRing[0] == null) {
      lassoDashScale = scale
      lassoDashDensity = density
      val on = (6f * density) / scale
      val off = (4f * density) / scale
      val period = on + off
      val intervals = floatArrayOf(on, off)
      for (i in 0 until LASSO_DASH_FRAMES) {
        lassoDashRing[i] = DashPathEffect(intervals, period * (i.toFloat() / LASSO_DASH_FRAMES))
      }
    }
    return lassoDashRing[frame.coerceIn(0, LASSO_DASH_FRAMES - 1)]!!
  }

  private fun hoverLassoEffect(): DashPathEffect {
    val density = sheet.resources.displayMetrics.density
    val cached = hoverLassoDash
    if (cached != null && hoverLassoDensity == density) return cached
    hoverLassoDensity = density
    return DashPathEffect(floatArrayOf(3f * density, 2.2f * density), 0f).also { hoverLassoDash = it }
  }

  /** Disegna il solo cursore hover S Pen su un layer esterno al foglio (zero ridisegni del foglio e del vetro). */
  internal fun drawHoverOverlay(canvas: Canvas) {
    if (trace.isEmpty() && !(eyedropping && eyedropperPoint != null)) drawHover(canvas)
  }

  /** N6b / D46 · Anteprima live in hover S Pen differenziata per carattere di punta (zero allocazioni in disegno). */
  private fun drawHover(canvas: Canvas) {
    val hp = hoverPoint ?: return
    val view = sheet.transform ?: return
    if (pointer != -1 || sheet.readingOnly || sheet.eyedropperActive || rulerMode != RulerMode.NONE) return
    val tools = sheet.tools
    val effectiveTool = when {
      tools.selected == EditorTool.LASER -> EditorTool.LASER
      hoverTailEraser || hoverButtonDown -> EditorTool.ERASER
      tools.selected == EditorTool.TEXT -> EditorTool.PEN
      else -> tools.selected
    }
    val stripX = (hp.x - view.origin.x) / view.scale
    val stripY = (hp.y - view.origin.y) / view.scale
    val slot = if (sheet.strip.continuous) {
      if (stripX in 0.0..sheet.strip.width) sheet.strip.pageAt(stripY) else null
    } else {
      val active = sheet.activeSlot()
      if (stripX in 0.0..active.pageWidth.toDouble() && stripY in 0.0..active.pageHeight.toDouble()) active else null
    }
    if (slot == null && effectiveTool != EditorTool.ERASER && effectiveTool != EditorTool.LASSO) return
    val targetPage = slot?.let { sheet.pages[it.index] } ?: sheet.page
    val darkInk = sheet.dark && targetPage.paperFollowsTheme
    val scale = sheet.pageScale(slot ?: sheet.activeSlot()).toFloat()
    if (!scale.isFinite() || scale <= 0f) return
    val x = hp.x.toFloat()
    val y = hp.y.toFloat()
    val ringWidth = resourcesPx(1.4f)
    hoverStroke.pathEffect = null
    when (effectiveTool) {
      EditorTool.ERASER -> {
        val radius = tools.eraserRadius * scale
        hoverFill.color = if (darkInk) Color.argb(32, 255, 255, 255) else Color.argb(26, 0, 0, 0)
        hoverStroke.color = if (darkInk) Color.argb(200, 255, 255, 255) else Color.argb(190, 0, 0, 0)
        hoverStroke.strokeWidth = minOf(radius, resourcesPx(1.5f))
        canvas.drawCircle(x, y, radius, hoverFill)
        canvas.drawCircle(x, y, radius, hoverStroke)
      }
      EditorTool.PEN, EditorTool.HIGHLIGHTER, EditorTool.TAPE -> {
        val pen = when (effectiveTool) {
          EditorTool.HIGHLIGHTER -> tools.marker
          EditorTool.TAPE -> tools.tape
          else -> tools.pen
        }
        val tipColor = visibleTextColor(pen.color, darkInk && pen.brush != Brush.TAPE)
        val radius = (pen.width * 0.5f * scale).coerceIn(resourcesPx(2.5f), resourcesPx(28f))
        val contrastRing = if (darkInk) Color.argb(205, 255, 255, 255) else Color.argb(185, 0, 0, 0)
        hoverStroke.color = contrastRing
        hoverStroke.strokeWidth = ringWidth
        when (pen.brush) {
          Brush.FOUNTAIN -> {
            // Angled calligraphic nib silhouette (-45°), matching StrokeFootprint's slanted nib.
            hoverFill.color = (tipColor and 0x00ffffff) or 0xcc000000.toInt()
            val rx = maxOf(radius * 1.25f, resourcesPx(3.5f))
            val ry = maxOf(radius * 0.55f, resourcesPx(1.8f))
            val savedHover = canvas.save()
            try {
              canvas.translate(x, y)
              canvas.rotate(-45f)
              hoverRect.set(-rx, -ry, rx, ry)
              canvas.drawOval(hoverRect, hoverFill)
              canvas.drawOval(hoverRect, hoverStroke)
            } finally { canvas.restoreToCount(savedHover) }
          }
          Brush.PENCIL -> {
            // Textured graphite feel: soft outer wash + crisp fine graphite core.
            hoverFill.color = (tipColor and 0x00ffffff) or 0x48000000
            canvas.drawCircle(x, y, radius * 1.15f, hoverFill)
            hoverFill.color = (tipColor and 0x00ffffff) or 0xc4000000.toInt()
            canvas.drawCircle(x, y, maxOf(radius * 0.42f, resourcesPx(1.5f)), hoverFill)
            canvas.drawCircle(x, y, radius * 1.15f + ringWidth * 0.4f, hoverStroke)
          }
          Brush.BRUSH -> {
            // Expressive calligraphy brush: soft outer bloom + solid center core.
            hoverFill.color = (tipColor and 0x00ffffff) or 0x3a000000
            canvas.drawCircle(x, y, radius * 1.35f, hoverFill)
            hoverFill.color = (tipColor and 0x00ffffff) or 0xd4000000.toInt()
            canvas.drawCircle(x, y, radius * 0.78f, hoverFill)
            canvas.drawCircle(x, y, radius * 1.35f, hoverStroke)
          }
          Brush.HIGHLIGHTER -> {
            // Fixed upright square tip matching InkPaths.addSquareSweep.
            hoverFill.color = (tipColor and 0x00ffffff) or 0x60000000
            val half = (pen.width * 0.5f * scale).coerceIn(resourcesPx(3f), resourcesPx(48f))
            hoverRect.set(x - half, y - half, x + half, y + half)
            canvas.drawRect(hoverRect, hoverFill)
            canvas.drawRect(hoverRect, hoverStroke)
          }
          Brush.TAPE -> {
            // Fixed upright rounded square tip matching TapeShape.
            hoverFill.color = (tipColor and 0x00ffffff) or 0xb8000000.toInt()
            val half = (pen.width * 0.5f * scale).coerceIn(resourcesPx(3f), resourcesPx(48f))
            hoverRect.set(x - half, y - half, x + half, y + half)
            val corner = half * 2f * TapeShape.CORNER
            canvas.drawRoundRect(hoverRect, corner, corner, hoverFill)
            canvas.drawRoundRect(hoverRect, corner, corner, hoverStroke)
          }
          Brush.MONOLINE -> {
            hoverFill.color = (tipColor and 0x00ffffff) or 0xc8000000.toInt()
            canvas.drawCircle(x, y, radius, hoverFill)
            canvas.drawCircle(x, y, radius + ringWidth * 0.5f, hoverStroke)
          }
        }
      }
      EditorTool.LASER -> {
        val radius = resourcesPx(6f)
        hoverFill.color = (tools.laserColor and 0x00ffffff) or 0x55000000
        hoverStroke.color = tools.laserColor or 0xff000000.toInt()
        hoverStroke.strokeWidth = ringWidth
        canvas.drawCircle(x, y, radius, hoverFill)
        canvas.drawCircle(x, y, radius, hoverStroke)
      }
      EditorTool.LASSO -> {
        val accent = sheet.sheetAccent(darkInk)
        val radius = resourcesPx(6.5f)
        hoverFill.color = (accent and 0x00ffffff) or 0x26000000
        hoverStroke.color = accent
        hoverStroke.strokeWidth = ringWidth
        hoverStroke.pathEffect = hoverLassoEffect()
        canvas.drawCircle(x, y, radius, hoverFill)
        canvas.drawCircle(x, y, radius, hoverStroke)
        hoverStroke.pathEffect = null
      }
      EditorTool.TEXT -> {
        val radius = resourcesPx(5f)
        hoverStroke.color = if (darkInk) Color.argb(180, 255, 255, 255) else Color.argb(170, 0, 0, 0)
        hoverStroke.strokeWidth = ringWidth
        canvas.drawCircle(x, y, radius, hoverStroke)
      }
    }
  }

  /** M3 · Col dito vale la soglia di sistema; con la punta della penna bastano pochi dp per distinguere un tocco fermo da un trascinamento. */
  private fun gripSlop(): Double =
    if (stylus) minOf(slop.toDouble(), resourcesPx(STYLUS_SLOP_DP).toDouble()) else slop.toDouble()

  private fun resourcesPx(value: Float) = sheet.resources.displayMetrics.density * value

  private fun holdRuler(event: MotionEvent, first: Int, second: Int, ruler: SheetRuler) {
    val p0 = event.screen(first)
    val p1 = event.screen(second)
    rulerMode = RulerMode.TWO_FINGER
    rulerTwoId0 = event.getPointerId(first)
    rulerTwoId1 = event.getPointerId(second)
    rulerTwoFocus = ScreenPoint((p0.x + p1.x) / 2.0, (p0.y + p1.y) / 2.0)
    rulerTwoAngle = SheetRuler.angleBetween(p0, p1)
    rulerRawAngle = ruler.normalizedDegrees
  }

  /**
   * The pen has drawn its line and the hand is still on the ruler: it moves it again from where the fingers are now. What
   * is left of a hold which cannot go on does nothing until the next touch, instead of zooming the page.
   */
  private fun takeRulerBack(event: MotionEvent, lifted: Int) {
    // Without a hold there is nothing to take back, and two fingers zoom as always.
    val holders = rulerHolders ?: return
    rulerHolders = null
    if (event.actionMasked != MotionEvent.ACTION_POINTER_UP) return
    val ruler = sheet.effectiveRuler
    val still = holders.map(event::findPointerIndex).filter { it >= 0 && it != lifted && !isPalm(event, it) }
    awaitingContact = ruler == null || still.isEmpty()
    if (ruler != null && still.size == 2) holdRuler(event, still[0], still[1], ruler)
    else if (ruler != null && still.size == 1) holdRuler(event, still[0], ruler, rulerHeldAs)
    sheet.invalidate()
  }

  /** A single finger: it goes on turning the handle it had, or carries the ruler. */
  private fun holdRuler(event: MotionEvent, index: Int, ruler: SheetRuler, before: RulerMode) {
    val at = event.screen(index)
    rulerMode = if (before == RulerMode.ROTATE_HANDLE) RulerMode.ROTATE_HANDLE else RulerMode.DRAG
    rulerTwoId0 = -1
    rulerTwoId1 = -1
    rulerRotateStartPointerAngle = SheetRuler.angleBetween(ScreenPoint(ruler.cx, ruler.cy), at)
    rulerRawAngle = ruler.normalizedDegrees
    // Not a touch on the badge in the middle.
    rulerDragTravelled = slop + 1.0
    pointer = event.getPointerId(index)
    last = at
  }

  private fun moveRulerSingle(event: MotionEvent, index: Int) {
    val active = sheet.effectiveRuler ?: return
    val pt = event.screen(index)
    val prev = last
    last = pt
    when (rulerMode) {
      RulerMode.DRAG -> {
        if (prev != null) {
          val dx = pt.x - prev.x
          val dy = pt.y - prev.y
          rulerDragTravelled += hypot(dx, dy)
          sheet.ruler = active.moveBy(dx, dy, sheet.width.toDouble(), sheet.height.toDouble())
          sheet.invalidate()
        }
      }
      RulerMode.ROTATE_HANDLE -> {
        val center = ScreenPoint(active.cx, active.cy)
        if (hypot(pt.x - center.x, pt.y - center.y) >= resourcesPx(12f)) {
          val curAngle = SheetRuler.angleBetween(center, pt)
          val delta = SheetRuler.shortestDelta(rulerRotateStartPointerAngle, curAngle)
          rulerRotateStartPointerAngle = curAngle
          rulerRawAngle = SheetRuler.normalize360(rulerRawAngle + delta)
          val next = active.rotatedTo(rulerRawAngle)
          sheet.ruler = next
          if (next.snapped && (!active.snapped || next.displayDegrees != active.displayDegrees)) {
            sheet.onRulerSnap(next.displayDegrees)
          }
          sheet.invalidate()
        }
      }
      else -> Unit
    }
  }

  private fun moveRulerTwoFinger(event: MotionEvent) {
    val active = sheet.effectiveRuler ?: return
    val i0 = event.findPointerIndex(rulerTwoId0)
    val i1 = event.findPointerIndex(rulerTwoId1)
    if (i0 < 0 || i1 < 0 || isPalm(event, i0) || isPalm(event, i1)) return
    val p0 = event.screen(i0)
    val p1 = event.screen(i1)
    val mid = ScreenPoint((p0.x + p1.x) / 2.0, (p0.y + p1.y) / 2.0)
    val dx = mid.x - rulerTwoFocus.x
    val dy = mid.y - rulerTwoFocus.y
    rulerTwoFocus = mid
    var next = active.moveBy(dx, dy, sheet.width.toDouble(), sheet.height.toDouble())
    if (hypot(p1.x - p0.x, p1.y - p0.y) >= resourcesPx(16f)) {
      val curAngle = SheetRuler.angleBetween(p0, p1)
      val delta = SheetRuler.shortestDelta(rulerTwoAngle, curAngle)
      rulerTwoAngle = curAngle
      rulerRawAngle = SheetRuler.normalize360(rulerRawAngle + delta)
      next = next.rotatedTo(rulerRawAngle)
    }
    sheet.ruler = next
    if (next.snapped && (!active.snapped || next.displayDegrees != active.displayDegrees)) {
      sheet.onRulerSnap(next.displayDegrees)
    }
    sheet.invalidate()
  }

  private fun consumeEyedropper(event: MotionEvent, index: Int): Boolean {
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
        clearHover()
        clearMultiTap()
        button.cancel()
        if (isPalm(event, index)) return true
        val incomingStylus = event.isStylus(index)
        if (eyedropping && !(incomingStylus && !stylus)) return true
        stopGesture(notify = false)
        eyedropping = true
        stylus = incomingStylus
        pointer = event.getPointerId(index)
        sheet.updateInteracting()
        val pt = event.screen(index)
        eyedropperPoint = pt
        sheet.prepareEyedropperSnapshot()
        eyedropperColor = sheet.sampleEyedropperColor(pt) ?: Color.BLACK
        sheet.invalidate()
      }
      MotionEvent.ACTION_MOVE -> {
        if (!eyedropping) return true
        val idx = event.findPointerIndex(pointer).takeIf { it >= 0 } ?: return true
        if (isPalm(event, idx)) {
          cancelEyedropper()
          pointer = -1
          stylus = false
          sheet.updateInteracting()
          sheet.invalidate()
          return true
        }
        val pt = event.screen(idx)
        eyedropperPoint = pt
        sheet.sampleEyedropperColor(pt)?.let { eyedropperColor = it }
        sheet.invalidate()
      }
      MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
        if (!eyedropping || event.getPointerId(index) != pointer) return true
        val valid = (event.flags and MotionEvent.FLAG_CANCELED) == 0 && !isPalm(event, index)
        val picked = if (valid) {
          sheet.sampleEyedropperColor(event.screen(index)) ?: eyedropperColor
        } else null
        cancelEyedropper()
        pointer = -1
        stylus = false
        sheet.updateInteracting()
        sheet.invalidate()
        if (picked != null) sheet.onColorPicked(picked)
      }
    }
    return true
  }

  /** Lotto 4 · Anello lente del contagocce a zero allocazioni, sopra il dito/stilo (ribaltato in basso vicino al bordo superiore). */
  private fun drawEyedropperLoupe(canvas: Canvas, at: ScreenPoint, sampledColor: Int) {
    if (sheet.width <= 0 || sheet.height <= 0 || !at.x.isFinite() || !at.y.isFinite()) return
    val d = sheet.resources.displayMetrics.density.coerceAtLeast(0.5f)
    val outerRadius = 30f * d
    val ringWidth = 8.5f * d
    val offset = 56f * d
    val pad = outerRadius + 6f * d
    val minX = minOf(pad, sheet.width * 0.5f)
    val maxX = maxOf(minX, sheet.width - pad)
    val cx = at.x.toFloat().coerceIn(minX, maxX)
    val minY = minOf(pad, sheet.height * 0.5f)
    val maxY = maxOf(minY, sheet.height - pad)
    val aboveY = at.y.toFloat() - offset
    val rawCy = if (aboveY - outerRadius >= 8f * d) aboveY else at.y.toFloat() + offset
    val cy = rawCy.coerceIn(minY, maxY)

    // Ombra morbida sotto la lente.
    loupeShadow.color = Color.argb(64, 0, 0, 0)
    canvas.drawCircle(cx, cy + 2.5f * d, outerRadius + 2f * d, loupeShadow)

    // Disco interno col colore campionato.
    loupeFill.color = sampledColor or 0xFF000000.toInt()
    canvas.drawCircle(cx, cy, outerRadius - ringWidth * 0.5f, loupeFill)

    // Anello esterno luminoso ad alto contrasto.
    loupeRing.strokeWidth = ringWidth
    loupeRing.color = sampledColor or 0xFF000000.toInt()
    canvas.drawCircle(cx, cy, outerRadius - ringWidth * 0.5f, loupeRing)

    loupeBorder.strokeWidth = 2.2f * d
    loupeBorder.color = Color.WHITE
    canvas.drawCircle(cx, cy, outerRadius, loupeBorder)
    loupeBorder.strokeWidth = 1f * d
    loupeBorder.color = Color.argb(135, 0, 0, 0)
    canvas.drawCircle(cx, cy, outerRadius + 1.1f * d, loupeBorder)

    // Mirino preciso sul punto esatto campionato sotto la lente.
    val px = at.x.toFloat()
    val py = at.y.toFloat()
    val pinR = 4.5f * d
    loupeBorder.strokeWidth = 2.2f * d
    loupeBorder.color = Color.WHITE
    canvas.drawCircle(px, py, pinR, loupeBorder)
    loupeBorder.strokeWidth = 1.1f * d
    loupeBorder.color = Color.BLACK
    canvas.drawCircle(px, py, pinR + 1f * d, loupeBorder)
  }

  private fun stopGesture(notify: Boolean = true) {
    pair = null
    closed = null
    fingerInterrupted = false
    fromContact { fingers.abandonPull() }
    wheelEraser = false
    // An interrupted mark goes; what the presenter already showed stays (D42).
    if (pointerLight?.drawing == true) pointerLight?.abandon()
    cancelRuler(notify = false)
    cancelEyedropper(notify = false)
    sheet.study.cancel()
    sheet.removeCallbacks(chooseWord)
    wordPress = null
    if (choosing) sheet.printed.takeBack()
    choosing = false
    sheet.removeCallbacks(inspect)
    sheet.removeCallbacks(pasteHere)
    sheet.removeCallbacks(align)
    sheet.removeCallbacks(lassoTick)
    lassoTickScheduled = false
    if (manipulating) sheet.selection.cancel()
    manipulating = false
    pendingGrip = null
    held = false
    palm = false
    tapBox = null
    tapBoxPage = -1
    tapLink = null
    tapTable = null
    if (current.selected == EditorTool.TAPE) sheet.forgetTapePreview()
    if (drawing != null) sheet.writing.interrupt()
    if (wet) sheet.wet.drop()
    wet = false
    shapeDropped = false
    erasing = null
    fresh.clear()
    traced = null
    anchor = null
    drawing = null
    outside = null
    live = null
    shape = null
    pause.clear()
    trace.clear()
    pointer = -1
    stylus = false
    last = null
    focus = null
    suppressed = false
    panning = false
    stoppedFlingDown = false
    downAtLeftEdge = false
    downAtRightEdge = false
    downZoom = 1.0
    if (notify) sheet.updateInteracting()
  }

  // Pinch, pan and the initial DOWN on a visible neighbour move the page themselves.
  // Any other change of page or local mapping retires the previous contact.
  private inline fun fromContact(move: () -> Unit) {
    val previous = movingView
    movingView = true
    try { move() } finally { movingView = previous }
  }

  fun coordinatesChanging(leavingPage: Boolean = false) {
    if (!stylus) button.cancel()
    if (movingView) return
    lastTapTime = 0L
    lastRulerBadgeTapMs = 0L
    sheet.listening.cancelTap()
    if (closed != null && !leavingPage) return
    if (pointer >= 0 || focus != null || multiTapActive || isManipulatingRuler()) cancel()
  }

  /**
   * The paper is about to move under this contact, or [leaving] with its note. Keep what is already done, a stroke, what
   * the eraser took away or a selection where it was carried, as a single step. Ignore the rest of the contact: its next
   * samples belong to another mapping or another note. A pen's mark is final here. A finger's one waits for the lift, as
   * always, unless the note is leaving.
   * Returns true when the page received the mark.
   */
  fun closeMark(leaving: Boolean): Boolean {
    val waiting = closed
    if (drawing == null && erasing == null && !manipulating || suppressed || sheet.study.pending) return false
    // A second finger at rest does not end the stroke, as in keepMark. Once the two fingers zoom, there is none.
    if (pair?.let { it.zooming || it.lifted } == true) return false
    if ((tapBox != null || tapLink != null || tapTable != null) && travelled <= slop) {
      // Still only a touch. Its sheet has moved, though: from here on it can tick the box, not erase what is hidden.
      if (erasing != null && !leaving) { erasing = null; fresh.clear() }
      return false
    }
    if (fingerInterrupted && !beyondDrift()) return false
    if (!stylus && !leaving) {
      if (waiting != null) return false
      leaveWord()
      sheet.removeCallbacks(align)
      sheet.removeCallbacks(inspect)
      sheet.removeCallbacks(pasteHere)
      if (wet) sheet.wet.drop()
      wet = false
      pair = null
      clearMultiTap()
      closed = ClosedMark(sheet.page.id, sheet.recordingTime())
      sheet.invalidate()
      return false
    }
    val before = sheet.page
    if (waiting == null || waiting.page == before.id) settle(before, if (waiting != null) waiting.finish else sheet.recordingTime())
    cancel()
    return sheet.page !== before
  }

  /**
   * Another app, the notifications or a turn of the tablet take the sheet away from under the pen: the stroke stays as far
   * as it got. A pass of the eraser and a selection being moved are given up, and nothing is lost with them. While the
   * sheet is still in view only the pen counts: a finger may be the one pulling down the notifications. An accent is
   * enough for the pen, but not a tip which only rests.
   */
  fun keepStroke(inView: Boolean) {
    if (drawing == null || erasing != null || manipulating) return
    if (if (stylus) wentAnywhere() else !inView && travelled > slop) closeMark(leaving = true)
  }

  /** Looks at the stroke and not at where the pen is now: it may have come back to where it began. */
  private fun wentAnywhere(): Boolean {
    val points = drawing?.snapshot() ?: return false
    if (points.size < 2) return false
    fun at(i: Int) = sheet.pageToScreen(SheetPoint(points.x(i).toDouble(), points.y(i).toDouble()))
    val start = at(0)
    return (1 until points.size).any { i -> at(i).let { hypot(it.x - start.x, it.y - start.y) } > gripSlop() }
  }

  fun cancelFingerDrawing() {
    if (!stylus && pointer >= 0 && !panning) cancel()
  }

  private inline fun movePaper(view: SheetTransform, change: () -> Unit) {
    fingers.beforeMoving(view)
    fromContact(change)
    fingers.afterMoving()
  }

  // Keep the original finger trace while Android decides whether the second
  // contact is a hand. A normal pinch drops the trace. If a hand is withdrawn,
  // keep its owner's samples in the frame that was current before the pinch.
  private fun keepMark(event: MotionEvent, owner: Int, hand: Boolean): Boolean {
    if (drawing == null || stylus || owner < 0 || event.pointerCount < 2 || (!hand && rulerEdgeLock != null)) return false
    val position = event.screen(owner)
    val motion = max(travelled, hypot(position.x - down.x, position.y - down.y))
    val action = event.actionMasked
    // A stroke can continue after a second contact arrives in its very
    // first millimetres. Keep its samples while the normal shortcut is
    // still possible. A stationary first finger uses ordinary tap handling.
    if (!hand && pair == null && (motion == 0.0 || event.pointerCount != 2)) return false
    travelled = motion
    if (action == MotionEvent.ACTION_POINTER_DOWN) {
      lastTapTime = 0L
      fingerInterrupted = true
      tapBox = null
      tapLink = null
      tapTable = null
      sheet.removeCallbacks(inspect)
      sheet.removeCallbacks(pasteHere)
      sheet.study.cancel()
    }
    if (hand) {
      // Multiple large contacts may rest on the paper together.
      for (i in 0 until event.pointerCount) {
        if (i != owner && ignoredHands and (1 shl event.getPointerId(i)) == 0) return false
      }
      if (pair?.zooming == true) {
        fromContact { fingers.withdraw(ignoredHands, followPage = false) }
        if (sheet.page.id != pair?.page?.id) return false
        focus = null
      }
      pair = null
      clearMultiTap()
    } else {
      if (event.pointerCount != 2) return false
      val other = event.screen(1 - owner)
      if (multiTapActive && !stillTapping(event)) clearMultiTap()
      if (action == MotionEvent.ACTION_POINTER_DOWN) {
        trackTap(event, event.actionIndex)
        pair = MarkPair(position, other, sheet.page, sheet.pageOrigin(), sheet.pageScale(), event.getPointerId(1 - owner))
      }
      val both = pair ?: return false
      if (multiTapActive) {
        if (action == MotionEvent.ACTION_POINTER_UP) {
          stopGesture(notify = false)
          return false
        }
        move(event, owner)
        return true
      }
      if (!both.zooming && (hypot(other.x - both.second.x, other.y - both.second.y) > slop ||
        hypot(position.x - both.first.x, position.y - both.first.y) > slop)) {
        both.zooming = true
        pinched = true
        if (wet) sheet.wet.drop()
        wet = false
        sheet.removeCallbacks(align)
        shape = null
        focus = ScreenPoint((both.first.x + both.second.x) / 2, (both.first.y + both.second.y) / 2)
        distance = hypot(both.first.x - both.second.x, both.first.y - both.second.y)
      }
      if (both.zooming) {
        sample(event, owner, both)
        pinch(event)
        if (action != MotionEvent.ACTION_POINTER_UP) return true
        if (event.actionIndex == owner) {
          // The remaining contact may be withdrawn after the writer lifts.
          // Keep the samples and the actual audio endpoint until it resolves.
          both.lifted = true
          both.finish = sheet.recordingTime()
          last = other
          return true
        }
        finishPinch()
        return false
      }
    }
    if (action == MotionEvent.ACTION_POINTER_UP) {
      pair = null
      if (event.actionIndex == owner) {
        end(event, owner)
        awaitingContact = true
        return true
      }
    }
    move(event, owner)
    return true
  }

  private fun finishPinch() {
    stopGesture()
    fromContact { sheet.transform?.let(sheet::syncActivePageFromScroll) }
    sheet.invalidate()
  }

  // An already lifted writing finger has no more samples. Only withdrawal
  // of the other finger can bring that ink back. A normal lift accepts zoom.
  private fun afterWriterLifted(event: MotionEvent): Boolean {
    val both = pair?.takeIf { it.lifted } ?: return false
    val action = event.actionMasked
    if (event.pointerCount != 1 || event.getPointerId(0) != both.other || action == MotionEvent.ACTION_DOWN) {
      finishPinch()
      return false
    }
    if (action == MotionEvent.ACTION_CANCEL || event.flags and MotionEvent.FLAG_CANCELED != 0 || isPalm(event, 0)) {
      fromContact { fingers.withdraw(1 shl both.other, followPage = false) }
      pair = null
      if (beyondDrift() && !sheet.readingOnly && sheet.page.id == both.page.id && sheet.pageOrigin() == both.origin &&
        sheet.pageScale() == both.scale) {
        finishInk(sheet.page, false, both.finish)
      }
      rejectPalm()
    } else if (action == MotionEvent.ACTION_MOVE) {
      val position = event.screen(0)
      val start = last
      val view = sheet.transform
      if (start != null && view != null && start != position) {
        movePaper(view) { sheet.display(view.panBy(position.x - start.x, position.y - start.y)) }
      }
      last = position
    } else {
      finishPinch()
      fingers.accept()
    }
    return true
  }

  // The samples are final, only the fate of the contact is still open. A pen landing meanwhile takes over, as usual.
  private fun afterClosedMark(event: MotionEvent): Boolean {
    val mark = closed ?: return false
    val action = event.actionMasked
    val owner = event.findPointerIndex(pointer)
    if (owner < 0 || action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_CANCEL ||
      (action == MotionEvent.ACTION_POINTER_DOWN && event.isStylus(event.actionIndex))) {
      stopGesture(notify = false)
      return false
    }
    val lifted = (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) && event.actionIndex == owner
    if (isPalm(event, owner) || (lifted && event.flags and MotionEvent.FLAG_CANCELED != 0)) rejectPalm()
    else if (lifted) {
      if (sheet.page.id == mark.page && !sheet.readingOnly) settle(sheet.page, mark.finish)
      rejectPalm()
    }
    return true
  }

  /** Check every finger, including a palm that grows while a different finger lifts. */
  fun interceptPalm(event: MotionEvent): Boolean {
    if (afterWriterLifted(event) || afterClosedMark(event)) return true
    val action = event.actionMasked
    val at = event.actionIndex
    if (action == MotionEvent.ACTION_DOWN) chooser = -1
    // It had stopped choosing when another contact arrived, and only now it is known for a hand.
    if (!choosing && chooser == event.getPointerId(at) && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP)) {
      chooser = -1
      if (event.flags and MotionEvent.FLAG_CANCELED != 0) sheet.printed.takeBack()
    }
    if (action == MotionEvent.ACTION_DOWN) {
      ignoredHands = 0
      fingers.begin(event.getPointerId(0))
    }
    if (action == MotionEvent.ACTION_POINTER_DOWN) {
      ignoredHands = ignoredHands and (1 shl event.getPointerId(at)).inv()
      leaveWord()
    }
    if (action == MotionEvent.ACTION_CANCEL) return false
    for (i in 0 until event.pointerCount) if (event.isStylus(i)) {
      if (action == MotionEvent.ACTION_POINTER_DOWN && i == at && !stylus) {
        // A hand can grow into a palm on the very sample that introduces
        // the pen. Restore the paper before mapping the tip, never during it.
        for (finger in 0 until event.pointerCount) if (isPalm(event, finger)) {
          ignoredHands = ignoredHands or (1 shl event.getPointerId(finger))
        }
        // The pen comes down next to its hand: that contact had chosen nothing.
        if (choosing) sheet.printed.takeBack()
        choosing = false
        if (ignoredHands != 0) fromContact { fingers.withdraw(ignoredHands) }
        fingers.clear()
      }
      return false
    }
    if (action == MotionEvent.ACTION_POINTER_DOWN) fingers.contact(event.getPointerId(at))
    val withdrawn = event.flags and MotionEvent.FLAG_CANCELED != 0
    var hand = false
    for (i in 0 until event.pointerCount) {
      val bit = 1 shl event.getPointerId(i)
      if (ignoredHands and bit != 0 || (withdrawn && i == at) || isPalm(event, i)) {
        hand = true
        ignoredHands = ignoredHands or bit
      }
    }
    // Two fingers choose no words, and the ones already taken stay. A hand gives them back, below.
    if (action == MotionEvent.ACTION_POINTER_DOWN && choosing && ignoredHands and (1 shl pointer) == 0) {
      choosing = false
      sheet.printed.release()
    }
    if (!hand && action == MotionEvent.ACTION_UP) fingers.accept()
    if (!hand && (drawing == null || event.pointerCount < 2)) return false
    if (rulerMode == RulerMode.TWO_FINGER) {
      // The side of the hand which comes to rest does not take the ruler from the fingers which hold it.
      val good = listOf(rulerTwoId0, rulerTwoId1).map(event::findPointerIndex)
        .filter { it >= 0 && ignoredHands and (1 shl event.getPointerId(it)) == 0 }
      val ruler = sheet.effectiveRuler
      // A holder which is lifting is seen off below, with its own rules.
      if (good.size == 2 || good.size == 1 && action == MotionEvent.ACTION_POINTER_UP) return false
      if (good.size == 1 && ruler != null) {
        holdRuler(event, good[0], ruler, RulerMode.DRAG)
        return false
      }
    }
    val owner = event.findPointerIndex(pointer)
    if (owner >= 0 && action != MotionEvent.ACTION_DOWN && ignoredHands and (1 shl pointer) == 0) {
      if (rulerMode == RulerMode.DRAG || rulerMode == RulerMode.ROTATE_HANDLE) return false
      if (keepMark(event, owner, hand)) return true
    }
    if (!hand) return false
    fromContact { fingers.withdraw(ignoredHands) }
    rejectPalm()
    return true
  }

  fun platformCancel(event: MotionEvent) {
    if (afterWriterLifted(event)) return
    if (!stylus) {
      var ids = 0
      for (i in 0 until event.pointerCount) ids = ids or (1 shl event.getPointerId(i))
      fromContact { fingers.withdraw(ids) }
    }
    cancel()
  }

  // Reject only this finger. An independent stylus hover can still have a valid press.
  private fun rejectPalm() {
    awaitingContact = true
    sheet.listening.cancelTap()
    stopGesture()
    leaveWord()
    clearMultiTap()
    lastTapTime = 0L
    sheet.invalidate()
  }

  fun cancel() {
    fingers.clear()
    rulerHolders = null
    awaitingContact = true
    sheet.listening.cancelTap()
    sheet.writing.cancel()
    // A cancelled touch or a lost focus (a palm, the notification shade) keeps the laser's trail.
    pointerLight?.takeIf { it.drawing }?.finish()
    stopGesture()
    leaveWord()
    clearMultiTap()
    clearHover()
    lastTapTime = 0L
    lastRulerBadgeTapMs = 0L
    wheelAllowed = false
    wheelTip = -1
    button.cancel()
    sheet.invalidate()
  }

  fun reset(keepSelection: Boolean = false) {
    cancel()
    pointerLight?.cancel()
    sheet.writing.reset()
    if (keepSelection) sheet.printed.clear() else clearSelection()
  }

  fun release() {
    velocity?.clear()
    velocity?.recycle()
    velocity = null
  }

  private companion object {
    const val MAX_GESTURE_POINTS = 8192
    /** N1 · Un tocco su una casella: fermo entro la soglia del sistema e non più lungo di così. */
    const val TAP_MS = 300L
    /** The pen which has just left the paper is still in the hand, and comes back. */
    const val PEN_AWAY_MS = 1_000L
    /** Two fingers which only move the sheet do not stay at the same distance. */
    const val ZOOM_ASKED = 1.35
    /** N6b · Tempo massimo per un tocco rapido con 2 o 3 dita (Annulla/Ripeti). */
    const val MULTI_TAP_MS = 320L
    /** N6b · Zoom alternato dal doppio tocco col dito (100% ↔ 175%). */
    const val DOUBLE_TAP_ZOOM = 1.75
    // A wide hand resting next to a moving fingertip must not erase a short mark.
    const val FINGER_STROKE_DP = 8f
    /** M3 · Un tocco fermo della penna su una maniglia (col suo tremolio) sta sotto questa soglia. */
    const val STYLUS_SLOP_DP = 4f
    const val LASSO_DASH_FRAMES = 8
    const val LASSO_STEP_MS = 45L
    /** Soglia minima di spostamento hover S Pen per evitare ridisegni su micro-tremolio sub-pixel a 240 Hz. */
    const val HOVER_MIN_STEP_DP = 0.75f
    val TAP_TOOLS = setOf(EditorTool.PEN, EditorTool.HIGHLIGHTER, EditorTool.ERASER, EditorTool.LASSO)
  }
}

internal fun PageImage.contains(point: SheetPoint): Boolean {
  val angle = Math.toRadians(-rotation.toDouble())
  val relativeX = point.x - left - width / 2
  val relativeY = point.y - top - height / 2
  return abs(cos(angle) * relativeX - sin(angle) * relativeY) <= width / 2 &&
    abs(sin(angle) * relativeX + cos(angle) * relativeY) <= height / 2
}

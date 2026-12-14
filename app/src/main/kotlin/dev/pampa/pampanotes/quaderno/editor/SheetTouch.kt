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
import dev.pampa.pampanotes.core.quaderno.ink.EraseGesture
import dev.pampa.pampanotes.core.quaderno.ink.InkEdits
import dev.pampa.pampanotes.core.quaderno.ink.StudyTape
import dev.pampa.pampanotes.core.quaderno.ink.transferRadius
import dev.pampa.pampanotes.core.quaderno.input.*
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.visibleTextColor
import dev.pampa.pampanotes.quaderno.InkClipboard
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import kotlin.math.*

internal class SheetTouch(private val sheet: NotebookSheet) {
  private val button = StylusButton()
  private var pointer = -1
  private var stylus = false
  private var last: ScreenPoint? = null
  private var focus: ScreenPoint? = null
  private var distance = 0.0
  private var first = SheetPoint(0.0, 0.0)
  private var latest = first
  private var downTime = 0L
  private var current = NotebookTools()
  private var drawing: InkPoints.Builder? = null
  private var live: PenStroke? = null
  private var shape: PenStroke? = null
  /** N6b · Tratto originale prima del raddrizzamento, offerto per «Ripristina tratto». */
  private var rawBeforeShape: PenStroke? = null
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
  private var erasing: EraseGesture? = null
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
    val stroke = live() ?: return@Runnable
    val straight = InkEdits.straighten(stroke)
    if (straight !== stroke) {
      rawBeforeShape = stroke
      shape = straight
      if (wet) sheet.wet.replace(straight)
      sheet.invalidate()
    }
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
  /** N1 · Col lazo, tenere fermo sulla carta offre di incollare lì quello che si è copiato. */
  private val pasteHere = Runnable {
    if (InkClipboard.entry == null || drawing != null) return@Runnable
    val at = last ?: return@Runnable
    suppressed = true
    trace.clear()
    sheet.invalidate()
    sheet.onPasteHere(first, at)
  }

  fun generic(event: MotionEvent): Boolean {
    val index = event.actionIndex
    if (index >= event.pointerCount || !event.isStylus(index)) return false
    val action = when (event.actionMasked) {
      MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
        hoverPoint = event.screen(index)
        hoverButtonDown = event.pressed()
        hoverTailEraser = event.getToolType(index) == MotionEvent.TOOL_TYPE_ERASER
        sheet.invalidate()
        StylusButton.Action.HOVER
      }
      MotionEvent.ACTION_HOVER_EXIT -> {
        if (hoverPoint != null) {
          hoverPoint = null
          hoverButtonDown = false
          hoverTailEraser = false
          sheet.invalidate()
        }
        StylusButton.Action.HOVER_EXIT
      }
      MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE -> {
        if (event.actionButton != MotionEvent.BUTTON_STYLUS_PRIMARY) return false
        hoverButtonDown = event.pressed()
        if (hoverPoint != null) sheet.invalidate()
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
    val had = hoverPoint != null
    hoverPoint = null
    hoverButtonDown = false
    hoverTailEraser = false
    if (had) sheet.invalidate()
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

  fun consume(event: MotionEvent, stoppedFling: Boolean = false): Boolean {
    if (sheet.transform == null) return false
    val index = event.actionIndex
    val tracker = velocity ?: VelocityTracker.obtain().also { velocity = it }
    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
      tracker.clear()
      pinched = false
    }
    if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) pinched = true
    tracker.addMovement(event)
    when (event.actionMasked) {
      MotionEvent.ACTION_CANCEL -> cancel()
      MotionEvent.ACTION_DOWN -> {
        clearHover()
        val isFinger = !event.isStylus(index) && event.getToolType(index) != MotionEvent.TOOL_TYPE_MOUSE && !isPalm(event, index)
        if (sheet.fingerTapUndo && !sheet.readingOnly && isFinger) {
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
        if (multiTapActive) {
          val isFinger = !event.isStylus(index) && event.getToolType(index) != MotionEvent.TOOL_TYPE_MOUSE && !isPalm(event, index)
          if (!isFinger || event.pointerCount > 3 || event.eventTime - multiTapStartTime > MULTI_TAP_MS || multiTapTracked >= 3) {
            clearMultiTap()
          } else {
            val slot = multiTapTracked++
            multiTapIds[slot] = event.getPointerId(index)
            multiTapDownX[slot] = event.getX(index).toDouble()
            multiTapDownY[slot] = event.getY(index).toDouble()
            multiTapMaxCount = maxOf(multiTapMaxCount, event.pointerCount)
          }
        }
        if (stylus) return true
        stopGesture()
        if (event.isStylus(index)) begin(event, index, stoppedFling = false) else pinch(event)
      }
      MotionEvent.ACTION_MOVE -> {
        if (multiTapActive) {
          if (event.eventTime - multiTapStartTime > MULTI_TAP_MS) {
            clearMultiTap()
          } else {
            val maxDrift = slop * 1.25
            for (p in 0 until event.pointerCount) {
              if (event.isStylus(p) || isPalm(event, p)) {
                clearMultiTap()
                break
              }
              val pid = event.getPointerId(p)
              val slot = (0 until multiTapTracked).firstOrNull { multiTapIds[it] == pid }
              if (slot == null || hypot(event.getX(p) - multiTapDownX[slot], event.getY(p) - multiTapDownY[slot]) > maxDrift) {
                clearMultiTap()
                break
              }
            }
          }
        }
        if (!stylus && event.pointerCount >= 2) {
          if (!multiTapActive) pinch(event)
        } else event.findPointerIndex(pointer).takeIf { it >= 0 }?.let { move(event, it) }
      }
      MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
        if (multiTapActive) {
          val pid = event.getPointerId(index)
          val slot = (0 until multiTapTracked).firstOrNull { multiTapIds[it] == pid }
          val stayed = slot != null &&
            (event.flags and MotionEvent.FLAG_CANCELED) == 0 &&
            event.eventTime - multiTapStartTime <= MULTI_TAP_MS &&
            hypot(event.getX(index) - multiTapDownX[slot], event.getY(index) - multiTapDownY[slot]) <= slop * 1.25
          if (!stayed) clearMultiTap()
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
        } else {
          if (event.getPointerId(index) == pointer) {
            if (event.flags and MotionEvent.FLAG_CANCELED != 0) cancel()
            else end(event, index)
          }
          focus = null
          if (!stylus && event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
            val next = if (index == 0) 1 else 0
            if (!event.isStylus(next)) {
              panning = true
              pointer = event.getPointerId(next)
              last = event.screen(next)
            }
          }
        }
      }
    }
    return true
  }

  private fun isPalm(event: MotionEvent, index: Int): Boolean {
    if (event.isStylus(index) || event.getToolType(index) == MotionEvent.TOOL_TYPE_MOUSE) return false
    val major = event.getTouchMajor(index)
    return major.isFinite() && major >= resourcesPx(PALM_DP)
  }

  private fun begin(event: MotionEvent, index: Int, stoppedFling: Boolean) {
    stopGesture()
    val view = sheet.transform ?: return
    // A presenter's earlier marks stay while the laser keeps pointing (D42).
    if (sheet.tools.selected != EditorTool.LASER) pointerLight?.cancel()
    live = null
    pointer = event.getPointerId(index)
    stylus = event.isStylus(index)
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
      return
    }
    if (stylus && !sheet.readingOnly) {
      val effect = button.onEvent(pointer, StylusButton.Action.DOWN, event.pressed())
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
    val selection = sheet.selection
    if (!sheet.readingOnly && selection.ids.isNotEmpty() && current.selected != EditorTool.ERASER &&
      current.selected != EditorTool.LASER) {
      val grip = selection.gripAt(last!!, view)
      if (grip != null && (grip != Grip.MOVE || !panning)) {
        // M3 · Aspetta la soglia del sistema prima di iniziare il gesto sulla selezione: un tocco fermo non cambia niente.
        first = sheet.screenToPage(last!!)
        latest = first
        pendingGrip = grip
        tapBox = null
        panning = false
        return
      }
    }
    // N2b · Nello scorrimento continuo, iniziare a scrivere, cancellare o usare il lazo su un'altra pagina visibile
    // la attiva subito sul posto, senza spostare la vista.
    if (sheet.strip.continuous && !panning) {
      val hitSlot = sheet.slotAtScreen(last!!) ?: if (current.selected == EditorTool.ERASER || current.selected == EditorTool.LASSO) {
        sheet.nearestSlotAtScreen(last!!)
      } else null
      if (hitSlot != null && hitSlot.index != sheet.activeIndex) {
        val hitPage = sheet.pages[hitSlot.index]
        val needsText = hitPage.text.value.isNotEmpty() || hitPage.text.paragraphs.isNotEmpty()
        sheet.activatePage(hitSlot.index, notifySession = true, layoutTextNow = needsText)
      }
    }
    first = sheet.screenToPage(last!!)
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
    // D40: solo un tratto di penna resta con lo strato bagnato; ogni altro gesto prima gli fa passare la mano.
    if (panning || current.selected != EditorTool.PEN || current.activePen.brush == Brush.HIGHLIGHTER ||
      current.activePen.brush == Brush.TAPE) sheet.wet.handoff()
    if (panning) return
    if (current.selected != EditorTool.PEN) sheet.writing.cancel()
    if (current.selected != EditorTool.LASER) sheet.editor.finishEditing()
    // D43: al 75% il margine grigio è largo. Gomma e lazo possono partire da lì: la gomma resta dove passa davvero (sul
    // grigio non trova niente, e non pulisce il bordo per proiezione), il lazo si ferma sul bordo come la penna.
    if (first.x !in 0.0..sheet.page.width.toDouble() || first.y !in 0.0..sheet.page.height.toDouble()) {
      if (current.selected != EditorTool.ERASER && current.selected != EditorTool.LASSO) {
        suppressed = true
        return
      }
    }
    if (current.selected == EditorTool.LASSO) first = first.onSheet()
    clearSelection()
    if (current.selected == EditorTool.LASSO && InkClipboard.entry != null &&
      sheet.page.images.none { it.contains(first) }) {
      sheet.postDelayed(pasteHere, ViewConfiguration.getLongPressTimeout().toLong())
    }
    if (current.selected == EditorTool.ERASER || current.selected == EditorTool.LASSO) {
      trace.add(first)
      traced = first
      if (current.selected == EditorTool.ERASER) {
        erasing = EraseGesture(sheet.page, current.eraserRadius, current.eraseHighlighterOnly, current.wholeStroke,
          current.eraseTapeOnly)
        fresh.add(first)
        erase()
      }
    } else if (current.selected == EditorTool.LASER) {
      val light = pointerLight ?: LaserPointer(sheet).also { pointerLight = it }
      light.begin(current)
      sample(event, index)
    } else {
      gestureId = newId()
      drawing = InkPoints.Builder()
      lastSampleTime = 0
      anchor = sheet.recordingTime()
      if (current.selected == EditorTool.PEN) sheet.writing.begin(first, current.pen.width)
      sample(event, index)
      val brush = current.activePen.brush
      wet = current.selected == EditorTool.PEN && brush != Brush.HIGHLIGHTER && brush != Brush.TAPE &&
        sheet.wet.begin(event, pointer, sheet.dark && sheet.page.paperFollowsTheme)
      if (wet) live()?.let { sheet.wet.update(it, null) }
    }
    sheet.invalidate()
  }

  private fun pinch(event: MotionEvent) {
    sheet.scroll.stop()
    val first = event.screen(0)
    val second = event.screen(1)
    val center = ScreenPoint((first.x + second.x) / 2, (first.y + second.y) / 2)
    val span = hypot(first.x - second.x, first.y - second.y)
    val prior = focus
    if (prior != null && span > 0.1 && distance > 0.1) {
      sheet.transform?.let { sheet.display(it.zoomBy(span / distance, prior, center), fromScroll = true) }
    }
    focus = center
    distance = span
  }

  private fun move(event: MotionEvent, index: Int) {
    if (suppressed) return
    val view = sheet.transform ?: return
    val target = event.screen(index)
    if (isPalm(event, index)) {
      palm = true
      tapBox = null
      if (pendingGrip != null) {
        pendingGrip = null
        suppressed = true
        return
      }
    }
    sheet.study.update(event, index)
    val previous = last ?: return
    if (stylus && !sheet.readingOnly) button.onEvent(pointer, StylusButton.Action.MOVE, event.pressed())
    last = target
    travelled = max(travelled, hypot(target.x - down.x, target.y - down.y))
    val waiting = pendingGrip
    if (waiting != null) {
      if (travelled <= gripSlop()) return
      pendingGrip = null
      manipulating = true
      sheet.wet.handoff()
      sheet.writing.cancel()
      sheet.editor.finishEditing()
      sheet.selection.begin(waiting, first)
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
        val moved = view.panBy(target.x - previous.x, target.y - previous.y)
        if (!sheet.readingOnly && current.selected != EditorTool.LASER && moved.origin == view.origin &&
          target.y < previous.y && !sheet.paginated &&
          view.origin.y + view.sheetHeight * view.scale <= view.viewport.heightPx + 1) {
          val next = sheet.extendAt(view.sheetHeight)
          if (next != sheet.page) sheet.change(next)
        }
        sheet.display(moved, fromScroll = true)
        if (moved !== view) sheet.scroll.shown()
      }
      return
    }
    latest = sheet.screenToPage(target)
    if (current.selected == EditorTool.LASSO) latest = latest.onSheet()
    if (hypot(first.x - latest.x, first.y - latest.y) * sheet.pageScale() > slop) {
      sheet.removeCallbacks(inspect)
      sheet.removeCallbacks(pasteHere)
    }
    if (drawing != null || pointerLight?.drawing == true) {
      sample(event, index)
      if (wet) live()?.let {
        if (shapeDropped) sheet.wet.replace(it) else sheet.wet.update(it, event)
        shapeDropped = false
      }
    } else {
      sampleTrace(event, index)
      erase()
    }
    sheet.invalidate()
  }

  private fun sampleTrace(event: MotionEvent, index: Int) {
    val lasso = current.selected == EditorTool.LASSO
    for (history in 0..event.historySize) {
      val sampled = if (history == event.historySize) latest else sheet.screenToPage(ScreenPoint(
        event.getHistoricalX(index, history).toDouble(), event.getHistoricalY(index, history).toDouble()))
      val point = if (lasso) sampled.onSheet() else sampled
      if (point == traced) continue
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
    var gesture = erasing ?: return
    if (gesture.base !== sheet.page) {
      gesture = gesture.rebase(sheet.page)
      erasing = gesture
    }
    val path = fresh.toList()
    fresh.clear()
    if (path.isNotEmpty() && gesture.extend(path, sheet::strokesNear)) sheet.invalidate()
  }

  /** La gomma in corso, per il disegno del foglio. */
  fun erasing(): EraseGesture? = erasing

  private fun sample(event: MotionEvent, index: Int) {
    val view = sheet.transform ?: return
    val points = drawing
    val light = pointerLight?.takeIf { it.drawing }
    for (history in 0..event.historySize) {
      if (points?.size == InkPoints.MAX_POINTS) break
      val present = history == event.historySize
      fun axis(key: Int) = if (present) event.getAxisValue(key, index) else event.getHistoricalAxisValue(key, index, history)
      val point = sheet.screenToPage(ScreenPoint(axis(MotionEvent.AXIS_X).toDouble(), axis(MotionEvent.AXIS_Y).toDouble()))
      val posX = point.x.coerceIn(0.0, sheet.page.width.toDouble()).toFloat()
      val posY = point.y.coerceIn(0.0, sheet.page.height.toDouble()).toFloat()
      val time = if (present) event.eventTime else event.getHistoricalEventTime(history)
      if (light != null) {
        light.point(posX, posY, time)
        continue
      }
      if (points == null) return
      if (points.size > 0 && posX == sampleX && posY == sampleY) continue
      if (points.size == 0 || hypot(posX - sampleX, posY - sampleY) * sheet.pageScale() >= 1f) {
        if (shape != null) shapeDropped = true
        shape = null
        rawBeforeShape = null
        sheet.removeCallbacks(align)
        if (current.shapes && (current.selected == EditorTool.PEN || current.selected == EditorTool.HIGHLIGHTER)) {
          sheet.postDelayed(align, 500L)
        }
      }
      lastSampleTime = maxOf(lastSampleTime, (time - downTime).coerceIn(0L, 16_777_215L).toInt())
      val pressure = if (stylus) axis(MotionEvent.AXIS_PRESSURE).takeIf { it.isFinite() }?.coerceIn(0f, 1f) else null
      val tilt = if (stylus) axis(MotionEvent.AXIS_TILT).takeIf { it.isFinite() }?.coerceIn(0f, 1.571f) else null
      val orientation = if (stylus) axis(MotionEvent.AXIS_ORIENTATION).takeIf { it.isFinite() }?.coerceIn(-6.284f, 6.284f) else null
      points.add(posX, posY, lastSampleTime, pressure, tilt, orientation)
      sheet.writing.sample(posX, posY)
      sampleX = posX
      sampleY = posY
      live = null
    }
  }

  private var sampleX = 0f
  private var sampleY = 0f

  fun live(): PenStroke? {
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
      points = points.build(),
      audio = anchor,
    ).let { if (current.selected == EditorTool.TAPE) sheet.placer.place(it, current) else it }.also { live = it }
  }

  private fun end(event: MotionEvent, index: Int) {
    val previous = sheet.page
    if (stylus && !sheet.readingOnly) button.onEvent(pointer, StylusButton.Action.UP, event.pressed())
    if (isPalm(event, index)) palm = true
    travelled = max(travelled, hypot(event.getX(index) - down.x, event.getY(index) - down.y))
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
      sheet.writing.cancel()
      stopGesture()
      sheet.onOpenLink(tappedUrl)
      sheet.invalidate()
      return
    }
    val tappedTbl = tapTable?.takeIf { !palm && !suppressed && travelled <= slop && event.eventTime - downTime <= TAP_MS }
    if (tappedTbl != null) {
      lastTapTime = 0L
      sheet.writing.cancel()
      stopGesture()
      sheet.onEditTable(tappedTbl.first, tappedTbl.second)
      sheet.invalidate()
      return
    }
    val waiting = pendingGrip
    if (waiting != null) {
      lastTapTime = 0L
      pendingGrip = null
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
    if (manipulating) {
      lastTapTime = 0L
      if (sheet.transform != null) sheet.selection.drag(sheet.screenToPage(event.screen(index)))
      sheet.selection.finish()?.let { sheet.change(it) }
      sheet.selection.refresh(sheet.page)
    } else if (!suppressed && panning && !pinched && travelled > slop) {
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
      if (lastTapTime > 0L && dt in 0L..doubleTapTimeout &&
        hypot(down.x - lastTapPoint.x, down.y - lastTapPoint.y) <= doubleTapSlop) {
        lastTapTime = 0L
        sheet.transform?.let { view ->
          val targetZoom = if (abs(view.zoom - 1.0) > 0.08) 1.0 else DOUBLE_TAP_ZOOM
          sheet.display(view.zoomBy(targetZoom / view.zoom, down), fromScroll = true)
        }
      } else {
        lastTapTime = event.eventTime
        lastTapPoint = down
      }
    } else {
      lastTapTime = 0L
    }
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
          erasing?.takeIf { it.base === previous }?.let { sheet.change(it.result()) }
          if (sheet.page.strokes !== previous.strokes) sheet.writing.reset()
        }
        current.selected == EditorTool.LASSO -> {
          val polygon = if (current.rectangle) corners() else trace
          val ids = InkEdits.select(previous, polygon, current.lassoPens, current.lassoHighlighters,
            current.lassoImages, current.lassoPartial, current.lassoTapes)
          if (ids.isNotEmpty()) sheet.selection.select(ids)
        }
        else -> {
          sample(event, index)
          // Un tratto di penna disegnato dal foglio: dopo un po', uno strato spento dal ripiego si riprova.
          if (!wet && current.selected == EditorTool.PEN) sheet.wet.sheetStroke()
          val rawOriginal = if (shape != null) rawBeforeShape else null
          live()?.let { stroke ->
            val start = anchor
            val finish = sheet.recordingTime()
            val audio = if (start != null && finish?.partId == start.partId) {
              start.copy(endMs = max(start.startMs, finish.endMs))
            } else null
            val committed = stroke.copy(audio = audio)
            val next = sheet.extendAt(committed.points.y(committed.points.size - 1).toDouble())
            sheet.change(next.copy(strokes = StrokeAppend(next.strokes, committed)))
            if (wet) {
              // Lo strato tiene il tratto finché non passa al foglio; se il documento l'ha rifiutato, sparisce.
              if (sheet.page !== previous) sheet.wet.finish(committed) else sheet.wet.drop()
              wet = false
            }
            if (rawOriginal != null && sheet.page !== previous && sheet.page.strokes.any { it.id == committed.id }) {
              sheet.onShapeStraightened(sheet.page.id, rawOriginal.copy(audio = audio), committed)
            }
            if (shape != null || sheet.page === previous) sheet.writing.cancel() else sheet.writing.finish()
          }
        }
      }
    }
    stopGesture()
    sheet.invalidate()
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

  fun clearSelection() = sheet.selection.clear()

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
    if (trace.isEmpty()) {
      drawHover(canvas)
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
        overlay.strokeWidth = resourcesPx(1.5f) / scale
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

  /** N6b / D46 · Anteprima live in hover S Pen differenziata per carattere di punta (zero allocazioni in disegno). */
  private fun drawHover(canvas: Canvas) {
    val hp = hoverPoint ?: return
    val view = sheet.transform ?: return
    if (pointer != -1 || sheet.readingOnly) return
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
        val radius = (tools.eraserRadius * scale).coerceIn(resourcesPx(4f), resourcesPx(96f))
        hoverFill.color = if (darkInk) Color.argb(32, 255, 255, 255) else Color.argb(26, 0, 0, 0)
        hoverStroke.color = if (darkInk) Color.argb(200, 255, 255, 255) else Color.argb(190, 0, 0, 0)
        hoverStroke.strokeWidth = ringWidth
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
            // Chisel tip silhouette oriented vertically like a highlighter marker.
            hoverFill.color = (tipColor and 0x00ffffff) or 0x78000000
            val halfW = maxOf(radius * 0.36f, resourcesPx(2.4f))
            val halfH = maxOf(radius, resourcesPx(5f))
            hoverRect.set(x - halfW, y - halfH, x + halfW, y + halfH)
            val corner = resourcesPx(2f)
            canvas.drawRoundRect(hoverRect, corner, corner, hoverFill)
            canvas.drawRoundRect(hoverRect, corner, corner, hoverStroke)
          }
          Brush.TAPE -> {
            // Rounded washi-strip preview capsule.
            hoverFill.color = (tipColor and 0x00ffffff) or 0xc8000000.toInt()
            val halfW = maxOf(radius * 1.35f, resourcesPx(7f))
            val halfH = maxOf(radius * 0.65f, resourcesPx(3.5f))
            hoverRect.set(x - halfW, y - halfH, x + halfW, y + halfH)
            val corner = halfH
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

  private fun PageImage.contains(point: SheetPoint): Boolean {
    val angle = Math.toRadians(-rotation.toDouble())
    val relativeX = point.x - left - width / 2
    val relativeY = point.y - top - height / 2
    return abs(cos(angle) * relativeX - sin(angle) * relativeY) <= width / 2 &&
      abs(sin(angle) * relativeX + cos(angle) * relativeY) <= height / 2
  }

  private fun stopGesture() {
    // An interrupted mark goes; what the presenter already showed stays (D42).
    if (pointerLight?.drawing == true) pointerLight?.abandon()
    sheet.study.cancel()
    sheet.removeCallbacks(inspect)
    sheet.removeCallbacks(pasteHere)
    sheet.removeCallbacks(align)
    sheet.removeCallbacks(lassoTick)
    lassoTickScheduled = false
    if (manipulating) sheet.selection.cancel()
    manipulating = false
    pendingGrip = null
    palm = false
    tapBox = null
    tapBoxPage = -1
    tapLink = null
    tapTable = null
    if (drawing != null) sheet.writing.interrupt()
    if (wet) sheet.wet.drop()
    wet = false
    shapeDropped = false
    erasing = null
    fresh.clear()
    traced = null
    anchor = null
    drawing = null
    live = null
    shape = null
    rawBeforeShape = null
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
  }

  fun cancel() {
    sheet.writing.cancel()
    // A cancelled touch or a lost focus (a palm, the notification shade) keeps the laser's trail.
    pointerLight?.takeIf { it.drawing }?.finish()
    stopGesture()
    clearMultiTap()
    clearHover()
    lastTapTime = 0L
    button.cancel()
    sheet.invalidate()
  }

  fun reset() {
    cancel()
    pointerLight?.cancel()
    sheet.writing.reset()
    clearSelection()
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
    /** N6b · Tempo massimo per un tocco rapido con 2 o 3 dita (Annulla/Ripeti). */
    const val MULTI_TAP_MS = 320L
    /** N6b · Zoom alternato dal doppio tocco col dito (100% ↔ 175%). */
    const val DOUBLE_TAP_ZOOM = 1.75
    /** L1/L2 · Oltre un pollice di impronta non è un dito ma il palmo della mano. */
    const val PALM_DP = 160f
    /** M3 · Un tocco fermo della penna su una maniglia (col suo tremolio) sta sotto questa soglia. */
    const val STYLUS_SLOP_DP = 4f
    const val LASSO_DASH_FRAMES = 8
    const val LASSO_STEP_MS = 45L
    val TAP_TOOLS = setOf(EditorTool.PEN, EditorTool.HIGHLIGHTER, EditorTool.ERASER, EditorTool.LASSO)
  }
}

package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.OverScroller
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.input.SheetTransform
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * N1 · Lo scorrimento della nota oltre il dito: l'inerzia dopo un lancio (lo `OverScroller` della piattaforma, la sua
 * curva di frenata: niente molle scritte qui), la barra di scorrimento delle note lunghe, la rotellina del mouse e i tasti
 * Pag↑/Pag↓/Inizio/Fine.
 *
 * La barra compare mentre la nota scorre e sparisce poco dopo; si prende col dito o col mouse (mai con la penna, che sul
 * bordo destro sta scrivendo) su 48 dp di larghezza e almeno 48 dp di lunghezza, e trascinarla porta la nota fin dove
 * arriva la barra: dall'inizio alla fine in un solo trascinamento.
 */
internal class SheetScroll(private val sheet: NotebookSheet) {
  private val scroller = OverScroller(sheet.context)
  private val config = ViewConfiguration.get(sheet.context)
  private var lastX = 0
  private var lastY = 0
  private var flinging = false
  private val step = Runnable { advance() }
  private val fade = Runnable { sheet.invalidate() }
  private var shownUntil = 0L
  private var grabbed = false
  private var pointer = -1
  private var grabOffset = 0f
  private var fingerStart: SheetTransform? = null
  private var fingerLast: SheetTransform? = null
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val drawn = RectF()

  /** Il colore della barra, dal tema dell'app: il foglio non ne sceglie uno suo. */
  var color: Int = Color.argb(140, 0, 0, 0)
    set(value) {
      if (field == value) return
      field = value
      sheet.invalidate()
    }

  /** U02 · Modalità mancini: sposta la barra di scorrimento sul bordo sinistro del foglio. */
  var leftSide: Boolean = false
    set(value) {
      if (field == value) return
      field = value
      sheet.invalidate()
    }

  val dragging: Boolean get() = grabbed

  private fun dp(value: Float) = sheet.resources.displayMetrics.density * value

  /** La nota è lunga abbastanza da meritare una barra: più di [LONG] schermate. */
  private fun long(view: SheetTransform) = view.sheetHeight * view.scale > view.viewport.heightPx * LONG

  /** Il bersaglio della barra (48 dp di larghezza, almeno 48 di lunghezza), o `null` se la nota è corta. */
  fun thumb(): RectF? {
    val view = sheet.transform ?: return null
    if (!long(view) || sheet.width <= 0) return null
    val content = view.sheetHeight * view.scale
    val viewport = view.viewport.heightPx
    val length = max(dp(TOUCH_DP).toDouble(), viewport * viewport / content).coerceAtMost(viewport)
    val travel = content - viewport
    val offset = (view.viewport.topPx - view.origin.y).coerceIn(0.0, travel)
    val top = view.viewport.topPx + (viewport - length) * (if (travel > 0) offset / travel else 0.0)
    val left = if (leftSide) 0f else sheet.width.toFloat() - dp(TOUCH_DP)
    return RectF(left, top.toFloat(), left + dp(TOUCH_DP), (top + length).toFloat())
  }

  private val visible: Boolean get() = grabbed || SystemClock.uptimeMillis() < shownUntil

  /** La nota si è mossa: la barra si fa vedere, e sparisce dopo un po' di quiete. */
  fun shown() = shown(redraw = true)

  private fun shown(redraw: Boolean) {
    val view = sheet.transform ?: return
    if (!long(view)) return
    shownUntil = SystemClock.uptimeMillis() + SHOWN_MS
    sheet.removeCallbacks(fade)
    sheet.postDelayed(fade, SHOWN_MS + 16)
    if (redraw) sheet.invalidate()
  }

  /**
   * Le dita e il mouse sulla barra visibile la prendono. Segue solo il puntatore che l'ha afferrata; se arriva una
   * penna lascia subito la barra e l'evento passa al foglio (M4). Restituisce `true` se l'evento è della barra.
   */
  fun touch(event: MotionEvent): Boolean {
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        // Un nuovo gesto può riusare l'id del dito precedente anche se non è arrivato CANCEL.
        if (grabbed) release()
        val tool = event.getToolType(0)
        if (tool != MotionEvent.TOOL_TYPE_FINGER && tool != MotionEvent.TOOL_TYPE_MOUSE) return false
        if (!visible) return false
        val thumb = thumb() ?: return false
        if (!thumb.contains(event.getX(0), event.getY(0))) return false
        stop()
        sheet.listening.onPan()
        grabbed = true
        pointer = event.getPointerId(0)
        if (tool == MotionEvent.TOOL_TYPE_FINGER) {
          fingerStart = sheet.transform
          fingerLast = fingerStart
        }
        grabOffset = event.getY(0) - thumb.top
        sheet.updateInteracting()
        sheet.invalidate()
        return true
      }
      MotionEvent.ACTION_POINTER_DOWN -> {
        if (!grabbed) return false
        if (event.isStylus(event.actionIndex)) {
          release()
          return false
        }
        return true
      }
      MotionEvent.ACTION_MOVE -> {
        if (!grabbed) return false
        val index = event.findPointerIndex(pointer)
        if (index < 0) release() else drag(event.getY(index))
        return true
      }
      MotionEvent.ACTION_POINTER_UP -> {
        if (!grabbed) return false
        val index = event.actionIndex
        if (event.getPointerId(index) == pointer) {
          if (event.flags and MotionEvent.FLAG_CANCELED == 0) drag(event.getY(index))
          release()
        }
        return true
      }
      MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
        if (!grabbed) return false
        if (event.actionMasked == MotionEvent.ACTION_UP && event.flags and MotionEvent.FLAG_CANCELED == 0) {
          event.findPointerIndex(pointer).takeIf { it >= 0 }?.let { drag(event.getY(it)) }
        }
        release()
        return true
      }
    }
    return false
  }

  // La barra ha tolto il contatto al foglio. Restituisce la carta prima che venga collocata la punta.
  fun checkHand(event: MotionEvent) {
    val start = fingerStart ?: return
    if (start === fingerLast || event.actionMasked == MotionEvent.ACTION_DOWN || sheet.transform !== fingerLast) return
    val owner = event.findPointerIndex(pointer)
    if (owner < 0) return
    // Ogni CANCEL ha questo segno, anche quello di una finestra che cambia: da solo non dice che era una mano.
    val canceled = event.flags and MotionEvent.FLAG_CANCELED != 0 && event.actionMasked != MotionEvent.ACTION_CANCEL && event.actionIndex == owner
    // La mano si appoggia un attimo prima della punta, e può non essersi ancora allargata. Un dito che tiene la barra da più tempo ha portato
    // la carta dove la si sta guardando: tornare indietro adesso metterebbe la punta nel posto sbagliato.
    val pen = event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && event.isStylus(event.actionIndex) &&
      event.eventTime - event.downTime < HAND_MS
    if (canceled || pen || event.isPalm(owner, dp(PALM_DP))) sheet.display(start, fromScroll = true)
  }

  private fun release() {
    if (!grabbed) return
    grabbed = false
    pointer = -1
    fingerStart = null
    fingerLast = null
    sheet.updateInteracting()
    shown()
    sheet.onScrollSettled()
  }

  private fun drag(y: Float) {
    val view = sheet.transform ?: return
    val thumb = thumb() ?: return
    val viewport = view.viewport.heightPx
    val content = view.sheetHeight * view.scale
    val range = viewport - thumb.height()
    if (range <= 0) return
    val top = (y - grabOffset - view.viewport.topPx).coerceIn(0.0, range)
    val offset = top / range * (content - viewport)
    val target = view.viewport.topPx - offset
    val next = view.panBy(0.0, target - view.origin.y)
    if (next.origin == view.origin) return
    if (fingerStart != null) {
      // Un salto esplicito sostituisce la posizione da cui si può tornare indietro.
      if (view !== fingerLast) fingerStart = view
      fingerLast = next
    }
    moveTo(view, next)
  }

  fun moveTo(view: SheetTransform, next: SheetTransform): Boolean {
    if (next === view || next.origin == view.origin && next.scale == view.scale) return false
    shown(redraw = false)
    sheet.display(next, fromScroll = true)
    return true
  }

  /**
   * Il lancio del dito: la carta continua nel verso delle dita e frena con la curva della piattaforma, fino al bordo.
   * Le velocità sono in pixel al secondo, nel verso del dito.
   */
  fun fling(velocityX: Float, velocityY: Float) {
    val view = sheet.transform ?: return
    stop()
    val limit = config.scaledMaximumFlingVelocity.toFloat()
    val vx = velocityX.coerceIn(-limit, limit)
    val vy = velocityY.coerceIn(-limit, limit)
    if (hypot(vx, vy) < config.scaledMinimumFlingVelocity) return
    // Le posizioni dell'OverScroller sono spostamenti dell'origine da qui: i bordi sono quelli del foglio.
    val (minX, maxX) = range(view.origin.x, view.viewport.leftPx, view.viewport.widthPx, view.sheetWidth * view.scale)
    val (minY, maxY) = range(view.origin.y, view.viewport.topPx, view.viewport.heightPx, view.sheetHeight * view.scale)
    if (minX == maxX && minY == maxY) return
    lastX = 0
    lastY = 0
    scroller.fling(0, 0, if (minX == maxX) 0 else vx.roundToInt(), if (minY == maxY) 0 else vy.roundToInt(),
      minX, maxX, minY, maxY)
    flinging = true
    sheet.updateInteracting()
    sheet.postOnAnimation(step)
  }

  private fun range(origin: Double, start: Double, size: Double, extent: Double): Pair<Int, Int> {
    if (extent <= size) return 0 to 0
    val low = start + size - extent - origin
    val high = start - origin
    return low.roundToInt().coerceAtMost(0) to high.roundToInt().coerceAtLeast(0)
  }

  private fun advance() {
    if (!flinging) return
    val view = sheet.transform
    if (view == null || !scroller.computeScrollOffset()) {
      flinging = false
      sheet.updateInteracting()
      sheet.onScrollSettled()
      return
    }
    val dx = scroller.currX - lastX
    val dy = scroller.currY - lastY
    lastX = scroller.currX
    lastY = scroller.currY
    if (dx != 0 || dy != 0) {
      val next = view.panBy(dx.toDouble(), dy.toDouble())
      // Al bordo la carta si ferma con il lancio: niente rimbalzi.
      if (!moveTo(view, next)) {
        stop()
        return
      }
      // I callback di display possono aver già interrotto il lancio.
      if (!flinging) return
    }
    if (scroller.isFinished) {
      flinging = false
      sheet.updateInteracting()
      sheet.onScrollSettled()
    } else sheet.postOnAnimation(step)
  }

  /** Un dito che tocca, uno zoom o un'altra nota fermano il lancio dove si trova. */
  fun stop() {
    if (!flinging) return
    cancelFling()
    sheet.updateInteracting()
    sheet.onScrollSettled()
  }

  private fun cancelFling() {
    flinging = false
    scroller.forceFinished(true)
    sheet.removeCallbacks(step)
  }

  val moving: Boolean get() = flinging

  /** La rotellina scorre (in orizzontale con Maiusc o con la rotellina laterale); con Ctrl ingrandisce attorno al puntatore. */
  fun wheel(event: MotionEvent): Boolean {
    if (event.actionMasked != MotionEvent.ACTION_SCROLL || !event.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) return false
    val view = sheet.transform ?: return false
    var vertical = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
    var horizontal = event.getAxisValue(MotionEvent.AXIS_HSCROLL)
    if (vertical == 0f && horizontal == 0f) return false
    sheet.listening.onPan()
    if (event.metaState and KeyEvent.META_CTRL_ON != 0) {
      reset()
      if (vertical == 0f) return true
      val focus = ScreenPoint(event.x.toDouble(), event.y.toDouble())
      val next = view.zoomBy(ZOOM_STEP.pow(vertical.toDouble()), focus)
      if (next !== view) sheet.display(next, fromScroll = true)
      return true
    }
    stop()
    if (event.metaState and KeyEvent.META_SHIFT_ON != 0 && horizontal == 0f) {
      horizontal = -vertical
      vertical = 0f
    }
    moveTo(view, view.panBy(-horizontal * config.scaledHorizontalScrollFactor.toDouble(),
      vertical * config.scaledVerticalScrollFactor.toDouble()))
    return true
  }

  /** Pag↓ e Pag↑ di quasi uno schermo (resta una riga di quello di prima), Inizio e Fine fino ai bordi. */
  fun key(keyCode: Int): Boolean {
    val view = sheet.transform ?: return false
    val page = view.viewport.heightPx * PAGE
    val dy = when (keyCode) {
      KeyEvent.KEYCODE_PAGE_DOWN -> -page
      KeyEvent.KEYCODE_PAGE_UP -> page
      KeyEvent.KEYCODE_MOVE_HOME -> view.sheetHeight * view.scale
      KeyEvent.KEYCODE_MOVE_END -> -view.sheetHeight * view.scale
      else -> return false
    }
    stop()
    sheet.listening.onPan()
    moveTo(view, view.panBy(0.0, dy))
    return true
  }

  /** Per TalkBack: avanti e indietro di quasi uno schermo. `false` al bordo. */
  fun page(forward: Boolean): Boolean {
    val view = sheet.transform ?: return false
    stop()
    sheet.listening.onPan()
    val dy = view.viewport.heightPx * PAGE
    return moveTo(view, view.panBy(0.0, if (forward) -dy else dy))
  }

  /** Quanto si può ancora scorrere, per le azioni di TalkBack. */
  fun canScroll(forward: Boolean): Boolean {
    val view = sheet.transform ?: return false
    val content = view.sheetHeight * view.scale
    val viewport = view.viewport.heightPx
    if (content <= viewport + .5) return false
    return if (forward) view.origin.y + content > view.viewport.topPx + viewport + .5
      else view.origin.y < view.viewport.topPx - .5
  }

  fun draw(canvas: Canvas) {
    if (!visible) return
    val thumb = thumb() ?: return
    // Sottile a riposo, più larga quando si tiene: il bersaglio resta sempre di 48 dp.
    val width = dp(if (grabbed) GRABBED_DP else BAR_DP)
    val inset = dp(INSET_DP)
    if (leftSide) {
      drawn.set(thumb.left + inset, thumb.top + inset, thumb.left + inset + width, thumb.bottom - inset)
    } else {
      drawn.set(thumb.right - inset - width, thumb.top + inset, thumb.right - inset, thumb.bottom - inset)
    }
    paint.color = color
    val radius = width / 2
    canvas.drawRoundRect(drawn, radius, radius, paint)
  }

  /** La vecchia vista non è più valida. Non chiamare onScrollSettled: avvierebbe il prefetch su quella vista. */
  fun reset() {
    if (!flinging && !grabbed && shownUntil == 0L) return
    val redraw = visible
    if (flinging) cancelFling()
    grabbed = false
    pointer = -1
    fingerStart = null
    fingerLast = null
    grabOffset = 0f
    shownUntil = 0L
    sheet.removeCallbacks(fade)
    sheet.updateInteracting()
    if (redraw) sheet.invalidate()
  }

  private companion object {
    const val TOUCH_DP = 48f
    const val BAR_DP = 5f
    const val GRABBED_DP = 9f
    const val INSET_DP = 3f
    const val SHOWN_MS = 1500L
    const val HAND_MS = 400L
    /** Una nota con più di due schermate ha la barra. */
    const val LONG = 2.0
    /** Pag↓ lascia in vista un decimo dello schermo di prima. */
    const val PAGE = .9
    const val ZOOM_STEP = 1.1
  }
}

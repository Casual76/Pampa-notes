package dev.pampa.pampanotes.quaderno.tools

import android.os.Build
import android.view.ViewConfiguration
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.fluid.FluidFloatingCapsuleDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidFloatingCapsulePlacement
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContainer
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContentAnchor
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContentTransition
import dev.antigravity.fluidengine.ui.fluid.FluidGlassNested
import dev.antigravity.fluidengine.ui.fluid.FluidMetrics
import dev.antigravity.fluidengine.ui.fluid.FluidMotion
import dev.antigravity.fluidengine.ui.fluid.GlassDefaults
import dev.antigravity.fluidengine.ui.fluid.LocalFluidIconSize
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.currentGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.fluidCapsuleInsets
import dev.antigravity.fluidengine.ui.fluid.fluidGlassContentAnchor
import dev.antigravity.fluidengine.ui.fluid.fluidGlassId
import dev.antigravity.fluidengine.ui.fluid.fluidGlassPanel
import dev.antigravity.fluidengine.ui.fluid.fluidGlassTouchShield
import dev.antigravity.fluidengine.ui.fluid.fluidNotificationAvoidance
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassNamespace
import kotlinx.coroutines.delay

internal enum class DockKind { Tools, Formatting, Selection, Printed, Eyedropper, Reading }

/** Quello che la capsula in fondo al foglio porta adesso. Due volti dello stesso [kind] sono lo stesso, aggiornato. */
internal class DockFace(
  val kind: DockKind,
  /** Il nome che TalkBack dice quando la capsula cambia; nullo se la pagina lo annuncia già per conto suo. */
  val label: String?,
  val leading: (@Composable RowScope.() -> Unit)? = null,
  val trailing: (@Composable RowScope.() -> Unit)? = null,
  val content: @Composable RowScope.() -> Unit,
)

private val LocalDockChanging = compositionLocalOf { false }

/** A second tap in the same place after the controls change belongs to the old button.
 * This also applies when reduced motion removes the transition. */
private class DockTouches {
  var origin = Offset.Zero
  var previous: DockKind? = null
  var point = Offset.Zero
  var released = 0L
  var pressing = false
}

/** Kept outside the icon layers which the engine retires after a content transition. */
private class DockFocus {
  val target = FocusRequester()
  var active = false
  var redirected = false

  fun enterFromOldRow() {
    redirected = true
    target.requestFocus()
  }
}

/** Guard only direct edits. Keyboard and accessibility actions remain available. */
@Composable
internal fun Modifier.guardDockEdit(): Modifier {
  val changing by rememberUpdatedState(LocalDockChanging.current)
  return pointerInput(Unit) {
    awaitEachGesture {
      val press = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
      if (changing) press.consume()
    }
  }
}

/** Lo spazio di due capsule, una sopra l'altra. */
private val DockRoom = FluidFloatingCapsuleDefaults.Height * 2 + FluidMetrics.GlassSpacing

/**
 * Quello che sta in fondo al foglio: una capsula che cambia larghezza e comandi con [face] e, quando c'è posto per due,
 * quella di [below] sotto di lei. Sono due pezzi dello stesso piano di vetro dell'engine: la seconda si stacca dalla
 * prima, che intanto sale a farle posto, e andandosene ci rientra. Un volto nullo se ne va come ogni vetro dell'engine.
 *
 * I volti sono lambda perché lo stato dei singoli dock (un pannello aperto, un lavoro in corso) ricomponga le capsule e
 * non la pagina che le contiene.
 */
@Composable
internal fun DockCapsule(
  modifier: Modifier = Modifier,
  below: @Composable () -> DockFace? = { null },
  overSheet: (@Composable BoxScope.() -> Unit)? = null,
  face: @Composable () -> DockFace?,
) {
  // Fuori dal piano: i pannelli che un dock apre non sono pezzi del suo vetro.
  val above = face()
  val under = below()
  val names = rememberFluidGlassNamespace()
  var height by remember { mutableIntStateOf(0) }
  // Quando la seconda capsula nasce o rientra il layout ha già spostato gli strumenti, ma il piano li mostra ancora dov'erano:
  // un tocco andrebbe al comando che sta lì nel layout, non a quello che si vede. Per quel viaggio le capsule non rispondono.
  val two = if (under != null) 1 else 0
  val turns = remember { intArrayOf(0, two) }
  if (turns[1] != two) {
    turns[0]++
    turns[1] = two
  }
  val turn = turns[0]
  var rested by remember { mutableIntStateOf(turn) }
  val reduced = LocalFluidMotionPolicy.current.reducedMotion
  val travels = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !reduced
  LaunchedEffect(turn) {
    // L'orologio del piano: con le animazioni rallentate dalle opzioni sviluppatore anche il viaggio dura di più.
    val scale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    if (travels) delay((FluidMotion.PlaneReleaseMillis * scale).toLong())
    rested = turn
  }
  // The R38 content transition also runs on systems without the moving plane.
  val kind = above?.kind
  val visit = remember(kind) { Any() }
  val first = remember { visit }
  var shown by remember { mutableStateOf(kind) }
  // Even a quick return can be a new selection with a different target.
  var changing by remember(visit) {
    mutableStateOf(visit !== first && (kind != shown || kind == DockKind.Selection))
  }
  LaunchedEffect(kind, travels, reduced) {
    val scale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    if (changing && !reduced && scale > 0f) {
      val swap = FluidMotion.PlaneContextMillis / 2
      val duration = if (travels) FluidMotion.PlaneResizeMillis else FluidMotion.PlaneContextMillis
      repeat(2) { withFrameNanos { } }
      delay((swap * scale).toLong())
      shown = kind
      delay(((duration - swap) * scale).toLong())
      withFrameNanos { }
    }
    shown = kind
    changing = false
  }
  val context = LocalContext.current
  val slop = remember(context) { ViewConfiguration.get(context).scaledDoubleTapSlop }
  val touches = remember { DockTouches() }
  val activeKind by rememberUpdatedState(kind)
  // Keep the modifier mounted when the transition ends. Removing an ancestor pointer handler
  // would also cancel a valid press already in progress on a tool or a scrollable row.
  val watch = Modifier.onGloballyPositioned { touches.origin = it.positionInRoot() }.pointerInput(touches, slop) {
    awaitEachGesture {
      val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
      val source = activeKind
      val location = touches.origin + down.position
      val repeated = touches.previous != null && source != touches.previous &&
        down.uptimeMillis - touches.released in 0..viewConfiguration.doubleTapTimeoutMillis &&
        (location - touches.point).getDistance() < slop
      if (repeated) down.consume()
      shown = source
      touches.pressing = true
      try {
        do {
          val event = awaitPointerEvent(PointerEventPass.Initial)
        } while (event.changes.any { it.pressed })
      } finally {
        touches.pressing = false
      }
      if (!repeated) {
        touches.previous = source
        touches.point = location
        touches.released = currentEvent.changes.maxOf { it.uptimeMillis }
      }
    }
  }
  CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
    val room = modifier
      .fluidCapsuleInsets(FluidFloatingCapsulePlacement.ReplacingTabBar, avoidKeyboard = true)
      // Keep space for two faces, but report only the occupied height to the page.
      .layout { measurable, constraints ->
        val plane = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
        val taken = constraints.constrainHeight(height)
        layout(plane.width, taken) { plane.place(0, taken - plane.height) }
      }
    val controls: @Composable () -> Unit = {
      Box(Modifier.fillMaxWidth().heightIn(min = DockRoom), contentAlignment = Alignment.BottomCenter) {
        Box {
          Column(
            modifier = Modifier.onSizeChanged { height = it.height },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
          ) {
            if (above != null) CompositionLocalProvider(
              LocalDockChanging provides (!reduced && changing),
            ) {
              DockGlass(above, watch.fluidGlassId("dock", names), touches)
            }
            if (under != null) DockGlass(under, Modifier.fluidGlassId("below", names))
          }
          if (turn != rested) Spacer(Modifier.matchParentSize().pointerInput(Unit) {
            awaitEachGesture { awaitFirstDown(requireUnconsumed = false).consume() }
          })
        }
      }
    }
    // The full-size plane stays mounted. A wheel opened from the dock
    // starts on its rim and can return to it without moving the sheet.
    if (overSheet == null) {
      FluidGlassContainer(room.fluidGlassTouchShield()) { controls() }
    } else {
      FluidGlassContainer(Modifier.fillMaxSize().fluidGlassTouchShield()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
          Box(room) { controls() }
          overSheet()
        }
      }
    }
  }
}

/** Una capsula del piano, fatta come `FluidFloatingCapsule`, che però ha un piano suo e non può nascere da un'altra. */
@Composable
private fun DockGlass(face: DockFace, id: Modifier, touches: DockTouches? = null) {
  Row(
    modifier = Modifier
      .heightIn(min = FluidFloatingCapsuleDefaults.Height)
      .fluidNotificationAvoidance()
      // Un tocco fra due comandi non arriva al foglio.
      .pointerInput(Unit) { detectTapGestures { } }
      .then(id)
      .fluidGlassContentAnchor(FluidGlassContentAnchor.Start)
      .fluidGlassPanel(currentGlassBackdrop(), GlassDefaults.floatingTint(), FluidCapsuleShape)
      .padding(FluidFloatingCapsuleDefaults.ContentPadding)
      .semantics {
        isTraversalGroup = true
        if (face.label != null) paneTitle = face.label
      },
    verticalAlignment = Alignment.CenterVertically,
  ) {
    FluidGlassNested {
      CompositionLocalProvider(LocalFluidIconSize provides FluidMetrics.CapsuleIconSize) { DockContent(face, touches) }
    }
  }
}

/** Chi esce si sfoca mentre chi entra si fa nitido, e la capsula prende subito la misura di chi entra. */
@Composable
private fun DockContent(shown: DockFace, touches: DockTouches?) {
  var width by remember { mutableIntStateOf(0) }
  // Tornando a un volto che sta ancora uscendo, l'engine ne apre uno strato nuovo: di due uguali vale l'ultimo.
  val changes = remember { intArrayOf(0) }
  val latest = remember(shown.kind) { ++changes[0] }
  val focus = remember(shown.kind) { DockFocus() }
  // The transient content layers detach the focused control as they settle. With
  // keyboard navigation keep the engine's glass motion and switch just the icons at once.
  val policy = LocalFluidMotionPolicy.current
  val input = LocalInputModeManager.current
  // Changing input mode during a transition must not replace the target of an active press or Tab.
  val keyboard = remember(shown.kind, input.inputMode) {
    input.inputMode == InputMode.Keyboard && touches?.pressing != true && (!focus.active || focus.redirected)
  }
  val restore = remember(shown.kind, keyboard) { keyboard && focus.active && focus.redirected }
  LaunchedEffect(shown.kind, keyboard) { if (restore) focus.target.requestFocus() }
  val icons = if (keyboard) policy.copy(durationScale = 0f) else policy
  CompositionLocalProvider(LocalFluidMotionPolicy provides icons) {
    FluidGlassContentTransition(
      targetState = shown,
      key = { it.kind },
      contentAlignment = Alignment.CenterStart,
      // Il cambio tiene insieme i due contenuti: senza, il più largo terrebbe aperta la capsula finché non è sparito.
      modifier = Modifier.layout { measurable, constraints ->
        val both = measurable.measure(constraints)
        layout(minOf(width, both.width), both.height) { both.placeRelative(0, 0) }
      },
    ) { face ->
      val arriving = remember(face.kind) { latest } == latest
      val current by rememberUpdatedState(arriving)
      // An overlay can shield a new press, but an existing press still owns its original hit path.
      // Keep this handler on that path so a release during the outgoing transition cancels the click.
      Box(Modifier.onPreviewKeyEvent {
        !current && (it.key == Key.Enter || it.key == Key.NumPadEnter ||
          it.key == Key.DirectionCenter || it.key == Key.Spacebar)
      }.pointerInput(Unit) {
        awaitPointerEventScope {
          while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (!current) event.changes.forEach { it.consume() }
          }
        }
      }, contentAlignment = Alignment.CenterStart) {
        Row(
          modifier = if (arriving) Modifier.focusRequester(focus.target).onFocusChanged { focus.active = it.hasFocus }.focusGroup().layout { measurable, constraints ->
            val row = measurable.measure(constraints)
            width = row.width
            layout(row.width, row.height) { row.place(0, 0) }
          } else Modifier.focusProperties {
            onEnter = { focus.enterFromOldRow() }
          }.focusGroup().clearAndSetSemantics { hideFromAccessibility() },
          horizontalArrangement = Arrangement.spacedBy(FluidFloatingCapsuleDefaults.Spacing),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          face.leading?.invoke(this)
          face.content(this)
          face.trailing?.invoke(this)
        }
        // I comandi che se ne vanno sono ancora a schermo per un istante, ma parlano di uno stato che non c'è più.
        if (!arriving) Spacer(Modifier.matchParentSize().pointerInput(Unit) {
          awaitEachGesture { awaitFirstDown(requireUnconsumed = false).consume() }
        })
      }
    }
  }
}

package dev.pampa.pampanotes.quaderno.editor

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.ui.focus.onFocusChanged
import androidx.core.app.MultiWindowModeChangedInfo
import androidx.core.util.Consumer
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.quaderno.tools.InkSymbols
import dev.pampa.pampanotes.quaderno.tools.NotebookToolPanel
import dev.pampa.pampanotes.quaderno.tools.ToolAnchor

internal enum class WorkspacePanel { Insert, Options }

internal class NoteCommand(val label: Int, val icon: ImageVector, val apply: () -> Unit)

/** Keep immersive system UI scoped to this note and restore each bar independently. */
@Composable
internal fun FullScreenBars(enabled: Boolean) {
  if (!enabled) return
  val activity = LocalActivity.current ?: return
  val window = activity.window ?: return
  var inMultiWindow by remember(activity) { mutableStateOf(activity.isInMultiWindowMode) }
  DisposableEffect(activity) {
    inMultiWindow = activity.isInMultiWindowMode
    val component = activity as? ComponentActivity
    val listener = Consumer<MultiWindowModeChangedInfo> { info ->
      inMultiWindow = info.isInMultiWindowMode
    }
    component?.addOnMultiWindowModeChangedListener(listener)
    onDispose {
      component?.removeOnMultiWindowModeChangedListener(listener)
    }
  }
  if (inMultiWindow) return
  LifecycleResumeEffect(window, activity) {
    if (activity.isInMultiWindowMode) {
      inMultiWindow = true
      return@LifecycleResumeEffect onPauseOrDispose { }
    }
    val decor = window.decorView
    val insets = ViewCompat.getRootWindowInsets(decor)
    val controls = WindowCompat.getInsetsController(window, decor)
    val previousBehavior = controls.systemBarsBehavior
    val status = WindowInsetsCompat.Type.statusBars()
    val nav = WindowInsetsCompat.Type.navigationBars()
    val restore = (if (insets?.isVisible(status) == false) 0 else status) or
      (if (insets?.isVisible(nav) == false) 0 else nav)
    controls.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    controls.hide(status or nav)
    onPauseOrDispose {
      controls.systemBarsBehavior = previousBehavior
      if (restore != 0) controls.show(restore)
    }
  }
}

@Composable
internal fun NoteHeader(
  info: NoteInfo,
  namespace: FluidGlassNamespace,
  wide: Boolean,
  reading: Boolean,
  back: () -> Unit,
  rename: (String) -> Unit,
  review: () -> Unit,
  aria: () -> Unit,
  voice: (() -> Unit)?,
  toggleReading: () -> Unit,
  fullScreen: () -> Unit,
  menu: (WorkspacePanel) -> Unit,
  /** D55 · ⇄: le altre note aperte di recente, senza passare dalla biblioteca. */
  switch: (() -> Unit)? = null,
  onRenaming: (Boolean) -> Unit = {},
) {
  // Tutta la riga sta nel contenitore, che così resta fermo: un tasto in più nasce dal vicino, uno in meno ci rientra.
  val glass = rememberFluidGlassNamespace()
  fun id(name: String) = Modifier.fluidGlassId(name, glass)
  FluidGlassContainer(Modifier.fillMaxWidth()) {
    Row(Modifier.fillMaxWidth().padding(horizontal = if (wide) 12.dp else 2.dp),
      verticalAlignment = Alignment.CenterVertically) {
      FluidBarAction(FluidIcons.ArrowBack, stringResource(R.string.qn_back), back, id("back"))
      val title = stringResource(R.string.qn_title)
      val baseField = Modifier.weight(1f).padding(horizontal = FluidMetrics.GlassSpacing)
      val style = (if (wide) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium).copy(
        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
      if (reading) {
        // T16 · In lettura TalkBack deve pronunciare il vero titolo della nota (senza sovrascriverlo con "Titolo").
        Text(
          text = info.title.ifEmpty { stringResource(R.string.note_untitled) },
          modifier = baseField.semantics { heading() },
          style = style,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      } else {
        val interactions = remember { MutableInteractionSource() }
        val writing by interactions.collectIsFocusedAsState()
        DisposableEffect(Unit) { onDispose { onRenaming(false) } }
        var typed by remember { mutableStateOf(TextFieldValue(info.title)) }
        var last by remember(info.title) { mutableStateOf(info.title) }
        // The dots begin from the first letter. The field under them goes back there too, or a touch would land on another word.
        LaunchedEffect(writing) { if (!writing) typed = typed.copy(selection = TextRange.Zero) }
        BasicTextField(
          value = typed.copy(text = info.title),
          onValueChange = {
            typed = it
            if (it.text != last) {
              last = it.text
              rename(it.text.replace('\n', ' '))
            }
          },
          // At once: the keyboard comes right after, and in landscape this bar would go away with the field in it.
          modifier = baseField.onFocusChanged { onRenaming(it.isFocused) }.semantics { contentDescription = title }, singleLine = true,
          cursorBrush = SolidColor(MaterialTheme.colorScheme.primary), textStyle = style, interactionSource = interactions,
          decorationBox = { content ->
            if (info.title.isEmpty()) Text(stringResource(R.string.note_untitled),
              style = style, color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1, overflow = TextOverflow.Ellipsis)
            // A field cuts a long title in the middle of a letter. While nobody writes it, it ends with dots instead.
            else if (!writing) Text(info.title, Modifier.clearAndSetSemantics { testTag = "note-title" }, style = style,
              maxLines = 1, overflow = TextOverflow.Ellipsis)
            Box(Modifier.alpha(if (writing) 1f else 0f)) { content() }
          },
        )
      }
      if (info.conversion != null && wide) {
        FluidBarAction(FluidIcons.Info, stringResource(R.string.qn_converted), review, id("info"))
      }
      FluidBarAction(FluidIcons.AutoAwesome, stringResource(R.string.qn_aria_open), aria, id("aria"))
      if (voice != null) FluidBarAction(FluidIcons.GraphicEq, stringResource(R.string.qn_voice), voice, id("voice"))
      if (wide) FluidBarAction(if (reading) FluidIcons.Edit else FluidIcons.MenuBook,
        stringResource(if (reading) R.string.qn_reading_leave else R.string.qn_reading), toggleReading, id("reading"))
      // Su uno schermo stretto «Inserisci» diventa «Modifica» mentre si legge: lo stesso tasto, un'altra icona.
      if (!wide || !reading) ToolAnchor(WorkspacePanel.Insert, namespace) {
        FluidBarAction(if (reading) FluidIcons.Edit else FluidIcons.Add,
          stringResource(if (reading) R.string.qn_reading_leave else R.string.qn_insert),
          { if (reading) toggleReading() else menu(WorkspacePanel.Insert) }, id("insert"))
      }
      if (wide) FluidBarAction(InkSymbols.expand, stringResource(R.string.qn_fullscreen), fullScreen, id("fullscreen"))
      if (switch != null) FluidBarAction(FluidIcons.SwapHoriz, stringResource(R.string.qnav_switch), switch, id("switch"))
      ToolAnchor(WorkspacePanel.Options, namespace) {
        FluidBarAction(FluidIcons.MoreVert, stringResource(R.string.qn_options), { menu(WorkspacePanel.Options) }, id("options"))
      }
    }
  }
}

/** A schermo intero restano due tasti. Il contenitore è sempre montato: compaiono per lente, non di colpo. */
@Composable
internal fun FocusActions(visible: Boolean, voice: (() -> Unit)?, leave: () -> Unit, atStart: Boolean, modifier: Modifier = Modifier) {
  val glass = rememberFluidGlassNamespace()
  FluidGlassContainer(modifier.fillMaxWidth()) {
    if (visible) Row(Modifier.fillMaxWidth().padding(horizontal = FluidMetrics.GroupSpacing, vertical = 2.dp),
      horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing, if (atStart) Alignment.Start else Alignment.End)) {
      if (voice != null) FluidBarAction(FluidIcons.GraphicEq, stringResource(R.string.qn_voice), voice,
        Modifier.fluidGlassId("voice", glass))
      FluidBarAction(InkSymbols.collapse, stringResource(R.string.qn_fullscreen_leave), leave,
        Modifier.fluidGlassId("leave", glass))
    }
  }
}

@Composable
internal fun WorkspaceMenu(
  menu: WorkspacePanel?,
  namespace: FluidGlassNamespace,
  close: () -> Unit,
  actions: () -> List<List<NoteCommand>>,
) {
  val source = remember(menu, namespace) { menu?.let { FluidTransitionSource(it, namespace) } }
  val title = stringResource(if (menu == WorkspacePanel.Insert) R.string.qn_insert else R.string.qn_options)
  val icon = if (menu == WorkspacePanel.Insert) FluidIcons.Add else FluidIcons.MoreVert
  NotebookToolPanel(menu != null, source, title, close, icon = icon) {
    for (group in actions()) if (group.isNotEmpty()) FluidListGroup {
      group.forEachIndexed { index, command ->
        if (index != 0) FluidListDivider()
        FluidListRow(
          title = stringResource(command.label), subtitle = "", leadingTile = false,
          leading = { FluidIcon(command.icon, null) },
          onClick = {
            close()
            command.apply()
          },
        )
      }
    }
  }
}

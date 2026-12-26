package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Matrix
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.ink.SelectionEdits
import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.Paper
import dev.pampa.pampanotes.core.quaderno.text.visibleTextColor
import dev.pampa.pampanotes.quaderno.ink.NotebookInkRenderer
import dev.pampa.pampanotes.quaderno.tools.DockFace
import dev.pampa.pampanotes.quaderno.tools.DockKind
import dev.pampa.pampanotes.quaderno.tools.guardDockEdit
import dev.pampa.pampanotes.quaderno.tools.penStyles
import dev.pampa.pampanotes.quaderno.tools.sizeText
import dev.pampa.pampanotes.quaderno.tools.sliderKeys
import kotlin.math.hypot
import kotlin.math.roundToInt

/** I comandi di ciò che è selezionato, nella capsula in fondo al foglio. */
@Composable
internal fun selectionDock(
  note: NotebookDocument,
  page: NotePage,
  selected: Set<String>,
  frame: RectF?,
  bitmap: AssetBitmap,
  dark: Boolean,
  onChange: (Set<String>, NotePage) -> Unit,
  onFailure: (Int) -> Unit,
  dismiss: () -> Unit,
  work: SelectionWork = remember { SelectionWork() },
  onTransfer: ((Set<String>, String, Boolean) -> Unit)? = null,
  /** N1 · Copia (`false`) o taglia (`true`) negli appunti dei tratti. */
  onCopy: ((Boolean) -> Unit)? = null,
  /** N6 · Condivide la selezione corrente come immagine PNG in chiaro verso altre app (nascosto se bloccata). */
  onShare: (() -> Unit)? = null,
  /** N6b · Colori recenti condivisi col selettore colore della selezione. */
  recents: FluidRecentColors = rememberFluidRecentColors(),
  /** Lotto E (D12) · Riascolta la registrazione dal primo tratto selezionato collegato a un'ancora audio. */
  onListen: ((AudioAnchor) -> Unit)? = null,
  draft: LassoDraft = remember(page.id, selected) { LassoDraft(page, selected) },
): DockFace = key(page.id, selected) {
  val scope = rememberCoroutineScope()
  var adjusting by draft::adjustment
  val working = work.busy
  val counts = remember(page, selected) {
    page.strokes.count { it.id in selected } to page.images.count { !it.locked && it.id in selected }
  }
  val linkedAnchor = remember(note.recordings, page, selected) {
    val partOrder = HashMap<String, Int>()
    var idx = 0
    for (rec in note.recordings) {
      for (part in rec.parts) partOrder[part.id] = idx++
    }
    page.strokes.asSequence()
      .filter { it.id in selected }
      .mapNotNull { it.audio }
      .filter { it.partId in partOrder }
      .minWithOrNull(compareBy<AudioAnchor>({ partOrder[it.partId] ?: Int.MAX_VALUE }, { it.startMs }))
  }
  val description = stringResource(R.string.qn_selected_objects, counts.first, counts.second)

  fun submit(edit: (Set<String>) -> NotePage?) {
    if (working) return
    adjusting = null
    work.submit(scope, selected, edit) { requested, next ->
      if (next != null) onChange(requested, next) else onFailure(R.string.qn_selection_limit)
    }
  }

  val options = adjusting
  if (options != null && frame != null) SelectionOptions(page, selected, frame, bitmap, dark, description, recents,
    draft = options, dismiss = { adjusting = null },
    apply = { size, angle, rgb, strokeWidth, brush ->
      submit { requested -> SelectionEdits.adjust(page, requested, size, angle, rgb, strokeWidth, brush) }
    })

  DockFace(
    kind = DockKind.Selection,
    label = description,
    trailing = {
      FluidCapsuleAction(FluidIcons.Close, stringResource(R.string.qn_clear_selection), dismiss)
    },
  ) {
    // La capsula compone questi comandi fuori da selectionDock: il pannello aperto e lo scorrimento sono di questa
    // selezione, e con un'altra ricominciano.
    key(page.id, selected) {
      // T16 · Scorrimento orizzontale come NotebookToolDock/FormattingDock: 9 azioni non vengono mai tagliate su 360 dp,
      // mentre «Chiudi selezione» resta fisso nel trailing per l'uscita a un tocco.
      Row(
        modifier = Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        val grip = FluidPressGrip.YieldsToScroll
        FluidCapsuleAction(FluidIcons.RotateRight, stringResource(R.string.qn_transform_selection), {
          adjusting = SelectionAdjustment()
        }, enabled = !working && frame != null, grip = grip)
        if (onCopy != null) {
          FluidCapsuleAction(FluidIcons.ContentCopy, stringResource(R.string.qn_copy_selection), { onCopy(false) },
            enabled = !working, grip = grip)
          FluidCapsuleAction(FluidIcons.ContentCut, stringResource(R.string.qn_cut_selection), { onCopy(true) },
            modifier = Modifier.guardDockEdit(), enabled = !working, grip = grip)
        }
        if (onShare != null) {
          FluidCapsuleAction(FluidIcons.Share, stringResource(R.string.qn6_share_selection), onShare,
            enabled = !working, grip = grip)
        }
        if (onListen != null && linkedAnchor != null) {
          FluidCapsuleAction(FluidIcons.PlayArrow, stringResource(R.string.qlottoe_selection_listen), {
            onListen(linkedAnchor)
          }, enabled = !working, grip = grip)
        }
        FluidCapsuleAction(FluidIcons.Add, stringResource(R.string.qn_duplicate), {
          submit { requested -> SelectionEdits.duplicateIn(note, page, requested) }
        }, modifier = Modifier.guardDockEdit(), enabled = !working, grip = grip)
        if (onTransfer != null && note.paginated && note.pages.size > 1 && selected.isNotEmpty()) {
          key(note.info.id) { PageTransferPanel(note.pages, page.id, selected, work, onTransfer) }
        }
        FluidCapsuleAction(FluidIcons.Delete, stringResource(R.string.qn_delete), {
          onChange(selected, page.copy(strokes = page.strokes.filterNot { it.id in selected },
            images = page.images.filterNot { it.id in selected && !it.locked }))
        }, destructive = true, modifier = Modifier.guardDockEdit(), enabled = !working, grip = grip)
      }
    }
  }
}

@Composable
internal fun SelectionOptions(
  page: NotePage,
  ids: Set<String>,
  frame: RectF,
  bitmap: AssetBitmap,
  dark: Boolean,
  description: String,
  recents: FluidRecentColors,
  dismiss: () -> Unit,
  apply: (Float, Float, Int?, Float?, Brush?) -> Unit,
  draft: SelectionAdjustment = remember { SelectionAdjustment() },
) {
  var size by draft::size
  var angle by draft::angle
  var tint by draft::tint
  var widthOverride by draft::widthOverride
  var brushOverride by draft::brushOverride
  val label = stringResource(R.string.qn_transform_selection)
  val sample = remember(page, ids) {
    NotePage(width = page.width, height = page.height, paper = Paper.PLAIN,
      strokes = page.strokes.filter { it.id in ids },
      images = page.images.filter { it.id in ids && !it.locked })
  }
  val editableInk = remember(sample) { sample.strokes.filter { it.brush != Brush.TAPE } }
  val editablePens = remember(sample) { sample.strokes.filter { it.brush != Brush.TAPE && it.brush != Brush.HIGHLIGHTER } }
  FluidGlassSheet(visible = true, onDismissRequest = dismiss, paneTitle = label) {
    FluidSheetScaffold(
      title = label,
      actions = {
        FluidButton(stringResource(R.string.qn_apply), { apply(size / 100f, angle, tint, widthOverride, brushOverride) },
          enabled = size != 100f || angle != 0f || tint != null || widthOverride != null || brushOverride != null,
          fillWidth = true)
      },
    ) {
      SelectionPreview(sample, frame, bitmap, dark, size / 100f, angle, tint, widthOverride, brushOverride, description)
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center) {
        FluidCapsuleAction(FluidIcons.ExpandMore, stringResource(R.string.qn_smaller), {
          size = (size - 10).coerceAtLeast(25f)
        }, enabled = size > 25f)
        FluidCapsuleAction(FluidIcons.ExpandLess, stringResource(R.string.qn_larger), {
          size = (size + 10).coerceAtMost(200f)
        }, enabled = size < 200f)
        FluidCapsuleAction(FluidIcons.RotateRight, stringResource(R.string.qn_rotate), {
          angle = if (angle > 90) angle - 270 else angle + 90
        })
        FluidCapsuleAction(FluidIcons.History, stringResource(R.string.qn_selection_original), {
          size = 100f
          angle = 0f
          tint = null
          widthOverride = null
          brushOverride = null
        })
      }
      FluidSliderRow(stringResource(R.string.qn_selection_size), size,
        { size = it.roundToInt().toFloat() }, Modifier.sliderKeys(size, 25f..200f, 5f) { size = it.roundToInt().toFloat() },
        valueRange = 25f..200f, valueLabel = "${size.roundToInt()}%",
        snapValues = listOf(50f, 100f, 150f))
      FluidSliderRow(stringResource(R.string.qn_selection_angle), angle,
        { angle = it.roundToInt().toFloat() },
        Modifier.testTag("qselection:angle").sliderKeys(angle, -180f..180f, 5f) { angle = it.roundToInt().toFloat() },
        valueRange = -180f..180f, valueLabel = "${angle.roundToInt()}°",
        snapValues = listOf(-90f, -45f, 0f, 45f, 90f))
      editableInk.firstOrNull()?.let { firstInk ->
        val maxWidth = maxOf(if (editableInk.all { it.brush == Brush.HIGHLIGHTER }) 48f else 24f, firstInk.width)
        val shownWidth = (widthOverride ?: firstInk.width).coerceIn(1f, maxWidth)
        FluidSliderRow(
          title = stringResource(R.string.qn6b_selection_thickness),
          value = shownWidth,
          onValueChange = { widthOverride = ((it * 2f).roundToInt() / 2f).coerceIn(1f, maxWidth) },
          modifier = Modifier.sliderKeys(shownWidth, 1f..maxWidth, .5f) { widthOverride = it },
          valueRange = 1f..maxWidth,
          valueLabel = sizeText(shownWidth),
        )
      }
      if (editablePens.isNotEmpty()) {
        val currentBrush = brushOverride ?: editablePens.map { it.brush }.distinct().singleOrNull()
        val scheme = MaterialTheme.colorScheme
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            text = stringResource(R.string.qn6b_selection_brush),
            style = MaterialTheme.typography.labelLarge,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
          )
          Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
          ) {
            for ((brush, labelRes) in penStyles) {
              val isSelected = currentBrush == brush
              val brushLabel = stringResource(labelRes)
              Box(
                modifier = Modifier
                  .heightIn(min = FluidMetrics.TouchTarget)
                  .clip(FluidCapsuleShape)
                  .background(if (isSelected) scheme.primaryContainer else scheme.surfaceContainerHigh)
                  .semantics { selected = isSelected }
                  .fluidPressable(
                    onClick = { brushOverride = brush },
                    role = Role.RadioButton,
                    focusShape = FluidCapsuleShape,
                    grip = FluidPressGrip.YieldsToScroll,
                  )
                  .padding(horizontal = 14.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
              ) {
                Text(
                  text = brushLabel,
                  style = MaterialTheme.typography.labelLarge,
                  color = if (isSelected) scheme.onPrimaryContainer else scheme.onSurface,
                )
              }
            }
          }
        }
      }
      // MEDIUM-4 · In selezioni miste (penna + nastro), usa il primo tratto non-nastro come colore di riferimento così
      // da non mostrare invertito (bianco) un nastro nero.
      val colorReference = editableInk.firstOrNull() ?: sample.strokes.firstOrNull()
      colorReference?.let { first ->
        // M4 · I nastri studio non invertono mai bianco/nero in modalità scura (`NotebookInkRenderer.displayColor`).
        val invertForDark = dark && editableInk.isNotEmpty()
        val display = visibleTextColor(tint ?: first.color, invertForDark) or 0xff000000.toInt()
        FluidColorRow(title = stringResource(R.string.qn_selection_ink), color = Color(display),
          supportsOpacity = false, recents = recents, onColorChange = { tint = visibleTextColor(it.toArgb(), invertForDark) })
      }
      FluidButton(stringResource(R.string.qn_cancel), dismiss, style = FluidButtonStyle.Plain, fillWidth = true)
    }
  }
}

@Composable
private fun SelectionPreview(
  sample: NotePage,
  frame: RectF,
  bitmap: AssetBitmap,
  dark: Boolean,
  scale: Float,
  angle: Float,
  tint: Int?,
  widthOverride: Float?,
  brushOverride: Brush?,
  description: String,
) {
  val paper = remember { PaperRenderer() }
  val ink = remember { NotebookInkRenderer() }
  DisposableEffect(ink) { onDispose { ink.clear() } }
  val strokes = remember(sample, tint, widthOverride, brushOverride, scale) {
    if (tint == null && widthOverride == null && brushOverride == null) sample.strokes else sample.strokes.map { stroke ->
      val nextColor = if (tint == null) stroke.color else (stroke.color and 0xff000000.toInt()) or (tint and 0xffffff)
      // MEDIUM #9 · Compensazione per graphicsLayer(scale) così l'anteprima mostra lo spessore finale reale di adjust().
      val nextWidth = if (widthOverride != null && stroke.brush != Brush.TAPE) {
        (widthOverride / scale.coerceAtLeast(0.01f)).coerceIn(0.01f, 1024f)
      } else stroke.width
      val nextBrush = if (brushOverride != null && stroke.brush != Brush.TAPE && stroke.brush != Brush.HIGHLIGHTER) {
        brushOverride
      } else stroke.brush
      stroke.copy(color = nextColor, width = nextWidth, brush = nextBrush)
    }
  }
  val shape = ContinuousCornerShape(FluidRadius.Control)
  Box(
    Modifier
      .fillMaxWidth()
      .height(FluidFloatingCapsuleDefaults.Height * 2.5f)
      .background(if (dark) Color.Black else Color.White, shape)
      .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f), shape.fluidClipShape)
      .fluidClip(shape),
  ) {
    Canvas(Modifier.matchParentSize().semantics { contentDescription = description }.graphicsLayer {
      scaleX = scale
      scaleY = scale
      rotationZ = angle
    }) {
      val fit = .49f * size.minDimension / hypot(frame.width(), frame.height()).coerceAtLeast(.01f)
      val matrix = Matrix().apply {
        setScale(fit, fit)
        postTranslate(center.x - frame.centerX() * fit, center.y - frame.centerY() * fit)
      }
      val native = drawContext.canvas.nativeCanvas
      paper.draw(native, sample, matrix, dark, bitmap)
      ink.draw(native, strokes, matrix, dark)
    }
  }
}

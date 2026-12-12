package dev.pampa.pampanotes.quaderno.migration

import androidx.compose.ui.graphics.toArgb
import dev.antigravity.fluidengine.ink.FluidInkSheet
import dev.antigravity.fluidengine.ink.FluidInkStroke
import dev.antigravity.fluidengine.ink.FluidInkTool
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.Crop
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import kotlin.math.roundToInt

/** Only the verified, unmarked base goes here. On any mismatch the caller keeps the flat rendering alone. */
internal fun legacyInkPages(
  pages: List<NotePage>,
  strokes: List<FluidInkStroke>,
  checkCancelled: () -> Unit = {},
): List<NotePage>? {
  checkCancelled()
  if (pages.size !in 1..NotebookDocument.MAX_PAGES || strokes.isEmpty()) return null

  // Bound both the R36 drawing and the editable PN copy before allocating sample buffers.
  val heap = Runtime.getRuntime().maxMemory()
  if (strokes.size > minOf(100_000L, NotebookDocument.MAX_STROKES.toLong(), heap / 2048)) return null
  var remaining = minOf(1_000_000L, NotebookDocument.MAX_POINTS.toLong(), heap / 128)
  for (stroke in strokes) {
    checkCancelled()
    val count = stroke.points.size
    if (count !in 1..InkPoints.MAX_POINTS || count > remaining) return null
    remaining -= count
  }

  val layout = legacyLayout(pages, checkCancelled) ?: return null
  for (stroke in strokes) {
    checkCancelled()
    if (stroke.size !in 0.01f..1024f || !stroke.color.colorSpace.isSrgb) return null
    val brush = stroke.tool.quadernoBrush() ?: return null

    // The first sample identifies the only candidate. Every sample must fit that same page.
    val hit = layout.binarySearchBy(stroke.points.y(0)) { it.top }
    val frame = layout.getOrNull(if (hit >= 0) hit else -hit - 2) ?: return null
    val points = stroke.localPoints(frame, checkCancelled) ?: return null
    frame.ink.add(PenStroke(brush = brush, color = stroke.color.toArgb(), width = stroke.size, points = points))
  }
  return layout.map {
    checkCancelled()
    if (it.ink.isEmpty()) it.page else it.page.copy(strokes = it.ink)
  }
}

/** The Quaderno brush for an R36 inking tool. Any other tool has no editable counterpart. */
internal fun FluidInkTool.quadernoBrush(): Brush? = when (this) {
  FluidInkTool.Pen -> Brush.FOUNTAIN
  FluidInkTool.Highlighter -> Brush.HIGHLIGHTER
  FluidInkTool.Pencil -> Brush.PENCIL
  FluidInkTool.Monoline -> Brush.MONOLINE
  else -> null
}

private class InkPage(val page: NotePage, val left: Float, val top: Float) {
  val ink = mutableListOf<PenStroke>()
}

private fun legacyLayout(pages: List<NotePage>, checkCancelled: () -> Unit): List<InkPage>? {
  val pdf = pages.first().pdf?.asset
  if (pdf == null && (pages.size != 1 || !pages.first().isSketchOrPhoto())) return null
  var widest = 0f
  for ((index, page) in pages.withIndex()) {
    checkCancelled()
    if (page.width !in 1f..100_000f || page.height !in 1f..10_000_000f || page.strokes.isNotEmpty()) return null
    if (pdf != null && (page.pdf?.asset != pdf || page.pdf?.index != index || page.images.isNotEmpty())) return null
    widest = maxOf(widest, page.width)
  }

  // Match FluidInkSheet.pdfLayout, including the order of the Float additions.
  var top = 0f
  return pages.mapIndexed { index, page ->
    checkCancelled()
    val left = (widest - page.width) / 2f
    val bottom = top + page.height
    val next = top + (page.height + FluidInkSheet.PdfPageGap)
    if (left + page.width - left != page.width || bottom - top != page.height) return null
    if (index < pages.lastIndex && next - bottom != FluidInkSheet.PdfPageGap) return null
    InkPage(page, left, top).also { top = next }
  }
}

private fun NotePage.isSketchOrPhoto(): Boolean {
  if (images.isEmpty()) return width == 595f && height == 842f
  val photo = images.singleOrNull() ?: return false
  return photo.left == 0f && photo.top == 0f && photo.width == width && photo.height == height && height <= 100_000f &&
    photo.rotation == 0f && photo.crop == Crop()
}

private fun FluidInkStroke.localPoints(frame: InkPage, checkCancelled: () -> Unit): InkPoints? {
  // FluidInkStroke.bounds uses R36's internal InkGeometry.MaxSizeGain (2.5).
  // Check its margin locally in Double so a large PDF offset cannot round away an overhang.
  val radius = size * 0.5 * 2.5
  val right = frame.page.width - radius
  val bottom = frame.page.height - radius
  val result = InkPoints.Builder(points.size)
  var previousTime = 0f
  for (i in 0 until points.size) {
    if (i % 1024 == 0) checkCancelled()
    val x = points.x(i) - frame.left
    val y = points.y(i) - frame.top
    val time = points.time(i)
    if (x < radius || x > right || y < radius || y > bottom || !time.isFinite() || time < previousTime) return null
    previousTime = time
    // Let PN enforce its exact time and optional sensor ranges. Never clamp or skip a sample.
    try {
      result.add(x, y, time.roundToInt(),
        if (points.hasPressure) points.pressure(i) else null,
        if (points.hasTilt) points.tilt(i) else null,
        if (points.hasOrientation) points.orientation(i) else null)
    } catch (_: IllegalArgumentException) {
      return null
    }
  }
  return result.build()
}

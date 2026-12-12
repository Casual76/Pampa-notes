package dev.pampa.pampanotes.quaderno.migration

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.net.Uri
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.createBitmap
import androidx.exifinterface.media.ExifInterface
import dev.antigravity.fluidengine.ink.FluidInkExport
import dev.antigravity.fluidengine.ink.FluidInkExportResult
import dev.antigravity.fluidengine.ink.FluidInkInput
import dev.antigravity.fluidengine.ink.FluidInkPoints
import dev.antigravity.fluidengine.ink.FluidInkPointsBuilder
import dev.antigravity.fluidengine.ink.FluidInkSheet
import dev.antigravity.fluidengine.ink.FluidInkStroke
import dev.antigravity.fluidengine.ink.FluidInkTool
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.quaderno.ink.NotebookInkRenderer
import dev.pampa.pampanotes.quaderno.media.NotebookImages
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Re-use the old export path to check the association. An equal size alone proves nothing about the pixels. */
internal suspend fun matchesLegacySurface(
  context: Context, flat: Asset, page: NotePage, base: LegacyBlob?, strokes: List<FluidInkStroke>,
  checkpoint: () -> Unit,
): Boolean {
  val width = page.width.toInt()
  val height = page.height.toInt()
  val pixels = if (base == null) 1190L * 1684 else width.toLong() * height
  // Leave room for R36, the PN points and the source decoder, even on a small Android heap.
  if (pixels > minOf(16_000_000L, Runtime.getRuntime().maxMemory() / 32)) return false
  val out = DigestSink(flat, checkpoint)
  checkpoint()
  val rendered = out.rethrowingStop {
    reencode(context, flat, page, base, strokes, out) ?: return false
  }
  checkpoint()
  return rendered.mimeType == flat.mime && out.matches()
}

private suspend fun reencode(
  context: Context, flat: Asset, page: NotePage, base: LegacyBlob?, strokes: List<FluidInkStroke>, out: OutputStream,
): FluidInkExportResult? {
  val width = page.width.toInt()
  val height = page.height.toInt()
  return if (base == null) {
    if (flat.mime != "image/png") return null
    FluidInkExport.drawing(strokes, out, Size(595f, 842f), 2f, Color.White, cropToContent = false,
      format = Bitmap.CompressFormat.PNG)
  } else {
    val format = when (flat.mime) {
      "image/png" -> Bitmap.CompressFormat.PNG
      "image/jpeg" -> Bitmap.CompressFormat.JPEG
      else -> return null
    }
    val thumb = NotebookImages.bitmap(base.file, base.asset.mime, 64)
    try {
      val sheet = FluidInkSheet.image(thumb.asImageBitmap(), IntSize(width, height),
        Uri.fromFile(base.file), base.asset.mime)
      FluidInkExport.image(context, sheet, strokes, out, format,
        if (format == Bitmap.CompressFormat.JPEG) 92 else 100)
    } finally { thumb.recycle() }
  }
}

private class DigestSink(private val expected: Asset, private val checkpoint: () -> Unit) : OutputStream() {
  private val digest = MessageDigest.getInstance("SHA-256")
  private var size = 0L
  private val one = ByteArray(1)

  // Bitmap.compress calls back through JNI, which clears a pending exception and only reports failure. Without this
  // a cancellation or revocation would come back as a failed encode, and that as a mismatch.
  private var stop: Throwable? = null

  inline fun <T> rethrowingStop(export: () -> T): T {
    val result = try {
      export()
    } catch (failure: Throwable) {
      stop?.let { if (it !== failure) it.addSuppressed(failure); throw it }
      throw failure
    }
    stop?.let { throw it }
    return result
  }

  override fun write(b: Int) {
    one[0] = b.toByte()
    write(one)
  }

  override fun write(b: ByteArray, off: Int, len: Int) {
    stop?.let { throw it }
    try {
      checkpoint()
    } catch (signal: Throwable) {
      stop = signal
      throw signal
    }
    size += len
    if (size > NotebookImages.MAX_BYTES) throw IOException("Excessive preview size")
    digest.update(b, off, len)
  }

  fun matches() = size == expected.bytes && digest.digest().toHexString() == expected.sha256
}

internal fun File.unrotatedLegacyPhoto(): Boolean {
  val exif = ExifInterface(this)
  val direction = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
  // Untagged PNGs report UNDEFINED. Neither source path rotates them.
  return direction == ExifInterface.ORIENTATION_NORMAL || direction == ExifInterface.ORIENTATION_UNDEFINED
}

/** R36 drew in input order. Quaderno paints highlighter ink before other strokes. */
internal fun mayReorderHighlight(strokes: List<FluidInkStroke>, checkpoint: () -> Unit): Boolean {
  var left = Float.POSITIVE_INFINITY
  var top = Float.POSITIVE_INFINITY
  var right = Float.NEGATIVE_INFINITY
  var bottom = Float.NEGATIVE_INFINITY
  for (stroke in strokes) {
    checkpoint()
    val b = stroke.bounds
    if (stroke.tool == FluidInkTool.Highlighter) {
      if (b.left < right && b.right > left && b.top < bottom && b.bottom > top) return true
    } else {
      left = minOf(left, b.left)
      top = minOf(top, b.top)
      right = maxOf(right, b.right)
      bottom = maxOf(bottom, b.bottom)
    }
  }
  return false
}

/**
 * Colour: most distance tolerated between the premultiplied centre pixels of the same probe in R36 and in Quaderno,
 * per channel out of 255. It absorbs the rounding of a PNG round trip and of a layer alpha against a paint alpha (±1
 * each), and stays well under the gaps the two renderers really have: an opaque pencil is alpha 219 in R36 (×0.86) and
 * 193 in Quaderno (×0.76), 26 apart, and Quaderno lowers an opaque highlighter to 96, which R36's fallback paints solid.
 */
internal const val LEGACY_STYLE_TOLERANCE = 4

/**
 * Opacity also has to match relative to R36's own: within 5% of its alpha, or one step for rounding. Without this a
 * faint pencil (alpha 34 in R36, 30 in Quaderno) would pass the absolute tolerance while painted 12% lighter.
 */
internal const val LEGACY_ALPHA_RATIO = 0.05f

/**
 * Geometry: most coverage tolerated where the two renderers disagree, pixel by pixel, relative to the coverage of R36's
 * probe (`Σ|old − new| / Σ old`, each normalised by its own centre so opacity is left to the colour check). The same
 * outline differs by well under 1% (anti-aliasing, tessellation). Quaderno's slanted nib misses about 26% of R36's
 * round pen along one diagonal and adds 11% along the other, and its pencil is about 9% narrower at light pressure.
 */
internal const val LEGACY_AREA_TOLERANCE = 0.04f

/** Four directions, times up to 27 sensor samples per style. Beyond this many probes the drawing is reviewed. */
private const val MAX_PROBES = 256
private const val PROBE_SIZE = 24f
internal const val PROBE_SHEET = 160
private val PROBE_DIRECTIONS = floatArrayOf(0f, 45f, 90f, 135f)

/**
 * What one probe found: the centre colour distance, the centre alpha in each renderer and the relative coverage that
 * differs.
 */
internal class LegacyProbe(val colour: Int, val area: Float, val oldAlpha: Int = 0, val newAlpha: Int = 0) {
  val alike get() = colour <= LEGACY_STYLE_TOLERANCE && area <= LEGACY_AREA_TOLERANCE &&
    abs(newAlpha - oldAlpha) <= maxOf(1f, oldAlpha * LEGACY_ALPHA_RATIO)
}

/** The lowest and highest value of one sensor across the strokes of a style. Empty when they carry none. */
private class SensorRange {
  private var low = Float.POSITIVE_INFINITY
  private var high = Float.NEGATIVE_INFINITY

  fun add(value: Float) {
    low = minOf(low, value)
    high = maxOf(high, value)
  }

  /**
   * Both ends and the middle. Each renderer's gain is monotonic in each sensor, but their ratio need not be: R36's
   * native pencil ramps its width with tilt between 0.4 and 1.2 rad, Quaderno's follows a sine.
   */
  fun samples(): List<Float?> = if (low > high) listOf(null) else listOf(low, (low + high) / 2f, high).distinct()
}

private data class StyleKey(
  val tool: FluidInkTool, val argb: Int, val input: FluidInkInput,
  val pressure: Boolean, val tilt: Boolean, val orientation: Boolean,
)

private class StyleSensors {
  val pressure = SensorRange()
  val tilt = SensorRange()
  val orientation = SensorRange()
}

/** One probe: a tool, colour and input at [degrees], with constant sensor values. */
internal data class LegacyProbeSpec(
  val tool: FluidInkTool, val argb: Int, val input: FluidInkInput, val degrees: Float,
  val pressure: Float? = null, val tilt: Float? = null, val orientation: Float? = null,
)

/**
 * Every probe the drawing needs: for every tool, colour, input and set of sensors, four directions at the sampled
 * values of each sensor. Null beyond [MAX_PROBES], so the drawing is reviewed rather than probed without end.
 */
internal fun legacyProbePlan(strokes: List<FluidInkStroke>, checkpoint: () -> Unit): List<LegacyProbeSpec>? {
  val styles = linkedMapOf<StyleKey, StyleSensors>()
  for (stroke in strokes) {
    checkpoint()
    val p = stroke.points
    val key = StyleKey(stroke.tool, stroke.color.toArgb(), stroke.input, p.hasPressure, p.hasTilt, p.hasOrientation)
    val sensors = styles.getOrPut(key) { StyleSensors() }
    for (i in 0 until p.size) {
      if (i % 1024 == 0) checkpoint()
      if (p.hasPressure) sensors.pressure.add(p.pressure(i))
      if (p.hasTilt) sensors.tilt.add(p.tilt(i))
      if (p.hasOrientation) sensors.orientation.add(p.orientation(i))
    }
  }
  val probes = styles.values.sumOf { sensors ->
    sensors.pressure.samples().size * sensors.tilt.samples().size * sensors.orientation.samples().size *
      PROBE_DIRECTIONS.size
  }
  if (probes > MAX_PROBES) return null
  val plan = ArrayList<LegacyProbeSpec>(probes)
  for ((key, sensors) in styles) {
    for (pressure in sensors.pressure.samples()) for (tilt in sensors.tilt.samples()) {
      for (orientation in sensors.orientation.samples()) for (degrees in PROBE_DIRECTIONS) {
        plan += LegacyProbeSpec(key.tool, key.argb, key.input, degrees, pressure, tilt, orientation)
      }
    }
  }
  return plan
}

/**
 * Matching R36's saved pixels proves the association, not that the editable copy will look the same. Every probe of
 * [legacyProbePlan] paints the same thick stroke in both renderers on a transparent sheet and compares the
 * premultiplied centre (what the stroke adds over any background) and the covered area (its width). Shape changes
 * along a single stroke, such as a pressure ramp, are not compared: at constant input both renderers already have to
 * agree.
 */
internal suspend fun legacyStylesMatch(
  strokes: List<FluidInkStroke>,
  checkpoint: () -> Unit,
  probe: suspend (LegacyProbeSpec) -> LegacyProbe = ::legacyProbe,
): Boolean {
  var stop: Throwable? = null
  val guarded = {
    try {
      checkpoint()
    } catch (signal: Throwable) {
      stop = signal
      throw signal
    }
  }
  try {
    val plan = legacyProbePlan(strokes, guarded) ?: return false
    for (spec in plan) {
      guarded()
      if (!probe(spec).alike) return false
    }
    return true
  } catch (failure: Exception) {
    // A probe the renderers can't draw proves nothing either way: the drawing is reviewed. A stop is never hidden,
    // including one that arrived while the probe was failing.
    if (failure === stop || failure is CancellationException) throw failure
    guarded()
    return false
  }
}

/** One thick straight probe through the middle of the sheet. */
internal suspend fun legacyProbe(spec: LegacyProbeSpec): LegacyProbe {
  val brush = spec.tool.quadernoBrush() ?: return LegacyProbe(Int.MAX_VALUE, Float.POSITIVE_INFINITY)
  val angle = Math.toRadians(spec.degrees.toDouble())
  val dx = cos(angle).toFloat()
  val dy = sin(angle).toFloat()
  val centre = PROBE_SHEET / 2f
  val old = FluidInkPointsBuilder(5)
  val new = InkPoints.Builder(5)
  for (i in 0..4) {
    val t = (i - 2) * 16f
    val x = centre + t * dx
    val y = centre + t * dy
    old.add(x, y, i * 8f, spec.pressure ?: FluidInkPoints.None, spec.tilt ?: FluidInkPoints.None,
      spec.orientation ?: FluidInkPoints.None)
    new.add(x, y, i * 8, spec.pressure?.coerceIn(0f, 1f), spec.tilt?.coerceIn(0f, 1.571f),
      spec.orientation?.coerceIn(-6.284f, 6.284f))
  }
  val r36 = r36Probe(FluidInkStroke(1L, spec.tool, Color(spec.argb), PROBE_SIZE, old.build(), spec.input))
  val quaderno = quadernoProbe(PenStroke(brush = brush, color = spec.argb, width = PROBE_SIZE, points = new.build()))
  return compareProbes(r36, quaderno)
}

internal fun compareProbes(old: IntArray, new: IntArray): LegacyProbe {
  val middle = (PROBE_SHEET / 2) * PROBE_SHEET + PROBE_SHEET / 2
  fun premultiplied(color: Int, shift: Int): Int {
    val alpha = color ushr 24
    return if (shift == 24) alpha else ((color shr shift and 0xff) * alpha + 127) / 255
  }
  val colour = intArrayOf(24, 16, 8, 0).maxOf { abs(premultiplied(old[middle], it) - premultiplied(new[middle], it)) }
  // Coverage relative to each probe's own centre, so a translucent tool measures its shape and not its opacity.
  val oldFull = old[middle] ushr 24
  val newFull = new[middle] ushr 24
  fun coverage(pixel: Int, full: Int): Float {
    val alpha = pixel ushr 24
    return when {
      alpha == 0 -> 0f
      full == 0 -> Float.POSITIVE_INFINITY
      else -> minOf(1f, alpha.toFloat() / full)
    }
  }
  var covered = 0f
  var differing = 0f
  for (i in old.indices) {
    val before = coverage(old[i], oldFull)
    val after = coverage(new[i], newFull)
    if (before.isInfinite() || after.isInfinite()) return LegacyProbe(colour, Float.POSITIVE_INFINITY, oldFull, newFull)
    covered += before
    differing += abs(before - after)
  }
  val area = when {
    differing == 0f -> 0f
    covered == 0f -> Float.POSITIVE_INFINITY
    else -> differing / covered
  }
  return LegacyProbe(colour, area, oldFull, newFull)
}

private suspend fun r36Probe(probe: FluidInkStroke): IntArray {
  val png = ByteArrayOutputStream()
  FluidInkExport.drawing(listOf(probe), png, Size(PROBE_SHEET.toFloat(), PROBE_SHEET.toFloat()), 1f,
    background = null, format = Bitmap.CompressFormat.PNG)
  val bitmap = BitmapFactory.decodeByteArray(png.toByteArray(), 0, png.size())
    ?: throw IOException("Unreadable R36 probe")
  try {
    if (bitmap.width != PROBE_SHEET || bitmap.height != PROBE_SHEET) throw IOException("Unexpected R36 probe size")
    return bitmap.pixels()
  } finally {
    bitmap.recycle()
  }
}

private fun quadernoProbe(stroke: PenStroke): IntArray {
  val bitmap = createBitmap(PROBE_SHEET, PROBE_SHEET)
  try {
    NotebookInkRenderer().draw(Canvas(bitmap), listOf(stroke), Matrix(), false)
    return bitmap.pixels()
  } finally {
    bitmap.recycle()
  }
}

private fun Bitmap.pixels() = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }

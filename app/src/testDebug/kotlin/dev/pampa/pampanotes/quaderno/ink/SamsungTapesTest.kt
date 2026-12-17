package dev.pampa.pampanotes.quaderno.ink

import android.app.Application
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import dev.pampa.pampanotes.core.quaderno.ink.TapePlacement
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.samsung.SamsungStroke
import dev.pampa.pampanotes.core.quaderno.samsung.SdocxReader
import java.nio.file.Files
import java.nio.file.Paths
import java.util.zip.ZipFile
import kotlin.math.ceil
import kotlin.math.floor
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Solo per il riscontro locale autorizzato di CAMPIONI.md: quanto del percorso resta scoperto nei
 * nastri veri. Senza PAMPA_SDOCX_SAMPLES non parte. Stampa soltanto numeri aggregati e misure
 * geometriche, mai nomi, testi, date o coordinate dell'archivio.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class SamsungTapesTest {
  private class Result(val sweep: Int, val missed: Int, val shortfall: Int, val ms: Double, val contours: Int, val area: Double)

  private fun samples(): List<PenStroke> {
    val directory = System.getenv("PAMPA_SDOCX_SAMPLES")
    assumeTrue(!directory.isNullOrBlank())
    val strokes = ArrayList<PenStroke>()
    val files = Files.newDirectoryStream(Paths.get(directory).toRealPath(), "*.sdocx").use { it.sortedBy { f -> Files.size(f) } }
    for ((f, file) in files.withIndex()) ZipFile(file.toFile()).use { zip ->
      val reader = SdocxReader(zip)
      for (page in 0 until reader.pageCount) reader.readPage(page) { placement ->
        val element = placement.element
        if (element is SamsungStroke && element.x.isNotEmpty()) {
          val points = InkPoints.Builder(element.x.size)
          for (i in element.x.indices) points.add(element.x[i].toFloat(), element.y[i].toFloat(), i)
          val brush = when (element.penName?.substringAfterLast('.')) {
            "TapePen" -> Brush.TAPE
            "Marker3", "Marker4" -> Brush.HIGHLIGHTER
            else -> Brush.FOUNTAIN
          }
          strokes.add(PenStroke("$f-${strokes.size}", brush, TapePalette.LEMON,
            element.size?.coerceIn(.01f, 1024f) ?: 3.5f, points.build()))
        }
      }
    }
    return strokes
  }

  private fun measure(stroke: PenStroke, zoom: Float = 1f): Result {
    val shape = TapeShape()
    val path = Path()
    val start = System.nanoTime()
    shape.build(stroke, path)
    val ms = (System.nanoTime() - start) / 1e6
    val sweep = Path()
    addSquareSweep(stroke.points, listOf(0 until stroke.points.size), stroke.width / 2, sweep)
    val box = RectF().also { sweep.computeBounds(it, true) }
    box.inset(-stroke.width, -stroke.width)
    val left = floor(box.left * zoom)
    val top = floor(box.top * zoom)
    val width = (ceil(box.right * zoom) - left).toInt() + 1
    val height = (ceil(box.bottom * zoom) - top).toInt() + 1
    if (width.toLong() * height > 60_000_000) return Result(0, 0, 0, ms, shape.contours, 1.0)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    fun render(p: Path) = ColdTapeCases.pixels(width, height) { canvas: Canvas ->
      canvas.translate(-left, -top)
      canvas.scale(zoom, zoom)
      canvas.drawPath(p, paint)
    }
    val expected = render(sweep)
    val drawn = render(path)
    // La base allargata, prima di angoli e onde: l'area finale le deve stare vicina.
    val base = Path().also { addSquareSweep(stroke.points, listOf(0 until stroke.points.size),
      stroke.width * (1 + 2 * TapeShape.EXPAND) / 2, it) }
    val wide = render(base)
    var total = 0
    var missed = 0
    var shortfall = 0
    for (i in expected.indices) if (expected[i] ushr 24 != 0) {
      total++
      if (drawn[i] ushr 24 == 0) missed++
      shortfall = maxOf(shortfall, (expected[i] ushr 24) - (drawn[i] ushr 24))
    }
    return Result(total, missed, shortfall, ms, shape.contours,
      drawn.sumOf { (it ushr 24).toLong() }.toDouble() / wide.sumOf { (it ushr 24).toLong() })
  }

  private fun report(label: String, strokes: List<PenStroke>, zoom: Float = 1f) {
    var affected = 0
    var shortfall = 0
    var worst = 0.0
    var least = Double.MAX_VALUE
    var most = 0.0
    val times = ArrayList<Double>()
    for (stroke in strokes) {
      val result = measure(stroke, zoom)
      times.add(result.ms)
      val lost = if (result.sweep == 0) 0.0 else 100.0 * result.missed / result.sweep
      if (result.missed > 0) affected++
      shortfall = maxOf(shortfall, result.shortfall)
      worst = maxOf(worst, lost)
      least = minOf(least, result.area)
      most = maxOf(most, result.area)
    }
    times.sort()
    println("QUADERNO_I %s nastri=%d scoperti=%d peggiore=%.2f%% opacita=-%d/255 area=%.3f..%.3f ms mediana=%.2f p95=%.2f max=%.1f".format(
      label, strokes.size, affected, worst, shortfall, least, most, times[times.size / 2], times[(times.size * 95) / 100], times.last()))
  }

  @Test fun coverageOfRealTapes() {
    val strokes = samples()
    val tapes = strokes.filter { it.brush == Brush.TAPE }
    for (tape in tapes) {
      val result = measure(tape)
      val box = RectF().also { b -> Path().also {
        addSquareSweep(tape.points, listOf(0 until tape.points.size), tape.width / 2, it) }.computeBounds(b, true) }
      println("QUADERNO_I vero w=%.1f punti=%d riquadro=%.0fx%.0f scoperti=%d/%d contorni=%d area=%.3f ms=%.2f".format(
        tape.width, tape.points.size, box.width(), box.height(), result.missed, result.sweep, result.contours, result.area, result.ms))
    }
    report("nastri veri", tapes)
    report("nastri veri zoom=4", tapes, zoom = 4f)
    val markers = strokes.filter { it.brush == Brush.HIGHLIGHTER }
    for (width in listOf(16f, 28f, 40f, 60f)) {
      report("evidenziatori come nastri w=$width", markers.map { it.copy(brush = Brush.TAPE, width = width) })
      report("evidenziatori come nastri w=$width zoom=4", markers.map { it.copy(brush = Brush.TAPE, width = width) }, zoom = 4f)
      report("evidenziatori come nastri w=$width lisciati", markers.map {
        it.copy(brush = Brush.TAPE, width = width, points = TapePlacement.smooth(it.points, width)) })
    }
    val pens = strokes.filter { it.brush == Brush.FOUNTAIN }.filterIndexed { i, _ -> i % 40 == 0 }
    for (width in listOf(16f, 40f)) {
      report("penna 1 su 40 come nastri w=$width", pens.map { it.copy(brush = Brush.TAPE, width = width) })
    }
  }
}

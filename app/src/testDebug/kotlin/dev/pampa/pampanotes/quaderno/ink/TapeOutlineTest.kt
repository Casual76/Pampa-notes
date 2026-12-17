package dev.pampa.pampanotes.quaderno.ink

import android.app.Application
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Il contorno calcolato riempie gli stessi pixel dei quadrati trascinati, qualunque sia il tratto. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class TapeOutlineTest {
  private val stress = System.getenv("PAMPA_QUADERNO_STRESS") == "1"
  private val outline = TapeOutline()

  private fun check(stroke: PenStroke, zoom: Float, label: String = stroke.id) {
    val r = stroke.width / 2
    val tolerance = maxOf(stroke.width * .001f, 1e-3f)
    val path = Path() // WINDING: un buco che girasse come il bordo esterno risulterebbe coperto.
    val pieces = outline.build(stroke.points, r, tolerance, speck = 0f, to = path)
    assertTrue(label, pieces in 1..maxOf(1, stroke.points.size - 1))
    val sweep = Path()
    addSquareSweep(stroke.points, listOf(0 until stroke.points.size), r, sweep)
    val box = RectF().also { sweep.computeBounds(it, true) }
    val own = RectF().also { path.computeBounds(it, true) }
    // La punta del nastro non si accorcia: l'ingombro è lo stesso, a meno della tolleranza.
    for ((a, b) in listOf(box.left to own.left, box.top to own.top, box.right to own.right, box.bottom to own.bottom)) {
      assertEquals("$label ingombro $box $own", a, b, 2 * tolerance + 2 * Math.ulp(abs(a)))
    }
    val left = floor(box.left * zoom) - 2
    val top = floor(box.top * zoom) - 2
    val width = (ceil(box.right * zoom) - left).toInt() + 2
    val height = (ceil(box.bottom * zoom) - top).toInt() + 2
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    fun render(p: Path) = ColdTapeCases.pixels(width, height) { canvas ->
      canvas.translate(-left, -top)
      canvas.scale(zoom, zoom)
      canvas.drawPath(p, paint)
    }
    val expected = render(sweep)
    val drawn = render(path)
    // Dove i bordi di più quadrati cadono nello stesso pixel Skia li somma in modo diverso da un contorno solo, e un
    // filo di luce fra due passaggi vale un quarto di pixel o niente. Un pixel che non torna si riguarda sedici volte
    // più da vicino: lì conta solo la geometria, e il nastro sta fra i quadrati appena più piccoli e appena più grandi.
    // Campioni scartati, tratto, fasce e contorno si semplificano ognuno entro la tolleranza.
    fun squares(radius: Float) = Path().also { addSquareSweep(stroke.points, listOf(0 until stroke.points.size), radius, it) }
    val smaller by lazy { squares(r - 4 * tolerance) }
    val larger by lazy { squares(r + 4 * tolerance) }
    fun near(p: Path, x: Int, y: Int): Double = ColdTapeCases.pixels(16, 16) { canvas ->
      canvas.scale(16f, 16f)
      canvas.translate(-left - x, -top - y)
      canvas.scale(zoom, zoom)
      canvas.drawPath(p, paint)
    }.sumOf { it ushr 24 } / 256.0
    var borders = 0
    var extra = 0.0
    for (y in 1 until height - 1) for (x in 1 until width - 1) {
      val i = y * width + x
      val before = expected[i] ushr 24
      val after = drawn[i] ushr 24
      if (abs(before - after) <= 24) continue
      val uniform = (-1..1).all { dy -> (-1..1).all { dx -> expected[i + dy * width + dx] ushr 24 == before } }
      if (!uniform && borders++ >= 8) continue
      val fill = near(path, x, y)
      val least = near(smaller, x, y) - 8
      assertTrue("$label w=${stroke.width} zoom=$zoom pixel $x,$y: $before → $after, da vicino $fill < $least", fill >= least)
      extra += (fill - near(larger, x, y) - 8).coerceAtLeast(0.0) / 255 / (zoom * zoom)
    }
    // Un varco più piccolo dell'angolo arrotondato può restare coperto, come quelli che il nastro chiude apposta.
    val speck = stroke.width * TapeShape.CORNER * stroke.width * TapeShape.CORNER
    assertTrue("$label w=${stroke.width} zoom=$zoom coperti $extra in più", extra <= speck)
  }

  @Test fun shapesFillWhatTheSquaresSweep() {
    for (stroke in listOf(
      ColdTapeCases.freehand(16f), ColdTapeCases.elbow(), ColdTapeCases.square(), ColdTapeCases.loop(),
      ColdTapeCases.eight(), ColdTapeCases.sine(), ColdTapeCases.bottom(), ColdTapeCases.almostWidth(),
      ColdTapeCases.almostWidth(steps = 8), ColdTapeCases.tape("dot", 1) { 20f to 50f },
      ColdTapeCases.tape("single", 2) { 20f + it to 50f },
      // L'ultimo passo scende di due centesimi: i suoi due bordi alti cadono quasi sulla stessa linea.
      tape("quasi piatto", 37.3f, listOf(160.0 to 30.0, 160.0 to 230.0, 30.0 to 230.02)),
    )) for (sample in listOf(stroke, ColdTapeCases.reversed(stroke))) for (zoom in listOf(1f, 4f)) check(sample, zoom)
  }

  private fun tape(id: String, width: Float, points: List<Pair<Double, Double>>): PenStroke {
    val builder = InkPoints.Builder(points.size)
    for ((i, p) in points.withIndex()) builder.add(p.first.toFloat(), p.second.toFloat(), i)
    return ColdTapeCases.tape(id, 1) { 0f to 0f }.copy(width = width, points = builder.buildOwned())
  }

  private fun random(random: Random, case: Int): PenStroke {
    val width = listOf(2.0, 10.0, 16.0, 37.3, 60.0)[random.nextInt(5)]
    // In cima, al centro e in fondo a una nota lunga, dove un Float vale quattro millesimi.
    val x0 = listOf(0.0, 50.0, 700.0)[random.nextInt(3)] + random.nextDouble()
    val y0 = listOf(0.0, 50.0, 38_000.0)[random.nextInt(3)] + random.nextDouble()
    val size = 1 + random.nextInt(400)
    var x = x0
    var y = y0
    var angle = random.nextDouble() * 2 * PI
    val quantum = if (random.nextBoolean()) 1 / 32.0 else 0.0
    fun snap(v: Double) = if (quantum > 0) Math.round(v / quantum) * quantum else v
    val points = when (case % 8) {
      // Mano: direzione che gira piano, passo che varia, campioni fitti.
      0, 1 -> List(size) {
        angle += random.nextGaussian() * .25
        val step = random.nextDouble() * width / if (case % 8 == 0) 4 else 40
        x += cos(angle) * step
        y += sin(angle) * step
        x to y
      }
      // Scarabocchio avanti e indietro.
      2 -> List(size) { i ->
        x0 + (if (i / 12 % 2 == 0) i % 12 else 12 - i % 12) * width / 4 + random.nextGaussian() * .05 to
          y0 + i * width / 50 + random.nextGaussian() * .05
      }
      // Solo orizzontale o verticale, con ripensamenti.
      3 -> List(size) {
        val step = (random.nextInt(9) - 3) * width / 16
        if (random.nextInt(6) == 0) y += step else x += step
        x to y
      }
      // Pochi segmenti lunghi che si incrociano.
      4 -> List(2 + size % 9) { x0 + random.nextDouble() * 12 * width to y0 + random.nextDouble() * 12 * width }
      // Anelli che si chiudono quasi sopra se stessi.
      5 -> List(size) { i ->
        val t = i * .13
        x0 + cos(t) * width * (1.2 + i * .002) to y0 + sin(t) * width * (1.2 + i * .001)
      }
      // Passi minuscoli mescolati a salti, anche tutti sullo stesso punto.
      6 -> List(size) {
        val step = if (random.nextInt(10) == 0) width else random.nextDouble() * .004
        x += (random.nextDouble() - .5) * step
        y += (random.nextDouble() - .5) * step
        x to y
      }
      // Larghezze quasi esatte: bordi che si toccano senza sovrapporsi.
      else -> List(2 + size % 40) { i ->
        val side = width + listOf(0.0, 1e-5, -1e-5, 1e-3, .03)[random.nextInt(5)]
        x0 + (i / 2 % 2) * 3 * width to y0 + ((i + 1) / 2) * side
      }
    }
    return tape("caso-$case", width.toFloat(), points.map { (a, b) -> snap(a) to snap(b) })
  }

  @Test fun randomStrokesFillWhatTheSquaresSweep() {
    val random = Random(0x1707_2026L)
    val cases = if (stress) 40_000 else 1_600
    repeat(cases) { case ->
      val stroke = random(random, case)
      val box = RectF().also { b -> Path().also {
        addSquareSweep(stroke.points, listOf(0 until stroke.points.size), stroke.width, it) }.computeBounds(b, true) }
      check(stroke, (800 / maxOf(box.width(), box.height())).coerceIn(.5f, 6f))
    }
  }

  @Test(timeout = 60_000) fun aMinuteOfScribblingOverTheSameSpotStaysAffordable() {
    val random = Random(7)
    var x = 300.0
    var y = 300.0
    var angle = 0.0
    val points = List(15_000) {
      angle += random.nextGaussian() * .4
      x = (x + cos(angle) * 3).coerceIn(0.0, 600.0)
      y = (y + sin(angle) * 3).coerceIn(0.0, 600.0)
      x to y
    }
    val stroke = tape("scarabocchio", 16f, points)
    val start = System.nanoTime()
    check(stroke, 1f)
    println("QUADERNO_I scarabocchio punti=${points.size} ms=${(System.nanoTime() - start) / 1_000_000} disegno compreso")
  }
}

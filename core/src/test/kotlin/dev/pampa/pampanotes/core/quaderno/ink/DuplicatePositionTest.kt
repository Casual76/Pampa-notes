package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.*
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

/**
 * D-AI-2 · «Duplica» non mette mai la copia esattamente sopra l'originale quando sulla carta c'è posto. Di serie la copia
 * va di `width / 60` a destra e in basso; contro un bordo, su quell'asse, dall'altra parte; se nessuno dei due versi ha
 * posto per l'intero passo, quello che ne ha di più. L'originale non si muove mai.
 *
 * L'oracolo ([expected]) ricalcola da sé l'ingombro (punti col mezzo spessore, foto col riquadro ruotato, foto bloccate
 * escluse) e il verso atteso, senza passare dal codice di [SelectionEdits].
 */
class DuplicatePositionTest {
  private val audio = AudioAnchor("part", 800, 1700)
  private val asset = Asset("a".repeat(64), 100, "image/png")

  private fun line(id: String, vararg xy: Float, brush: Brush = Brush.FOUNTAIN, width: Float = 3.5f,
    anchor: AudioAnchor? = audio) = PenStroke(id, brush, 0xff2050a0.toInt(), width,
    InkPoints.Builder().apply { for (i in xy.indices step 2) add(xy[i], xy[i + 1], i * 10, .5f + i % 3 * .1f, .2f, .3f) }
      .build(), anchor, storedAttributes = listOf("x-futuro" to "1"))

  private fun photo(id: String, left: Float, top: Float, w: Float = 280f, h: Float = 190f, rotation: Float = 0f,
    locked: Boolean = false) = PageImage(id, asset, left, top, w, h, Crop(.1f, .05f, .9f, .95f), rotation, locked)

  private fun note(vararg pages: NotePage) = NotebookDocument(pages = pages.toList(), paginated = pages.size > 1,
    recordings = listOf(Recording(parts = listOf(RecordingPart("part", Asset("c".repeat(64), 45, "audio/mp4"), 2000)))))

  /** L'ingombro sulla carta di ciò che si copia: [left, top, right, bottom]. */
  private fun frame(page: NotePage, selected: Set<String>): DoubleArray {
    var l = Double.POSITIVE_INFINITY; var t = Double.POSITIVE_INFINITY
    var r = Double.NEGATIVE_INFINITY; var b = Double.NEGATIVE_INFINITY
    for (s in page.strokes) if (s.id in selected) for (i in 0 until s.points.size) {
      val half = maxOf(s.width / 2.0, s.tipRadius(i).toDouble())
      l = minOf(l, s.points.x(i) - half); r = maxOf(r, s.points.x(i) + half)
      t = minOf(t, s.points.y(i) - half); b = maxOf(b, s.points.y(i) + half)
    }
    for (p in page.images) if (!p.locked && p.id in selected) {
      val a = Math.toRadians(p.rotation.toDouble())
      val c = abs(cos(a)); val s = abs(sin(a))
      val cx = p.left + p.width / 2.0; val cy = p.top + p.height / 2.0
      val hx = (c * p.width + s * p.height) / 2.0; val hy = (s * p.width + c * p.height) / 2.0
      l = minOf(l, cx - hx); r = maxOf(r, cx + hx); t = minOf(t, cy - hy); b = maxOf(b, cy + hy)
    }
    return doubleArrayOf(l, t, r, b)
  }

  /** Lo spostamento atteso su un asse, o null se il gruppo non ci sta. */
  private fun axis(first: Double, last: Double, extent: Double, step: Double): Double? {
    if (last - first > extent + 1e-4) return null
    val low = -first
    val high = extent - last
    fun land(d: Double) = if (low > high) low else d.coerceIn(low, high)
    val forward = land(step)
    val backward = land(-step)
    val tol = step / 1000
    return when {
      abs(forward) >= step - tol -> forward
      abs(backward) >= step - tol -> backward
      abs(backward) > abs(forward) + tol -> backward
      else -> forward
    }
  }

  private fun expected(page: NotePage, selected: Set<String>): Pair<Double, Double>? {
    val f = frame(page, selected)
    val step = page.width / 60.0
    val dx = axis(f[0], f[2], page.width.toDouble(), step) ?: return null
    val dy = axis(f[1], f[3], page.height.toDouble(), step) ?: return null
    return dx to dy
  }

  /** Duplica col comando vero e controlla copie, originali e contratti. Restituisce lo spostamento misurato. */
  private fun duplicated(page: NotePage, selected: Set<String>, dx: Double? = null, dy: Double? = null,
    document: NotebookDocument = note(page)): Pair<Double, Double> {
    val result = requireNotNull(SelectionEdits.duplicateIn(document, page, selected))
    val strokes = page.strokes.filter { it.id in selected }
    val images = page.images.filter { !it.locked && it.id in selected }
    assertEquals(page.strokes.size + strokes.size, result.strokes.size)
    assertEquals(page.images.size + images.size, result.images.size)
    page.strokes.forEachIndexed { i, s -> assertSame(s, result.strokes[i]) }
    page.images.forEachIndexed { i, p -> assertSame(p, result.images[i]) }
    assertEquals(page.text, result.text)
    assertEquals(page.copy(strokes = result.strokes, images = result.images, text = result.text), result)
    val ids = page.strokes.map { it.id }.toSet() + page.images.map { it.id }
    var moved: Pair<Double, Double>? = null
    fun same(x: Double, y: Double) {
      val first = moved ?: (x to y).also { moved = it }
      val slack = 1e-3 + 1e-6 * maxOf(abs(page.height.toDouble()), 1.0)
      assertEquals(first.first, x, slack)
      assertEquals(first.second, y, slack)
    }
    strokes.forEachIndexed { k, s ->
      val copy = result.strokes[page.strokes.size + k]
      assertFalse(copy.id in ids)
      assertNull(copy.audio)
      assertEquals(s.copy(id = copy.id, audio = null), copy.copy(points = s.points))
      for (i in 0 until s.points.size) {
        same(copy.points.x(i).toDouble() - s.points.x(i), copy.points.y(i).toDouble() - s.points.y(i))
        assertEquals(s.points.timeMs(i), copy.points.timeMs(i))
        assertEquals(s.points.pressure(i), copy.points.pressure(i))
        assertEquals(s.points.tilt(i), copy.points.tilt(i))
        assertEquals(s.points.orientation(i), copy.points.orientation(i))
      }
    }
    images.forEachIndexed { k, p ->
      val copy = result.images[page.images.size + k]
      assertFalse(copy.id in ids)
      assertEquals(p.copy(id = copy.id), copy.copy(left = p.left, top = p.top))
      same(copy.left.toDouble() - p.left, copy.top.toDouble() - p.top)
    }
    val copies = buildSet {
      for (i in page.strokes.size until result.strokes.size) add(result.strokes[i].id)
      for (i in page.images.size until result.images.size) add(result.images[i].id)
    }
    val landed = frame(result, copies)
    assertTrue("copia fuori dalla carta: ${landed.toList()}",
      landed[0] >= -1e-3 && landed[2] <= page.width + 1e-3 && landed[1] >= -1e-3 && landed[3] <= page.height + 1e-3)
    val m = requireNotNull(moved)
    val oracle = requireNotNull(expected(page, selected))
    assertEquals("Δx contro l'oracolo", oracle.first, m.first, 1e-3)
    assertEquals("Δy contro l'oracolo", oracle.second, m.second, 1e-3)
    if (dx != null) assertEquals("Δx", dx, m.first, 1e-3)
    if (dy != null) assertEquals("Δy", dy, m.second, 1e-3)
    document.copy(pages = document.pages.map { if (it === page) result else it }).validate()
    return m
  }

  // La formula del Lotto AI: E1 ... foto, riquadro 278,5,1080–1020,1270 a metà pagina.
  private fun formula(dx: Float, dy: Float): NotePage {
    val ink = listOf(
      line("E1", 300f + dx, 1100f + dy, 300f + dx, 1180f + dy, width = 3.5f),
      line("eq", 360f + dx, 1140f + dy, 420f + dx, 1140f + dy, brush = Brush.MONOLINE, width = 2f),
      line("sq", 520f + dx, 1090f + dy, 530f + dx, 1100f + dy, brush = Brush.PENCIL, width = 1.5f, anchor = null),
      line("hl", 290f + dx, 1200f + dy, 700f + dx, 1200f + dy, brush = Brush.HIGHLIGHTER, width = 23f, anchor = null),
      line("tape", 300f + dx, 1250f + dy, 600f + dx, 1250f + dy, brush = Brush.TAPE, width = 30f, anchor = null),
    )
    return NotePage(strokes = ink, images = listOf(photo("foto", 740f + dx, 1080f + dy)))
  }

  private val group = setOf("E1", "eq", "sq", "hl", "tape", "foto")

  @Test fun withRoomTheCopyKeepsTheUsualStepRightAndDownAndMatchesTheRawDuplicate() {
    val page = formula(0f, 0f)
    assertEquals(18.0 to 18.0, duplicated(page, group, 18.0, 18.0))
    // Lo stesso contenuto di duplicate(...) grezzo, a meno degli id nuovi.
    val raw = requireNotNull(SelectionEdits.duplicate(page, group))
    val result = requireNotNull(SelectionEdits.duplicateIn(note(page), page, group))
    fun plain(p: NotePage) = p.copy(strokes = p.strokes.map { it.copy(id = "") }, images = p.images.map { it.copy(id = "") })
    assertEquals(plain(raw), plain(result))
  }

  @Test fun inTheBottomRightCornerTheCopyStepsUpAndLeft() {
    // Il caso del registro D-duplica: riquadro fino a (1080, 1528) su 1080×1528. Prima Δ = (0, 0).
    val page = formula(60f, 258f)
    val f = frame(page, group)
    assertEquals(1080.0, f[2], 1e-3)
    assertEquals(1528.0, f[3], 1e-3)
    duplicated(page, group, -18.0, -18.0)
  }

  @Test fun onlyTheBlockedAxisChangesDirection() {
    duplicated(formula(60f, 0f), group, -18.0, 18.0)   // contro il bordo destro
    duplicated(formula(0f, 258f), group, 18.0, -18.0)  // contro il bordo basso
    duplicated(formula(-278.5f, -1080f), group, 18.0, 18.0) // nell'angolo in alto a sinistra resta come sempre
  }

  @Test fun nearlyAgainstTheEdgeTheFullStepOnTheOtherSideBeatsAPartialOne() {
    // 7 unità a destra: prima la copia andava di 7 e si confondeva coi tratti; ora −18.
    duplicated(formula(53f, 0f), group, -18.0, 18.0)
    // Esattamente 18 unità di posto: resta a destra.
    duplicated(formula(42f, 0f), group, 18.0, 18.0)
  }

  @Test fun withoutRoomForAFullStepTheLargerShiftWinsAndTiesStayRightAndDown() {
    // Carta 600 di larghezza: passo 10. Riquadri di 589 con margini (7, 4), (4, 7) e (5,5, 5,5).
    fun bar(left: Float) = NotePage(width = 600f, height = 400f, strokes = listOf(
      line("bar", left + 1f, 100f, left + 588f, 100f, brush = Brush.MONOLINE, width = 2f, anchor = null)))
    duplicated(bar(7f), setOf("bar"), -7.0, 10.0)
    duplicated(bar(4f), setOf("bar"), 7.0, 10.0)
    duplicated(bar(5.5f), setOf("bar"), 5.5, 10.0)
  }

  @Test fun aGroupAsLargeAsTheSheetKeepsTheForcedOverlapOnlyWhereItMust() {
    val wide = NotePage(width = 600f, height = 400f, strokes = listOf(
      line("w", 1f, 200f, 599f, 200f, brush = Brush.MONOLINE, width = 2f, anchor = null)))
    duplicated(wide, setOf("w"), 0.0, 10.0)
    val full = NotePage(width = 600f, height = 400f, images = listOf(photo("p", 0f, 0f, 600f, 400f)))
    duplicated(full, setOf("p"), 0.0, 0.0)
  }

  @Test fun aRotatedPhotoIsPlacedByItsTurnedFrame() {
    // 280×190 a 30°: riquadro sulla carta 337,49×304,54. Il suo lato destro tocca il bordo, quello non ruotato no.
    val turned = photo("p", 0f, 600f, rotation = 30f)
    val c = cos(Math.toRadians(30.0)); val s = sin(Math.toRadians(30.0))
    val half = (c * 280 + s * 190) / 2
    val left = (1080 - half - 140).toFloat()
    val page = NotePage(images = listOf(turned.copy(left = left)))
    assertTrue(left + 280f < 1080f - 18f)
    duplicated(page, setOf("p"), -18.0, 18.0)
    val copy = SelectionEdits.duplicateIn(note(page), page, setOf("p"))!!.images.last()
    assertEquals(30f, copy.rotation)
    assertEquals(turned.crop, copy.crop)
    assertEquals(280f, copy.width)
    assertEquals(190f, copy.height)
  }

  @Test fun lockedPhotosAreNeitherCopiedNorCountedAndThickInkCountsByItsHalfWidth() {
    // La foto bloccata sta sul bordo destro, il gruppo a metà: niente cambia verso per lei.
    val base = formula(0f, 0f)
    val page = base.copy(images = base.images + photo("pin", 900f, 300f, 180f, 100f, locked = true))
    duplicated(page, group + "pin", 18.0, 18.0)
    // L'evidenziatore largo 23 finisce a 11,5 sotto i suoi punti: a 10 dal bordo basso la copia sale.
    val hl = NotePage(strokes = listOf(line("hl", 200f, 1528f - 21.5f, 400f, 1528f - 21.5f, brush = Brush.HIGHLIGHTER,
      width = 23f, anchor = null)))
    duplicated(hl, setOf("hl"), 18.0, -18.0)
  }

  @Test fun theFullPencilTipDeterminesWhichWayThereIsRoom() {
    val bold = PenStroke(id = "p", brush = Brush.PENCIL, width = 20f,
      points = InkPoints.Builder().apply { add(1040f, 300f, 0, 1f, 1.3f, 0f) }.build())
    assertEquals(23.34f, bold.tipRadius(0), .02f)
    duplicated(NotePage(strokes = listOf(bold)), setOf("p"), -18.0, 18.0)
  }

  @Test fun inkAlreadyPastTheEdgeStillGetsAWholeStepAwayFromIt() {
    // P-AI-5: un tratto il cui mezzo spessore sporge di 0,263 oltre il bordo destro.
    val page = NotePage(strokes = listOf(line("p", 900f, 500f, 1080f - 1.75f + .263f, 520f, anchor = null)))
    duplicated(page, setOf("p"), -18.0, 18.0)
  }

  @Test fun onATallContinuousSheetTheBottomIsFarAndTheEndStillFlips() {
    val tall = NotePage(height = 260_000f, strokes = listOf(line("p", 200f, 259_990f, 400f, 259_995f, anchor = null)))
    duplicated(tall, setOf("p"), 18.0, -18.0)
    val middle = NotePage(height = 260_000f, strokes = listOf(line("p", 200f, 32_000f, 400f, 32_010f, anchor = null)))
    duplicated(middle, setOf("p"), 18.0, 18.0)
  }

  @Test fun tooLargeForTheSheetCapacityAndStaleSelectionsAreStillRejected() {
    val page = formula(60f, 258f)
    assertNull(SelectionEdits.duplicateIn(note(page), page, setOf("stale")))
    assertNull(SelectionEdits.duplicateIn(note(page), page, group, maxStrokes = page.strokes.size + 4))
    assertNull(SelectionEdits.duplicateIn(note(page), formula(0f, 0f), group)) // pagina non della nota
    val huge = NotePage(width = 600f, height = 400f, strokes = listOf(line("h", -5f, 100f, 605f, 100f, anchor = null)))
    assertNull(SelectionEdits.duplicateIn(note(huge), huge, setOf("h")))
    assertNotNull(SelectionEdits.duplicateIn(note(page), page, group, maxStrokes = page.strokes.size + 5))
  }

  @Test fun otherPagesAndTheirAnchorsAreUntouched() {
    val other = NotePage(strokes = listOf(line("o", 10f, 10f, 20f, 20f)))
    val page = formula(60f, 258f)
    val document = note(other, page)
    duplicated(page, group, -18.0, -18.0, document)
    assertSame(other, document.pages.first())
  }

  @Test fun theRawDuplicateKeepsItsHistoricalPlusStepEvenInTheCorner() {
    val page = formula(60f, 258f)
    val raw = requireNotNull(SelectionEdits.duplicate(page, group))
    assertEquals(page.strokes.first().points.x(0) + 18f, raw.strokes[page.strokes.size].points.x(0))
    assertEquals(page.strokes.first().points.y(0) + 18f, raw.strokes[page.strokes.size].points.y(0))
    assertEquals(page.images.first().left + 18f, raw.images.last().left)
  }

  @Test fun randomGroupsAlwaysMatchTheOracleAndNeverOverlapWhenThereIsRoom() {
    val random = Random(20261219)
    val sizes = listOf(600f to 800f, 760f to 1080f, 1080f to 764f, 1080f to 1528f, 1528f to 2160f)
    var flipped = 0
    var rejected = 0
    repeat(600) { n ->
      val (w, h) = sizes[random.nextInt(sizes.size)]
      val brushes = Brush.entries
      val strokes = List(random.nextInt(0, 4)) { i ->
        val cx = random.nextDouble(0.0, w.toDouble()).toFloat()
        val cy = random.nextDouble(0.0, h.toDouble()).toFloat()
        val brush = brushes[random.nextInt(brushes.size)]
        val width = if (brush == Brush.HIGHLIGHTER) 23f else if (brush == Brush.TAPE) 30f else random.nextDouble(.5, 8.0).toFloat()
        line("s$i", cx, cy, cx + random.nextInt(-80, 80), cy + random.nextInt(-80, 80), brush = brush, width = width,
          anchor = if (random.nextBoolean()) audio else null)
      }
      val images = List(random.nextInt(if (strokes.isEmpty()) 1 else 0, 3)) { i ->
        photo("p$i", random.nextDouble(-50.0, w.toDouble()).toFloat(), random.nextDouble(-50.0, h.toDouble()).toFloat(),
          random.nextDouble(20.0, 300.0).toFloat(), random.nextDouble(20.0, 300.0).toFloat(),
          rotation = listOf(0f, 30f, -75f, 90f, 180f, 137f)[random.nextInt(6)], locked = random.nextInt(5) == 0)
      }
      // Metà dei gruppi spinta contro un bordo o un angolo, come dopo uno spostamento minimo.
      var page = NotePage(width = w, height = h, strokes = strokes, images = images)
      val selected = (strokes.map { it.id } + images.map { it.id }).toSet()
      if (images.all { it.locked } && strokes.isEmpty()) { rejected++; return@repeat }
      if (n % 2 == 0) {
        val f = frame(page, selected)
        val mx = when (random.nextInt(3)) { 0 -> -f[0]; 1 -> w - f[2]; else -> 0.0 }
        val my = when (random.nextInt(3)) { 0 -> -f[1]; 1 -> h - f[3]; else -> 0.0 }
        page = InkEdits.move(page, selected, mx.toFloat(), my.toFloat())
      }
      val oracle = expected(page, selected)
      if (oracle == null) {
        assertNull(SelectionEdits.duplicateIn(note(page), page, selected)); rejected++; return@repeat
      }
      val f = frame(page, selected)
      val step = w / 60.0
      val moved = duplicated(page, selected)
      // Prima: +passo e rientro. Mai peggio di allora, e uguale quando allora bastava.
      fun clamp(low: Double, high: Double) = if (low > high) low else step.coerceIn(low, high)
      val before = doubleArrayOf(clamp(-f[0], w - f[2]), clamp(-f[1], h - f[3]))
      listOf(moved.first, moved.second).forEachIndexed { k, d ->
        assertTrue("caso $n asse $k: $d contro ${before[k]}", abs(d) >= abs(before[k]) - 1e-3)
        if (before[k] >= step - step / 1000) assertEquals(before[k], d, 1e-3)
        if (abs(d) + 1e-3 < abs(before[k]) || d * before[k] < 0) flipped++
      }
      val roomX = maxOf(f[0], w - f[2]); val roomY = maxOf(f[1], h - f[3])
      // Originale tutto sulla carta e un lato con posto: la copia va dell'intero passo, mai di meno.
      if (f[0] >= 0 && f[2] <= w && roomX >= step) assertEquals(step, abs(moved.first), 1e-3)
      if (f[1] >= 0 && f[3] <= h && roomY >= step) assertEquals(step, abs(moved.second), 1e-3)
    }
    assertTrue("pochi casi al bordo: $flipped", flipped > 50)
    assertTrue("troppi rifiuti: $rejected", rejected < 200)
  }
}

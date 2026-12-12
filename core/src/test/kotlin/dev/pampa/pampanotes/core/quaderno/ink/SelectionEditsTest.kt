package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.*
import kotlin.math.sqrt
import org.junit.Assert.*
import org.junit.Test

class SelectionEditsTest {
  private val audio = AudioAnchor("part", 800, 1700)
  private val pen = PenStroke("ink", Brush.PENCIL, 42, 2f, samples(1f, 3f, 5f, 7f, 9f, 3f), audio)
  private val photo = PageImage("photo", Asset("a".repeat(64), 100, "image/png"),
    14f, 16f, 12f, 4f, Crop(.2f, .1f, .7f, .9f), rotation = 45f)
  private val locked = photo.copy(id = "locked", left = -500f, top = 800f, locked = true)
  private val other = pen.copy(id = "other", points = pen.points.translated(300f, -300f))
  private val page = NotePage(width = 1200f, paper = Paper.GRID,
    text = PageText("a", listOf(TextSpan(0, 1, TextStyle(bold = true))), listOf(TextAnchor(0, 1, audio))),
    strokes = listOf(other, pen), images = listOf(locked, photo),
    pdf = PdfBackground(Asset("b".repeat(64), 80, "application/pdf"), 1))
  private val mixed = setOf("locked", "ink", "photo", "stale")

  private fun samples(x0: Float, y0: Float, x1: Float, y1: Float, x2: Float, y2: Float) =
    InkPoints.Builder().apply {
      add(x0, y0, 500, 0f, .3f, -2f)
      add(x1, y1, 500, null, 0f, null)
      add(x2, y2, 1400, 1f, null, 0f)
    }.build()

  private fun dot(x: Float, y: Float) = PenStroke("dot", Brush.HIGHLIGHTER, width = 4f,
    points = InkPoints.Builder().apply { add(x, y, 16_777_215, .7f) }.build())

  private fun validate(result: NotePage) {
    val part = RecordingPart("part", Asset("c".repeat(64), 45, "audio/mp4"), 2000)
    NotebookDocument(pages = listOf(result), recordings = listOf(Recording(parts = listOf(part)))).validate()
  }

  @Test fun quarterTurnScalesAboutTheInkCenterAndPreservesSamplesAndAnchors() {
    val result = SelectionEdits.transform(page, setOf("ink", "locked", "stale"), 2f, 90f)!!
    val expected = pen.copy(width = 4f, points = samples(9f, -3f, 1f, 5f, 9f, 13f))
    assertEquals(page.copy(strokes = listOf(other, expected)), result)
    assertSame(other, result.strokes.first())
    assertSame(audio, result.strokes.last().audio)
    assertSame(page.images, result.images)
    assertSame(page.text, result.text)
    assertEquals(samples(1f, 3f, 5f, 7f, 9f, 3f), pen.points)
    validate(result)
  }

  @Test fun mixedQuarterTurnUsesTheVisibleWidthOfAnAlreadyRotatedPhoto() {
    val upright = photo.copy(rotation = 90f)
    val original = page.copy(images = listOf(locked, upright))
    // Visible frame (18, 12) to (22, 24), combined pivot (11, 13).
    val turned = SelectionEdits.transform(original, mixed, 1f, 90f)!!
    val ink = pen.copy(points = samples(21f, 3f, 17f, 7f, 21f, 11f))
    val image = upright.copy(left = 0f, top = 20f, rotation = 180f)
    assertEquals(original.copy(strokes = listOf(other, ink), images = listOf(locked, image)), turned)
    assertEquals(original, SelectionEdits.transform(turned, mixed, 1f, -90f))
    validate(turned)
  }

  @Test fun diagonalMixedSelectionUsesTheRotatedCroppedFrameAndInkRadius() {
    val marker = dot(20f, 18f)
    val original = page.copy(strokes = page.strokes + marker)
    val result = SelectionEdits.transform(original, mixed + "dot", 1.5f, 45f)!!
    // Ink starts at (0, 2). The rotated frame ends at (20 + 4√2, 18 + 4√2).
    // Both pivot coordinates are 10 + 2√2. The dot and photo share their center.
    val r = sqrt(2.0)
    val stroke = result.strokes[1]
    assertEquals(3f, stroke.width, 0f)
    assertEquals(10 + .5 * r, stroke.points.x(0).toDouble(), .00001)
    assertEquals(4 - 10 * r, stroke.points.y(0).toDouble(), .00001)
    assertEquals(10 + 6.5 * r, stroke.points.x(2).toDouble(), .00001)
    assertEquals(4 - 4 * r, stroke.points.y(2).toDouble(), .00001)
    val image = result.images.last()
    assertEquals(photo.copy(left = image.left, top = image.top, width = 18f, height = 6f, rotation = 90f), image)
    assertEquals(1 + 3.5 * r, image.left.toDouble(), .00001)
    assertEquals(1 + 15.5 * r, image.top.toDouble(), .00001)
    val moved = result.strokes.last()
    assertEquals(marker.copy(width = 6f, points = moved.points), moved)
    assertEquals(image.left + 9f, moved.points.x(0), .00001f)
    assertEquals(image.top + 3f, moved.points.y(0), .00001f)
    assertEquals(16_777_215, moved.points.timeMs(0))
    assertSame(locked, result.images.first())
    assertSame(other, result.strokes.first())
    assertSame(page.text, result.text)
    validate(result)
  }

  @Test fun tallSheetsKeepHalfUnitPivotsAndExactQuarterTurns() {
    val high = pen.copy(points = samples(10f, 9_000_000f, 13f, 9_000_001f, 10f, 9_000_000f))
    val original = page.copy(strokes = listOf(high))
    val turned = SelectionEdits.transform(original, setOf("ink"), 1f, 450f)!!
    assertEquals(samples(12f, 8_999_999f, 11f, 9_000_002f, 12f, 8_999_999f), turned.strokes.single().points)
    assertEquals(original, SelectionEdits.transform(turned, setOf("ink"), 1f, -90f))
    val long = pen.copy(points = samples(-10_000_000f, 0f, 0f, 0f, 10_000_000f, 0f))
    val vertical = SelectionEdits.transform(page.copy(strokes = listOf(long)), setOf("ink"), 1f, -90f)!!
    assertEquals(samples(0f, 10_000_000f, 0f, 0f, 0f, -10_000_000f), vertical.strokes.single().points)
  }

  @Test fun photoAloneKeepsItsCenterCropAndProportionsAcrossTurns() {
    val high = photo.copy(top = 9_000_001f, height = 3f, rotation = 315f)
    val original = page.copy(images = listOf(high, locked))
    val result = SelectionEdits.transform(original, setOf("photo", "locked"), 3f, 90f)!!
    assertEquals(high.copy(left = 2f, top = 8_999_998f, width = 36f, height = 9f, rotation = 45f),
      result.images.first())
    assertSame(original.strokes, result.strokes)
    assertSame(locked, result.images.last())
    assertSame(original, SelectionEdits.transform(original, mixed, 1f, -720f))
    validate(result)
  }

  @Test fun duplicateAppendsInPageOrderWithNewIdsAndNoCopiedAudio() {
    val marker = dot(20f, 18f)
    val second = photo.copy(id = "second", left = 2f, rotation = -75f)
    val original = page.copy(strokes = page.strokes + marker, images = page.images + second)
    val result = SelectionEdits.duplicate(original, setOf("second", "dot") + mixed)!!
    val strokes = result.strokes
    val images = result.images
    assertEquals(5, strokes.size)
    assertEquals(5, images.size)
    original.strokes.forEachIndexed { i, stroke -> assertSame(stroke, strokes[i]) }
    original.images.forEachIndexed { i, image -> assertSame(image, images[i]) }
    assertEquals(pen.copy(id = strokes[3].id, points = pen.points.translated(20f, 20f), audio = null), strokes[3])
    assertEquals(marker.copy(id = strokes[4].id, points = marker.points.translated(20f, 20f)), strokes[4])
    assertEquals(photo.copy(id = images[3].id, left = 34f, top = 36f), images[3])
    assertEquals(second.copy(id = images[4].id, left = 22f, top = 36f), images[4])
    assertSame(original.text, result.text)
    assertEquals(original.copy(strokes = strokes, images = images), result)
    validate(result) // Includes uniqueness across images, ink, page and audio.
  }

  @Test fun invalidArgumentsAndSelectionsWithoutEditableObjectsAreRejected() {
    for (ids in listOf(emptySet(), setOf("locked", "stale", page.id))) {
      assertNull(SelectionEdits.transform(page, ids, 1f, 90f))
      assertNull(SelectionEdits.duplicate(page, ids))
    }
    for (bad in listOf(Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY)) {
      assertNull(SelectionEdits.transform(page, mixed, 1f, bad))
      assertNull(SelectionEdits.transform(page, mixed, bad, 0f))
    }
    for (bad in listOf(-1f, 0f, Float.MIN_VALUE, Float.MAX_VALUE)) {
      assertNull(SelectionEdits.transform(page, mixed, bad, 0f))
    }
  }

  @Test fun oneOverflowRejectsTheEntireEditWithoutClamping() {
    fun withPen(stroke: PenStroke) = page.copy(strokes = listOf(stroke))
    fun withImage(image: PageImage) = page.copy(images = listOf(image))
    assertNull(SelectionEdits.transform(withPen(pen.copy(width = .01f)), mixed, .5f, 0f))
    assertNull(SelectionEdits.transform(withPen(pen.copy(width = 513f)), mixed, 2f, 0f))
    assertNull(SelectionEdits.transform(withImage(photo.copy(width = .01f)), mixed, .5f, 0f))
    assertNull(SelectionEdits.transform(withImage(photo.copy(height = 50_001f)), mixed, 2f, 0f))
    assertNull(SelectionEdits.transform(withImage(photo.copy(left = 100_000f)), mixed, 2f, 0f))
    assertNull(SelectionEdits.transform(withImage(photo.copy(top = -100_000f)), mixed, 2f, 0f))
    val edge = withPen(pen.copy(points = pen.points.translated(9_999_991f, 0f)))
    assertNull(SelectionEdits.transform(edge, mixed, 2f, 0f))
    assertNull(SelectionEdits.duplicate(edge, mixed))
    assertNull(SelectionEdits.duplicate(withImage(photo.copy(left = 100_000f)), mixed))
    assertNull(SelectionEdits.duplicate(withImage(photo.copy(top = 10_000_000f)), mixed))
    val max = SelectionEdits.transform(withPen(pen.copy(width = 512f)), mixed, 2f, 0f)!!
    assertEquals(1024f, max.strokes.single().width, 0f)
    validate(max)
  }

  @Test fun roundingToFloatCannotHideAnOverflowOnTallSheets() {
    val edge = page.copy(width = 12f, strokes = listOf(dot(0f, 10_000_000f)),
      images = listOf(photo.copy(top = 10_000_000f)))
    // The shift is only .2, less than half the distance to the next Float.
    assertNull(SelectionEdits.duplicate(edge, setOf("dot")))
    assertNull(SelectionEdits.duplicate(edge, setOf("photo")))
    val pair = edge.copy(strokes = edge.strokes + dot(0f, 9_999_999f).copy(id = "second"))
    assertNull(SelectionEdits.transform(pair, setOf("dot", "second"), 1.5f, 0f))
  }

  @Test fun duplicateHonorsTheStrokeLimitBeforeBuildingTheOutputList() {
    val full = object : AbstractList<PenStroke>() {
      override val size = NotebookDocument.MAX_STROKES
      override fun get(index: Int) = pen.copy(id = "s$index")
    }
    assertNull(SelectionEdits.duplicate(page.copy(strokes = full), setOf("s0", "photo")))
  }

  @Test fun duplicateCountsUnselectedSamplesBeforeAllocatingCopies() {
    val block = InkPoints.Builder(20_000).apply { repeat(20_000) { add(1f, 2f, it) } }.build()
    val full = page.copy(strokes = List(NotebookDocument.MAX_POINTS / block.size) {
      pen.copy(id = "s$it", points = block)
    })
    assertNull(SelectionEdits.duplicate(full, setOf("s0", "photo")))
    assertSame(full.strokes, SelectionEdits.duplicate(full, setOf("photo"))!!.strokes)
    assertNotNull(SelectionEdits.transform(full, setOf("s0"), 1.5f, 30f))
  }

  @Test fun changingInkDoesNotChangeTheOpacityOfTheHighlighterOrMoveThePhoto() {
    val marker = dot(80f, 90f).copy(color = 0x4caaaa00)
    val source = page.copy(strokes = listOf(pen, marker))
    val adjusted = requireNotNull(SelectionEdits.adjust(source, mixed + marker.id, 1f, 0f, 0xffff1221.toInt()))
    assertEquals(0x4cff1221, adjusted.strokes[1].color)
    assertEquals(0x00ff1221, adjusted.strokes.first().color)
    assertSame(pen.points, adjusted.strokes.first().points)
    assertSame(source.images, adjusted.images)
    assertSame(source.text, adjusted.text)
    validate(adjusted)
  }

  @Test fun resizedGroupNearTheEdgeIsKeptInFrameOrRejectedAsAWhole() {
    val group = NotePage(width = 100f, height = 120f,
      strokes = listOf(dot(98f, 60f)), images = listOf(photo.copy(left = 78f, top = 72f, rotation = 0f)))
    val selected = setOf("dot", "photo")
    val adjusted = requireNotNull(SelectionEdits.adjust(group, selected, 2f, 0f, null))
    val x = adjusted.strokes.single().points.x(0)
    assertEquals(96f, x, .001f)
    assertEquals(40f, x - adjusted.images.single().left, .001f)
    assertNull(SelectionEdits.adjust(group, selected, 6f, 0f, null))
    assertEquals(98f, group.strokes.single().points.x(0), .001f)
  }

  @Test fun duplicationChecksEveryPageBeforeExpandingTheSelectedInk() {
    val first = NotePage(strokes = listOf(dot(120f, 125f)))
    val second = NotePage(strokes = listOf(pen.copy(audio = null)))
    val note = NotebookDocument(pages = listOf(first, second), paginated = true)
    assertNull(SelectionEdits.duplicateIn(note, second, setOf(pen.id), maxStrokes = 2))
    assertNull(SelectionEdits.duplicateIn(note, second, setOf(pen.id), maxPoints = 6))
    val result = requireNotNull(SelectionEdits.duplicateIn(note, second, setOf(pen.id), maxStrokes = 3, maxPoints = 7))
    assertEquals(2, result.strokes.size)
    assertEquals(1, second.strokes.size)
    assertNull(SelectionEdits.duplicateIn(note, page, mixed))
  }
}

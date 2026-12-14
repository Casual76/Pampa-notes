package dev.pampa.pampanotes.quaderno.migration

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.view.View.MeasureSpec
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.createBitmap
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.ink.*
import dev.pampa.pampanotes.core.db.*
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.ink.NotebookInkRenderer
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdf
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class LegacyInkImportTest {
  @get:Rule val folder = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val root by lazy { folder.newFolder() }
  private val working by lazy { folder.newFolder() }
  private val sources by lazy { root.resolve("sources").apply { check(mkdir()) } }
  private val sidecars by lazy { root.resolve("ink").apply { check(mkdir()) } }
  private val library by lazy { folder.newFolder() }
  private val reference = FolderEntity("school", "Scuola", createdAt = 1, updatedAt = 2)
  private val course = FolderEntity("optics", "Ottica", reference.id, createdAt = 3, updatedAt = 4)
  private val note = NoteEntity("one", course.id, "Lezione", createdAt = 5, updatedAt = 6)
  private val rows = mutableListOf<SourceEntity>()
  private val snapshot get() = LegacySurfaceSource(root, note, listOf(reference, course), rows.toList())
  private val media by lazy { NotebookMedia(app, NotebookStore(library)) }
  private val flat by lazy { sources.resolve("rendered.png") }
  private val base by lazy { sources.resolve("blank.png") }
  private val ink by lazy { sidecars.resolve("cover.ink") }
  private val link by lazy { sidecars.resolve("cover.base") }
  private val line = FluidInkStroke(7L, FluidInkTool.Monoline, Color.Blue, 3f,
    FluidInkPoints.of(48f, 60f, 125f, 97f, 213f, 157f))

  private fun row(file: File, id: String = "cover", mime: String = "image/png"): SourceEntity {
    val result = SourceEntity(id, note.id, if (mime == "application/pdf") SourceKind.PDF else SourceKind.IMAGE,
      "Disegno", mime, file.length(), NotebookArchive.sha256(file), file.name, importedAt = 7)
    rows.add(result)
    return result
  }

  private suspend fun sketch(strokes: List<FluidInkStroke> = listOf(line)) {
    flat.outputStream().use { FluidInkExport.drawing(strokes, it, Size(595f, 842f), 2f, Color.White) }
    row(flat)
    ink.writeBytes(FluidInkCodec.encode(strokes))
    link.writeText("BLANK")
  }

  private suspend fun image(strokes: List<FluidInkStroke> = listOf(line)) {
    val original = createBitmap(395, 270)
    try {
      original.eraseColor(0xffe6e2d5.toInt())
      base.outputStream().use { check(original.compress(Bitmap.CompressFormat.PNG, 100, it)) }
      val page = FluidInkSheet.image(original.asImageBitmap())
      flat.outputStream().use { FluidInkExport.image(app, page, strokes, it, Bitmap.CompressFormat.PNG, 100) }
    } finally { original.recycle() }
    row(base, "origin")
    row(flat)
    ink.writeBytes(FluidInkCodec.encode(strokes))
    link.writeText("BASE:origin")
  }

  private suspend fun inspect(data: LegacySurfaceSource = snapshot, pdf: NotebookMedia = media,
    permitted: () -> Boolean = { true }, check: () -> Unit = {},
    block: (LegacyInkReview) -> Unit): Unit =
    LegacyInkImport(app, pdf).withSurface(data, "cover", working, "course", permitted, check, block)

  private fun LegacyInkReview.publish(): NotebookDocument = NotebookStore(library)
    .importCopies(listOf(document), "course", open = ::open).single()

  private fun flatOnly(expected: LegacyInkState, review: LegacyInkReview) {
    assertEquals(expected, review.state)
    val page = review.document.pages.single()
    assertTrue(page.strokes.isEmpty())
    val image = page.images.single()
    assertTrue(image.locked)
    assertEquals(NotebookArchive.sha256(flat), image.asset.sha256)
    assertNull(review.alternative)
  }

  @Test fun drawingReopensAsOneEditableStrokeAndCurrentExcludesTheFlatImageAndBothSidecars() = runBlocking {
    sketch()
    val originals = listOf(flat, ink, link).associateWith(NotebookArchive::sha256)
    lateinit var saved: NotebookDocument
    inspect {
      assertEquals(LegacyInkState.EDITABLE, it.state)
      assertNull(it.alternative)
      saved = it.publish()
    }
    assertTrue(working.listFiles()!!.isEmpty())
    val store = NotebookStore(library)
    val copy = store.load(saved.info.id)
    assertEquals(saved, copy)
    assertEquals(3, copy.originals.size)
    val page = copy.pages.single()
    assertEquals(595f, page.width, 0f)
    assertEquals(842f, page.height, 0f)
    assertTrue(page.images.isEmpty())
    assertEquals(Brush.MONOLINE, page.strokes.single().brush)
    assertEquals(125f, page.strokes.single().points.x(1), 0f)
    val current = folder.newFile()
    store.export(listOf(saved.info.id), current)
    val clean = NotebookArchive.readCurrent(current).single()
    assertEquals(copy.pages, clean.pages)
    assertTrue(clean.originals.isEmpty())
    ZipFile(current).use { zip -> for (digest in originals.values) assertNull(zip.getEntry("blobs/$digest")) }
    originals.forEach { (file, hash) -> assertEquals(hash, NotebookArchive.sha256(file)) }
  }

  @Test fun imageRestoresTheUnmarkedPixelsOnlyOnceAndNeverExportsTheBakedCopy() = runBlocking(kotlinx.coroutines.Dispatchers.IO) {
    image()
    val rendered = NotebookArchive.sha256(flat)
    val clean = NotebookArchive.sha256(base)
    assertNotEquals(rendered, clean)
    lateinit var saved: NotebookDocument
    inspect {
      assertEquals(LegacyInkState.EDITABLE, it.state)
      assertEquals(1, it.document.pages.single().strokes.size)
      saved = it.publish()
    }
    val page = saved.pages.single()
    assertEquals(395f, page.width, 0f)
    assertEquals(270f, page.height, 0f)
    assertEquals(clean, page.images.single().asset.sha256)
    assertTrue(page.images.single().locked)
    val store = NotebookStore(library)
    assertEquals(saved, store.load(saved.info.id))
    val out = folder.newFile()
    store.export(listOf(saved.info.id), out, images = media)
    val copy = NotebookArchive.readCurrent(out).single()
    assertTrue(copy.originals.isEmpty())
    assertEquals(page.strokes, copy.pages.single().strokes)
    ZipFile(out).use { zip -> assertNull(zip.getEntry("blobs/$rendered")) }
  }

  @Test fun noPairCorruptOrNewerInkKeepsTheRenderedSurfaceReadable() = runBlocking {
    sketch()
    link.delete()
    inspect { flatOnly(LegacyInkState.INCOMPLETE, it) }
    link.writeText("BLANK")
    ink.delete()
    inspect { flatOnly(LegacyInkState.INCOMPLETE, it) }
    ink.writeBytes(FluidInkCodec.encode(listOf(line)).also { it[5] = 4 })
    inspect {
      flatOnly(LegacyInkState.DAMAGED, it)
      assertTrue(it.document.originals.any { a -> a.sha256 == NotebookArchive.sha256(ink) })
    }
    assertTrue(working.listFiles()!!.isEmpty())
  }

  @Test fun staleDrawingWithAnOtherwiseValidPairDoesNotReplaceNewerPixels() = runBlocking {
    sketch()
    ink.writeBytes(FluidInkCodec.encode(listOf(line.copy(color = Color.Magenta))))
    inspect { flatOnly(LegacyInkState.MISMATCH, it) }
  }

  @Test fun aCrossingHighlighterCannotSilentlyChangeTheLayerOrder() = runBlocking {
    val stripe = line.copy(id = 8, tool = FluidInkTool.Highlighter, color = Color.Yellow,
      size = 17f, points = FluidInkPoints.of(60f, 200f, 126f, 36f))
    sketch(listOf(line, stripe))
    inspect {
      assertEquals(LegacyInkState.CHECK_LAYERS, it.state)
      assertTrue(it.document.pages.single().strokes.isEmpty())
      assertEquals(2, it.alternative!!.pages.single().strokes.size)
    }
  }

  @Test fun wrongOwnerMissingBaseOrChangedPhotoCannotPullInUnrelatedPixels() = runBlocking {
    image()
    val other = snapshot.copy(sources = rows.map { if (it.id == "origin") it.copy(noteId = "other") else it })
    inspect(other) { flatOnly(LegacyInkState.BASE_UNAVAILABLE, it) }
    link.writeText("BASE:../origin")
    inspect { flatOnly(LegacyInkState.BASE_UNAVAILABLE, it) }
    link.writeText("BASE:origin")
    base.appendBytes(byteArrayOf(2))
    inspect { flatOnly(LegacyInkState.BASE_UNAVAILABLE, it) }
    base.delete()
    inspect { flatOnly(LegacyInkState.BASE_UNAVAILABLE, it) }
  }

  @Test fun ambiguousExifRotationCannotBeGuessedEvenWhenDimensionsMatch() = runBlocking {
    image()
    val jpg = sources.resolve("base.jpg")
    val original = createBitmap(395, 270)
    try {
      jpg.outputStream().use { check(original.compress(Bitmap.CompressFormat.JPEG, 92, it)) }
    } finally { original.recycle() }
    ExifInterface(jpg).apply {
      setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_180.toString())
      saveAttributes()
    }
    rows.removeAll { it.id == "origin" }
    row(jpg, "origin", "image/jpeg")
    inspect { flatOnly(LegacyInkState.ORIENTATION, it) }
  }

  @Test fun crossDirectoryFilesAndUnknownSectionsAreRejectedBeforeThePreview() = runBlocking {
    image()
    val data = snapshot
    val escaped = data.copy(sources = rows.map { if (it.id == "cover") it.copy(storedFileName = "../out") else it })
    val locked = data.copy(ancestors = listOf(reference.copy(kind = FolderEntity.KIND_PERSONAL), course))
    val broken = data.copy(ancestors = listOf(course))
    for (sample in listOf(escaped, locked, broken)) {
      try {
        inspect(sample) { fail() }
        fail()
      } catch (_: SecurityException) { }
    }
    link.delete()
    Files.createSymbolicLink(link.toPath(), base.toPath())
    try {
      inspect { fail() }
      fail()
    } catch (_: SecurityException) { }
    assertTrue(working.listFiles()!!.isEmpty())
  }

  @Test fun revocationCancellationOrADamagedCurrentFileCleanOnlyStaging() = runBlocking {
    image()
    val before = NotebookArchive.sha256(flat)
    var checks = 0
    try {
      inspect(permitted = { ++checks < 7 }) { fail() }
      fail()
    } catch (_: SecurityException) { }
    assertTrue(working.listFiles()!!.isEmpty())
    checks = 0
    try {
      inspect(check = { if (++checks > 12) throw CancellationException() }) { fail() }
      fail()
    } catch (_: CancellationException) { }
    assertTrue(working.listFiles()!!.isEmpty())
    assertEquals(before, NotebookArchive.sha256(flat))
    flat.appendBytes(byteArrayOf(12))
    try {
      inspect { fail() }
      fail()
    } catch (_: java.io.IOException) { }
    assertTrue(working.listFiles()!!.isEmpty())
    assertTrue(base.isFile && ink.isFile && link.isFile)
  }

  @Test fun twoPagePdfKeepsTheOriginalByDefaultAndSeparatesTheCandidateForReview() = runBlocking {
    val original = sources.resolve("original.pdf").apply { writeText("%PDF-1.6\nbase") }
    val document = sources.resolve("marked.pdf").apply { writeText("%PDF-1.6\nmarked") }
    row(original, "origin", "application/pdf")
    row(document, mime = "application/pdf")
    link.writeText("BASE:origin")
    ink.writeBytes(FluidInkCodec.encode(listOf(line.copy(points = line.points.translated(0f, 312f)))))
    var reads = 0
    val testPdf = NotebookMedia(app, NotebookStore(library)) { _, _ ->
      object : NotebookPdf {
        override val count = 2
        override val locked = false
        override suspend fun size(index: Int) = if (index == 0) IntSize(460, 300) else IntSize(400, 500)
        override suspend fun render(index: Int, target: IntSize) = error("No PDF rasterization")
        override fun close() { reads++ }
      }
    }
    inspect(pdf = testPdf) {
      assertEquals(LegacyInkState.CHECK_PDF, it.state)
      val proposed = requireNotNull(it.alternative)
      assertEquals(2, proposed.pages.size)
      assertTrue(it.document.pages.all { p -> p.strokes.isEmpty() })
      assertTrue(proposed.pages.first().strokes.isEmpty())
      val points = proposed.pages[1].strokes.single().points
      assertEquals(18f, points.x(0), 0f)
      assertEquals(60f, points.y(0), 0f)
      assertTrue(proposed.pages.all { p -> p.pdf!!.asset.sha256 == NotebookArchive.sha256(original) })
      assertTrue(it.document.pages.all { p -> p.pdf!!.asset.sha256 == NotebookArchive.sha256(document) })
    }
    assertEquals(2, reads)
  }

  // Review findings, Dec 2026. Each one keeps the saved rendering as the safe default.

  private fun simulatedPdf(
    sizes: List<IntSize>, onSize: (Int) -> Unit = {}, onClose: () -> Unit = {},
  ) = NotebookMedia(app, NotebookStore(library)) { _, _ ->
    object : NotebookPdf {
      override val count = sizes.size
      override val locked = false
      override suspend fun size(index: Int): IntSize {
        onSize(index)
        return sizes[index]
      }
      override suspend fun render(index: Int, target: IntSize) = error("No PDF rasterization")
      override fun close() = onClose()
    }
  }

  @Test fun aDifferentPhotoWithAValidDigestNeverJoinsTheOriginals() = runBlocking {
    image()
    val other = createBitmap(395, 270)
    try {
      other.eraseColor(0xff2b4c7e.toInt())
      base.outputStream().use { check(other.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    } finally { other.recycle() }
    val digest = NotebookArchive.sha256(base)
    rows.replaceAll { if (it.id == "origin") it.copy(sizeBytes = base.length(), sha256 = digest) else it }
    inspect {
      flatOnly(LegacyInkState.MISMATCH, it)
      assertTrue(it.document.assets().none { a -> a.sha256 == digest })
      assertThrows(IllegalArgumentException::class.java) { it.open(Asset(digest, base.length(), "image/png")) }
      assertEquals(listOf(flat, ink, link).map(NotebookArchive::sha256).toSet(),
        it.document.assets().mapTo(hashSetOf()) { a -> a.sha256 })
    }
    assertTrue(working.listFiles()!!.isEmpty())
  }

  @Test fun aBaseWithTheBytesOfTheAnnotatedPdfNeverReceivesTheStrokesAgain() = runBlocking {
    val bytes = "%PDF-1.6\nmarked".toByteArray()
    val original = sources.resolve("original.pdf").apply { writeBytes(bytes) }
    val document = sources.resolve("marked.pdf").apply { writeBytes(bytes) }
    row(original, "origin", "application/pdf")
    row(document, mime = "application/pdf")
    link.writeText("BASE:origin")
    ink.writeBytes(FluidInkCodec.encode(listOf(line)))
    inspect(pdf = simulatedPdf(listOf(IntSize(595, 842)))) {
      assertEquals(LegacyInkState.BASE_UNAVAILABLE, it.state)
      assertNull(it.alternative)
      val page = it.document.pages.single()
      assertTrue(page.strokes.isEmpty())
      assertEquals(NotebookArchive.sha256(document), page.pdf!!.asset.sha256)
    }
    assertTrue(working.listFiles()!!.isEmpty())
  }

  @Test fun aPngFiledAsAPdfNeverBecomesAPhotographicAlternative() = runBlocking {
    val picture = createBitmap(460, 300)
    try {
      picture.eraseColor(0xffe6e2d5.toInt())
      base.outputStream().use { check(picture.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    } finally { picture.recycle() }
    val document = sources.resolve("marked.pdf").apply { writeText("%PDF-1.6\nmarked") }
    row(base, "origin")
    rows.replaceAll { if (it.id == "origin") it.copy(kind = SourceKind.PDF) else it }
    row(document, mime = "application/pdf")
    link.writeText("BASE:origin")
    ink.writeBytes(FluidInkCodec.encode(listOf(line)))
    inspect(pdf = simulatedPdf(listOf(IntSize(460, 300)))) {
      assertEquals(LegacyInkState.BASE_UNAVAILABLE, it.state)
      assertNull(it.alternative)
      val page = it.document.pages.single()
      assertTrue(page.strokes.isEmpty() && page.images.isEmpty())
      assertEquals(NotebookArchive.sha256(document), page.pdf!!.asset.sha256)
      assertTrue(it.document.assets().none { a -> a.sha256 == NotebookArchive.sha256(base) })
    }
    assertTrue(working.listFiles()!!.isEmpty())
  }

  @Test fun twoIdenticalDamagedSidecarsLeaveTheRenderingReadable() = runBlocking {
    sketch()
    ink.writeText("BLANK")
    link.writeText("BLANK")
    inspect {
      flatOnly(LegacyInkState.DAMAGED, it)
      val saved = it.publish()
      assertEquals(NotebookArchive.sha256(flat), saved.pages.single().images.single().asset.sha256)
    }
    assertTrue(working.listFiles()!!.isEmpty())
  }

  @Test fun revocationWhileMeasuringAPdfStopsBeforeTheNextPage() = runBlocking {
    val document = sources.resolve("marked.pdf").apply { writeText("%PDF-1.6\nmarked") }
    row(document, mime = "application/pdf")
    var allowed = true
    val measured = mutableListOf<Int>()
    var closed = 0
    val pdf = simulatedPdf(List(3) { IntSize(400, 500) },
      onSize = { index -> measured += index; if (index == 0) allowed = false }, onClose = { closed++ })
    try {
      inspect(pdf = pdf, permitted = { allowed }) { fail() }
      fail()
    } catch (_: SecurityException) { }
    assertEquals(listOf(0), measured)
    assertEquals(1, closed)
    assertTrue(working.listFiles()!!.isEmpty())
  }

  private val pencil = FluidInkStroke(9L, FluidInkTool.Pencil, Color.Black, 24f,
    FluidInkPoints.of(16f, 24f, 32f, 24f, 48f, 24f))

  /** The centre of a thick probe, on a transparent sheet: R36 through its own export, Quaderno through its renderer. */
  private suspend fun centres(stroke: FluidInkStroke, brush: Brush): Pair<Int, Int> {
    val png = java.io.ByteArrayOutputStream()
    FluidInkExport.drawing(listOf(stroke), png, Size(64f, 48f), 1f, background = null)
    val old = checkNotNull(BitmapFactory.decodeByteArray(png.toByteArray(), 0, png.size()))
    val new = createBitmap(64, 48)
    try {
      val points = InkPoints.Builder().apply { add(16f, 24f, 0); add(32f, 24f, 8); add(48f, 24f, 16) }.build()
      NotebookInkRenderer().draw(Canvas(new),
        listOf(PenStroke(brush = brush, color = stroke.color.toArgb(), width = stroke.size, points = points)), Matrix(), false)
      return old.getPixel(32, 24) to new.getPixel(32, 24)
    } finally {
      old.recycle()
      new.recycle()
    }
  }

  @Test fun theCentreOfAThickOpaquePencilIsDarkerInR36ThanInQuaderno() = runBlocking {
    val (old, new) = centres(pencil, Brush.PENCIL)
    assertEquals(219, android.graphics.Color.alpha(old))
    assertEquals(193, android.graphics.Color.alpha(new))
    assertEquals(0, old and 0xffffff)
    assertEquals(0, new and 0xffffff)
    val (blue, same) = centres(pencil.copy(tool = FluidInkTool.Monoline, color = Color.Blue), Brush.MONOLINE)
    assertEquals(0xff0000ff.toInt(), blue)
    assertEquals(blue, same)
  }

  @Test fun theStyleProbeAcceptsTheSameStrokeAndRejectsWhatQuadernoRepaints() = runBlocking {
    val unknown = FluidInkInput.Unknown
    val blue = 0xff1a73e8.toInt()
    for (argb in listOf(0xff000000.toInt(), 0x80000000.toInt())) {
      assertTrue(legacyProbe(LegacyProbeSpec(FluidInkTool.Pencil, argb, unknown, 0f)).colour > LEGACY_STYLE_TOLERANCE)
    }
    assertTrue(legacyProbe(LegacyProbeSpec(FluidInkTool.Highlighter, 0xffffff00.toInt(), unknown, 0f)).colour > LEGACY_STYLE_TOLERANCE)
    for (degrees in listOf(0f, 45f, 90f, 135f)) {
      assertTrue(legacyProbe(LegacyProbeSpec(FluidInkTool.Monoline, blue, FluidInkInput.Stylus, degrees, pressure = 0.1f)).alike)
    }
    // Same colour, but Quaderno sweeps a fixed upright square for Highlighter (never rotating on diagonals like R36).
    for (degrees in listOf(0f, 90f)) {
      assertTrue(legacyProbe(LegacyProbeSpec(FluidInkTool.Highlighter, 0x66ffeb3b, unknown, degrees)).alike)
    }
    for (degrees in listOf(45f, 135f)) {
      val marker = legacyProbe(LegacyProbeSpec(FluidInkTool.Highlighter, 0x66ffeb3b, unknown, degrees))
      assertTrue(marker.colour <= LEGACY_STYLE_TOLERANCE && marker.area > LEGACY_AREA_TOLERANCE)
    }
    // The same colour, but Quaderno's slanted nib: about as wide as R36's round pen across the page, not diagonally.
    assertTrue(legacyProbe(LegacyProbeSpec(FluidInkTool.Pen, blue, unknown, 0f)).alike)
    for (degrees in listOf(45f, 135f)) {
      val pen = legacyProbe(LegacyProbeSpec(FluidInkTool.Pen, blue, unknown, degrees))
      assertTrue(pen.colour <= LEGACY_STYLE_TOLERANCE && pen.area > LEGACY_AREA_TOLERANCE)
    }
    assertFalse(legacyStylesMatch(listOf(line, pencil), {}))
    assertTrue(legacyStylesMatch(listOf(line, line.copy(id = 8, color = Color.Red)), {}))
  }

  @Test fun aPencilThatQuadernoWouldPaintLighterIsReviewedNotReplaced() = runBlocking {
    sketch(listOf(pencil.copy(size = 12f, points = FluidInkPoints.of(120f, 200f, 260f, 200f, 400f, 210f))))
    inspect {
      assertEquals(LegacyInkState.CHECK_STYLE, it.state)
      val page = it.document.pages.single()
      assertTrue(page.strokes.isEmpty())
      assertEquals(NotebookArchive.sha256(flat), page.images.single().asset.sha256)
      assertEquals(Brush.PENCIL, it.alternative!!.pages.single().strokes.single().brush)
    }
  }

  // Second review, Dec 2026.

  private fun diagonal(rising: Boolean, pressure: Float? = null, cx: Float = 80f, cy: Float = 80f, half: Float = 32f) =
    FluidInkPointsBuilder().apply {
      for (i in -2..2) {
        val t = half * i / 2f
        add(cx + t, if (rising) cy - t else cy + t, (i + 2) * 8f, pressure ?: FluidInkPoints.None)
      }
    }.build()

  private fun pen(points: FluidInkPoints, tool: FluidInkTool = FluidInkTool.Pen, size: Float = 24f) =
    FluidInkStroke(11L, tool, Color.Blue, size, points, FluidInkInput.Stylus)

  /** Alpha [offset] away from the middle of the centre line, across one stroke drawn by R36 and by Quaderno. */
  private suspend fun across(stroke: FluidInkStroke, brush: Brush, offset: Float): Pair<Int, Int> {
    val png = java.io.ByteArrayOutputStream()
    FluidInkExport.drawing(listOf(stroke), png, Size(160f, 160f), 1f, background = null)
    val old = checkNotNull(BitmapFactory.decodeByteArray(png.toByteArray(), 0, png.size()))
    val new = createBitmap(160, 160)
    try {
      val p = stroke.points
      val points = InkPoints.Builder().apply {
        for (i in 0 until p.size) add(p.x(i), p.y(i), p.time(i).toInt(), if (p.hasPressure) p.pressure(i) else null)
      }.build()
      NotebookInkRenderer().draw(Canvas(new),
        listOf(PenStroke(brush = brush, color = stroke.color.toArgb(), width = stroke.size, points = points)), Matrix(), false)
      val dx = p.x(p.size - 1) - p.x(0)
      val dy = p.y(p.size - 1) - p.y(0)
      val length = kotlin.math.hypot(dx, dy)
      val x = (80f - dy / length * offset).toInt()
      val y = (80f + dx / length * offset).toInt()
      return android.graphics.Color.alpha(old.getPixel(x, y)) to android.graphics.Color.alpha(new.getPixel(x, y))
    } finally {
      old.recycle()
      new.recycle()
    }
  }

  @Test fun aPenAtFortyFiveDegreesIsNarrowerInQuadernoThanInR36() = runBlocking {
    // R36 draws the pen round. Quaderno's nib is slanted: 0.78 of the width on one diagonal, 1.09 on the other.
    assertEquals(255 to 0, across(pen(diagonal(rising = true)), Brush.FOUNTAIN, 0.45f * 24f))
    assertEquals(255 to 255, across(pen(diagonal(rising = false)), Brush.FOUNTAIN, 0.45f * 24f))
    assertEquals(255 to 255, across(pen(diagonal(rising = true), FluidInkTool.Monoline), Brush.MONOLINE, 0.45f * 24f))
  }

  @Test fun penGeometryAcrossDirectionsAndPressuresNeedsReview() = runBlocking {
    for (pressure in listOf(null, 0.1f, 1f)) for (rising in listOf(true, false)) {
      assertFalse("pressure $pressure rising $rising", legacyStylesMatch(listOf(pen(diagonal(rising, pressure))), {}))
    }
    val lines = listOf(null, 0.1f, 1f).flatMap { pressure ->
      listOf(true, false).map { pen(diagonal(it, pressure), FluidInkTool.Monoline) }
    }
    assertTrue(legacyStylesMatch(lines, {}))
  }

  @Test fun aDiagonalPenWithoutAStylusIsReviewedNotReplaced() = runBlocking {
    sketch(listOf(FluidInkStroke(12L, FluidInkTool.Pen, Color.Blue, 4f, FluidInkPoints.of(100f, 300f, 200f, 200f, 300f, 100f))))
    inspect {
      assertEquals(LegacyInkState.CHECK_STYLE, it.state)
      assertTrue(it.document.pages.single().strokes.isEmpty())
      assertEquals(Brush.FOUNTAIN, it.alternative!!.pages.single().strokes.single().brush)
    }
  }

  @Test fun aPngDeclaredAsJpegOrFiledAsAPdfIsRejectedLikeADamagedRendering() = runBlocking {
    sketch()
    for (label in listOf<(SourceEntity) -> SourceEntity>(
      { it.copy(mime = "image/jpeg") },
      { it.copy(kind = SourceKind.PDF) },
    )) {
      val honest = rows.toList()
      rows.replaceAll { if (it.id == "cover") label(it) else it }
      try {
        inspect { fail("Reached ${it.state}") }
        fail()
      } catch (_: java.io.IOException) { }
      assertTrue(working.listFiles()!!.isEmpty())
      rows.clear()
      rows.addAll(honest)
    }
    inspect { assertEquals(LegacyInkState.EDITABLE, it.state) }
  }

  @Test fun aStopDuringTheR36ReEncodeEscapesInsteadOfBecomingAMismatch() = runBlocking {
    sketch()
    val stop = CancellationException("stopped while re-encoding")
    var thrown = false
    try {
      inspect(check = {
        if (!thrown && Thread.currentThread().stackTrace.any { it.className.endsWith(".DigestSink") }) {
          thrown = true
          throw stop
        }
      }) { fail("Reached ${it.state}") }
      fail()
    } catch (e: CancellationException) {
      assertTrue(generateSequence<Throwable>(e) { it.cause }.any { it === stop })
    }
    assertTrue(thrown)
    assertTrue(working.listFiles()!!.isEmpty())
  }

  @Test fun aStagingFolderThatWontGoAwayNeverHidesTheStop() = runBlocking {
    sketch()
    var pinned: File? = null
    fun pin(): Boolean {
      val owned = working.listFiles()!!.singleOrNull() ?: return false
      if (pinned == null) {
        pinned = owned.resolve("pinned").apply {
          check(mkdir())
          resolve("held").writeText("x")
          check(setWritable(false))
        }
      }
      return true
    }
    fun release() {
      pinned?.setWritable(true)
      pinned = null
      working.listFiles()!!.forEach { it.deleteRecursively() }
    }
    try {
      try {
        inspect(permitted = { !pin() }) { fail() }
        fail()
      } catch (e: SecurityException) {
        val suppressed = generateSequence<Throwable>(e) { it.cause }.flatMap { it.suppressed.asSequence() }
        assertTrue(suppressed.any { it is IllegalStateException })
      }
    } finally {
      release()
    }
  }

  @Test fun emptyOrOversizedSidecarsAreDamagedAndKeptWhenTheyCanBe() = runBlocking {
    sketch()
    fun LegacyInkReview.keeps(file: File) = document.originals.any { a -> a.sha256 == NotebookArchive.sha256(file) }
    link.writeBytes(ByteArray(0))
    inspect {
      flatOnly(LegacyInkState.DAMAGED, it)
      assertTrue(it.keeps(ink))
    }
    link.writeText("BLANK" + " ".repeat(400))
    inspect {
      flatOnly(LegacyInkState.DAMAGED, it)
      assertTrue(it.keeps(ink) && it.keeps(link))
    }
    link.writeText("BLANK")
    ink.writeBytes(ByteArray(0))
    inspect {
      flatOnly(LegacyInkState.DAMAGED, it)
      assertTrue(it.keeps(link))
    }
    assertTrue(working.listFiles()!!.isEmpty())
  }

  // Third review, Dec 2026.

  /** The colour the editor shows at sheet point ([x], [y]) of [page] in dark mode. */
  private fun darkPixel(page: NotePage, x: Float, y: Float): Int {
    val sheet = NotebookSheet(app)
    sheet.bind(page, NotebookTools(), dark = true, paginated = true)
    sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, 1080, 780)
    val screen = createBitmap(1080, 780)
    try {
      sheet.draw(Canvas(screen))
      val point = sheet.transform!!.toScreen(SheetPoint(x.toDouble(), y.toDouble()))
      return screen.getPixel(point.x.toInt(), point.y.toInt())
    } finally {
      screen.recycle()
    }
  }

  @Test fun blackInkConvertedOntoAPhotoStaysBlackInDarkMode() = runBlocking {
    image(listOf(line.copy(color = Color.Black, size = 12f)))
    lateinit var page: NotePage
    inspect {
      assertEquals(LegacyInkState.EDITABLE, it.state)
      page = it.document.pages.single()
    }
    assertEquals(android.graphics.Color.BLACK, darkPixel(page, 125f, 97f))
  }

  private val faintTouch = FluidInkInput.Touch

  @Test fun aFaintTouchPencilAcrossAPressureRangeIsReviewed() = runBlocking {
    val points = FluidInkPointsBuilder().apply {
      add(120f, 200f, 0f, 0.1f)
      add(200f, 200f, 8f, 0.3f)
      add(280f, 200f, 16f, 0.5f)
    }.build()
    sketch(listOf(FluidInkStroke(13L, FluidInkTool.Pencil, Color(0x28000000), 12f, points, faintTouch)))
    inspect { assertEquals(LegacyInkState.CHECK_STYLE, it.state) }
    // On R36's fallback the widths agree at 0.5 (1.0 in both) but not at 0.1 (0.88 against 0.80).
    suspend fun at(pressure: Float) =
      legacyProbe(LegacyProbeSpec(FluidInkTool.Pencil, 0x28000000, faintTouch, 0f, pressure = pressure))
    assertTrue(at(0.1f).area > LEGACY_AREA_TOLERANCE)
    assertTrue(at(0.5f).area <= LEGACY_AREA_TOLERANCE)
  }

  @Test fun aDrawingBeyondTheProbeBudgetIsReviewed() = runBlocking {
    val many = List(65) { i -> line.copy(id = 100L + i, color = Color(0xff000000.toInt() or (i * 3 shl 8))) }
    assertNull(legacyProbePlan(many) {})
    sketch(many)
    inspect { assertEquals(LegacyInkState.CHECK_STYLE, it.state) }
  }

  @Test fun cancellationWhileProbingStopsBeforeTheNextProbe() = runBlocking {
    sketch()
    val stop = CancellationException("stopped while probing")
    var calls = 0
    try {
      inspect(check = {
        val probing = Thread.currentThread().stackTrace.any {
          "legacyStylesMatch" in it.className || it.methodName == "legacyStylesMatch"
        }
        // Two checkpoints plan the probes, one comes before each probe: the fourth follows the first probe.
        if (probing && ++calls == 4) throw stop
      }) { fail("Reached ${it.state}") }
      fail()
    } catch (e: CancellationException) {
      assertTrue(generateSequence<Throwable>(e) { it.cause }.any { it === stop })
    }
    assertEquals(4, calls)
    assertTrue(working.listFiles()!!.isEmpty())
  }

  @Test fun theProbePlanSamplesEachSensorAtBothEndsAndTheMiddle() {
    val points = FluidInkPointsBuilder().apply {
      add(120f, 200f, 0f, 0.1f, 0.2f)
      add(200f, 200f, 8f, 0.5f, 0.6f)
    }.build()
    val stroke = FluidInkStroke(14L, FluidInkTool.Pencil, Color.Black, 6f, points, FluidInkInput.Stylus)
    val plan = checkNotNull(legacyProbePlan(listOf(stroke)) {})
    assertArrayEquals(floatArrayOf(0.1f, 0.3f, 0.5f), plan.mapNotNull { it.pressure }.distinct().sorted().toFloatArray(), 1e-6f)
    assertArrayEquals(floatArrayOf(0.2f, 0.4f, 0.6f), plan.mapNotNull { it.tilt }.distinct().sorted().toFloatArray(), 1e-6f)
    assertEquals(listOf(null), plan.map { it.orientation }.distinct())
    assertEquals(3 * 3 * 4, plan.size)
  }

  @Test fun aFaintPencilPaintedLighterFailsTheRelativeAlphaCheck() = runBlocking {
    val faint = legacyProbe(LegacyProbeSpec(FluidInkTool.Pencil, 0x28000000, FluidInkInput.Unknown, 0f))
    // Alpha 34 in R36 and 30 in Quaderno: within 4/255, but 12% lighter.
    assertTrue(faint.colour <= LEGACY_STYLE_TOLERANCE)
    assertFalse(faint.alike)
  }

  @Test fun theAreaCheckComparesPixelsNotTotals() {
    val size = PROBE_SHEET
    fun bar(across: Boolean) = IntArray(size * size) { i ->
      val x = i % size
      val y = i / size
      val inside = if (across) y in 70..89 && x in 40..119 else x in 70..89 && y in 40..119
      if (inside) 0xff000000.toInt() else 0
    }
    val probe = compareProbes(bar(true), bar(false))
    assertEquals(0, probe.colour)
    assertTrue(probe.area > LEGACY_AREA_TOLERANCE)
    assertEquals(0f, compareProbes(bar(true), bar(true)).area, 0f)
  }

  @Test fun aProbeThatCannotBeDrawnIsReviewedButAStopStillEscapes() = runBlocking {
    assertFalse(legacyStylesMatch(listOf(line), {}) { throw IllegalStateException("renderer refused") })
    val signal = SecurityException("revoked")
    var revoked = false
    try {
      legacyStylesMatch(listOf(line), { if (revoked) throw signal }) {
        revoked = true
        throw IllegalStateException("renderer refused")
      }
      fail()
    } catch (e: SecurityException) {
      assertSame(signal, e)
    }
    val cancelled = CancellationException("cancelled")
    try {
      legacyStylesMatch(listOf(line), {}) { throw cancelled }
      fail()
    } catch (e: CancellationException) {
      assertTrue(generateSequence<Throwable>(e) { it.cause }.any { it === cancelled })
    }
  }

  @Test fun aLeftoverFolderAfterASuccessfulVisitKeepsTheResult() = runBlocking {
    sketch()
    var pinned: File? = null
    try {
      val state = LegacyInkImport(app, media).withSurface(snapshot, "cover", working, "course", { true }) {
        pinned = working.listFiles()!!.single().resolve("pinned").apply {
          check(mkdir())
          resolve("held").writeText("x")
          check(setWritable(false))
        }
        it.state
      }
      assertEquals(LegacyInkState.EDITABLE, state)
      assertTrue(working.listFiles()!!.single().name.startsWith("surface-"))
    } finally {
      pinned?.setWritable(true)
      working.listFiles()!!.forEach { it.deleteRecursively() }
    }
  }

  @Test fun aMarkerBeyond64KiBIsDamagedAndNotKept() = runBlocking {
    sketch()
    fun LegacyInkReview.keeps(file: File) = document.originals.any { a -> a.sha256 == NotebookArchive.sha256(file) }
    link.writeBytes(ByteArray(64 * 1024) { 'B'.code.toByte() })
    inspect {
      flatOnly(LegacyInkState.DAMAGED, it)
      assertTrue(it.keeps(ink) && it.keeps(link))
    }
    link.writeBytes(ByteArray(64 * 1024 + 1) { 'B'.code.toByte() })
    inspect {
      flatOnly(LegacyInkState.DAMAGED, it)
      assertTrue(it.keeps(ink) && !it.keeps(link))
    }
    assertTrue(working.listFiles()!!.isEmpty())
  }
}

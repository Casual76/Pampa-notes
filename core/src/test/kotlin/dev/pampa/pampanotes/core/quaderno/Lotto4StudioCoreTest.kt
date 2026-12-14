package dev.pampa.pampanotes.core.quaderno

import dev.pampa.pampanotes.core.quaderno.aria.onlyObjects
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.input.RulerEdgeLock
import dev.pampa.pampanotes.core.quaderno.input.RulerHit
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.input.SheetRuler
import dev.pampa.pampanotes.core.quaderno.library.FolderColor
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.library.LibrarySerializer
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.Paper
import dev.pampa.pampanotes.core.quaderno.model.PaperTemplate
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.model.paperTemplate
import dev.pampa.pampanotes.core.quaderno.model.withPaperTemplate
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.word.pageRegions
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class Lotto4StudioCoreTest {

  @Test fun sheetRulerSnapsMagneticAnglesAndPreservesContinuousRotation() {
    for (target in SheetRuler.SNAP_ANGLES) {
      val (snappedPlus, didPlus) = SheetRuler.snapAngle(target + 2.4)
      assertTrue("Expected snap near $target+2.4", didPlus)
      assertEquals(0.0, abs(SheetRuler.shortestDelta(snappedPlus, target)), 1e-6)

      val (snappedMinus, didMinus) = SheetRuler.snapAngle(target - 2.9)
      assertTrue("Expected snap near $target-2.9", didMinus)
      assertEquals(0.0, abs(SheetRuler.shortestDelta(snappedMinus, target)), 1e-6)
    }

    // Outside ±3° threshold must NOT snap.
    val (freeAngle, didFree) = SheetRuler.snapAngle(17.5)
    assertFalse(didFree)
    assertEquals(17.5, freeAngle, 1e-6)

    // Opposite half-turn preserves quadrant (e.g. 224° snaps to 225°, displayDegrees == 45°).
    val ruler = SheetRuler(cx = 500.0, cy = 400.0).rotatedTo(224.0)
    assertTrue(ruler.snapped)
    assertEquals(225.0, ruler.normalizedDegrees, 1e-6)
    assertEquals(45, ruler.displayDegrees)
  }

  @Test fun sheetRulerHitTestingClampingAndEdgeLockProjectionStayStrictlyCollinear() {
    val ruler = SheetRuler.centeredIn(viewportWidth = 1000.0, viewportHeight = 800.0, density = 2.0)
      .rotatedTo(45.0)
    assertEquals(500.0, ruler.cx, 1e-6)
    assertEquals(400.0, ruler.cy, 1e-6)
    assertEquals(RulerHit.BODY, ruler.hitTest(ScreenPoint(500.0, 400.0), handleInset = 64.0, handleRadius = 48.0))

    val startHandle = ruler.handleCenter(-1, inset = 64.0)
    val endHandle = ruler.handleCenter(+1, inset = 64.0)
    assertEquals(RulerHit.ROTATE_START, ruler.hitTest(startHandle, handleInset = 64.0, handleRadius = 48.0))
    assertEquals(RulerHit.ROTATE_END, ruler.hitTest(endHandle, handleInset = 64.0, handleRadius = 48.0))

    // Moving far off-screen clamps ruler center comfortably inside viewport.
    val clamped = ruler.moveBy(10_000.0, -10_000.0, viewportWidth = 1000.0, viewportHeight = 800.0)
    assertTrue(clamped.cx in 0.0..1000.0)
    assertTrue(clamped.cy in 0.0..800.0)

    // Edge lock along +halfWidth edge projects noisy points onto exact straight line.
    val edgePt = ScreenPoint(
      ruler.cx + ruler.normalX * (ruler.halfWidth + 8.0),
      ruler.cy + ruler.normalY * (ruler.halfWidth + 8.0),
    )
    val lock = requireNotNull(ruler.lockEdge(edgePt, outerMargin = 40.0, innerTolerance = 20.0))
    assertEquals(1, lock.side)
    val projectedA = lock.project(ScreenPoint(edgePt.x + 120.0, edgePt.y - 35.0))
    val projectedB = lock.project(ScreenPoint(edgePt.x - 95.0, edgePt.y + 80.0))
    val dx = projectedB.x - projectedA.x
    val dy = projectedB.y - projectedA.y
    val cross = abs(dx * lock.dirY - dy * lock.dirX) / hypot(dx, dy)
    assertEquals("Projected points must be strictly collinear with ruler edge", 0.0, cross, 1e-9)

    // Liang-Barsky bounds clipping keeps points strictly collinear even when dragging far outside page bounds.
    val origin = SheetPoint(100.0, 100.0)
    val inside = requireNotNull(RulerEdgeLock.clipToSheetBounds(origin, 1.0, 1.0, SheetPoint(500.0, 500.0), 1080.0, 1528.0))
    assertEquals(500.0, inside.x, 1e-6)
    assertEquals(500.0, inside.y, 1e-6)
    val outsideFar = requireNotNull(RulerEdgeLock.clipToSheetBounds(origin, 1.0, 1.0, SheetPoint(5000.0, 5000.0), 1080.0, 1528.0))
    assertEquals(1080.0, outsideFar.x, 1e-6)
    assertEquals(1080.0, outsideFar.y, 1e-6)
    val outsideNeg = requireNotNull(RulerEdgeLock.clipToSheetBounds(origin, 1.0, 1.0, SheetPoint(-500.0, -500.0), 1080.0, 1528.0))
    assertEquals(0.0, outsideNeg.x, 1e-6)
    assertEquals(0.0, outsideNeg.y, 1e-6)
    // Line completely outside the sheet returns null.
    assertNull(RulerEdgeLock.clipToSheetBounds(SheetPoint(2000.0, 100.0), 0.0, 1.0, SheetPoint(2000.0, 500.0), 1080.0, 1528.0))
  }

  @Test fun paperTemplatePnV2SerializationIsForwardAndBackwardCompatible() {
    val plain = NotePage(attributes = mapOf("future.key" to "keep"))
    assertEquals(PaperTemplate.STANDARD, plain.paperTemplate)
    assertFalse(PaperTemplate.ATTRIBUTE in plain.attributes)
    assertSame(plain, plain.withPaperTemplate(PaperTemplate.STANDARD))

    val tmp = Files.createTempFile("lotto4-template-", ".pn").toFile()
    try {
      for (template in PaperTemplate.entries) {
        val updated = plain.withPaperTemplate(template)
        assertEquals(template, updated.paperTemplate)
        assertEquals("keep", updated.attributes["future.key"])
        if (template == PaperTemplate.STANDARD) {
          assertFalse("STANDARD must be omitted from attributes for PN v2 compat", PaperTemplate.ATTRIBUTE in updated.attributes)
        } else {
          assertEquals(template.key, updated.attributes[PaperTemplate.ATTRIBUTE])
        }
        val doc = NotebookDocument(pages = listOf(updated))
        val profile = NotebookArchive.Profile.PRIVATE
        ZipOutputStream(tmp.outputStream().buffered()).use { zip ->
          NotebookArchive.Plan(listOf(doc), profile).write(zip, emptySet()) { error("No blobs expected") }
        }
        val reopened = ZipFile(tmp).use { NotebookArchive.read(it, profile, verifyAssets = true).single() }
        val page = reopened.pages.single()
        assertEquals(template, page.paperTemplate)
        assertEquals("keep", page.attributes["future.key"])
        if (template == PaperTemplate.STANDARD) {
          assertFalse(PaperTemplate.ATTRIBUTE in page.attributes)
        }
      }

      // Future unknown template value falls back to STANDARD while remaining preserved through PN v2 archive round-trip.
      val future = plain.copy(attributes = mapOf(PaperTemplate.ATTRIBUTE to "hex_grid_v99"))
      assertEquals(PaperTemplate.STANDARD, future.paperTemplate)
      val doc = NotebookDocument(pages = listOf(future))
      val profile = NotebookArchive.Profile.PRIVATE
      ZipOutputStream(tmp.outputStream().buffered()).use { zip ->
        NotebookArchive.Plan(listOf(doc), profile).write(zip, emptySet()) { error("No blobs expected") }
      }
      val reopened = ZipFile(tmp).use { NotebookArchive.read(it, profile, verifyAssets = true).single() }
      val page = reopened.pages.single()
      assertEquals("hex_grid_v99", page.attributes[PaperTemplate.ATTRIBUTE])
      assertEquals(PaperTemplate.STANDARD, page.paperTemplate)
    } finally {
      tmp.delete()
    }
  }

  @Test fun libraryFolderManualColorOmitsNullAndRoundTripsAllAndFutureKeys() = runBlocking {
    val autoFolder = LibraryFolder("Fisica")
    val autoJson = Json.encodeToString(autoFolder)
    assertFalse("Default null color must not be serialized", autoJson.contains("\"color\""))

    var prefs = LibraryPreferences()
    FolderColor.ALL.forEachIndexed { idx, key ->
      prefs = prefs.put("f$idx", LibraryFolder("Cartella $idx", color = key))
    }
    prefs = prefs.put("future", LibraryFolder("Futura", color = "aurora_v99"))

    val out = ByteArrayOutputStream()
    LibrarySerializer.writeTo(prefs, out)
    val restored = LibrarySerializer.readFrom(ByteArrayInputStream(out.toByteArray()))
    FolderColor.ALL.forEachIndexed { idx, key ->
      assertEquals(key, restored.folders["f$idx"]?.color)
    }
    assertEquals("aurora_v99", restored.folders["future"]?.color)
  }

  @Test fun sheetRulerHandlesTinyAndNonFiniteViewportsAndClipGuardsNonFiniteInputs() {
    // B1 · Narrow/short viewports (< 82 px) and NaN/Inf inputs must never crash.
    for ((w, h, d) in listOf(
      Triple(1.0, 1.0, 2.0),
      Triple(50.0, 50.0, 3.0),
      Triple(40.0, 800.0, 2.5),
      Triple(1000.0, 40.0, 2.0),
      Triple(Double.NaN, 800.0, 2.0),
      Triple(800.0, Double.POSITIVE_INFINITY, Double.NaN),
    )) {
      val r = SheetRuler.centeredIn(w, h, d)
      assertTrue(r.cx.isFinite() && r.cy.isFinite())
      assertTrue(r.halfWidth > 0.0 && r.halfLength > r.halfWidth)
    }
    // M7 · clipToSheetBounds rejects non-finite direction/bounds cleanly instead of returning NaN.
    assertNull(RulerEdgeLock.clipToSheetBounds(SheetPoint(10.0, 10.0), Double.NaN, 0.0, SheetPoint(50.0, 10.0), 1080.0, 1528.0))
    assertNull(RulerEdgeLock.clipToSheetBounds(SheetPoint(10.0, 10.0), 1.0, Double.POSITIVE_INFINITY, SheetPoint(50.0, 10.0), 1080.0, 1528.0))
    assertNull(RulerEdgeLock.clipToSheetBounds(SheetPoint(10.0, 10.0), 1.0, 0.0, SheetPoint(50.0, 10.0), Double.NaN, 1528.0))
  }

  @Test fun paperTemplateInheritsAcrossSessionPagesAndIntegratesWithWordAndAria() {
    // H5 · insertPage() and continueText() inherit PaperTemplate.
    val start = NotebookDocument(
      pages = listOf(NotePage(text = PageText("Riga 1\nRiga 2"), paper = Paper.PLAIN).withPaperTemplate(PaperTemplate.CORNELL)),
      paginated = true,
    )
    val session = NotebookSession(start) { saved, _ -> saved }
    session.insertPage()
    assertEquals(2, session.state.value.document.pages.size)
    assertEquals(PaperTemplate.CORNELL, session.state.value.page.paperTemplate)

    session.showPage(0)
    session.continueText(6)
    assertEquals(PaperTemplate.CORNELL, session.state.value.page.paperTemplate)

    // M4 · WordRegions emits background for tape-only slice on PLAIN + special template; Aria onlyObjects strips template.
    val tape = PenStroke(
      id = "t1",
      brush = Brush.TAPE,
      color = 0xFFFFEE88.toInt(),
      width = 24f,
      points = InkPoints.Builder(2).apply {
        add(100f, 100f, 0)
        add(300f, 100f, 20)
      }.build(),
    )
    val page = NotePage(paper = Paper.PLAIN, strokes = listOf(tape)).withPaperTemplate(PaperTemplate.ISOMETRIC)
    val regions = pageRegions(NotebookDocument(pages = listOf(page), paginated = true), separateTape = true)
    assertTrue(regions.single().hasGraphics)
    var hasBg = false
    var hasTape = false
    regions.single().forEachImage { _, isTape -> if (isTape) hasTape = true else hasBg = true }
    assertTrue("Expected background slice for tape on PLAIN + ISOMETRIC template", hasBg)
    assertTrue(hasTape)

    val cropped = page.onlyObjects(setOf("t1"))
    assertEquals(PaperTemplate.STANDARD, cropped.paperTemplate)
  }
}

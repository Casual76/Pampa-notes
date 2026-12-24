package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.PasteResult
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

/** N1 · Copia, taglia e incolla di tratti e foto, anche fra note diverse. */
class InkClipTest {
  private fun stroke(id: String, brush: Brush, color: Int, width: Float, vararg xy: Float, tape: TapeStyle? = null) =
    PenStroke(id, brush, color, width, InkPoints.Builder().apply {
      for (i in xy.indices step 2) add(xy[i], xy[i + 1], i * 10, .4f + i / 100f, .1f, .2f)
    }.build(), AudioAnchor("part", 10, 20), tape, listOf("x-futuro" to "conservami"))

  private val arrow = stroke("arrow", Brush.FOUNTAIN, 0xff1040c0.toInt(), 3f, 100f, 100f, 300f, 140f)
  private val box = stroke("box", Brush.MONOLINE, 0xffc02020.toInt(), 6f, 120f, 200f, 260f, 260f)
  private val tape = stroke("tape", Brush.TAPE, 0xfff6e27a.toInt(), 30f, 90f, 300f, 310f, 300f,
    tape = TapeStyle(TapePattern.DOTS))
  private val far = stroke("far", Brush.PENCIL, 0xff000000.toInt(), 2f, 900f, 900f, 950f, 950f)
  private val photo = PageImage("photo", Asset("a".repeat(64), 1000, "image/png"), 150f, 320f, 80f, 40f)
  private val source = NotePage(strokes = listOf(arrow, box, tape, far), images = listOf(photo))

  @Test fun aDiagramKeepsWidthsColoursAttributesAndRelativePositionsInAnotherNote() {
    val clip = requireNotNull(InkClip.capture(source, setOf("arrow", "box", "tape", "photo")))
    val target = NotePage(width = 1080f, height = 4000f, strokes = listOf(far.copy(id = "existing")))
    val placed = requireNotNull(InkClip.place(clip, target, SheetPoint(540.0, 2000.0)))
    assertEquals(3, placed.strokes.size)
    assertEquals(1, placed.images.size)
    // Ogni oggetto è nuovo (id diversi) ma ha la stessa punta, colore, spessore, nastro e attributi sconosciuti.
    for ((copy, original) in placed.strokes.zip(listOf(arrow, box, tape))) {
      assertNotEquals(original.id, copy.id)
      assertEquals(original.brush, copy.brush)
      assertEquals(original.color, copy.color)
      assertEquals(original.width, copy.width, 0f)
      assertEquals(original.tape, copy.tape)
      assertEquals(original.storedAttributes, copy.storedAttributes)
      assertNull(copy.audio)
      assertEquals(original.points.pressure(1), copy.points.pressure(1))
    }
    // Le distanze fra gli oggetti non cambiano.
    val dx = placed.strokes[0].points.x(0) - arrow.points.x(0)
    val dy = placed.strokes[0].points.y(0) - arrow.points.y(0)
    assertEquals(box.points.x(1) + dx, placed.strokes[1].points.x(1), 1e-3f)
    assertEquals(box.points.y(1) + dy, placed.strokes[1].points.y(1), 1e-3f)
    assertEquals(photo.left + dx, placed.images[0].left, 1e-3f)
    assertEquals(photo.top + dy, placed.images[0].top, 1e-3f)
    assertEquals(photo.asset, placed.images[0].asset)
    assertNotEquals(photo.id, placed.images[0].id)
    // Il centro della selezione va dove si incolla.
    assertEquals(540f, (clip.width / 2 + clip.left + dx), 1f)
    assertEquals(2000f, (clip.height / 2 + clip.top + dy), 1f)
  }

  /** Lotto CE · Moved to another page of its note it is still about the same minute. A voice which has been deleted is about nothing. */
  @Test fun whereItsVoiceIsAStrokeKeepsItsMinute() {
    val clip = requireNotNull(InkClip.capture(source, setOf("arrow")))
    fun audio(vararg voices: Pair<String, Long>) = InkClip.place(clip, NotePage(), SheetPoint(300.0, 300.0), voices.toMap())!!.strokes.single().audio
    assertEquals(AudioAnchor("part", 10, 20), audio("altra" to 5, "part" to 1_000))
    assertNull(audio("altra" to 1_000))
    assertNull(audio())
    // The recording ended a moment before the clock under the pen.
    assertEquals(AudioAnchor("part", 10, 15), audio("part" to 15))
  }

  @Test fun pastingNearAnEdgeStaysOnThePaperAndTooWideIsRefused() {
    val clip = requireNotNull(InkClip.capture(source, setOf("arrow", "box")))
    val placed = requireNotNull(InkClip.place(clip, NotePage(), SheetPoint(5.0, 5.0)))
    for (stroke in placed.strokes) for (i in 0 until stroke.points.size) {
      assertTrue(stroke.points.x(i) - stroke.width / 2 >= -1e-3f)
      assertTrue(stroke.points.y(i) - stroke.width / 2 >= -1e-3f)
    }
    assertNull(InkClip.place(clip, NotePage(width = 100f), SheetPoint(50.0, 50.0)))
    assertNull(InkClip.capture(source, setOf("missing")))
  }

  @Test fun aPasteIsOneUndoStepAndBringsThePhotoFile() {
    val clip = requireNotNull(InkClip.capture(source, setOf("arrow", "photo")))
    val note = NotebookDocument(pages = listOf(NotePage()))
    val session = NotebookSession(note) { saved, _ -> saved }
    val page = session.state.value.page
    val placed = requireNotNull(InkClip.place(clip, page, SheetPoint(540.0, 700.0)))
    val file = Files.createTempFile("clip", ".png").toFile().apply { writeBytes(ByteArray(1000)) }
    try {
      assertFalse(session.retains(photo.asset.sha256))
      assertEquals(PasteResult.PASTED, session.paste(page.id, placed.strokes, placed.images, mapOf(photo.asset.sha256 to file)))
      assertTrue(session.retains(photo.asset.sha256))
      val after = session.state.value.page
      assertEquals(1, after.strokes.size)
      assertEquals(1, after.images.size)
      session.undo()
      assertTrue(session.state.value.page.strokes.isEmpty())
      assertTrue(session.state.value.page.images.isEmpty())
      assertFalse(session.state.value.canUndo)
      assertTrue(file.exists())
    } finally {
      file.delete()
    }
    assertEquals(PasteResult.NO_PAGE, session.paste("altra pagina", placed.strokes, emptyList(), emptyMap()))
  }

  // Revisione M7: incollare rispetta il budget di modifica della nota, come duplicare e trasferire.
  @Test fun aPasteBeyondTheEditBudgetIsRefusedAndChangesNothing() {
    val clip = requireNotNull(InkClip.capture(source, setOf("arrow", "box", "tape")))
    val session = NotebookSession(NotebookDocument(pages = listOf(NotePage(strokes = listOf(far.copy(audio = null)))))) { saved, _ -> saved }
    val page = session.state.value.page
    val placed = requireNotNull(InkClip.place(clip, page, SheetPoint(540.0, 700.0)))
    assertEquals(PasteResult.LIMIT, session.paste(page.id, placed.strokes, emptyList(), emptyMap(), maxStrokes = 3))
    assertEquals(PasteResult.LIMIT, session.paste(page.id, placed.strokes, emptyList(), emptyMap(), maxPoints = 7))
    assertSame(page, session.state.value.page)
    assertFalse(session.state.value.canUndo)
    assertEquals(PasteResult.PASTED, session.paste(page.id, placed.strokes, emptyList(), emptyMap(), maxStrokes = 4,
      maxPoints = 8))
  }

  // Revisione L6: una foto senza file non lascia niente nella sessione.
  @Test fun aRefusedPasteLeavesNoPendingPhoto() {
    val clip = requireNotNull(InkClip.capture(source, setOf("photo")))
    val session = NotebookSession(NotebookDocument(pages = listOf(NotePage()))) { saved, _ -> saved }
    val page = session.state.value.page
    val placed = requireNotNull(InkClip.place(clip, page, SheetPoint(540.0, 700.0)))
    assertEquals(PasteResult.MISSING_FILES, session.paste(page.id, emptyList(), placed.images, emptyMap()))
    assertFalse(session.retains(photo.asset.sha256))
    val huge = placed.images.single().copy(width = 200_000f)
    val file = Files.createTempFile("clip", ".png").toFile().apply { writeBytes(ByteArray(1000)) }
    try {
      assertEquals(PasteResult.INVALID, session.paste(page.id, emptyList(), listOf(huge), mapOf(photo.asset.sha256 to file)))
      assertFalse(session.retains(photo.asset.sha256))
      assertSame(page, session.state.value.page)
    } finally {
      file.delete()
    }
  }
}

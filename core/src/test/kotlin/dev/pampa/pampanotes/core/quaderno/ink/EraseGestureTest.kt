package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import org.junit.Assert.*
import org.junit.Test

/** D41 · La gomma cancella mentre passa, e il gesto intero resta un solo passo. */
class EraseGestureTest {
  private fun line(id: String, y: Int, brush: Brush = Brush.FOUNTAIN, audio: AudioAnchor? = null) =
    PenStroke(id, brush, width = 2f, points = InkPoints.Builder().apply {
      for (i in 0..10) add(i * 10f, y.toFloat(), i * 100, 0.5f)
    }.build(), audio = audio)

  private val top = line("top", 0, audio = AudioAnchor("part", 4000, 5000))
  private val bottom = line("bottom", 40)
  private val marker = line("marker", 80, Brush.HIGHLIGHTER)
  private val tape = line("tape", 120, Brush.TAPE)
  private val page = NotePage(strokes = listOf(top, bottom, marker, tape))

  private fun down(x: Int) = listOf(SheetPoint(x.toDouble(), -20.0), SheetPoint(x.toDouble(), 140.0))

  @Test fun eachPassageErasesAtOnceAndOnlyAskedStrokesAreExamined() {
    val gesture = EraseGesture(page, 3f, highlighterOnly = false, wholeStroke = false)
    val asked = mutableListOf<String>()
    // Solo il tratto vicino al primo passaggio viene esaminato.
    assertTrue(gesture.extend(listOf(SheetPoint(50.0, -3.0), SheetPoint(50.0, 3.0))) { _, _, _, _ ->
      listOf(top).also { asked += it.map(PenStroke::id) }
    })
    assertEquals(listOf("top"), asked)
    val split = requireNotNull(gesture.piecesOf(top))
    assertEquals(2, split.size)
    assertEquals("top", split.first().id)
    assertNull(gesture.piecesOf(bottom))
    // La pagina di partenza non cambia finché il gesto non finisce.
    assertSame(page.strokes, gesture.base.strokes)
    assertFalse(gesture.extend(listOf(SheetPoint(50.0, 20.0))) { _, _, _, _ -> listOf(top, bottom) })
  }

  @Test fun theFinishedGestureMatchesTheErasedAreaAndMapsFragmentsToTheOriginalStroke() {
    val gesture = EraseGesture(page, 3f, highlighterOnly = false, wholeStroke = false)
    // Due passaggi sullo stesso tratto: il secondo taglia un frammento nato dal primo.
    gesture.extend(down(30))
    gesture.extend(listOf(SheetPoint(30.0, 140.0), SheetPoint(70.0, 140.0), SheetPoint(70.0, -20.0)))
    val result = gesture.result()
    val once = InkEdits.erase(page, down(30) + listOf(SheetPoint(70.0, 140.0), SheetPoint(70.0, -20.0)), 3f, false, false)
    // La stessa geometria e lo stesso audio di una gomma applicata in un colpo solo.
    assertEquals(once.strokes.map { it.brush to it.points }, result.strokes.map { it.brush to it.points })
    assertEquals(once.strokes.map { it.audio }, result.strokes.map { it.audio })
    assertEquals(listOf("top", "bottom", "marker", "tape"), result.strokes.map { it.id }.filter { it in setOf("top", "bottom", "marker", "tape") })
    assertEquals(result.strokes.map { it.id }.toSet().size, result.strokes.size)
    // Ogni frammento nuovo risale al tratto da cui viene, anche passando da un frammento intermedio.
    val parents = (result.strokes as ErasedStrokes).parents
    val fragments = result.strokes.filter { it.id !in setOf("top", "bottom", "marker", "tape") }
    assertTrue(fragments.isNotEmpty())
    for (fragment in fragments) assertTrue(parents[fragment.id] in setOf("top", "bottom", "marker", "tape"))
    assertTrue(fragments.all { it.id in parents })
  }

  @Test fun filtersAndWholeStrokeKeepTheirMeaning() {
    val highlighter = EraseGesture(page, 3f, highlighterOnly = true, wholeStroke = true)
    highlighter.extend(down(50))
    assertEquals(listOf(top, bottom, tape), highlighter.result().strokes)
    val tapes = EraseGesture(page, 3f, highlighterOnly = false, wholeStroke = false, tapeOnly = true)
    tapes.extend(down(50))
    assertEquals(listOf(top, bottom, marker), tapes.result().strokes.filter { it.brush != Brush.TAPE })
    assertTrue(tapes.result().strokes.any { it.brush == Brush.TAPE })
    val whole = EraseGesture(page, 3f, highlighterOnly = false, wholeStroke = true)
    whole.extend(down(50))
    assertTrue(whole.result().strokes.isEmpty())
    val nothing = EraseGesture(page, 3f, highlighterOnly = false, wholeStroke = false)
    nothing.extend(listOf(SheetPoint(500.0, 500.0)))
    assertSame(page, nothing.result())
  }

  @Test fun theWholeGestureIsOneUndoStep() {
    val document = NotebookDocument(pages = listOf(page))
    val session = NotebookSession(document) { saved, _ -> saved }
    val before = session.state.value.page
    val gesture = EraseGesture(before, 3f, highlighterOnly = false, wholeStroke = false)
    for (x in listOf(10, 30, 50, 70)) gesture.extend(down(x))
    assertNotNull(session.editFrom(before, gesture.result()))
    assertTrue(session.state.value.page.strokes.size > page.strokes.size)
    session.undo()
    assertEquals(page.strokes, session.state.value.page.strokes)
    assertFalse(session.state.value.canUndo)
  }

  // Revisione 9: se un passaggio dopo toglie tutto il pezzo che portava l'id, l'id passa al primo pezzo rimasto.
  @Test fun theOriginalIdMovesToTheFirstRemainingPieceAsInASingleErase() {
    val root = line("R", 0, audio = AudioAnchor("part", 4000, 5000))
    val one = NotePage(strokes = listOf(root))
    val gesture = EraseGesture(one, 3f, highlighterOnly = false, wholeStroke = false)
    gesture.extend(listOf(SheetPoint(50.0, -20.0), SheetPoint(50.0, 20.0)))
    gesture.extend(listOf(SheetPoint(-10.0, 20.0), SheetPoint(-10.0, 0.0), SheetPoint(44.0, 0.0)))
    val live = gesture.result()
    val once = InkEdits.erase(one, listOf(SheetPoint(50.0, -20.0), SheetPoint(50.0, 20.0), SheetPoint(-10.0, 20.0),
      SheetPoint(-10.0, 0.0), SheetPoint(44.0, 0.0)), 3f, false, false)
    assertEquals(once.strokes.map { it.points }, live.strokes.map { it.points })
    assertEquals("R", live.strokes.first().id)
    assertEquals(once.strokes.map { it.id }, live.strokes.map { it.id })
    assertEquals(once.strokes.map { it.audio }, live.strokes.map { it.audio })
  }

  // Revisione 10: una pagina cambiata a metà gesto tiene quello che è già sparito, senza ripassare il percorso.
  @Test fun rebasingOnAChangedPageCarriesWhatAlreadyDisappeared() {
    val gesture = EraseGesture(page, 3f, highlighterOnly = false, wholeStroke = false)
    gesture.extend(down(30))
    val moved = bottom.copy(points = InkPoints.Builder().apply { for (i in 0..10) add(i * 10f, 60f, i * 100, 0.5f) }.build())
    val arrived = line("arrived", 200)
    val synced = page.copy(strokes = listOf(top, moved, marker, tape, arrived))
    val rebased = gesture.rebase(synced)
    assertSame(synced, rebased.base)
    // Il tratto rimasto uguale resta tagliato; quello cambiato altrove e quello arrivato restano interi.
    assertEquals(gesture.piecesOf(top), rebased.piecesOf(top))
    assertNull(rebased.piecesOf(moved))
    assertNull(rebased.piecesOf(arrived))
    rebased.extend(listOf(SheetPoint(30.0, 140.0), SheetPoint(30.0, 250.0)))
    val result = rebased.result()
    assertTrue(result.strokes.any { it.id == "arrived" && it.points.size < arrived.points.size + 3 && it !== arrived })
    assertEquals(moved, result.strokes.single { it.id == "bottom" })
    assertTrue(result.strokes.count { it.id == "top" || (result.strokes as ErasedStrokes).parents[it.id] == "top" } == 2)
  }
}

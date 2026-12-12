package dev.pampa.pampanotes.core.quaderno.model

import org.junit.Assert.*
import org.junit.Test

class NotebookDocumentTest {
  private val point = InkPoints.Builder().apply { add(100f, 90f, 0) }.build()
  private val stroke = PenStroke(points = point)
  private val note = NotebookDocument(pages = listOf(NotePage(strokes = listOf(stroke))))

  @Test fun anEditToTextNeverMovesInk() {
    val page = note.pages.single()
    val updated = page.copy(text = PageText("Introduzione\n".repeat(50)))
    assertEquals(stroke, updated.strokes.single())
    assertEquals(100f, updated.strokes.single().points.x(0))
    assertNull(point.pressure(0))
  }

  @Test fun samplesDistinguishZeroAndNegativeOrientationsFromAbsentChannels() {
    val builder = InkPoints.Builder()
    builder.add(0f, 1f, 0, 0f, 0f, -1f)
    val first = builder.build()
    builder.add(2f, 3f, 50)
    assertEquals(1, first.size)
    assertEquals(0f, first.pressure(0))
    assertEquals(0f, first.tilt(0))
    assertEquals(-1f, first.orientation(0))
    assertNull(builder.build().orientation(1))
    assertThrows(IllegalArgumentException::class.java) { builder.add(Float.NaN, 0f, 51) }
    assertThrows(IllegalArgumentException::class.java) { builder.add(2f, 3f, 49) }
  }

  @Test fun identifiersAndGeometryMustBeValid() {
    note.validate()
    assertThrows(IllegalArgumentException::class.java) {
      note.copy(pages = listOf(note.pages.single().copy(strokes = listOf(stroke, stroke)))).validate()
    }
    assertThrows(IllegalArgumentException::class.java) {
      note.copy(pages = listOf(NotePage(width = Float.POSITIVE_INFINITY))).validate()
    }
    assertThrows(IllegalArgumentException::class.java) {
      note.copy(info = note.info.copy(id = "../outside")).validate()
    }
  }

  @Test fun spansCannotCrossUtf16SurrogatesOrExceedText() {
    val text = "Per 🧪"
    val bold = TextSpan(4, 6, TextStyle(bold = true))
    fun validate(span: TextSpan) = note.copy(pages = listOf(NotePage(text = PageText(text, listOf(span))))).validate()
    validate(bold)
    assertThrows(IllegalArgumentException::class.java) { validate(bold.copy(end = 5)) }
    assertThrows(IllegalArgumentException::class.java) { validate(bold.copy(start = -1)) }
    assertThrows(IllegalArgumentException::class.java) { validate(bold.copy(end = 7)) }
  }

  @Test fun assetsAreCountedOnceButImagePlacementsRemainDistinct() {
    val asset = Asset("a".repeat(64), 320, "image/png")
    val first = PageImage(asset = asset, left = 5f, top = 7f, width = 300f, height = 80f)
    val second = first.copy(id = newId(), left = 600f)
    val imageNote = note.copy(pages = listOf(NotePage(images = listOf(first, second))))
    imageNote.validate()
    assertEquals(listOf(asset), imageNote.assets())
    assertThrows(IllegalArgumentException::class.java) {
      imageNote.copy(pages = listOf(NotePage(images = listOf(first, second.copy(asset = asset.copy(bytes = 1)))))).validate()
    }
  }

  @Test fun aNativeAnchorCannotReferToTimeBeyondItsPart() {
    val part = RecordingPart("part", Asset("b".repeat(64), 100, "audio/mp4"), 1000)
    val voice = Recording(parts = listOf(part))
    val legal = AudioAnchor(part.id, 1000)
    note.copy(recordings = listOf(voice.copy(bookmarks = listOf(Bookmark(label = "", audio = legal))))).validate()
    val late = AudioAnchor(part.id, 1001)
    assertThrows(IllegalArgumentException::class.java) {
      note.copy(recordings = listOf(voice.copy(bookmarks = listOf(Bookmark(label = "", audio = late))))).validate()
    }
    assertThrows(IllegalArgumentException::class.java) {
      note.copy(recordings = listOf(voice), pages = listOf(NotePage(strokes = listOf(stroke.copy(audio = late))))).validate()
    }
  }
}

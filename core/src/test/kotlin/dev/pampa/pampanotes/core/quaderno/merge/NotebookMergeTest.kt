package dev.pampa.pampanotes.core.quaderno.merge

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import org.junit.Assert.*
import org.junit.Test

class NotebookMergeTest {
  private val original = Asset("a".repeat(64), 100, "application/zip")
  private val pdf = PdfBackground(Asset("b".repeat(64), 80, "application/pdf"), 2)
  private val image = PageImage("image", Asset("c".repeat(64), 50, "image/png"), 0f, 0f, 10f, 20f)
  private val part = RecordingPart("part", Asset("d".repeat(64), 60, "audio/mp4"), 400)
  private val audio = AudioAnchor(part.id, 10, 30)
  private val anchor = TextAnchor(0, 3, audio)
  private val version = RecordingVersion("v1", "abc", "local", listOf(anchor), listOf(VoiceSpan(0, 3, part.id, "A")))
  private val voice = Recording("voice", parts = listOf(part), versions = listOf(version), currentVersion = version.id,
    bookmarks = listOf(Bookmark("mark", "qui", audio)), startedAt = 42, manuallySelected = true)
  private val points = InkPoints.Builder().apply {
    add(1f, 2f, 0, 0.5f)
    add(8f, 9f, 20, 0.3f)
  }.build()
  private val stroke = PenStroke("ink", points = points)
  private val moved = stroke.copy(points = points.translated(5f, 7f))
  private val page = NotePage("sheet", strokes = listOf(stroke), pdf = pdf, images = listOf(image))
  private val base = NotebookDocument(
    info = NoteInfo("note", title = "Titolo", createdAt = 5),
    revision = 0, pages = listOf(page), originals = listOf(original),
  )

  private fun ink(vararg strokes: PenStroke) = base.copy(pages = listOf(page.copy(strokes = strokes.toList())))

  private fun merged(first: NotebookDocument, second: NotebookDocument, from: NotebookDocument = base): NotebookDocument {
    val result = NotebookMerge.reconcile(from, first, second)
    assertEquals(result, NotebookMerge.reconcile(from, second, first))
    assertTrue(result.toString(), result is MergeResult.Merged)
    return (result as MergeResult.Merged).note.also {
      it.validate()
      assertEquals(0L, it.revision)
    }
  }

  private fun conflict(first: NotebookDocument, second: NotebookDocument, from: NotebookDocument = base) {
    fun check(a: NotebookDocument, b: NotebookDocument): List<String> {
      val result = NotebookMerge.reconcile(from, a, b)
      assertTrue(result.toString(), result is MergeResult.Conflict)
      result as MergeResult.Conflict
      assertSame(a, result.first)
      assertSame(b, result.second)
      assertTrue(result.conflicts.isNotEmpty())
      return result.conflicts
    }
    assertEquals(check(first, second), check(second, first))
  }

  @Test fun concurrentInkKeepsStackingOrderAndSurvivesDuplicateDelivery() {
    val z = stroke.copy(id = "z")
    val a = stroke.copy(id = "a")
    val b = stroke.copy(id = "b")
    val left = ink(stroke, z, a)
    val right = ink(stroke, b)
    val result = merged(left, right)
    val strokes = result.pages.single().strokes
    assertEquals(stroke, strokes.first())
    assertEquals(listOf(z, a), strokes.filter { it == z || it == a })
    assertEquals(4, strokes.size)
    assertEquals(setOf(stroke, z, a, b), strokes.toSet())
    assertEquals(result, merged(result, left))
    assertEquals(result, merged(result, right))
    assertEquals(result, merged(result, result))
  }

  @Test fun identicalNewIdentityIsOneObjectAndDifferentContentIsAConflict() {
    val shared = stroke.copy(id = "new")
    val left = ink(stroke, shared)
    assertEquals(left, merged(left, left))
    conflict(left, ink(stroke, shared.copy(color = 40)))
  }

  @Test fun incompatibleLayerOrdersAreNotSilentlySorted() {
    val a = stroke.copy(id = "a")
    val b = stroke.copy(id = "b")
    conflict(ink(stroke, a, b), ink(stroke, b, a))
  }

  @Test fun colorAndGeometryComposeRegardlessOfClocksOrLocalRevisions() {
    val left = ink(stroke.copy(color = 17)).copy(info = base.info.copy(updatedAt = Long.MAX_VALUE), revision = 100)
    val right = ink(moved).copy(info = base.info.copy(updatedAt = 0), revision = 4)
    val result = merged(left, right)
    assertEquals(moved.copy(color = 17), result.pages.single().strokes.single())
    assertEquals(result, merged(result, left))
    assertEquals(result, merged(result, right))
  }

  @Test fun divergentMovesColorsAndAmbiguousFragmentsRetainBothSnapshots() {
    val other = stroke.copy(points = points.translated(-5f, 2f))
    conflict(ink(moved), ink(other).copy(revision = 100, info = base.info.copy(updatedAt = Long.MAX_VALUE)))
    conflict(ink(stroke.copy(color = 1)), ink(stroke.copy(color = 2)))
    val cut = stroke.copy(points = InkPoints.Builder().apply { add(1f, 2f, 0) }.build())
    conflict(ink(cut, stroke.copy(id = "tail")), ink(moved))
    conflict(ink(cut.copy(id = "head"), stroke.copy(id = "tail")), ink(moved))
  }

  @Test fun recoloringOnlyTheFirstFragmentWouldLosePartOfTheChange() {
    val cut = stroke.copy(points = InkPoints.Builder().apply {
      add(1f, 2f, 0, 0.5f)
      add(4f, 5f, 9, 0.4f)
    }.build())
    conflict(ink(cut, stroke.copy(id = "tail")), ink(stroke.copy(color = 17)))
  }

  @Test fun textStylesParagraphsAndAnchorsStayTogetherAndOnlyExplicitInkMotionApplies() {
    val style = ParagraphStyle(indent = 2, list = ParagraphList.NUMBERED)
    val text = PageText("abc\ndef", listOf(TextSpan(1, 3, TextStyle(bold = true))), listOf(anchor),
      listOf(ParagraphSpan(0, style, numberStart = 3), ParagraphSpan(4, style, continuation = true)))
    val left = base.copy(pages = listOf(page.copy(text = text)), recordings = listOf(voice))
    val result = merged(left, ink(moved))
    assertEquals(left.copy(pages = listOf(page.copy(text = text, strokes = listOf(moved)))), result)
    assertEquals(left, merged(left, base))
  }

  @Test fun contestedTextIncludesStylesAndParagraphOnlyChanges() {
    val text = PageText("abc")
    fun withText(value: PageText) = base.copy(pages = listOf(page.copy(text = value)))
    val from = withText(text)
    val bold = text.copy(spans = listOf(TextSpan(0, 3, TextStyle(bold = true))))
    val centered = text.copy(paragraphs = listOf(ParagraphSpan(0, ParagraphStyle(ParagraphAlignment.CENTER))))
    conflict(withText(PageText("abcd")), withText(PageText("ab")), from)
    conflict(withText(bold), withText(centered), from)
    conflict(withText(centered), withText(text.copy(paragraphs = listOf(ParagraphSpan(0, ParagraphStyle(indent = 1))))), from)
  }

  @Test fun movingTheNoteKeepsTheWholeRecordingAndItsLinks() {
    val relocated = base.copy(info = base.info.copy(folderId = "folder"))
    val recorded = ink(stroke.copy(audio = audio)).copy(recordings = listOf(voice))
    val result = merged(relocated, recorded)
    assertEquals(recorded.copy(info = relocated.info), result)
    assertEquals(setOf(original, image.asset, pdf.asset, part.asset), result.assets().toSet())
    conflict(relocated, base.copy(info = base.info.copy(folderId = "other")))
  }

  @Test fun manualSelectionCannotBeReassignedToAConcurrentAutomaticVersion() {
    val from = base.copy(recordings = listOf(voice.copy(manuallySelected = false)))
    val manual = base.copy(recordings = listOf(voice))
    val newer = version.copy(id = "v2", text = "xyz")
    val automatic = from.copy(recordings = listOf(from.recordings.single().copy(
      versions = listOf(version, newer), currentVersion = newer.id)))
    conflict(manual, automatic, from)
  }

  @Test fun reorderAndAnnotationFollowPageIdentityWhileDeletionAndAnnotationConflict() {
    val blank = NotePage("blank")
    val from = base.copy(paginated = true, pages = listOf(page, blank))
    val annotated = page.copy(strokes = listOf(stroke, moved.copy(id = "added")))
    val written = from.copy(pages = listOf(annotated, blank))
    val reordered = from.copy(pages = listOf(blank, page))
    assertEquals(listOf(blank, annotated), merged(reordered, written, from).pages)
    val removed = from.copy(pages = listOf(blank), originals = listOf(original, pdf.asset, image.asset))
    conflict(removed, written, from)
    assertEquals(removed, merged(removed, from, from))
    conflict(base.copy(pages = listOf(page.copy(pdf = pdf.copy(index = 1)))), ink(moved))
  }

  @Test fun removedObjectsStayDeletedUnlessThereIsACompetingEdit() {
    val withoutImage = base.copy(pages = listOf(page.copy(images = emptyList())))
    val imageMoved = base.copy(pages = listOf(page.copy(images = listOf(image.copy(left = 3f)))))
    conflict(withoutImage, imageMoved)
    conflict(ink(), ink(moved))
    assertEquals(ink(), merged(ink(), base))
    val renamed = base.copy(info = base.info.copy(title = "Altro"))
    assertEquals(ink().copy(info = renamed.info), merged(ink(), renamed))
    assertEquals(ink().copy(pages = listOf(page.copy(strokes = emptyList(), images = emptyList()))),
      merged(ink(), withoutImage))
  }

  @Test fun movingAnObjectToAnotherPageCannotUndoConcurrentRemoval() {
    val blank = NotePage("blank")
    val from = base.copy(paginated = true, pages = listOf(page, blank))
    val empty = page.copy(strokes = emptyList())
    val deleted = from.copy(pages = listOf(empty, blank))
    val relocated = from.copy(pages = listOf(empty, blank.copy(strokes = listOf(stroke))))
    conflict(deleted, relocated, from)
  }

  @Test fun anIndependentAdditionDoesNotBringBackARemovedStrokeOrReuseItsId() {
    val added = stroke.copy(id = "new")
    val result = merged(ink(), ink(stroke, added))
    assertEquals(ink(added), result)
    assertEquals(result, merged(result, ink()))
    assertEquals(result, merged(result, ink(stroke, added)))
    val reused = page.copy(strokes = emptyList(), images = listOf(image, image.copy(id = stroke.id)))
    conflict(ink(), base.copy(pages = listOf(reused)))
  }

  @Test fun trashAndOfflineChangesRequireAChoiceEvenWithAnIncorrectClock() {
    val trashed = base.copy(info = base.info.copy(trashedAt = 3))
    assertEquals(trashed, merged(trashed, base))
    conflict(trashed, ink(moved).copy(info = base.info.copy(updatedAt = Long.MAX_VALUE)))
    conflict(trashed, base.copy(recordings = listOf(voice)))
    conflict(trashed, base.copy(info = base.info.copy(trashedAt = 4)))
    conflict(trashed, base, trashed)
  }

  @Test fun aNewLinkCannotOutliveItsRecordingOrSilentlyChangeAudio() {
    val from = base.copy(recordings = listOf(voice))
    val linked = ink(stroke.copy(audio = audio)).copy(recordings = listOf(voice))
    conflict(base, linked, from)
    val replacement = part.copy(asset = part.asset.copy(sha256 = "e".repeat(64)))
    conflict(from.copy(recordings = listOf(voice.copy(parts = listOf(replacement)))), linked, from)
  }

  @Test fun independentValidBranchesMayFormAnInvalidDocument() {
    val duplicate = ink(stroke, stroke.copy(id = voice.id))
    conflict(duplicate, base.copy(recordings = listOf(voice)))
    val inconsistent = base.copy(originals = listOf(original, part.asset.copy(bytes = 100)))
    conflict(inconsistent, base.copy(recordings = listOf(voice)))
    conflict(base.copy(originals = listOf(original.copy(bytes = 101))), ink(moved))
  }

  @Test fun twoIndependentPageRemovalsCannotProduceAnEmptyNotebook() {
    val blank = NotePage("blank")
    val from = base.copy(paginated = true, pages = listOf(page, blank))
    conflict(from.copy(pages = listOf(blank)), from.copy(pages = listOf(page)), from)
  }

  @Test fun rejectMismatchedNotesInvalidGraphsAndDraftsBeforeAnyShortcut() {
    val other = base.copy(info = base.info.copy(id = "unrelated"))
    val draft = base.copy(draft = CaptureDraft("capture", "pending", startedAt = 1))
    val dangling = ink(stroke.copy(audio = audio))
    val noSelection = base.copy(recordings = listOf(voice.copy(versions = emptyList(), currentVersion = null)))
    for (bad in listOf(other, draft, dangling, ink(stroke, stroke), noSelection)) {
      assertThrows(IllegalArgumentException::class.java) { NotebookMerge.reconcile(bad, base, base) }
      assertThrows(IllegalArgumentException::class.java) { NotebookMerge.reconcile(base, bad, base) }
      assertThrows(IllegalArgumentException::class.java) { NotebookMerge.reconcile(base, base, bad) }
    }
  }

  @Test fun sameTimestampsAndPressureDoNotMakeACutIntoATranslation() {
    fun segment(a: Float, b: Float, id: String = "ink") = stroke.copy(id = id, points = InkPoints.Builder().apply {
      add(a, 0f, 0, .6f)
      add(b, 0f, 0, .6f)
    }.build())
    val before = segment(0f, 20f)
    val partial = ink(segment(0f, 8f), segment(12f, 20f, "split"))
    conflict(partial, ink(before.copy(color = 17)), ink(before))
  }
}

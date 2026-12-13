package dev.pampa.pampanotes.core.quaderno.conversion

import dev.pampa.pampanotes.core.quaderno.conversion.SamsungArea.*
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class SamsungChangesTest {
  private val original = Asset("a".repeat(64), 100, "application/sdocx")
  private val image = PageImage("photo", Asset("c".repeat(64), 30, "image/png"), 10f, 20f, 30f, 40f)
  private val pdf = PdfBackground(Asset("d".repeat(64), 50, "application/pdf"), 0)
  private val part = RecordingPart("part", Asset("e".repeat(64), 80, "audio/mp4"), 700)
  private val voice = Recording("voice", "Lezione", listOf(part))
  private val mark = AudioAnchor(part.id, 100, 200)
  private val stroke = PenStroke("ink", points = InkPoints.Builder().apply { add(10f, 1250f, 0, .4f) }.build())
  private val page = NotePage("sheet", text = PageText("Prima"))
  private val base = NotebookDocument(
    NoteInfo("old", "Titolo", createdAt = 10, conversion = ConversionNotice()),
    pages = listOf(page), originals = listOf(original),
  )

  private fun NotebookDocument.export() = copy(
    info = info.copy(id = "new", createdAt = 20, updatedAt = 20),
    pages = pages.map { sheet ->
      sheet.copy(id = "new_${sheet.id}", strokes = sheet.strokes.map { it.copy(id = "new_${it.id}") },
        images = sheet.images.map { it.copy(id = "new_${it.id}") })
    },
    recordings = recordings.map { session ->
      session.copy(id = "new_${session.id}", parts = session.parts.map { it.copy(id = "new_${it.id}") })
    },
    originals = listOf(original.copy(sha256 = "b".repeat(64))),
  )

  private fun SamsungChanges.copyOrFail(): NotebookDocument {
    assertEquals(emptySet<SamsungArea>(), conflicts)
    return requireNotNull(merged).also { it.validate() }
  }

  private fun SamsungChanges.reject(area: SamsungArea) {
    assertTrue(conflicts.toString(), area in conflicts)
    assertNull(merged)
  }

  @Test fun newSourceTextKeepsLocalInkOrganizationAndOnlyTheNewOriginal() {
    val mine = base.copy(revision = 8, pages = listOf(page.copy(strokes = listOf(stroke))),
      info = base.info.copy(folderId = "folder", pinned = true, tags = setOf("fisica"), cover = Cover.HILLS))
    val updated = base.copy(info = base.info.copy(title = "Lezione due"),
      pages = listOf(page.copy(text = PageText("Seconda")))).export()
    val result = samsungChanges(base, mine, updated)
    assertEquals(setOf(TITLE, TEXT), result.source)
    assertEquals(setOf(INK), result.local)
    assertEquals(setOf(0), result.changedPages)
    assertEquals(updated.copy(
      info = updated.info.copy(folderId = "folder", pinned = true, tags = setOf("fisica"), cover = Cover.HILLS),
      pages = listOf(updated.pages.single().copy(strokes = listOf(stroke))),
    ), result.copyOrFail())
  }

  @Test fun continuousSheetsKeepBothExtensionsWithNewSourceInkAndLocalText() {
    val mine = base.copy(pages = listOf(page.copy(text = PageText("Appunti"), height = 3400f, paper = Paper.GRID)))
    val updated = base.copy(pages = listOf(page.copy(strokes = listOf(stroke), height = 2300f))).export()
    val changes = samsungChanges(base, mine, updated)
    assertEquals(setOf(INK, SIZE), changes.source)
    assertEquals(setOf(TEXT, PAPER, SIZE), changes.local)
    assertEquals(updated.pages.single().copy(height = 3400f, paper = Paper.GRID, text = PageText("Appunti")),
      changes.copyOrFail().pages.single())
  }

  @Test fun changesToTheSameAreaOnDifferentPagesStayIndependent() {
    val second = page.copy(id = "two")
    val before = base.copy(paginated = true, pages = listOf(page, second))
    val mine = before.copy(pages = listOf(page.copy(text = PageText()), second))
    val updated = before.copy(pages = listOf(page, second.copy(text = PageText("Due")))).export()
    val changes = samsungChanges(before, mine, updated)
    assertEquals(setOf(TEXT), changes.source)
    assertEquals(setOf(TEXT), changes.local)
    assertEquals(setOf(1), changes.changedPages)
    assertEquals(listOf(updated.pages[0].copy(text = PageText()), updated.pages[1]), changes.copyOrFail().pages)
  }

  @Test fun regeneratedIdsDoNotRestoreLocalDeletionsOrDuplicateMedia() {
    val before = base.copy(pages = listOf(page.copy(images = listOf(image), strokes = listOf(stroke))),
      recordings = listOf(voice))
    val updated = before.copy(info = before.info.copy(title = "Nuovo")).export()
    val mine = base.copy(revision = 2)
    val changes = samsungChanges(before, mine, updated)
    assertEquals(setOf(TITLE), changes.source)
    assertEquals(setOf(INK, IMAGES, AUDIO), changes.local)
    assertTrue(changes.changedPages.isEmpty())
    val copy = changes.copyOrFail()
    assertEquals(listOf(page.copy(id = "new_sheet")), copy.pages)
    assertTrue(copy.recordings.isEmpty())
    assertEquals(updated.originals, copy.assets())
  }

  @Test fun simultaneousDivergentEditsAreReportedEvenForStylesCropAndPointDataOnly() {
    val before = base.copy(pages = listOf(page.copy(images = listOf(image), strokes = listOf(stroke))))
    val mine = before.copy(info = base.info.copy(title = "Locale"), pages = listOf(page.copy(
      text = page.text.copy(spans = listOf(TextSpan(0, 1, TextStyle(bold = true)))),
      images = listOf(image.copy(crop = Crop(right = .8f))), strokes = emptyList())))
    val pressure = InkPoints.Builder().apply { add(10f, 1250f, 0, .5f) }.build()
    val updated = before.copy(info = base.info.copy(title = "Fonte"), pages = listOf(page.copy(
      text = page.text.copy(paragraphs = listOf(ParagraphSpan(0, ParagraphStyle(indent = 1)))),
      images = listOf(image.copy(rotation = 90f)), strokes = listOf(stroke.copy(points = pressure))))).export()
    val changes = samsungChanges(before, mine, updated)
    assertEquals(setOf(TITLE, TEXT, IMAGES, INK), changes.conflicts)
    assertEquals(changes.conflicts, changes.source)
    assertEquals(changes.conflicts, changes.local)
    assertEquals(setOf(0), changes.changedPages)
    assertNull(changes.merged)
  }

  @Test fun neverClipAnnotationsOrChangeThePdfUnderThem() {
    val mine = base.copy(pages = listOf(page.copy(strokes = listOf(stroke))))
    val short = base.copy(pages = listOf(page.copy(height = 900f)))
    samsungChanges(base, mine, short.export()).reject(SIZE)
    samsungChanges(base, short, mine.export()).reject(SIZE)
    val before = base.copy(pages = listOf(page.copy(pdf = pdf)))
    val annotated = before.copy(pages = listOf(page.copy(pdf = pdf, strokes = listOf(stroke))))
    val replaced = before.copy(pages = listOf(page.copy(pdf = pdf.copy(index = 1))))
    samsungChanges(before, annotated, replaced.export()).reject(PDF)
    samsungChanges(before, replaced, annotated.export()).reject(PDF)
  }

  @Test fun evenUneditedInkCanBeCutOffByASmallerExport() {
    val annotated = page.copy(strokes = listOf(stroke))
    val before = base.copy(pages = listOf(annotated))
    val updated = before.copy(pages = listOf(annotated.copy(height = 900f))).export()
    samsungChanges(before, before, updated).reject(SIZE)
  }

  @Test fun aNewPdfCanReplaceABareBackgroundButNotOneUnderRetainedAnnotations() {
    val bare = NotePage("sheet", pdf = pdf)
    val before = base.copy(pages = listOf(bare))
    val updated = before.copy(pages = listOf(bare.copy(pdf = pdf.copy(index = 1)))).export()
    assertEquals(updated, samsungChanges(before, before, updated).copyOrFail())
    val ink = listOf(stroke)
    val annotated = before.copy(pages = listOf(bare.copy(strokes = ink)))
    val changed = annotated.copy(pages = listOf(bare.copy(strokes = ink, pdf = pdf.copy(index = 1)))).export()
    samsungChanges(annotated, annotated, changed).reject(PDF)
  }

  @Test fun localFiguresStayLinkedOnlyToTheirOwnImage() {
    val before = base.copy(pages = listOf(page.copy(images = listOf(image))))
    val linked = PageText("x\n", figures = listOf(TextFigure(1, 50, image.id)))
    val mine = before.copy(pages = listOf(before.pages.single().copy(text = linked)))
    val result = samsungChanges(before, mine, before.export()).copyOrFail().pages.single()
    assertEquals(linked, result.text)
    assertEquals(image, result.images.single())
    val lost = samsungChanges(before, mine, base.export())
    assertNull(lost.merged)
    assertTrue(lost.conflicts.isNotEmpty())
    val different = image.copy(asset = image.asset.copy(sha256 = "f".repeat(64)))
    val reused = base.export().copy(pages = listOf(page.copy(id = "new_sheet", images = listOf(different))))
    samsungChanges(before, mine, reused).reject(IMAGES)
  }

  @Test fun aRegeneratedImageIdIsNotAnEditToItsFigure() {
    val linked = PageText("x\n", figures = listOf(TextFigure(1, 50, image.id)))
    val before = base.copy(pages = listOf(page.copy(text = linked, images = listOf(image))))
    val exported = before.export()
    val refreshed = linked.copy(figures = listOf(TextFigure(1, 50, "new_photo")))
    val updated = exported.copy(pages = listOf(exported.pages.single().copy(text = refreshed)))
    val changes = samsungChanges(before, before, updated)
    assertTrue(changes.changedPages.isEmpty())
    assertTrue(changes.source.isEmpty())
    assertEquals(linked, changes.copyOrFail().pages.single().text)
  }

  @Test fun identicalConcurrentEditsAndNewIdsDoNotDuplicateObjects() {
    val mine = base.copy(pages = listOf(page.copy(strokes = listOf(stroke), images = listOf(image))))
    val changes = samsungChanges(base, mine, mine.export())
    assertEquals(setOf(INK, IMAGES), changes.source)
    assertEquals(changes.local, changes.source)
    assertEquals(mine.pages.single().copy(id = "new_sheet"), changes.copyOrFail().pages.single())
  }

  @Test fun anUnchangedSourceRecordingKeepsLocalCorrectionsBookmarksAndAnchors() {
    val before = base.copy(recordings = listOf(voice))
    val range = TextAnchor(0, 1, mark)
    val version = RecordingVersion("v", "Correzione", "manuale", listOf(range),
      listOf(VoiceSpan(0, 1, part.id, "Docente")))
    val corrected = voice.copy(versions = listOf(version), currentVersion = version.id, manuallySelected = true,
      bookmarks = listOf(Bookmark("bookmark", "Qui", mark)))
    val take = part.copy(id = "take", asset = part.asset.copy(sha256 = "f".repeat(64)))
    val extra = Recording("second", parts = listOf(take))
    val mine = before.copy(recordings = listOf(corrected, extra),
      pages = listOf(page.copy(strokes = listOf(stroke.copy(audio = mark)))))
    val updated = before.copy(pages = listOf(page.copy(text = PageText("Aggiornato")))).export()
    val changes = samsungChanges(before, mine, updated)
    assertEquals(setOf(TEXT), changes.source)
    assertEquals(setOf(INK, AUDIO), changes.local)
    val copy = changes.copyOrFail()
    assertEquals(mine.recordings, copy.recordings)
    assertEquals(mark, copy.pages.single().strokes.single().audio)
    assertEquals(3, copy.assets().size)
    samsungChanges(before, mine, base.export()).reject(AUDIO)
  }

  @Test fun sourceAudioUsesOrderedPartsAndDoesNotRedirectLocalLinksEvenIfIdsCoincide() {
    val other = part.copy(id = "other", durationMs = 1000)
    val before = base.copy(recordings = listOf(voice.copy(parts = listOf(part, other))))
    val updated = before.copy(recordings = listOf(voice.copy(parts = listOf(other, part)))).export()
    val changes = samsungChanges(before, before, updated)
    assertEquals(setOf(AUDIO), changes.source)
    assertTrue(changes.changedPages.isEmpty())
    assertEquals(updated.recordings, changes.copyOrFail().recordings)
    val linked = before.copy(pages = listOf(page.copy(text = page.text.copy(anchors = listOf(TextAnchor(0, 1, mark))))))
    val reused = updated.copy(recordings = listOf(voice.copy(parts = listOf(other, part))))
    samsungChanges(before, linked, reused).reject(AUDIO)
    samsungChanges(before, base, updated).reject(AUDIO)
  }

  @Test fun unresolvedCountsCannotProveWhichObjectsWereLost() {
    val before = base.copy(pages = listOf(page.copy(images = listOf(image))))
    val incomplete = base.copy(info = base.info.copy(conversion = ConversionNotice(missingImages = 1)))
    val changes = samsungChanges(before, before, incomplete.export())
    assertEquals(setOf(IMAGES, UNRESOLVED), changes.source)
    assertEquals(setOf(0), changes.changedPages)
    changes.reject(UNRESOLVED)
    val partial = before.copy(info = incomplete.info)
    samsungChanges(partial, partial, incomplete.export()).reject(UNRESOLVED)
    val skipped = base.copy(info = base.info.copy(conversion = ConversionNotice(skippedObjects = 1)))
    samsungChanges(skipped, skipped, skipped.export()).reject(UNRESOLVED)
  }

  @Test fun anUnconfirmedTimingNoticeIsKeptWithoutInventingLinks() {
    val updated = base.copy(info = base.info.copy(conversion = ConversionNotice(uncertainTiming = true)),
      recordings = listOf(voice)).export()
    val changes = samsungChanges(base, base, updated)
    assertEquals(updated, changes.copyOrFail())
    assertTrue(changes.changedPages.isEmpty())
  }

  @Test fun draftsTrashMissingMediaAndUnloadedVersionsCannotBeCopied() {
    val pending = voice.copy(deferred = listOf(DeferredVersion("pending", 0, "0".repeat(64))))
    val unavailable = listOf(
      base.copy(draft = CaptureDraft()),
      base.copy(info = base.info.copy(trashedAt = 12)),
      base.copy(missingMedia = setOf(original.sha256)),
      base.copy(recordings = listOf(pending)),
      base.copy(recordings = listOf(voice.copy(manuallySelected = true))),
    )
    for (mine in unavailable) samsungChanges(base, mine, base.export()).reject(UNRESOLVED)
  }

  @Test fun invalidCombinedIdsAndDanglingLinksAreExplicitConflicts() {
    val ink = base.copy(pages = listOf(page.copy(strokes = listOf(stroke.copy(id = "new_sheet")))))
    samsungChanges(base, ink, base.export()).reject(UNRESOLVED)
    val invalid = base.copy(pages = listOf(page.copy(strokes = listOf(stroke.copy(audio = mark)))))
    samsungChanges(base, invalid, base.export()).reject(UNRESOLVED)
  }

  @Test fun cancellationPropagatesDuringALongPageComparison() {
    val many = List(4000) { stroke.copy(id = "stroke_$it") }
    val before = base.copy(pages = listOf(page.copy(strokes = many)))
    val updated = before.export()
    var calls = 0
    assertThrows(CancellationException::class.java) {
      samsungChanges(before, before, updated) { if (++calls == 10) throw CancellationException() }
    }
  }

  @Test fun anObjectMovedToDifferentSheetsCannotAppearTwice() {
    val second = NotePage("sheet2")
    val third = NotePage("sheet3")
    val first = page.copy(images = listOf(image), strokes = listOf(stroke))
    val reference = base.copy(pages = listOf(first, second, third), paginated = true)
    val mine = reference.copy(pages = listOf(page, second.copy(images = listOf(image), strokes = listOf(stroke)), third))
    val theirs = reference.copy(pages = listOf(page, second, third.copy(
      images = listOf(image.copy(left = 70f)), strokes = listOf(stroke.copy(width = 5f))))).export()
    val result = samsungChanges(reference, mine, theirs)
    result.reject(INK)
    result.reject(IMAGES)
    val same = samsungChanges(reference, mine, mine.export()).copyOrFail()
    assertEquals(1, same.pages.sumOf { it.strokes.size })
    assertEquals(1, same.pages.sumOf { it.images.size })
  }

  @Test fun aMoveDoesNotUndeleteTheOtherVersionsObject() {
    val second = NotePage("sheet2")
    val original = base.copy(pages = listOf(page.copy(images = listOf(image)), second), paginated = true)
    val deleted = original.copy(pages = listOf(page, second))
    val moved = original.copy(pages = listOf(page, second.copy(images = listOf(image.copy(top = 80f)))))
    samsungChanges(original, deleted, moved.export()).reject(IMAGES)
    samsungChanges(original, moved, deleted.export()).reject(IMAGES)
  }

  // Recensione N2a · Le pagine si accoppiano per identità, non per posizione: riordinare, duplicare o eliminare qui
  // non deve mai dare a una pagina il contenuto di un'altra.
  private val second = NotePage("other", text = PageText("Seconda pagina"))
  private val book = base.copy(paginated = true, pages = listOf(page, second))

  @Test fun aLocalReorderKeepsEachPageWithItsOwnContent() {
    val mine = book.copy(pages = listOf(second, page.copy(strokes = listOf(stroke))))
    val updated = book.copy(pages = listOf(page.copy(text = PageText("Prima, corretta")), second)).export()
    val changes = samsungChanges(book, mine, updated)
    val merged = changes.copyOrFail()
    assertEquals(listOf("new_other", "new_sheet"), merged.pages.map { it.id })
    assertEquals(PageText("Seconda pagina"), merged.pages[0].text)
    assertEquals(PageText("Prima, corretta"), merged.pages[1].text)
    assertEquals(listOf(stroke), merged.pages[1].strokes)
    assertTrue(merged.pages[0].strokes.isEmpty())
    assertEquals(setOf(INK, PAGES), changes.local)
    // Le pagine cambiate si contano nel file Samsung, dove l'utente le ha cambiate.
    assertEquals(setOf(0), changes.changedPages)
  }

  @Test fun aLocalDuplicateStaysALocalPageWithItsOwnIdentity() {
    val mine = book.copy(pages = listOf(page, page.copy(id = "copy"), second))
    val updated = book.copy(pages = listOf(page, second.copy(text = PageText("Seconda, corretta")))).export()
    val merged = samsungChanges(book, mine, updated).copyOrFail()
    assertEquals(3, merged.pages.size)
    assertEquals("new_sheet", merged.pages[0].id)
    assertEquals(PageText("Prima"), merged.pages[1].text)
    assertFalse(merged.pages[1].id in setOf("sheet", "new_sheet", "other", "new_other"))
    assertEquals("new_other", merged.pages[2].id)
    assertEquals(PageText("Seconda, corretta"), merged.pages[2].text)
  }

  @Test fun aLocallyDeletedPageStaysDeletedUnlessTheFileChangedIt() {
    val mine = book.copy(pages = listOf(page))
    val retitled = book.copy(info = book.info.copy(title = "Nuovo titolo")).export()
    val kept = samsungChanges(book, mine, retitled).copyOrFail()
    assertEquals(listOf("new_sheet"), kept.pages.map { it.id })
    assertEquals("Nuovo titolo", kept.info.title)
    val edited = book.copy(pages = listOf(page, second.copy(text = PageText("Seconda, corretta")))).export()
    val refused = samsungChanges(book, mine, edited)
    refused.reject(PAGES)
    assertEquals(setOf(1), refused.changedPages)
  }
}

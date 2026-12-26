package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NotebookSessionTest {
  @get:Rule val folder = TemporaryFolder()

  @Test fun rapidChangesDuringAWriteKeepTheLastAction() = runBlocking {
    val store = NotebookStore(folder.newFolder())
    val entered = CountDownLatch(1)
    val resume = CountDownLatch(1)
    val saved = store.save(NotebookDocument())
    val session = NotebookSession(saved) { note, assets ->
      entered.countDown()
      check(resume.await(10, TimeUnit.SECONDS))
      store.save(note, assets)
    }
    session.rename("first")
    assertTrue(entered.await(5, TimeUnit.SECONDS))
    repeat(25) { index -> session.rename("title " + index) }
    assertEquals(SaveState.SAVING, session.state.value.save)
    resume.countDown()
    assertTrue(withTimeout(10_000) { session.flush() })
    assertEquals("title 24", store.load(saved.info.id).info.title)
    assertEquals(3L, store.load(saved.info.id).revision)
  }

  @Test fun aWordAndAStrokeUndoInTheSameHistory() = runBlocking {
    val store = NotebookStore(folder.newFolder())
    val first = store.save(NotebookDocument())
    val page = first.pages.single()
    val session = NotebookSession(first, store::save)
    session.edit(page.copy(text = PageText("a")), 100)
    session.edit(page.copy(text = PageText("ab")), 180)
    val drawing = session.state.value.page.copy(strokes = listOf(PenStroke(
      points = InkPoints.Builder().apply { add(24f, 50f, 0) }.build())))
    session.edit(drawing, 190)
    session.undo()
    assertEquals("ab", session.state.value.page.text.value)
    assertTrue(session.state.value.page.strokes.isEmpty())
    session.undo()
    assertEquals(page, session.state.value.page)
    session.redo()
    session.redo()
    assertTrue(withTimeout(10_000) { session.flush() })
    assertEquals(drawing, store.load(first.info.id).pages.single())
  }

  @Test fun aFailedSaveDoesNotClaimSuccessAndCanBeRetried() = runBlocking {
    var fail = true
    val session = NotebookSession(NotebookDocument()) { note, _ ->
      if (fail) throw IOException("full")
      note.copy(revision = 1L)
    }
    session.rename("Keep")
    assertFalse(withTimeout(5000) { session.flush() })
    assertEquals(SaveState.FAILED, session.state.value.save)
    assertEquals("Keep", session.state.value.document.info.title)
    fail = false
    session.retry()
    assertTrue(withTimeout(5000) { session.flush() })
    assertEquals(1L, session.state.value.document.revision)
  }

  @Test fun extendingPaperNeverCreatesAnUndoStepOrDeletesRedo() = runBlocking {
    val store = NotebookStore(folder.newFolder())
    val saved = store.save(NotebookDocument())
    val session = NotebookSession(saved, store::save)
    session.edit(session.state.value.page.copy(text = PageText("Riga\n".repeat(150))))
    session.edit(session.state.value.page.copy(height = 5000f))
    session.undo()
    assertEquals("", session.state.value.page.text.value)
    assertTrue(session.state.value.canRedo)
    session.edit(session.state.value.page.copy(height = 6000f))
    assertTrue(session.state.value.canRedo)
    session.redo()
    assertEquals(150, session.state.value.page.text.value.count { it == '\n' })
    assertTrue(session.flush())
  }

  @Test fun splittingAPageKeepsInkAndDoesNotSplitTheTextStyleOrAnchor() = runBlocking {
    val style = TextStyle(bold = true)
    val part = RecordingPart("part", Asset("b".repeat(64), 100, "audio/mp4"), 1000)
    val list = ParagraphStyle(indent = 2, list = ParagraphList.BULLET)
    val text = PageText("abcde", listOf(TextSpan(1, 5, style)), listOf(TextAnchor(0, 5, AudioAnchor("part", 42))),
      paragraphs = listOf(ParagraphSpan(0, list)))
    val stroke = PenStroke(points = InkPoints.Builder().apply { add(30f, 60f, 0) }.build())
    val original = NotePage(text = text, strokes = listOf(stroke))
    val session = NotebookSession(NotebookDocument(pages = listOf(original), paginated = true,
      recordings = listOf(Recording(parts = listOf(part))))) { note, _ ->
        note.validate()
        note.copy(revision = note.revision + 1)
      }
    session.continueText(3)
    val pages = session.state.value.document.pages
    assertEquals(listOf("abc", "de"), pages.map { it.text.value })
    assertEquals(listOf(stroke), pages.first().strokes)
    assertTrue(pages.last().strokes.isEmpty())
    assertEquals(listOf(TextSpan(0, 2, style)), pages.last().text.spans)
    assertEquals(listOf(ParagraphSpan(0, list, continuation = true)), pages.last().text.paragraphs)
    assertEquals(listOf(TextAnchor(0, 2, AudioAnchor("part", 42))), pages.last().text.anchors)
    session.undo()
    assertEquals(listOf(original), session.state.value.document.pages)
    assertTrue(session.flush())
  }

  @Test fun closeMustCoverEditsDuringCatalogRefreshAndFailedWrites() = runBlocking {
    val stored = NotebookDocument(revision = 2L)
    val writes = java.util.concurrent.atomic.AtomicInteger()
    val editor = NotebookSession(stored) { document, _ ->
      if (writes.getAndIncrement() == 0) throw IOException("storage")
      document.copy(revision = document.revision + 1)
    }
    assertTrue(editor.flush())
    val refreshing = editor.state.value.document.revision
    editor.rename("updated during refresh")
    assertFalse(editor.flush())
    assertFalse(editor.finishIfSaved(refreshing))
    editor.retry()
    assertTrue(editor.flush())
    assertFalse(editor.finishIfSaved(refreshing))
    val updated = editor.state.value.document
    assertTrue(editor.finishIfSaved(updated.revision))
    editor.rename("offscreen")
    editor.edit(updated.pages.first().copy(text = PageText("stale")))
    editor.undo()
    editor.insertPage()
    assertEquals(updated, editor.state.value.document)
    assertEquals(2, writes.get())
  }

  @Test fun reorderAndRemovalKeepTheOriginalPageReferencesAndOneUndoPerCommand() = runBlocking {
    val pages = List(3) { NotePage(text = PageText("Pagina " + it)) }
    val session = NotebookSession(NotebookDocument(pages = pages, paginated = true)) { note, _ ->
      note.validate()
      note.copy(revision = note.revision + 1)
    }
    session.showPage(1)
    session.movePage(0)
    assertEquals(listOf(pages[1], pages[0], pages[2]), session.state.value.document.pages)
    assertEquals(0, session.state.value.index)
    session.removePage()
    assertEquals(listOf(pages[0], pages[2]), session.state.value.document.pages)
    session.undo()
    assertSame(pages[1], session.state.value.page)
    session.undo()
    assertEquals(pages, session.state.value.document.pages)
    assertEquals(1, session.state.value.index)
    session.redo()
    session.redo()
    session.removePage()
    session.removePage()
    assertEquals(listOf(pages.last()), session.state.value.document.pages)
    assertTrue(session.flush())
  }

  @Test fun anEmptyListItemAtTheBottomCanMoveToTheNextPage() = runBlocking {
    val list = ParagraphStyle(list = ParagraphList.NUMBERED)
    val body = PageText("Uno\n", paragraphs = listOf(ParagraphSpan(0, list), ParagraphSpan(4, list)))
    val note = NotebookDocument(pages = listOf(NotePage(text = body)), paginated = true)
    val session = NotebookSession(note) { value, _ ->
      value.validate()
      value.copy(revision = value.revision + 1)
    }
    session.continueText(4)
    val pages = session.state.value.document.pages
    assertEquals(2, pages.size)
    assertEquals("Uno\n", pages.first().text.value)
    assertEquals("", pages.last().text.value)
    assertEquals(2, pages.last().text.paragraphs.single().numberStart)
    session.undo()
    assertEquals(body, session.state.value.page.text)
    assertTrue(session.flush())
  }

  @Test fun delayedEditsKeepTheirPageAndCannotEraseAConcurrentRedo() = runBlocking {
    val a = NotePage(text = PageText("A"))
    val b = NotePage(text = PageText("B"))
    val book = NotebookDocument(pages = listOf(a, b), paginated = true)
    val session = NotebookSession(book) { note, _ ->
      note.validate()
      note.copy(revision = note.revision + 1)
    }
    session.edit(a.copy(text = PageText("AB")))
    session.undo()
    val onScreen = session.state.value.page
    session.redo()
    session.editFrom(onScreen, onScreen.copy(text = PageText("AC")))
    assertEquals("ABC", session.state.value.page.text.value)
    val beforeSwitch = session.state.value.page
    session.showPage(1)
    session.editFrom(beforeSwitch, beforeSwitch.copy(text = PageText("ABC!")))
    assertEquals(b, session.state.value.page)
    assertEquals("ABC!", session.state.value.document.pages.first().text.value)
    assertTrue(session.flush())
  }

  @Test fun delayedEditorAfterRecordingDoesNotUndoAShortenedOrDiscardedAnchor() = runBlocking {
    for (discard in listOf(false, true)) {
      val draft = dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft()
      val timing = AudioAnchor(draft.partId, 120, 310)
      val stroke = PenStroke(points = InkPoints.Builder().apply { add(30f, 60f, 0) }.build(), audio = timing)
      val text = PageText("a", anchors = listOf(TextAnchor(0, 1, timing)))
      val old = NotePage(text = text, strokes = listOf(stroke))
      val session = NotebookSession(NotebookDocument(pages = listOf(old), draft = draft)) { note, _ ->
        note.validate()
        note.copy(revision = note.revision + 1)
      }
      val part = if (discard) null else RecordingPart(draft.partId, Asset("a".repeat(64), 100, "audio/wav"), 300)
      assertTrue(session.finishRecording(draft.partId, part, if (discard) null else folder.newFile()))
      session.editFrom(old, old.copy(text = text.copy(value = "ab")))
      assertTrue(session.flush())
      val updated = session.state.value.page
      assertEquals("ab", updated.text.value)
      val expected = if (discard) null else 300L
      assertEquals(expected, updated.text.anchors.firstOrNull()?.audio?.endMs)
      assertEquals(expected, updated.strokes.single().audio?.endMs)
    }
  }

  @Test fun aLocalConflictCopyCannotLoseTheLockSetByAnotherWriter() {
    val store = NotebookStore(folder.newFolder())
    val original = store.save(NotebookDocument())
    store.save(original.copy(info = original.info.copy(locked = true)))
    val copy = store.saveLocalCopy(original, emptyMap(), "Copia")
    assertTrue(copy.info.locked)
    assertTrue(store.inspect(copy.info.id).info.locked)
  }

  @Test fun conflictingSessionsCanKeepBothDocumentsIncludingUnpublishedMedia() = runBlocking {
    val store = NotebookStore(folder.newFolder())
    val old = folder.newFile().apply { writeText("saved image bytes") }
    val fresh = folder.newFile().apply { writeText("new image bytes") }
    fun image(file: java.io.File) = PageImage(asset = Asset(
      dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive.sha256(file), file.length(), "image/png"),
      left = 5f, top = 7f, width = 32f, height = 20f)
    val existing = image(old)
    val picture = image(fresh)
    val first = NotePage(images = listOf(existing))
    val original = store.save(NotebookDocument(pages = listOf(first)), mapOf(existing.asset.sha256 to old))
    val session = NotebookSession(original, store::save)
    val newer = store.save(original.copy(info = original.info.copy(title = "Other version")))
    session.addImage(first.id, picture, fresh)
    assertFalse(session.flush())
    assertEquals(SaveState.CONFLICT, session.state.value.save)
    val outdated = requireNotNull(session.localChanges())
    session.edit(first.copy(text = PageText("local"), images = listOf(existing, picture)))
    assertFalse(session.finishAfterCopy(outdated))
    assertEquals(SaveState.CONFLICT, session.state.value.save)
    val local = requireNotNull(session.localChanges())
    val copy = store.saveLocalCopy(local.document, local.files, "Copy")
    assertTrue(session.finishAfterCopy(local))
    assertEquals(newer, store.load(original.info.id))
    assertEquals(2, store.list().size)
    assertEquals(copy, store.load(copy.info.id))
    assertNotEquals(first.id, copy.pages.single().id)
    assertEquals("local", copy.pages.single().text.value)
    assertEquals(listOf(existing.asset, picture.asset), copy.pages.single().images.map { it.asset })
    assertTrue(copy.missingMedia.isEmpty())
    val data = java.io.ByteArrayOutputStream()
    store.copyAsset(copy.info.id, picture.asset, data)
    assertEquals(fresh.readText(), data.toString("UTF-8"))
    session.rename("too late")
    assertEquals(original.info.title, session.state.value.document.info.title)
  }

  @Test fun anUncertainPublicationIsReconciledBeforeLaterEdits() = runBlocking {
    val store = NotebookStore(folder.newFolder())
    val original = store.save(NotebookDocument())
    var once = true
    val session = NotebookSession(original) { note, files ->
      val result = store.save(note, files)
      if (once) {
        once = false
        throw dev.pampa.pampanotes.core.quaderno.storage.UnconfirmedPublication(IOException("directory"))
      }
      result
    }
    session.rename("first")
    assertFalse(session.flush())
    session.rename("last")
    assertTrue(session.flush())
    assertEquals(3L, session.state.value.document.revision)
    assertEquals("last", store.load(original.info.id).info.title)
    assertEquals(1, store.list().size)
  }

  @Test fun pastingAndCuttingAreNeverGroupedWithThePreviousOrNextWord() = runBlocking {
    val store = NotebookStore(folder.newFolder())
    val initial = store.save(NotebookDocument())
    val session = NotebookSession(initial, store::save)
    fun update(value: String) {
      val page = session.state.value.page
      session.edit(page.copy(text = PageText(value)), 100)
    }
    update("abc")
    session.endTypingGroup()
    update("abcde")
    session.endTypingGroup()
    update("abcdef")
    session.undo()
    assertEquals("abcde", session.state.value.page.text.value)
    session.undo()
    assertEquals("abc", session.state.value.page.text.value)
    session.redo()
    session.redo()
    assertTrue(session.flush())
    assertEquals("abcdef", store.load(initial.info.id).pages.single().text.value)
  }

  @Test fun retryAfterDiskFailureReleasesOnlyTheImageAlreadySaved() = runBlocking {
    val store = NotebookStore(folder.newFolder())
    val initial = store.save(NotebookDocument())
    var write = false
    val session = NotebookSession(initial) { doc, assets ->
      if (!write) throw IOException("Storage unavailable")
      store.save(doc, assets)
    }
    val raw = folder.newFile().also { it.writeText("synthetic image payload") }
    val image = PageImage(asset = Asset(dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive.sha256(raw),
      raw.length(), "image/png"), left = 1f, top = 2f, width = 8f, height = 9f)
    var calls = 0
    assertTrue(session.addImage(initial.pages.single().id, image, raw) {
      calls++
      raw.delete()
    })
    assertFalse(session.flush())
    assertTrue(raw.isFile)
    write = true
    session.retry()
    assertTrue(session.flush())
    assertEquals(1, calls)
    assertFalse(raw.exists())
    session.undo()
    session.redo()
    assertTrue(session.flush())
    assertEquals(1, calls)
    store.verifyAsset(initial.info.id, image.asset)
  }

  @Test fun acceptingAnImageSurvivesNavigationWhileTheProviderIsStillReading() = runBlocking {
    val store = NotebookStore(folder.newFolder())
    val note = store.save(NotebookDocument(pages = listOf(NotePage(), NotePage()), paginated = true))
    val session = NotebookSession(note, store::save)
    val first = note.pages.first()
    val second = note.pages.last()
    val raw = folder.newFile().also { it.writeText("a") }
    val asset = Asset(dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive.sha256(raw), raw.length(), "image/png")
    val image = PageImage(asset = asset, left = 0f, top = 1f, width = 32f, height = 28f)
    session.showPage(1)
    session.edit(second.copy(text = PageText("word")))
    assertTrue(session.addImage(first.id, image, raw))
    assertTrue(session.flush())
    assertEquals(1, session.state.value.index)
    assertEquals(PageText("word"), session.state.value.page.text)
    assertEquals(listOf(image), store.load(note.info.id).pages.first().images)
    session.undo()
    assertEquals(1, session.state.value.index)
    assertTrue(session.state.value.document.pages.first().images.isEmpty())
    assertTrue(session.flush())
  }

  /** Lotto CZ · The title which comes by itself belongs to the last words, and never costs what could be put again. */
  @Test fun aQuietTitleIsNotAStepOfItsOwn() {
    val session = NotebookSession(NotebookDocument(pages = listOf(NotePage(id = "p")))) { next, _ -> next.copy(revision = next.revision + 1) }
    fun write(text: String) = session.edit(session.state.value.page.copy(text = PageText(text)))
    session.suggestTitle("Niente", quietly = true)
    assertEquals("with nothing written it waits", "", session.state.value.document.info.title)
    write("Uno\ndue")
    write("Uno\ndue tre")
    session.undo()
    session.suggestTitle("Uno", quietly = true)
    assertEquals("", session.state.value.document.info.title)
    assertTrue(session.state.value.canRedo)
    session.redo()
    session.suggestTitle("Uno", quietly = true)
    assertEquals("Uno", session.state.value.document.info.title)
    session.undo()
    assertEquals("", session.state.value.document.info.title)
    session.rename("Mio")
    session.suggestTitle("Uno", quietly = true)
    assertEquals("Mio", session.state.value.document.info.title)
  }
}

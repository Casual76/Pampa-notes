package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.importing.PampaBundleArchive
import dev.pampa.pampanotes.core.quaderno.model.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NotebookStoreTest {
  @get:Rule val folder = TemporaryFolder()

  private val syntheticAudio = AudioProjection { part, source, target ->
    source.copyTo(target, overwrite = true)
    part.asset.mime
  }
  private val library get() = File(folder.root, "notes")
  private val export get() = File(folder.root, "copy.pn")
  private val store get() = NotebookStore(library)
  private val audio = ByteArray(300_000).also { java.util.Random(728).nextBytes(it) }

  private fun stroke(index: Int) = PenStroke(
    id = "stroke-$index",
    brush = Brush.FOUNTAIN,
    points = InkPoints.Builder().apply {
      add(14f, 19.5f, 0, 0.75f, 0.01f, -2f)
      add(13f, 28f, 58, 0.33f, 0.22f, 0.8f)
    }.build(),
    audio = AudioAnchor("part", 800, 858),
  )

  private fun saveMixed(): NotebookDocument {
    val voice = folder.newFile()
    voice.writeBytes(audio)
    val recording = Asset(NotebookArchive.sha256(voice), voice.length(), "audio/mp4")
    val secret = folder.newFile()
    secret.writeText("unused private source")
    val original = Asset(NotebookArchive.sha256(secret), secret.length(), "application/octet-stream")
    val current = RecordingVersion(text = "current", model = "full", anchors = listOf(TextAnchor(0, 7, AudioAnchor("part", 870))))
    val old = RecordingVersion(text = "discarded version", model = "local")
    val note = NotebookDocument(
      info = NoteInfo(title = "Onde", folderId = "physics", cover = Cover.COAST),
      pages = listOf(NotePage(
        paper = Paper.GRID,
        text = PageText("Un’onda 🌀", listOf(TextSpan(0, 7, TextStyle(bold = true, fontSize = 32f)))),
        strokes = List(280, ::stroke),
      )),
      recordings = listOf(Recording(
        parts = listOf(RecordingPart("part", recording, 1000)),
        versions = listOf(old, current),
        currentVersion = current.id,
      )),
      originals = listOf(original),
    )
    val saved = store.save(note, mapOf(recording.sha256 to voice, original.sha256 to secret))
    assertTrue(voice.delete() && secret.delete())
    return saved
  }

  @Test fun privateNoteSurvivesProcessRestartWithNoExternalReferences() {
    val first = saveMixed()
    val noteId = first.info.id
    assertEquals(first, store.load(noteId))
    assertEquals(first.info, store.list().single())
    val path = File(library, "$noteId.pn")
    val initial = path.length()
    val changed = first.copy(info = first.info.copy(title = "Onde sonore"))
    val second = store.save(changed)
    assertTrue(path.length() < initial + audio.size / 2)
    assertEquals(2L, second.revision)
    assertEquals(second, store.load(noteId))
    val output = ByteArrayOutputStream()
    store.copyAsset(noteId, first.recordings.single().parts.single().asset, output)
    assertArrayEquals(audio, output.toByteArray())
    assertThrows(StaleRevision::class.java) { store.save(first) }
    assertEquals(second, store.load(noteId))
    assertTrue(PampaBundleArchive.isBundle(path))
  }

  @Test fun saveAsHasOnlyCurrentStateAndCanBeReadIndependently() {
    val saved = saveMixed()
    val changed = saved.copy(pages = listOf(saved.pages.single().copy(strokes = listOf(stroke(2)))))
    val latest = store.save(changed)
    store.export(listOf(latest.info.id), export, audio = syntheticAudio)
    val exported = NotebookArchive.readCurrent(export).single()
    assertEquals(0L, exported.revision)
    assertTrue(exported.originals.isEmpty())
    assertEquals(listOf("current"), exported.recordings.single().versions.map { it.text })
    assertEquals(latest.pages, exported.pages)
    assertEquals(latest, store.load(latest.info.id))
    ZipFile(export).use { zip ->
      val names = zip.entries().asSequence().map { it.name }.toList()
      assertFalse("blobs/${saved.originals.single().sha256}" in names)
      val decoded = names.map { zip.getInputStream(zip.getEntry(it)).readBytes().toString(Charsets.UTF_8) }
      for (privateText in listOf("discarded version", "unused private source", "stroke-199")) {
        assertTrue(decoded.none { privateText in it })
      }
    }
    val fresh = NotebookStore(folder.newFolder())
    val imported = fresh.importCurrent(export).single()
    assertEquals(exported.pages, fresh.load(imported.info.id).pages)
    val audioOut = ByteArrayOutputStream()
    fresh.copyAsset(imported.info.id, imported.recordings.single().parts.single().asset, audioOut)
    assertArrayEquals(audio, audioOut.toByteArray())
    assertNotEquals(imported.info.id, fresh.importCurrent(export).single().info.id)
  }

  @Test fun writeIsGuardedAgainstLostOrChangedMedia() {
    val note = saveMixed()
    val wrong = folder.newFile().also { it.writeBytes(audio.clone().apply { set(2, (get(2) + 1).toByte()) }) }
    val input = note.recordings.single().parts.single().asset
    val copy = note.copy(info = NoteInfo(), revision = 0, originals = emptyList())
    assertThrows(IllegalArgumentException::class.java) { store.save(copy) }
    assertThrows(IllegalArgumentException::class.java) { store.save(copy, mapOf(input.sha256 to wrong)) }
    assertEquals(listOf(note.info), store.list())
  }

  @Test fun refusesToExposeTheUncroppedOriginalOrCreateAnIncompleteExport() {
    val imageFile = folder.newFile().also { it.writeText("not-for-sharing") }
    val asset = Asset(NotebookArchive.sha256(imageFile), imageFile.length(), "image/png")
    val image = PageImage(asset = asset, left = 0f, top = 0f, width = 50f, height = 50f, crop = Crop(right = .3f))
    val saved = store.save(NotebookDocument(pages = listOf(NotePage(images = listOf(image)))), mapOf(asset.sha256 to imageFile))
    export.writeText("old")
    assertThrows(IllegalArgumentException::class.java) { store.export(listOf(saved.info.id), export) }
    assertEquals("old", export.readText())
    assertTrue(File(library, "${saved.info.id}.pn").delete())
    assertThrows(Exception::class.java) { store.export(listOf(saved.info.id), export) }
    assertEquals("old", export.readText())
  }

  @Test fun aCollectionDoesNotMergeIdentitiesAndRejectsUnexpectedPayloads() {
    val first = saveMixed()
    val second = store.save(NotebookDocument(info = NoteInfo(title = "same")))
    store.export(listOf(second.info.id, first.info.id), export, audio = syntheticAudio)
    assertEquals(listOf("same", "Onde"), NotebookArchive.readCurrent(export).map { it.info.title })
    val changed = folder.newFile()
    ZipOutputStream(changed.outputStream()).use { output ->
      ZipFile(export).use { zip -> for (entry in zip.entries()) {
        output.putNextEntry(ZipEntry(entry.name))
        zip.getInputStream(entry).use { it.copyTo(output) }
        output.closeEntry()
      } }
      output.putNextEntry(ZipEntry("unknown.data"))
      output.write(1)
      output.closeEntry()
    }
    assertThrows(IllegalArgumentException::class.java) { NotebookArchive.readCurrent(changed) }
    assertThrows(IllegalArgumentException::class.java) { NotebookArchive.readCurrent(File(library, "${first.info.id}.pn")) }
  }

  @Test fun changingTheDeclaredLengthCannotBreakTheLastReadableRevision() {
    val note = saveMixed()
    val session = note.recordings.single()
    val part = session.parts.single()
    val altered = part.copy(asset = part.asset.copy(bytes = part.asset.bytes + 1))
    val changed = note.copy(recordings = listOf(session.copy(parts = listOf(altered))))
    assertThrows(IllegalArgumentException::class.java) { store.save(changed) }
    assertEquals(note, store.load(note.info.id))
  }

  @Test fun exportingOnlyReplacesTheChosenFile() {
    val saved = store.save(NotebookDocument())
    val neighbors = listOf(".next", ".next.full", ".rollback", ".rollback.new").map { suffix ->
      File(export.path + suffix).apply { writeText("keep") }
    }
    store.export(listOf(saved.info.id), export)
    neighbors.forEach { assertEquals("keep", it.readText()) }
    assertThrows(IllegalArgumentException::class.java) { store.export(List(1001) { it.toString() }, export) }
  }

  @Test fun aPassThroughCropProjectionFailsClosed() {
    val source = folder.newFile().also { it.writeText("deleted pixels") }
    val asset = Asset(NotebookArchive.sha256(source), source.length(), "image/png")
    val image = PageImage(asset = asset, left = 0f, top = 0f, width = 60f, height = 60f, crop = Crop(top = .2f))
    val saved = store.save(NotebookDocument(pages = listOf(NotePage(images = listOf(image)))), mapOf(asset.sha256 to source))
    assertThrows(IllegalArgumentException::class.java) {
      store.export(listOf(saved.info.id), export) { _, file, stream -> file.inputStream().use { it.copyTo(stream) } }
    }
    assertFalse(export.exists())
  }

  @Test fun deletingTheFirstStrokePreservesUnaffectedBlocks() {
    val activeStore = store
    val strokes = List(384) { index -> stroke(index).copy(audio = null) }
    val page = NotePage(strokes = strokes)
    val note = activeStore.save(NotebookDocument(pages = listOf(page)))
    val path = File(library, note.info.id + ".pn")
    fun blobs() = ZipFile(path).use { zip ->
      zip.entries().asSequence().map { it.name }.filter { it.startsWith("blobs/") }.toSet()
    }
    val initial = blobs()
    activeStore.save(note.copy(pages = listOf(page.copy(strokes = strokes.drop(1)))))
    assertEquals(2, blobs().intersect(initial).size)
  }

  @Test fun noAudioIsSharedByAccidentAndEachPartMustPassThroughTheProjector() {
    val note = saveMixed()
    val part = note.recordings.single().parts.single()
    val another = part.copy(id = "part-two")
    val untranscribed = Recording(parts = listOf(another))
    val updated = store.save(note.copy(recordings = note.recordings + untranscribed))
    export.writeText("previous")
    assertThrows(IllegalArgumentException::class.java) { store.export(listOf(updated.info.id), export) }
    assertEquals("previous", export.readText())
    val processed = mutableListOf<String>()
    store.export(listOf(updated.info.id), export, audio = AudioProjection { active, source, target ->
      processed.add(active.id)
      assertArrayEquals(audio, source.readBytes())
      target.writeText("clean-" + active.id)
      "audio/mp4"
    })
    val exported = NotebookArchive.readCurrent(export).single()
    assertEquals(listOf("part", "part-two"), processed)
    assertTrue(exported.recordings.last().versions.isEmpty())
    assertEquals(note.pages, exported.pages)
    assertEquals(listOf("current"), exported.recordings.first().versions.map { it.text })
    ZipFile(export).use { zip ->
      assertNull(zip.getEntry("blobs/" + part.asset.sha256))
      for (session in exported.recordings) {
        val audioPart = session.parts.single()
        val entry = zip.getEntry("blobs/" + audioPart.asset.sha256)
        assertEquals("clean-" + audioPart.id, zip.getInputStream(entry).use { it.readBytes().decodeToString() })
      }
    }
  }

  @Test fun onlyRemainingPdfPagesAreRenderedAndDuplicateReferencesAreRemapped() {
    val pdf = folder.newFile().also { it.writeText("%PDF-original-with-hidden-pages") }
    val asset = Asset(NotebookArchive.sha256(pdf), pdf.length(), "application/pdf")
    val pages = listOf(5, 1, 5).map { NotePage(pdf = PdfBackground(asset, it), text = PageText("body")) }
    val saved = store.save(NotebookDocument(pages = pages, paginated = true), mapOf(asset.sha256 to pdf))
    assertThrows(IllegalArgumentException::class.java) { store.export(listOf(saved.info.id), export) }
    assertThrows(IllegalStateException::class.java) {
      store.export(listOf(saved.info.id), export, pdf = PdfProjection { _, _, writer ->
        writer.page(300, 400, 1, 1) { _, _ -> }
      })
    }
    assertFalse(export.exists())
    val calls = mutableListOf<List<Int>>()
    val project = PdfProjection { _, indices, writer ->
      calls.add(indices)
      indices.forEach { writer.page(300, 400, 1, 1) { _, pixels -> pixels[0] = -1 } }
    }
    store.export(listOf(saved.info.id), export, pdf = project)
    assertEquals(listOf(listOf(5, 1)), calls)
    val clean = NotebookArchive.readCurrent(export).single()
    assertEquals(listOf(0, 1, 0), clean.pages.map { it.pdf!!.index })
    assertEquals(pages.map { it.text }, clean.pages.map { it.text })
    assertEquals(1, clean.assets().size)
    assertNotEquals(asset.sha256, clean.assets().single().sha256)
    val reimported = store.importCurrent(export).single()
    store.export(listOf(reimported.info.id), export, pdf = project)
    assertEquals(clean.assets(), NotebookArchive.readCurrent(export).single().assets())
    assertEquals(listOf(0, 1), calls.last())
    assertEquals(saved, store.load(saved.info.id))
  }

  @Test fun deliveredBytesMustMatchTheSelectedGenerationEvenWhenOpeningTheDestinationWasSlow() {
    val writer = store
    val current = writer.save(NotebookDocument())
    val id = current.info.id
    val selected = writer.revisions(listOf(id))
    val updated = store.save(current.copy(info = current.info.copy(title = "Rivista")))
    assertThrows(StaleRevision::class.java) {
      writer.deliver(selected) { fail("Le modifiche successive devono fermare la copia prima dei byte") }
    }
    assertEquals(updated.revision, writer.revisions(listOf(id)).getValue(id))
  }

  @Test fun aSlowProviderDoesNotBlockEditsInAnotherNoteAndCannotRaceItsOwnRevision() {
    val writer = store
    val first = writer.save(NotebookDocument())
    val second = writer.save(NotebookDocument())
    val selected = writer.revisions(listOf(first.info.id))
    val entered = java.util.concurrent.CountDownLatch(1)
    val resume = java.util.concurrent.CountDownLatch(1)
    val pool = java.util.concurrent.Executors.newFixedThreadPool(3)
    val seconds = java.util.concurrent.TimeUnit.SECONDS
    try {
      val delivery = pool.submit {
        writer.deliver(selected) {
          entered.countDown()
          assertTrue(resume.await(10, seconds))
        }
      }
      assertTrue(entered.await(5, seconds))
      val same = pool.submit<NotebookDocument> { store.save(first) }
      val other = pool.submit<NotebookDocument> { store.save(second) }
      assertEquals(2L, other.get(5, seconds).revision)
      assertFalse(same.isDone)
      resume.countDown()
      delivery.get(5, seconds)
      assertEquals(2L, same.get(5, seconds).revision)
    } finally {
      resume.countDown()
      pool.shutdownNow()
    }
  }

  @Test fun defaultCopiesDoNotRequireKnowledgeOfPrivateRecordingFields() {
    val saved = store.save(NotebookDocument())
    store.export(listOf(saved.info.id), export)
    val raw = ZipFile(export).use { zip ->
      zip.entries().asSequence().joinToString("|") { entry ->
        zip.getInputStream(entry).use { it.readBytes().decodeToString() }
      }
    }
    assertFalse(raw.contains("\"draft\""))
    assertFalse(raw.contains("\"activePart\""))
  }
}

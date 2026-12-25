package dev.pampa.pampanotes.core.quaderno.conversion

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.samsung.SamsungFixture
import dev.pampa.pampanotes.core.quaderno.storage.*
import dev.pampa.pampanotes.core.quaderno.text.continuesText
import dev.pampa.pampanotes.core.quaderno.text.withFlowingText
import dev.pampa.pampanotes.core.quaderno.transcription.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CancellationException
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SamsungUpdateTest {
  @get:Rule val folder = TemporaryFolder()
  private val fixture = SamsungFixture()
  private val pageKey = newId()
  private val another = newId()
  private val root by lazy { folder.newFolder() }
  private val store by lazy { NotebookStore(root) }
  private val target get() = store.samsungTargets("science") { true }.single()
  private val ink by lazy { PenStroke(points = InkPoints.Builder().apply { add(400f, 900f, 0) }.build()) }

  private fun archive(
    words: String, scratch: File = folder.newFolder(), keys: List<String> = listOf(pageKey),
    objects: List<ByteArray> = emptyList(), title: String = "T", handout: Boolean = false,
  ): PreparedSamsung = with(fixture) {
    val pages = List(keys.size) { i -> if (i == 0) page(*objects.toTypedArray(), pdf = (0 to 0).takeIf { handout }) else page() }
    val raw = note(text(words), title = title)
    val entries = if (!handout) entries(pages, raw) else entries(pages, raw, media = mapOf(0 to ("a.pdf" to "%PDF-1.4\n%%EOF".toByteArray())))
    entries["pageIdInfo.dat"] = bytes {
      write(raw.takeLast(32).toByteArray())
      short(keys.size)
      keys.forEachIndexed { index, id ->
        string(id)
        val data = pages[index]
        write(data, data.size - 58, 32)
      }
    }
    keys.forEachIndexed { index, id -> entries["$id.page"] = entries.remove("p$index.page")!! }
    lateinit var value: PreparedSamsung
    zip(entries) { value = SamsungImport.prepare(File(it.name), scratch) }
    value
  }

  private fun NotebookStore.import(value: PreparedSamsung, location: String = "science") =
    importSamsung(value.document, location) { asset -> value.assets.getValue(asset.sha256).inputStream() }

  @Test fun anUpdateKeepsTheOriginalAndCopiesLocalInkAndPhotosIntoANewNote() {
    val first = archive("Luce")
    val old = store.import(first)
    val file = folder.newFile().apply { writeText("synthetic image") }
    val asset = Asset(NotebookArchive.sha256(file), file.length(), "image/png")
    val image = PageImage(asset = asset, left = 20f, top = 40f, width = 80f, height = 50f)
    val local = store.save(old.copy(pages = listOf(old.pages.single().copy(images = listOf(image),
      strokes = listOf(ink), paper = Paper.RULED))), mapOf(asset.sha256 to file))
    val input = archive("Luce e onde")
    val before = root.resolve(local.info.id + ".pn").readBytes()
    val review = requireNotNull(target.compare(input) { true })
    assertTrue(review.canCombine)
    assertTrue(SamsungArea.TEXT in review.changes.source)
    assertTrue(review.changes.local.containsAll(setOf(SamsungArea.INK, SamsungArea.IMAGES, SamsungArea.PAPER)))
    assertEquals(setOf(0), review.changes.changedPages)
    assertEquals(listOf(local.info), store.list())
    val updated = review.commit { true }
    assertEquals(2, store.list().size)
    assertNotEquals(local.info.id, updated.info.id)
    assertEquals("science", updated.info.folderId)
    assertEquals(input.document.originals, updated.originals)
    val newPage = updated.pages.single()
    assertEquals(input.document.pages.single().id, newPage.id)
    assertEquals("Luce e onde", newPage.text.value)
    assertEquals(Paper.RULED, newPage.paper)
    val alsoInk = newPage.strokes.single()
    val alsoImage = newPage.images.single()
    assertNotEquals(ink.id, alsoInk.id)
    assertNotEquals(image.id, alsoImage.id)
    assertEquals(ink.copy(id = alsoInk.id), alsoInk)
    assertEquals(image.copy(id = alsoImage.id), alsoImage)
    val again = NotebookStore(root)
    assertEquals(local, again.load(local.info.id))
    assertEquals(updated, again.load(updated.info.id))
    val copy = ByteArrayOutputStream()
    again.copyAsset(updated.info.id, asset, copy)
    assertArrayEquals(file.readBytes(), copy.toByteArray())
    assertArrayEquals(before, root.resolve(local.info.id + ".pn").readBytes())
    assertThrows(SamsungAlreadyImported::class.java) { review.commit { true } }
    assertEquals(2, again.list().size)
  }

  /** Lotto CJ · A handout of one page is a page, which does not grow. The ones which came before that as a roll are still the same note. */
  @Test fun aHandoutOfOnePageIsAPageAlsoForTheOnesWhichWereImportedBefore() {
    val first = archive("Luce", handout = true)
    assertTrue(first.document.paginated)
    assertFalse("a sheet without a PDF is still a roll", archive("Luce").document.paginated)
    val old = store.import(first)
    val local = store.save(old.copy(paginated = false, pages = listOf(old.pages.single().copy(strokes = listOf(ink)))))
    val review = requireNotNull(target.compare(archive("Luce e onde", handout = true)) { true })
    assertTrue(review.canCombine)
    val updated = review.commit { true }
    assertTrue(updated.paginated)
    assertEquals("Luce e onde", updated.pages.single().text.value)
    assertEquals(ink.points, updated.pages.single().strokes.single().points)
    assertEquals(local, store.load(local.info.id))
  }

  @Test fun titlesDatesGenericOrUnrelatedPageNamesAloneDoNotAuthorizeCombining() {
    store.import(archive("Appunti"))
    assertNull(target.compare(archive("Altro", keys = listOf(another))) { true })
    assertNull(target.compare(archive("Altro", keys = listOf("p0"))) { true })
    assertNull(target.compare(archive("Altro", keys = listOf(pageKey, another))) { true })
    assertEquals(1, store.list().size)
  }

  @Test fun multipageUpdateRequiresTheSameOrderInBothFilesAndFollowsTheNotePageByPage() {
    val keys = listOf(pageKey, another)
    val old = store.import(archive("A", keys = keys))
    val updated = archive("B", keys = keys)
    assertTrue(target.compare(updated) { true }!!.canCombine)
    assertNull(target.compare(archive("B", keys = keys.reversed())) { true })
    // Recensione N2a · Riordinate qui, le pagine restano nell'ordine di qui, ognuna col suo contenuto.
    store.save(old.copy(pages = old.pages.reversed()))
    val review = requireNotNull(target.compare(updated) { true })
    assertTrue(review.canCombine)
    val merged = review.commit { true }
    assertEquals(updated.document.pages.reversed().map { it.id }, merged.pages.map { it.id })
    assertEquals("", merged.pages[0].text.value)
    assertEquals("B", merged.pages[1].text.value)
    assertEquals(2, store.list().size)
  }

  /** Lotto CH · Laid out on its pages, and on another one born for it, the typed text is still the one of the file. */
  @Test fun aTextWhichGoesThroughThePagesIsNotAChangeMadeHere() {
    val keys = listOf(pageKey, another)
    // Two lines for each page.
    fun NotebookDocument.laidOut() = withFlowingText({ it }) { page ->
      page.text.value.indexOf('\n').let { first -> if (first < 0) -1 else page.text.value.indexOf('\n', first + 1) }.takeIf { it in 0 until page.text.value.lastIndex }?.plus(1)
    }
    val first = archive("a\nb\nc\nd\ne", keys = keys)
    val old = store.import(first)
    val local = store.save(old.laidOut())
    assertEquals(listOf("a\nb\n", "c\nd\n", "e"), local.pages.map { it.text.value })
    store.save(local.copy(pages = local.pages.mapIndexed { i, page -> if (i == 1) page.copy(strokes = listOf(ink)) else page }))
    val review = requireNotNull(target.compare(archive("a\nb\nc\nd\ne\nf\ng", keys = keys), layout = { it.laidOut() }) { true })
    assertEquals(setOf(SamsungArea.TEXT), review.changes.source)
    assertEquals(setOf(SamsungArea.INK), review.changes.local)
    val merged = review.commit { true }
    assertEquals(listOf("a\nb\n", "c\nd\n", "e\nf\n", "g"), merged.pages.map { it.text.value })
    assertEquals(listOf(0, 1, 0, 0), merged.pages.map { it.strokes.size })
    assertTrue((1..3).all { merged.pages[it].continuesText(merged.pages[it - 1]) })
    // A note which is duplicated keeps its text joined too.
    val copy = merged.duplicateContent("copia")
    assertTrue((1..3).all { copy.pages[it].continuesText(copy.pages[it - 1]) })
    assertTrue(copy.hasTheContentOf(merged))
  }

  /** The pages were put in another order here: which of the pieces has changed over there cannot be said. */
  @Test fun aTextWhosePagesWentApartIsNotCombined() {
    val keys = listOf(pageKey, another)
    fun NotebookDocument.laidOut() = withFlowingText({ it }) { page ->
      page.text.value.indexOf('\n').let { first -> if (first < 0) -1 else page.text.value.indexOf('\n', first + 1) }.takeIf { it in 0 until page.text.value.lastIndex }?.plus(1)
    }
    val local = store.save(store.import(archive("a\nb\nc\nd", keys = keys)).laidOut())
    assertEquals(2, local.pages.count { it.text.value.isNotEmpty() })
    store.save(local.copy(pages = local.pages.reversed()))
    val review = requireNotNull(target.compare(archive("a\nb\n", keys = keys), layout = { it.laidOut() }) { true })
    assertFalse(review.canCombine)
    assertTrue(SamsungArea.TEXT in review.changes.conflicts)
    // With the same words there is nothing to choose, and the copy still knows that they are one text.
    val retitled = requireNotNull(target.compare(archive("a\nb\nc\nd", keys = keys, title = "Altro")) { true })
    assertTrue(retitled.canCombine)
    val copy = retitled.commit { true }
    assertTrue(root.resolve(local.info.id + ".pn").delete())
    val again = requireNotNull(target.compare(archive("a\nb\n", keys = keys, title = "Altro"), layout = { it.laidOut() }) { true })
    assertEquals(copy.info.id, again.target.info.id)
    assertFalse(again.canCombine)
  }

  @Test fun pagesDuplicatedOrDeletedHereAreAlignedByIdentity() {
    val keys = listOf(pageKey, another)
    val old = store.import(archive("A", keys = keys))
    val copy = old.pages[0].copy(id = newId())
    // La seconda pagina Samsung eliminata qui, la prima duplicata.
    store.save(old.copy(pages = listOf(old.pages[0], copy)))
    val updated = archive("B", keys = keys)
    val review = requireNotNull(target.compare(updated) { true })
    assertTrue(review.canCombine)
    val merged = review.commit { true }
    assertEquals(2, merged.pages.size)
    assertEquals(updated.document.pages[0].id, merged.pages[0].id)
    assertEquals("B", merged.pages[0].text.value)
    assertEquals("A", merged.pages[1].text.value)
    assertFalse(merged.pages[1].id in (old.pages + updated.document.pages).map { it.id } + copy.id)
  }

  @Test fun archiveIdentifiersDoNotBecomeRawPageIdsAndAreNotShippedInACleanPn() {
    val first = archive("A")
    assertNotEquals(pageKey, first.document.pages.single().id)
    val stored = store.import(first)
    val updated = requireNotNull(target.compare(archive("B")) { true }).commit { true }
    assertNotEquals(stored.pages.single().id, updated.pages.single().id)
    val share = folder.newFile()
    store.export(listOf(updated.info.id), share)
    val clean = NotebookArchive.readCurrent(share).single()
    assertEquals("B", clean.pages.single().text.value)
    assertTrue(clean.originals.isEmpty())
    ZipFile(share).use { zip ->
      for (item in zip.entries()) {
        val bytes = zip.getInputStream(item).use { it.readBytes() }.decodeToString()
        assertFalse(bytes.contains(pageKey) || bytes.contains(updated.originals.single().sha256))
      }
    }
    val next = requireNotNull(store.samsungTargets("science") { true }.single { it.info.id == updated.info.id }
      .compare(archive("C")) { true })
    assertTrue(next.canCombine)
  }

  @Test fun anOverlappingEditLeavesOnlyTheOptionOfAnIndependentImport() {
    val first = store.import(archive("Uno"))
    val local = store.save(first.copy(pages = listOf(first.pages.single().copy(text = PageText("Pampa")))))
    val input = archive("Samsung")
    val review = requireNotNull(target.compare(input) { true })
    assertTrue(SamsungArea.TEXT in review.changes.conflicts)
    assertFalse(review.canCombine)
    assertThrows(IllegalStateException::class.java) { review.commit { true } }
    assertEquals(local, store.load(local.info.id))
    assertEquals(1, store.list().size)
    assertEquals(input.document.pages, store.import(input).pages)
  }

  @Test fun aMovedOrChangedNoteCannotBeCopiedUnderAnOldReview() {
    val old = store.import(archive("Prima"))
    val input = archive("Dopo")
    val picked = target
    val plan = requireNotNull(picked.compare(input) { true })
    val updated = store.save(old.copy(info = old.info.copy(title = "Rinominata")))
    assertThrows(StaleRevision::class.java) { picked.compare(input) { true } }
    assertThrows(StaleRevision::class.java) { plan.commit { true } }
    assertEquals(listOf(updated.info), store.list())
    assertEquals(updated, store.load(updated.info.id))
    assertTrue(root.listFiles()!!.all { it.extension == "pn" })
  }

  @Test fun deniedTrashAndOtherFoldersCannotParticipateInTheComparison() {
    val old = store.import(archive("A"))
    val selected = target
    val fresh = archive("B")
    val review = selected.compare(fresh) { true }!!
    assertTrue(store.samsungTargets("science") { false }.isEmpty())
    assertTrue(store.samsungTargets("math") { true }.isEmpty())
    assertThrows(SecurityException::class.java) { selected.compare(fresh) { false } }
    assertThrows(SecurityException::class.java) { review.commit { false } }
    store.save(old.copy(info = old.info.copy(trashedAt = 42)))
    assertTrue(store.samsungTargets("science") { true }.isEmpty())
    assertEquals(1, store.list().size)
  }

  @Test fun cancellationAndAnIncomingFileThatChangedAfterReviewNeverPublishAnything() {
    val old = store.import(archive("W"))
    val scratch = folder.newFolder()
    val fresh = archive("X", scratch)
    val before = scratch.list()!!.toSet()
    var i = 0
    assertThrows(CancellationException::class.java) {
      target.compare(fresh, { if (++i > 4) throw CancellationException() }) { true }
    }
    assertEquals(before, scratch.list()!!.toSet())
    val prepared = target.compare(fresh) { true }!!
    assertThrows(CancellationException::class.java) { prepared.commit({ throw CancellationException() }) { true } }
    assertEquals(listOf(old.info), store.list())
    fresh.assets.getValue(fresh.document.originals.single().sha256).writeText("changed")
    assertThrows(IllegalArgumentException::class.java) { prepared.commit { true } }
    assertEquals(listOf(old.info), store.list())
    assertEquals(before, scratch.list()!!.toSet())
    assertTrue(root.listFiles()!!.all { it.extension == "pn" })
  }

  @Test fun updatingTextDoesNotRequeueAnExistingLocalRecording() {
    val owner = TranscriptionOwner("owner", "device")
    val queue = TranscriptionLedger(folder.newFolder(), owner)
    val privateStore = NotebookStore(root, NotebookTranscriptions(queue, { TranscriptionPreferences(true) }, { true }))
    val start = privateStore.import(archive("Prima"))
    val file = folder.newFile().apply { writeText("synthetic audio") }
    val asset = Asset(NotebookArchive.sha256(file), file.length(), "audio/wav")
    val part = RecordingPart(asset = asset, durationMs = 1200)
    val version = RecordingVersion(text = "Scelta", model = "Device",
      anchors = listOf(TextAnchor(0, 6, AudioAnchor(part.id, 0, 450))))
    val local = Recording(parts = listOf(part), versions = listOf(version), currentVersion = version.id, manuallySelected = true)
    privateStore.save(start.copy(recordings = listOf(local)), mapOf(asset.sha256 to file))
    val answer = privateStore.samsungTargets("science") { true }.single()
      .compare(archive("Dopo")) { true }!!.commit { true }
    val kept = answer.recordings.single()
    assertNotEquals(kept.id, local.id)
    val partId = kept.parts.single().id
    assertNotEquals(part.id, partId)
    assertEquals(part.copy(id = partId), kept.parts.single())
    val actual = kept.versions.single()
    assertNotEquals(version.id, actual.id)
    assertEquals(actual.id, kept.currentVersion)
    assertEquals(partId, actual.anchors.single().audio.partId)
    assertEquals(version.text, actual.text)
    assertTrue(kept.manuallySelected)
    assertTrue(queue.read().jobs.isEmpty())
    privateStore.verifyAsset(answer.info.id, asset)
  }

  @Test fun lateRevocationRefusesPublicationAndLeavesTheOriginalVisible() {
    val old = store.import(archive("Prima"))
    val input = archive("Dopo")
    val comparison = requireNotNull(target.compare(input) { true })
    var allowed = true
    assertThrows(SecurityException::class.java) {
      comparison.commit({
        val folder = root.listFiles()!!.firstOrNull { it.isDirectory && it.name.startsWith(".import-") }
        if (folder?.listFiles()?.any { it.extension == "pn" } == true) allowed = false
      }) { allowed }
    }
    assertFalse(allowed)
    assertEquals(listOf(old.info), store.list())
    assertEquals(old, store.load(old.info.id))
    assertTrue(root.listFiles()!!.all { it.extension == "pn" })
  }

  @Test fun theMergedCopyOwnsItsLinkedPhotoAndAllVoiceIntervals() {
    val old = store.import(archive("Origine"))
    val file = folder.newFile().apply { writeText("synthetic sound") }
    val audio = Asset(NotebookArchive.sha256(file), file.length(), "audio/wav")
    val photoFile = folder.newFile().apply { writeText("synthetic picture") }
    val asset = Asset(NotebookArchive.sha256(photoFile), photoFile.length(), "image/png")
    val image = PageImage(asset = asset, left = 2f, top = 40f, width = 90f, height = 50f)
    val part = RecordingPart(asset = audio, durationMs = 1000)
    val anchor = AudioAnchor(part.id, 100, 800)
    val words = TextAnchor(0, 4, anchor)
    val spoken = RecordingVersion(text = "Ciao", model = "Device", anchors = listOf(words),
      voices = listOf(VoiceSpan(0, 4, part.id, "Ada")))
    val voice = Recording(parts = listOf(part), versions = listOf(spoken), currentVersion = spoken.id,
      bookmarks = listOf(Bookmark(label = "Inizio", audio = anchor)))
    val body = PageText("Ciao\n", anchors = listOf(words), figures = listOf(TextFigure(4, 90, image.id)))
    val own = old.copy(recordings = listOf(voice), pages = listOf(old.pages.single().copy(
      text = body, images = listOf(image), strokes = listOf(ink.copy(audio = anchor)))))
    val saved = store.save(own, mapOf(audio.sha256 to file, asset.sha256 to photoFile))
    val input = archive("Origine", title = "Fonte revisionata")
    val created = requireNotNull(target.compare(input) { true }).commit { true }
    val result = store.load(created.info.id)
    val page = result.pages.single()
    val other = result.recordings.single()
    assertNotEquals(image.id, page.images.single().id)
    assertEquals(page.images.single().id, page.text.figures.single().imageId)
    assertNotEquals(ink.id, page.strokes.single().id)
    assertNotEquals(voice.bookmarks.single().id, other.bookmarks.single().id)
    val id = other.parts.single().id
    assertNotEquals(part.id, id)
    assertEquals(setOf(id), setOf(other.bookmarks.single().audio.partId,
      other.versions.single().anchors.single().audio.partId, other.versions.single().voices.single().partId,
      page.text.anchors.single().audio.partId, page.strokes.single().audio?.partId))
    assertEquals(saved, store.load(old.info.id))
  }
}

package dev.pampa.pampanotes.core.quaderno.backup

import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.*
import dev.pampa.pampanotes.core.quaderno.transcription.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile
import javax.crypto.KeyGenerator
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NotebookBackupTest {
  @get:Rule val folder = TemporaryFolder()
  private val account = UUID.randomUUID()
  private val library = UUID.randomUUID()
  private val computer by lazy { folder.newFolder() }
  private val android by lazy { folder.newFolder() }
  private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
  private val store by lazy { NotebookStore(android) }
  private val layout = BackupLayout(LibraryPreferences()
    .put("subjects", LibraryFolder("Year"))
    .put("math", LibraryFolder("Geometry", "subjects", "number"))
    .put("empty", LibraryFolder("Unused", "subjects"))
    .put("voice", LibraryFolder("Locked"))
    .put("personal", LibraryFolder("Oral history", "voice"))
    .withPaper("math", Paper.GRID).withPaper("voice", Paper.DOTS).visit("math"), setOf("voice"))
  private val openLayout = BackupLayout(LibraryPreferences(), emptySet())
  private fun capture(permit: () -> Boolean = { true }) = NotebookBackup(BackupObjects(computer, account, library, key, permit))
  private fun destination() = File(folder.newFolder(), "new")
  private fun opened(target: File, scope: String) = NotebookStore(File(target, "$scope/notes"))
  private fun restoredPrefs(target: File, scope: String) =
    Json.decodeFromString<LibraryPreferences>(File(target, "$scope/quaderno_library.json").readText())

  private fun mixed(scope: String, audio: File, original: File) : NotebookDocument {
    val wave = Asset(NotebookArchive.sha256(audio), audio.length(), "audio/wav")
    val samsung = Asset(NotebookArchive.sha256(original), original.length(), "application/sdocx")
    val part = RecordingPart(asset = wave, durationMs = 62_000)
    val time = AudioAnchor(part.id, 350, 590)
    val originalWords = RecordingVersion(text = "Old transcript marker", model = "local")
    val current = RecordingVersion(text = "Edited voice marker", model = "pc",
      anchors = listOf(TextAnchor(0, 6, time)), voices = listOf(VoiceSpan(0, 6, part.id, "Speaker")))
    val recording = Recording(parts = listOf(part), versions = listOf(originalWords, current), currentVersion = current.id,
      bookmarks = listOf(Bookmark(label = "Start", audio = time)), manuallySelected = true)
    val info = NoteInfo(title = "Theorem marker", folderId = scope, tags = setOf("unit"), cover = Cover.HILLS,
      pinned = true, conversion = ConversionNotice(1))
    val paragraph = PageText("Example", listOf(TextSpan(1, 4, TextStyle(italic = true))),
      listOf(TextAnchor(0, 3, time)), listOf(ParagraphSpan(0, ParagraphStyle(indent = 2))))
    val stroke = PenStroke(points = InkPoints.Builder().apply {
      add(10f, 20f, 0)
      add(30f, 40f, 240, .45f)
    }.build(), audio = time)
    val note = NotebookDocument(info, pages = listOf(NotePage(text = paragraph, strokes = listOf(stroke))),
      recordings = listOf(recording), originals = listOf(samsung))
    return store.save(note, mapOf(wave.sha256 to audio, samsung.sha256 to original))
  }

  @Test fun afterTheLastAndroidIsGoneTheAuthorizedComputerAloneCanRebuildBothSections() {
    val audio = folder.newFile().also { it.writeText("audio marker") }
    val raw = folder.newFile().also { it.writeText("private Samsung marker") }
    val lesson = mixed("math", audio, raw)
    val protected = mixed("personal", audio, raw)
    val deleted = store.save(NotebookDocument(info = NoteInfo(folderId = "subjects", trashedAt = 39)))
    val pc = capture()
    val first = pc.capture(store, folders = BackupFolders(layout))
    assertEquals(3, first.notes)
    val edited = store.save(lesson.copy(info = lesson.info.copy(title = "Revised theorem")))
    val second = pc.capture(store, previous = first.id, folders = BackupFolders(layout))
    assertEquals(1, second.written)
    assertTrue(second.reused >= 6)
    assertTrue(android.deleteRecursively())
    assertTrue(raw.delete() && audio.delete())
    for (file in computer.walkTopDown().filter { it.isFile }) {
      val content = file.readBytes().toString(Charsets.ISO_8859_1)
      for (marker in listOf("Revised theorem", "Theorem marker", "Old transcript marker", "Edited voice marker",
        "audio marker", "private Samsung marker", "Oral history", lesson.info.id)) {
        assertFalse(content.contains(marker))
        assertFalse(file.name.contains(marker))
      }
    }
    val target = destination()
    assertThrows(SecurityException::class.java) { capture { false }.snapshots() }
    val fresh = capture()
    val choices = fresh.snapshots()
    assertEquals(setOf(first.id, second.id), choices.map { it.id }.toSet())
    assertEquals(second, fresh.verify(second.id))
    assertThrows(SecurityException::class.java) { fresh.restore(second.id, target) }
    assertFalse(target.exists())
    fresh.restore(second.id, target) { true }
    val notes = opened(target, "ordinary")
    assertEquals(edited, notes.load(edited.info.id))
    assertEquals(deleted, notes.load(deleted.info.id))
    assertEquals(2, notes.list().size)
    assertEquals(listOf(protected.info), opened(target, "protected").list())
    assertEquals(protected, opened(target, "protected").load(protected.info.id))
    for (asset in edited.assets()) {
      notes.verifyAsset(edited.info.id, asset)
      opened(target, "protected").verifyAsset(protected.info.id, asset)
    }
    val regular = restoredPrefs(target, "ordinary")
    assertEquals(setOf("subjects", "math", "empty"), regular.folders.keys)
    assertEquals(listOf("root", "subjects", "math"), regular.lastPath)
    assertEquals(Paper.GRID, regular.paper("math"))
    val restricted = restoredPrefs(target, "protected")
    assertEquals(setOf("voice", "personal"), restricted.folders.keys)
    assertEquals(Paper.DOTS, restricted.paper("voice"))
    val older = destination()
    fresh.restore(first.id, older) { true }
    assertEquals(lesson, opened(older, "ordinary").load(lesson.info.id))
    assertThrows(Exception::class.java) { fresh.restore(first.id, target) { true } }
    assertEquals(edited, notes.load(edited.info.id))
  }

  /** A voice which is on the computer and not here: without a copy of the rest, one of them would leave the whole library without any. */
  @Test fun aNoteWhichWaitsForAFileIsKeptAndTheCopySaysIt() {
    val asset = Asset("a".repeat(64), 100, "audio/wav")
    val voice = Recording(parts = listOf(RecordingPart(asset = asset, durationMs = 123)))
    val waiting = store.save(NotebookDocument(recordings = listOf(voice), missingMedia = setOf(asset.sha256)))
    val pc = capture()
    val version = pc.capture(store, folders = BackupFolders(openLayout))
    assertEquals(1, version.waiting)
    assertEquals(version, pc.verify(version.id))
    val target = destination()
    pc.restore(version.id, target) { true }
    assertEquals(waiting, opened(target, "ordinary").load(waiting.info.id))
  }

  @Test fun missingOrUnconfirmedStateIsNeverCertifiedAsACompleteBackup() {
    val first = store.save(NotebookDocument())
    val pc = capture()
    val approved = pc.capture(store, folders = BackupFolders(openLayout))
    val draft = store.save(first.copy(draft = CaptureDraft()))
    assertThrows(Exception::class.java) { pc.capture(store, folders = BackupFolders(openLayout)) }
    store.save(draft.copy(draft = null))
    File(android, "broken.pn").writeText("incomplete")
    assertThrows(Exception::class.java) { pc.capture(store, folders = BackupFolders(openLayout)) }
    assertEquals(listOf(approved), pc.snapshots())
    assertEquals(approved, pc.verify(approved.id))
  }

  @Test fun inconsistentFolderOrChangedTreeCannotSilentlyReclassifyANote() {
    store.save(NotebookDocument(info = NoteInfo(folderId = "math")))
    val pc = capture()
    val cycle = LibraryPreferences(folders = mapOf("math" to LibraryFolder("Unknown", "math")))
    val orphan = LibraryPreferences().recover(store.list())
    for (invalid in listOf(openLayout, BackupLayout(cycle, emptySet()), BackupLayout(orphan, emptySet()),
      layout.copy(protectedRoots = setOf("personal")), layout.copy(protectedRoots = setOf("absent")))) {
      assertThrows(Exception::class.java) { pc.capture(store, folders = BackupFolders(invalid)) }
    }
    val folders = BackupFolders(layout)
    val changed = capture {
      if (computer.list()!!.any { it.startsWith(".checkpoint-") }) {
        folders.replace(layout.copy(protectedRoots = setOf("subjects")))
      }
      true
    }
    assertThrows(Exception::class.java) { changed.capture(store, folders = folders) }
    assertTrue(pc.snapshots().isEmpty())
  }

  @Test fun replacedOrCorruptContentFailsVerificationAndRestoresNothing() {
    val input = folder.newFile().also { it.writeBytes(ByteArray(1_048_593) { it.toByte() }) }
    val asset = Asset(NotebookArchive.sha256(input), input.length(), "image/png")
    val image = PageImage(asset = asset, left = 2f, top = 7f, width = 30f, height = 50f, crop = Crop(.1f, 0f, .9f, .8f))
    store.save(NotebookDocument(pages = listOf(NotePage(images = listOf(image)))), mapOf(asset.sha256 to input))
    val pc = capture()
    val backup = pc.capture(store, folders = BackupFolders(openLayout))
    val target = destination()
    val old = computer.walkTopDown().filter { it.isFile }.maxBy { it.length() }
    val data = old.readBytes()
    data[data.lastIndex] = (data.last().toInt() xor 1).toByte()
    old.writeBytes(data)
    assertThrows(Exception::class.java) { pc.verify(backup.id) }
    assertThrows(Exception::class.java) { pc.restore(backup.id, target) }
    assertFalse(target.exists())
    assertTrue(target.parentFile!!.list()!!.isEmpty())
    assertThrows(Exception::class.java) { pc.capture(store, previous = backup.id, folders = BackupFolders(openLayout)) }
    assertEquals(listOf(backup), pc.snapshots())
  }

  @Test fun permissionAndRevisionAreRecheckedBeforePublishing() {
    val saved = store.save(NotebookDocument())
    var once = true
    val moving = capture {
      if (once && computer.walkTopDown().any { it.extension == "obj" }) {
        once = false
        store.save(saved.copy(info = saved.info.copy(title = "Newer")))
      }
      true
    }
    assertThrows(Exception::class.java) { moving.capture(store, folders = BackupFolders(openLayout)) }
    assertTrue(capture().snapshots().isEmpty())
    val good = capture().capture(store, folders = BackupFolders(openLayout))
    val target = destination()
    var fresh = true
    val revoked = capture { fresh && target.parentFile!!.list()!!.isEmpty().also { fresh = it } }
    assertThrows(SecurityException::class.java) { revoked.restore(good.id, target) }
    assertFalse(target.exists())
    assertTrue(target.parentFile!!.list()!!.isEmpty())
    val other = NotebookBackup(BackupObjects(computer, UUID.randomUUID(), library, key) { true })
    assertThrows(Exception::class.java) { other.restore(good.id, target) }
    val wrong = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    val lost = NotebookBackup(BackupObjects(computer, account, library, wrong) { true })
    assertThrows(Exception::class.java) { lost.restore(good.id, target) }
    assertFalse(target.exists())
  }

  @Test fun pendingOrdersDoNotTravelWithTheVoice() {
    val ledger = TranscriptionLedger(folder.newFolder(), TranscriptionOwner("example", "device"))
    val policy = NotebookTranscriptions(ledger, { TranscriptionPreferences(paired = true) }, { true })
    val source = NotebookStore(android, policy)
    val audio = folder.newFile().also { it.writeText("voice") }
    val asset = Asset(NotebookArchive.sha256(audio), audio.length(), "audio/wav")
    val doc = NotebookDocument(recordings = listOf(Recording(parts = listOf(RecordingPart(asset = asset, durationMs = 450)))))
    val imported = source.importCopies(listOf(doc), "root", transcribe = true) { audio.inputStream() }.single()
    assertEquals(1, ledger.read().jobs.size)
    val backup = capture().capture(source, folders = BackupFolders(openLayout))
    val target = destination()
    capture().restore(backup.id, target)
    val restored = opened(target, "ordinary")
    assertEquals(imported, restored.load(imported.info.id))
    val file = File(target, "ordinary/notes/" + imported.info.id + ".pn")
    ZipFile(file).use { assertNull(NotebookArchive.publicationMarker(it)) }
  }

  @Test fun brokenReceiptAndInterruptedManifestDoNotHideOlderVersions() {
    val note = store.save(NotebookDocument())
    val pc = capture()
    val good = pc.capture(store, folders = BackupFolders(openLayout))
    store.save(note.copy(info = note.info.copy(title = "Other")))
    val bad = pc.capture(store, previous = good.id, folders = BackupFolders(openLayout))
    File(computer, bad.id.toString() + ".snapshot/size").writeBytes(byteArrayOf(0, 1))
    File(computer, "unknown.snapshot").writeText("incomplete")
    File(computer, ".writing.part").writeText("incomplete")
    val list = pc.catalog()
    assertEquals(2, list.unreadable)
    assertEquals(listOf(good), list.versions)
    val target = destination()
    pc.restore(list.versions.first().id, target)
    assertEquals(note, opened(target, "ordinary").load(note.info.id))
    assertThrows(SecurityException::class.java) { capture { false }.catalog() }
  }

  @Test fun mutationOfTheOriginalMapDuringTheFinalCheckDoesNotPublishAStaleClassification() {
    store.save(NotebookDocument(info = NoteInfo(folderId = "math")))
    val tree = layout.preferences.folders.toMutableMap()
    val shared = layout.copy(preferences = layout.preferences.copy(folders = tree))
    val folders = BackupFolders(shared)
    val changed = capture {
      if (computer.list()!!.any { it.startsWith(".checkpoint-") }) {
        tree["math"] = LibraryFolder("Changed", "voice")
        folders.replace(shared)
      }
      true
    }
    assertThrows(Exception::class.java) { changed.capture(store, folders = folders) }
    assertTrue(capture().snapshots().isEmpty())
  }

  @Test fun evenALastMinuteChangeDuringTheFolderCheckInvalidatesTheCapture() {
    val original = store.save(NotebookDocument())
    var once = true
    val changed = capture {
      if (once && computer.list()!!.any { it.startsWith(".checkpoint-") }) {
        once = false
        store.save(original.copy(info = original.info.copy(title = "Late")))
      }
      true
    }
    assertThrows(StaleRevision::class.java) { changed.capture(store, folders = BackupFolders(openLayout)) }
    assertTrue(capture().snapshots().isEmpty())
    assertTrue(computer.list()!!.isEmpty())
  }

  @Test fun aLargeAssetIsWrittenOnceAndRestoredWithNoSourceOrPlaintextCacheAtTheComputer() {
    val part = folder.newFile()
    val block = ByteArray(65_536) { (it * 127).toByte() }
    part.outputStream().use { out ->
      repeat(600) { i ->
        block[0] = i.toByte()
        out.write(block)
      }
    }
    val audio = Asset(NotebookArchive.sha256(part), part.length(), "audio/wav")
    val recording = Recording(parts = listOf(RecordingPart(asset = audio, durationMs = audio.bytes / 32)))
    val one = store.save(NotebookDocument(recordings = listOf(recording)), mapOf(audio.sha256 to part))
    val other = store.duplicate(one.info.id, "Copy")
    val pc = capture()
    val checkpoint = pc.capture(store, folders = BackupFolders(openLayout))
    assertEquals(1, computer.walkTopDown().count { it.isFile && it.length() >= audio.bytes })
    assertTrue(part.delete())
    assertTrue(android.deleteRecursively())
    val restored = destination()
    capture().restore(checkpoint.id, restored)
    val recovered = opened(restored, "ordinary")
    assertEquals(setOf(one.info, other.info), recovered.list().toSet())
    recovered.verifyAsset(one.info.id, audio)
    recovered.verifyAsset(other.info.id, audio)
    assertTrue(computer.walkTopDown().filter { it.isFile }.all { it.extension == "obj" || it.name == "size" || it.name == ".quaderno-work" })
  }

  @Test fun caseInsensitiveDestinationsRejectANameCollisionBeforePublishing() {
    store.save(NotebookDocument(info = NoteInfo(id = "A")))
    store.save(NotebookDocument(info = NoteInfo(id = "a")))
    val pc = capture()
    assertThrows(IllegalArgumentException::class.java) { pc.capture(store, folders = BackupFolders(openLayout)) }
    assertTrue(pc.snapshots().isEmpty())
    assertTrue(computer.list()!!.isEmpty())
  }

  @Test fun aValidSealCannotConcealAnInconsistentNoteRevision() {
    store.save(NotebookDocument())
    val pc = capture()
    val good = pc.capture(store, folders = BackupFolders(openLayout))
    val source = File(computer, good.id.toString() + ".snapshot")
    val size = java.io.DataInputStream(File(source, "size").inputStream()).use { it.readLong() }
    val raw = java.io.ByteArrayOutputStream()
    BackupObjects(source, account, library, key) { true }.read(good.id, BackupKind.MANIFEST, size, raw)
    val manifest = Json.decodeFromString<BackupManifest>(raw.toString("UTF-8"))
    val wrongId = UUID.randomUUID()
    val other = File(computer, "$wrongId.snapshot").also { check(it.mkdir()) }
    val fake = manifest.copy(id = wrongId.toString(), notes = listOf(manifest.notes.single().copy(revision = 8)), written = 0)
    val encoded = Json.encodeToString(BackupManifest.serializer(), fake).encodeToByteArray()
    BackupObjects(other, account, library, key) { true }.put(wrongId, BackupKind.MANIFEST, encoded.size.toLong()) {
      it.write(encoded)
    }
    java.io.DataOutputStream(File(other, "size").outputStream()).use { it.writeLong(encoded.size.toLong()) }
    assertThrows(IllegalArgumentException::class.java) { pc.verify(wrongId) }
    val target = destination()
    assertThrows(Exception::class.java) { pc.restore(wrongId, target) }
    assertFalse(target.exists())
    assertEquals(good, pc.verify(good.id))
  }

  @Test fun uncertainPublicationCanBeConfirmedWithoutPublishingOrRestoringTwice() {
    val source = store.save(NotebookDocument())
    val failure = NotebookBackup(BackupObjects(computer, account, library, key) { true }) {
      throw java.io.IOException("directory")
    }
    val captureError = assertThrows(BackupUnconfirmed::class.java) {
      failure.capture(store, folders = BackupFolders(openLayout))
    }
    val pc = capture()
    val version = pc.confirmCapture(captureError.id)
    assertEquals(listOf(version), pc.snapshots())
    val target = destination()
    val restoreError = assertThrows(BackupUnconfirmed::class.java) { failure.restore(version.id, target) }
    assertEquals(version.id, restoreError.id)
    pc.confirmRestore(restoreError.id, target)
    assertEquals(source, opened(target, "ordinary").load(source.info.id))
    assertEquals(1, pc.snapshots().size)
    assertEquals(listOf(target), target.parentFile!!.listFiles()!!.toList())
    val changed = opened(target, "ordinary")
    changed.save(source.copy(info = source.info.copy(title = "Edited later")))
    assertThrows(Exception::class.java) { pc.confirmRestore(version.id, target) }
    assertEquals("Edited later", changed.load(source.info.id).info.title)
  }

  @Test fun restartDiscardsOnlyOurInterruptedRecoveryAreasAndPreservesPublishedObjects() {
    val original = store.save(NotebookDocument())
    val pc = capture()
    val good = pc.capture(store, folders = BackupFolders(openLayout))
    val stale = BackupStage.create(computer, BackupStage.CAPTURE)
    File(stale, "unused.obj").writeText("incomplete")
    val destination = destination()
    val parent = destination.parentFile!!
    val plain = BackupStage.create(parent, BackupStage.RESTORE)
    File(plain, "protected/notes/P.pn").also { it.parentFile!!.mkdirs() }.writeText("temporary private copy")
    val other = File(parent, ".restore-" + UUID.randomUUID()).also { check(it.mkdir()) }
    val sentinel = File(other, "unrelated").also { it.writeText("leave alone") }
    val restarted = capture()
    restarted.recoverInterrupted(parent)
    assertFalse(plain.exists())
    assertFalse(stale.exists())
    assertEquals("leave alone", sentinel.readText())
    assertEquals(good, restarted.verify(good.id))
    restarted.restore(good.id, destination)
    assertEquals(original, opened(destination, "ordinary").load(original.info.id))
  }
}

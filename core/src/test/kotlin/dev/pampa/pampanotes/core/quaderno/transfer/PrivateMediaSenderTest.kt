package dev.pampa.pampanotes.core.quaderno.transfer

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class PrivateMediaSenderTest {
  @get:Rule val folder = TemporaryFolder()

  private val library by lazy { folder.newFolder() }
  private val store by lazy { NotebookStore(library) }
  private val scratch by lazy { folder.newFolder() }
  private val target by lazy { folder.newFolder() }
  private val block = 1024 * 1024

  private fun audio(size: Int = 97): NotebookDocument {
    val file = folder.newFile()
    file.outputStream().use { out ->
      val buffer = ByteArray(65536) { it.toByte() }
      for (offset in 0 until size step buffer.size) {
        buffer[0] = (offset / buffer.size).toByte()
        out.write(buffer, 0, minOf(size - offset, buffer.size))
      }
    }
    val asset = Asset(NotebookArchive.sha256(file), file.length(), "audio/wav")
    val part = RecordingPart(asset = asset, durationMs = 7000)
    val note = NotebookDocument(recordings = listOf(Recording(parts = listOf(part))))
    return store.save(note, mapOf(asset.sha256 to file)).also { assertTrue(file.delete()) }
  }

  private fun NotebookDocument.media() = assets().single().let { MediaVersion("audio", "v2", it.bytes, it.sha256) }

  private fun prepare(
    note: NotebookDocument,
    media: MediaVersion = note.media(),
    limit: Long = media.byteCount,
    permitted: () -> Boolean = { true },
  ) = PrivateMediaSender(store, scratch, limit).prepare("account", note.info.id, note.revision, media, permitted)

  private fun ReplicaSource.onOpen(action: (Long) -> Unit) =
    ReplicaSource(accountId, media, route, metered, permitted) { offset, length ->
      openRange(offset, length).also { action(offset) }
    }

  @Test fun `ripartenza su un canale a consumo dopo la perdita del secondo blocco di un audio da 24 MiB`() {
    val note = audio(24 * block + 17)
    val media = note.media()
    val phone = NotebookStore(folder.newFolder())
    val local = phone.save(note.copy(revision = 0, missingMedia = setOf(media.sha256)))
    val requested = mutableListOf<Long>()

    prepare(note).use { prepared ->
      assertEquals("account", prepared.manifest.accountId)
      assertEquals(media, prepared.manifest.media)
      assertEquals(block, prepared.manifest.blockSize)
      assertEquals(25, prepared.manifest.blockCount)
      var online = true
      val lan = prepared.source(PrivateRoute.LAN, metered = false) { online }.onOpen {
        requested.add(it)
        if (it == block.toLong()) online = false
      }
      val receiver = PrivateMediaReceiver(target, media.byteCount)
      assertEquals(MediaReceipt.Waiting(block.toLong()), receiver.receive(prepared.manifest, listOf(lan)))
      assertEquals(listOf(0L, block.toLong()), requested)
    }
    assertTrue(scratch.list()!!.isEmpty())

    requested.clear()
    prepare(note).use { prepared ->
      val relay = prepared.source(PrivateRoute.TAILSCALE_RELAY, metered = true) { true }.onOpen { requested.add(it) }
      val receiver = PrivateMediaReceiver(target, media.byteCount)
      assertEquals(MediaReceipt.Waiting(block.toLong()), receiver.receive(prepared.manifest, listOf(relay)))
      assertTrue(requested.isEmpty())
      val result = receiver.receive(prepared.manifest, listOf(relay), allowMetered = true) as MediaReceipt.Available
      assertEquals((1L..24L).map { it * block }, requested)
      val asset = local.assets().single()
      assertTrue(phone.attachReplicaMedia(local.info.id, asset, result.file).missingMedia.isEmpty())
      phone.verifyAsset(local.info.id, asset)
    }
    assertTrue(scratch.list()!!.isEmpty())
  }

  @Test fun `solo blocchi interi del manifesto anche sul confine esatto`() {
    val note = audio(2 * block)
    prepare(note).use { prepared ->
      assertEquals(2, prepared.manifest.blockCount)
      val source = prepared.source(PrivateRoute.LAN, false) { true }
      for ((offset, size) in listOf(-1L to block, 0L to 0, 0L to -1, 0L to (block - 1), 1L to block,
        0L to Int.MAX_VALUE, 2L * block to block, Long.MAX_VALUE to 1, Long.MIN_VALUE to block)) {
        assertThrows(IOException::class.java) { source.openRange(offset, size).close() }
      }
      source.openRange(block.toLong(), block).use { input ->
        assertEquals(16, input.read())
        assertEquals(block - 1L, input.skip(block.toLong()))
        assertEquals(-1, input.read())
        assertEquals(0, input.read(ByteArray(0)))
      }
      val first = source.openRange(0, block)
      assertEquals(0, first.read())
      first.close()
      assertThrows(IOException::class.java) { first.read() }
    }
  }

  @Test fun `foto e fondale PDF seguono il grafo anche con ID opachi che sembrano percorsi`() {
    val photo = folder.newFile().also { it.writeBytes(byteArrayOf(-1)) }
    val pdf = folder.newFile().also { it.writeText("sfondo") }
    val image = Asset(NotebookArchive.sha256(photo), photo.length(), "image/png")
    val background = Asset(NotebookArchive.sha256(pdf), pdf.length(), "application/pdf")
    val page = NotePage(images = listOf(PageImage("foto", image, 0f, 0f, 40f, 50f)), pdf = PdfBackground(background, 0))
    val note = store.save(NotebookDocument(pages = listOf(page)), mapOf(image.sha256 to photo, background.sha256 to pdf))
    for (asset in listOf(image, background)) {
      val media = MediaVersion("../opaco", "v/1", asset.bytes, asset.sha256)
      prepare(note, media).use { prepared ->
        val source = prepared.source(PrivateRoute.LAN, false) { true }
        source.openRange(0, asset.bytes.toInt()).use { input ->
          assertEquals(if (asset == image) 255 else 's'.code, input.read())
        }
      }
    }
    assertTrue(scratch.list()!!.isEmpty())
  }

  @Test fun `la nota deve essere attiva e la risorsa locale collegata al contenuto corrente`() {
    val note = audio()
    val media = note.media()
    val other = store.save(NotebookDocument())
    val missing = store.save(NotebookDocument(recordings = note.recordings, missingMedia = setOf(media.sha256)))
    val draft = store.save(note.copy(draft = CaptureDraft()))
    assertThrows(IOException::class.java) { prepare(draft) }
    assertThrows(IOException::class.java) { prepare(note) }
    assertThrows(IOException::class.java) { prepare(other, media) }
    assertThrows(IOException::class.java) { prepare(missing) }
    val removed = store.save(draft.copy(draft = null, originals = note.assets(), recordings = emptyList()))
    assertThrows(IOException::class.java) { prepare(removed, media) }
    val restored = store.save(removed.copy(recordings = note.recordings))
    prepare(restored).use { assertEquals(media, it.manifest.media) }
    val trashed = store.save(restored.copy(info = restored.info.copy(trashedAt = 1234)))
    assertThrows(IOException::class.java) { prepare(trashed) }
    assertTrue(scratch.list()!!.isEmpty())
  }

  @Test fun `dati discordanti limiti estremi e revoca prima o durante la copia`() {
    val note = audio(2 * block + 3)
    val media = note.media()
    for (wrong in listOf(media.copy(sha256 = "0".repeat(64)), media.copy(byteCount = media.byteCount - 1),
      media.copy(byteCount = Int.MAX_VALUE.toLong() + 1), media.copy(byteCount = Long.MAX_VALUE))) {
      assertThrows(IOException::class.java) { prepare(note, wrong) }
    }
    assertThrows(IOException::class.java) { prepare(note, limit = media.byteCount - 1) }
    assertThrows(IOException::class.java) { prepare(note) { false } }
    var checks = 0
    assertThrows(IOException::class.java) { prepare(note) { ++checks < 8 } }
    assertEquals(8, checks)
    assertTrue(scratch.list()!!.isEmpty())
  }

  @Test fun `cambio di revisione revoca e chiusura invalidano anche i flussi già aperti`() {
    for (reason in listOf("nota", "account", "canale", "chiusura")) {
      val note = audio()
      var account = true
      var channel = true
      prepare(note) { account }.use { prepared ->
        val source = prepared.source(PrivateRoute.LAN, false) { channel }
        val length = source.media.byteCount.toInt()
        source.openRange(0, length).use { input ->
          assertEquals(0, input.read())
          when (reason) {
            "nota" -> store.save(note.copy(info = note.info.copy(pinned = true)))
            "account" -> account = false
            "canale" -> channel = false
            "chiusura" -> prepared.close()
          }
          assertThrows(IOException::class.java) { input.read(ByteArray(20)) }
          assertThrows(IOException::class.java) { input.read() }
          assertThrows(IOException::class.java) { source.openRange(0, length) }
          assertFalse(source.permitted())
        }
      }
      assertTrue(scratch.list()!!.isEmpty())
    }
  }

  @Test fun `un controllo del canale fallito interrompe la lettura e permette il ripiego`() {
    val note = audio()
    prepare(note).use { prepared ->
      var fail = false
      val source = prepared.source(PrivateRoute.LAN, false) {
        if (fail) throw Exception("Autorizzazione non verificabile")
        true
      }
      source.openRange(0, note.media().byteCount.toInt()).use { input ->
        fail = true
        assertThrows(IOException::class.java) { input.read() }
        assertFalse(source.permitted())
      }
      assertTrue(prepared.source(PrivateRoute.TAILSCALE, false) { true }.permitted())
    }
  }

  @Test fun `il ricevitore riprova lo stesso blocco su una via ancora autorizzata`() {
    val note = audio()
    prepare(note).use { prepared ->
      var allowed = true
      val routes = mutableListOf<PrivateRoute>()
      val lan = prepared.source(PrivateRoute.LAN, false) { allowed }.onOpen {
        routes.add(PrivateRoute.LAN)
        allowed = false
      }
      val relay = prepared.source(PrivateRoute.TAILSCALE, false) { true }.onOpen { routes.add(PrivateRoute.TAILSCALE) }
      val receiver = PrivateMediaReceiver(target, 100)
      val result = receiver.receive(prepared.manifest, listOf(relay, lan)) as MediaReceipt.Available
      assertEquals(listOf(PrivateRoute.LAN, PrivateRoute.TAILSCALE), routes)
      assertEquals(note.media().sha256, NotebookArchive.sha256(result.file))
    }
  }

  @Test fun `byte alterati a parità di lunghezza non producono un manifesto`() {
    val note = audio()
    val file = File(library, "${note.info.id}.pn")
    val bad = folder.newFile()
    ZipFile(file).use { original ->
      ZipOutputStream(bad.outputStream()).use { out ->
        for (entry in original.entries()) {
          out.putNextEntry(ZipEntry(entry.name))
          if (entry.name == NotebookArchive.blob(note.media().sha256)) out.write(ByteArray(97))
          else original.getInputStream(entry).use { it.copyTo(out) }
          out.closeEntry()
        }
      }
    }
    bad.copyTo(file, overwrite = true)
    assertEquals(note, store.load(note.info.id))
    assertThrows(IOException::class.java) { prepare(note) }
    assertTrue(scratch.list()!!.isEmpty())
  }

  @Test fun slowMediaPreparationDoesNotHoldTheEditorWriteLock() {
    val note = audio(3 * block + 5)
    val activity = java.util.concurrent.CountDownLatch(1)
    val resume = java.util.concurrent.CountDownLatch(1)
    val checks = java.util.concurrent.atomic.AtomicInteger()
    val executor = java.util.concurrent.Executors.newFixedThreadPool(2)
    try {
      val reading = executor.submit<Boolean> {
        val attempt = runCatching {
          prepare(note) {
            if (checks.incrementAndGet() == 3) {
              activity.countDown()
              check(resume.await(10, java.util.concurrent.TimeUnit.SECONDS))
            }
            true
          }.use { it.manifest.media }
        }
        attempt.exceptionOrNull() is IOException
      }
      assertTrue(activity.await(5, java.util.concurrent.TimeUnit.SECONDS))
      val edit = executor.submit<NotebookDocument> {
        store.save(note.copy(info = note.info.copy(title = "Scrittura in corso")))
      }
      val saved = edit.get(5, java.util.concurrent.TimeUnit.SECONDS)
      resume.countDown()
      assertTrue(reading.get(5, java.util.concurrent.TimeUnit.SECONDS))
      assertEquals(3, checks.get())
      assertEquals(saved, store.load(saved.info.id))
      assertTrue(scratch.list()!!.isEmpty())
    } finally {
      resume.countDown()
      executor.shutdownNow()
    }
  }

  @Test fun revocationWhileWaitingForTheNotebookCannotReleaseAnotherByte() {
    val note = audio()
    val allowed = java.util.concurrent.atomic.AtomicBoolean(true)
    prepare(note) { allowed.get() }.use { prepared ->
      val input = prepared.source(PrivateRoute.LAN, false) { true }.openRange(0, 97)
      val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
      try {
        val waiting = java.util.concurrent.CountDownLatch(1)
        lateinit var read: java.util.concurrent.Future<Int>
        store.deliver(mapOf(note.info.id to note.revision)) {
          read = executor.submit<Int> {
            waiting.countDown()
            try { input.read() } catch (_: IOException) { -2 }
          }
          assertTrue(waiting.await(3, java.util.concurrent.TimeUnit.SECONDS))
          assertThrows(java.util.concurrent.TimeoutException::class.java) {
            read.get(150, java.util.concurrent.TimeUnit.MILLISECONDS)
          }
          allowed.set(false)
        }
        assertEquals(-2, read.get(5, java.util.concurrent.TimeUnit.SECONDS))
      } finally {
        executor.shutdownNow()
        input.close()
      }
    }
  }

  @Test fun anExtraTrailingByteCanBeRepairedFromTheExistingCopyAlone() {
    val note = audio()
    val receiver = PrivateMediaReceiver(target, 1000)
    prepare(note).use { prepared ->
      val source = prepared.source(PrivateRoute.LAN, false) { true }
      val received = receiver.receive(prepared.manifest, listOf(source)) as MediaReceipt.Available
      received.file.appendBytes(byteArrayOf(21))
      val repaired = receiver.receive(prepared.manifest, emptyList()) as MediaReceipt.Available
      assertEquals(note.media().sha256, NotebookArchive.sha256(repaired.file))
      assertEquals(97L, repaired.file.length())
    }
  }
}

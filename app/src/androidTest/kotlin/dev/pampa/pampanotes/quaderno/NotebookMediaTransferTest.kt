package dev.pampa.pampanotes.quaderno

import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.transfer.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NotebookMediaTransferTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  @get:Rule val folder = TemporaryFolder(context.cacheDir)

  @Test fun androidFilesAndChannelsResumeBetweenTwoPrivateLibrariesWithoutAComputer() {
    assumeTrue(context.packageName == "dev.pampa.pampanotes.quaderno")
    val tablet = NotebookStore(folder.newFolder())
    val phone = NotebookStore(folder.newFolder())
    val input = folder.newFile()
    val block = 1 shl 20
    input.outputStream().use { out ->
      val buffer = ByteArray(65536)
      repeat(16) {
        buffer.fill(it.toByte())
        out.write(buffer)
      }
      out.write(byteArrayOf(91, 77, 12))
    }
    val wave = Asset(NotebookArchive.sha256(input), input.length(), "audio/wav")
    val part = RecordingPart(asset = wave, durationMs = 30_000)
    val recording = Recording(parts = listOf(part))
    val source = tablet.save(NotebookDocument(recordings = listOf(recording)), mapOf(wave.sha256 to input))
    assertTrue(input.delete())
    val local = phone.save(source.copy(revision = 0, missingMedia = setOf(wave.sha256)))
    val edited = phone.save(local.copy(info = local.info.copy(title = "Scrittura offline")))
    val version = MediaVersion("audio", "revision", wave.bytes, wave.sha256)
    val scratch = folder.newFolder()
    val received = folder.newFolder()
    val sender = PrivateMediaSender(tablet, scratch, wave.bytes)
    fun pin() = sender.prepare("demo", source.info.id, source.revision, version) { true }
    pin().use { snapshot ->
      val lan = snapshot.source(PrivateRoute.LAN, false) { true }
      var available = true
      val disconnect = ReplicaSource("demo", version, PrivateRoute.LAN, false, { available }) { offset, length ->
        lan.openRange(offset, length).also { if (offset > 0) available = false }
      }
      val response = PrivateMediaReceiver(received, wave.bytes).receive(snapshot.manifest, listOf(disconnect))
      assertEquals(MediaReceipt.Waiting(block.toLong()), response)
    }
    assertTrue(scratch.list()!!.isEmpty())
    pin().use { snapshot ->
      val backupPath = snapshot.source(PrivateRoute.TAILSCALE_RELAY, false) { true }
      val offsets = mutableListOf<Long>()
      val path = ReplicaSource("demo", version, PrivateRoute.TAILSCALE_RELAY, false, { true }) { offset, length ->
        offsets.add(offset)
        backupPath.openRange(offset, length)
      }
      val response = PrivateMediaReceiver(received, wave.bytes).receive(snapshot.manifest, listOf(path))
      assertEquals(listOf(block.toLong()), offsets)
      val file = (response as MediaReceipt.Available).file
      val complete = phone.save(edited.copy(missingMedia = emptySet()), mapOf(wave.sha256 to file))
      assertEquals("Scrittura offline", complete.info.title)
      assertTrue(file.delete())
      phone.verifyAsset(complete.info.id, wave)
      tablet.verifyAsset(source.info.id, wave)
      assertTrue(phone.load(source.info.id).missingMedia.isEmpty())
    }
    assertTrue(scratch.list()!!.isEmpty())
  }
}

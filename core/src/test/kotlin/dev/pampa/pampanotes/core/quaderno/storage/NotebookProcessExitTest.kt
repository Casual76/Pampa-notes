package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageText
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipException
import java.util.zip.ZipFile
import kotlin.concurrent.thread
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NotebookProcessExitTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  private val attachment = ByteArray(4096) { (it * 31).toByte() }

  @Test fun appendSurvivesWriterExit() = checkPublication(compact = false)

  @Test fun atomicReplacementSurvivesWriterExit() = checkPublication(compact = true)

  private fun checkPublication(compact: Boolean) {
    // The open ZIP precedes STAGED. Each subsequent callback precedes the next disk operation.
    for (step in listOf(null) + PublicationStep.entries) {
      val cut = step?.name ?: WRITING
      val work = folder.newFolder("prova-à-$cut")
      val library = work.resolve("library")
      val file = library.resolve("$ID.pn")
      val source = folder.newFile().apply { writeBytes(attachment) }
      val asset = Asset(NotebookArchive.sha256(source), source.length(), "application/octet-stream")
      val original = NotebookStore(library).save(
        NotebookDocument(info = NoteInfo(id = ID, title = "prima"), originals = listOf(asset)),
        mapOf(asset.sha256 to source),
      )
      check(source.delete())
      val base = file.readBytes()

      stopWriter(work, compact, cut)

      val staging = File(file.path + ".next")
      val pending = File(file.path + ".pending")
      val installed = step == PublicationStep.INSTALLED
      val committed = step == PublicationStep.PREPARED || installed
      assertEquals(cut, committed, pending.isFile)
      assertEquals(cut, !installed || !compact, staging.isFile)
      if (step == null) {
        assertTrue(cut, staging.length() > 0)
        // A complete append delta may also fail as a standalone ZIP. Check
        // separately that the writer has not emitted the final directory yet.
        val tail = staging.readBytes().takeLast(22)
        assertFalse(cut, tail.size == 22 && tail.take(4) == listOf<Byte>(0x50, 0x4b, 5, 6))
        assertThrows(ZipException::class.java) { ZipFile(staging).close() }
      }
      if (step == PublicationStep.STAGED) {
        // The entire next generation already exists but no intent authorizes its installation.
        val staged = work.resolve("candidate.pn")
        staged.writeBytes(if (compact) staging.readBytes() else base + staging.readBytes())
        val candidate = ZipFile(staged).use {
          NotebookArchive.read(it, NotebookArchive.Profile.PRIVATE, verifyAssets = true).single()
        }
        assertEquals(Writer.edit(original), candidate)
      }
      if (committed) {
        val intent = PreparedSave.read(pending)
        assertEquals(cut, !compact, intent.append)
        assertEquals(cut, base.size.toLong(), intent.baseSize)
        if (installed) intent.checkPayload(file, if (compact) 0 else intent.baseSize)
        else intent.checkPayload(staging)
      }

      val expected = if (committed) Writer.edit(original) else original
      val expectedBytes = when {
        !committed -> base
        !compact -> base + staging.readBytes()
        installed -> file.readBytes()
        else -> staging.readBytes()
      }
      val atExit = if (installed) expectedBytes else base
      assertTrue("$cut on disk", atExit.contentEquals(file.readBytes()))
      repeat(2) { assertReopened(file, cut, expected, expectedBytes) }
    }
  }

  private fun assertReopened(file: File, cut: String, expected: NotebookDocument, expectedBytes: ByteArray) {
    val store = NotebookStore(file.parentFile!!)
    val catalog = store.catalog()
    assertEquals(cut, listOf(file.name), file.parentFile!!.list()!!.toList())
    assertEquals(cut, 0, catalog.unreadable)
    assertTrue("$cut catalog", catalog.notes == listOf(expected.info))
    assertEquals(cut, mapOf(ID to expected.revision), catalog.revisions)
    assertTrue("$cut document", expected == store.load(ID))
    val recovered = ByteArrayOutputStream()
    store.copyAsset(ID, expected.originals.single(), recovered)
    assertTrue("$cut attachment", attachment.contentEquals(recovered.toByteArray()))
    assertTrue("$cut archive", expectedBytes.contentEquals(file.readBytes()))
    assertEquals(cut, listOf(file.name), file.parentFile!!.list()!!.toList())
  }

  private fun stopWriter(work: File, compact: Boolean, cut: String) {
    // A Gradle test worker may expose only its bootstrap jar in java.class.path.
    val classpath = listOf(
      Writer::class.java, PrivateZip::class.java, Unit::class.java, KSerializer::class.java, Json::class.java,
    ).map { type ->
      val location = checkNotNull(type.protectionDomain?.codeSource?.location) { "Test class location unavailable" }
      File(location.toURI()).absolutePath
    }
      .distinct().joinToString(File.pathSeparator)
    val executable = if (File.separatorChar == '\\') "java.exe" else "java"
    val java = File(System.getProperty("java.home"), "bin/$executable")
    val signal = work.resolve(cut)
    val child = ProcessBuilder(
      java.absolutePath, "-Xms16m", "-Xmx64m", "-Djava.io.tmpdir=${work.absolutePath}",
      "-cp", classpath, Writer::class.java.name, compact.toString(), cut,
    ).apply {
      directory(work)
      environment().keys.retainAll(setOf("LANG", "LC_ALL", "LC_CTYPE", "SystemRoot", "WINDIR", "TMP", "TEMP"))
      redirectErrorStream(true)
      redirectOutput(work.resolve("child.log"))
    }.start()
    try {
      child.outputStream.close()
      val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
      while (!signal.isFile) {
        check(System.nanoTime() - deadline < 0) { "Timed out waiting for $cut" }
        check(!child.waitFor(10, TimeUnit.MILLISECONDS)) { "Writer exited before $cut" }
      }
      assertTrue(cut, child.isAlive)
    } finally {
      child.destroyForcibly()
      check(child.waitFor(10, TimeUnit.SECONDS)) { "Writer did not terminate" }
    }
    assertNotEquals(cut, 0, child.exitValue())
  }

  private object Writer {
    fun edit(note: NotebookDocument) = note.copy(
      info = note.info.copy(title = "seconda"),
      revision = note.revision + 1,
      pages = listOf(note.pages.single().copy(text = PageText("T10"))),
    )

    @JvmStatic fun main(args: Array<String>) {
      // Only main keeps this VM alive, even if the runner disappears during I/O.
      thread(isDaemon = true) { publish(args[0].toBooleanStrict(), args[1]) }.join(30_000)
    }

    private fun publish(compact: Boolean, cut: String) {
      fun observe(point: String) {
        if (point != cut) return
        check(File(point).createNewFile())
        CountDownLatch(1).await()
      }

      val library = File("library")
      val file = library.resolve("$ID.pn")
      require(file.isFile)
      val next = edit(NotebookStore(library).load(ID))
      val plan = NotebookArchive.Plan(listOf(next), NotebookArchive.Profile.PRIVATE)
      val keep = ZipFile(file).use(plan::retained)
      PrivateZip(file) { observe(it.name) }.publish(keep, compact) { out ->
        plan.write(out, keep) { error("Attachment was not retained") }
        out.flush()
        observe(WRITING)
      }
    }
  }

  private companion object {
    const val ID = "t10"
    const val WRITING = "WRITING"
  }
}

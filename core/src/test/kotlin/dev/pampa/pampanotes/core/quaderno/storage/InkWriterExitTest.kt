package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.model.StrokeAppend
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InkWriterExitTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()

  @Test fun stagedFirstStrokeIsReplayedWithTheRest() = checkExit(PublicationStep.STAGED)

  @Test fun preparedFirstStrokeIsNotReplayedTwice() = checkExit(PublicationStep.PREPARED)

  @Test fun installedFirstStrokeIsNotReplayedTwice() = checkExit(PublicationStep.INSTALLED)

  @Test fun installedRepairSurvivesASecondExit() = checkExit(PublicationStep.STAGED, interruptRepair = true)

  private fun checkExit(cut: PublicationStep, interruptRepair: Boolean = false) {
    val work = folder.newFolder()
    val library = work.resolve("library")
    val noBackup = work.resolve("noBackup").apply { check(mkdir()) }
    val store = NotebookStore(library)
    store.recoverInk(noBackup) { true }
    val attachment = ByteArray(4096) { (it * 31).toByte() }
    val source = folder.newFile().apply { writeBytes(attachment) }
    val asset = Asset(NotebookArchive.sha256(source), source.length(), "application/octet-stream")
    val page = NotePage(id = "page", height = INITIAL_HEIGHT, text = PageText("L"))
    val base = store.save(
      NotebookDocument(info = NoteInfo(id = ID), pages = listOf(page), originals = listOf(asset)),
      mapOf(asset.sha256 to source),
    )
    check(source.delete())
    assertEquals(1L, base.revision)

    stopChild(work, cut, repair = false)
    // Read the unmodified ZIP directly. Opening a store here could finish the pending publication.
    val file = library.resolve("$ID.pn")
    val pending = library.resolve("$ID.pn.pending")
    val staging = library.resolve("$ID.pn.next")
    assertEquals(cut != PublicationStep.STAGED, pending.isFile)
    if (cut != PublicationStep.INSTALLED) assertTrue(staging.isFile)
    val raw = ZipFile(file).use { NotebookArchive.read(it, NotebookArchive.Profile.PRIVATE, true).single() }
    if (cut == PublicationStep.INSTALLED) {
      assertEquals(2L, raw.revision)
      assertEquals(listOf(Writer.stroke(1)), raw.pages.single().strokes)
    } else assertTrue(raw == base)

    val expected = base.copy(
      info = base.info.copy(updatedAt = work.resolve("updated").readText().toLong()),
      revision = if (cut == PublicationStep.STAGED) 2L else 3L,
      pages = listOf(page.copy(height = INITIAL_HEIGHT + COUNT * 16f, strokes = (1..COUNT).map(Writer::stroke))),
    )
    if (interruptRepair) {
      // STAGED left no intent, so INSTALLED must belong to the repair itself.
      stopChild(work, PublicationStep.INSTALLED, repair = true)
      assertTrue(pending.isFile)
      val installed = ZipFile(file).use { NotebookArchive.read(it, NotebookArchive.Profile.PRIVATE, true).single() }
      assertTrue("installed repair", installed == expected)
    }

    repeat(2) {
      val reopened = NotebookStore(library)
      reopened.recoverInk(noBackup) { true }
      val recovered = reopened.load(ID)
      val sheet = recovered.pages.single()
      assertEquals(expected.revision, recovered.revision)
      assertEquals(expected.pages.single().height, sheet.height, 0f)
      assertEquals(COUNT, sheet.strokes.size)
      assertEquals(COUNT, sheet.strokes.map { it.id }.toSet().size)
      assertTrue("ordered strokes and document after reopen ${it + 1}", recovered == expected)
      val bytes = ByteArrayOutputStream()
      reopened.copyAsset(ID, recovered.originals.single(), bytes)
      assertArrayEquals(attachment, bytes.toByteArray())
      assertFalse(pending.exists())
      assertFalse(staging.exists())
    }
  }

  private fun stopChild(work: File, cut: PublicationStep, repair: Boolean) {
    // The test runner's java.class.path may contain only its bootstrap jar.
    val classpath = listOf(
      Writer::class.java, NotebookStore::class.java, InkPoints::class.java, Unit::class.java, Dispatchers::class.java,
      KSerializer::class.java, Json::class.java,
    ).map { File(checkNotNull(it.protectionDomain?.codeSource?.location).toURI()).absolutePath }
      .distinct().joinToString(File.pathSeparator)
    val executable = if (File.separatorChar == '\\') "java.exe" else "java"
    val java = File(System.getProperty("java.home"), "bin/$executable")
    val signal = work.resolve(Writer.signalName(repair))
    val child = ProcessBuilder(
      java.absolutePath, "-Xms16m", "-Xmx64m", "-Djava.io.tmpdir=${work.absolutePath}",
      "-Duser.home=${work.absolutePath}", "-cp", classpath, Writer::class.java.name, cut.name, repair.toString(),
    ).apply {
      directory(work)
      environment().keys.retainAll(setOf("LANG", "LC_ALL", "LC_CTYPE", "SystemRoot", "WINDIR", "TMP", "TEMP"))
      redirectErrorStream(true)
      redirectOutput(work.resolve("child.log"))
    }.start()
    try {
      child.outputStream.close()
      val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
      while (!signal.isFile) {
        check(System.nanoTime() - deadline < 0) { "Timed out waiting for ${signal.name} at $cut" }
        check(!child.waitFor(10, TimeUnit.MILLISECONDS)) { "Child exited before ${signal.name} at $cut" }
      }
      assertTrue(child.isAlive)
    } finally {
      child.destroyForcibly()
      check(child.waitFor(10, TimeUnit.SECONDS)) { "Child did not terminate" }
    }
    assertNotEquals(0, child.exitValue())
  }

  private object Writer {
    fun signalName(repair: Boolean) = if (repair) "repair-ready" else "writer-ready"

    fun stroke(number: Int): PenStroke {
      val y = INITIAL_HEIGHT + number * 16f - 10f
      val points = InkPoints.Builder(2).apply {
        add(100f, y, 0, .5f)
        add(120f, y + 4f, 8, .75f)
      }.buildOwned()
      return PenStroke(id = "s$number", points = points)
    }

    @JvmStatic fun main(args: Array<String>) {
      // Bound the child lifetime even if the runner disappears while a hook is blocked.
      thread(isDaemon = true) {
        run(PublicationStep.valueOf(args[0]), args[1].toBooleanStrict())
      }.join(30_000)
    }

    private fun run(cut: PublicationStep, repair: Boolean) {
      val library = File("library").absoluteFile
      val noBackup = File("noBackup").absoluteFile
      require(library.resolve("$ID.pn").isFile && noBackup.isDirectory)
      val store = NotebookStore(library)
      val signal = File(signalName(repair))
      val publishing = CountDownLatch(1)
      val durable = CountDownLatch(1)
      val blocked = CountDownLatch(1)
      store.observeInkPublication = { step ->
        if (step == cut) {
          if (repair) check(signal.createNewFile()) else publishing.countDown()
          blocked.await()
        }
      }
      store.recoverInk(noBackup) { true }
      check(!repair) { "Repair did not reach $cut" }

      val note = store.load(ID)
      store.observeInkCommit = { command -> if (command == COUNT.toLong()) durable.countDown() }
      val session = store.editSession(note, { page, _ -> page }, {})
      for (number in 1..COUNT) {
        val page = session.state.value.page
        session.edit(page.copy(strokes = StrokeAppend(page.strokes, stroke(number)), height = page.height + 16f))
        // No second command can join the first PN snapshot. Only the journal can advance now.
        if (number == 1) publishing.await()
      }
      durable.await()
      check(session.state.value.page.strokes.size == COUNT)
      File("updated").writeText(session.state.value.document.info.updatedAt.toString())
      check(signal.createNewFile())
      blocked.await()
    }
  }

  private companion object {
    const val ID = "ink-exit"
    const val INITIAL_HEIGHT = 1528f
    const val COUNT = 100
  }
}

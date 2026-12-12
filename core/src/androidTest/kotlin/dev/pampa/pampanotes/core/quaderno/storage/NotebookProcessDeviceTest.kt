package dev.pampa.pampanotes.core.quaderno.storage

import android.os.Bundle
import android.system.Os
import android.system.OsConstants
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageText
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipException
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Test

/**
 * T10. The default run completes both publications. A separate write invocation
 * can wait at one boundary. Recover and clean reuse the same run, method and cut.
 */
class NotebookProcessDeviceTest {
  @Test fun publicationSurvivesWriterExit() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    require(instrumentation.context.packageName == TEST_PACKAGE && context.packageName == TEST_PACKAGE)
    val args = InstrumentationRegistry.getArguments()
    val keys = args.keySet().filter { it.startsWith("notebook") }.toSet()
    if (keys.isEmpty()) {
      for (method in listOf("append", "compact")) {
        Trial(context.noBackupFilesDir, UUID.randomUUID(), method, null).write()
      }
      return
    }

    require(keys == setOf("notebookRun", "notebookStep", "notebookMethod", "notebookCut"))
    val run = requireNotNull(args.getString("notebookRun"))
    val id = UUID.fromString(run)
    require(run == id.toString())
    val step = requireNotNull(args.getString("notebookStep"))
    require(step in setOf("write", "recover", "clean"))
    val method = requireNotNull(args.getString("notebookMethod"))
    require(method == "append" || method == "compact")
    val cut = Cut.valueOf(requireNotNull(args.getString("notebookCut")))
    val trial = Trial(context.noBackupFilesDir, id, method, cut)
    when (step) {
      "write" -> trial.write()
      "recover" -> trial.recover()
      "clean" -> trial.clean()
    }
    // Let the harness distinguish an explicit recovery from an invocation
    // whose extras were lost and which ran the ordinary test instead.
    instrumentation.sendStatus(2, Bundle().apply {
      putString("notebookVerified", "$step $run $method $cut")
    })
  }

  private enum class Cut { WRITING, STAGED, PREPARED, INSTALLED }

  private class Trial(parent: File, id: UUID, method: String, private val cut: Cut?) {
    private val compact = method == "compact"
    private val tag = "T10 $id $method ${cut ?: "complete"}\n"
    private val root = File(parent, "qn-exit-$id")
    private val owner = root.resolve("owner")
    private val ready = root.resolve("ready")
    private val base = root.resolve("base.pn")
    private val library = root.resolve("library")
    private val file = library.resolve("$ID.pn")
    private val staging = library.resolve("$ID.pn.next")
    private val pending = library.resolve("$ID.pn.pending")

    // All model fields, including the page ID and timestamps, survive a fresh test instance.
    private val attachment = ByteArray(4096) { (it * 31).toByte() }
    private val asset = Asset(MessageDigest.getInstance("SHA-256").digest(attachment).toHexString(),
      attachment.size.toLong(), "application/octet-stream")
    private val original = NotebookDocument(
      info = NoteInfo(id = ID, title = "prima", createdAt = 1L), revision = 1L,
      pages = listOf(NotePage(id = "page")), originals = listOf(asset),
    )
    private val edited = original.copy(
      info = original.info.copy(title = "seconda"), revision = 2L,
      pages = listOf(original.pages.single().copy(text = PageText("T10"))),
    )

    init {
      require(OsConstants.S_ISDIR(Os.lstat(parent.path).st_mode))
    }

    fun write() {
      check(root.mkdir()) { "Expected a new T10 run" }
      owner.writeSynced(tag.encodeToByteArray())
      try {
        val source = root.resolve("source")
        Files.write(source.toPath(), attachment, CREATE_NEW)
        val store = NotebookStore(library)
        assertEquals(original, store.save(original.copy(revision = 0), mapOf(asset.sha256 to source)))
        check(source.delete())
        base.writeSynced(file.readBytes())
        assertEquals(original, NotebookStore(library).load(ID))

        val seen = mutableListOf<Cut>()
        var prepared: ByteArray? = null
        fun observe(point: Cut) {
          seen.add(point)
          if (point == cut) awaitExit()
          if (cut == null) {
            val bytes = inspect(point)
            if (point == Cut.PREPARED) prepared = bytes
          }
        }
        val plan = NotebookArchive.Plan(listOf(edited), NotebookArchive.Profile.PRIVATE)
        val keep = ZipFile(file).use(plan::retained)
        assertEquals(setOf(NotebookArchive.blob(asset.sha256)), keep)
        PrivateZip(file) { observe(Cut.valueOf(it.name)) }.publish(keep, compact) { out ->
          plan.write(out, keep) { error("Attachment was not retained") }
          out.flush()
          observe(Cut.WRITING)
        }
        check(cut == null) { "Writer missed $cut" }
        assertEquals(Cut.entries, seen)
        assertReopened(edited, checkNotNull(prepared))
      } finally {
        if (cut == null) clean()
      }
    }

    private fun File.writeSynced(bytes: ByteArray) {
      check(createNewFile())
      outputStream().use {
        it.write(bytes)
        it.fd.sync()
      }
    }

    private fun awaitExit(): Nothing {
      // Publish only the already synced signal. A timeout must not look like a process exit.
      val temp = root.resolve("ready.tmp")
      temp.writeSynced("ready $tag".encodeToByteArray())
      Files.move(temp.toPath(), ready.toPath(), ATOMIC_MOVE)
      try {
        CountDownLatch(1).await(2, TimeUnit.MINUTES)
        error("Writer still running at $cut after two minutes")
      } finally {
        check(ready.delete())
      }
    }

    fun recover() {
      val point = checkNotNull(cut)
      val files = checkedFiles()
      require(ready in files && ready.readText() == "ready $tag")
      require(base in files && library in files)
      assertEquals(original, readArchive(base))
      val bytes = inspect(point)
      val expected = if (point == Cut.PREPARED || point == Cut.INSTALLED) edited else original
      assertReopened(expected, bytes)
    }

    // Read raw state before constructing a store. catalog() performs the actual recovery.
    private fun inspect(point: Cut): ByteArray {
      val before = base.readBytes()
      val installed = point == Cut.INSTALLED
      val committed = point == Cut.PREPARED || installed
      val names = mutableSetOf(file.name)
      if (!installed || !compact) names.add(staging.name)
      if (committed) names.add(pending.name)
      assertEquals(tag, names, checkNotNull(library.list()).toSet())
      if (!installed) assertArrayEquals(tag, before, file.readBytes())
      when (point) {
        Cut.WRITING -> {
          assertTrue(tag, staging.length() > 0)
          // A complete append delta is also invalid if opened without its base.
          // Neither of our two writers puts a comment after the ZIP32 end record.
          val tail = staging.readBytes().takeLast(22)
          assertFalse(tag, tail.size == 22 && tail.take(4) == listOf<Byte>(0x50, 0x4b, 5, 6))
          assertThrows(ZipException::class.java) { ZipFile(staging).close() }
        }
        Cut.STAGED -> {
          val candidate = root.resolve("candidate.pn")
          val bytes = if (compact) staging.readBytes() else before + staging.readBytes()
          Files.write(candidate.toPath(), bytes, CREATE_NEW)
          try {
            assertEquals(tag, edited, readArchive(candidate))
          } finally {
            check(candidate.delete())
          }
        }
        Cut.PREPARED, Cut.INSTALLED -> {
          val intent = PreparedSave.read(pending)
          assertEquals(tag, !compact, intent.append)
          assertEquals(tag, before.size.toLong(), intent.baseSize)
          if (installed) intent.checkPayload(file, if (compact) 0 else intent.baseSize)
          else intent.checkPayload(staging)
        }
      }
      val expected = when {
        !committed -> before
        !compact -> before + staging.readBytes()
        installed -> file.readBytes()
        else -> staging.readBytes()
      }
      if (installed) assertArrayEquals(tag, expected, file.readBytes())
      return expected
    }

    private fun readArchive(source: File) = ZipFile(source).use {
      NotebookArchive.read(it, NotebookArchive.Profile.PRIVATE, verifyAssets = true).single()
    }

    private fun assertReopened(expected: NotebookDocument, bytes: ByteArray) {
      repeat(2) {
        val store = NotebookStore(library)
        val catalog = store.catalog()
        assertEquals(tag, listOf(file.name), checkNotNull(library.list()).toList())
        assertEquals(tag, 0, catalog.unreadable)
        assertEquals(tag, listOf(expected.info), catalog.notes)
        assertEquals(tag, mapOf(ID to expected.revision), catalog.revisions)
        assertEquals(tag, expected, store.load(ID))
        val recovered = ByteArrayOutputStream()
        store.copyAsset(ID, asset, recovered)
        assertArrayEquals(tag, attachment, recovered.toByteArray())
        assertArrayEquals(tag, bytes, file.readBytes())
        assertEquals(tag, listOf(file.name), checkNotNull(library.list()).toList())
      }
    }

    // Validate the entire small layout before any recovery or deletion. Never follow links.
    private fun checkedFiles(): List<File> {
      fun regular(item: File) {
        val stat = Os.lstat(item.path)
        require(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink == 1L)
      }
      require(OsConstants.S_ISDIR(Os.lstat(root.path).st_mode))
      regular(owner)
      require(owner.readText() == tag)
      val files = mutableListOf<File>()
      for (item in checkNotNull(root.listFiles())) {
        if (item == owner) continue
        if (item == library) {
          require(OsConstants.S_ISDIR(Os.lstat(item.path).st_mode))
          for (entry in checkNotNull(item.listFiles())) {
            require(entry.name in setOf(file.name, staging.name, pending.name, "$ID.pn.pending.new", "$ID.pn.next.full"))
            regular(entry)
            files.add(entry)
          }
        } else {
          require(item.name in setOf("base.pn", "candidate.pn", "source", "ready", "ready.tmp"))
          regular(item)
        }
        files.add(item)
      }
      return files
    }

    fun clean() {
      for (item in checkedFiles()) check(item.delete())
      check(owner.delete())
      check(root.delete())
    }
  }

  private companion object {
    const val TEST_PACKAGE = "dev.pampa.pampanotes.core.test"
    const val ID = "t10"
  }
}

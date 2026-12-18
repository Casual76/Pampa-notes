package dev.pampa.pampanotes.core.quaderno.storage

import android.os.Bundle
import android.system.Os
import android.system.OsConstants
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.model.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** T10-L. Only the external harness stops the test APK, after checking the exact ready line. */
class InkWriterDeviceTest {
  @Test fun journalSurvivesExit() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    require(instrumentation.context.packageName == TEST_PACKAGE && context.packageName == TEST_PACKAGE)
    val args = InstrumentationRegistry.getArguments()
    val keys = args.keySet().filter { it.startsWith("ink", ignoreCase = true) }.toSet()
    assumeTrue("T10-L requires inkStep, inkRun and inkCut", keys.isNotEmpty())
    require(keys == setOf("inkStep", "inkRun", "inkCut"))
    val step = requireNotNull(args.getString("inkStep"))
    val run = canonicalId(requireNotNull(args.getString("inkRun")))
    val cut = PublicationStep.valueOf(requireNotNull(args.getString("inkCut")))
    val trial = Trial(context.noBackupFilesDir, run, cut)
    fun verified() = instrumentation.sendStatus(2, Bundle().apply {
      putString("inkVerified", "$step $run $cut")
    })
    when (step) {
      "write" -> trial.write(::verified)
      "recover" -> trial.recover()
      "clean" -> trial.clean()
      else -> error("Unknown inkStep")
    }
    verified()
  }

  private class Trial(parent: File, private val id: String, private val cut: PublicationStep) {
    private val tag = "T10-L $id $cut\n"
    private val root = File(parent, "qn-ink-$id")
    private val owner = root.resolve("owner")
    private val ready = root.resolve("ready")
    private val recovered = root.resolve("recovered")
    private val updated = root.resolve("updated")
    private val library = root.resolve("library")
    private val noBackup = root.resolve("noBackup")
    private val file = library.resolve("$id.pn")
    private val staging = library.resolve("$id.pn.next")
    private val pending = library.resolve("$id.pn.pending")
    private val generation = library.resolve(".ink-library")
    private val scope get() = checkNotNull(noBackup.listFiles()).single()

    private val attachment = ByteArray(4096) { (it * 31).toByte() }
    private val asset = Asset(hash(attachment), attachment.size.toLong(), "application/octet-stream")
    private val page = NotePage(id = "page", height = 1528f, text = PageText("L"))
    private val base = NotebookDocument(
      info = NoteInfo(id = id, createdAt = 1L), revision = 1L, pages = listOf(page), originals = listOf(asset),
    )
    private val strokes = (1..COUNT).map { number ->
      val y = page.height + number * 16f - 10f
      val points = InkPoints.Builder(2).apply {
        add(100f, y, 0, .5f)
        add(120f, y + 4f, 8, .75f)
      }.buildOwned()
      PenStroke(id = "s$number", points = points)
    }

    init {
      require(OsConstants.S_ISDIR(Os.lstat(parent.path).st_mode))
    }

    private fun expected(count: Int, time: Long, revision: Long) = base.copy(
      info = base.info.copy(updatedAt = time), revision = revision,
      pages = listOf(page.copy(height = page.height + count * 16f, strokes = strokes.take(count))),
    )

    fun write(onReady: () -> Unit): Nothing {
      check(root.mkdir()) { "Expected a new T10-L run" }
      owner.writeSynced("owner $tag")
      val store = NotebookStore(library)
      assertEquals(InkRecoveryReport(), store.recoverInk(noBackup) { it.id == id })
      val source = root.resolve("source")
      Files.write(source.toPath(), attachment, CREATE_NEW)
      assertEquals(base, store.save(base.copy(revision = 0), mapOf(asset.sha256 to source)))
      check(source.delete())

      val publishing = CountDownLatch(1)
      val durable = CountDownLatch(1)
      val release = CountDownLatch(1)
      store.observeInkCommit = { if (it == COUNT.toLong()) durable.countDown() }
      store.observeInkPublication = { step ->
        if (step == cut) {
          publishing.countDown()
          try {
            release.await(3, TimeUnit.MINUTES)
          } finally {
            release.countDown()
          }
          error("Writer released at $cut without process exit")
        }
      }
      val session = store.editSession(store.load(id), { sheet, _ -> sheet }, {})
      fun append(stroke: PenStroke) {
        val sheet = session.state.value.page
        session.edit(sheet.copy(strokes = StrokeAppend(sheet.strokes, stroke), height = sheet.height + 16f))
      }
      try {
        append(strokes.first())
        check(publishing.await(30, TimeUnit.SECONDS)) { "First PN did not reach $cut" }
        val first = session.state.value.document.info.updatedAt
        // Only the journal can advance while the first PN snapshot is held at the cut.
        strokes.drop(1).forEach(::append)
        check(durable.await(30, TimeUnit.SECONDS)) { "Journal did not sync command $COUNT" }
        val current = session.state.value.document
        assertEquals(strokes, current.pages.single().strokes)
        updated.writeSynced("$first\n${current.info.updatedAt}\n")
        inspect(first)
        val temp = root.resolve("ready.tmp")
        temp.writeSynced(tag)
        check(release.count == 1L)
        Files.move(temp.toPath(), ready.toPath(), ATOMIC_MOVE)
        try {
          onReady()
          check(!release.await(2, TimeUnit.MINUTES)) { "Publication left $cut" }
          error("Test process still running at $cut after two minutes")
        } finally {
          check(ready.delete())
        }
      } finally {
        release.countDown()
      }
    }

    private fun File.writeSynced(text: String) {
      check(createNewFile())
      outputStream().use {
        it.write(text.encodeToByteArray())
        it.fd.sync()
      }
    }

    // Opening the store could finish a prepared publication. Inspect the raw ZIP and its delta first.
    private fun inspect(first: Long) {
      fun read(source: File) = ZipFile(source).use {
        NotebookArchive.read(it, NotebookArchive.Profile.PRIVATE, verifyAssets = true).single()
      }
      val one = expected(1, first, 2L)
      val records = checkNotNull(scope.resolve(id).list()).toSet()
      assertEquals(setOf(".ink-$id.head", ".ink-$id.records"), records)
      assertEquals(cut != PublicationStep.STAGED, pending.exists())
      if (pending.exists()) {
        val intent = PreparedSave.read(pending)
        assertTrue(intent.append)
        intent.checkPayload(staging)
        if (cut == PublicationStep.INSTALLED) intent.checkPayload(file, intent.baseSize)
      }
      if (cut == PublicationStep.INSTALLED) {
        assertEquals(one, read(file))
      } else {
        assertEquals(base, read(file))
        val candidate = root.resolve("candidate.pn")
        Files.write(candidate.toPath(), file.readBytes() + staging.readBytes(), CREATE_NEW)
        try {
          assertEquals(one, read(candidate))
        } finally {
          check(candidate.delete())
        }
      }
    }

    private fun assertRetired() {
      assertEquals(setOf(file.name, generation.name), checkNotNull(library.list()).toSet())
      assertTrue(checkNotNull(scope.list()).isEmpty())
    }

    fun recover() {
      val files = checkedFiles()
      val initial = ready in files
      require(initial != (recovered in files))
      require(file in files && generation in files && noBackup in files && updated in files)
      val times = updated.readLines().map(String::toLong)
      require(times.size == 2)
      if (initial) inspect(times.first()) else assertRetired()
      val staged = cut == PublicationStep.STAGED
      val expected = expected(COUNT, times.last(), if (staged) 2L else 3L)
      var restored = if (!initial) 0 else if (staged) COUNT else COUNT - 1
      var previous = if (initial) null else file.readBytes()
      repeat(2) {
        val store = NotebookStore(library)
        assertEquals(InkRecoveryReport(restored), store.recoverInk(noBackup) { it.id == id })
        assertRetired()
        val note = store.load(id)
        assertEquals(COUNT, note.pages.single().strokes.size)
        assertTrue("Ordered strokes and document after reopen ${it + 1}", note == expected)
        val bytes = ByteArrayOutputStream()
        store.copyAsset(id, note.originals.single(), bytes)
        assertArrayEquals(attachment, bytes.toByteArray())
        val archive = file.readBytes()
        previous?.let { assertArrayEquals(it, archive) }
        previous = archive
        restored = 0
      }
      // A repeated recover invocation must validate the finished PN without replaying anything.
      if (initial) Files.move(ready.toPath(), recovered.toPath(), ATOMIC_MOVE)
    }

    // Validate the complete tree before recovery or deletion. Only descend into known real directories.
    private fun checkedFiles(): List<File> {
      val files = mutableListOf<File>()
      fun scan(dir: File, vararg names: String, descend: (File) -> Unit = { error("Unexpected entry") }) {
        require(OsConstants.S_ISDIR(Os.lstat(dir.path).st_mode))
        for (item in checkNotNull(dir.listFiles())) {
          if (item.name in names) {
            val stat = Os.lstat(item.path)
            require(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink == 1L)
          } else descend(item)
          files.add(item)
        }
      }
      scan(root, owner.name, ready.name, "ready.tmp", recovered.name, updated.name, "source", "candidate.pn") {
        require(it == library || it == noBackup)
        require(OsConstants.S_ISDIR(Os.lstat(it.path).st_mode))
      }
      require(owner in files && owner.readText() == "owner $tag")
      if (ready in files) require(ready.readText() == tag)
      if (recovered in files) require(recovered.readText() == tag)
      if (library in files) scan(library, generation.name, ".ink-library.next", file.name, staging.name,
        pending.name, "$id.pn.pending.new", "$id.pn.next.full")
      if (noBackup in files) scan(noBackup) { directory ->
        require(generation in files)
        val uuid = canonicalId(generation.readText())
        require(directory.name == "${hash(library.canonicalPath.encodeToByteArray())}-$uuid")
        scan(directory) { note ->
          if (note.name != id) {
            val prefix = ".retired.$id."
            require(note.name.startsWith(prefix))
            canonicalId(note.name.removePrefix(prefix))
          }
          scan(note, ".ink-$id.head", ".ink-$id.records", ".ink-$id.next")
        }
      }
      return files
    }

    fun clean() {
      val files = checkedFiles()
      // Keep the generation and owner until their contents are gone, even if cleanup has to retry.
      val last = listOf(noBackup, generation, library, owner)
      for (item in files - last) check(item.delete())
      for (item in last) if (item in files) check(item.delete())
      check(root.delete())
    }
  }

  private companion object {
    const val TEST_PACKAGE = "dev.pampa.pampanotes.core.test"
    const val COUNT = 100
    fun canonicalId(value: String) = UUID.fromString(value).toString().also { require(it == value) }
    fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
  }
}

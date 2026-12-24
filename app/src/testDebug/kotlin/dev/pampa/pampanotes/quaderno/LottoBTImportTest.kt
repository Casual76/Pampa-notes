package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.samsung.SdocxFailure
import dev.pampa.pampanotes.core.quaderno.samsung.SdocxReadException
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import android.system.ErrnoException
import android.system.OsConstants
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Lotto BT · Bringing many notes in: what fits comes in, and what stays out says why. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LottoBTImportTest {
  @get:Rule val temp = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val directory = File(app.filesDir, "quaderno")
  private val store = NotebookStore(directory)
  private val model by lazy { QuadernoViewModel(app, SavedStateHandle()).also { it.settle() } }
  private val sources by lazy { NotebookStore(temp.newFolder("altrove")) }
  @After fun clean() { directory.deleteRecursively() }

  private fun until(what: String, done: () -> Boolean) {
    val end = System.nanoTime() + 20_000_000_000L
    while (!done()) { assertTrue(what, System.nanoTime() < end); ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); Thread.sleep(2) }
  }
  private fun QuadernoViewModel.settle() = until("settled") { !busy }

  /** A file with [titles] as its notes. */
  private fun archive(name: String, vararg titles: String): Uri {
    val ids = titles.map { sources.save(NotebookDocument(info = NoteInfo(title = it))).info.id }
    return Uri.fromFile(File(temp.root, "$name.pn").also { sources.export(ids, it) })
  }
  private fun offered(name: String, stream: () -> InputStream): Uri = (if (name.endsWith(".txt")) Uri.fromFile(File(temp.root, name))
    else Uri.parse("content://example.quaderno/import/$name")).also {
    shadowOf(app.contentResolver).registerInputStreamSupplier(it) { stream() }
  }

  @Test fun whatGoesBeyondTheLimitStaysOutByItself() {
    val uris = listOf(archive("prime", "Uno", "Due"), archive("troppe", "Tre", "Quattro"), archive("ultima", "Cinque"))
    val review = runBlocking { prepareBatch(app, store, NoteInfo.ROOT, uris, most = 3) {} }
    assertEquals(listOf("Uno", "Due", "Cinque"), review.notes.map { it.title })
    assertEquals(listOf(ImportFailure("troppe", R.string.qlottobt_batch_full)), review.failures)
    // What had already been written of it is gone: the others can be published.
    review.pending.commit(review.revisions)
    assertEquals(setOf("Uno", "Due", "Cinque"), store.catalog().notes.mapTo(hashSetOf()) { it.title })
  }

  @Test fun aSamsungNoteWhichStayedOutIsNotCalledADuplicate() {
    val note = File(temp.root, "ottica.sdocx").also { syntheticSamsung(it, newId(), "Onde") }
    val again = File(temp.root, "ottica-copia.sdocx").also { note.copyTo(it) }
    // It did not come in, so its copy is not one more of the same: it stays out for the same reason.
    val full = runBlocking { prepareBatch(app, store, NoteInfo.ROOT, listOf(archive("prima", "Uno"), Uri.fromFile(note), Uri.fromFile(again)), most = 1) {} }
    assertEquals(listOf(R.string.qlottobt_batch_full, R.string.qlottobt_batch_full), full.failures.map { it.reason })
    full.pending.close()
    // Once it is in, its copy is.
    val both = runBlocking { prepareBatch(app, store, NoteInfo.ROOT, listOf(Uri.fromFile(note), Uri.fromFile(again))) {} }
    assertEquals(1, both.notes.size)
    assertEquals(listOf(R.string.qn_samsung_known), both.failures.map { it.reason })
    both.pending.close()
  }

  @Test fun tooManyFilesAreSaidBeforeReadingThem() {
    model.chooseMany(List(1_001) { Uri.parse("content://example.quaderno/mai/$it") })
    model.settle()
    assertEquals(app.getString(R.string.qlottobt_too_many), model.message)
    assertNull(model.batch)
  }

  @Test fun aFullDiskIsNotAFileWhichCannotBeRead() {
    val full = offered("piena") { object : InputStream() {
      override fun read(): Int = throw IOException("write failed: ENOSPC (No space left on device)")
    } }
    model.chooseMany(listOf(archive("buona", "Uno"), full, archive("altra", "Due"))); model.settle()
    assertEquals(app.getString(R.string.qn_import_space), model.message)
    assertNull("nothing goes on by halves", model.batch)
    model.dismissMessage()
    model.choose(full); model.settle()
    assertEquals(app.getString(R.string.qn_import_space), model.message)
    assertTrue(IOException(IOException("No space left on device")).isNoSpace())
    assertTrue(IOException("write failed", ErrnoException("write", OsConstants.ENOSPC)).isNoSpace())
    assertFalse(IOException("Unreadable document").isNoSpace())
    // The name of a file is not a reason, whatever it says.
    assertFalse(FileNotFoundException("/a/No space left.txt: open failed: ENOENT (No such file or directory)").isNoSpace())
    assertFalse(FileNotFoundException("Missing file at /a/No space left on device").isNoSpace())
    assertFalse(FileNotFoundException("Missing file at /a/(No space left on device)").isNoSpace())
    assertTrue(FileNotFoundException("/a/copia.pn (No space left on device)").isNoSpace())
    assertFalse(IOException("ENOSPC (No space left on device)", ErrnoException("open", OsConstants.ENOENT)).isNoSpace())
    model.dismissMessage()
    val gone = offered("No%20space%20left") { throw FileNotFoundException("Missing file at /a/(No space left on device)") }
    model.chooseMany(listOf(archive("terza", "Tre"), gone, archive("quarta", "Quattro"))); model.settle()
    assertEquals(listOf("Tre", "Quattro"), model.batch!!.notes.map { it.title })
    assertEquals(1, model.batch!!.failures.size)
  }

  @Test fun whatCameDuringACancelledImportIsDoneAtOnce() {
    val asked = CountDownLatch(1); val go = CountDownLatch(1)
    val slow = offered("lenta") { object : InputStream() {
      override fun read(): Int { asked.countDown(); go.await(20, TimeUnit.SECONDS); return -1 }
    } }
    try {
      model.chooseMany(listOf(slow, archive("buona", "Uno")))
      until("reading") { asked.count == 0L }
      assertTrue(model.busy)
      model.createFromShortcut()
      assertNull(model.session)
      model.stopPreparing()
      until("the new note is open") { model.session != null && !model.busy }
      assertNull(model.batch)
    } finally { go.countDown() }
  }

  @Test fun aSlowFileCanBeGivenUpAlsoByItself() {
    val asked = CountDownLatch(1); val go = CountDownLatch(1)
    val slow = offered("sola") { object : InputStream() {
      override fun read(): Int { asked.countDown(); go.await(20, TimeUnit.SECONDS); return -1 }
    } }
    try {
      model.choose(slow)
      until("reading") { asked.count == 0L }
      ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS)
      assertEquals(1 to 1, model.importProgress)
      model.stopPreparing()
      model.settle()
      assertNull(model.importProgress)
      assertNull(model.message)
      assertNull(model.preview)
    } finally { go.countDown() }
  }

  @Test fun aTextGivenUpAtItsLastByteStaysOutOfTheLibrary() {
    val asked = CountDownLatch(1); val go = CountDownLatch(1); val given = CountDownLatch(1)
    val slow = offered("testo.txt") { object : InputStream() {
      private var first = true
      override fun read(): Int = throw AssertionError()
      override fun read(into: ByteArray, from: Int, count: Int): Int {
        if (first) { first = false; into[from] = 'a'.code.toByte(); return 1 }
        asked.countDown(); go.await(20, TimeUnit.SECONDS)
        return -1
      }
      override fun close() = given.countDown()
    } }
    model.choose(slow)
    until("waiting for the end") { asked.count == 0L }
    model.stopPreparing()
    model.settle()
    go.countDown()
    assertTrue(given.await(20, TimeUnit.SECONDS))
    Thread.sleep(300)
    assertEquals(emptyList<String>(), store.catalog().notes.map { it.title })
  }

  @Test fun whatIsAlreadyInTheLibraryIsSeenAlsoAfterAnnulla() {
    val old = store.save(NotebookDocument(info = NoteInfo(title = "Vecchia", trashedAt = 1L)))
    val held = CountDownLatch(1); val release = CountDownLatch(1)
    val indexed = model.store.onNoteChanged
    // As soon as the note is written somebody else is reading the library, and its list has to wait.
    model.store.onNoteChanged = { doc ->
      indexed?.invoke(doc)
      if (held.count > 0) {
        thread {
          runCatching { model.store.purge(old.info.id, old.revision, allowed = { held.countDown(); release.await(20, TimeUnit.SECONDS); false }) }
        }
        held.await(20, TimeUnit.SECONDS)
      }
    }
    try {
      model.choose(offered("Onde.txt") { "Onde e luce".byteInputStream() })
      until("written") { held.count == 0L }
      repeat(100) { ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); Thread.sleep(3) }
      model.stopPreparing()
    } finally { release.countDown() }
    until("the list shows it") { !model.busy && model.catalog.notes.count { it.trashedAt == null } == 1 }
    assertNull("nothing opens after «Annulla»", model.session)
  }

  @Test fun aNoteOpenedMeanwhileStaysAndNothingIsSaid() {
    val files = listOf(archive("a", "Uno"), archive("b", "Due"))
    model.createFromShortcut(); model.settle()
    val open = model.session
    model.chooseMany(files); model.settle()
    assertSame(open, model.session)
    assertNull(model.message)
    assertNull(model.batch)
  }

  @Test fun samsungNotesSaysWhatIsWrong() {
    fun reason(failure: SdocxFailure) = importProblem(SdocxReadException(failure))
    assertEquals(R.string.qlottobt_samsung_version, reason(SdocxFailure.UNSUPPORTED_VERSION))
    assertEquals(R.string.qlottobt_samsung_broken, reason(SdocxFailure.INTEGRITY))
    assertEquals(R.string.qlottobt_samsung_limit, reason(SdocxFailure.LIMIT))
    assertEquals(R.string.qlottobt_samsung_layout, reason(SdocxFailure.UNSUPPORTED_LAYOUT))
    assertEquals(R.string.qlottobt_samsung_format, reason(SdocxFailure.FORMAT))
    assertNull(importProblem(IOException()))
  }
}

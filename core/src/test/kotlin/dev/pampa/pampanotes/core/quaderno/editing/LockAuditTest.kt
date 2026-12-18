package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.UnconfirmedPublication
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LockAuditTest {
  @get:Rule val folder = TemporaryFolder()

  @Test fun aRevertedUnlockIsNeverRepublished() = runBlocking {
    val written = mutableListOf<Boolean>()
    var first = true
    val session = NotebookSession(NotebookDocument(info = NoteInfo(locked = true))) { doc, _ ->
      synchronized(written) { written += doc.info.locked }
      if (first) {
        first = false
        throw UnconfirmedPublication(IOException("conferma persa"))
      }
      doc
    }
    val result = withTimeout(5_000L) { session.changeLock(false) { true } }
    assertFalse(result.commandSaved)
    assertEquals(true, result.published)
    assertTrue(session.state.value.document.info.locked)
    session.rename("Una modifica qualunque")
    assertTrue(withTimeout(5_000L) { session.flush() })
    assertEquals(listOf(false, true), written)
  }

  // Blocco confermato su disco, poi fallisce una modifica arrivata durante la scrittura. Il ViewModel vede flush() falso,
  // annulla il blocco in memoria e dice «non riuscito»; la riprova scrive locked=false senza alcuna autenticazione.
  @Test fun aConfirmedLockIsNotUndoneByALaterFailedEdit() = runBlocking {
    val entered = CountDownLatch(1)
    val gate = CountDownLatch(1)
    val published = mutableListOf<Boolean>()
    var calls = 0
    val session = NotebookSession(NotebookDocument()) { doc, _ ->
      val n = synchronized(published) { ++calls }
      if (n == 1) {
        entered.countDown()
        check(gate.await(5, TimeUnit.SECONDS))
      }
      if (n == 2) throw IOException("disco pieno")
      synchronized(published) { published += doc.info.locked }
      doc
    }
    val lock = async(start = CoroutineStart.UNDISPATCHED) { session.changeLock(true) { error("già confermato") } }
    assertTrue(entered.await(5, TimeUnit.SECONDS))
    session.rename("Scritto durante il blocco")
    gate.countDown()
    assertFalse(withTimeout(5_000L) { session.flush() })
    assertEquals(listOf(true), published) // il blocco è sul disco
    assertTrue(lock.await().commandSaved)
    assertTrue(session.state.value.document.info.locked)
    session.retry()
    assertTrue(withTimeout(5_000L) { session.flush() })
    assertTrue("nessuno sblocco senza autenticazione", published.last())
  }

  @Test fun unlockStaysProtectedDuringReadbackAndCannotBeReplayedOnReadFailure() = runBlocking {
    val written = mutableListOf<Boolean>()
    val checkDisk = CountDownLatch(1)
    val release = CountDownLatch(1)
    val session = NotebookSession(NotebookDocument(info = NoteInfo(locked = true))) { doc, _ ->
      written += doc.info.locked
      if (written.size == 1) throw UnconfirmedPublication(IOException("conferma persa"))
      doc
    }
    val result = async(start = CoroutineStart.UNDISPATCHED) {
      session.changeLock(false) {
        checkDisk.countDown()
        check(release.await(5, TimeUnit.SECONDS))
        throw IOException("lettura non disponibile")
      }
    }
    try {
      assertTrue(checkDisk.await(5, TimeUnit.SECONDS))
      session.retry()
      session.rename("Modifica durante la verifica")
      assertTrue(session.state.value.document.info.locked)
      assertEquals(SaveState.SAVING, session.state.value.save)
    } finally { release.countDown() }
    assertNull(withTimeout(5_000L) { result.await() }.published)
    session.retry()
    assertTrue(withTimeout(5_000L) { session.flush() })
    assertEquals(listOf(false, true), written)
    assertEquals("Modifica durante la verifica", session.state.value.document.info.title)
  }

  @Test fun savingAnEarlierEditCannotConfirmTheLock() = runBlocking {
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val written = mutableListOf<Boolean>()
    val session = NotebookSession(NotebookDocument()) { doc, _ ->
      written += doc.info.locked
      if (written.size == 1) {
        entered.countDown()
        check(release.await(5, TimeUnit.SECONDS))
      }
      doc.copy(revision = doc.revision + 1)
    }
    session.rename("Prima del blocco")
    assertTrue(entered.await(5, TimeUnit.SECONDS))
    val lock = async(start = CoroutineStart.UNDISPATCHED) { session.changeLock(true) { error("scrittura riuscita") } }
    release.countDown()
    assertTrue(withTimeout(5_000) { lock.await() }.commandSaved)
    assertTrue(withTimeout(5_000) { session.flush() })
    assertEquals(listOf(false, true), written)
  }

  @Test fun lostUnlockConfirmationAndReadbackDoNotConflictWithOurOwnWrite() = runBlocking {
    val disk = NotebookStore(folder.newFolder())
    val start = disk.save(NotebookDocument(info = NoteInfo(locked = true)))
    val writes = mutableListOf<Boolean>()
    val session = NotebookSession(start) { doc, files ->
      writes += doc.info.locked
      val saved = disk.save(doc, files)
      if (writes.size == 1) throw UnconfirmedPublication(IOException("conferma persa"))
      saved
    }
    val result = session.changeLock(false, matches = { disk.load(session.noteId) == it }) { throw IOException() }
    assertNull(result.published)
    assertTrue(session.state.value.document.info.locked)
    assertFalse(disk.inspect(session.noteId).info.locked)
    session.retry()
    assertTrue(withTimeout(5_000) { session.flush() })
    assertEquals(listOf(false, true), writes)
    assertEquals(3L, session.state.value.document.revision)
    assertEquals(session.state.value.document, disk.load(session.noteId))
  }

  @Test fun aDifferentWriterAtTheExpectedRevisionCannotBeAdoptedAsOurUnlock() = runBlocking {
    val disk = NotebookStore(folder.newFolder())
    val start = disk.save(NotebookDocument(info = NoteInfo(locked = true)))
    var first = true
    val session = NotebookSession(start) { doc, files ->
      if (first) {
        first = false
        disk.save(start.copy(info = start.info.copy(title = "Altro autore")))
        throw UnconfirmedPublication(IOException("conferma persa"))
      }
      disk.save(doc, files)
    }
    val result = session.changeLock(false, matches = { disk.load(session.noteId) == it }) { throw IOException() }
    assertNull(result.published)
    session.retry()
    assertFalse(withTimeout(5_000) { session.flush() })
    assertEquals(SaveState.CONFLICT, session.state.value.save)
    assertEquals("Altro autore", disk.inspect(session.noteId).info.title)
  }
}

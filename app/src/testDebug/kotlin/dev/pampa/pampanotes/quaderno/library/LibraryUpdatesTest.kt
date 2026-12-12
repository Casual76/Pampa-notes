package dev.pampa.pampanotes.quaderno.library

import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LibraryUpdatesTest {
  @Test fun failureOfTheParentWriteRetainsBothPendingFoldersForOneRetry() = runBlocking {
    val waiting = CompletableDeferred<Unit>()
    val resume = CompletableDeferred<Unit>()
    val edits = LibraryUpdates()
    val base = LibraryPreferences()
    val first = edits.enqueue(base) { it.put("a", LibraryFolder("A")).visit("a") }
    val writer = launch {
      val result = runCatching {
        edits.flush { waiting.complete(Unit); resume.await(); throw IOException("storage full") }
      }
      assertTrue(result.exceptionOrNull() is IOException)
    }
    waiting.await()
    val second = edits.enqueue(first) { it.put("b", LibraryFolder("B", "a")).visit("b") }
    assertEquals("b", second.currentId)
    resume.complete(Unit)
    writer.join()
    assertTrue(edits.pending)
    var calls = 0
    var durable = base
    edits.flush { apply ->
      calls++
      durable = apply(durable)
      durable
    }
    assertEquals(second, durable)
    assertFalse(edits.pending)
    assertEquals(1, calls)
  }
}

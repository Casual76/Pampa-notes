package dev.pampa.pampanotes.quaderno.editor

import dev.pampa.pampanotes.core.quaderno.model.NotePage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class SelectionWorkTest {
  @Test fun pendingPageTransferCannotOutliveTheSelectionOrASecondCommand() = runBlocking {
    val task = SelectionWork()
    val entered = CompletableDeferred<Unit>()
    val resume = CompletableDeferred<Unit>()
    val owned = linkedSetOf("original")
    val seen = mutableListOf<String>()
    val first = requireNotNull(task.transfer(this, owned, { ids ->
      entered.complete(Unit)
      resume.await()
      seen += ids
      true
    }, { fail() }))
    withTimeout(3_000) { entered.await() }
    assertTrue(task.busy)
    assertNull(task.transfer(this, owned, { true }, { fail() }))
    assertTrue(task.cancel())
    resume.complete(Unit)
    first.join()
    assertTrue(seen.isEmpty())
    val second = requireNotNull(task.transfer(this, owned, { ids -> seen += ids; false }, {
      assertFalse(task.busy)
      assertFalse(it)
    }))
    owned.clear()
    second.join()
    assertEquals(listOf("original"), seen)
    assertFalse(task.busy)
  }

  @Test fun changingSelectionDoesNotPublishTheOldWorkOrDismissTheNewSelection() = runBlocking {
    val task = SelectionWork()
    val current = mutableSetOf("a")
    val initial = CountDownLatch(1)
    val resume = CountDownLatch(1)
    var publishCount = 0
    var captured = emptySet<String>()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    val job = requireNotNull(task.submit(scope, current, {
      initial.countDown()
      check(resume.await(5, TimeUnit.SECONDS))
      captured = it
      NotePage()
    }, { expected, _ -> if (expected == current) publishCount++ }))
    assertTrue(initial.await(2, TimeUnit.SECONDS))
    current.clear()
    current.add("b")
    resume.countDown()
    withTimeout(5_000) { job.join() }
    assertEquals(setOf("a"), captured)
    assertEquals(setOf("b"), current)
    assertEquals(0, publishCount)
    assertFalse(task.busy)
    scope.cancel()
  }

  @Test fun undoDuringAPendingTransformCancelsOnlyThePendingTransform() = runBlocking {
    val task = SelectionWork()
    val initial = CountDownLatch(1)
    val resume = CountDownLatch(1)
    var previousEdits = 1
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    val job = requireNotNull(task.submit(scope, setOf("a"), {
      initial.countDown()
      check(resume.await(5, TimeUnit.SECONDS))
      NotePage()
    }, { _, _ -> previousEdits++ }))
    assertTrue(initial.await(2, TimeUnit.SECONDS))
    assertTrue(task.busy)
    assertNull(task.submit(scope, setOf("a"), { NotePage() }, { _, _ -> fail() }))
    if (!task.cancel()) previousEdits--
    resume.countDown()
    withTimeout(5_000) { job.join() }
    assertEquals(1, previousEdits)
    assertFalse(task.busy)
    assertFalse(task.cancel())
    scope.cancel()
  }
}

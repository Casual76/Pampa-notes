package dev.pampa.pampanotes.quaderno.editor

import dev.pampa.pampanotes.core.quaderno.model.NotePage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class SelectionWorkTest {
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

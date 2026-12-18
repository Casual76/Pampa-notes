package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.model.TapePattern
import dev.pampa.pampanotes.core.quaderno.model.TapeStyle
import dev.pampa.pampanotes.core.quaderno.storage.InkJournal.*
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InkJournalTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  private val scope = Scope("library", "generation", "note")
  private val base = Base(scope, UUID.randomUUID(), Index(7, "a".repeat(64)))
  private val candidate = Index(8, "b".repeat(64))
  private fun open(directory: File = folder.root, expected: Scope = scope) = InkJournal(directory, expected) { true }

  private fun addition(n: Long) = Addition(n, "page-${n % 2}", 1600f + n, 1234 + n,
    PenStroke(id = "s-$n", color = 0xffcceedd.toInt(), width = 4.25f, points = InkPoints.Builder(2).apply {
      add(10f, 20f, 0)
      add(12f, 21f, 9, 0f, .4f, -1.5f)
    }.buildOwned()))

  @Test fun delayedPublicationBindsAnExactPrefixInsideAGroupAndKeepsBothBlockVersions() {
    val journal = open()
    assertNull(journal.read())
    val writer = journal.start(base)
    val a = addition(1)
    val b = addition(2).copy(stroke = addition(2).stroke.copy(
      brush = Brush.TAPE, tape = TapeStyle(TapePattern.DOTS), audio = AudioAnchor("part", 17, 26),
      storedAttributes = listOf("future.attr" to "preservato", "tape.pattern" to "DOTS"),
    ))
    writer.append(listOf(a, b))
    writer.receipt(1, candidate)
    writer.append(listOf(addition(3)))
    val second = Index(9, "c".repeat(64))
    writer.receipt(3, second)
    val state = requireNotNull(open().read())
    assertEquals(base, state.base)
    assertEquals(listOf(a, b, addition(3)), state.additions)
    assertEquals(listOf(1L to candidate, 3L to second), state.receipts.map { it.through to it.candidate })
    assertNotEquals(state.receipts.first().prefixSha256, state.receipts.last().prefixSha256)
    assertNull(state.barrier)
    val other = folder.newFolder()
    val separate = open(other).start(base)
    separate.append(listOf(a))
    separate.receipt(1, candidate)
    assertEquals(state.receipts.first(), requireNotNull(open(other).read()).receipts.single())
  }

  @Test fun retriesDoNotDuplicateChangeOrSkipCommandsOrMoveAReceipt() {
    val a = addition(1)
    val b = addition(2)
    open().start(base).apply {
      append(listOf(a, b))
      receipt(1, candidate)
      barrier(3)
    }
    val state = requireNotNull(open().read())
    assertEquals(3L, state.barrier)
    val retry = open().start(base)
    retry.append(listOf(a, b))
    retry.receipt(1, candidate)
    retry.barrier(3)
    assertThrows(IllegalArgumentException::class.java) { retry.append(listOf(a.copy(height = 99f))) }
    assertThrows(IllegalArgumentException::class.java) { retry.receipt(2, candidate) }
    assertThrows(IllegalArgumentException::class.java) { retry.receipt(3, candidate.copy(revision = 9)) }
    assertThrows(IllegalArgumentException::class.java) { retry.append(listOf(addition(3))) }
    assertThrows(IllegalArgumentException::class.java) { retry.append(listOf(addition(4))) }
    assertThrows(IllegalArgumentException::class.java) { retry.barrier(4) }
    assertEquals(state, open().read())
  }

  @Test fun aStagedPlanCanBeReplacedAtTheSameRevisionWithoutRetargetingAnyReceipt() {
    val first = open().start(base)
    first.append(listOf(addition(1)))
    first.receipt(1, candidate)
    // The plan never reached PREPARED. The next plan can target the same revision.
    val other = candidate.copy(sha256 = "d".repeat(64))
    val longer = candidate.copy(sha256 = "e".repeat(64))
    val retry = open().start(base)
    retry.receipt(1, other)
    retry.append(listOf(addition(2)))
    retry.receipt(2, longer)
    val again = open().start(base)
    again.receipt(1, candidate)
    assertThrows(IllegalArgumentException::class.java) { again.receipt(2, candidate) }
    assertThrows(IllegalArgumentException::class.java) { again.receipt(1, longer) }
    val receipts = requireNotNull(open().read()).receipts
    assertEquals(listOf(1L to candidate, 1L to other, 2L to longer), receipts.map { it.through to it.candidate })
    assertEquals(receipts[0].prefixSha256, receipts[1].prefixSha256)
    assertNotEquals(receipts[0].prefixSha256, receipts[2].prefixSha256)
  }

  @Test fun failedGroupDoesNotMakeItsFirstCommandDurable() {
    val writer = open().start(base)
    assertThrows(IllegalArgumentException::class.java) { writer.append(emptyList()) }
    assertThrows(IllegalArgumentException::class.java) {
      writer.append(List(InkJournalCodec.MAX_GROUP + 1) { addition(it + 1L) })
    }
    assertThrows(IllegalArgumentException::class.java) { writer.append(listOf(addition(1), addition(3))) }
    assertThrows(IllegalArgumentException::class.java) { writer.append(listOf(addition(1), addition(1))) }
    assertThrows(IllegalArgumentException::class.java) { writer.barrier(2) }
    assertThrows(IllegalArgumentException::class.java) { writer.receipt(1, candidate) }
    assertTrue(requireNotNull(open().read()).additions.isEmpty())
    writer.append((1L..100L).map(::addition))
    assertThrows(IllegalArgumentException::class.java) { writer.receipt(0, candidate) }
    assertThrows(IllegalArgumentException::class.java) { writer.receipt(1, base.index) }
    assertEquals((1L..100L).map(::addition), requireNotNull(open().read()).additions)
  }

  @Test fun scopeAndIndexMustMatchBeforeResumingEvenAtEqualRevision() {
    val resumed = base.copy(afterCommand = 12)
    open().start(resumed).append(listOf(addition(13)))
    val state = open().read()
    assertThrows(IllegalArgumentException::class.java) { open(expected = scope.copy(generation = "other")).read() }
    assertThrows(IllegalArgumentException::class.java) { open(expected = scope.copy(library = "other")).read() }
    for (other in listOf(base, resumed.copy(session = UUID.randomUUID()),
      resumed.copy(index = base.index.copy(sha256 = "f".repeat(64))), resumed.copy(index = candidate))) {
      assertThrows(IllegalArgumentException::class.java) { open().start(other) }
    }
    assertEquals(state, open().read())
  }

  @Test fun invalidInputNeverBecomesAnUnreadableRecord() {
    assertThrows(IllegalArgumentException::class.java) { Index(1, "z".repeat(64)) }
    assertThrows(IllegalArgumentException::class.java) { Index(0, "0".repeat(64)) }
    assertThrows(IllegalArgumentException::class.java) { scope.copy(noteId = "../x") }
    val a = addition(1)
    val writer = open().start(base)
    for (bad in listOf(a.stroke.copy(width = Float.NaN), a.stroke.copy(id = ""),
      a.stroke.copy(audio = AudioAnchor("part", 20, 10)),
      a.stroke.copy(storedAttributes = List(33) { "attr" to "" }),
      a.stroke.copy(brush = Brush.TAPE, tape = TapeStyle(TapePattern.GRID),
        storedAttributes = List(32) { "unknown$it" to "" }))) {
      assertThrows(IllegalArgumentException::class.java) { writer.append(listOf(a.copy(stroke = bad))) }
    }
    assertThrows(IllegalArgumentException::class.java) { writer.append(listOf(a.copy(height = Float.POSITIVE_INFINITY))) }
    assertThrows(IllegalArgumentException::class.java) { writer.append(listOf(a.copy(pageId = ""))) }
    writer.append(listOf(a))
    assertEquals(listOf(a), requireNotNull(open().read()).additions)
  }
}

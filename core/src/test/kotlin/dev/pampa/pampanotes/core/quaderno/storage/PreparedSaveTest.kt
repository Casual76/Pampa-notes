package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PreparedSaveTest {
  @get:Rule val folder = TemporaryFolder()

  private fun publish(
    file: File,
    note: NotebookDocument,
    compact: Boolean = false,
    observe: (PublicationStep) -> Unit = {},
  ) {
    val plan = NotebookArchive.Plan(listOf(note), NotebookArchive.Profile.PRIVATE)
    val keep = if (file.exists()) ZipFile(file).use(plan::retained) else emptySet()
    PrivateZip(file, observe).publish(keep, compact) { out ->
      plan.write(out, keep) { error("no assets") }
    }
  }

  private fun copy(directory: File): File {
    val target = folder.newFolder()
    requireNotNull(directory.listFiles()).forEach { it.copyTo(File(target, it.name)) }
    return target
  }

  private fun assertRecovered(directory: File, expected: NotebookDocument) {
    val id = expected.info.id
    repeat(2) {
      val store = NotebookStore(directory)
      assertEquals(listOf(expected.info), store.catalog().notes)
      assertEquals(expected, store.load(id))
    }
    assertEquals(listOf("$id.pn"), directory.list()!!.toList())
  }

  private val first = NotebookDocument(info = NoteInfo(title = "prima"), revision = 1)
  private val second = first.copy(info = first.info.copy(title = "seconda"), revision = 2)
  private val name get() = first.info.id + ".pn"

  @Test fun firstCreationAndCompactionAreRecoverableBeforeAndAfterRename() {
    val directory = folder.newFolder()
    for (note in listOf(first, second)) {
      val cuts = mutableMapOf<PublicationStep, File>()
      publish(File(directory, name), note, compact = true) { cuts[it] = copy(directory) }
      assertEquals(PublicationStep.entries.toSet(), cuts.keys)
      for ((step, snapshot) in cuts) {
        if (step == PublicationStep.STAGED) {
          if (note === first) {
            assertTrue(NotebookStore(snapshot).catalog().notes.isEmpty())
            assertTrue(snapshot.listFiles()!!.isEmpty())
          }
          else assertRecovered(snapshot, first)
        } else assertRecovered(snapshot, note)
      }
    }
  }

  @Test fun pendingIncrementalGenerationResumesEvenWithAnIncompleteFooter() {
    val directory = folder.newFolder()
    val file = File(directory, name)
    publish(file, first)
    val base = file.length()
    val cuts = mutableMapOf<PublicationStep, File>()
    publish(file, second) { cuts[it] = copy(directory) }
    assertRecovered(cuts.getValue(PublicationStep.STAGED), first)
    val prepared = cuts.getValue(PublicationStep.PREPARED)
    val delta = File(prepared, name + ".next").readBytes()
    assertEquals(file.length(), base + delta.size)
    for (cut in listOf(0, 1, 41, delta.size / 2, delta.size - 22, delta.size - 1, delta.size)) {
      val interrupted = copy(prepared)
      File(interrupted, name).appendBytes(delta.copyOf(cut))
      assertRecovered(interrupted, second)
    }
    assertRecovered(cuts.getValue(PublicationStep.INSTALLED), second)
  }

  /** Lotto DB · The battery goes away: the file is as long as it should be, and what was added is not there, all or in part. */
  @Test fun aHoleInWhatWasBeingAddedIsWrittenAgain() {
    val directory = folder.newFolder()
    val file = File(directory, name)
    publish(file, first)
    lateinit var prepared: File
    publish(file, second) { if (it == PublicationStep.PREPARED) prepared = copy(directory) }
    val delta = File(prepared, name + ".next").readBytes()
    fun hole(from: Int, to: Int, length: Int = delta.size) = delta.copyOf(length).also { it.fill(0, from, to) }
    val torn = listOf(hole(0, delta.size), hole(0, delta.size / 2), hole(delta.size / 2, delta.size), hole(30, 60),
      hole(0, delta.size / 3, delta.size / 3), hole(10, 50, delta.size - 1), ByteArray(delta.size) { (it * 7).toByte() })
    for (tail in torn) {
      val interrupted = copy(prepared)
      File(interrupted, name).appendBytes(tail)
      assertRecovered(interrupted, second)
    }
    // Wherever the hole is, and however long.
    for (from in 0 until delta.size step maxOf(1, delta.size / 97)) for (length in listOf(1, 16, 200)) {
      val interrupted = copy(prepared)
      File(interrupted, name).appendBytes(hole(from, minOf(delta.size, from + length)))
      assertRecovered(interrupted, second)
    }
  }

  @Test fun aSecondInterruptionDuringReplayCanBeRecoveredAgain() {
    val directory = folder.newFolder()
    val file = File(directory, name)
    publish(file, first)
    lateinit var pending: File
    publish(file, second) { if (it == PublicationStep.PREPARED) pending = copy(directory) }
    lateinit var next: File
    PrivateZip(File(pending, name)) { if (it == PublicationStep.INSTALLED) next = copy(pending) }.recover()
    assertRecovered(next, second)
    assertRecovered(pending, second)
  }

  @Test fun aStaleOrDamagedTransactionCannotOverrideAnotherDocumentOrItsBase() {
    val directory = folder.newFolder()
    val file = File(directory, name)
    publish(file, first)
    lateinit var pending: File
    publish(file, second) { if (it == PublicationStep.PREPARED) pending = copy(directory) }
    for (suffix in listOf(".next", ".pending")) {
      val damaged = copy(pending)
      val current = File(damaged, name)
      val original = current.readBytes()
      RandomAccessFile(File(damaged, name + suffix), "rw").use { output ->
        output.seek(12)
        val byte = output.readByte()
        output.seek(12)
        output.write(byte.toInt() xor 1)
      }
      assertThrows(Exception::class.java) { PrivateZip(current).recover() }
      assertArrayEquals(original, current.readBytes())
    }
    val competing = copy(pending)
    val other = File(competing, name)
    File(competing, name + ".pending").delete()
    File(competing, name + ".next").delete()
    publish(other, second.copy(info = second.info.copy(title = "secondb")))
    val snapshot = other.readBytes()
    for (suffix in listOf(".next", ".pending")) {
      File(pending, name + suffix).copyTo(File(competing, name + suffix))
    }
    assertThrows(Exception::class.java) { PrivateZip(other).recover() }
    assertArrayEquals(snapshot, other.readBytes())
  }

  @Test fun failureReportedToTheLiveSessionCannotSilentlyCommitOnTheNextAttempt() {
    val directory = folder.newFolder()
    val file = File(directory, name)
    publish(file, first)
    assertThrows(IOException::class.java) {
      publish(file, second) { if (it == PublicationStep.PREPARED) throw IOException("disk full") }
    }
    assertRecovered(directory, first)
    val next = second.copy(info = first.info.copy(title = "nuovo tentativo"))
    publish(file, next)
    assertRecovered(directory, next)
  }

  @Test fun obsoleteLegacyCheckpointCannotTruncateALaterGenerationWithTheSamePrefix() {
    val directory = folder.newFolder()
    val file = File(directory, name)
    publish(file, first)
    val record = PrivateZip(file).checkpoint(file.length() + 65536)
    publish(file, second)
    val expected = file.readBytes()
    File(directory, name + ".rollback").writeBytes(record)
    assertThrows(Exception::class.java) { PrivateZip(file).recover() }
    assertArrayEquals(expected, file.readBytes())
  }

  @Test fun anOverflowInThePendingRecordCannotHideOtherNotes() {
    val directory = folder.newFolder()
    val file = File(directory, name)
    publish(file, first)
    lateinit var pending: File
    publish(file, second) { if (it == PublicationStep.PREPARED) pending = copy(directory) }
    val witness = NotebookDocument(info = NoteInfo(title = "Healthy"), revision = 1)
    publish(File(pending, witness.info.id + ".pn"), witness)
    RandomAccessFile(File(pending, name + ".pending"), "rw").use {
      it.seek(8L)
      it.writeLong(Long.MAX_VALUE)
    }
    val catalog = NotebookStore(pending).catalog()
    assertEquals(1, catalog.unreadable)
    assertEquals(listOf(witness.info), catalog.notes)
  }

  @Test fun aFailureAfterInstallingIsResolvedAgainstTheExactGeneration() {
    for (compact in listOf(false, true)) {
      val directory = folder.newFolder()
      val file = File(directory, name)
      publish(file, first)
      publish(file, second, compact) { if (it == PublicationStep.INSTALLED) throw IOException("interrupt") }
      assertRecovered(directory, second)
      val third = second.copy(info = first.info.copy(title = "later edit"), revision = 3)
      publish(file, third)
      assertRecovered(directory, third)
    }
  }

  @Test fun damagedRetainedBodyOrInkDoesNotBecomeAReportedSuccess() {
    for (damageBody in listOf(false, true)) {
      val directory = folder.newFolder()
      val store = NotebookStore(directory)
      val points = dev.pampa.pampanotes.core.quaderno.model.InkPoints.Builder().apply { add(10f, 20f, 0) }.build()
      val stroke = dev.pampa.pampanotes.core.quaderno.model.PenStroke(points = points)
      val note = store.save(NotebookDocument(pages = listOf(first.pages.single().copy(strokes = listOf(stroke)))))
      val file = File(directory, note.info.id + ".pn")
      val entry = ZipFile(file).use { zip ->
        val blobs = zip.entries().asSequence().filter { it.name.startsWith("blobs/") }.toList()
        if (damageBody) blobs.last() else blobs.first()
      }
      val all = file.readBytes().toString(Charsets.ISO_8859_1)
      val start = all.indexOf(entry.name) + entry.name.length
      RandomAccessFile(file, "rw").use {
        val offset = start + entry.compressedSize / 2
        it.seek(offset)
        val byte = it.read()
        it.seek(offset)
        it.write(byte xor 7)
      }
      val damaged = file.readBytes()
      assertThrows(Exception::class.java) { store.save(note.copy(info = note.info.copy(title = "rename"))) }
      assertArrayEquals(damaged, file.readBytes())
    }
  }
}

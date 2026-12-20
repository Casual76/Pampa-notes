package dev.pampa.pampanotes.core.quaderno.storage

import java.io.File
import java.util.zip.ZipEntry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Lotto AW · A private file is rewritten to reclaim space only if what is arriving fits in the copy as well. */
class ReclaimedSpaceTest {
  @get:Rule val folder = TemporaryFolder()

  @Test fun aLessonWhichIsArrivingCountsInTheCopy() {
    val file = object : File(folder.root, "lesson.pn") {
      override fun getUsableSpace() = 10L * 1024 * 1024
    }
    fun save(name: String, size: Int, incoming: Long = 0L) = PrivateZip(file).publish(setOf("voice"), incoming = incoming) { zip ->
      zip.putNextEntry(ZipEntry(name)); zip.write(ByteArray(size).also { java.util.Random(5).nextBytes(it) }); zip.closeEntry()
    }
    PrivateZip(file).publish(emptySet()) { zip -> zip.putNextEntry(ZipEntry("voice")); zip.write(7); zip.closeEntry() }
    save("scraps", 65 * 1024 * 1024)
    val long = file.length()
    save("next", 10, incoming = 7L * 1024 * 1024)
    assertTrue(file.length() > long)
    save("next", 10, incoming = 5L * 1024 * 1024)
    assertTrue(file.length() < 1024)
  }

  /** What stays in the note is written again as well: here it is the voice of the lesson before. */
  @Test fun theLessonsAlreadyInTheNoteCountInTheCopy() {
    var room = Long.MAX_VALUE
    val file = object : File(folder.root, "lesson.pn") {
      override fun getUsableSpace() = room
    }
    val random = java.util.Random(5)
    fun save(name: String, size: Int) = PrivateZip(file).publish(if (file.exists()) setOf("voice") else emptySet()) { zip ->
      zip.putNextEntry(ZipEntry(name)); zip.write(ByteArray(size).also(random::nextBytes)); zip.closeEntry()
    }
    save("voice", 6 * 1024 * 1024)
    save("scraps", 65 * 1024 * 1024)
    val long = file.length()
    room = 9L * 1024 * 1024
    save("next", 10)
    assertTrue(file.length() > long)
    room = 11L * 1024 * 1024
    save("next", 10)
    assertTrue(file.length() < 7L * 1024 * 1024)
  }
}

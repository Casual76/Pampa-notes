package dev.pampa.pampanotes.core.backup

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.Random
import java.util.zip.ZipInputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Con il compressore vero del dispositivo: quello di Android 11, cambiato in corsa, scriveva backup che nessuno sa rileggere. */
@RunWith(AndroidJUnit4::class)
class BackupArchiveDeviceTest {
  @Test fun quello_che_si_scrive_si_rilegge_su_questo_dispositivo() {
    val room = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "backup-test").apply { deleteRecursively(); mkdirs() }
    try {
      val random = Random(7)
      // Come un database: pagine con un po' di tutto, testo che si ripete e spazio vuoto.
      val pages = File(room, "database").apply {
        writeBytes(ByteArray(300 * 4096).also { all ->
          for (page in 0 until 300) {
            repeat(60) { all[page * 4096 + it] = random.nextInt(256).toByte() }
            "Una riga di appunti come tante. ".repeat(1 + random.nextInt(60)).toByteArray().copyInto(all, page * 4096 + 900)
          }
        })
      }
      val audio = List(2) { i -> File(room, "voce-$i.m4a").apply { writeBytes(ByteArray(300_000).also(random::nextBytes)) } }
      val source = File(room, "dispensa.pdf").apply { writeText("%PDF ".repeat(20_000)) }
      val archive = File(room, "backup.zip")
      val written = archive.outputStream().use {
        BackupArchive.write(it, BackupManifest(createdAt = 1, app = "prova", databaseVersion = 15, databaseBytes = pages.length(), counts = BackupCounts(1, 1, 1, 1, 1, 1)), pages, audio, listOf(source))
      }
      archive.inputStream().use { BackupArchive.check(it, written) }
      val back = hashMapOf<String, ByteArray>()
      ZipInputStream(archive.inputStream().buffered()).use { zip -> while (true) { val entry = zip.nextEntry ?: break; back[entry.name] = zip.readBytes() } }
      assertArrayEquals(pages.readBytes(), back.getValue(BackupEntries.DATABASE))
      for (file in audio) assertArrayEquals(file.name, file.readBytes(), back.getValue(BackupEntries.AUDIO_DIR + file.name))
      assertArrayEquals(source.readBytes(), back.getValue(BackupEntries.SOURCES_DIR + source.name))
      assertTrue(BackupEntries.TRAILER in back)
      // E la strada di chi ripristina.
      val restored = archive.inputStream().use { BackupArchive.extract(it, File(room, "staging"), {}, maxDatabaseVersion = 15) }
      assertArrayEquals(pages.readBytes(), restored.database.readBytes())
    } finally { room.deleteRecursively() }
  }
}

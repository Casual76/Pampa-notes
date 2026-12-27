package dev.pampa.pampanotes.core.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** L'ultimo tratto di un backup, in una cartella che si comporta male in ogni modo che si e' potuto pensare. */
class BackupWriterTest {
  @get:Rule val temp = TemporaryFolder()

  private val name = "pampa-notes-backup-20261226-1700.zip"

  private inner class Folder : BackupFolder {
    val files = linkedMapOf<String, ByteArray>()
    var renames = true
    var creates: (String) -> Boolean = { true }
    /** Che cosa si legge di un file, alla volta numero tanto. */
    var reading: (String, Int, ByteArray) -> InputStream? = { _, _, bytes -> ByteArrayInputStream(bytes) }
    var reads = 0

    var removing: () -> Unit = {}
    override fun names() = files.keys.toList()
    override fun remove(name: String) { files.remove(name) }
    override fun create(mime: String, name: String): BackupFile? {
      if (!creates(name)) return null
      check(name !in files) { "$name c'era gia'" }
      files[name] = ByteArray(0)
      return Document(name)
    }

    inner class Document(var called: String) : BackupFile {
      override fun output(): OutputStream = object : ByteArrayOutputStream() { override fun close() { files[called] = toByteArray() } }
      override fun input() = reading(called, ++reads, files.getValue(called))
      override fun rename(name: String): Boolean {
        if (!renames) return false
        check(name !in files) { "$name c'era gia'" }
        files[name] = files.remove(called)!!; called = name
        return true
      }
      override fun delete() { removing(); files.remove(called) }
    }
  }

  private fun wrongWith(open: () -> InputStream?, written: BackupTrailer) = (BackupArchive.reread(open, written) as? BackupArchive.Reread.Wrong)?.cause

  private val folder = Folder()
  private val writer = BackupWriter(folder)
  private val database by lazy { File(temp.root, "db").apply { writeBytes(ByteArray(200_000) { (it * 31 % 251).toByte() }) } }
  private val voice by lazy { File(temp.root, "p-1.m4a").apply { writeText("voce ".repeat(9_000)) } }
  private val progress = mutableListOf<Float>()

  private fun archive(out: OutputStream, report: (Float) -> Unit) =
    BackupArchive.write(out, BackupManifest(createdAt = 1, app = "prova", databaseVersion = 15, counts = BackupCounts()), database, listOf(voice), onProgress = report)

  private suspend fun write() = writer.write(name, { progress += it }, ::archive)
  private suspend fun refused() = runCatching { write() }.exceptionOrNull().let { (it as? BackupFailure)?.reason ?: it }
  private fun readable(bytes: ByteArray) = BackupArchive.extract(ByteArrayInputStream(bytes), temp.newFolder()).database.readBytes().contentEquals(database.readBytes())

  @Test fun `un backup buono prende il suo nome, e la barra non torna mai indietro`() = runTest {
    val done = write()
    assertEquals(name, done.name)
    assertEquals(setOf(name), folder.files.keys)
    assertTrue(readable(folder.files.getValue(name)))
    assertEquals(progress.sorted(), progress)
    assertEquals(1f, progress.last())
    assertEquals(1, folder.reads)
  }

  @Test fun `quello di prima resta, com'era, anche nello stesso minuto`() = runTest {
    folder.files[name] = "buono".toByteArray()
    assertEquals(name.replace(".zip", "-2.zip"), write().name)
    assertEquals(name.replace(".zip", "-3.zip"), write().name)
    folder.renames = false
    assertEquals(name.replace(".zip", "-4.zip"), write().name)
    // E se il nuovo non riesce, in qualunque modo.
    folder.reading = { _, _, bytes -> ByteArrayInputStream(bytes.copyOf(bytes.size / 2)) }
    assertEquals(BackupFailure.Reason.UNREADABLE, refused())
    folder.creates = { it.endsWith(BackupWriter.PARTIAL) }
    folder.reading = { _, _, bytes -> ByteArrayInputStream(bytes) }
    assertEquals(BackupFailure.Reason.CREATE, refused())
    assertArrayEquals("buono".toByteArray(), folder.files.getValue(name))
    assertEquals(4, folder.files.keys.count { it.endsWith(".zip") })
  }

  @Test fun `quello che non si rilegge si dice, e resta col nome provvisorio`() = runTest {
    folder.reading = { _, _, bytes -> ByteArrayInputStream(bytes.copyOf().also { it[bytes.size - 3_000] = 'X'.code.toByte() }) }
    assertEquals(BackupFailure.Reason.UNREADABLE, refused())
    assertEquals(setOf(name + BackupWriter.PARTIAL), folder.files.keys)
    assertEquals(progress.sorted(), progress)
    assertEquals(3, folder.reads)
    assertEquals("quanto si aspetta una cartella lenta", 10_000L, testScheduler.currentTime)
    // Il prossimo tentativo non lo trova fra i piedi.
    folder.reading = { _, _, bytes -> ByteArrayInputStream(bytes) }
    write()
    assertEquals(setOf(name), folder.files.keys)
  }

  @Test fun `una cartella lenta ha tempo di finire`() = runTest {
    folder.reading = { _, time, bytes -> ByteArrayInputStream(if (time < 3) bytes.copyOf(bytes.size / time.coerceAtLeast(1) / 2) else bytes) }
    write()
    assertEquals(setOf(name), folder.files.keys)
    assertEquals(progress.sorted(), progress)
  }

  @Test fun `chi non lascia rileggere, o cade a meta', non fa perdere un backup`() = runTest {
    val broken: List<(ByteArray) -> InputStream?> = listOf(
      { null },
      { throw FileNotFoundException() },
      { throw UnsupportedOperationException("solo scrittura") },
      { throw IllegalArgumentException("documento non pronto") },
      { throw SecurityException() },
      { bytes -> until(bytes, 20_000) { throw IOException("rete") } },
      { bytes -> until(bytes, 20_000) { throw IllegalStateException("chi offre la cartella") } },
      { bytes -> until(bytes, 20_000) { throw SecurityException("permesso tolto") } },
      { bytes -> object : ByteArrayInputStream(bytes) { override fun close() = throw IllegalStateException("chiudendo") } },
    )
    for ((i, way) in broken.withIndex()) {
      for (renames in listOf(true, false)) {
        folder.files.clear(); progress.clear()
        folder.renames = renames
        // Senza rinomina il primo si deve leggere per forza: quello che non si lascia rileggere e' la copia.
        folder.reading = { called, _, bytes -> if (renames || called.endsWith(".zip")) way(bytes) else ByteArrayInputStream(bytes) }
        assertEquals("$i", name, write().name)
        assertEquals("$i", setOf(name), folder.files.keys)
        assertTrue("$i", readable(folder.files.getValue(name)))
        assertEquals("$i", 1f, progress.last())
      }
    }
  }

  private fun until(bytes: ByteArray, end: Int, trouble: () -> Nothing) = object : InputStream() {
    var at = 0
    override fun read(): Int = if (at < end) bytes[at++].toInt() and 255 else trouble()
  }

  @Test fun `una cartella che non risponde non e' vuota, e il backup si fa lo stesso`() = runTest {
    folder.files[name] = "buono".toByteArray()
    val silent = object : BackupFolder by folder { override fun names(): List<String>? = null }
    val done = BackupWriter(silent, now = { 1_234L }).write(name, {}, ::archive)
    assertEquals(name.replace(".zip", "-01234.zip"), done.name)
    assertEquals(setOf(name, done.name), folder.files.keys)
    assertArrayEquals("buono".toByteArray(), folder.files.getValue(name))
  }

  @Test fun `gli avanzi se ne vanno solo quando c'e' di meglio`() = runTest {
    val before = mapOf("$name.partial" to "forse buono", "$name.partial.bin" to "x", "$name.partial (1)" to "y", "altro.partial" to "z").mapValues { it.value.toByteArray() }
    folder.files += before
    // Finche' questo non riesce restano: uno poteva essere l'unico buono.
    val failed = runCatching { writer.write(name, {}) { _, _ -> throw IOException("disco pieno") } }.exceptionOrNull()
    assertEquals(BackupFailure.Reason.INTERRUPTED, (failed as BackupFailure).reason)
    assertEquals(before.keys, folder.files.keys)
    // E uno che non si lascia togliere non ferma niente.
    var refuse = true
    val stubborn = object : BackupFolder by folder { override fun remove(name: String) = if (refuse) throw IllegalStateException() else folder.remove(name) }
    assertEquals(name, BackupWriter(stubborn).write(name, {}, ::archive).name)
    assertTrue(folder.files.keys.containsAll(before.keys))
    folder.files.remove(name); refuse = false
    BackupWriter(stubborn).write(name, {}, ::archive)
    assertEquals(setOf(name, "altro.partial"), folder.files.keys)
  }

  @Test fun `visto rotto una volta, non diventa buono perche' non si riesce a riguardarlo`() = runTest {
    for (way in listOf<(ByteArray) -> InputStream?>({ null }, { throw SecurityException() }, { bytes -> until(bytes, 9_000) { throw IOException("rete") } })) {
      folder.files.clear(); folder.reads = 0
      folder.reading = { _, time, bytes -> if (time == 1) ByteArrayInputStream(bytes.copyOf(bytes.size / 2)) else way(bytes) }
      assertEquals(BackupFailure.Reason.UNREADABLE, refused())
      assertEquals(setOf(name + BackupWriter.PARTIAL), folder.files.keys)
    }
  }

  @Test fun `annullato durante la copia non lascia niente, e a copia finita lascia un backup intero`() = runTest {
    folder.files[name] = "buono".toByteArray()
    folder.renames = false
    val second = name.replace(".zip", "-2.zip")
    var job = launch { }
    // Copiando, rileggendo la copia, aspettando di rileggerla.
    for (turn in listOf(2, 3)) {
      folder.reads = 0
      folder.reading = { _, time, bytes -> if (time == turn) job.cancel(); ByteArrayInputStream(if (time == 3) bytes.copyOf(bytes.size / 2) else bytes) }
      job = launch { write() }; job.join()
      assertTrue(job.isCancelled)
      assertEquals("$turn", setOf(name), folder.files.keys)
    }
    folder.reading = { _, _, bytes -> ByteArrayInputStream(bytes) }
    folder.removing = { job.cancel() }
    job = launch { write() }; job.join()
    assertEquals(setOf(name, second), folder.files.keys)
    assertTrue(readable(folder.files.getValue(second)))
    assertArrayEquals("buono".toByteArray(), folder.files.getValue(name))
  }

  @Test fun `chi non sa rinominare ha la copia, e solo quella`() = runTest {
    folder.renames = false
    assertEquals(name, write().name)
    assertEquals(setOf(name), folder.files.keys)
    assertTrue(readable(folder.files.getValue(name)))
    // La copia non torna: il nome buono non resta su un file rotto, quello riletto si'.
    folder.files.clear()
    folder.reading = { called, _, bytes -> ByteArrayInputStream(if (called.endsWith(".zip")) bytes.copyOf(bytes.size / 2) else bytes) }
    assertEquals(BackupFailure.Reason.UNREADABLE, refused())
    assertEquals(setOf(name + BackupWriter.PARTIAL), folder.files.keys)
    assertTrue(readable(folder.files.values.single()))
  }

  @Test fun `una scrittura fallita non lascia niente`() = runTest {
    val failed = runCatching { writer.write(name, {}) { out, _ -> out.write(1); throw IOException("disco pieno") } }.exceptionOrNull()
    assertEquals(BackupFailure.Reason.INTERRUPTED, (failed as BackupFailure).reason)
    folder.renames = false
    folder.creates = { it.endsWith(BackupWriter.PARTIAL) }
    assertEquals(BackupFailure.Reason.CREATE, refused())
    assertEquals(emptySet<String>(), folder.files.keys)
  }

  @Test fun `fermato in un punto qualunque, non lascia un backup e non tocca quello di prima`() = runTest {
    folder.files[name] = "buono".toByteArray()
    // Mentre scrive, mentre rilegge, mentre aspetta di riprovare, e quando la cartella non risponde a chi rilegge.
    for (stop in listOf(0.3f, 0.9f)) {
      val job = launch { writer.write(name, { if (it > stop) this@launch.cancel() }, ::archive) }
      job.join()
      assertTrue(job.isCancelled)
      assertEquals("$stop", setOf(name), folder.files.keys)
    }
    var job = launch { }
    folder.reading = { _, _, bytes -> job.cancel(); ByteArrayInputStream(bytes.copyOf(100)) }
    job = launch { write() }; job.join()
    assertTrue(job.isCancelled)
    assertEquals(setOf(name), folder.files.keys)
    folder.reading = { _, _, _ -> job.cancel(); null }
    job = launch { write() }; job.join()
    assertTrue(job.isCancelled)
    assertEquals(setOf(name), folder.files.keys)
    assertArrayEquals("buono".toByteArray(), folder.files.getValue(name))
  }

  @Test fun `un errore del compressore si vede dovunque cada`() {
    val out = ByteArrayOutputStream()
    val written = archive(out) {}
    val good = out.toByteArray()
    val body = String(good, Charsets.ISO_8859_1)
    val start = body.indexOf(BackupEntries.DATABASE) + BackupEntries.DATABASE.length
    val end = body.indexOf(BackupEntries.AUDIO_DIR) - 40
    assertTrue("il database compresso ha dei dati suoi", end - start > 500)
    for (at in start until end step ((end - start) / 40)) {
      val wrong = wrongWith({ ByteArrayInputStream(good.copyOf().also { it[at] = (it[at].toInt() xor 0x55).toByte() }) }, written)
      assertTrue("byte $at", wrong != null)
    }
    // Il nome di una voce che non e' piu' una parola.
    val named = body.indexOf(BackupEntries.AUDIO_DIR)
    assertTrue(wrongWith({ ByteArrayInputStream(good.copyOf().also { it[named + 2] = 0xFF.toByte() }) }, written) != null)
    // O che e' un'altra: il CRC non la guarda, e il ripristino la salterebbe.
    assertTrue(wrongWith({ ByteArrayInputStream(good.copyOf().also { it[named + 2] = 'z'.code.toByte() }) }, written) != null)
    assertTrue(runCatching { wrongWith({ throw CancellationException() }, written) }.exceptionOrNull() is CancellationException)
  }
}

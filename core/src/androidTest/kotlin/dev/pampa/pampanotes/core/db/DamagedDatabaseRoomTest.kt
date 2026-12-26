package dev.pampa.pampanotes.core.db

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Con lo SQLite vero del dispositivo: Room apre un file rovinato, e quel file c'e' ancora. */
@RunWith(AndroidJUnit4::class)
class DamagedDatabaseRoomTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val name = "damaged-test.db"
  private val root = File(context.cacheDir, "damaged-test")

  @Before @After fun clean() {
    context.deleteDatabase(name)
    root.deleteRecursively()
  }

  @Test fun un_file_che_non_e_un_database_resta() = opened(whileOpen = false) { _, _ -> ByteArray(64 * 1024) { (it * 31).toByte() } }

  /** Solo la pagina delle cartelle: si apre senza problemi, e si scopre leggendo. */
  @Test fun un_database_rovinato_nel_mezzo_resta() = opened(whileOpen = true) { whole, page -> whole.also { bytes -> for (at in page) bytes[at] = 0x5A } }

  private fun opened(whileOpen: Boolean, ruin: (ByteArray, IntRange) -> ByteArray) = runBlocking {
    val damaged = DamagedDatabase(root)
    val first = PampaDatabase.build(context, name, damaged)
    first.folders().upsert(FolderEntity("f", "Storia", createdAt = 1, updatedAt = 1))
    first.close()
    assertFalse(damaged.isKept)
    val file = context.getDatabasePath(name)
    for (suffix in listOf("-wal", "-shm")) File(file.path + suffix).delete()
    val page = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
      raw.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
      val size = raw.pageSize.toInt()
      val root = raw.rawQuery("SELECT rootpage FROM sqlite_master WHERE name = 'folders'", null).use { it.moveToFirst(); it.getInt(0) }
      (root - 1) * size until root * size
    }
    for (suffix in listOf("-wal", "-shm")) File(file.path + suffix).delete()
    val bytes = ruin(file.readBytes(), page)
    file.writeBytes(bytes)
    var again = PampaDatabase.build(context, name, damaged)
    // Rovinato nel mezzo si scopre solo leggendo: la chiamata fallisce, il file non si tocca, e l'app riparte.
    fun preset(id: String) = ExportPresetEntity(id, "Prova", "{}", lastUsedAt = 1)
    if (whileOpen) again.exportPresets().upsert(preset("prima"))
    val reading = runCatching { again.folders().all() }
    assertEquals(whileOpen, reading.isFailure)
    // Una tabella sana, nello stesso file: scriverci adesso sarebbe scrivere in quello che va da parte.
    if (whileOpen) assertTrue(runCatching { again.exportPresets().upsert(preset("dopo")) }.isFailure)
    val folders = reading.getOrElse {
      assertTrue("$it", damaged.mustRestart.value)
      assertTrue(file.exists())
      runCatching { again.close() }
      again = PampaDatabase.build(context, name, DamagedDatabase(root))
      again.folders().all()
    }
    // Quello nuovo si usa.
    again.folders().upsert(FolderEntity("g", "Fisica", createdAt = 1, updatedAt = 1))
    assertEquals(1, again.folders().count())
    runCatching { again.close() }
    assertEquals(emptyList<FolderEntity>(), folders)
    assertTrue(damaged.isKept && damaged.untold.value)
    val kept = File(root, "damaged-database").walkTopDown().single { it.name == name }
    // Chiudendosi, SQLite porta nel file le scritture buone di prima: la pagina rovinata resta com'era.
    if (whileOpen) assertTrue(kept.readBytes().let { all -> page.all { all[it] == 0x5A.toByte() } }) else assertArrayEquals(bytes, kept.readBytes())
  }
}

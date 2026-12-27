package dev.pampa.pampanotes.core.db

import dev.pampa.pampanotes.core.archive.ArchiveRepository
import dev.pampa.pampanotes.core.archive.ComputerOnlyScope
import dev.pampa.pampanotes.core.files.AppFiles
import dev.pampa.pampanotes.core.files.FilesInUse
import dev.pampa.pampanotes.core.repo.NoteRepository
import dev.pampa.pampanotes.core.repo.StorageRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Un database rovinato si mette da parte, e nessuna pulizia crede piu' al suo silenzio. */
class DamagedDatabaseTest {
  @get:Rule val folder = TemporaryFolder()
  private val root by lazy { folder.newFolder("files") }
  private val shelf get() = File(root, "damaged-database")

  @Test fun il_database_va_da_parte_con_i_suoi_giornali_e_si_dice_una_volta() {
    val database = File(folder.newFolder("databases"), "pampa_notes.db")
    fun write(text: String) { for (suffix in listOf("", "-wal", "-shm")) File(database.path + suffix).writeText(text + suffix) }
    write("primo")
    val damaged = DamagedDatabase(root)
    assertFalse(damaged.isKept || damaged.untold.value)
    damaged.putAside(database, now = 5)
    assertEquals(emptyList<File>(), database.parentFile!!.listFiles()!!.toList())
    assertEquals(mapOf("pampa_notes.db" to "primo", "pampa_notes.db-wal" to "primo-wal", "pampa_notes.db-shm" to "primo-shm"),
      File(shelf, "5").listFiles()!!.associate { it.name to it.readText() })
    assertTrue(damaged.isKept && damaged.untold.value)
    assertTrue("chi chiude l'app senza leggere lo ritrova", DamagedDatabase(root).untold.value)
    damaged.told()
    assertFalse(damaged.untold.value || DamagedDatabase(root).untold.value)
    assertTrue("ma i file restano protetti", DamagedDatabase(root).isKept)
    // Un altro, nello stesso istante: nessuno prende il posto dell'altro.
    write("secondo")
    damaged.putAside(database, now = 5)
    assertEquals(setOf("primo", "secondo"), listOf("5", "5-1").mapTo(hashSetOf()) { File(shelf, "$it/pampa_notes.db").readText() })
    assertTrue(damaged.untold.value)
  }

  /** Scoperto mentre altri lo leggono: non si tocca, si segna. Alla riapertura va da parte prima che qualcuno lo apra. */
  @Test fun un_database_aperto_si_mette_da_parte_alla_prossima_apertura() {
    val database = File(folder.newFolder("databases"), "pampa_notes.db").apply { writeText("rotto") }
    val damaged = DamagedDatabase(root)
    damaged.foundWhileOpen()
    damaged.foundWhileOpen()
    assertTrue(damaged.mustRestart.value && damaged.isKept)
    assertEquals("rotto", database.readText())
    val next = DamagedDatabase(root) { _, _ -> false }
    assertTrue("il segno resta anche se l'app muore", next.isKept && next.untold.value && !next.mustRestart.value)
    next.forget()
    assertTrue("non si dimentica quello che non e' ancora da parte", next.isKept && next.isPending)
    next.beforeOpening(database)
    assertFalse(database.exists())
    assertEquals(5L, next.bytes)
    database.writeText("nuovo e sano")
    next.beforeOpening(database)
    DamagedDatabase(root).beforeOpening(database)
    assertEquals("nuovo e sano", database.readText())
    val copy = File(folder.root, "copia.zip").also(next::copyTo)
    java.util.zip.ZipFile(copy).use { zip -> assertEquals(listOf("rotto"), zip.entries().asSequence().map { zip.getInputStream(it).readBytes().decodeToString() }.toList()) }
    next.forget()
    assertFalse(next.isKept || shelf.exists())
  }

  /** La segnalazione arriva da una connessione al file di prima, o parla di altro: quello che c'e' adesso e' sano. */
  @Test fun un_falso_allarme_non_mette_da_parte_un_database_sano() {
    val database = File(folder.newFolder("databases"), "pampa_notes.db").apply { writeText("sano") }
    DamagedDatabase(root).foundWhileOpen()
    val next = DamagedDatabase(root) { file, _ -> file == database }
    next.beforeOpening(database)
    assertEquals("sano", database.readText())
    assertFalse(next.isKept || next.untold.value || DamagedDatabase(root).isKept)
  }

  /** Il guasto era nel giornale, e l'app e' morta prima di riversarlo: SQLite salta le ultime scritture e dice che va tutto bene. */
  @Test fun di_un_database_sano_col_giornale_accanto_resta_una_copia() {
    val database = File(folder.newFolder("databases"), "pampa_notes.db").apply { writeText("sano") }
    val log = File(database.path + "-wal").apply { writeBytes(ByteArray(4_096) { 7 }) }
    repeat(2) {
      DamagedDatabase(root).foundWhileOpen()
      val next = DamagedDatabase(root) { _, _ -> true }
      next.beforeOpening(database)
      assertEquals("sano", database.readText())
      assertEquals(4_096L, log.length())
      assertTrue("le pulizie stanno ferme", next.isKept)
      assertFalse("ma gli appunti ci sono, e non si allarma nessuno", next.untold.value || next.isPending)
    }
    val copy = shelf.listFiles()!!.single { it.isDirectory }
    assertTrue(copy.name.endsWith("-visto"))
    assertEquals(setOf("pampa_notes.db", "pampa_notes.db-wal"), copy.list()!!.toSet())
    // Non e' un incidente: se poi si rovina davvero, per la seconda volta, l'app riparte ancora.
    File(shelf, "${System.currentTimeMillis()}").mkdirs()
    val later = DamagedDatabase(root)
    later.foundWhileOpen()
    assertTrue(later.mustRestart.value)
  }

  /** L'app chiusa mentre copiava: la copia a meta' si rifa', intera. */
  @Test fun una_copia_a_meta_si_rifa() {
    val database = File(folder.newFolder("databases"), "pampa_notes.db").apply { writeText("sano") }
    File(database.path + "-wal").writeBytes(ByteArray(4_096) { 7 })
    File(shelf, "5-visto.copying").mkdirs(); File(shelf, "5-visto.copying/pampa_notes.db").writeText("sa"); File(shelf, "ruined").createNewFile()
    DamagedDatabase(root) { _, _ -> true }.beforeOpening(database)
    assertEquals(setOf("sano".length.toLong(), 4_096L), shelf.listFiles()!!.single { it.isDirectory }.listFiles()!!.mapTo(hashSetOf()) { it.length() })
  }

  /** Un elenco enorme, e Android che chiude l'app mentre lo guarda. */
  @Test fun un_controllo_che_non_finisce_mai_non_si_ripete_a_ogni_avvio() {
    val database = File(folder.newFolder("databases"), "pampa_notes.db").apply { writeText("enorme") }
    DamagedDatabase(root).foundWhileOpen()
    repeat(2) { assertThrows(IllegalStateException::class.java) { DamagedDatabase(root) { _, _ -> error("chiusa") }.beforeOpening(database) } }
    DamagedDatabase(root) { _, _ -> error("chiusa") }.beforeOpening(database)
    assertFalse(database.exists())
    assertTrue(DamagedDatabase(root).untold.value)
  }

  @Test fun un_ripristino_chiuso_mentre_scambia_gli_elenchi_ritrova_quello_di_prima() {
    val databases = folder.newFolder("databases")
    val database = File(databases, "pampa_notes.db")
    File(databases, "pampa_notes.db.before-restore").writeText("gli appunti")
    File(databases, "pampa_notes.db-wal.before-restore").writeText("ultime scritture")
    val damaged = DamagedDatabase(root)
    damaged.beforeOpening(database)
    assertEquals(mapOf("pampa_notes.db" to "gli appunti", "pampa_notes.db-wal" to "ultime scritture"), databases.listFiles()!!.associate { it.name to it.readText() })
    assertFalse(damaged.isKept || damaged.untold.value)
    // Il ripristino era riuscito, e la copia di prima era rimasta: non torna mai al posto degli appunti scritti dopo.
    File(databases, "pampa_notes.db.before-restore").writeText("di mesi fa")
    damaged.beforeOpening(database)
    assertFalse(File(databases, "pampa_notes.db.before-restore").exists())
    assertEquals("gli appunti", database.readText())
  }

  /** Un indice rovinato: il controllo veloce dice che va bene, e la segnalazione torna. */
  @Test fun un_database_segnalato_ancora_si_guarda_meglio_e_poi_non_si_crede_piu() {
    val database = File(folder.newFolder("databases"), "pampa_notes.db").apply { writeText("indice rotto") }
    val asked = mutableListOf<Boolean>()
    fun opening(sound: Boolean) {
      DamagedDatabase(root).foundWhileOpen()
      DamagedDatabase(root) { _, thorough -> asked += thorough; sound }.beforeOpening(database)
    }
    opening(sound = true)
    opening(sound = true)
    assertEquals(listOf(false, true), asked)
    assertTrue(database.exists())
    opening(sound = true)
    assertEquals("alla terza non si chiede piu'", 2, asked.size)
    assertFalse(database.exists())
    // Il prossimo ricomincia da capo.
    database.writeText("nuovo")
    opening(sound = true)
    assertEquals(listOf(false, true, false), asked)
    assertTrue(database.exists())
  }

  /** SQLite ne farebbe uno nuovo, e butterebbe le ultime scritture. */
  @Test fun un_database_vuoto_con_il_giornale_pieno_non_e_un_app_nuova() {
    val databases = folder.newFolder("databases")
    val database = File(databases, "pampa_notes.db").apply { createNewFile() }
    File(databases, "pampa_notes.db-wal").writeBytes(ByteArray(4_096) { 7 })
    val damaged = DamagedDatabase(root)
    damaged.beforeOpening(database)
    assertTrue(databases.listFiles()!!.isEmpty())
    assertEquals(4_096L, damaged.bytes)
    assertTrue(damaged.isKept && damaged.untold.value)
  }

  @Test fun un_database_sparito_lascia_al_sicuro_le_registrazioni() {
    val database = File(folder.newFolder("databases"), "pampa_notes.db")
    val damaged = DamagedDatabase(root)
    damaged.beforeOpening(database)
    assertFalse("un'app appena installata", damaged.isKept || damaged.untold.value)
    File(root, "audio").mkdirs(); File(root, "audio/a.m4a").writeText("lezione")
    damaged.beforeOpening(database)
    assertTrue(damaged.isKept && damaged.untold.value && damaged.bytes > 0)
    // Il database nuovo ha gia' le sue pagine: alla volta dopo non se ne parla piu'.
    database.writeText("nuovo")
    damaged.told()
    DamagedDatabase(root).beforeOpening(database)
    assertEquals(1, shelf.listFiles()!!.count { it.isDirectory })
    assertFalse(DamagedDatabase(root).untold.value)
  }

  /** Il file principale va per ultimo: un giornale senza il suo database SQLite lo azzera. */
  @Test fun uno_spostamento_che_non_riesce_lascia_tutto_dov_era() {
    val databases = folder.newFolder("databases")
    val database = File(databases, "pampa_notes.db").apply { writeText("rotto") }
    File(databases, "pampa_notes.db-wal").writeText("ultime scritture")
    val damaged = DamagedDatabase(root)
    // Dove deve andare non c'e' posto.
    shelf.writeText("un file al posto della cartella")
    assertThrows(java.io.IOException::class.java) { damaged.putAside(database) }
    assertEquals("ultime scritture", File(databases, "pampa_notes.db-wal").readText())
    assertEquals("rotto", database.readText())
  }

  @Test fun senza_niente_da_mettere_da_parte_non_nasce_niente() {
    DamagedDatabase(root).putAside(File(root, "gia' spostato.db"))
    assertFalse(shelf.exists())
  }

  private fun storage(files: AppFiles, audio: List<String>, damaged: DamagedDatabase) = StorageRepository(
    mockk<AudioPartDao> { coEvery { fileNames() } returns audio },
    mockk<SourceDao> { coEvery { storedFileNames() } returns emptyList() },
    mockk<JobDao> { coEvery { all() } returns emptyList() },
    files, mockk<ComputerOnlyScope>(), mockk<ArchiveRepository>(), FilesInUse(), mockk(), damaged,
  )

  @Test fun una_pulizia_non_toglie_le_registrazioni_perche_le_righe_non_ci_sono_piu() = runBlocking {
    val context = mockk<android.content.Context> {
      every { filesDir } returns root
      every { cacheDir } returns folder.newFolder("cache")
    }
    val files = AppFiles(context)
    fun lesson(name: String) = files.audioFile(name).apply { writeText("un'ora di lezione"); setLastModified(System.currentTimeMillis() - 30L * 86_400_000L) }
    val first = lesson("a.m4a")
    val second = lesson("b.m4a")
    // Il database e' vuoto e nessuno ha detto niente: un elenco vuoto non e' una prova.
    assertEquals(0, storage(files, emptyList(), DamagedDatabase(root)).sweepOrphans())
    assertTrue(first.exists() && second.exists())
    // Rovinato, e la persona ha gia' scritto una nota nuova con la sua registrazione.
    val damaged = DamagedDatabase(root)
    damaged.putAside(folder.newFile("pampa_notes.db"))
    assertEquals(0, storage(files, listOf("b.m4a"), damaged).sweepOrphans())
    assertTrue(first.exists() && second.exists())
    assertEquals(SizeTotal(0, 0), storage(files, listOf("b.m4a"), damaged).evictComputerOnly())
  }

  /** Con un elenco sano, l'ultima nota eliminata porta via la sua registrazione, come sempre. Quelle che nessuno citava no. */
  @Test fun l_ultima_nota_eliminata_porta_via_i_suoi_file() = runBlocking {
    val context = mockk<android.content.Context> {
      every { filesDir } returns root
      every { cacheDir } returns folder.newFolder("cache")
    }
    val files = AppFiles(context)
    // La sua e' di un minuto fa: dopo l'ultima nota non ci sara' un'altra pulizia che la prenda da vecchia.
    files.audioFile("sua.m4a").writeText("sua")
    files.audioFile("di chissa' chi.m4a").apply { writeText(name); setLastModified(System.currentTimeMillis() - 30L * 86_400_000L) }
    var cited = listOf("sua.m4a")
    val storage = StorageRepository(
      mockk<AudioPartDao> { coEvery { fileNames() } answers { cited } },
      mockk<SourceDao> { coEvery { storedFileNames() } returns emptyList() },
      mockk<JobDao> { coEvery { all() } returns emptyList() },
      files, mockk<ComputerOnlyScope>(), mockk<ArchiveRepository>(), FilesInUse(), mockk(), DamagedDatabase(root),
    )
    NoteRepository(mockk<NoteDao> { coEvery { delete("n") } answers { cited = emptyList() } }, mockk(), storage).delete("n")
    assertEquals(listOf("di chissa' chi.m4a"), files.audio.list()!!.toList())
  }

  /** L'app chiusa fra le due cartelle: il database e' gia' quello del backup. */
  @Test fun un_ripristino_chiuso_a_meta_si_finisce_alla_riapertura() {
    val context = mockk<android.content.Context> {
      every { filesDir } returns root
      every { cacheDir } returns folder.newFolder("cache")
    }
    File(root, "audio.before-restore").mkdirs()
    File(root, "audio.before-restore/vecchia.m4a").writeText("prima")
    File(root, "audio.before-restore/tutte e due.m4a").writeText("prima")
    File(root, "restore/files/audio").mkdirs()
    File(root, "restore/files/audio/tutte e due.m4a").writeText("dal backup")
    val files = AppFiles(context)
    assertEquals(mapOf("vecchia.m4a" to "prima", "tutte e due.m4a" to "dal backup"), files.audio.listFiles()!!.associate { it.name to it.readText() })
    assertFalse(File(root, "audio.before-restore").exists())
  }

  @Test fun un_ripristino_chiuso_mentre_copiava_una_cartella_non_perde_niente() {
    val context = mockk<android.content.Context> {
      every { filesDir } returns root
      every { cacheDir } returns folder.newFolder("cache")
    }
    for ((path, text) in listOf("audio/arrivata.m4a" to "dal backup", "audio/a meta'.m4a" to "dal", "restore/files/audio/a meta'.m4a" to "dal backup",
      "restore/files/audio/ancora la'.m4a" to "dal backup", "audio.before-restore/solo sua.m4a" to "prima")) File(root, path).apply { parentFile!!.mkdirs() }.writeText(text)
    repeat(2) {
      assertEquals(mapOf("arrivata.m4a" to "dal backup", "a meta'.m4a" to "dal backup", "ancora la'.m4a" to "dal backup", "solo sua.m4a" to "prima"),
        AppFiles(context).audio.listFiles()!!.associate { it.name to it.readText() })
    }
    assertFalse(File(root, "audio.before-restore").exists())
  }

  @Test fun uno_spostamento_a_meta_si_finisce_prima_di_riaprire() {
    val databases = folder.newFolder("databases")
    val database = File(databases, "pampa_notes.db").apply { writeText("rotto") }
    // Il giornale era gia' stato spostato quando l'app e' morta.
    File(shelf, "5.moving").mkdirs(); File(shelf, "5.moving/pampa_notes.db-wal").writeText("ultime scritture"); File(shelf, "ruined").createNewFile()
    // Senza il giornale, che e' gia' di la', SQLite non ha niente da dire: ma sono cose vecchie.
    DamagedDatabase(root) { _, _ -> true }.beforeOpening(database)
    assertFalse(database.exists() || File(shelf, "ruined").exists())
    assertEquals("insieme, o chi apre la copia legge cose vecchie", mapOf("pampa_notes.db" to "rotto", "pampa_notes.db-wal" to "ultime scritture"),
      File(shelf, "5").listFiles()!!.associate { it.name to it.readText() })
    assertEquals(listOf("5"), shelf.listFiles()!!.filter { it.isDirectory }.map { it.name })
    // C'erano gia' tutti, e mancava solo il nome: quello nuovo non li segue.
    File(shelf, "5").renameTo(File(shelf, "5.moving"))
    database.writeText("nuovo")
    repeat(2) { DamagedDatabase(root) { _, _ -> true }.beforeOpening(database) }
    assertEquals("nuovo", database.readText())
    assertEquals("rotto", File(shelf, "5/pampa_notes.db").readText())
    assertEquals(listOf("5"), shelf.listFiles()!!.filter { it.isDirectory }.map { it.name })
  }

  @Test fun se_si_rovina_anche_quello_nuovo_non_si_riparte_senza_fine() {
    val database = File(folder.newFolder("databases"), "pampa_notes.db")
    repeat(2) {
      val damaged = DamagedDatabase(root)
      database.writeText("rotto $it")
      damaged.foundWhileOpen()
      assertTrue(damaged.mustRestart.value)
      DamagedDatabase(root) { _, _ -> false }.beforeOpening(database)
    }
    val again = DamagedDatabase(root)
    again.foundWhileOpen()
    assertFalse(again.mustRestart.value)
    assertTrue(again.isKept && again.untold.value)
  }

  @Test fun senza_un_database_rovinato_la_pulizia_e_quella_di_sempre() = runBlocking {
    val context = mockk<android.content.Context> {
      every { filesDir } returns root
      every { cacheDir } returns folder.newFolder("cache")
    }
    val files = AppFiles(context)
    for (name in listOf("a.m4a", "b.m4a")) files.audioFile(name).apply { writeText(name); setLastModified(System.currentTimeMillis() - 30L * 86_400_000L) }
    assertEquals(1, storage(files, listOf("b.m4a"), DamagedDatabase(root)).sweepOrphans())
    assertFalse(files.audioFile("a.m4a").exists())
    assertTrue("niente da parte senza motivo", files.audioFile("b.m4a").exists() && !shelf.exists())
  }
}

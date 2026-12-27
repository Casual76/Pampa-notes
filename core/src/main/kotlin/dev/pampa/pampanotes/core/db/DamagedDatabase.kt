package dev.pampa.pampanotes.core.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.pampa.pampanotes.core.files.AppFiles
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Il database che SQLite dice rovinato.
 *
 * Android di serie lo **cancella**, e Room lo rifa' vuoto senza dire niente: l'app riparte come nuova,
 * e alla prima nota eliminata `sweepOrphans` guarda le righe, non ne trova, e porta via ogni
 * registrazione. Qui invece il file si mette da parte (`filesDir/damaged-database/<quando>/`), la
 * persona lo viene a sapere, e finche' ce n'e' uno nessuna pulizia toglie un file perche' «non e' nel
 * database», e un ripristino lascia al loro posto le registrazioni che il backup non ha: se le note
 * tornano dalla sincronizzazione, le ritrovano.
 *
 * Non si toglie mai da solo: costa quanto pesa il testo, e vale tutti gli appunti.
 */
@Singleton
class DamagedDatabase internal constructor(private val filesDir: File, private val isSound: (database: File, thorough: Boolean) -> Boolean) {
  constructor(filesDir: File) : this(filesDir, ::soundDatabase)
  @Inject constructor(@ApplicationContext context: Context) : this(context.filesDir)

  private val shelf = File(filesDir, "damaged-database")
  private val told = File(shelf, "told")
  /** Scoperto rovinato mentre era aperto: si mette da parte alla prossima apertura, prima che qualcuno lo tocchi. */
  private val ruined = File(shelf, "ruined")
  /** Quante volte lo si e' gia' riguardato: un file vuoto per volta, che si crea anche quando il disco e' pieno. */
  private fun looks() = shelf.listFiles().orEmpty().filter { it.isFile && it.name.startsWith(LOOKED) }
  /** Uno spostamento lasciato a meta': lo dice il nome della cartella, finche' non ci sono dentro tutti. */
  private fun unfinished() = shelf.listFiles()?.firstOrNull { it.isDirectory && it.name.endsWith(MOVING) }

  /** Ce n'e' almeno uno da parte: le righe di adesso non dicono piu' quali file servono. */
  val isKept: Boolean get() = ruined.exists() || shelf.listFiles()?.any { it.isDirectory } == true

  /** Segnalato, e non ancora guardato: quello che adesso sta al suo posto non si tocca, nemmeno per metterne un altro. */
  internal val isPending: Boolean get() = ruined.exists()

  val bytes: Long get() = shelf.walkTopDown().filter { it.isFile && it.parentFile != shelf }.sumOf { it.length() }

  private val _untold = MutableStateFlow(isKept && !told.exists())
  /** La persona non lo sa ancora. */
  val untold: StateFlow<Boolean> = _untold.asStateFlow()

  private val _mustRestart = MutableStateFlow(false)
  /** Il database aperto e' perso: Room non lo riapre piu' da se', e l'app deve ripartire. */
  val mustRestart: StateFlow<Boolean> = _mustRestart.asStateFlow()

  fun told() {
    runCatching { shelf.mkdirs(); told.createNewFile() }
    _untold.value = false
  }

  /** La persona non la vuole piu', dopo averla vista in Archiviazione: da qui in poi le righe tornano a contare. */
  @Synchronized fun forget() {
    if (ruined.exists()) return
    shelf.deleteRecursively()
    _untold.value = false
  }

  /** Una copia da dare a chi la sa leggere: il database coi suoi giornali. */
  @Synchronized fun copyTo(archive: File) {
    ZipOutputStream(archive.outputStream().buffered()).use { zip ->
      for (kept in shelf.listFiles().orEmpty().filter { it.isDirectory && it.name.first().isDigit() }) for (file in kept.listFiles().orEmpty()) {
        zip.putNextEntry(ZipEntry("${kept.name}/${file.name}"))
        file.inputStream().use { it.copyTo(zip) }
        zip.closeEntry()
      }
    }
  }

  /**
   * Prima di aprire [database], quando nessuno lo tiene ancora aperto.
   *
   * Se la volta scorsa si e' scoperto rovinato lo si guarda un'altra volta: la segnalazione puo' essere arrivata tardi, da una connessione al
   * file di prima, o parlare di altro, e un database sano non si mette da parte. E un database vuoto, o che non c'e', accanto a un giornale
   * pieno o a delle registrazioni, non e' un'app nuova: SQLite ne farebbe uno da zero, senza dire niente, e butterebbe il giornale.
   */
  @Synchronized internal fun beforeOpening(database: File) {
    // Uno spostamento lasciato a meta' si finisce e basta: senza il suo giornale, che e' gia' di la', sembrerebbe sano.
    if (unfinished() != null) return putAside(database)
    if (ruined.exists()) {
      // Segnalato di nuovo dopo essere sembrato sano: il controllo veloce non guarda gli indici, e si riparte da capo. La seconda volta si guarda
      // tutto, la terza non gli si crede piu': o l'app si riavvierebbe senza fine.
      val before = looks()
      val times = before.count { System.currentTimeMillis() - it.lastModified() < DAY_MS }
      val look = database.length() > 0L && times < 2
      // Si conta prima di guardare: se l'app muore mentre guarda un elenco enorme, non ci riprova a ogni avvio.
      if (look) runCatching { File(shelf, "$LOOKED${before.size}").createNewFile() }
      if (look && isSound(database, times == 1)) {
        keepAsSeen(database)
        unmark()
        _untold.value = isKept && !told.exists()
      } else putAside(database)
      return
    }
    finishSwap(database)
    if (database.length() > 0L) return
    if (File(database.path + "-wal").length() > WAL_HEADER) return putAside(database)
    if (listOf("audio", "sources").none { File(filesDir, it).listFiles()?.isNotEmpty() == true } || isKept) return
    val there = File(shelf, "${System.currentTimeMillis()}-sparito")
    if (!there.mkdirs()) return
    runCatching { File(there, "perduto.txt").writeText("Il database degli appunti non c'era piu', e le registrazioni si'.\n") }
    putAside(database)
    told.delete()
    _untold.value = true
  }

  /**
   * Sano, ma col giornale ancora accanto: se il guasto era li', SQLite salta in silenzio le ultime scritture, e nel file resta l'elenco di prima, che
   * torna perfettamente. Si va avanti con quello, e di com'erano resta una copia: finche' c'e', nessuna pulizia toglie la registrazione di una nota saltata.
   */
  private fun keepAsSeen(database: File) {
    shelf.listFiles()?.forEach { if (it.name.endsWith(COPYING)) it.deleteRecursively() }
    val kept = shelf.listFiles().orEmpty().filter { it.isDirectory }
    if (File(database.path + "-wal").length() <= WAL_HEADER || kept.any { it.name.endsWith(SEEN) }) return
    // Gli appunti ci sono: non e' il momento di dire che l'elenco era rovinato. Quello che non si era ancora detto, pero', si dice.
    if (kept.isEmpty()) runCatching { told.createNewFile() }
    val name = "${System.currentTimeMillis()}$SEEN"
    val copying = File(shelf, name + COPYING)
    copying.mkdirs()
    for (suffix in listOf("", "-wal")) File(database.path + suffix).let { from ->
      val to = File(copying, from.name)
      runCatching { from.copyTo(to) }.onFailure { to.delete() }
    }
    // Anche vuota, se non c'era posto: ferma lo stesso le pulizie.
    copying.renameTo(File(shelf, name))
  }

  /** Un ripristino chiuso mentre scambiava i file (`BackupService.restore`): l'elenco di prima e' li' accanto, intero, e senza di lui l'app partirebbe vuota. */
  private fun finishSwap(database: File) {
    fun before(suffix: String) = File(database.path + suffix + AppFiles.BEFORE_RESTORE)
    // Quello nuovo e' al suo posto: la copia di prima non serve piu', e un giorno tornerebbe al posto di appunti piu' recenti.
    if (database.length() > 0L) for (suffix in SUFFIXES) before(suffix).delete()
    if (database.exists() || !before("").exists()) return
    // Il principale per ultimo: se si interrompe anche questo, si ricomincia da qui.
    for (suffix in SUFFIXES) File(database.path + suffix).let { if (!it.exists() && before(suffix).exists() && !before(suffix).renameTo(it)) return }
  }

  /**
   * Con il file aperto non si sposta niente: altri lo stanno leggendo, e potrebbero scriverci dopo. Si segna, e l'app riparte
   * ([mustRestart]); se intanto la chiude Android, il segno resta.
   */
  @Synchronized internal fun foundWhileOpen() {
    if (ruined.exists()) return
    runCatching { shelf.mkdirs(); ruined.createNewFile() }
    _untold.value = true
    // Se si rovina anche quello nuovo e' la memoria del dispositivo: ripartire ancora non serve, e sarebbe un giro senza fine.
    val now = System.currentTimeMillis()
    val lately = shelf.listFiles().orEmpty().count { it.isDirectory && INCIDENT.matches(it.name) && now - it.name.substringBefore('-').toLong() < HOUR_MS }
    // Senza il segno, ripartendo lo si riaprirebbe uguale.
    _mustRestart.value = ruined.exists() && lately < MAX_RESTARTS
  }

  /** Se restasse, alla prossima apertura andrebbe da parte il database nuovo. */
  private fun unmark() {
    if (ruined.exists() && !ruined.delete()) throw IOException("Il segno del database rovinato non si toglie")
  }

  /**
   * Sposta il database e i suoi giornali: insieme, perche' le ultime scritture possono stare solo li'. O tutti o nessuno: un
   * database senza il suo giornale si aprirebbe, com'era prima. Se non si riesce restano dove sono: meglio un'app che non si apre
   * di appunti cancellati.
   */
  @Synchronized fun putAside(database: File, now: Long = System.currentTimeMillis()) {
    val begun = unfinished()
    // Il principale va per ultimo: se e' gia' di la' mancava solo il nome, e quello che c'e' adesso e' nato dopo.
    val files = if (begun != null && File(begun, database.name).exists()) emptyList() else SUFFIXES.map { File(database.path + it) }.filter { it.exists() }
    // Un altro l'ha gia' fatto.
    if (files.isEmpty() && begun == null) {
      unmark()
      looks().forEach { it.delete() }
      _untold.value = isKept && !told.exists()
      return
    }
    val done = begun?.let { File(shelf, it.name.removeSuffix(MOVING)) }
      ?: generateSequence(0) { it + 1 }.map { File(shelf, if (it == 0) "$now" else "$now-$it") }.first { !it.exists() }
    // Se l'app muore fra un file e l'altro, il nome dice di finire prima di riaprire: il database senza il suo giornale direbbe cose vecchie.
    val there = begun ?: File(shelf, done.name + MOVING)
    if (begun == null && !there.mkdirs()) throw IOException("Database rovinato, e nessun posto dove metterlo: ${database.name}")
    told.delete()
    val moved = mutableListOf<Pair<File, File>>()
    try {
      for (file in files) {
        val to = File(there, file.name)
        move(file, to)
        moved += file to to
      }
    } catch (failure: Throwable) {
      // Alla prossima apertura si riprova.
      for ((from, to) in moved.asReversed()) runCatching { move(to, from) }
      there.delete()
      throw failure
    }
    // Se restasse il nome di prima, alla prossima apertura andrebbe da parte anche quello nuovo.
    if (!there.renameTo(done)) throw IOException("Il database rovinato non e' da parte: ${there.name}")
    unmark()
    looks().forEach { it.delete() }
    _untold.value = true
  }

  private fun move(from: File, to: File) {
    if (from.renameTo(to)) return
    try {
      from.copyTo(to, overwrite = true)
    } catch (failure: Throwable) {
      to.delete()
      throw failure
    }
    if (!from.delete()) {
      to.delete()
      throw IOException("Non si sposta: ${from.name}")
    }
  }

  private companion object {
    const val HOUR_MS = 3_600_000L
    const val DAY_MS = 24 * HOUR_MS
    const val MAX_RESTARTS = 2
    const val WAL_HEADER = 32L
    const val LOOKED = "looked-"
    const val MOVING = ".moving"
    const val COPYING = ".copying"
    const val SEEN = "-visto"
    /** Il principale per ultimo: senza di lui un giornale si butta, senza il giornale il principale si apre com'era prima. */
    val SUFFIXES = listOf("-wal", "-shm", "-journal", "")
    /** Un database messo da parte perche' rovinato. Le altre cartelle (la copia di uno sano, uno sparito) proteggono i file, ma non fanno ripartire l'app. */
    val INCIDENT = Regex("\\d{1,18}(-\\d+)?")
  }

  /** Lo stesso di Room, ma con un file rovinato fa quello che dice [putAside]. */
  internal fun openHelperFactory(delegate: SupportSQLiteOpenHelper.Factory): SupportSQLiteOpenHelper.Factory =
    SupportSQLiteOpenHelper.Factory { configuration ->
      configuration.name?.let { beforeOpening(configuration.context.getDatabasePath(it)) }
      delegate.create(
        SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
          .name(configuration.name)
          .callback(Keeping(configuration.callback))
          .noBackupDirectory(configuration.useNoBackupDirectory)
          .allowDataLossOnRecovery(false)
          .build(),
      )
    }

  private inner class Keeping(private val room: SupportSQLiteOpenHelper.Callback) : SupportSQLiteOpenHelper.Callback(room.version) {
    override fun onConfigure(db: SupportSQLiteDatabase) = room.onConfigure(db)
    override fun onCreate(db: SupportSQLiteDatabase) = room.onCreate(db)
    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = room.onUpgrade(db, oldVersion, newVersion)
    override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = room.onDowngrade(db, oldVersion, newVersion)
    override fun onOpen(db: SupportSQLiteDatabase) = room.onOpen(db)

    // Non si chiama `super`: e' lui che cancella.
    override fun onCorruption(db: SupportSQLiteDatabase) {
      Log.e("PampaDatabase", "Il database e' rovinato: si mette da parte")
      // Non ancora aperto: Android riprova subito, e trova il posto vuoto. Chiuderlo qui romperebbe quel tentativo.
      if (db.isOpen) {
        foundWhileOpen()
        // Da qui in poi non si scrive piu' niente, in nessuna tabella: finirebbe in un file che fra poco e' da parte.
        runCatching { db.close() }
      } else putAside(File(db.path ?: return))
    }
  }
}

/**
 * Se SQLite lo legge tutto senza trovare niente da dire. Su una copia: aprirlo dov'e' giocherebbe il giornale dentro un file forse rovinato, e lo butterebbe.
 * Se per la copia non c'e' posto lo si guarda dov'e', senza scriverci; e se non c'e' posto nemmeno per quello, resta: un disco pieno non fa sembrare
 * rovinato un database sano, e la terza segnalazione lo mette da parte comunque.
 */
private fun soundDatabase(database: File, thorough: Boolean): Boolean {
  val work = File(database.parentFile, "${database.name}-look")
  return try {
    work.deleteRecursively()
    if (!work.mkdirs()) throw IOException("Nessun posto per la copia")
    for (suffix in listOf("", "-wal", "-journal")) File(database.path + suffix).let { if (it.exists()) it.copyTo(File(work, it.name)) }
    sqliteFindsNothing(File(work, database.name), SQLiteDatabase.OPEN_READWRITE, thorough)
  } catch (_: SQLiteDatabaseCorruptException) {
    false
  } catch (_: Exception) {
    runCatching { sqliteFindsNothing(database, SQLiteDatabase.OPEN_READONLY, thorough) }.getOrElse { it !is SQLiteDatabaseCorruptException }
  } finally {
    work.deleteRecursively()
  }
}

private fun sqliteFindsNothing(database: File, mode: Int, thorough: Boolean): Boolean {
  var corrupted = false
  // Il gestore di serie cancellerebbe il file.
  return SQLiteDatabase.openDatabase(database.path, null, mode or SQLiteDatabase.NO_LOCALIZED_COLLATORS) { corrupted = true }.use { db ->
    db.rawQuery(if (thorough) "PRAGMA integrity_check(1)" else "PRAGMA quick_check(1)", null).use { it.moveToFirst() && it.getString(0) == "ok" }
  } && !corrupted
}

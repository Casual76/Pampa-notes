package dev.pampa.pampanotes.core.db

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Fin dove questa app sa leggere un database: chi ne riceve uno piu' nuovo lo deve dire. */
const val PAMPA_DATABASE_VERSION = 15

/**
 * Il database: entita', DAO e l'indice di ricerca.
 *
 * Versione 15. Le aggiunte di colonna e di tabella passano da `@AutoMigration`; tutto il resto si
 * scrive a mano in [Migrations] e si prova con `MigrationTest` sugli schemi esportati in
 * `core/schemas`.
 *
 * 1 -> 2: le parole con i loro tempi sui segmenti (`wordsJson`, `wordsEstimated`), per il testo che
 * si accende mentre l'audio va. Due colonne con un default: una migrazione automatica basta.
 * 2 -> 3: `archivedAt` su parti audio e sorgenti, per l'archivio dei file sul computer di casa.
 * Zero vuol dire «non ancora»: le righe di prima partono tutte da li', ed e' giusto cosi'.
 * 3 -> 4: le cinque tabelle di servizio della sincronizzazione (`sync_*`, vedi `SyncEntities.kt`).
 * Solo tabelle nuove: le entita' non cambiano, e i trigger che scrivono nell'outbox si installano
 * all'apertura come quelli dell'indice di ricerca.
 * 4 -> 5: `derivedFromId` sulle sorgenti, per le pagine scritte a mano disegnate da un `.sdocx`.
 * Una colonna che puo' essere nulla, e nulla e' giusto per tutte le righe di prima.
 * 5 -> 6: `transcription_runs`, i numeri di ogni trascrizione finita su questo dispositivo (vedi
 * `StatsEntities.kt`). Una tabella nuova e basta, e fuori dalla sincronizzazione: parte vuota, e le
 * trascrizioni di prima contano lo stesso nella home, che ore e parole le prende da `transcripts`.
 * 6 -> 7: `deviceName` su `transcription_runs`, che da qui entra nella sincronizzazione: la home
 * mostra la velocita' di tutti i dispositivi, e ogni corsa dice chi l'ha misurata. Le corse di prima
 * restano senza nome finche' il primo giro di sync non le rivendica (`StatsDao.claimUnnamed`), ed e'
 * quell'`UPDATE` a metterle nell'outbox.
 * 7 -> 8: `transcribingOn` e `transcribingSince` sulle sessioni: chi la sta trascrivendo adesso, e
 * da quando, perche' gli altri dispositivi non la offrano da trascrivere una seconda volta. Due
 * colonne che possono essere nulle, e nulle per tutte le righe di prima: nessuno ci stava lavorando.
 * 8 -> 9: `kind` sulle cartelle, per la sezione Registrazioni (`"personal"`) accanto alle materie
 * (`"school"`). Una colonna col suo default: le cartelle di prima sono tutte materie, ed e' giusto.
 * 9 -> 10: `speaker` sui segmenti, la voce che il computer di casa ha separato («chi parla»). Una
 * colonna che puo' essere nulla, e nulla per tutte le righe di prima: nessuno aveva separato niente.
 * 10 -> 11: `voiceNames` sulle sessioni, i nomi dati alle voci («Voce 2» -> «Marco», vedi
 * `VoiceNames`). Nulla per tutte le righe di prima, e nulla non entra nell'impronta della sessione.
 * 11 -> 12: `bundleBodyBase` sulle note, baseline privata per aggiornare un bundle senza perdere
 * il testo locale. Null sulle note precedenti; segue sync e backup, mai gli export portabili.
 * 12 -> 13: creazione intrinseca Samsung sulle fonti, indipendente dalla presenza del file.
 * 13 -> 14: provenienza nativa privata della nota, monotona anche con payload sync precedenti.
 * 14 -> 15: nullable per-part recording clock provenance and immutable cloud RAW source metadata.
 * Old rows remain unknown; import timestamps must never become recording-start timestamps.
 */
@Database(
  entities = [
    FolderEntity::class,
    NoteEntity::class,
    NoteTagEntity::class,
    SessionEntity::class,
    AudioPartEntity::class,
    TranscriptEntity::class,
    SegmentEntity::class,
    SourceEntity::class,
    JobEntity::class,
    ExportPresetEntity::class,
    NoteFts::class,
    TranscriptFts::class,
    SyncOutboxEntity::class,
    SyncStateEntity::class,
    SyncGuardEntity::class,
    SyncMetaEntity::class,
    SyncOriginEntity::class,
    TranscriptionRunEntity::class,
  ],
  version = PAMPA_DATABASE_VERSION,
  exportSchema = true,
  autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4), AutoMigration(from = 4, to = 5), AutoMigration(from = 5, to = 6), AutoMigration(from = 6, to = 7), AutoMigration(from = 7, to = 8), AutoMigration(from = 8, to = 9), AutoMigration(from = 9, to = 10), AutoMigration(from = 10, to = 11), AutoMigration(from = 11, to = 12), AutoMigration(from = 12, to = 13), AutoMigration(from = 13, to = 14), AutoMigration(from = 14, to = 15)],
)
abstract class PampaDatabase : RoomDatabase() {
  abstract fun folders(): FolderDao
  abstract fun notes(): NoteDao
  abstract fun tags(): NoteTagDao
  abstract fun sessions(): SessionDao
  abstract fun audioParts(): AudioPartDao
  abstract fun transcripts(): TranscriptDao
  abstract fun segments(): SegmentDao
  abstract fun sources(): SourceDao
  abstract fun jobs(): JobDao
  abstract fun exportPresets(): ExportPresetDao
  abstract fun search(): SearchDao
  abstract fun sync(): SyncDao
  abstract fun stats(): StatsDao

  companion object {
    const val NAME = "pampa_notes.db"

    /**
     * Le tabelle che viaggiano verso l'indice in cloud. `note_tags` no: i tag viaggiano dentro la
     * nota. `transcription_runs` dalla versione 7: le statistiche sono dell'account, non del telefono.
     */
    val SYNCED_TABLES: List<String> = listOf("folders", "notes", "sessions", "audio_parts", "transcripts", "sources", "export_presets", "transcription_runs")

    /**
     * I trigger che riempiono l'outbox della sincronizzazione. Stessa tecnica di [SEARCH_TRIGGERS]:
     * idempotenti, installati a ogni apertura, sconosciuti a Room.
     *
     * Ognuno ha una guardia: quando `sync_guard.applying` e' 1 — cioe' mentre si applica quello
     * che si e' scaricato — i trigger restano fermi, o ogni riga applicata tornerebbe sporca e
     * verrebbe rimandata indietro all'infinito. `IS NOT 1` e non `= 0`: con la tabella vuota la
     * sottoselect da' NULL, e NULL deve voler dire «non sto applicando».
     *
     * `INSERT OR REPLACE` sull'outbox e' voluto: la voce di una riga gia' sporca viene sostituita
     * con una a `id` nuovo, e l'`id` e' la revisione che il push confronta.
     *
     * Le cancellazioni in cascata fanno scattare l'`AFTER DELETE` del figlio anche senza
     * `recursive_triggers` (provato su SQLite 3.45 e sul dispositivo): e' il motivo per cui i
     * tombstone esistono senza che nessun repository ne sappia niente.
     */
    val SYNC_TRIGGERS: List<String> = buildList {
      val guard = "WHEN (SELECT applying FROM sync_guard WHERE id = 1) IS NOT 1"
      SYNCED_TABLES.forEach { table ->
        add("CREATE TRIGGER IF NOT EXISTS ${table}_sync_ai AFTER INSERT ON $table $guard BEGIN INSERT OR REPLACE INTO sync_outbox (tbl, rowId, op) VALUES ('$table', new.id, 'U'); END")
        add("CREATE TRIGGER IF NOT EXISTS ${table}_sync_au AFTER UPDATE ON $table $guard BEGIN INSERT OR REPLACE INTO sync_outbox (tbl, rowId, op) VALUES ('$table', new.id, 'U'); END")
        add("CREATE TRIGGER IF NOT EXISTS ${table}_sync_ad AFTER DELETE ON $table $guard BEGIN INSERT OR REPLACE INTO sync_outbox (tbl, rowId, op) VALUES ('$table', old.id, 'D'); END")
      }
      // I tag non hanno una riga loro nell'indice: cambiare i tag sporca la nota, che li porta con se'.
      add("CREATE TRIGGER IF NOT EXISTS note_tags_sync_ai AFTER INSERT ON note_tags $guard BEGIN INSERT OR REPLACE INTO sync_outbox (tbl, rowId, op) SELECT 'notes', new.noteId, 'U' WHERE EXISTS (SELECT 1 FROM notes WHERE id = new.noteId); END")
      add("CREATE TRIGGER IF NOT EXISTS note_tags_sync_ad AFTER DELETE ON note_tags $guard BEGIN INSERT OR REPLACE INTO sync_outbox (tbl, rowId, op) SELECT 'notes', old.noteId, 'U' WHERE EXISTS (SELECT 1 FROM notes WHERE id = old.noteId); END")
      // Lo stesso per i segmenti, che viaggiano dentro la trascrizione: `rebuildRaw` li riscrive
      // dopo un riordino senza toccare la riga della trascrizione, e senza questi due il cambiamento
      // restava sul dispositivo. L'`EXISTS` tiene fuori la cascata: quando si cancella la
      // trascrizione i suoi segmenti se ne vanno dopo di lei, e il suo tombstone non deve diventare
      // un «cambiata».
      add("CREATE TRIGGER IF NOT EXISTS segments_sync_ai AFTER INSERT ON segments $guard BEGIN INSERT OR REPLACE INTO sync_outbox (tbl, rowId, op) SELECT 'transcripts', new.transcriptId, 'U' WHERE EXISTS (SELECT 1 FROM transcripts WHERE id = new.transcriptId); END")
      add("CREATE TRIGGER IF NOT EXISTS segments_sync_ad AFTER DELETE ON segments $guard BEGIN INSERT OR REPLACE INTO sync_outbox (tbl, rowId, op) SELECT 'transcripts', old.transcriptId, 'U' WHERE EXISTS (SELECT 1 FROM transcripts WHERE id = old.transcriptId); END")
    }

    /**
     * I trigger che tengono l'indice di ricerca in passo con le tabelle. Idempotenti (`IF NOT
     * EXISTS`), eseguiti a ogni apertura: Room non li conosce e non li esporta nello schema, quindi
     * e' l'unico modo di averli anche su un database creato da una migrazione.
     */
    val SEARCH_TRIGGERS: List<String> = listOf(
      """
      CREATE TRIGGER IF NOT EXISTS notes_fts_ai AFTER INSERT ON notes BEGIN
        INSERT INTO notes_fts(noteId, title, body) VALUES (new.id, new.title, new.body);
      END
      """.trimIndent(),
      """
      CREATE TRIGGER IF NOT EXISTS notes_fts_au AFTER UPDATE OF title, body ON notes BEGIN
        DELETE FROM notes_fts WHERE noteId = old.id;
        INSERT INTO notes_fts(noteId, title, body) VALUES (new.id, new.title, new.body);
      END
      """.trimIndent(),
      """
      CREATE TRIGGER IF NOT EXISTS notes_fts_ad AFTER DELETE ON notes BEGIN
        DELETE FROM notes_fts WHERE noteId = old.id;
      END
      """.trimIndent(),
      """
      CREATE TRIGGER IF NOT EXISTS transcripts_fts_ai AFTER INSERT ON transcripts BEGIN
        INSERT INTO transcripts_fts(transcriptId, sessionId, noteId, text)
          VALUES (new.id, new.sessionId, (SELECT noteId FROM sessions WHERE id = new.sessionId), new.text);
      END
      """.trimIndent(),
      """
      CREATE TRIGGER IF NOT EXISTS transcripts_fts_au AFTER UPDATE OF text ON transcripts BEGIN
        DELETE FROM transcripts_fts WHERE transcriptId = old.id;
        INSERT INTO transcripts_fts(transcriptId, sessionId, noteId, text)
          VALUES (new.id, new.sessionId, (SELECT noteId FROM sessions WHERE id = new.sessionId), new.text);
      END
      """.trimIndent(),
      """
      CREATE TRIGGER IF NOT EXISTS transcripts_fts_ad AFTER DELETE ON transcripts BEGIN
        DELETE FROM transcripts_fts WHERE transcriptId = old.id;
      END
      """.trimIndent(),
    )

    fun build(context: Context, name: String = NAME, damaged: DamagedDatabase = DamagedDatabase(context.filesDir)): PampaDatabase =
      Room.databaseBuilder(context, PampaDatabase::class.java, name)
        .openHelperFactory(damaged.openHelperFactory(FrameworkSQLiteOpenHelperFactory()))
        .addCallback(SearchIndexCallback)
        .addMigrations(*Migrations.ALL)
        .build()

    /** Per i test strumentati: stesso database, in memoria, stessi trigger. */
    fun inMemory(context: Context): PampaDatabase =
      Room.inMemoryDatabaseBuilder(context, PampaDatabase::class.java)
        .addCallback(SearchIndexCallback)
        .allowMainThreadQueries()
        .build()
  }

  private object SearchIndexCallback : Callback() {
    override fun onOpen(db: SupportSQLiteDatabase) {
      SEARCH_TRIGGERS.forEach(db::execSQL)
      SYNC_TRIGGERS.forEach(db::execSQL)
    }
  }
}

/**
 * Le migrazioni scritte a mano. Vuoto finche' bastano quelle automatiche: la lista esiste per non
 * dimenticarsene, e con lei [dropAllTriggers], che ogni migrazione manuale deve chiamare per prima.
 */
object Migrations {
  val ALL: Array<androidx.room.migration.Migration> = emptyArray()

  /**
   * Toglie ogni trigger prima di una migrazione che ricrea una tabella.
   *
   * Room, per qualunque cosa non sia `ADD COLUMN`, fa `CREATE _new` → `INSERT ... SELECT` → `DROP`
   * → `RENAME`: durante la copia scatterebbero gli `AFTER INSERT`, l'indice di ricerca si
   * duplicherebbe e **l'intera tabella finirebbe nell'outbox** come se fosse stata riscritta.
   * `onOpen` ricrea tutti i trigger subito dopo, quindi toglierli qui non costa niente.
   */
  fun dropAllTriggers(db: SupportSQLiteDatabase) {
    val names = mutableListOf<String>()
    db.query("SELECT name FROM sqlite_master WHERE type = 'trigger'").use { cursor ->
      while (cursor.moveToNext()) names += cursor.getString(0)
    }
    names.forEach { db.execSQL("DROP TRIGGER IF EXISTS $it") }
  }
}

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
  @Provides
  @Singleton
  fun database(@ApplicationContext context: Context, damaged: DamagedDatabase): PampaDatabase = PampaDatabase.build(context, damaged = damaged)

  @Provides fun folders(db: PampaDatabase): FolderDao = db.folders()
  @Provides fun notes(db: PampaDatabase): NoteDao = db.notes()
  @Provides fun tags(db: PampaDatabase): NoteTagDao = db.tags()
  @Provides fun sessions(db: PampaDatabase): SessionDao = db.sessions()
  @Provides fun audioParts(db: PampaDatabase): AudioPartDao = db.audioParts()
  @Provides fun transcripts(db: PampaDatabase): TranscriptDao = db.transcripts()
  @Provides fun segments(db: PampaDatabase): SegmentDao = db.segments()
  @Provides fun sources(db: PampaDatabase): SourceDao = db.sources()
  @Provides fun jobs(db: PampaDatabase): JobDao = db.jobs()
  @Provides fun exportPresets(db: PampaDatabase): ExportPresetDao = db.exportPresets()
  @Provides fun search(db: PampaDatabase): SearchDao = db.search()
  @Provides fun sync(db: PampaDatabase): SyncDao = db.sync()
  @Provides fun stats(db: PampaDatabase): StatsDao = db.stats()
}

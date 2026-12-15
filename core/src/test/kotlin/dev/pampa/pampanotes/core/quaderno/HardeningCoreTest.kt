package dev.pampa.pampanotes.core.quaderno

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.search.NotebookSearchIndex
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HardeningCoreTest {
  @get:Rule val temp = TemporaryFolder()

  @Test fun h1StaleUnlockedRevisionNeverResurrectsLockedOrPurgedNoteInSearchIndex() {
    val store = NotebookStore(temp.newFolder("notes-h1"))
    val indexDir = temp.newFolder("idx-h1")
    val index = NotebookSearchIndex(indexDir)
    try {
      val rev1 = store.save(
        NotebookDocument(
          info = NoteInfo(folderId = NoteInfo.ROOT, title = "Segreto H1"),
          pages = listOf(NotePage(text = PageText("parola_riservata_canary_h1"))),
        ),
      )
      index.upsert(rev1)
      assertEquals(1, index.search("parola_riservata_canary_h1").noteHits.size)

      // Salva rev2 bloccata D54 e rimuovi dall'indice.
      val rev2Locked = store.save(rev1.copy(info = rev1.info.copy(locked = true)))
      index.upsert(rev2Locked)
      assertTrue(index.search("parola_riservata_canary_h1").isEmpty)

      // Un upsert stantio di rev1 arrivato fuori ordine NON deve mai re-indicizzare la nota bloccata!
      index.upsert(rev1)
      assertTrue("Una revisione stantia non può resuscitare una nota D54 bloccata", index.search("parola_riservata_canary_h1").isEmpty)

      // Anche riaprendo da disco l'indice non contiene traccia del segreto.
      index.flush()
      val persistedBytes = File(indexDir, "index-v2.bin").takeIf { it.isFile }?.readBytes()?.decodeToString().orEmpty()
      assertFalse(persistedBytes.contains("parola_riservata_canary_h1"))

      // Lo sblocco esplicito a rev3 (> rev2) deve invece re-indicizzare normalmente!
      val rev3Unlocked = store.save(rev2Locked.copy(info = rev2Locked.info.copy(locked = false)))
      index.upsert(rev3Unlocked)
      assertEquals(1, index.search("parola_riservata_canary_h1").noteHits.size)

      // Rimozione definitiva (`minRevision = Long.MAX_VALUE`) blocca per sempre qualunque upsert stantio.
      index.remove(rev3Unlocked.info.id, persist = true, minRevision = Long.MAX_VALUE)
      index.upsert(rev3Unlocked)
      assertTrue(index.search("parola_riservata_canary_h1").isEmpty)
    } finally {
      index.close()
    }
  }

  @Test fun h3InkOnlyUpsertsSkipTrigramRebuildAndDiskPersistWhileTextChangesPersist() {
    val store = NotebookStore(temp.newFolder("notes-h3"))
    val index = NotebookSearchIndex(temp.newFolder("idx-h3"))
    try {
      val rev1 = store.save(
        NotebookDocument(
          info = NoteInfo(folderId = NoteInfo.ROOT, title = "Lezione Fisica"),
          pages = listOf(NotePage(text = PageText("Equazioni di Maxwell"))),
        ),
      )
      index.upsert(rev1, persist = true)
      val persistsAfterInitial = index.persistCount
      assertEquals(1, persistsAfterInitial)

      // 20 salvataggi solo-grafia (D53: la grafia non entra nell'indice): 0 scritture su disco!
      var current = rev1
      repeat(20) { i ->
        val stroke = PenStroke(
          id = "pen-$i",
          brush = Brush.FOUNTAIN,
          points = InkPoints.Builder().apply {
            add(10f + i * 5f, 40f, 0, 0.5f)
            add(120f + i * 5f, 40f, 16, 0.7f)
          }.build(),
        )
        val p = current.pages.single()
        current = store.save(current.copy(pages = listOf(p.copy(strokes = p.strokes + stroke))))
        index.upsert(current, persist = true)
      }
      assertEquals("I tratti di penna non devono forzare riscritture fsync di index-v2.bin", persistsAfterInitial, index.persistCount)
      assertEquals(1, index.search("Maxwell").noteHits.size)

      // Un vero cambio di testo deve invece aggiornare e persistere subito.
      val p = current.pages.single()
      val revText = store.save(current.copy(pages = listOf(p.copy(text = PageText("Equazioni di Maxwell e Lorentz")))))
      index.upsert(revText, persist = true)
      assertEquals(persistsAfterInitial + 1, index.persistCount)
      assertEquals(1, index.search("Lorentz").noteHits.size)
    } finally {
      index.close()
    }
  }

  @Test fun h4CopyForTailAndBuildOwnedMatchBuilderExactly() {
    val base = InkPoints.Builder(300).apply {
      for (i in 0 until 300) {
        add(i * 1.5f, i * 0.75f, i * 4, (i % 10) / 10f, 0.3f, -0.5f)
      }
    }.build()

    val expected = InkPoints.Builder(303).apply {
      for (i in 0 until base.size) {
        add(base.x(i), base.y(i), base.timeMs(i), base.pressure(i), base.tilt(i), base.orientation(i))
      }
      add(460f, 230f, 1204, 0.8f, 0.3f, -0.5f)
      add(470f, 235f, 1208, 0.85f, 0.3f, -0.5f)
      add(480f, 240f, 1212, 0.9f, 0.3f, -0.5f)
    }.build()

    val fast = base.copyForTail(3).apply {
      add(460f, 230f, 1204, 0.8f, 0.3f, -0.5f)
      add(470f, 235f, 1208, 0.85f, 0.3f, -0.5f)
      add(480f, 240f, 1212, 0.9f, 0.3f, -0.5f)
    }.buildOwned()

    assertEquals(expected, fast)
    assertEquals(303, fast.size)
    assertEquals(480f, fast.x(302), 0.001f)
  }

  @Test fun m3StoreExportAndDeliverEnforceAllowedPredicate() {
    val store = NotebookStore(temp.newFolder("notes-m3"))
    val locked = store.save(
      NotebookDocument(
        info = NoteInfo(folderId = NoteInfo.ROOT, title = "Privata", locked = true),
        pages = listOf(NotePage(text = PageText("Riservato"))),
      ),
    )
    val out = temp.newFile("blocked.pn")
    assertThrows(SecurityException::class.java) {
      store.export(listOf(locked.info.id), out, allowed = { !it.locked })
    }
    assertThrows(SecurityException::class.java) {
      store.deliver(mapOf(locked.info.id to locked.revision), allowed = { !it.locked }) {}
    }
  }

  @Test fun medium3SyncRemovedNoteCannotBeResurrectedByStaleUpsert() {
    val store = NotebookStore(temp.newFolder("notes-med3"))
    val index = NotebookSearchIndex(temp.newFolder("idx-med3"))
    try {
      val rev1 = store.save(
        NotebookDocument(
          info = NoteInfo(folderId = NoteInfo.ROOT, title = "Nota M3"),
          pages = listOf(NotePage(text = PageText("parola_med3_segreta"))),
        ),
      )
      index.upsert(rev1, persist = true)
      assertEquals(1, index.search("parola_med3_segreta").noteHits.size)

      // Blocca la nota su disco (rev2) e fai solo sync() (senza chiamare upsert/remove prima).
      store.save(rev1.copy(info = rev1.info.copy(locked = true)))
      index.sync(store, allowed = { !it.locked })
      assertTrue(index.search("parola_med3_segreta").isEmpty)

      // Un upsert stantio di rev1 arrivato dopo sync() NON deve poter resuscitare la nota bloccata!
      index.upsert(rev1, persist = true)
      assertTrue("sync() deve registrare removedRevision così un upsert stantio non resuscita la nota",
        index.search("parola_med3_segreta").isEmpty)
    } finally {
      index.close()
    }
  }

  @Test fun low3InkPointsBuilderGrowsSafelyFromEmptyAfterBuildOwned() {
    val builder = InkPoints.Builder(0)
    for (i in 0 until 20) builder.add(i * 2f, i * 3f, i * 5)
    val pts = builder.buildOwned()
    assertEquals(20, pts.size)
    assertEquals(38f, pts.x(19), 0.001f)
    // Dopo buildOwned() il backing array interno è vuoto (0): un successivo add() non deve mai lanciare AIOOBE.
    builder.add(100f, 200f, 500)
    val pts2 = builder.build()
    assertEquals(1, pts2.size)
    assertEquals(100f, pts2.x(0), 0.001f)
  }
}

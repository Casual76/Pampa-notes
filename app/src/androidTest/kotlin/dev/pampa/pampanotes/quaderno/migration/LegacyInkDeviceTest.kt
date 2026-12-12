package dev.pampa.pampanotes.quaderno.migration

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.createBitmap
import androidx.test.platform.app.InstrumentationRegistry
import dev.antigravity.fluidengine.ink.*
import dev.pampa.pampanotes.core.db.FolderEntity
import dev.pampa.pampanotes.core.db.NoteEntity
import dev.pampa.pampanotes.core.db.SourceEntity
import dev.pampa.pampanotes.core.db.SourceKind
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class LegacyInkDeviceTest {
  private val app = InstrumentationRegistry.getInstrumentation().targetContext
  private val path = FolderEntity("optics", "Ottica", createdAt = 1, updatedAt = 1)
  private val note = NoteEntity("one", path.id, "Lezione", createdAt = 2, updatedAt = 2)

  private fun row(id: String, file: File) = SourceEntity(id, note.id, SourceKind.IMAGE,
    "Prova", "image/png", file.length(), NotebookArchive.sha256(file), file.name, importedAt = 3)

  private val line = FluidInkStroke(3L, FluidInkTool.Monoline, Color.Blue, 4f,
    FluidInkPoints.of(48f, 60f, 125f, 97f, 213f, 157f))

  @Test fun drawingOnCleanA4() = roundTrip(false)

  @Test fun pictureWithItsOwnStrokesAndAFlatFallback() = roundTrip(true)

  private fun roundTrip(photo: Boolean) = runBlocking(Dispatchers.IO) {
    assumeTrue(app.packageName == "dev.pampa.pampanotes.quaderno")
    val work = Files.createTempDirectory(app.noBackupFilesDir.toPath(), "annotation-proof-").toFile()
    try {
      val root = work.resolve("snapshot").apply { check(mkdir()) }
      val ink = root.resolve("ink").apply { check(mkdir()) }
      val sources = root.resolve("sources").apply { check(mkdir()) }
      val flat = sources.resolve("flat.png")
      val base = sources.resolve("base.png")
      val rows = mutableListOf<SourceEntity>()
      val strokes = listOf(line)
      if (photo) {
        val picture = createBitmap(460, 315)
        try {
          picture.eraseColor(android.graphics.Color.YELLOW)
          picture.setPixel(11, 12, android.graphics.Color.GREEN)
          base.outputStream().use { check(picture.compress(Bitmap.CompressFormat.PNG, 100, it)) }
          rows.add(row("photo", base))
          flat.outputStream().use { out ->
            FluidInkExport.image(app, FluidInkSheet.image(picture.asImageBitmap()), strokes, out,
              Bitmap.CompressFormat.PNG, 100)
          }
        } finally { picture.recycle() }
      } else {
        flat.outputStream().use { out ->
          FluidInkExport.drawing(strokes, out, Size(595f, 842f), 2f, Color.White, false)
        }
      }
      rows.add(row("marked", flat))
      val marker = ink.resolve("marked.base").apply { writeText(if (photo) "BASE:photo" else "BLANK") }
      val packed = ink.resolve("marked.ink").apply { outputStream().use { FluidInkCodec.write(strokes, it) } }
      val snapshot = LegacySurfaceSource(root, note, listOf(path), rows)
      val scratch = work.resolve("scratch").apply { check(mkdir()) }
      val library = work.resolve("library")
      val store = NotebookStore(library)
      val media = NotebookMedia(app, store)
      val importer = LegacyInkImport(app, media)
      val saved = importer.withSurface(snapshot, "marked", scratch, path.id, { true }) { review ->
        assertEquals(LegacyInkState.EDITABLE, review.state)
        assertNull(review.alternative)
        store.importCopies(listOf(review.document), path.id, open = review::open).single()
      }
      assertTrue(scratch.listFiles()!!.isEmpty())
      val reopened = NotebookStore(library)
      assertEquals(saved, reopened.load(saved.info.id))
      val page = saved.pages.single()
      assertEquals(if (photo) 1 else 0, page.images.size)
      if (photo) assertEquals(rows[0].sha256, page.images.single().asset.sha256)
      assertEquals(1, page.strokes.size)
      assertEquals(Brush.MONOLINE, page.strokes.single().brush)
      val portable = work.resolve("current.pn")
      reopened.export(listOf(saved.info.id), portable, images = media)
      val current = NotebookArchive.readCurrent(portable).single()
      assertTrue(current.originals.isEmpty())
      assertEquals(page.strokes, current.pages.single().strokes)
      assertTrue(current.assets().none { it.sha256 == rows.last().sha256 })
      marker.delete()
      importer.withSurface(snapshot, "marked", scratch, path.id, { true }) { review ->
        assertEquals(LegacyInkState.INCOMPLETE, review.state)
        val baked = review.document.pages.single()
        assertTrue(baked.strokes.isEmpty())
        assertEquals(rows.last().sha256, baked.images.single().asset.sha256)
      }
      assertEquals(1, reopened.list().size)
      assertEquals(rows.last().sha256, NotebookArchive.sha256(flat))
      assertTrue(packed.isFile)
    } finally { assertTrue(work.deleteRecursively()) }
  }
}

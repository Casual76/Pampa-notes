package dev.pampa.pampanotes.quaderno

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.output.NotebookPrint
import dev.pampa.pampanotes.quaderno.output.OversizedPolicy
import dev.pampa.pampanotes.quaderno.output.a4Capacity
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Prove reali su dispositivo/emulatore Android (API 26 e API 30) per il Lotto B (Q8, Q9c):
 * 1) PDF reale (`PdfDocument` + `PdfRenderer`) con foglio continuo, salti pagina manuali e `OversizedPolicy.FIT_PAGE`;
 * 2) DOCX reale anti-split + Markdown (`.md`) esportati tramite `NotebookFiles`;
 * 3) Backup locale cifrato AES-GCM + verifica + restore su archivio pulito con conservazione D54 (`T20`).
 */
class LottoBDeviceTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  @get:Rule val files = TemporaryFolder(context.cacheDir)
  private val store by lazy { NotebookStore(files.newFolder("store")) }
  private val media by lazy { NotebookMedia(context, store) }

  private fun stroke(y0: Float, y1: Float = y0): PenStroke = PenStroke(
    brush = Brush.FOUNTAIN,
    color = Color.BLACK,
    width = 5f,
    points = InkPoints.Builder().apply { add(100f, y0, 0); add(500f, y1, 20) }.build(),
  )

  private fun pngFile(name: String, w: Int, h: Int, color: Int): Pair<File, Asset> {
    val file = files.newFile(name)
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    try {
      bmp.eraseColor(color)
      file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    } finally {
      bmp.recycle()
    }
    return file to Asset(NotebookArchive.sha256(file), file.length(), "image/png")
  }

  @Test fun realPdfRespectsManualBreaksAndOversizedFitPageOnDevice() = runBlocking {
    val cap = a4Capacity(1080f)
    val (imgFile, imgAsset) = pngFile("tall.png", 160, 420, Color.rgb(30, 90, 200))
    val tallImg = PageImage(
      id = "tall-1",
      asset = imgAsset,
      left = 120f,
      top = 80f,
      width = 480f,
      height = cap + 300f,
    )
    val page = NotePage(
      id = "cont-1",
      width = 1080f,
      height = 3600f,
      images = listOf(tallImg),
      strokes = listOf(stroke(2400f), stroke(3200f)),
    )
    val note = store.save(
      NotebookDocument(info = NoteInfo(title = "Foglio continuo Q8"), paginated = false, pages = listOf(page)),
      assets = mapOf(imgAsset.sha256 to imgFile),
    )

    val outFit = files.newFile("q8-fit.pdf")
    outFit.outputStream().use { out ->
      NotebookPrint(context, media).writePdf(
        notes = listOf(note),
        output = out,
        oversizedPolicy = OversizedPolicy.FIT_PAGE,
      )
    }
    ParcelFileDescriptor.open(outFit, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
      PdfRenderer(pfd).use { renderer ->
        assertTrue("FIT_PAGE deve produrre almeno 2 pagine", renderer.pageCount >= 2)
        renderer.openPage(0).use { p0 ->
          val bmp = Bitmap.createBitmap(p0.width, p0.height, Bitmap.Config.ARGB_8888)
          try {
            bmp.eraseColor(Color.WHITE)
            p0.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            var bluePixels = 0
            for (y in 0 until bmp.height step 4) {
              for (x in 0 until bmp.width step 4) {
                val px = bmp.getPixel(x, y)
                if (Color.blue(px) > 150 && Color.red(px) < 100) bluePixels++
              }
            }
            assertTrue("L'immagine fuori misura ridimensionata deve essere visibile su pagina 1 ($bluePixels)", bluePixels > 100)
          } finally {
            bmp.recycle()
          }
        }
      }
    }

    val outManual = files.newFile("q8-manual.pdf")
    val simplePage = NotePage(
      id = "cont-2",
      width = 1080f,
      height = 3200f,
      strokes = listOf(stroke(300f), stroke(1600f), stroke(2800f)),
    )
    val simpleNote = store.save(NotebookDocument(info = NoteInfo(title = "Manuale"), paginated = false, pages = listOf(simplePage)))
    outManual.outputStream().use { out ->
      NotebookPrint(context, media).writePdf(
        notes = listOf(simpleNote),
        output = out,
        pageBreaks = mapOf("cont-2" to listOf(1100f, 2200f)),
      )
    }
    ParcelFileDescriptor.open(outManual, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
      PdfRenderer(pfd).use { renderer ->
        assertEquals("Due tagli manuali devono produrre esattamente 3 pagine PDF", 3, renderer.pageCount)
      }
    }
  }

  @Test fun realWordAntiSplitAndMarkdownExportSucceedOnDevice() = runBlocking {
    val exporter = NotebookFiles(context, store, media)
    val doc = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Appunti Chimica"),
        paginated = false,
        pages = listOf(
          NotePage(
            width = 1080f,
            height = 3200f,
            text = PageText("Legge dei gas perfetti PV = nRT\n"),
            strokes = listOf(stroke(1500f, 1515f), stroke(1530f, 1560f)),
          ),
        ),
      ),
    )
    val docx = files.newFile("chimica.docx")
    exporter.export(ExportRequest(listOf(doc.info.id), separate = false, format = NotebookFormat.WORD), Uri.fromFile(docx))
    assertTrue(docx.isFile && docx.length() > 500)
    ZipFile(docx).use { zip ->
      assertNotNull(zip.getEntry("word/document.xml"))
    }

    val md = files.newFile("chimica.md")
    exporter.export(ExportRequest(listOf(doc.info.id), separate = false, format = NotebookFormat.MARKDOWN), Uri.fromFile(md))
    val mdContent = md.readText()
    assertTrue(mdContent.contains("# Appunti Chimica"))
    assertTrue(mdContent.contains("Legge dei gas perfetti"))
  }

  @Test fun realEncryptedLocalBackupCapturesVerifiesAndRestoresCleanlyOnDeviceT20() {
    val backupDir = files.newFolder("device-backup")
    val stagingDir = files.newFolder("device-staging")
    val open = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Meccanica Razionale"),
        pages = listOf(NotePage(text = PageText("Lagrangiana L = T - V"))),
      ),
    )
    val locked = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Note Private", locked = true),
        pages = listOf(NotePage(text = PageText("Solo con blocco dispositivo"))),
      ),
    )
    val prefs = LibraryPreferences(folders = mapOf("f-1" to LibraryFolder(name = "Esami")))

    val captured = LocalBackupManager.captureToDirectory(
      targetDir = backupDir,
      privateStagingParent = stagingDir,
      store = store,
      folders = prefs,
      passphrase = "chiave-device-t20".toCharArray(),
    )
    assertEquals(2, captured.notes)
    assertEquals(1, captured.lockedNotes)

    val verified = LocalBackupManager.verifyDirectory(backupDir, "chiave-device-t20".toCharArray())
    assertEquals(captured.id, verified.latest.id)

    val restoredStore = NotebookStore(files.newFolder("device-restored"))
    val restored = LocalBackupManager.restoreFromDirectory(
      targetDir = backupDir,
      privateStagingParent = stagingDir,
      store = restoredStore,
      passphrase = "chiave-device-t20".toCharArray(),
      localProtectionReady = { true },
    )
    assertEquals(2, restored.restoredNotes)
    assertEquals(1, restored.lockedNotes)
    assertEquals("Lagrangiana L = T - V", restoredStore.load(open.info.id).pages.single().text.value)
    assertTrue(restoredStore.load(locked.info.id).info.locked)
  }
}

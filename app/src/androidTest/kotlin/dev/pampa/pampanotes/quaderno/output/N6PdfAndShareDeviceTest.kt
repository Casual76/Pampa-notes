package dev.pampa.pampanotes.quaderno.output

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class N6PdfAndShareDeviceTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  @get:Rule val files = TemporaryFolder(context.cacheDir)
  private val store by lazy { NotebookStore(files.newFolder()) }
  private val media by lazy { NotebookMedia(context, store) }
  private val share by lazy { NotebookShare(context, media) }

  @Test fun realPdfAndPagePngRenderTableInLightModeAndExposeFileProviderUri() = runBlocking {
    // B1 · Pagina con SOLA tabella 3×4 (nessun testo normale sopra!): dimostra che il PDF reale disegna davvero la tabella.
    val tableOnly = TextTable(
      offset = 0,
      rows = listOf(
        listOf("Materia", "Giorno", "Ora", "Aula"),
        listOf("Fisica", "Lun", "09:00", "A1"),
        listOf("Analisi", "Mar", "11:00", "B2"),
      ),
      headerRow = true,
    )
    val note = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Orario N6"),
        pages = listOf(NotePage(width = 595f, height = 842f, text = PageText("\n", tables = listOf(tableOnly)))),
        paginated = true,
      ),
    )

    val pdfShare = share.preparePdf(note, "Orario N6")
    val pngShare = share.preparePageImage(note, 0, "Orario N6")
    try {
      // 1) Verifica PDF reale su Android (PdfDocument + PdfRenderer)
      assertTrue(pdfShare.file.isFile && pdfShare.file.length() > 300)
      ParcelFileDescriptor.open(pdfShare.file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
        PdfRenderer(pfd).use { renderer ->
          assertEquals(1, renderer.pageCount)
          renderer.openPage(0).use { printed ->
            val bmp = Bitmap.createBitmap(printed.width, printed.height, Bitmap.Config.ARGB_8888)
            try {
              bmp.eraseColor(Color.WHITE)
              printed.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
              assertEquals(Color.WHITE, bmp.getPixel(2, 2))
              var nonWhite = 0
              for (y in 0 until bmp.height step 4) {
                for (x in 0 until bmp.width step 4) {
                  val p = bmp.getPixel(x, y)
                  if (Color.red(p) < 245 || Color.green(p) < 245 || Color.blue(p) < 245) nonWhite++
                }
              }
              assertTrue("B1: il PDF reale deve contenere la tabella disegnata (non ritagliata), nonWhite=$nonWhite", nonWhite > 200)
            } finally {
              bmp.recycle()
            }
          }
        }
      }

      // 2) Verifica FileProvider reale del buildType quaderno (`${applicationId}.fileprovider`)
      val chooser = NotebookShare.buildChooserIntent(context, pdfShare, "Condividi")
      assertEquals(Intent.ACTION_CHOOSER, chooser.action)
      @Suppress("DEPRECATION")
      val send = if (Build.VERSION.SDK_INT >= 33) {
        chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
      } else {
        chooser.getParcelableExtra(Intent.EXTRA_INTENT)
      }
      assertNotNull(send)
      assertEquals(Intent.ACTION_SEND, send!!.action)
      assertEquals("application/pdf", send.type)
      val uri = send.clipData?.getItemAt(0)?.uri
      assertNotNull(uri)
      assertEquals("${context.packageName}.fileprovider", uri!!.authority)
      context.contentResolver.openInputStream(uri)?.use { stream ->
        val header = ByteArray(5)
        assertEquals(5, stream.read(header))
        assertEquals("%PDF-", String(header, Charsets.US_ASCII))
      } ?: fail("FileProvider non ha aperto lo stream PDF")

      // 3) Verifica PNG pagina in chiaro
      val pngBmp = requireNotNull(BitmapFactory.decodeFile(pngShare.file.absolutePath))
      try {
        assertEquals(Color.WHITE, pngBmp.getPixel(2, 2))
      } finally {
        pngBmp.recycle()
      }
    } finally {
      pdfShare.file.delete()
      pngShare.file.delete()
    }
  }
}

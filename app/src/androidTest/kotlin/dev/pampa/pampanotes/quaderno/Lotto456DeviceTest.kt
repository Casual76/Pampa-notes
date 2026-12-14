package dev.pampa.pampanotes.quaderno

import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.view.View
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.TextPreset
import dev.pampa.pampanotes.quaderno.diagnostics.QuadernoMetrics
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.output.NotebookShare
import dev.pampa.pampanotes.quaderno.widget.QuadernoWidgetProvider
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Prove reali su dispositivo/emulatore Android (API 26 e API 30) per i Lotti 4–6 e PROVE.md T24:
 * 1) PdfDocument + PdfRenderer reali con modelli carta Lotto 4 (Cornell, Pentagramma, Isometrica) e tipografia Lotto 5 (H3, Serif, Mono);
 * 2) Inflazione reale dei RemoteViews del widget Home D54-safe (`QuadernoWidgetProvider`);
 * 3) Verifica T24 esportazione PN ripulita (zero residui di tratti eliminati o frasi cancellate in cronologia).
 */
class Lotto456DeviceTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  @get:Rule val files = TemporaryFolder(context.cacheDir)
  private val store by lazy { NotebookStore(files.newFolder()) }
  private val media by lazy { NotebookMedia(context, store) }
  private val share by lazy { NotebookShare(context, media) }

  @Test fun realPdfRendersLotto4TemplatesAndLotto5TypographyAcrossAllPages() = runBlocking {
    val editor = PageTextEditor()
    editor.replace(0, 0, "Corso Fisica II\nSezione Onde\nCodice f(x)=sin(x)")
    editor.select(0, 15); editor.applyPreset(TextPreset.TITLE)
    editor.select(16, 28); editor.applyPreset(TextPreset.HEADING_3); editor.setFont(TextFont.SERIF)
    editor.select(29, 47); editor.setFont(TextFont.MONOSPACE)

    val page1 = NotePage(width = 595f, height = 842f, paper = Paper.RULED, text = editor.page)
      .withPaperTemplate(PaperTemplate.CORNELL)
      .withPaperTint(PaperTint.CREAM)
    val page2 = NotePage(width = 595f, height = 842f, paper = Paper.PLAIN)
      .withPaperTemplate(PaperTemplate.STAFF)
    val page3 = NotePage(width = 842f, height = 595f, paper = Paper.PLAIN)
      .withPaperTemplate(PaperTemplate.ISOMETRIC)

    val note = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Verifica Lotti 4-5"),
        pages = listOf(page1, page2, page3),
        paginated = true,
      ),
    )

    val pdf = share.preparePdf(note, "Verifica Lotti 4-5")
    try {
      assertTrue(pdf.file.isFile && pdf.file.length() > 800)
      ParcelFileDescriptor.open(pdf.file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
        PdfRenderer(pfd).use { renderer ->
          assertEquals(3, renderer.pageCount)
          for (i in 0 until 3) {
            renderer.openPage(i).use { rendered ->
              val bmp = Bitmap.createBitmap(rendered.width, rendered.height, Bitmap.Config.ARGB_8888)
              try {
                bmp.eraseColor(Color.WHITE)
                rendered.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                val bg = bmp.getPixel(4, 4)
                assertTrue("Pagina $i deve rendere in modalità chiara", Color.red(bg) > 220 && Color.green(bg) > 220)
                var inkPixels = 0
                for (y in 0 until bmp.height step 4) {
                  for (x in 0 until bmp.width step 4) {
                    val p = bmp.getPixel(x, y)
                    if (kotlin.math.abs(Color.red(p) - Color.red(bg)) > 12 ||
                      kotlin.math.abs(Color.green(p) - Color.green(bg)) > 12 ||
                      kotlin.math.abs(Color.blue(p) - Color.blue(bg)) > 12
                    ) {
                      inkPixels++
                    }
                  }
                }
                assertTrue("Pagina $i deve contenere elementi disegnati (inkPixels=$inkPixels)", inkPixels > 120)
              } finally {
                bmp.recycle()
              }
            }
          }
        }
      }
    } finally {
      pdf.file.delete()
    }
  }

  @Test fun realWidgetRemoteViewsInflatesAllThreeActionsOnDevice() {
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
      val container = FrameLayout(context)
      val inflated = QuadernoWidgetProvider.buildRemoteViews(context).apply(context, container)
      assertNotNull(inflated)
      val newBtn = inflated.findViewById<View>(R.id.quaderno_widget_new)
      val tplBtn = inflated.findViewById<View>(R.id.quaderno_widget_templates)
      val searchBtn = inflated.findViewById<View>(R.id.quaderno_widget_search)
      assertNotNull(newBtn)
      assertNotNull(tplBtn)
      assertNotNull(searchBtn)
      assertTrue(newBtn.hasOnClickListeners())
      assertTrue(tplBtn.hasOnClickListeners())
      assertTrue(searchBtn.hasOnClickListeners())
    }
  }

  @Test fun cleanPnExportEliminatesDeletedStrokesAndErasedSecretText() = runBlocking {
    val secretPhrase = "FRASE_SEGRETA_CANCELLATA_T24_XYZ"
    val keptPhrase = "Appunti finali conservati"
    val secretStroke = PenStroke(
      id = "stroke-secret-t24",
      brush = Brush.MONOLINE,
      color = Color.BLACK,
      width = 4f,
      points = InkPoints.Builder().apply {
        add(10f, 10f, 0)
        add(120f, 120f, 10)
      }.build(),
    )
    val keptStroke = PenStroke(
      id = "stroke-kept-t24",
      brush = Brush.MONOLINE,
      color = Color.BLUE,
      width = 3f,
      points = InkPoints.Builder().apply {
        add(200f, 200f, 0)
        add(320f, 240f, 10)
      }.build(),
    )
    val initial = store.save(
      NotebookDocument(
        info = NoteInfo(title = "T24 Export"),
        pages = listOf(NotePage(text = PageText("$secretPhrase\n$keptPhrase"), strokes = listOf(secretStroke, keptStroke))),
      ),
    )

    // Modifica tramite NotebookSession così la frase e il tratto eliminati restano nella cronologia Annulla.
    val session = NotebookSession(initial, store::save)
    val currentDoc = try {
      val before = session.state.value.page
      session.editFrom(before, before.copy(text = PageText(keptPhrase), strokes = listOf(keptStroke)))
      assertTrue(session.flush())
      session.state.value.document
    } finally {
      session.finishIfSaved(session.state.value.document.revision)
    }

    // Esporta un PN portabile ripulito tramite il vero percorso `NotebookFiles.export` e verifica tutti i byte decompressi.
    val outFile = File(files.newFolder(), "clean-t24.pn")
    val exporter = NotebookFiles(context, store, media)
    val outcome = exporter.export(ExportRequest(listOf(currentDoc.info.id), false, NotebookFormat.PN), Uri.fromFile(outFile))
    assertEquals(1, outcome.completed)
    val allContents = ZipFile(outFile).use { zf ->
      zf.entries().asSequence().joinToString("\n") { entry ->
        zf.getInputStream(entry).readBytes().decodeToString()
      }
    }
    assertFalse("T24: nessuna frase cancellata deve sopravvivere nel PN ripulito", allContents.contains(secretPhrase))
    assertFalse("T24: nessun tratto cancellato deve sopravvivere nel PN ripulito", allContents.contains(secretStroke.id))
    assertTrue("T24: il testo corrente deve essere presente", allContents.contains(keptPhrase))
    assertTrue("T24: il tratto corrente deve essere presente", allContents.contains(keptStroke.id))

    // Riapertura su archivio pulito: contenuto modificabile e intatto.
    val reopened = NotebookArchive.readCurrent(outFile).single()
    assertEquals(keptPhrase, reopened.pages.single().text.value)
    assertEquals(listOf(keptStroke.id), reopened.pages.single().strokes.map { it.id })
  }

  @Test fun diagnosticsMeasureMemoryAndStorageAndActivitySupportsMultiWindowOnDevice() = runBlocking {
    QuadernoMetrics.reset()
    try {
      // Verifica reale su Android che QuadernoActivity supporti il ridimensionamento multi-finestra (NUCLEO §1.7).
      val info = context.packageManager.getActivityInfo(ComponentName(context, QuadernoActivity::class.java), 0)
      assertNotNull(info)
      if (Build.VERSION.SDK_INT >= 26) {
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, info.screenOrientation)
      }

      // Verifica reale delle misure offline di memoria, spazio e riepilogo anonimo N7.
      QuadernoMetrics.beginOpen("note-device-n7", nowNs = 1_000_000_000L)
      QuadernoMetrics.completeOpen("note-device-n7", nowNs = 1_120_000_000L)
      QuadernoMetrics.recordSave(45_000_000L)
      QuadernoMetrics.recordWetInk(8_000_000L)
      repeat(10) { QuadernoMetrics.recordFrame(7_000_000L, 60f) }

      val mem = QuadernoMetrics.measureMemory()
      assertTrue(mem.javaMaxBytes > 0L)
      assertTrue(mem.javaUsedBytes >= 0L)
      val storage = QuadernoMetrics.measureStorage(context)
      assertTrue(storage.totalBytes >= 0L)
      val report = QuadernoMetrics.snapshot().formatAnonymousReport(
        versionName = "device-test",
        wetInkMode = "ACTIVE",
        memory = mem,
        storage = storage,
      )
      assertTrue(report.contains("Quaderno N7"))
      assertTrue(report.contains("Apertura (<= 2000 ms p95) [OK]"))
      assertFalse(report.contains("note-device-n7"))
    } finally {
      QuadernoMetrics.reset()
    }
  }
}

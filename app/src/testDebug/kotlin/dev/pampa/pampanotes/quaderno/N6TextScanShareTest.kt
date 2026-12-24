package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.scan.FluidScanResult
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.word.NotebookWord
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.quaderno.media.QuadernoScanFormat
import dev.pampa.pampanotes.quaderno.output.NotebookPrint
import dev.pampa.pampanotes.quaderno.output.NotebookShare
import dev.pampa.pampanotes.quaderno.output.PrintText
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import dev.pampa.pampanotes.quaderno.text.paperLayout
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "it-w1040dp-h800dp-xhdpi")
class N6TextScanShareTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val context: Context get() = app

  @Before fun setUp() {
    resetFileProviderCache()
  }

  @After fun tearDown() {
    InkClipboard.clear(app)
    runBlocking { context.libraryPreferences.updateData { LibraryPreferences() } }
    for (name in listOf("quaderno.device", "quaderno.reading", "quaderno.ink", "quaderno.listening")) {
      app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
    }
    File(app.noBackupFilesDir, "quaderno-search").deleteRecursively()
    NotebookShare.shareDir(app).deleteRecursively()
    resetFileProviderCache()
  }

  private fun resetFileProviderCache() {
    // Robolectric crea un nuovo cacheDir per ogni test, ma FileProvider.sCache resta statico nel sandbox.
    runCatching {
      val cache = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
      cache.isAccessible = true
      (cache.get(null) as? MutableMap<*, *>)?.clear()
    }
  }

  private fun newModel(
    saved: SavedStateHandle = SavedStateHandle(),
    printWriter: (suspend (NotebookDocument, File) -> Unit)? = null,
  ): QuadernoViewModel {
    lateinit var vm: QuadernoViewModel
    rule.runOnUiThread { vm = QuadernoViewModel(app, saved, printWriter = printWriter) }
    return vm
  }

  private fun awaitIdle(model: QuadernoViewModel) {
    rule.waitUntil(10_000L) {
      ShadowLooper.idleMainLooper()
      !model.busy && model.session?.state?.value?.save != SaveState.SAVING
    }
    rule.waitForIdle()
  }

  private fun writeJpeg(name: String, width: Int = 240, height: Int = 320, color: Int = Color.rgb(40, 120, 200)): File {
    val file = File(app.cacheDir, name)
    val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    bmp.eraseColor(color)
    file.outputStream().use { out ->
      assertTrue(bmp.compress(Bitmap.CompressFormat.JPEG, 90, out))
    }
    bmp.recycle()
    return file
  }

  @Test fun pastedUrlOpensWithSingleTapAndRejectsUnsafeSchemes() {
    val raw = "Apri https://esempio.it/lezioni poi javascript:alert(1) e file:///etc/passwd"
    val page = NotePage(text = PageText(raw))
    val printed = PrintText(context, page, dark = false)
    val measuredLayout = page.text.paperLayout(context, page.width, dark = false)

    // Verifica hit-testing su PrintText (usato anche in sola lettura e pagine non attive)
    val urlStart = raw.indexOf("https://")
    val urlMid = urlStart + 10
    val line = measuredLayout.getLineForOffset(urlMid)
    val x = NotebookTextView.MARGIN + measuredLayout.getPrimaryHorizontal(urlMid)
    val y = NotebookTextView.MARGIN + (measuredLayout.getLineTop(line) + measuredLayout.getLineBottom(line)) / 2f
    assertEquals("https://esempio.it/lezioni", printed.linkAt(x, y))

    // Gli schemi pericolosi non producono alcun link cliccabile
    val jsMid = raw.indexOf("javascript:") + 4
    val jsLine = measuredLayout.getLineForOffset(jsMid)
    val jsX = NotebookTextView.MARGIN + measuredLayout.getPrimaryHorizontal(jsMid)
    val jsY = NotebookTextView.MARGIN + (measuredLayout.getLineTop(jsLine) + measuredLayout.getLineBottom(jsLine)) / 2f
    assertNull(printed.linkAt(jsX, jsY))

    val fileMid = raw.indexOf("file:///") + 4
    val fileLine = measuredLayout.getLineForOffset(fileMid)
    val fileX = NotebookTextView.MARGIN + measuredLayout.getPrimaryHorizontal(fileMid)
    val fileY = NotebookTextView.MARGIN + (measuredLayout.getLineTop(fileLine) + measuredLayout.getLineBottom(fileLine)) / 2f
    assertNull(printed.linkAt(fileX, fileY))

    // Verifica apertura con un singolo tocco su NotebookTextView
    var opened: String? = null
    rule.runOnUiThread {
      val view = NotebookTextView(context)
      view.layoutParams = ViewGroup.LayoutParams(page.width.toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
      view.onOpenLink = { opened = it }
      view.bind(page.text, dark = false)
      val wSpec = android.view.View.MeasureSpec.makeMeasureSpec(page.width.toInt(), android.view.View.MeasureSpec.EXACTLY)
      val hSpec = android.view.View.MeasureSpec.makeMeasureSpec(page.height.toInt(), android.view.View.MeasureSpec.AT_MOST)
      view.measure(wSpec, hSpec)
      view.layout(0, 0, page.width.toInt(), view.measuredHeight.coerceAtLeast(200))

      val layout = requireNotNull(view.layout)
      val vLine = layout.getLineForOffset(urlMid)
      val tapX = view.totalPaddingLeft + layout.getPrimaryHorizontal(urlMid)
      val tapY = view.totalPaddingTop + (layout.getLineTop(vLine) + layout.getLineBottom(vLine)) / 2f
      assertEquals("https://esempio.it/lezioni", view.linkAt(SheetPoint(tapX.toDouble(), tapY.toDouble())))

      val down = MotionEvent.obtain(100L, 100L, MotionEvent.ACTION_DOWN, tapX, tapY, 0)
      val up = MotionEvent.obtain(100L, 140L, MotionEvent.ACTION_UP, tapX, tapY, 0)
      view.onTouchEvent(down)
      view.onTouchEvent(up)
      down.recycle()
      up.recycle()
    }
    assertEquals("https://esempio.it/lezioni", opened)
  }

  @Test fun table3x4CreatedInEditorSurvivesReopenPrintsToPdfAndExportsToWord() {
    val model = newModel()
    awaitIdle(model)
    val created = model.store.save(
      NotebookDocument(
        info = NoteInfo(folderId = NoteInfo.ROOT, title = "Tabella Orari"),
        pages = listOf(NotePage(text = PageText("Orario lezioni"))),
        paginated = true,
      ),
    )

    rule.setContent { QuadernoApp(model) }
    rule.runOnUiThread { model.open(created.info.id) }
    awaitIdle(model)

    // Inserisce una tabella 3×4 dal menu Inserisci -> Tabella
    rule.onNodeWithContentDescription(context.getString(R.string.qn_insert)).performClick()
    rule.waitForIdle()
    rule.onNodeWithText(context.getString(R.string.qn6_table_insert)).performClick()
    rule.waitForIdle()
    // Il preset predefinito è 3×4; clicca Inserisci tabella
    rule.onNodeWithText(context.getString(R.string.qn6_table_insert_action)).performClick()
    awaitIdle(model)

    // Si apre subito il foglio di modifica: compila la cella (1,1) e applica
    val cell11 = context.getString(R.string.qn6_table_cell_label, 1, 1)
    rule.onNode(hasSetTextAction() and hasText(cell11)).performTextInput("Materia")
    rule.onNodeWithText(context.getString(R.string.qn_apply)).performClick()
    awaitIdle(model)

    // Chiude e riapre: la tabella 3×4 e il testo cella sopravvivono
    rule.runOnUiThread { model.close() }
    awaitIdle(model)
    val reloaded = model.store.load(created.info.id)
    assertEquals(1, reloaded.pages.single().text.tables.size)
    val table = reloaded.pages.single().text.tables.single()
    assertEquals(3, table.rows.size)
    assertEquals(4, table.columnCount)
    assertEquals("Materia", table.rows[0][0])

    // B1 · Verifica rendering REALE di una pagina con SOLA tabella 3×4 (nessun testo normale sopra!):
    // se clipPhotoSpaces non fosse isolato, tutta la tabella sarebbe ritagliata via (0 pixel scuri).
    val tableOnly = reloaded.copy(
      pages = listOf(
        NotePage(
          text = PageText(
            value = "\n",
            tables = listOf(table.copy(offset = 0)),
          ),
        ),
      ),
    )
    val pngOut = ByteArrayOutputStream()
    runBlocking { NotebookPrint(context, model.media).writePageImage(tableOnly, 0, pngOut) }
    val pageBmp = requireNotNull(BitmapFactory.decodeByteArray(pngOut.toByteArray(), 0, pngOut.size()))
    try {
      assertEquals("Sfondo stampa in chiaro atteso", Color.WHITE, pageBmp.getPixel(4, 4))
      var darkPixels = 0
      for (y in 0 until pageBmp.height step 4) {
        for (x in 0 until pageBmp.width step 4) {
          val p = pageBmp.getPixel(x, y)
          if (Color.red(p) < 245 || Color.green(p) < 245 || Color.blue(p) < 245) darkPixels++
        }
      }
      assertTrue("B1: la tabella sola su pagina DEVE essere disegnata (non ritagliata da clipPhotoSpaces), trovati=$darkPixels", darkPixels > 200)
    } finally {
      pageBmp.recycle()
    }

    // Verifica esportazione Word (.docx) con <w:tbl> 3×4 e testo "Materia"
    val docxOut = ByteArrayOutputStream()
    NotebookWord.write(reloaded, docxOut) { _, _, _, _ -> }
    var docXml = ""
    ZipInputStream(ByteArrayInputStream(docxOut.toByteArray())).use { zip ->
      while (true) {
        val entry = zip.nextEntry ?: break
        if (entry.name == "word/document.xml") {
          docXml = zip.bufferedReader().readText()
          break
        }
      }
    }
    assertTrue("Deve contenere <w:tbl>", docXml.contains("<w:tbl>"))
    assertEquals(3, "<w:tr>".toRegex().findAll(docXml).count())
    assertEquals(12, "<w:tc>".toRegex().findAll(docXml).count())
    assertTrue("Deve contenere il testo della cella", docXml.contains("Materia"))
  }

  /** Lotto BP · At the end of the longest sheet there is, three scans are still one below the other, and go away together. */
  @Test fun scansAtTheVeryEndGoUpTogether() {
    val model = newModel()
    awaitIdle(model)
    val note = model.store.save(NotebookDocument(info = NoteInfo(title = "Lunghissima"), pages = listOf(NotePage(height = 10_000_000f)),
      paginated = false))
    rule.runOnUiThread { model.open(note.info.id) }
    awaitIdle(model)
    val scans = List(3) { writeJpeg("n6-end-$it.jpg", 864, 744 - it) }
    try {
      rule.runOnUiThread {
        model.startScanInEditor(SheetPoint(540.0, 9_999_600.0))
        model.applyScanResult(FluidScanResult(pdf = null, images = emptyList(), pageCount = 3, title = "Lavagna", pdfFile = null,
          imageFiles = scans), QuadernoScanFormat.PHOTOS)
      }
      awaitIdle(model)
      val images = model.session!!.state.value.page.images
      assertEquals(3, images.size)
      for ((above, below) in images.zipWithNext()) assertTrue("$images", below.top >= above.top + above.height)
      assertTrue(images.last().let { it.top + it.height } <= 10_000_000f)
      rule.runOnUiThread { model.session!!.undo() }
      assertTrue(model.session!!.state.value.page.images.isEmpty())
    } finally { scans.forEach { it.delete() } }
  }

  @Test fun scannedPageEntersAtChosenPointAndFolderScanCreatesNote() {
    val model = newModel()
    awaitIdle(model)
    val note = model.store.save(
      NotebookDocument(
        info = NoteInfo(folderId = NoteInfo.ROOT, title = "Quaderno Scanner"),
        pages = listOf(NotePage()),
        paginated = false,
      ),
    )

    rule.runOnUiThread { model.open(note.info.id) }
    awaitIdle(model)

    val scan1 = writeJpeg("n6-scan-1.jpg", 320, 200)
    val scan2 = writeJpeg("n6-scan-2.jpg", 320, 200)
    try {
      // 1 pagina scansionata nella nota aperta nel punto scelto (500, 620) + verifica H2 pulizia scanner
      val fluidScanDir = File(app.cacheDir, "fluid-scan").apply { mkdirs() }
      val leftover = File(fluidScanDir, "scan-temp.jpg").apply { writeBytes(scan1.readBytes()) }
      assertTrue(leftover.isFile)
      var cleared = false
      val chosenPoint = SheetPoint(500.0, 620.0)
      rule.runOnUiThread {
        model.startScanInEditor(chosenPoint)
        model.applyScanResult(
          FluidScanResult(
            pdf = null,
            images = emptyList(),
            pageCount = 1,
            title = "Scansione Lavagna",
            pdfFile = null,
            imageFiles = listOf(scan1),
          ),
          QuadernoScanFormat.PHOTOS,
          onClearScanner = { cleared = true },
        )
      }
      awaitIdle(model)

      assertTrue("H2: lo scanner deve essere pulito dopo lo staging", cleared)
      assertFalse("H2: i file temporanei di fluid-scan devono essere eliminati", leftover.exists())
      assertNull(model.scanTarget)
      val updated = model.store.load(note.info.id)
      assertEquals(1, updated.pages.single().images.size)
      val placed = updated.pages.single().images.single()
      val placedCenterX = placed.left + placed.width / 2f
      val placedCenterY = placed.top + placed.height / 2f
      assertEquals(chosenPoint.x.toFloat(), placedCenterX, 4f)
      assertEquals(chosenPoint.y.toFloat(), placedCenterY, 4f)

      // Chiude la nota e testa scansione da cartella con 2 pagine come foto -> nuova nota
      rule.runOnUiThread { model.close() }
      awaitIdle(model)
      rule.runOnUiThread {
        model.startScanInFolder(NoteInfo.ROOT)
        model.applyScanResult(
          FluidScanResult(
            pdf = null,
            images = emptyList(),
            pageCount = 2,
            title = "Dispensa Due Pagine",
            pdfFile = null,
            imageFiles = listOf(scan1, scan2),
          ),
          QuadernoScanFormat.PHOTOS,
        )
      }
      awaitIdle(model)

      val openedSession = requireNotNull(model.session)
      val createdFromScan = model.store.load(openedSession.noteId)
      assertEquals("Dispensa Due Pagine", createdFromScan.info.title)
      assertEquals(2, createdFromScan.pages.single().images.size)
    } finally {
      scan1.delete()
      scan2.delete()
    }
  }

  @Test fun shareFromDarkViewExportsLightPdfLightPagePngSelectionPngAndBlocksLockedNotes() {
    var printedNote: NotebookDocument? = null
    val model = newModel(
      printWriter = { doc, file ->
        printedNote = doc
        file.writeBytes("%PDF-1.4\n%QuadernoN6Test\n".toByteArray(Charsets.US_ASCII))
      },
    )
    awaitIdle(model)
    // Attiva esplicitamente il tema scuro per verificare l'uscita in chiaro (N6)
    model.device.chooseTheme(ThemeChoice.DARK)

    val textEditor = PageTextEditor(PageText("Appunti https://pampa.dev"))
    textEditor.select(textEditor.page.value.length, textEditor.page.value.length)
    val tbl = textEditor.insertTable(2, 2, headerRow = true)
    textEditor.updateTable(tbl.id, listOf(listOf("Col A", "Col B"), listOf("1", "2")), headerRow = true)
    val page = NotePage(
      text = textEditor.page,
      strokes = listOf(
        PenStroke(
          brush = Brush.FOUNTAIN,
          color = Color.BLACK,
          width = 4f,
          points = InkPoints.Builder().apply {
            add(100f, 300f, 0, 0.5f)
            add(260f, 360f, 50, 0.5f)
          }.build(),
        ),
      ),
    )
    val openNote = model.store.save(
      NotebookDocument(
        info = NoteInfo(folderId = NoteInfo.ROOT, title = "Lezione Scura"),
        pages = listOf(page),
        paginated = true,
      ),
    )
    val lockedNote = model.store.save(
      NotebookDocument(
        info = NoteInfo(folderId = NoteInfo.ROOT, title = "Segreta", locked = true),
        pages = listOf(NotePage(text = PageText("Riservato"))),
        paginated = true,
      ),
    )

    val capturedIntents = mutableListOf<Intent>()
    rule.setContent {
      QuadernoApp(
        model = model,
        onShareIntent = { capturedIntents += it },
      )
    }

    // 1) Condivisione PDF dalla biblioteca su nota bloccata -> RIFIUTATA (D54)
    rule.runOnUiThread { model.shareNotePdf(lockedNote.info.id) }
    awaitIdle(model)
    assertTrue("Nessun intent deve partire per una nota bloccata", capturedIntents.isEmpty())
    assertEquals(context.getString(R.string.qlock_action_blocked), model.message)
    rule.runOnUiThread { model.dismissMessage() }
    rule.waitForIdle()

    // 2) Apre la nota in vista scura e condivide il PDF
    rule.runOnUiThread { model.open(openNote.info.id) }
    awaitIdle(model)

    rule.runOnUiThread { model.shareActivePdf() }
    awaitIdle(model)
    assertEquals(1, capturedIntents.size)
    val pdfSend = unwrapChooser(capturedIntents[0])
    assertEquals(Intent.ACTION_SEND, pdfSend.action)
    assertEquals("application/pdf", pdfSend.type)
    assertTrue((pdfSend.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
    val pdfUri = extractStreamUri(pdfSend)
    assertNotNull(pdfUri)
    assertEquals("${app.packageName}.fileprovider", pdfUri!!.authority)
    val pdfShareFiles = NotebookShare.shareDir(app).listFiles()?.filter { it.extension == "pdf" }.orEmpty()
    assertEquals(1, pdfShareFiles.size)
    val pdfHead = pdfShareFiles.single().readBytes().copyOf(5)
    assertEquals("%PDF-", String(pdfHead, Charsets.US_ASCII))
    assertEquals(openNote.info.id, printedNote?.info?.id)

    // 3) Condivide la pagina corrente come PNG -> fondo BIANCO (modalità chiara anche da vista scura!)
    rule.runOnUiThread { model.shareActivePage() }
    awaitIdle(model)
    assertEquals(2, capturedIntents.size)
    val pageSend = unwrapChooser(capturedIntents[1])
    assertEquals(Intent.ACTION_SEND, pageSend.action)
    assertEquals("image/png", pageSend.type)
    val pagePng = NotebookShare.shareDir(app).listFiles()
      ?.filter { it.name.contains("-p1-") && it.extension == "png" }
      .orEmpty()
    assertEquals(1, pagePng.size)
    val pageBmp = requireNotNull(BitmapFactory.decodeFile(pagePng.single().absolutePath))
    assertEquals("La pagina condivisa da tema scuro deve avere carta bianca", Color.WHITE, pageBmp.getPixel(4, 4))
    pageBmp.recycle()

    // 4) Condivide una selezione come PNG -> fondo BIANCO
    rule.runOnUiThread {
      model.shareSelection {
        Bitmap.createBitmap(80, 60, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
      }
    }
    awaitIdle(model)
    assertEquals(3, capturedIntents.size)
    val selSend = unwrapChooser(capturedIntents[2])
    assertEquals("image/png", selSend.type)
    val selPng = NotebookShare.shareDir(app).listFiles()
      ?.filter { it.name.contains("-sel-") && it.extension == "png" }
      .orEmpty()
    assertEquals(1, selPng.size)
    val selBmp = requireNotNull(BitmapFactory.decodeFile(selPng.single().absolutePath))
    assertEquals(Color.WHITE, selBmp.getPixel(2, 2))
    selBmp.recycle()

    // 5) Blocca la nota aperta (D54): verifica H1 pulizia immediata di `quaderno-share/` + blocco di TUTTI i percorsi
    val alwaysAllow = NoteAuthenticator { _, _ -> NoteAuthOutcome.SUCCESS }
    rule.runOnUiThread { model.toggleActiveNoteLock(alwaysAllow) }
    awaitIdle(model)
    rule.waitUntil(5_000L) {
      NotebookShare.shareDir(app).listFiles().isNullOrEmpty()
    }
    assertTrue("H1: bloccare la nota deve svuotare subito cacheDir/quaderno-share/", NotebookShare.shareDir(app).listFiles().isNullOrEmpty())
    rule.runOnUiThread { model.dismissMessage() }
    rule.waitForIdle()

    rule.runOnUiThread { model.shareActivePdf() }
    awaitIdle(model)
    assertEquals(3, capturedIntents.size)
    assertEquals(context.getString(R.string.qlock_action_blocked), model.message)
    rule.runOnUiThread { model.dismissMessage() }

    rule.runOnUiThread { model.shareActivePage() }
    awaitIdle(model)
    assertEquals(3, capturedIntents.size)
    assertEquals(context.getString(R.string.qlock_action_blocked), model.message)
    rule.runOnUiThread { model.dismissMessage() }

    rule.runOnUiThread {
      model.shareSelection { Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888) }
    }
    awaitIdle(model)
    assertEquals(3, capturedIntents.size)
    assertEquals(context.getString(R.string.qlock_action_blocked), model.message)
  }

  @Suppress("DEPRECATION")
  private fun unwrapChooser(chooser: Intent): Intent {
    assertEquals(Intent.ACTION_CHOOSER, chooser.action)
    val inner = if (Build.VERSION.SDK_INT >= 33) {
      chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
    } else {
      chooser.getParcelableExtra(Intent.EXTRA_INTENT)
    }
    return requireNotNull(inner)
  }

  @Suppress("DEPRECATION")
  private fun extractStreamUri(send: Intent): Uri? = if (Build.VERSION.SDK_INT >= 33) {
    send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
  } else {
    send.getParcelableExtra(Intent.EXTRA_STREAM)
  }
}

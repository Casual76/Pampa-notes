package dev.pampa.pampanotes.core.quaderno.model

import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive

/**
 * NUCLEO §5.1 · Tipi di documento del contenitore PN v2.
 * Questa versione apre e modifica solo [NOTE]; i tipi futuri ([SHEET], [SLIDES] o qualunque identificativo futuro
 * valido) vengono conservati nel catalogo e su disco senza essere mai rifiutati né riscritti.
 */
object DocumentKind {
  const val NOTE = "note"
  const val SHEET = "sheet"
  const val SLIDES = "slides"

  private val PATTERN = Regex("[a-z][a-z0-9_-]{0,31}")

  fun isValid(kind: String): Boolean = kind.matches(PATTERN)

  fun isSupported(kind: String): Boolean = DocumentRegistry.isSupported(kind)

  fun isKnown(kind: String): Boolean = kind == NOTE || kind == SHEET || kind == SLIDES
}

/**
 * NUCLEO §5.3 / §5.5 · Contratto descrittivo per tipo di documento: versione dello schema, capacità di modifica,
 * anteprima, ricerca, Aria, audio e formati di esportazione.
 */
data class DocumentTypeSpec(
  val kind: String,
  val schemaVersion: Int,
  val canEdit: Boolean,
  val canRenderThumbnail: Boolean,
  val canSearch: Boolean,
  val canUseAria: Boolean,
  val canRecordAudio: Boolean,
  val exportFormats: Set<String>,
)

/** Registro dei tipi di documento supportati da questa versione dell'app. */
object DocumentRegistry {
  val Note = DocumentTypeSpec(
    kind = DocumentKind.NOTE,
    schemaVersion = NotebookArchive.VERSION,
    canEdit = true,
    canRenderThumbnail = true,
    canSearch = true,
    canUseAria = true,
    canRecordAudio = true,
    exportFormats = setOf("pn", "pdf", "docx"),
  )

  private val specs: Map<String, DocumentTypeSpec> = mapOf(DocumentKind.NOTE to Note)

  fun specOf(kind: String): DocumentTypeSpec? = specs[kind]

  fun isSupported(kind: String, containerVersion: Int = NotebookArchive.VERSION): Boolean {
    val spec = specs[kind] ?: return false
    return containerVersion == spec.schemaVersion && spec.canEdit
  }
}

/**
 * NUCLEO §5.2 · Livello di oggetti della pagina con ordine esplicito ed estendibile.
 * L'editor di note continua a creare solo tratti e immagini (D05), ma il modello espone un contratto ordinato pronto
 * ad accogliere oggetti futuri (forme, riquadri di diapositiva) senza riscrivere il contenitore.
 */
enum class PageObjectLayer {
  BACKGROUND,
  IMAGE,
  INK_BEHIND_TEXT,
  INK_FOREGROUND,
}

sealed interface PageObject {
  val id: String
  val layer: PageObjectLayer

  data class Image(val image: PageImage) : PageObject {
    override val id: String get() = image.id
    override val layer: PageObjectLayer get() = PageObjectLayer.IMAGE
  }

  data class Stroke(val stroke: PenStroke) : PageObject {
    override val id: String get() = stroke.id
    override val layer: PageObjectLayer
      get() = if (stroke.brush == Brush.TAPE) PageObjectLayer.INK_FOREGROUND else PageObjectLayer.INK_BEHIND_TEXT
  }
}

/** Tutti gli oggetti posizionati sulla pagina nell'ordine di disegno canonico. */
fun NotePage.orderedObjects(): List<PageObject> {
  val result = ArrayList<PageObject>(images.size + strokes.size)
  for (image in images) result += PageObject.Image(image)
  for (stroke in strokes) {
    if (stroke.brush != Brush.TAPE) result += PageObject.Stroke(stroke)
  }
  for (stroke in strokes) {
    if (stroke.brush == Brush.TAPE) result += PageObject.Stroke(stroke)
  }
  return result
}

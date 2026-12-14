package dev.pampa.pampanotes.quaderno.library

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.vector.ImageVector
import dev.antigravity.fluidengine.ui.fluid.icons.Description
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Slideshow
import dev.antigravity.fluidengine.ui.fluid.icons.TableChart
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.DocumentKind
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo

/**
 * D48, D55, NUCLEO §5.1 · Un tipo di documento che la biblioteca sa mostrare. Le cartelle sono le stesse per tutti i
 * tipi: il tipo filtra i documenti del catalogo per [NoteInfo.kind] e sceglie cosa crea il «+».
 *
 * @param accepts quali documenti del catalogo appartengono a questo tipo. I tipi sconosciuti futuri restano visibili in
 *   [DocumentTypes.Documents] così nessun documento sparisce mai dalla biblioteca.
 * @param creates se il «+» crea davvero un documento di questo tipo.
 */
internal data class DocumentType(
  val key: String,
  @param:StringRes val label: Int,
  val icon: ImageVector,
  val creates: Boolean,
  val accepts: (NoteInfo) -> Boolean,
)

internal object DocumentTypes {
  val Documents = DocumentType("documents", R.string.qnav_type_documents, FluidIcons.Description, creates = true) {
    it.kind == DocumentKind.NOTE || !DocumentKind.isKnown(it.kind)
  }
  val Sheets = DocumentType("sheets", R.string.qnav_type_sheets, FluidIcons.TableChart, creates = false) {
    it.kind == DocumentKind.SHEET
  }
  val Slides = DocumentType("slides", R.string.qnav_type_slides, FluidIcons.Slideshow, creates = false) {
    it.kind == DocumentKind.SLIDES
  }

  /**
   * I tipi che la biblioteca offre. La pillola in basso compare solo con più di uno: [preview] (Impostazioni →
   * Anteprima) aggiunge fogli e presentazioni, e la presenza in catalogo di un documento `sheet` o `slides` rende
   * automaticamente visibile la relativa scheda senza dover attivare l'anteprima.
   */
  fun available(preview: Boolean = false, notes: Collection<NoteInfo> = emptyList()): List<DocumentType> {
    val showSheets = preview || notes.any { it.kind == DocumentKind.SHEET }
    val showSlides = preview || notes.any { it.kind == DocumentKind.SLIDES }
    return buildList {
      add(Documents)
      if (showSheets) add(Sheets)
      if (showSlides) add(Slides)
    }
  }

  /** Aggiunge automaticamente Fogli/Presentazioni solo per i documenti in cartelle classificate (mai nascoste). */
  fun withPresent(base: List<DocumentType>, classifiedNotes: Collection<NoteInfo>): List<DocumentType> {
    val presentKeys = base.mapTo(hashSetOf()) { it.key }
    val needSheets = Sheets.key !in presentKeys && classifiedNotes.any { it.kind == DocumentKind.SHEET }
    val needSlides = Slides.key !in presentKeys && classifiedNotes.any { it.kind == DocumentKind.SLIDES }
    if (!needSheets && !needSlides) return base
    return buildList(base.size + 2) {
      addAll(base)
      if (needSheets) add(Sheets)
      if (needSlides) add(Slides)
    }
  }

  fun pick(types: List<DocumentType>, key: String?): DocumentType =
    types.firstOrNull { it.key == key } ?: types.first()
}

package dev.pampa.pampanotes.quaderno.library

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.vector.ImageVector
import dev.antigravity.fluidengine.ui.fluid.icons.Description
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.TableChart
import dev.antigravity.fluidengine.ui.fluid.icons.Slideshow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo

/**
 * D48, D55 · Un tipo di documento che la biblioteca sa mostrare. Le cartelle sono le stesse per tutti i tipi: il tipo
 * filtra le note e sceglie cosa crea il «+». Aggiungere i fogli o le presentazioni è una voce in [DocumentTypes], non una
 * sezione nuova dell'app.
 *
 * @param accepts quali note del catalogo sono di questo tipo. Oggi il catalogo non ha un tipo (NUCLEO §5.1): tutte le
 *   note sono documenti, e i tipi in anteprima non ne hanno nessuna.
 * @param creates se il «+» crea davvero un documento di questo tipo. Falso: la vista spiega che arriverà più avanti.
 */
internal data class DocumentType(
  val key: String,
  @param:StringRes val label: Int,
  val icon: ImageVector,
  val creates: Boolean,
  val accepts: (NoteInfo) -> Boolean,
)

internal object DocumentTypes {
  val Documents = DocumentType("documents", R.string.qnav_type_documents, FluidIcons.Description, creates = true) { true }
  private val Sheets = DocumentType("sheets", R.string.qnav_type_sheets, FluidIcons.TableChart, creates = false) { false }
  private val Slides = DocumentType("slides", R.string.qnav_type_slides, FluidIcons.Slideshow, creates = false) { false }

  /** I tipi che la biblioteca offre. La pillola in basso compare solo con più di uno; [preview] (Impostazioni →
   * Anteprima) aggiunge fogli e presentazioni vuoti per provare la struttura. */
  fun available(preview: Boolean = false): List<DocumentType> =
    if (preview) listOf(Documents, Sheets, Slides) else listOf(Documents)

  fun pick(types: List<DocumentType>, key: String?): DocumentType =
    types.firstOrNull { it.key == key } ?: types.first()
}

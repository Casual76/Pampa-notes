package dev.pampa.pampanotes.ui.note

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPortal
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPresentation
import dev.antigravity.fluidengine.ui.fluid.FluidPreviewGrid
import dev.antigravity.fluidengine.ui.fluid.FluidPreviewGridSection
import dev.antigravity.fluidengine.ui.fluid.icons.CloudDownload
import dev.antigravity.fluidengine.ui.fluid.icons.Draft
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.rememberFluidPreviewGridState
import dev.antigravity.fluidengine.viewer.FluidViewerFile
import dev.antigravity.fluidengine.viewer.rememberFluidFileThumbnail
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.db.SourceEntity
import dev.pampa.pampanotes.ui.common.PageActions
import dev.pampa.pampanotes.ui.common.SheetBody
import dev.pampa.pampanotes.ui.common.rememberOnceOpened
import java.io.File
import kotlin.math.ceil

/** Wave B · Il tag della griglia delle pagine a mano, per i test. */
const val HANDWRITING_GRID_TAG = "note-handwriting-grid"

/** Wave B · Il tasto «Mostra tutte le N pagine» e la griglia a tutta pagina che apre, per i test. */
const val HANDWRITING_SHOW_ALL_TAG = "note-handwriting-show-all"
const val HANDWRITING_ALL_GRID_TAG = "note-handwriting-all-grid"

/** Le densita' della griglia delle pagine: due colonne di serie (si leggono ancora), tre e quattro col pizzico. */
internal val HandwritingColumns = listOf(2, 3, 4)

/** Una pagina e' un foglio in verticale: la cella e' 3:4, e la miniatura ci sta intera (Fit). */
internal const val HANDWRITING_CELL_ASPECT = 0.75f

/**
 * Wave B · Quante pagine a mano stanno dentro la nota. La griglia nella nota e' alta quanto il suo contenuto, quindi
 * compone **tutte** le sue celle (niente virtualizzazione), e ogni cella chiede una miniatura alla cache di
 * engine-viewer: con un quaderno da 35 pagine la cache si riempiva e le miniature si scacciavano a vicenda. Oltre questo
 * numero, «Mostra tutte le N pagine» apre la griglia a tutta pagina, che scorre da se' e compone solo quello che si vede.
 */
internal const val MAX_INLINE_HANDWRITING_PAGES = 12

/**
 * Wave B · Il margine sotto l'ultima riga: l'altezza in pixel e' gia' per eccesso, ma un arrotondamento della densita'
 * (dp → px → dp) non deve mai tagliare il bordo di una pagina.
 */
internal val HANDWRITING_GRID_SLACK = 3.dp

/** Wave B · Quante delle [count] pagine stanno nella nota (le prime). Pura. */
internal fun handwritingInlineCount(count: Int, max: Int = MAX_INLINE_HANDWRITING_PAGES): Int =
  count.coerceIn(0, max.coerceAtLeast(0))

/**
 * Wave B · L'altezza in pixel della griglia di [count] pagine in [columns] colonne su [widthPx], con l'aritmetica di
 * `GridCells.Fixed` di Compose: lo spazio senza i solchi si divide fra le colonne e il resto va un pixel alla volta alle
 * prime, quindi la cella piu' larga ha un pixel in piu' e la riga e' alta quanto lei (`aspectRatio`, per eccesso). Mai
 * negativa: su una larghezza stretta (o di passaggio, durante un cambio di pannelli) i solchi possono superare la riga,
 * e le celle restano a zero invece di andare sotto. Pura.
 */
internal fun handwritingGridHeightPx(
  count: Int,
  columns: Int,
  widthPx: Int,
  spacingPx: Int,
  aspect: Float = HANDWRITING_CELL_ASPECT,
): Int {
  if (count <= 0 || columns <= 0 || widthPx <= 0 || aspect <= 0f) return 0
  val spacing = spacingPx.coerceAtLeast(0)
  val usable = (widthPx - spacing * (columns - 1)).coerceAtLeast(0)
  val widest = usable / columns + if (usable % columns > 0) 1 else 0
  val row = ceil(widest / aspect).toInt()
  val rows = (count + columns - 1) / columns
  return row * rows + spacing * (rows - 1)
}

/**
 * Wave B · L'altezza della griglia delle pagine per [count] pagine in [columns] colonne su [width]: la griglia
 * (una `LazyVerticalGrid` dell'engine) **non puo'** stare dentro la lista della nota senza un'altezza finita, o Compose
 * cade («infinity maximum height constraint»). Alta quanto il suo contenuto ([handwritingGridHeightPx], in pixel nella
 * [density] dello schermo, piu' [HANDWRITING_GRID_SLACK]), non scorre da se': il dito in verticale passa alla pagina.
 * Mai sotto zero. Pura.
 */
internal fun handwritingGridHeight(
  count: Int,
  columns: Int,
  width: Dp,
  spacing: Dp,
  aspect: Float = HANDWRITING_CELL_ASPECT,
  density: Density = Density(1f),
): Dp {
  if (count <= 0 || columns <= 0 || !width.value.isFinite() || width <= 0.dp) return 0.dp
  val px = with(density) {
    handwritingGridHeightPx(count, columns, width.roundToPx(), spacing.coerceAtLeast(0.dp).roundToPx(), aspect)
  }
  if (px <= 0) return 0.dp
  return (with(density) { px.toDp() } + HANDWRITING_GRID_SLACK).coerceAtLeast(0.dp)
}

/**
 * Wave B · Le pagine scritte a mano (e le pagine scansionate ricavate come immagini) in una **griglia di anteprime**
 * dell'engine (`FluidPreviewGrid`): due colonne, il pizzico per tre o quattro, un tocco apre la pagina nel visore.
 *
 * - **Miniature solo da qui.** `rememberFluidFileThumbnail` di engine-viewer, fuori dal disegno e nella sua cache, e
 *   solo per un file che c'e' sul dispositivo — lo dice [missing], guardato fuori dal thread della UI. Una pagina sul
 *   computer di casa ha il suo segno e la frase per TalkBack; toccarla la chiede al computer (lo stesso tocco di prima),
 *   ma nessuno la scarica per disegnarla.
 * - **Un'altezza finita**, calcolata da [handwritingGridHeight]: la griglia sta dentro la lista della nota.
 * - **Al massimo [MAX_INLINE_HANDWRITING_PAGES] pagine nella nota**; le altre nella griglia a tutta pagina.
 */
@Composable
fun HandwritingPagesGrid(
  pages: List<SourceEntity>,
  missing: Set<String>,
  onOpen: (SourceEntity) -> Unit,
  modifier: Modifier = Modifier,
) {
  if (pages.isEmpty()) return
  // Il numero di una pagina e' la sua posizione nel quaderno intero, anche nella griglia a tutta pagina.
  val indexOf = remember(pages) { pages.withIndex().associate { (index, page) -> page.id to index } }
  val inline = remember(pages) { pages.take(handwritingInlineCount(pages.size)) }
  var showingAll by rememberSaveable { mutableStateOf(false) }
  Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    HandwritingGrid(
      pages = inline,
      indexOf = indexOf,
      missing = missing,
      onOpen = onOpen,
      tag = HANDWRITING_GRID_TAG,
      fixedHeight = null,
    )
    if (pages.size > inline.size) {
      FluidButton(
        text = pluralStringResource(R.plurals.note_handwriting_show_all, pages.size, pages.size),
        onClick = { showingAll = true },
        style = FluidButtonStyle.Tinted,
        fillWidth = true,
        modifier = Modifier.fillMaxWidth().testTag(HANDWRITING_SHOW_ALL_TAG),
      )
    }
  }
  if (rememberOnceOpened(showingAll)) {
    HandwritingAllPagesSheet(
      visible = showingAll,
      pages = pages,
      indexOf = indexOf,
      missing = missing,
      onOpen = { page ->
        showingAll = false
        onOpen(page)
      },
      onDismiss = { showingAll = false },
    )
  }
}

/**
 * Tutte le pagine di un quaderno lungo, a tutta pagina. Il portale scorre gia' da solo (un corpo scorrevole dentro
 * crasha), quindi la griglia ha un'altezza sua — quasi lo schermo — e dentro scorre **virtualizzata**: compone e chiede
 * miniature solo per le pagine che si vedono.
 */
@Composable
private fun HandwritingAllPagesSheet(
  visible: Boolean,
  pages: List<SourceEntity>,
  indexOf: Map<String, Int>,
  missing: Set<String>,
  onOpen: (SourceEntity) -> Unit,
  onDismiss: () -> Unit,
) {
  val openState = rememberUpdatedState(visible)
  FluidGlassModalPortal(
    visible = visible,
    onDismissRequest = { if (openState.value) onDismiss() },
    presentation = FluidGlassModalPresentation.FullScreen,
    paneTitle = stringResource(R.string.note_handwriting_title),
    footer = {
      PageActions {
        FluidButton(
          text = stringResource(R.string.action_close),
          onClick = { if (openState.value) onDismiss() },
          enabled = openState.value,
          style = FluidButtonStyle.Plain,
          fillWidth = true,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    },
  ) {
    SheetBody(scrollable = false) {
      val height = (LocalConfiguration.current.screenHeightDp * ALL_PAGES_HEIGHT_FRACTION).dp
      HandwritingGrid(
        pages = pages,
        indexOf = indexOf,
        missing = missing,
        onOpen = { if (openState.value) onOpen(it) },
        tag = HANDWRITING_ALL_GRID_TAG,
        fixedHeight = height,
      )
    }
  }
}

/** La griglia a tutta pagina occupa questa parte dello schermo: il resto e' del titolo e del tasto «Chiudi». */
private const val ALL_PAGES_HEIGHT_FRACTION = 0.72f

/**
 * La griglia delle pagine. Con [fixedHeight] nullo e' alta quanto il suo contenuto (dentro la nota); altrimenti e' alta
 * [fixedHeight] e scorre da se' (a tutta pagina).
 */
@Composable
private fun HandwritingGrid(
  pages: List<SourceEntity>,
  indexOf: Map<String, Int>,
  missing: Set<String>,
  onOpen: (SourceEntity) -> Unit,
  tag: String,
  fixedHeight: Dp?,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val state = rememberFluidPreviewGridState(initialDensity = 0)
  val spacing = 8.dp
  val sections = remember(pages) { listOf(FluidPreviewGridSection(key = "handwriting", title = null, items = pages)) }
  if (fixedHeight == null) {
    // Alta quanto il contenuto, la griglia non scorre: dopo un pizzico (che porta la griglia verso il punto toccato) un
    // resto di scorrimento la lascerebbe spostata, con la prima riga fuori e un buco in fondo.
    LaunchedEffect(state.density) { state.gridState.scrollToItem(0) }
  }
  BoxWithConstraints(modifier.fillMaxWidth()) {
    val columns = HandwritingColumns[state.density.coerceIn(0, HandwritingColumns.lastIndex)]
    val height = fixedHeight ?: handwritingGridHeight(pages.size, columns, maxWidth, spacing, density = LocalDensity.current)
    FluidPreviewGrid(
      sections = sections,
      itemKey = { it.id },
      state = state,
      columns = HandwritingColumns,
      cellAspectRatio = HANDWRITING_CELL_ASPECT,
      spacing = spacing,
      onItemClick = onOpen,
      modifier = Modifier.fillMaxWidth().height(height).testTag(tag),
    ) { page, _ ->
      val number = (indexOf[page.id] ?: 0) + 1
      // Il file si guarda gia' fuori dal thread della UI ([missing]): qui solo il percorso, niente disco.
      val local = page.storedFileName
        ?.takeUnless { page.id in missing }
        ?.let { File(context.filesDir, "sources/$it") }
      HandwritingCell(page = page, number = number, file = local, archived = page.archivedAt > 0)
    }
  }
}

@Composable
private fun HandwritingCell(page: SourceEntity, number: Int, file: File?, archived: Boolean) {
  val label = stringResource(R.string.note_handwriting_page, number)
  val description = if (file == null) {
    "$label. " + stringResource(if (archived) R.string.note_handwriting_missing else R.string.note_handwriting_elsewhere)
  } else {
    label
  }
  val sizePx = with(LocalDensity.current) { 240.dp.roundToPx() }
  val thumbnail = if (file != null) {
    rememberFluidFileThumbnail(
      file = FluidViewerFile(
        uri = Uri.fromFile(file),
        name = page.originalName,
        mimeType = page.mime.ifBlank { null },
        sizeBytes = page.sizeBytes.takeIf { it >= 0L },
        revision = page.sha256.ifBlank { null },
      ),
      sizePx = sizePx,
    )
  } else {
    null
  }
  Box(
    Modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.surfaceContainerHigh)
      .semantics { contentDescription = description },
  ) {
    if (thumbnail != null) {
      Image(
        bitmap = thumbnail.image,
        contentDescription = null,
        contentScale = thumbnail.contentScale,
        modifier = Modifier.fillMaxSize(),
      )
    } else {
      Column(
        Modifier.fillMaxSize().padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        Icon(
          imageVector = if (file == null) FluidIcons.CloudDownload else FluidIcons.Draft,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
    Text(
      text = number.toString(),
      style = MaterialTheme.typography.labelMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      textAlign = TextAlign.Center,
      modifier = Modifier
        .align(Alignment.BottomEnd)
        .padding(6.dp)
        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f), dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape)
        .padding(horizontal = 8.dp, vertical = 2.dp),
    )
  }
}

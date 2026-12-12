package dev.pampa.pampanotes.quaderno

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidToggleRow
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.BuildConfig
import dev.pampa.pampanotes.R

/**
 * D55 · Le Impostazioni dal piede del cassetto. Oggi tengono solo quello che esiste: la regola del cestino (D52), le
 * anteprime (la pillola dei tipi di documento) e la versione. Penna, carta e tasto laterale di serie restano nei
 * pannelli degli strumenti finché N4 non le porta qui.
 */
@Composable
internal fun QuadernoSettingsPage(
  previewTypes: Boolean,
  onPreviewTypes: (Boolean) -> Unit,
  onClose: () -> Unit,
) {
  val trash = stringResource(R.string.qnav_settings_trash)
  val trashRule = stringResource(R.string.qnav_settings_trash_detail)
  val types = stringResource(R.string.qnav_settings_types)
  val typesDetail = stringResource(R.string.qnav_settings_types_detail)
  val version = stringResource(R.string.qnav_settings_version)
  val library = stringResource(R.string.qnav_settings_library)
  val preview = stringResource(R.string.qnav_settings_preview)
  val about = stringResource(R.string.qnav_settings_about)
  FluidScreen(title = stringResource(R.string.qnav_settings), onBack = onClose) {
    item("library-title") { FluidSectionHeader(library) }
    item("library") {
      FluidListGroup {
        FluidListRow(title = trash, subtitle = trashRule, disclosure = false)
      }
    }
    item("preview-title") { FluidSectionHeader(preview) }
    item("preview") {
      FluidListGroup {
        FluidToggleRow(title = types, subtitle = typesDetail, checked = previewTypes, onCheckedChange = onPreviewTypes)
      }
    }
    item("about-title") { FluidSectionHeader(about) }
    item("about") {
      FluidListGroup {
        FluidListRow(title = version, subtitle = BuildConfig.VERSION_NAME, disclosure = false)
      }
    }
  }
}

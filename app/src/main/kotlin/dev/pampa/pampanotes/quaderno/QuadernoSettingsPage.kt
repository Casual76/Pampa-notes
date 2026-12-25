package dev.pampa.pampanotes.quaderno

import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.Check
import dev.antigravity.fluidengine.ui.fluid.icons.Edit
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Folder
import dev.antigravity.fluidengine.ui.fluid.icons.GraphicEq
import dev.antigravity.fluidengine.ui.fluid.icons.Info
import dev.antigravity.fluidengine.ui.fluid.icons.Palette
import dev.antigravity.fluidengine.ui.fluid.icons.Speed
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.BuildConfig
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.Paper
import dev.pampa.pampanotes.core.quaderno.model.PaperSpacing
import dev.pampa.pampanotes.core.quaderno.transcription.LocalMode
import dev.pampa.pampanotes.quaderno.diagnostics.QuadernoDiagnosticsSheet
import dev.pampa.pampanotes.quaderno.diagnostics.SearchIndexRebuildResult
import dev.pampa.pampanotes.quaderno.diagnostics.SelfCheckReport
import dev.pampa.pampanotes.quaderno.editor.spacingLabel
import dev.pampa.pampanotes.quaderno.playback.ListeningLead
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import dev.pampa.pampanotes.quaderno.tools.ToolPreferences
import dev.pampa.pampanotes.quaderno.tools.iconAndLabel
import dev.pampa.pampanotes.quaderno.tools.penStyles

private enum class SettingsPicker { Pen, Paper, Theme, Lead, PageScroll, WheelQuick, LocalTranscribe }

/** R38 · E-121 · Sezioni del guscio adattivo [FluidSettingsPanes] (due pannelli da 840 dp in su, una colonna sotto). */
internal enum class QuadernoSettingsSection {
  Writing,
  PaperAppearance,
  Playback,
  Library,
  Info,
}

private val LEAD_CHOICES = listOf(0, 1, 2, 3, 5, 10)

/**
 * N4 / D55 / N6b · Le Impostazioni dal piede del cassetto e della barra laterale: scrittura (penna di serie, dito,
 * tasto laterale/gomma, guida, gesti a 2/3 dita, modalità mancini U02), carta di serie per tutte le cartelle senza
 * scelta propria (M8), tema e scorrimento pagine (D49), anticipo di riascolto (D35), biblioteca (regola cestino D52,
 * azzeramento recenti e posizioni), anteprima pillola e versione.
 */
@Composable
internal fun QuadernoSettingsPage(
  previewTypes: Boolean,
  onPreviewTypes: (Boolean) -> Unit,
  onClose: () -> Unit,
  theme: ThemeChoice = ThemeChoice.SYSTEM,
  onTheme: (ThemeChoice) -> Unit = {},
  defaultDrawWithFinger: Boolean = false,
  onDefaultDrawWithFinger: (Boolean) -> Unit = {},
  defaultPaper: Paper = Paper.PLAIN,
  onDefaultPaper: (Paper) -> Unit = {},
  defaultSpacing: Int = PaperSpacing.DEFAULT,
  onDefaultSpacing: (Int) -> Unit = {},
  onClearRecentsAndPositions: () -> Unit = {},
  pageScrollMode: PageScrollMode = PageScrollMode.CONTINUOUS,
  onPageScrollMode: (PageScrollMode) -> Unit = {},
  fingerTapUndo: Boolean = true,
  onFingerTapUndo: (Boolean) -> Unit = {},
  leftHanded: Boolean = false,
  onLeftHanded: (Boolean) -> Unit = {},
  reducedMotion: Boolean = false,
  onReducedMotion: ((Boolean) -> Unit)? = null,
  lastBackupLabel: String? = null,
  onOpenBackupFolder: (() -> Unit)? = null,
  onOpenOldLibrary: (() -> Unit)? = null,
  wheelQuickAction: WheelQuickAction = WheelQuickAction.RULER,
  onWheelQuickAction: ((WheelQuickAction) -> Unit)? = null,
  transcribeLocalMode: LocalMode = LocalMode.OFF,
  onTranscribeLocalMode: ((LocalMode) -> Unit)? = null,
  transcribeOnPc: Boolean = true,
  onTranscribeOnPc: ((Boolean) -> Unit)? = null,
  computerStatus: @Composable () -> String = { "" },
  onComputer: (() -> Unit)? = null,
  readPurgedCount: (suspend () -> Int)? = null,
  onCompactPurged: (suspend () -> Pair<Int, Int>)? = null,
  onRebuildSearchIndex: (suspend () -> SearchIndexRebuildResult)? = null,
  onRunSelfCheck: (suspend () -> SelfCheckReport)? = null,
) {
  val context = LocalContext.current
  val toolPrefs = remember(context) { ToolPreferences(context) }
  val leadPrefs = remember(context) { ListeningLead(context) }
  var tools by remember(toolPrefs) { mutableStateOf(toolPrefs.load(defaultDrawWithFinger)) }
  var leadSeconds by remember(leadPrefs) { mutableIntStateOf(leadPrefs.seconds) }
  // M8 · Ricarica preferenze al rientro così le modifiche fatte nell'editor restano sempre sincronizzate.
  LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
    tools = toolPrefs.load(defaultDrawWithFinger)
    leadSeconds = leadPrefs.seconds
  }
  var picker by rememberSaveable { mutableStateOf<SettingsPicker?>(null) }
  var confirmClear by rememberSaveable { mutableStateOf(false) }
  var showDiagnostics by rememberSaveable { mutableStateOf(false) }

  fun updateTools(edit: (NotebookTools) -> NotebookTools) {
    val updated = edit(tools)
    tools = updated
    toolPrefs.save(updated)
  }

  val writingSection = stringResource(R.string.qnav_settings_writing)
  val penTitle = stringResource(R.string.qnav_settings_pen)
  val penSubtitle = stringResource(penStyles[tools.pen.brush] ?: R.string.qtools_pressure)
  val fingerTitle = stringResource(R.string.qnav_settings_finger)
  val fingerDetail = stringResource(R.string.qnav_settings_finger_detail)
  val sideButtonTitle = stringResource(R.string.qnav_settings_side_button)
  val sideButtonDetail = stringResource(R.string.qnav_settings_side_button_detail)
  val eraserHlTitle = stringResource(R.string.qnav_settings_eraser_hl)
  val eraserHlDetail = stringResource(R.string.qnav_settings_eraser_hl_detail)
  val guideTitle = stringResource(R.string.qnav_settings_guide)
  val guideDetail = stringResource(R.string.qnav_settings_guide_detail)
  val fingerTapUndoTitle = stringResource(R.string.qn6b_finger_tap_undo)
  val fingerTapUndoDetail = stringResource(R.string.qn6b_finger_tap_undo_detail)
  val leftHandedTitle = stringResource(R.string.qn6b_left_handed)
  val leftHandedDetail = stringResource(R.string.qn6b_left_handed_detail)

  val paperAppearanceSection = stringResource(R.string.qnav_settings_paper_appearance)
  val paperTitle = stringResource(R.string.qnav_settings_paper)
  val paperLabel = stringResource(paperLabelRes(defaultPaper))
  val paperSubtitle = if (defaultPaper == Paper.PLAIN) paperLabel
  else "$paperLabel · ${stringResource(spacingLabel(defaultSpacing))}"
  val themeTitle = stringResource(R.string.qnav_settings_theme)
  val themeSubtitle = stringResource(themeLabelRes(theme))
  val pageScrollTitle = stringResource(R.string.qn6b_page_scroll)
  val pageScrollSubtitle = stringResource(pageScrollLabelRes(pageScrollMode))
  val reducedMotionTitle = stringResource(R.string.qlottoc_settings_reduced_motion)
  val reducedMotionDetail = stringResource(R.string.qlottoc_settings_reduced_motion_detail)

  val playbackSection = stringResource(R.string.qnav_settings_playback)
  val leadTitle = stringResource(R.string.qnav_settings_lead)
  val leadSubtitle = if (leadSeconds == 0) stringResource(R.string.qnav_settings_lead_zero)
  else pluralStringResource(R.plurals.qnav_settings_lead_seconds, leadSeconds, leadSeconds)

  val librarySection = stringResource(R.string.qnav_settings_library)
  val trash = stringResource(R.string.qnav_settings_trash)
  val trashRule = stringResource(R.string.qnav_settings_trash_detail)
  val clearRecents = stringResource(R.string.qnav_settings_clear_recents)
  val clearRecentsDetail = stringResource(R.string.qnav_settings_clear_recents_detail)

  val preview = stringResource(R.string.qnav_settings_preview)
  val types = stringResource(R.string.qnav_settings_types)
  val typesDetail = stringResource(R.string.qnav_settings_types_detail)
  val about = stringResource(R.string.qnav_settings_about)
  val version = stringResource(R.string.qnav_settings_version)
  val infoSection = stringResource(R.string.qlotto4_settings_info)
  val settingsTitle = stringResource(R.string.qnav_settings)

  fun sectionTitle(section: QuadernoSettingsSection): String = when (section) {
    QuadernoSettingsSection.Writing -> writingSection
    QuadernoSettingsSection.PaperAppearance -> paperAppearanceSection
    QuadernoSettingsSection.Playback -> playbackSection
    QuadernoSettingsSection.Library -> librarySection
    QuadernoSettingsSection.Info -> infoSection
  }

  fun sectionSummary(section: QuadernoSettingsSection): String = when (section) {
    QuadernoSettingsSection.Writing -> penSubtitle
    QuadernoSettingsSection.PaperAppearance -> "$paperSubtitle · $themeSubtitle"
    QuadernoSettingsSection.Playback -> leadSubtitle
    QuadernoSettingsSection.Library -> trash
    QuadernoSettingsSection.Info -> BuildConfig.VERSION_NAME
  }

  fun sectionIcon(section: QuadernoSettingsSection) = when (section) {
    QuadernoSettingsSection.Writing -> FluidIcons.Edit
    QuadernoSettingsSection.PaperAppearance -> FluidIcons.Palette
    QuadernoSettingsSection.Playback -> FluidIcons.GraphicEq
    QuadernoSettingsSection.Library -> FluidIcons.Folder
    QuadernoSettingsSection.Info -> FluidIcons.Info
  }

  fun sectionTone(section: QuadernoSettingsSection): FluidTone = when (section) {
    QuadernoSettingsSection.Writing -> FluidTone.Primary
    QuadernoSettingsSection.PaperAppearance -> FluidTone.Info
    QuadernoSettingsSection.Playback -> FluidTone.Danger
    QuadernoSettingsSection.Library -> FluidTone.Warning
    QuadernoSettingsSection.Info -> FluidTone.Neutral
  }

  val panesState = rememberFluidSettingsPanesState(initialSection = QuadernoSettingsSection.Writing)
  FluidSettingsPanes(
    state = panesState,
    sectionKey = { it },
    sectionOrder = { it.ordinal },
    list = { twoPane, selected, onSelect ->
      FluidScreen(title = settingsTitle, onBack = onClose) {
        item("sections") {
          FluidListGroup {
            QuadernoSettingsSection.entries.forEachIndexed { index, section ->
              if (index > 0) FluidListDivider()
              FluidListRow(
                title = sectionTitle(section),
                subtitle = sectionSummary(section),
                selected = twoPane && selected == section,
                disclosure = !twoPane,
                tone = sectionTone(section),
                leading = { Icon(sectionIcon(section), contentDescription = null) },
                onClick = { onSelect(section) },
                modifier = Modifier.testTag("qsettings:section:${section.name}"),
              )
            }
          }
        }
      }
    },
    detail = { section, _, onBack ->
      FluidScreen(title = sectionTitle(section), onBack = onBack) {
        when (section) {
          QuadernoSettingsSection.Writing -> {
            item("writing") {
              FluidListGroup {
                FluidListRow(title = penTitle, subtitle = penSubtitle, onClick = { picker = SettingsPicker.Pen })
                FluidListDivider()
                FluidToggleRow(
                  title = fingerTitle,
                  subtitle = fingerDetail,
                  checked = defaultDrawWithFinger,
                  onCheckedChange = onDefaultDrawWithFinger,
                )
                FluidListDivider()
                FluidToggleRow(
                  title = sideButtonTitle,
                  subtitle = sideButtonDetail,
                  checked = tools.wholeStroke,
                  onCheckedChange = { whole -> updateTools { it.copy(wholeStroke = whole) } },
                )
                FluidListDivider()
                FluidToggleRow(
                  title = eraserHlTitle,
                  subtitle = eraserHlDetail,
                  checked = tools.eraseHighlighterOnly,
                  onCheckedChange = { only -> updateTools { it.copy(eraseHighlighterOnly = only) } },
                )
                FluidListDivider()
                FluidToggleRow(
                  title = guideTitle,
                  subtitle = guideDetail,
                  checked = tools.writingGuide,
                  onCheckedChange = { guide -> updateTools { it.copy(writingGuide = guide) } },
                )
                FluidListDivider()
                FluidToggleRow(
                  title = fingerTapUndoTitle,
                  subtitle = fingerTapUndoDetail,
                  checked = fingerTapUndo,
                  onCheckedChange = onFingerTapUndo,
                )
                FluidListDivider()
                FluidToggleRow(
                  title = leftHandedTitle,
                  subtitle = leftHandedDetail,
                  checked = leftHanded,
                  onCheckedChange = onLeftHanded,
                )
                if (onWheelQuickAction != null) {
                  FluidListDivider()
                  FluidListRow(
                    title = stringResource(R.string.qlottoe_wheel_quick_title),
                    subtitle = stringResource(wheelQuickAction.iconAndLabel().second),
                    onClick = { picker = SettingsPicker.WheelQuick },
                    modifier = Modifier.testTag("qsettings:wheel-quick"),
                  )
                }
              }
            }
          }
          QuadernoSettingsSection.PaperAppearance -> {
            item("paper-appearance") {
              FluidListGroup {
                FluidListRow(title = paperTitle, subtitle = paperSubtitle, onClick = { picker = SettingsPicker.Paper })
                FluidListDivider()
                FluidListRow(title = themeTitle, subtitle = themeSubtitle, onClick = { picker = SettingsPicker.Theme })
                FluidListDivider()
                FluidListRow(title = pageScrollTitle, subtitle = pageScrollSubtitle, onClick = { picker = SettingsPicker.PageScroll })
                if (onReducedMotion != null) {
                  FluidListDivider()
                  FluidToggleRow(
                    title = reducedMotionTitle,
                    subtitle = reducedMotionDetail,
                    checked = reducedMotion,
                    onCheckedChange = onReducedMotion,
                    modifier = Modifier.testTag("qsettings:reduced-motion"),
                  )
                }
              }
            }
          }
          QuadernoSettingsSection.Playback -> {
            item("playback") {
              FluidListGroup {
                FluidListRow(title = leadTitle, subtitle = leadSubtitle, onClick = { picker = SettingsPicker.Lead })
                if (onComputer != null) {
                  FluidListDivider()
                  FluidListRow(title = stringResource(R.string.qlottocr_title), subtitle = computerStatus(), onClick = onComputer,
                    modifier = Modifier.testTag("qsettings:computer"))
                }
                if (onTranscribeLocalMode != null) {
                  FluidListDivider()
                  FluidListRow(
                    title = stringResource(R.string.qlottof_q7_local_title),
                    subtitle = stringResource(localModeLabelRes(transcribeLocalMode)),
                    onClick = { picker = SettingsPicker.LocalTranscribe },
                    modifier = Modifier.testTag("qsettings:transcribe-local"),
                  )
                }
                if (onTranscribeOnPc != null) {
                  FluidListDivider()
                  FluidToggleRow(
                    title = stringResource(R.string.qlottof_q7_pc_title),
                    subtitle = stringResource(R.string.qlottof_q7_pc_subtitle),
                    checked = transcribeOnPc,
                    onCheckedChange = onTranscribeOnPc,
                    modifier = Modifier.testTag("qsettings:transcribe-pc"),
                  )
                }
              }
            }
            if (onTranscribeLocalMode != null) {
              item("playback-offline-note") {
                FluidInlineMessage(
                  message = stringResource(R.string.qlottof_q7_offline_notice),
                  tone = FluidTone.Info,
                )
              }
            }
          }
          QuadernoSettingsSection.Library -> {
            item("library") {
              FluidListGroup {
                if (onOpenBackupFolder != null) {
                  FluidListRow(
                    title = stringResource(R.string.qlottob_backup_title),
                    subtitle = lastBackupLabel?.let { stringResource(R.string.qlottob_backup_last_ok, it) }
                      ?: stringResource(R.string.qlottob_backup_subtitle),
                    onClick = onOpenBackupFolder,
                    modifier = Modifier.testTag("qsettings:backup"),
                  )
                  FluidListDivider()
                }
                if (onOpenOldLibrary != null) {
                  FluidListRow(
                    title = stringResource(R.string.qlottocu_open),
                    subtitle = stringResource(R.string.qlottocu_open_detail),
                    onClick = onOpenOldLibrary,
                    modifier = Modifier.testTag("qsettings:old-library"),
                  )
                  FluidListDivider()
                }
                FluidListRow(title = trash, subtitle = trashRule, disclosure = false)
                FluidListDivider()
                FluidListRow(title = clearRecents, subtitle = clearRecentsDetail, onClick = { confirmClear = true })
              }
            }
          }
          QuadernoSettingsSection.Info -> {
            item("preview-title") { FluidSectionHeader(preview) }
            item("preview") {
              FluidListGroup {
                FluidToggleRow(title = types, subtitle = typesDetail, checked = previewTypes, onCheckedChange = onPreviewTypes)
              }
            }
            item("about-title") { FluidSectionHeader(about) }
            item("about") {
              FluidListGroup {
                FluidListRow(
                  title = stringResource(R.string.qlotto6_diagnostics_title),
                  subtitle = stringResource(R.string.qlotto6_diagnostics_subtitle),
                  leading = { Icon(FluidIcons.Speed, contentDescription = null) },
                  onClick = { showDiagnostics = true },
                  modifier = Modifier.testTag("qsettings:diagnostics"),
                )
                FluidListDivider()
                FluidListRow(title = version, subtitle = BuildConfig.VERSION_NAME, disclosure = false)
              }
            }
          }
        }
      }
    },
  )

  FluidGlassSheet(
    visible = picker == SettingsPicker.Pen,
    onDismissRequest = { picker = null },
    paneTitle = penTitle,
  ) {
    FluidSheetScaffold(title = penTitle) {
      FluidListGroup {
        val entries = penStyles.entries.toList()
        entries.forEachIndexed { index, (brush, labelRes) ->
          if (index > 0) FluidListDivider()
          val chosen = tools.pen.brush == brush
          FluidListRow(
            title = stringResource(labelRes),
            subtitle = "",
            selected = chosen,
            disclosure = false,
            badge = if (chosen) ({ Icon(FluidIcons.Check, contentDescription = null) }) else null,
            onClick = {
              if (picker == SettingsPicker.Pen) {
                updateTools { it.copy(pen = it.pen.copy(brush = brush)) }
                picker = null
              }
            },
          )
        }
      }
    }
  }

  FluidGlassSheet(
    visible = picker == SettingsPicker.Paper,
    onDismissRequest = { picker = null },
    paneTitle = paperTitle,
  ) {
    // D65 · Resta aperto dopo la scelta della carta così carta e passo delle righe si scelgono insieme.
    FluidSheetScaffold(
      title = paperTitle,
      actions = {
        FluidButton(text = stringResource(R.string.qpage_done), fillWidth = true, onClick = { picker = null })
      },
    ) {
      FluidListGroup {
        Paper.entries.forEachIndexed { index, paper ->
          if (index > 0) FluidListDivider()
          val chosen = defaultPaper == paper
          FluidListRow(
            title = stringResource(paperLabelRes(paper)),
            subtitle = "",
            selected = chosen,
            disclosure = false,
            badge = if (chosen) ({ Icon(FluidIcons.Check, contentDescription = null) }) else null,
            onClick = { if (picker == SettingsPicker.Paper) onDefaultPaper(paper) },
          )
        }
      }
      if (defaultPaper != Paper.PLAIN) {
        FluidSectionHeader(stringResource(R.string.qpage_spacing))
        FluidListGroup {
          PaperSpacing.STEPS.forEachIndexed { index, step ->
            if (index > 0) FluidListDivider()
            val chosen = defaultSpacing == step
            FluidListRow(
              title = stringResource(spacingLabel(step)),
              subtitle = "",
              selected = chosen,
              disclosure = false,
              badge = if (chosen) ({ Icon(FluidIcons.Check, contentDescription = null) }) else null,
              onClick = { if (picker == SettingsPicker.Paper) onDefaultSpacing(step) },
            )
          }
        }
      }
    }
  }

  FluidGlassSheet(
    visible = picker == SettingsPicker.Theme,
    onDismissRequest = { picker = null },
    paneTitle = themeTitle,
  ) {
    FluidSheetScaffold(title = themeTitle) {
      FluidListGroup {
        ThemeChoice.entries.forEachIndexed { index, choice ->
          if (index > 0) FluidListDivider()
          val chosen = theme == choice
          FluidListRow(
            title = stringResource(themeLabelRes(choice)),
            subtitle = "",
            selected = chosen,
            disclosure = false,
            badge = if (chosen) ({ Icon(FluidIcons.Check, contentDescription = null) }) else null,
            onClick = {
              if (picker == SettingsPicker.Theme) {
                onTheme(choice)
                picker = null
              }
            },
          )
        }
      }
    }
  }

  FluidGlassSheet(
    visible = picker == SettingsPicker.PageScroll,
    onDismissRequest = { picker = null },
    paneTitle = pageScrollTitle,
  ) {
    FluidSheetScaffold(title = pageScrollTitle) {
      FluidListGroup {
        PageScrollMode.entries.forEachIndexed { index, mode ->
          if (index > 0) FluidListDivider()
          val chosen = pageScrollMode == mode
          FluidListRow(
            title = stringResource(pageScrollLabelRes(mode)),
            subtitle = "",
            selected = chosen,
            disclosure = false,
            badge = if (chosen) ({ Icon(FluidIcons.Check, contentDescription = null) }) else null,
            onClick = {
              if (picker == SettingsPicker.PageScroll) {
                onPageScrollMode(mode)
                picker = null
              }
            },
          )
        }
      }
    }
  }

  FluidGlassSheet(
    visible = picker == SettingsPicker.Lead,
    onDismissRequest = { picker = null },
    paneTitle = leadTitle,
  ) {
    FluidSheetScaffold(title = leadTitle) {
      FluidListGroup {
        LEAD_CHOICES.forEachIndexed { index, seconds ->
          if (index > 0) FluidListDivider()
          val chosen = leadSeconds == seconds
          val label = if (seconds == 0) stringResource(R.string.qnav_settings_lead_zero)
          else pluralStringResource(R.plurals.qnav_settings_lead_seconds, seconds, seconds)
          FluidListRow(
            title = label,
            subtitle = "",
            selected = chosen,
            disclosure = false,
            badge = if (chosen) ({ Icon(FluidIcons.Check, contentDescription = null) }) else null,
            onClick = {
              if (picker == SettingsPicker.Lead) {
                leadSeconds = seconds
                leadPrefs.seconds = seconds
                picker = null
              }
            },
          )
        }
      }
    }
  }

  if (onWheelQuickAction != null) {
    val wheelQuickTitle = stringResource(R.string.qlottoe_wheel_quick_title)
    FluidGlassSheet(
      visible = picker == SettingsPicker.WheelQuick,
      onDismissRequest = { picker = null },
      paneTitle = wheelQuickTitle,
    ) {
      FluidSheetScaffold(
        title = wheelQuickTitle,
        message = stringResource(R.string.qlottoe_wheel_quick_detail),
      ) {
        FluidListGroup {
          WheelQuickAction.entries.forEachIndexed { index, action ->
            if (index > 0) FluidListDivider()
            val chosen = wheelQuickAction == action
            val (icon, labelRes) = action.iconAndLabel()
            FluidListRow(
              title = stringResource(labelRes),
              subtitle = "",
              leading = { Icon(icon, contentDescription = null) },
              selected = chosen,
              disclosure = false,
              badge = if (chosen) ({ Icon(FluidIcons.Check, contentDescription = null) }) else null,
              onClick = {
                if (picker == SettingsPicker.WheelQuick) {
                  onWheelQuickAction(action)
                  picker = null
                }
              },
            )
          }
        }
      }
    }
  }

  if (onTranscribeLocalMode != null) {
    FluidGlassSheet(
      visible = picker == SettingsPicker.LocalTranscribe,
      onDismissRequest = { picker = null },
      paneTitle = stringResource(R.string.qlottof_q7_local_title),
    ) {
      FluidSheetScaffold(
        title = stringResource(R.string.qlottof_q7_local_title),
        message = stringResource(R.string.qlottof_q7_offline_notice),
      ) {
        FluidListGroup {
          LocalMode.entries.forEachIndexed { index, mode ->
            if (index > 0) FluidListDivider()
            val chosen = transcribeLocalMode == mode
            FluidListRow(
              title = stringResource(localModeLabelRes(mode)),
              subtitle = "",
              selected = chosen,
              disclosure = false,
              badge = if (chosen) ({ Icon(FluidIcons.Check, contentDescription = null) }) else null,
              onClick = {
                if (picker == SettingsPicker.LocalTranscribe) {
                  onTranscribeLocalMode(mode)
                  picker = null
                }
              },
            )
          }
        }
      }
    }
  }

  QuadernoDiagnosticsSheet(
    visible = showDiagnostics,
    onDismiss = { showDiagnostics = false },
    readPurgedCount = readPurgedCount,
    onCompactPurged = onCompactPurged,
    onRebuildSearchIndex = onRebuildSearchIndex,
    onRunSelfCheck = onRunSelfCheck,
  )

  if (confirmClear) {
    FluidAlert(
      onDismissRequest = { confirmClear = false },
      title = stringResource(R.string.qnav_settings_clear_recents_title),
      message = clearRecentsDetail,
      actions = listOf(
        FluidAlertAction(
          clearRecents,
          {
            confirmClear = false
            onClearRecentsAndPositions()
          },
          emphasis = FluidAlertAction.Emphasis.Destructive,
        ),
        FluidAlertAction(stringResource(R.string.qn_cancel), { confirmClear = false }),
      ),
    )
  }
}

private fun paperLabelRes(paper: Paper): Int = when (paper) {
  Paper.PLAIN -> R.string.qlibrary_plain
  Paper.RULED -> R.string.qlibrary_ruled
  Paper.GRID -> R.string.qlibrary_grid
  Paper.DOTS -> R.string.qlibrary_dots
}

private fun themeLabelRes(theme: ThemeChoice): Int = when (theme) {
  ThemeChoice.SYSTEM -> R.string.qnav_theme_system
  ThemeChoice.LIGHT -> R.string.qnav_theme_light
  ThemeChoice.DARK -> R.string.qnav_theme_dark
}

private fun pageScrollLabelRes(mode: PageScrollMode): Int = when (mode) {
  PageScrollMode.CONTINUOUS -> R.string.qn6b_scroll_continuous
  PageScrollMode.HORIZONTAL -> R.string.qn6b_scroll_horizontal
}

private fun localModeLabelRes(mode: LocalMode): Int = when (mode) {
  LocalMode.OFF -> R.string.qlottof_q7_local_off
  LocalMode.CHARGING -> R.string.qlottof_q7_local_charging
  LocalMode.ALWAYS -> R.string.qlottof_q7_local_always
}

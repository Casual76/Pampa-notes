package dev.pampa.pampanotes.quaderno.diagnostics

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSheet
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.FluidMetrics
import dev.antigravity.fluidengine.ui.fluid.FluidPressGrip
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidSheetScaffold
import dev.antigravity.fluidengine.ui.fluid.icons.CleaningServices
import dev.antigravity.fluidengine.ui.fluid.icons.ContentCopy
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Refresh
import dev.antigravity.fluidengine.ui.fluid.icons.Science
import dev.antigravity.fluidengine.ui.fluid.icons.Search
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidStatusBadge
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.BuildConfig
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.diagnostics.N7Status
import dev.pampa.pampanotes.core.quaderno.diagnostics.PerfSummary
import dev.pampa.pampanotes.core.quaderno.diagnostics.StorageSnapshot
import dev.pampa.pampanotes.quaderno.ink.WetInkStatus

/**
 * N7 · Pannello di diagnostica prestazioni e spazio locale (`PROVE.md` §«Come misurare»):
 * mostra percentili reali della sessione rispetto alle soglie di progetto, memoria Java/nativa e peso
 * dell'archivio privato (calcolato su `Dispatchers.IO` solo all'apertura), con copia del riepilogo anonimo.
 */
@Composable
internal fun QuadernoDiagnosticsSheet(
  visible: Boolean,
  onDismiss: () -> Unit,
  readPurgedCount: (suspend () -> Int)? = null,
  onCompactPurged: (suspend () -> Pair<Int, Int>)? = null,
  onRebuildSearchIndex: (suspend () -> SearchIndexRebuildResult)? = null,
  onRunSelfCheck: (suspend () -> SelfCheckReport)? = null,
) {
  val title = stringResource(R.string.qlotto6_diagnostics_title)
  FluidGlassSheet(
    visible = visible,
    onDismissRequest = onDismiss,
    paneTitle = title,
  ) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var feedback by remember(visible) { mutableStateOf<String?>(null) }
    var feedbackError by remember(visible) { mutableStateOf(false) }
    var purgedCount by remember(visible) { mutableStateOf<Int?>(null) }
    var healthBusy by remember(visible) { mutableStateOf(false) }
    var selfCheck by remember(visible) { mutableStateOf<SelfCheckReport?>(null) }
    val snapshot = remember(visible, revision) { QuadernoMetrics.snapshot() }
    var memory by remember(visible, revision) { mutableStateOf(QuadernoMetrics.measureMemory()) }
    val wetInkState by WetInkStatus.state.collectAsState()
    var storage by remember(visible, revision) { mutableStateOf<StorageSnapshot?>(null) }
    LaunchedEffect(visible, revision) {
      if (visible) {
        memory = QuadernoMetrics.measureProcessMemory(memory)
        storage = QuadernoMetrics.measureStorage(context)
        if (readPurgedCount != null) {
          purgedCount = try {
            readPurgedCount()
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            null
          }
        }
      }
    }

    val copiedText = stringResource(R.string.qlotto6_diagnostics_copied)
    val resetDoneText = stringResource(R.string.qlotto6_diagnostics_reset_done)
    val noData = stringResource(R.string.qlotto6_diagnostics_no_data)

    val saveTitle = stringResource(R.string.qlottog_command_save)
    val prepared = snapshot.commandPrepared
    val consolidated = snapshot.commandSaved
    val saveDetail = if (prepared.count == 0L && consolidated.count == 0L && snapshot.save.count == 0L) noData else {
      buildList {
        if (prepared.count > 0L) add(stringResource(R.string.qlottog_prepared, prepared.p50Ms, prepared.p95Ms))
        if (consolidated.count > 0L) add(stringResource(R.string.qlottog_consolidated, consolidated.p50Ms, consolidated.p95Ms))
        if (snapshot.save.count > 0L) {
          val store = stringResource(R.string.qlotto6_diagnostics_save)
          add("$store · ${formatSeriesOrEmpty(snapshot.save, noData)}")
        }
      }.joinToString("\n")
    }

    FluidSheetScaffold(
      title = title,
      actions = {
        Column(
          modifier = Modifier.fillMaxWidth(),
          verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
        ) {
          FluidButton(
            text = stringResource(R.string.qlotto6_diagnostics_copy),
            onClick = {
              val report = snapshot.formatAnonymousReport(
                versionName = BuildConfig.VERSION_NAME,
                wetInkMode = wetInkState.mode.name,
                memory = memory,
                storage = storage,
              )
              val clipboard = context.getSystemService(ClipboardManager::class.java)
              if (clipboard != null && runCatching {
                  clipboard.setPrimaryClip(ClipData.newPlainText("Quaderno N7", report))
                }.isSuccess
              ) {
                feedback = copiedText
                feedbackError = false
              }
            },
            fillWidth = true,
            leading = { FluidIcon(FluidIcons.ContentCopy, contentDescription = null) },
            modifier = Modifier.testTag("qdiag:copy"),
          )
          FluidButton(
            text = stringResource(R.string.qlotto6_diagnostics_reset),
            onClick = {
              QuadernoMetrics.reset()
              revision++
              feedback = resetDoneText
              feedbackError = false
            },
            style = FluidButtonStyle.Tinted,
            fillWidth = true,
            leading = { FluidIcon(FluidIcons.Refresh, contentDescription = null) },
            modifier = Modifier.testTag("qdiag:reset"),
          )
        }
      },
    ) {
      feedback?.let { msg ->
        FluidInlineMessage(
          message = msg,
          tone = if (feedbackError) FluidTone.Danger else FluidTone.Success,
          modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
      }

      FluidSectionHeader(stringResource(R.string.qlotto6_diagnostics_section_timing))
      FluidListGroup {
        MetricRow(
          title = stringResource(R.string.qlotto6_diagnostics_open),
          subtitle = formatSeriesOrEmpty(snapshot.open, noData) + "\n" +
            stringResource(R.string.qlotto6_diagnostics_open_target),
          status = snapshot.openStatus,
          tag = "qdiag:open",
        )
        FluidListDivider()
        MetricRow(
          title = stringResource(R.string.qn_ink_journal_time),
          subtitle = formatSeriesOrEmpty(snapshot.inkJournal, noData),
          status = snapshot.inkJournalStatus,
          tag = "qdiag:inkJournal",
        )
        FluidListDivider()
        MetricRow(
          title = saveTitle,
          subtitle = saveDetail,
          status = snapshot.preparedStatus,
          tag = "qdiag:save",
        )
        FluidListDivider()
        val wetSubtitle = formatSeriesOrEmpty(snapshot.wetInk, noData) + "\n" +
          stringResource(R.string.qlotto6_diagnostics_wet_ink_target, snapshot.wetInkTargetMs, snapshot.effectiveHz)
        MetricRow(
          title = stringResource(R.string.qlotto6_diagnostics_wet_ink),
          subtitle = wetSubtitle,
          status = snapshot.wetInkStatus,
          tag = "qdiag:wet",
        )
        FluidListDivider()
        val frameSubtitle = if (snapshot.frames.totalFrames == 0L) {
          noData
        } else {
          stringResource(
            R.string.qlotto6_diagnostics_frames_detail,
            snapshot.frames.displayPercent,
            snapshot.frames.budgetMs,
            snapshot.frames.totalFrames,
            snapshot.frames.worstFrameMs,
          )
        }
        MetricRow(
          title = stringResource(R.string.qlotto6_diagnostics_frames),
          subtitle = if (snapshot.frames.lostReports > 0) {
            frameSubtitle + "\n" + stringResource(R.string.qlottox_frames_missing, snapshot.frames.lostReports)
          } else frameSubtitle,
          status = snapshot.frameStatus,
          lowerIsWorse = true,
          tag = "qdiag:frames",
        )
      }

      FluidSectionHeader(stringResource(R.string.qlotto6_diagnostics_section_resources))
      FluidListGroup {
        val pss = memory.processPssBytes?.let { stringResource(R.string.qlottox_process, toMiB(it)) }
        val graphics = memory.graphicsBytes?.let { stringResource(R.string.qlottox_graphics, toMiB(it)) }
        val processDetail = listOfNotNull(pss, graphics).joinToString(" · ")
        FluidListRow(
          title = stringResource(R.string.qlotto6_diagnostics_memory),
          subtitle = stringResource(
            R.string.qlotto6_diagnostics_memory_detail,
            toMiB(memory.javaUsedBytes),
            toMiB(memory.javaMaxBytes),
            toMiB(memory.nativeHeapBytes),
          ) + if (processDetail.isEmpty()) "" else "\n" + processDetail,
          disclosure = false,
          modifier = Modifier.testTag("qdiag:memory"),
        )
        FluidListDivider()
        val storageDetail = storage?.let {
          stringResource(
            R.string.qlotto6_diagnostics_storage_detail,
            toMiB(it.storeBytes),
            toMiB(it.searchIndexBytes),
            toMiB(it.cacheBytes),
          )
        } ?: stringResource(R.string.qlotto6_diagnostics_storage_loading)
        FluidListRow(
          title = stringResource(R.string.qlotto6_diagnostics_storage),
          subtitle = storageDetail,
          disclosure = false,
          modifier = Modifier.testTag("qdiag:storage"),
        )
      }

      val hasHealthActions = readPurgedCount != null || onCompactPurged != null ||
        onRebuildSearchIndex != null || onRunSelfCheck != null
      if (hasHealthActions) {
        FluidSectionHeader(stringResource(R.string.qlottof_diag_health_title))
        if (readPurgedCount != null) {
          FluidListGroup {
            FluidListRow(
              title = stringResource(R.string.qlottof_diag_purged_row),
              subtitle = purgedCount?.toString() ?: "—",
              badge = purgedCount?.let { count ->
                { FluidStatusBadge(label = count.toString(), tone = if (count > 500) FluidTone.Warning else FluidTone.Neutral) }
              },
              disclosure = false,
              modifier = Modifier.testTag("qdiag:purged-count"),
            )
          }
        }
        if (onCompactPurged != null) {
          FluidButton(
            text = stringResource(R.string.qlottof_diag_compact_purged),
            onClick = {
              if (healthBusy) return@FluidButton
              healthBusy = true
              scope.launch {
                try {
                  val (before, after) = onCompactPurged()
                  purgedCount = after
                  revision++
                  feedback = resources.getString(R.string.qlottof_diag_compact_done, before, after)
                  feedbackError = false
                } catch (cancelled: CancellationException) {
                  throw cancelled
                } catch (_: Exception) {
                  feedback = resources.getString(R.string.qlottof_diag_health_error)
                  feedbackError = true
                } finally {
                  healthBusy = false
                }
              }
            },
            enabled = !healthBusy,
            style = FluidButtonStyle.Tinted,
            fillWidth = true,
            grip = FluidPressGrip.YieldsToScroll,
            leading = { FluidIcon(FluidIcons.CleaningServices, contentDescription = null) },
            modifier = Modifier.testTag("qdiag:compact-purged"),
          )
        }
        if (onRebuildSearchIndex != null) {
          FluidButton(
            text = stringResource(R.string.qlottof_diag_rebuild_search),
            onClick = {
              if (healthBusy) return@FluidButton
              healthBusy = true
              scope.launch {
                try {
                  val result = onRebuildSearchIndex()
                  revision++
                  feedback = resources.getQuantityString(
                    R.plurals.qlottof_diag_rebuild_done,
                    result.indexed,
                    result.indexed,
                    result.elapsedMs,
                  )
                  feedbackError = false
                } catch (cancelled: CancellationException) {
                  throw cancelled
                } catch (_: Exception) {
                  feedback = resources.getString(R.string.qlottof_diag_health_error)
                  feedbackError = true
                } finally {
                  healthBusy = false
                }
              }
            },
            enabled = !healthBusy,
            style = FluidButtonStyle.Tinted,
            fillWidth = true,
            grip = FluidPressGrip.YieldsToScroll,
            leading = { FluidIcon(FluidIcons.Search, contentDescription = null) },
            modifier = Modifier.testTag("qdiag:rebuild-search"),
          )
        }
        if (onRunSelfCheck != null) {
          FluidButton(
            text = stringResource(R.string.qlottof_diag_selfcheck_run),
            onClick = {
              if (healthBusy) return@FluidButton
              healthBusy = true
              scope.launch {
                try {
                  selfCheck = onRunSelfCheck()
                  feedback = null
                  feedbackError = false
                } catch (cancelled: CancellationException) {
                  throw cancelled
                } catch (_: Exception) {
                  feedback = resources.getString(R.string.qlottof_diag_health_error)
                  feedbackError = true
                } finally {
                  healthBusy = false
                }
              }
            },
            enabled = !healthBusy,
            style = FluidButtonStyle.Plain,
            fillWidth = true,
            grip = FluidPressGrip.YieldsToScroll,
            leading = { FluidIcon(FluidIcons.Science, contentDescription = null) },
            modifier = Modifier.testTag("qdiag:selfcheck"),
          )
        }
        selfCheck?.let { report ->
          FluidInlineMessage(
            message = stringResource(
              if (report.passed) R.string.qlottof_diag_selfcheck_pass else R.string.qlottof_diag_selfcheck_fail,
              report.totalMs,
            ),
            tone = if (report.passed) FluidTone.Success else FluidTone.Danger,
            modifier = Modifier.testTag("qdiag:selfcheck-result").semantics { liveRegion = LiveRegionMode.Polite },
          )
          FluidListGroup {
            report.items.forEachIndexed { idx, item ->
              if (idx > 0) FluidListDivider()
              val labelRes = when (item.kind) {
                SelfCheckKind.SPATIAL_INDEX -> R.string.qlottof_diag_selfcheck_spatial
                SelfCheckKind.INCREMENTAL_SAVE -> R.string.qlottof_diag_selfcheck_save
                SelfCheckKind.Q11_MIGRATION -> R.string.qlottof_diag_selfcheck_q11
              }
              FluidListRow(
                title = stringResource(labelRes),
                subtitle = item.detail,
                badge = {
                  FluidStatusBadge(
                    label = stringResource(if (item.passed) R.string.qlotto6_diagnostics_status_ok else R.string.qlotto6_diagnostics_status_warn),
                    tone = if (item.passed) FluidTone.Success else FluidTone.Danger,
                  )
                },
                disclosure = false,
              )
            }
          }
        }
      }

      Text(
        text = stringResource(R.string.qlotto6_diagnostics_privacy_note),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = FluidMetrics.GlassSpacing),
      )
    }
  }
}

@Composable
private fun formatSeriesOrEmpty(summary: PerfSummary, emptyLabel: String): String =
  if (summary.count == 0L) emptyLabel
  else stringResource(
    R.string.qlotto6_diagnostics_series_detail,
    summary.p50Ms,
    summary.p95Ms,
    summary.maxMs,
    summary.count,
  )

@Composable
private fun MetricRow(
  title: String,
  subtitle: String,
  status: N7Status,
  tag: String,
  lowerIsWorse: Boolean = false,
) {
  val statusText = when (status) {
    N7Status.PASS -> stringResource(R.string.qlotto6_diagnostics_status_ok)
    N7Status.WARN -> stringResource(if (lowerIsWorse) R.string.qlottox_low else R.string.qlotto6_diagnostics_status_warn)
    N7Status.NO_DATA -> stringResource(R.string.qlotto6_diagnostics_status_nd)
  }
  val statusTone = when (status) {
    N7Status.PASS -> FluidTone.Success
    N7Status.WARN -> FluidTone.Danger
    N7Status.NO_DATA -> FluidTone.Neutral
  }
  FluidListRow(
    title = title,
    subtitle = subtitle,
    disclosure = false,
    badge = {
      FluidStatusBadge(label = statusText, tone = statusTone)
    },
    modifier = Modifier.testTag(tag),
  )
}

private fun toMiB(bytes: Long): Double = bytes.coerceAtLeast(0L) / (1024.0 * 1024.0)

package dev.pampa.pampanotes.ui.cloudcost

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.spending.*
import dev.pampa.pampanotes.ui.common.PageActions
import dev.pampa.pampanotes.ui.common.SheetBody
import dev.pampa.pampanotes.ui.common.jobErrorText
import dev.pampa.pampanotes.ui.common.rememberOnceOpened
import java.math.BigDecimal
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date

/** Compact entry: all detailed controls live in the existing modal host, without a new route. */
@Composable
fun CloudCostsEntry() {
  var open by remember { mutableStateOf(false) }
  FluidListGroup {
    FluidListRow(title = stringResource(R.string.cloud_cost_title), subtitle = stringResource(R.string.cloud_cost_entry_detail), onClick = { open = true })
  }
  if (rememberOnceOpened(open)) CloudCostsSheet(visible = open, onDismiss = { open = false })
}

@Composable
fun CloudCostsSheet(
  onDismiss: () -> Unit,
  visible: Boolean = true,
  viewModel: CloudCostsViewModel = hiltViewModel(),
) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  val data = state.data
  val saved = data?.settings ?: CloudCostSettings()
  var budgetOn by remember(saved) { mutableStateOf(saved.budgetUsd != null) }
  var budget by remember(saved) { mutableStateOf(saved.budgetUsd.orEmpty()) }
  var period by remember(saved) { mutableStateOf(saved.period) }
  var jobOn by remember(saved) { mutableStateOf(saved.perJobUsd != null) }
  var jobLimit by remember(saved) { mutableStateOf(saved.perJobUsd.orEmpty()) }
  var unknown by remember(saved) { mutableStateOf(saved.unknownAction) }
  val advanced = rememberFluidDisclosureState()
  var reset by remember { mutableStateOf(false) }
  val provider = state.settings.transcriptionProvider.id
  val model = when (provider) {
    "mistral" -> state.settings.mistralTranscriptionModel
    "groq" -> state.settings.groqTranscriptionModel
    else -> state.settings.openRouterTranscriptionModel
  }
  val rateKey = "$provider/$model"
  var rate by remember(saved, rateKey) { mutableStateOf(saved.userRatesPerMinute[rateKey].orEmpty()) }
  var wasVisible by remember { mutableStateOf(false) }
  if (visible && !wasVisible) {
    budgetOn = saved.budgetUsd != null
    budget = saved.budgetUsd.orEmpty()
    period = saved.period
    jobOn = saved.perJobUsd != null
    jobLimit = saved.perJobUsd.orEmpty()
    unknown = saved.unknownAction
    rate = saved.userRatesPerMinute[rateKey].orEmpty()
    advanced.collapse()
    reset = false
  }
  wasVisible = visible
  val budgetValid = !budgetOn || Usd.parseInput(budget) != null
  val jobValid = !jobOn || Usd.parseInput(jobLimit) != null
  val rateValid = unknown != UnknownCostAction.USER_RATE || Usd.parseInput(rate) != null
  val uri = LocalUriHandler.current
  val openState = rememberUpdatedState(visible)

  FluidGlassModalPortal(visible = visible, onDismissRequest = { if (openState.value) onDismiss() },
    presentation = FluidGlassModalPresentation.FullScreen, paneTitle = stringResource(R.string.cloud_cost_title),
    footer = {
      val interactive = openState.value
      PageActions {
        FluidButton(text = stringResource(R.string.cloud_cost_save), fillWidth = true,
          enabled = interactive && data != null && budgetValid && jobValid && rateValid && !state.saving, loading = state.saving,
          onClick = {
            if (!openState.value) return@FluidButton
            val rates = if (unknown == UnknownCostAction.USER_RATE) saved.userRatesPerMinute + (rateKey to Usd.parseInput(rate)!!) else saved.userRatesPerMinute
            viewModel.save(saved.copy(budgetUsd = if (budgetOn) Usd.parseInput(budget) else null, period = period,
              perJobUsd = if (jobOn) Usd.parseInput(jobLimit) else null, unknownAction = unknown, userRatesPerMinute = rates), onDismiss)
          })
      }
    }) {
    val interactive = openState.value
    SheetBody(scrollable = false) {
      FluidSectionFootnote(text = stringResource(R.string.cloud_cost_scope))
      state.error?.let { FluidInlineMessage(message = jobErrorText(it, null, "openrouter"), tone = FluidTone.Danger) }
      if (data == null) {
        FluidSectionFootnote(text = stringResource(R.string.cloud_cost_loading))
      } else {
        val totals = SpendingLedger.totals(data, System.currentTimeMillis())
        // Wave B · Con un budget, quanto se n'e' andato a colpo d'occhio: il quadrante dell'engine, speso su budget.
        cloudGaugeReading(totals, saved.budgetUsd)?.let { reading -> SpendingGauge(reading, saved.period) }
        FluidListGroup {
          FluidListRow(title = stringResource(R.string.cloud_cost_actual), subtitle = "", meta = usd(totals.actualUsd))
          FluidListDivider()
          FluidListRow(title = stringResource(R.string.cloud_cost_reserved), meta = usd(totals.reservedUsd),
            subtitle = stringResource(R.string.cloud_cost_unknown_count, totals.unknownRequests))
          if (totals.availableUsd != null) {
            FluidListDivider()
            FluidListRow(title = stringResource(R.string.cloud_cost_available), subtitle = "", meta = usd(totals.availableUsd))
          }
        }
        FluidSectionHeader(title = stringResource(R.string.cloud_cost_budget))
        FluidListGroup {
          FluidToggleRow(title = stringResource(R.string.cloud_cost_budget_enabled), checked = budgetOn,
            onCheckedChange = { if (openState.value) budgetOn = it }, enabled = interactive)
        }
        if (budgetOn) {
          UsdField(budget, { if (openState.value) budget = it }, R.string.cloud_cost_budget_amount, budgetValid, enabled = interactive)
          FluidListGroup {
            BudgetPeriod.entries.forEachIndexed { index, choice ->
              if (index > 0) FluidListDivider()
              FluidChoiceRow(title = stringResource(if (choice == BudgetPeriod.DAILY) R.string.cloud_cost_daily else R.string.cloud_cost_monthly),
                selected = period == choice, onSelect = { if (openState.value) period = choice }, enabled = interactive)
            }
          }
          FluidSectionFootnote(text = stringResource(R.string.cloud_cost_zone, saved.zoneId))
        }
        if (provider == "mistral" || provider == "groq") {
          FluidSectionHeader(title = stringResource(R.string.cr2_selected_price))
          Text(model, style = MaterialTheme.typography.titleMedium)
          FluidSectionFootnote(text = stringResource(R.string.cr2_price_unavailable))
        }
        FluidSectionHeader(title = stringResource(R.string.cloud_cost_price))
        val openRouterModel = state.settings.openRouterTranscriptionModel
        Text(openRouterModel.ifBlank { stringResource(R.string.cloud_cost_model_unselected) }, style = MaterialTheme.typography.titleMedium)
        PriceSummary(data.prices[openRouterModel])
        FluidButton(text = stringResource(R.string.cloud_cost_refresh), onClick = { if (openState.value) viewModel.refresh(openRouterModel) },
          loading = state.refreshing, enabled = interactive && !state.refreshing, style = FluidButtonStyle.Tinted, fillWidth = true)
        FluidSectionHeader(title = stringResource(R.string.cloud_cost_key))
        val quota = state.quota
        if (quota == null) FluidSectionFootnote(text = stringResource(R.string.cloud_cost_key_unavailable)) else {
          FluidListGroup {
            FluidListRow(title = stringResource(R.string.cloud_cost_key_limit), subtitle = "", meta = usd(quota.limit))
            FluidListDivider()
            FluidListRow(title = stringResource(R.string.cloud_cost_key_remaining), subtitle = "", meta = usd(quota.remaining))
            FluidListDivider()
            FluidListRow(title = stringResource(R.string.cloud_cost_key_reset), subtitle = "", meta = quota.reset ?: stringResource(R.string.cloud_cost_not_available))
            FluidListDivider()
            FluidListRow(title = stringResource(R.string.cloud_cost_key_usage), subtitle = "", meta = usd(quota.usage))
            FluidListDivider()
            FluidListRow(title = stringResource(R.string.cloud_cost_key_daily), subtitle = "", meta = usd(quota.daily))
            FluidListDivider()
            FluidListRow(title = stringResource(R.string.cloud_cost_key_weekly), subtitle = "", meta = usd(quota.weekly))
            FluidListDivider()
            FluidListRow(title = stringResource(R.string.cloud_cost_key_monthly), subtitle = "", meta = usd(quota.monthly))
            if (quota.effectiveRemaining != null) {
              FluidListDivider()
              FluidListRow(title = stringResource(R.string.cloud_cost_effective_remaining), subtitle = "", meta = usd(quota.effectiveRemaining))
              FluidListDivider()
              FluidListRow(title = stringResource(R.string.cloud_cost_effective_limit), subtitle = "", meta = usd(quota.effectiveLimit))
              FluidListDivider()
              FluidListRow(title = stringResource(R.string.cloud_cost_key_reset), subtitle = quota.effectiveReset ?: stringResource(R.string.cloud_cost_not_available))
            }
          }
          FluidSectionFootnote(text = stringResource(R.string.cloud_cost_updated, dateTime(quota.fetchedAt)))
        }
        FluidButton(text = stringResource(R.string.cloud_cost_key_manage), onClick = { if (openState.value) uri.openUri("https://openrouter.ai/settings/keys") },
          enabled = interactive, style = FluidButtonStyle.Plain, fillWidth = true)
        // Le regole avanzate nella sezione richiudibile dell'engine, con le loro spiegazioni dentro: fuori resta
        // una nota sola, quella dell'ambito in cima.
        FluidDisclosureGroup(
          title = stringResource(R.string.cloud_cost_advanced),
          state = advanced,
          enabled = interactive,
        ) {
          androidx.compose.foundation.layout.Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
          ) {
            FluidSectionFootnote(text = stringResource(R.string.cloud_cost_pending_detail))
            FluidSectionFootnote(text = stringResource(R.string.cloud_cost_limits_detail))
            // Dentro il vetro della sezione richiudibile: righe in una colonna, niente pannello nel pannello.
            androidx.compose.foundation.layout.Column {
              FluidToggleRow(title = stringResource(R.string.cloud_cost_job_enabled), checked = jobOn,
                onCheckedChange = { if (openState.value) jobOn = it }, enabled = interactive)
            }
            if (jobOn) UsdField(jobLimit, { if (openState.value) jobLimit = it }, R.string.cloud_cost_job_amount, jobValid, enabled = interactive)
            FluidSectionHeader(title = stringResource(R.string.cloud_cost_unknown_policy))
            androidx.compose.foundation.layout.Column {
              UnknownCostAction.entries.forEachIndexed { index, action ->
                if (index > 0) FluidListDivider()
                FluidChoiceRow(title = stringResource(when (action) {
                  UnknownCostAction.BLOCK -> R.string.cloud_cost_unknown_block
                  UnknownCostAction.ALLOW -> R.string.cloud_cost_unknown_allow
                  UnknownCostAction.USER_RATE -> R.string.cloud_cost_unknown_rate
                }), selected = unknown == action, onSelect = { if (openState.value) unknown = action }, enabled = interactive)
              }
            }
            FluidSectionFootnote(text = stringResource(R.string.cloud_cost_unknown_detail))
            if (unknown == UnknownCostAction.USER_RATE) {
              Text(model, style = MaterialTheme.typography.titleSmall)
              UsdField(rate, { if (openState.value) rate = it }, R.string.cloud_cost_rate_amount, rateValid, enabled = interactive)
            }
            FluidSectionHeader(title = stringResource(R.string.cloud_cost_reconcile))
            FluidSectionFootnote(text = stringResource(R.string.cloud_cost_reconcile_detail))
            data.charges.filter { it.settledAt == null }.forEach { charge ->
              key(charge.id) { ReconcileRow(charge, viewModel::reconcile, interactive = interactive, isInteractive = { openState.value }) }
            }
            FluidButton(text = stringResource(R.string.cloud_cost_reset), onClick = { if (openState.value) reset = true },
              enabled = interactive, style = FluidButtonStyle.Plain, fillWidth = true)
          }
        }
      }
    }
  }
  if (reset && visible) FluidAlert(onDismissRequest = { reset = false }, title = stringResource(R.string.cloud_cost_reset),
    message = stringResource(R.string.cloud_cost_reset_detail), actions = listOf(
      FluidAlertAction(label = stringResource(R.string.cloud_cost_confirm), onClick = { viewModel.reset(); reset = false }),
      FluidAlertAction(label = stringResource(R.string.action_cancel), onClick = { reset = false }),
    ))
}

/** Wave B · Il quadrante della spesa: speso nel periodo (confermato + riservato) e il budget. */
data class CloudGaugeReading(val spentUsd: Float, val budgetUsd: Float) {
  /** Dove sta la lancetta, da 0 a 1 (oltre il budget si ferma in fondo, il numero resta vero). */
  val fraction: Float get() = if (budgetUsd > 0f) (spentUsd / budgetUsd).coerceIn(0f, 1f) else 0f
}

/**
 * Il quadrante della spesa, o null senza un budget (niente da misurare contro). Speso = confermato + riservato: e'
 * quello che il budget conta per decidere se un lavoro parte. Pura.
 */
fun cloudGaugeReading(totals: SpendingTotals, budgetUsd: String?): CloudGaugeReading? {
  val budget = Usd.amount(budgetUsd)?.toFloat()?.takeIf { it > 0f && it.isFinite() } ?: return null
  val spent = (Usd.amount(totals.actualUsd) ?: BigDecimal.ZERO) + (Usd.amount(totals.reservedUsd) ?: BigDecimal.ZERO)
  return CloudGaugeReading(spentUsd = spent.toFloat().coerceAtLeast(0f), budgetUsd = budget)
}

/** Il tag del quadrante, per i test. */
const val CLOUD_GAUGE_TAG = "cloud-cost-gauge"

@Composable internal fun SpendingGauge(reading: CloudGaugeReading, period: BudgetPeriod) {
  val template = stringResource(R.string.cloud_cost_usd)
  val locale = LocalConfiguration.current.locales[0]
  val format = remember(locale) { NumberFormat.getNumberInstance(locale).apply { minimumFractionDigits = 2; maximumFractionDigits = 2 } }
  val label = stringResource(if (period == BudgetPeriod.DAILY) R.string.cloud_cost_gauge_daily else R.string.cloud_cost_gauge_monthly)
  androidx.compose.foundation.layout.Box(
    modifier = Modifier.fillMaxWidth().testTag(CLOUD_GAUGE_TAG),
    contentAlignment = androidx.compose.ui.Alignment.Center,
  ) {
    FluidGauge(
      value = reading.spentUsd,
      range = 0f..reading.budgetUsd,
      style = FluidGaugeStyle.Arc,
      label = label,
      valueText = { value -> template.format(format.format(value.toDouble())) },
      // Quasi al limite all'80%: c'e' ancora tempo per cambiare servizio prima che il budget blocchi un lavoro.
      thresholds = listOf(
        FluidGaugeThreshold(value = reading.budgetUsd * 0.8f, label = stringResource(R.string.cloud_cost_gauge_near)),
      ),
    )
  }
}

@Composable private fun PriceSummary(price: ModelPrice?) {
  if (price == null) { FluidSectionFootnote(text = stringResource(R.string.cloud_cost_price_unknown)); return }
  val fresh = price.fresh(System.currentTimeMillis())
  val text = when {
    !fresh -> stringResource(R.string.cloud_cost_price_stale)
    !price.complete || price.unit == PriceUnit.UNKNOWN -> stringResource(R.string.cloud_cost_price_unknown)
    price.unit == PriceUnit.TOKEN -> stringResource(R.string.cloud_cost_price_tokens,
      usd(Usd.amount(price.minRate)?.multiply(BigDecimal(1_000_000))?.toPlainString()),
      usd(Usd.amount(price.maxRate)?.multiply(BigDecimal(1_000_000))?.toPlainString()),
      usd(Usd.amount(price.outputRate)?.multiply(BigDecimal(1_000_000))?.toPlainString()))
    else -> stringResource(R.string.cloud_cost_price_duration,
      usd(Usd.amount(price.minRate)?.multiply(BigDecimal(60))?.toPlainString()),
      usd(Usd.amount(price.maxRate)?.multiply(BigDecimal(60))?.toPlainString()))
  }
  FluidSectionFootnote(text = text)
  FluidSectionFootnote(text = stringResource(R.string.cloud_cost_updated, dateTime(price.fetchedAt)))
}

@Composable private fun ReconcileRow(
  charge: CloudCharge,
  onReconcile: (String, String) -> Unit,
  interactive: Boolean,
  isInteractive: () -> Boolean,
) {
  var amount by remember { mutableStateOf("") }
  var confirm by remember { mutableStateOf(false) }
  Text("${charge.provider} · ${charge.model}", style = MaterialTheme.typography.titleSmall)
  FluidSectionFootnote(text = dateTime(charge.createdAt))
  UsdField(amount, { if (isInteractive()) amount = it }, R.string.cloud_cost_reconcile_amount, amount.isBlank() || Usd.parseInput(amount) != null, enabled = interactive)
  FluidButton(text = stringResource(R.string.cloud_cost_reconcile_confirm), onClick = { if (isInteractive()) confirm = true },
    enabled = interactive && Usd.parseInput(amount) != null, style = FluidButtonStyle.Tinted, fillWidth = true)
  if (confirm && interactive) FluidAlert(onDismissRequest = { confirm = false }, title = stringResource(R.string.cloud_cost_reconcile_confirm),
    message = stringResource(R.string.cloud_cost_reconcile_warning, usd(Usd.parseInput(amount))), actions = listOf(
      FluidAlertAction(label = stringResource(R.string.cloud_cost_confirm), onClick = { onReconcile(charge.id, amount); confirm = false }),
      FluidAlertAction(label = stringResource(R.string.action_cancel), onClick = { confirm = false }),
    ))
}

@Composable internal fun UsdField(
  value: String,
  onChange: (String) -> Unit,
  label: Int,
  valid: Boolean,
  enabled: Boolean = true,
) {
  FluidTextField(value = value, onValueChange = onChange, label = stringResource(label),
    enabled = enabled,
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    isError = !valid,
    errorStyle = FluidTextFieldErrorStyle.Pill,
    supportingText = stringResource(if (valid) R.string.cloud_cost_decimal_hint else R.string.cloud_cost_invalid_amount),
    modifier = Modifier.fillMaxWidth())
}

@Composable internal fun usd(value: String?): String {
  val amount = value?.let { runCatching { BigDecimal(it) }.getOrNull() }
    ?: return stringResource(R.string.cloud_cost_not_available)
  val format = NumberFormat.getNumberInstance(LocalConfiguration.current.locales[0]).apply { minimumFractionDigits = 2; maximumFractionDigits = 6 }
  return stringResource(R.string.cloud_cost_usd, format.format(amount))
}

@Composable private fun dateTime(time: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT,
  LocalConfiguration.current.locales[0]).format(Date(time))

@Composable
fun FolderCloudSheet(
  folderId: String?,
  onDismiss: () -> Unit,
  visible: Boolean = folderId != null,
  viewModel: FolderCloudViewModel = hiltViewModel(),
) {
  var lastFolderId by remember { mutableStateOf(folderId) }
  if (folderId != null) lastFolderId = folderId
  val shownId = lastFolderId
  val state by viewModel.state.collectAsStateWithLifecycle()
  LaunchedEffect(visible, shownId) { if (visible && shownId != null) viewModel.load(shownId) }
  var rule by remember(shownId, state.setting) { mutableStateOf(state.setting.rule) }
  var model by remember(shownId, state.setting) { mutableStateOf(state.setting.openRouterModel.orEmpty()) }
  val isOpen = visible && shownId != null
  var wasOpen by remember { mutableStateOf(false) }
  if (isOpen && !wasOpen) {
    rule = state.setting.rule
    model = state.setting.openRouterModel.orEmpty()
  }
  wasOpen = isOpen
  val openState = rememberUpdatedState(isOpen)
  FluidGlassModalPortal(visible = isOpen, onDismissRequest = { if (openState.value) onDismiss() }, presentation = FluidGlassModalPresentation.FullScreen,
    paneTitle = stringResource(R.string.cloud_folder_title), footer = {
      val interactive = openState.value
      PageActions { FluidButton(text = stringResource(R.string.cloud_cost_save), fillWidth = true,
        enabled = interactive && shownId != null && state.effective != null && !state.error,
        onClick = { if (openState.value) shownId?.let { viewModel.save(it, FolderCloudSetting(rule, model), onDismiss) } }) }
    }) {
    val interactive = openState.value
    SheetBody(scrollable = false) {
      FluidSectionFootnote(text = stringResource(R.string.cloud_folder_scope))
      if (state.error) FluidInlineMessage(message = stringResource(R.string.cloud_cost_storage_error), tone = FluidTone.Danger)
      state.effective?.let { effective ->
        FluidSectionFootnote(text = when {
          effective.reason == "companion_only" -> stringResource(R.string.cloud_folder_global_block)
          effective.sourceName != null -> stringResource(if (effective.allowed) R.string.cloud_folder_effective_allow else R.string.cloud_folder_effective_deny, effective.sourceName.orEmpty())
          effective.allowed -> stringResource(R.string.cloud_folder_effective_default)
          else -> stringResource(R.string.cloud_folder_broken)
        })
        if (effective.model != null) FluidSectionFootnote(text = stringResource(R.string.cloud_folder_effective_model, effective.model.orEmpty(), effective.modelSourceName.orEmpty()))
      }
      FluidListGroup {
        CloudFolderRule.entries.forEachIndexed { index, choice ->
          if (index > 0) FluidListDivider()
          FluidChoiceRow(title = stringResource(when (choice) {
            CloudFolderRule.INHERIT -> R.string.cloud_folder_inherit
            CloudFolderRule.ALLOW -> R.string.cloud_folder_allow
            CloudFolderRule.DENY -> R.string.cloud_folder_deny
          }), selected = rule == choice, onSelect = { if (openState.value) rule = choice }, enabled = interactive)
        }
      }
      FluidTextField(value = model, onValueChange = { if (openState.value) model = it }, enabled = interactive, label = stringResource(R.string.cloud_folder_model),
        supportingText = stringResource(R.string.cloud_folder_model_hint), modifier = Modifier.fillMaxWidth())
      FluidSectionFootnote(text = stringResource(R.string.cloud_folder_inflight))
    }
  }
}

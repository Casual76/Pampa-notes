package dev.pampa.pampanotes.quaderno.library

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.fluid.FluidCheckbox
import dev.antigravity.fluidengine.ui.fluid.FluidMetrics
import dev.antigravity.fluidengine.ui.fluid.FluidSelectionMarkShape
import dev.antigravity.fluidengine.ui.fluid.fluidFormatLocale
import dev.pampa.pampanotes.R
import java.time.YearMonth
import java.time.ZoneId

internal data class LibraryCalendar(
  val zone: ZoneId = ZoneId.systemDefault(),
  val month: YearMonth = YearMonth.now(zone),
)

@Composable
internal fun rememberLibraryCalendar(): LibraryCalendar {
  val context = LocalContext.current
  var calendar by remember { mutableStateOf(LibraryCalendar()) }
  // Anche a parità di data locale, il nuovo fuso può spostare una nota da un mese all'altro.
  LifecycleResumeEffect(context) {
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(context: Context, intent: Intent) {
        calendar = LibraryCalendar()
      }
    }
    val filter = IntentFilter().apply {
      addAction(Intent.ACTION_DATE_CHANGED)
      addAction(Intent.ACTION_TIME_CHANGED)
      addAction(Intent.ACTION_TIMEZONE_CHANGED)
    }
    ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    calendar = LibraryCalendar()
    onPauseOrDispose { context.unregisterReceiver(receiver) }
  }
  return calendar
}

@Composable
internal fun LibraryMonthHeader(
  month: YearMonth,
  current: YearMonth,
  selected: Int,
  total: Int,
  onCheckedChange: (Boolean) -> Unit,
) {
  val locale = fluidFormatLocale()
  val thisMonth = stringResource(R.string.qlibrary_this_month)
  val title = remember(month, current, locale, thisMonth) { libraryMonthTitle(month, current, locale, thisMonth) }
  val complete = selected == total
  val action = stringResource(if (complete) R.string.qlibrary_clear_month else R.string.qlibrary_select_month)
  var focused by remember { mutableStateOf(false) }
  FluidCheckbox(
    label = title,
    checked = complete,
    indeterminate = selected > 0 && !complete,
    shape = FluidSelectionMarkShape.Circle,
    onCheckedChange = onCheckedChange,
    modifier = Modifier
      .fillMaxWidth()
      .onFocusChanged { focused = it.isFocused }
      .then(if (focused) Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh, FluidCapsuleShape) else Modifier)
      .padding(horizontal = FluidMetrics.GlassSpacing)
      .semantics {
        heading()
        onClick(label = action, action = null)
      },
  )
}

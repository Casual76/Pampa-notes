package dev.pampa.pampanotes.quaderno.library

import android.content.res.Resources
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.antigravity.fluidengine.ui.theme.FluidCard
import dev.antigravity.fluidengine.ui.theme.FluidToneTile
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.DocumentKind
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.quaderno.documentKindIcon
import dev.pampa.pampanotes.ui.common.Formats
import dev.pampa.pampanotes.ui.common.folderAccent
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun rememberFolderNames(library: LibraryPreferences): Map<String, String> {
  val root = stringResource(R.string.qlibrary_root)
  val recovered = stringResource(R.string.qlibrary_recovered)
  val locale = fluidFormatLocale()
  return remember(library.folders, root, recovered, locale) {
    var count = 0
    buildMap {
      put(NoteInfo.ROOT, root)
      library.folders.forEach { (id, folder) ->
        put(id, folder.name.ifBlank { String.format(locale, recovered, ++count) })
      }
    }
  }
}

@Composable
internal fun LibraryBreadcrumb(
  path: List<String>,
  names: Map<String, String>,
  enabled: Boolean,
  visit: (String) -> Unit,
) {
  val scroll = rememberScrollState()
  LaunchedEffect(path, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
  Row(
    modifier = Modifier.fillMaxWidth().horizontalScroll(scroll),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    path.forEachIndexed { index, id ->
      if (index > 0) {
        Icon(
          FluidIcons.ChevronRight,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.size(FluidMetrics.MenuIconSize),
        )
      }
      val current = index == path.lastIndex
      Box(
        modifier = Modifier
          .widthIn(min = FluidMetrics.TouchTarget, max = FluidColumnsDefaults.MinCard)
          .heightIn(min = FluidMetrics.TouchTarget)
          .then(
            if (current) Modifier else Modifier.fluidPressable(
              onClick = { visit(id) },
              enabled = enabled,
              role = Role.Button,
              grip = FluidPressGrip.YieldsToScroll,
              focusShape = FluidCapsuleShape,
            ),
          ),
        contentAlignment = Alignment.Center,
      ) {
        Text(
          text = names.getValue(id),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          style = if (current) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
          color = if (current) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
}

@Composable
internal fun LibraryFolderTile(
  name: String,
  folder: LibraryFolder,
  count: Int,
  enabled: Boolean,
  onClick: () -> Unit,
  onLongClick: (() -> Unit)? = null,
) {
  val subject = subjectIcon(folder.icon, name)
  val actionsLabel = stringResource(R.string.qlottoe_folder_actions_title)
  val shape = ContinuousCornerShape(FluidRadius.Card)
  FluidCard(
    modifier = Modifier
      .semantics {
        role = Role.Button
        if (onLongClick != null) onLongClick(label = actionsLabel, action = null)
      }
      .fluidPressable(
        onClick = onClick,
        onLongClick = onLongClick,
        enabled = enabled,
        role = Role.Button,
        focusShape = shape,
      ),
    animateContent = false,
    glass = true,
    enabled = enabled,
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
    ) {
      FluidToneTile(color = folderAccent(folder.resolvedTone(name))) {
        Icon(subject.icon, contentDescription = null)
      }
      Column(Modifier.weight(1f)) {
        Text(
          text = name,
          style = MaterialTheme.typography.titleMedium,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = pluralStringResource(R.plurals.qlibrary_items, count, count),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          style = MaterialTheme.typography.bodySmall,
        )
      }
    }
  }
}

/** Lotto DK · A note with a voice and no title has nothing to be known by, and five of them are all the same: it is called by when it was born. */
@Composable
internal fun NoteInfo.shownTitle(durationMs: Long?): String {
  val locale = fluidFormatLocale()
  val resources = LocalResources.current
  return remember(this, durationMs != null, locale, resources) { shownTitle(resources, locale, voice = durationMs != null) }
}

internal fun NoteInfo.shownTitle(resources: Resources, locale: Locale, voice: Boolean): String = when {
  title.isNotBlank() -> title
  !voice || locked -> resources.getString(R.string.qlibrary_untitled)
  else -> resources.getString(R.string.qlottodk_voice, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(createdAt)))
}

@Composable
internal fun LibraryNoteTile(
  note: NoteInfo,
  durationMs: Long?,
  location: String?,
  selected: Boolean?,
  onClick: () -> Unit,
  onSelect: () -> Unit,
  onCover: (() -> Unit)?,
  preview: @Composable (String) -> Unit,
  /** La data sotto il titolo: nella cartella quella di creazione, che decide l'ordine (D55). */
  dateMillis: Long = note.updatedAt,
  /** NUCLEO §5.1 · Vero per documenti di tipo o versione contenitore più nuovi di questa app. */
  unsupported: Boolean = !DocumentKind.isSupported(note.kind),
  /** True when this note has recovered ink strokes waiting to be saved into a separate note. */
  waitingInk: Boolean = false,
) {
  val title = note.shownTitle(durationMs)
  val locale = fluidFormatLocale()
  val date = remember(locale, dateMillis) {
    DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(Date(dateMillis))
  }
  val selectLabel = stringResource(R.string.qlibrary_select)
  val shape = ContinuousCornerShape(FluidRadius.Card)
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .semantics {
        if (selected == null) onLongClick(label = selectLabel, action = null)
        else toggleableState = ToggleableState(selected)
      }
      .fluidPressable(
        onClick = onClick,
        onLongClick = if (selected == null) onSelect else null,
        role = if (selected == null) Role.Button else Role.Checkbox,
        focusShape = shape,
      ),
    verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
  ) {
    val borderShape = shape.fluidClipShape
    Box(
      Modifier
        .fillMaxWidth()
        .aspectRatio(1f)
        .background(MaterialTheme.colorScheme.surfaceContainerHigh, borderShape)
        .border(
          width = if (selected == true) 2.dp else 0.75.dp,
          color = if (selected == true) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f),
          shape = borderShape,
        )
        .fluidClip(shape),
    ) {
      if (note.locked) {
        Box(Modifier.matchParentSize(), contentAlignment = Alignment.Center) {
          Icon(
            FluidIcons.Lock,
            contentDescription = stringResource(R.string.qlock_badge),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(32.dp),
          )
        }
      } else {
        Box(Modifier.matchParentSize().clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
          if (unsupported) {
            Icon(
              documentKindIcon(note.kind),
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.size(32.dp),
            )
          } else {
            val cover = note.cover
            if (cover == null) preview(note.id) else CoverArt(cover)
          }
        }
      }
      if (note.pinned && note.trashedAt == null) {
        Icon(
          FluidIcons.Filled.Star,
          contentDescription = stringResource(R.string.qlibrary_favorite),
          tint = MaterialTheme.colorScheme.onSurface,
          modifier = Modifier.align(Alignment.TopStart).padding(FluidMetrics.GroupSpacing)
            .background(MaterialTheme.colorScheme.surface, FluidCapsuleShape)
            .padding(FluidMetrics.GlassSpacing / 2).size(FluidMetrics.MenuIconSize),
        )
      }
      if (durationMs != null && !note.locked && !unsupported) {
        Row(
          modifier = Modifier.align(Alignment.BottomEnd).padding(FluidMetrics.GroupSpacing)
            .background(MaterialTheme.colorScheme.surface, FluidCapsuleShape)
            .padding(horizontal = FluidMetrics.GlassSpacing, vertical = FluidMetrics.GlassSpacing / 2),
          horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing / 2),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(
            FluidIcons.Mic,
            contentDescription = stringResource(R.string.qlibrary_audio),
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(FluidMetrics.MenuIconSize),
          )
          Text(
            text = remember(durationMs, locale) { Formats.duration(durationMs) },
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
          )
        }
      }
      if (selected != null) {
        FluidSelectionMark(
          selected = selected,
          onPhoto = true,
          contentDescription = null,
          modifier = Modifier.align(Alignment.TopEnd).padding(FluidMetrics.GroupSpacing),
        )
      }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
      Column(Modifier.weight(1f)) {
        Text(
          text = title,
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        if (note.locked) {
          Text(
            text = stringResource(R.string.qlock_hidden),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        } else if (unsupported) {
          Text(
            text = stringResource(R.string.qmulti_requires_update),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        } else if (note.tags.isNotEmpty() && note.trashedAt == null) {
          Text(
            text = remember(note.tags) { note.tags.joinToString(" · ", limit = 2, truncated = "…") },
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        if (waitingInk && !note.locked && !unsupported && note.trashedAt == null) {
          Text(
            text = stringResource(R.string.qlottodq_waiting_ink),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        if (location != null) {
          Text(
            text = location,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        Text(
          text = date,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      if (selected == null && onCover != null && !note.locked && !unsupported) {
        Box(
          modifier = Modifier
            .size(FluidMetrics.TouchTarget)
            .fluidPressable(
              onClick = onCover,
              role = Role.Button,
              grip = FluidPressGrip.YieldsToScroll,
              feedback = FluidPressFeedback.Expand,
              focusShape = FluidCapsuleShape,
            ),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            FluidIcons.PhotoAlbum,
            contentDescription = stringResource(R.string.qlibrary_cover_for, title),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(FluidMetrics.MenuIconSize),
          )
        }
      }
    }
  }
}

/** N3/N4b · Riga orizzontale della nota nella vista elenco della biblioteca, con le stesse azioni della tessera. */
@Composable
internal fun LibraryNoteListRow(
  note: NoteInfo,
  durationMs: Long?,
  location: String?,
  selected: Boolean?,
  onClick: () -> Unit,
  onSelect: () -> Unit,
  onCover: (() -> Unit)?,
  preview: @Composable (String) -> Unit,
  dateMillis: Long = note.updatedAt,
  unsupported: Boolean = !DocumentKind.isSupported(note.kind),
  waitingInk: Boolean = false,
) {
  val title = note.shownTitle(durationMs)
  val locale = fluidFormatLocale()
  val date = remember(locale, dateMillis) {
    DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(Date(dateMillis))
  }
  val selectLabel = stringResource(R.string.qlibrary_select)
  val thumbShape = ContinuousCornerShape(FluidRadius.Control)
  val rowShape = ContinuousCornerShape(FluidRadius.Card)
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .semantics {
        if (selected == null) onLongClick(label = selectLabel, action = null)
        else toggleableState = ToggleableState(selected)
      }
      .fluidPressable(
        onClick = onClick,
        onLongClick = if (selected == null) onSelect else null,
        role = if (selected == null) Role.Button else Role.Checkbox,
        focusShape = rowShape,
      )
      .background(MaterialTheme.colorScheme.surfaceContainerLow, rowShape)
      .padding(FluidMetrics.GlassSpacing),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
  ) {
    val thumbBorderShape = thumbShape.fluidClipShape
    Box(
      Modifier
        .size(60.dp)
        .background(MaterialTheme.colorScheme.surfaceContainerHigh, thumbBorderShape)
        .border(
          width = 0.75.dp,
          color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f),
          shape = thumbBorderShape,
        )
        .fluidClip(thumbShape),
    ) {
      if (note.locked) {
        Box(Modifier.matchParentSize(), contentAlignment = Alignment.Center) {
          Icon(
            FluidIcons.Lock,
            contentDescription = stringResource(R.string.qlock_badge),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
          )
        }
      } else {
        Box(Modifier.matchParentSize().clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
          if (unsupported) {
            Icon(
              documentKindIcon(note.kind),
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.size(22.dp),
            )
          } else {
            val cover = note.cover
            if (cover == null) preview(note.id) else CoverArt(cover)
          }
        }
      }
      if (note.pinned && note.trashedAt == null) {
        Icon(
          FluidIcons.Filled.Star,
          contentDescription = stringResource(R.string.qlibrary_favorite),
          tint = MaterialTheme.colorScheme.onSurface,
          modifier = Modifier.align(Alignment.TopStart).padding(2.dp)
            .background(MaterialTheme.colorScheme.surface, FluidCapsuleShape)
            .padding(2.dp).size(14.dp),
        )
      }
    }
    Column(Modifier.weight(1f)) {
      Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
      if (note.locked) {
        Text(
          text = stringResource(R.string.qlock_hidden),
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      } else if (unsupported) {
        Text(
          text = stringResource(R.string.qmulti_requires_update),
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.primary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      } else if (note.tags.isNotEmpty() && note.trashedAt == null) {
        Text(
          text = remember(note.tags) { note.tags.joinToString(" · ", limit = 2, truncated = "…") },
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      if (waitingInk && !note.locked && !unsupported && note.trashedAt == null) {
        Text(
          text = stringResource(R.string.qlottodq_waiting_ink),
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.primary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      val meta = remember(location, date) {
        if (location != null) "$location · $date" else date
      }
      @OptIn(ExperimentalLayoutApi::class)
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = meta,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        if (durationMs != null && !note.locked && !unsupported) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
          ) {
            Icon(
              FluidIcons.Mic,
              contentDescription = stringResource(R.string.qlibrary_audio),
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.size(14.dp),
            )
            Text(
              text = remember(durationMs, locale) { Formats.duration(durationMs) },
              style = MaterialTheme.typography.labelMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
            )
          }
        }
      }
    }
    if (selected != null) {
      FluidSelectionMark(selected = selected, onPhoto = false, contentDescription = null)
    } else if (onCover != null && !note.locked && !unsupported) {
      Box(
        modifier = Modifier
          .size(FluidMetrics.TouchTarget)
          .fluidPressable(
            onClick = onCover,
            role = Role.Button,
            grip = FluidPressGrip.YieldsToScroll,
            feedback = FluidPressFeedback.Expand,
            focusShape = FluidCapsuleShape,
          ),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          FluidIcons.PhotoAlbum,
          contentDescription = stringResource(R.string.qlibrary_cover_for, title),
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.size(FluidMetrics.MenuIconSize),
        )
      }
    }
  }
}

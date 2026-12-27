package dev.pampa.pampanotes.core.quaderno.backup

import dev.pampa.pampanotes.core.quaderno.model.NoteInfo

/** Quiet reminder that notes on this device have not been backed up recently, or ever. */
sealed interface BackupReminder {
  data class Outdated(val lastBackupAt: Long, val changedNotes: Int) : BackupReminder
  data object NeverBackedUp : BackupReminder

  companion object {
    const val DAY_MS = 86_400_000L
    const val OUTDATED_DAYS = 30L
    const val NEVER_MIN_NOTES = 10
    const val NEVER_MIN_DAYS = 14L
    const val SNOOZE_DAYS = 14L

    /**
     * Pure rule for when to show a quiet backup reminder in the library.
     * [notes] are the notes outside the trash (locked notes included in counts, never named).
     */
    fun evaluate(
      notes: Iterable<NoteInfo>,
      lastBackupAt: Long?,
      hasLegacyBackupLabel: Boolean,
      snoozedUntil: Long,
      now: Long,
    ): BackupReminder? {
      if (now <= 0L) return null
      // Asked with the clock ahead, it would wait for years.
      if (snoozedUntil - now in 1L..SNOOZE_DAYS * DAY_MS) return null
      val active = notes.filter { it.trashedAt == null }
      if (lastBackupAt != null) {
        if (lastBackupAt <= 0L || lastBackupAt > now) return null
        if (now - lastBackupAt < OUTDATED_DAYS * DAY_MS) return null
        val changed = active.count { maxOf(it.updatedAt, it.createdAt) > lastBackupAt }
        if (changed <= 0) return null
        return Outdated(lastBackupAt = lastBackupAt, changedNotes = changed)
      }
      // Existing users with a legacy label but no stored timestamp are treated as unknown until they create or verify a backup.
      if (hasLegacyBackupLabel) return null
      if (active.size < NEVER_MIN_NOTES) return null
      // Some notes of the app of before do not know when they were made.
      val oldest = active.mapNotNull { note -> note.createdAt.takeIf { it in 1L..now } }.minOrNull() ?: return null
      if (now - oldest < NEVER_MIN_DAYS * DAY_MS) return null
      return NeverBackedUp
    }
  }
}

package dev.pampa.pampanotes.quaderno

import dev.pampa.pampanotes.core.quaderno.backup.BackupReminder
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Pure JVM unit tests for [BackupReminder] without Android or disk access. */
class BackupReminderTest {
  private val day = BackupReminder.DAY_MS
  private val base = 1_760_000_000_000L

  private fun note(
    id: String,
    createdAt: Long = base,
    updatedAt: Long = createdAt,
    trashedAt: Long? = null,
    locked: Boolean = false,
  ) = NoteInfo(id = id, title = "Nota $id", createdAt = createdAt, updatedAt = updatedAt, trashedAt = trashedAt, locked = locked)

  @Test fun outdatedBackupShowsAfter30DaysWithChangedActiveNotes() {
    val last = base
    val now = base + 30 * day
    val notes = listOf(
      note("unchanged", createdAt = base - 5 * day, updatedAt = base),
      note("changed", createdAt = base - 5 * day, updatedAt = base + day),
      note("locked-changed", createdAt = base - 5 * day, updatedAt = base + 2 * day, locked = true),
      note("trashed-changed", createdAt = base - 5 * day, updatedAt = base + 3 * day, trashedAt = base + 3 * day),
    )

    assertEquals(
      BackupReminder.Outdated(lastBackupAt = last, changedNotes = 2),
      BackupReminder.evaluate(notes, lastBackupAt = last, hasLegacyBackupLabel = true, snoozedUntil = 0L, now = now),
    )
    assertNull(
      BackupReminder.evaluate(notes, lastBackupAt = last, hasLegacyBackupLabel = true, snoozedUntil = 0L, now = base + 29 * day),
    )
    assertNull(
      BackupReminder.evaluate(
        listOf(notes[0], notes[3]),
        lastBackupAt = last,
        hasLegacyBackupLabel = true,
        snoozedUntil = 0L,
        now = now,
      ),
    )
  }

  @Test fun neverBackedUpRequiresAtLeast10ActiveNotesAndOldestAtLeast14Days() {
    val now = base + 14 * day
    val ten = (1..10).map { i -> note("n$i", createdAt = base + (i - 1) * day) }
    assertEquals(
      BackupReminder.NeverBackedUp,
      BackupReminder.evaluate(ten, lastBackupAt = null, hasLegacyBackupLabel = false, snoozedUntil = 0L, now = now),
    )

    val ninePlusTrash = ten.take(9) + (11..13).map { i -> note("t$i", createdAt = base, trashedAt = base + day) }
    assertNull(
      BackupReminder.evaluate(ninePlusTrash, lastBackupAt = null, hasLegacyBackupLabel = false, snoozedUntil = 0L, now = now),
    )

    assertNull(
      BackupReminder.evaluate(ten, lastBackupAt = null, hasLegacyBackupLabel = false, snoozedUntil = 0L, now = base + 13 * day),
    )
  }

  @Test fun legacyBackupLabelWithoutTimestampIsTreatedAsUnknown() {
    val ten = (1..12).map { i -> note("n$i", createdAt = base) }
    assertNull(
      BackupReminder.evaluate(ten, lastBackupAt = null, hasLegacyBackupLabel = true, snoozedUntil = 0L, now = base + 40 * day),
    )
  }

  @Test fun snoozeAndBackwardsClockSuppressReminder() {
    val now = base + 40 * day
    val notes = (1..10).map { i -> note("n$i", createdAt = base, updatedAt = base + day) }

    assertNull(
      BackupReminder.evaluate(notes, lastBackupAt = base, hasLegacyBackupLabel = true, snoozedUntil = now + day, now = now),
    )
    assertEquals(
      BackupReminder.Outdated(base, 10),
      BackupReminder.evaluate(notes, lastBackupAt = base, hasLegacyBackupLabel = true, snoozedUntil = now, now = now),
    )
    assertNull(
      BackupReminder.evaluate(notes, lastBackupAt = now + day, hasLegacyBackupLabel = true, snoozedUntil = 0L, now = now),
    )
    assertNull(
      BackupReminder.evaluate(notes, lastBackupAt = null, hasLegacyBackupLabel = false, snoozedUntil = 0L, now = base - day),
    )
  }

  /** Notes which came from the app of before can have no date, and somebody has said «not now» with the clock a year ahead. */
  @Test fun aNoteWithoutADateAndAWrongClockDoNotSilenceItForEver() {
    val day = BackupReminder.DAY_MS
    val base = 1_760_000_000_000L
    val now = base + 20 * day
    val notes = List(10) { NoteInfo("n$it", "Nota $it", createdAt = if (it == 0) 0L else base, updatedAt = base) }
    fun look(snoozed: Long) = BackupReminder.evaluate(notes, lastBackupAt = null, hasLegacyBackupLabel = false, snoozedUntil = snoozed, now = now)
    assertEquals(BackupReminder.NeverBackedUp, look(0L))
    assertNull(look(now + 14 * day))
    assertEquals(BackupReminder.NeverBackedUp, look(now + 379 * day))
    assertNull("nobody knows since when", BackupReminder.evaluate(notes.map { it.copy(createdAt = 0L) }, null, false, 0L, now))
  }
}

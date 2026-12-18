package dev.pampa.pampanotes.quaderno

import org.junit.Assert.*
import org.junit.Test

class NoteAccessTest {
  @Test fun savingCannotRestoreAnOldGrantOrRevokeANewOne() {
    val saving = NoteAccess().beginChange("a")
    assertTrue(saving.protectedId == "a" && !saving.covered)
    val stopped = saving.stopped()
    assertTrue(stopped.covered)
    assertTrue(stopped.settle("a", true).covered)
    assertFalse(stopped.grant("a").settle("a", true).covered)
    assertTrue(saving.settle("a", null).covered)
    assertNull(stopped.settle("a", false).protectedId)
  }

  @Test fun anOldSaveCannotExposeANewSessionOrItsReference() {
    val state = NoteAccess().grant("b").beginChange("a").stopped().open("c", true)
    assertTrue(state.grants.isEmpty())
    assertEquals(state, state.settle("a", false))
    assertTrue(state.covered)
    assertTrue(state.grant("b").covered)
    assertTrue(state.grant("c").close("c").grants.isEmpty())
  }
}

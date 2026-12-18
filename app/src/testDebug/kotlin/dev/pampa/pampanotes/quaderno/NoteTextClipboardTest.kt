package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowClipboardManager
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [NoteTextClipboardTest.ClipboardShadow::class])
class NoteTextClipboardTest {
  @Implements(ClipboardManager::class)
  class ClipboardShadow : ShadowClipboardManager() {
    var hidden = false
    var ignoreWrites = false
    var denyWrites = false
    var denyClear = false
    var ignoreClear = false
    var reads = 0

    @Implementation override fun getPrimaryClipDescription(): ClipDescription? =
      if (hidden) null else super.getPrimaryClipDescription()

    @Implementation override fun getPrimaryClip(): ClipData? {
      reads++
      return super.getPrimaryClip()
    }

    @Implementation override fun setPrimaryClip(clip: ClipData?) {
      if (clip != null && ignoreWrites) return
      if (clip != null && denyWrites) throw SecurityException()
      super.setPrimaryClip(clip)
    }

    @Implementation(minSdk = 28) override fun clearPrimaryClip() {
      if (ignoreClear) return
      if (denyClear) throw SecurityException()
      super.clearPrimaryClip()
    }
  }

  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val system = requireNotNull(app.getSystemService(ClipboardManager::class.java))
  private val access = Shadow.extract<ClipboardShadow>(system)
  private val note = "private-note-id"
  private val body = "corpo riservato"
  private var locked = false
  private val view = NotebookTextView(app).apply {
    bind(PageText(body), dark = false)
    clipboardNoteId = note
    clipboardProtected = { locked }
    setSelection(0, body.length)
  }

  @After fun reset() {
    NoteTextClipboard.onCopied = {}
  }

  @Test fun cutChecksProtectionAtTheLastMomentAndPublishesBeforeNotifying() {
    var copies = 0
    NoteTextClipboard.onCopied = {
      assertSame(Looper.getMainLooper(), Looper.myLooper())
      assertEquals(body, system.primaryClip!!.getItemAt(0).text.toString())
      copies++
    }
    locked = true
    view.onTextContextMenuItem(android.R.id.cut)
    assertEquals(1, copies)
    assertEquals("", view.text.toString())
    val description = requireNotNull(system.primaryClipDescription)
    assertTrue(description.label.isNullOrEmpty())
    val extras = requireNotNull(description.extras)
    assertTrue(extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
    assertFalse(extras.toString().contains(body))
    assertFalse(extras.toString().contains(note))
    NoteTextClipboard.revoke(app, "another")
    assertTrue(system.hasPrimaryClip())
    NoteTextClipboard.revoke(app, note)
    assertFalse(system.hasPrimaryClip())
  }

  @Test fun anUnboundTextViewStillReportsASuccessfulCopyWithoutClaimingAnotherNote() {
    var copies = 0
    NoteTextClipboard.onCopied = { copies++ }
    view.clipboardNoteId = null
    view.onTextContextMenuItem(android.R.id.copy)
    assertEquals(1, copies)
    NoteTextClipboard.revoke(app, note)
    assertTrue(system.hasPrimaryClip())
  }

  @Test fun freeTextSurvivesFocusChangesButCanBeRevokedWhenTheNoteIsLocked() {
    view.onTextContextMenuItem(android.R.id.copy)
    assertFalse(system.primaryClipDescription!!.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
    NoteTextClipboard.retry(app)
    assertTrue(system.hasPrimaryClip())
    locked = true
    NoteTextClipboard.revoke(app, note)
    assertFalse(system.hasPrimaryClip())
  }

  @Test fun missingDescriptionThenDeniedClearStayPendingUntilFocusReturnsWithoutReadingText() {
    view.sensitiveClipboard = true
    view.onTextContextMenuItem(android.R.id.copy)
    assertTrue(system.primaryClipDescription!!.extras!!.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
    access.hidden = true
    NoteTextClipboard.revoke(app, note)
    assertTrue(system.hasPrimaryClip())
    access.hidden = false
    access.denyClear = true
    NoteTextClipboard.retry(app)
    assertTrue(system.hasPrimaryClip())
    access.denyClear = false
    NoteTextClipboard.retry(app)
    assertFalse(system.hasPrimaryClip())
    assertEquals(0, access.reads)
  }

  @Test fun foreignCopyOfExactlyTheSameTextIsNeverReadOrCleared() {
    locked = true
    view.onTextContextMenuItem(android.R.id.copy)
    access.hidden = true
    NoteTextClipboard.revoke(app, note)
    val foreign = ClipData.newPlainText("", body)
    system.setPrimaryClip(foreign)
    access.hidden = false
    NoteTextClipboard.retry(app)
    NoteTextClipboard.revoke(app, note)
    assertEquals(0, access.reads)
    assertSame(foreign, system.primaryClip)
  }

  @Test fun retryCannotRevokeANewerCopyEvenFromTheSameNote() {
    locked = true
    view.onTextContextMenuItem(android.R.id.copy)
    val previous = system.primaryClipDescription!!.extras!!.toString()
    access.hidden = true
    NoteTextClipboard.revoke(app, note)
    access.hidden = false
    view.onTextContextMenuItem(android.R.id.copy)
    assertNotEquals(previous, system.primaryClipDescription!!.extras!!.toString())
    NoteTextClipboard.retry(app)
    assertTrue(system.hasPrimaryClip())
    NoteTextClipboard.revoke(app, note)
    assertFalse(system.hasPrimaryClip())
  }

  @Test fun aClipboardManagerRepublishingTheSameDescriptionOwnsTheNewCopy() {
    view.onTextContextMenuItem(android.R.id.copy)
    val clip = requireNotNull(system.primaryClip)
    ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
    system.setPrimaryClip(clip)
    NoteTextClipboard.revoke(app, note)
    assertTrue(system.hasPrimaryClip())
  }

  @Test fun silentlyRejectedWriteDoesNotConsumeThePreviousCopyOrCutTheSelection() {
    view.onTextContextMenuItem(android.R.id.copy)
    access.ignoreWrites = true
    view.clipboardNoteId = "other"
    NoteTextClipboard.onCopied = { fail("Copia rifiutata") }
    view.onTextContextMenuItem(android.R.id.cut)
    assertEquals(body, view.text.toString())
    NoteTextClipboard.revoke(app, note)
    assertFalse(system.hasPrimaryClip())
  }

  @Test fun ignoredCutOnEmptyClipboardNeverDeletesTheSelectionOrReportsSuccess() {
    access.ignoreWrites = true
    var copies = 0
    NoteTextClipboard.onCopied = { copies++ }
    view.onTextContextMenuItem(android.R.id.cut)
    assertFalse(system.hasPrimaryClip())
    assertEquals(body, view.text.toString())
    assertEquals(0, copies)
  }

  @Test fun unreadableWriteDoesNotDisplaceThePreviousOwnerIfAndroidIgnoredIt() {
    view.onTextContextMenuItem(android.R.id.copy)
    access.hidden = true
    access.ignoreWrites = true
    view.clipboardNoteId = "other"
    view.onTextContextMenuItem(android.R.id.copy)
    NoteTextClipboard.revoke(app, note)
    access.hidden = false
    NoteTextClipboard.retry(app)
    assertFalse(system.hasPrimaryClip())
  }

  @Test fun successfulButUnreadableCutRetainsTheSourceAndCanStillBeRevoked() {
    access.hidden = true
    view.onTextContextMenuItem(android.R.id.cut)
    assertEquals(body, view.text.toString())
    assertTrue(system.hasPrimaryClip())
    NoteTextClipboard.revoke(app, note)
    access.hidden = false
    NoteTextClipboard.retry(app)
    assertFalse(system.hasPrimaryClip())
  }

  @Test fun delayedTextConfirmationDoesNotRetireANewerInternalCopy() {
    NoteTextClipboard.onCopied = InkClipboard::copiedText
    access.hidden = true
    view.onTextContextMenuItem(android.R.id.copy)
    access.ignoreWrites = true
    val ink = InkClipboard.copy(app, note, dev.pampa.pampanotes.core.quaderno.ink.InkClip.Content(
      emptyList(), emptyList(), 0f, 0f, 10f, 10f), null)
    try {
      access.hidden = false
      access.ignoreWrites = false
      NoteTextClipboard.retry(app)
      assertSame(ink, InkClipboard.entry)
    } finally { InkClipboard.clear(app) }
  }

  @Test fun ignoredSecondReservationDoesNotLoseTheFirstRevocation() {
    val ink = dev.pampa.pampanotes.core.quaderno.ink.InkClip.Content(emptyList(), emptyList(), 0f, 0f, 10f, 10f)
    InkClipboard.copy(app, note, ink, null)
    access.ignoreClear = true
    InkClipboard.clear(app)
    access.ignoreWrites = true
    InkClipboard.copy(app, "altra", ink, null)
    InkClipboard.clear(app)
    assertTrue(system.hasPrimaryClip())
    access.ignoreClear = false
    access.ignoreWrites = false
    InkClipboard.retry(app)
    assertFalse(system.hasPrimaryClip())
  }

  @Test fun afterFirstPositiveReadANewTimestampProtectsTheRepublishedClip() {
    access.hidden = true
    InkClipboard.copy(app, note, dev.pampa.pampanotes.core.quaderno.ink.InkClip.Content(
      emptyList(), emptyList(), 0f, 0f, 10f, 10f), null)
    InkClipboard.clear(app)
    access.hidden = false
    access.ignoreClear = true
    InkClipboard.retry(app)
    val reservation = requireNotNull(system.primaryClip)
    ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
    system.setPrimaryClip(reservation)
    access.ignoreClear = false
    InkClipboard.retry(app)
    assertTrue(system.hasPrimaryClip())
  }

  @Test fun silentRejectionOfTheInkClearIsRetriedAtNextFocus() {
    InkClipboard.copy(app, note, dev.pampa.pampanotes.core.quaderno.ink.InkClip.Content(
      emptyList(), emptyList(), 0f, 0f, 10f, 10f), null)
    access.ignoreClear = true
    InkClipboard.clear(app)
    assertTrue(system.hasPrimaryClip())
    access.ignoreClear = false
    InkClipboard.retry(app)
    assertFalse(system.hasPrimaryClip())
  }

  @Test fun silentlyIgnoredClearIsRetriedOnlyWhileTheSameCopyRemains() {
    view.onTextContextMenuItem(android.R.id.copy)
    access.ignoreClear = true
    NoteTextClipboard.revoke(app, note)
    assertTrue(system.hasPrimaryClip())
    access.ignoreClear = false
    NoteTextClipboard.retry(app)
    assertFalse(system.hasPrimaryClip())
  }

  @Test fun aStoppedViewCannotCopyCutOrPasteWhileWaitingForDisposal() {
    val other = ClipData.newPlainText("", "successiva")
    system.setPrimaryClip(other)
    view.clipboardAllowed = { false }
    view.onTextContextMenuItem(android.R.id.copy)
    view.onTextContextMenuItem(android.R.id.cut)
    view.onTextContextMenuItem(android.R.id.paste)
    assertEquals(body, view.text.toString())
    assertEquals(0, access.reads)
    assertSame(other, system.primaryClip)
  }

  @Test fun failedCutLeavesTheTextAndPreviousOwnerIntact() {
    locked = true
    view.onTextContextMenuItem(android.R.id.copy)
    var errors = 0
    view.clipboardNoteId = "other"
    view.clipboardError = { errors++ }
    NoteTextClipboard.onCopied = { fail("Copia fallita") }
    access.denyWrites = true
    view.onTextContextMenuItem(android.R.id.cut)
    assertEquals(1, errors)
    assertEquals(body, view.text.toString())
    NoteTextClipboard.revoke(app, note)
    assertFalse(system.hasPrimaryClip())
  }

  @Test @Config(sdk = [26]) fun oldAndroidOverwritesOnlyOurCopyWithEmptyText() {
    locked = true
    view.onTextContextMenuItem(android.R.id.copy)
    NoteTextClipboard.revoke(app, note)
    assertEquals("", system.primaryClip!!.getItemAt(0).text.toString())
  }
}

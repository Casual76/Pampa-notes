package dev.pampa.pampanotes.ui.settings

import android.content.Context
import android.net.Uri
import androidx.work.Data
import androidx.work.WorkInfo
import androidx.work.workDataOf
import dev.pampa.pampanotes.core.backup.BackupManifest
import dev.pampa.pampanotes.core.backup.BackupService
import dev.pampa.pampanotes.core.db.SyncDao
import dev.pampa.pampanotes.core.settings.PampaSettings
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.core.sync.SyncApi
import dev.pampa.pampanotes.core.sync.SyncRepository
import dev.pampa.pampanotes.security.RecordingsLockState
import dev.pampa.pampanotes.work.AlignmentScheduler
import dev.pampa.pampanotes.work.SyncWorker
import dev.pampa.pampanotes.work.WorkScheduler
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Fase1SettingsHardeningTest {

  private val mainDispatcher = StandardTestDispatcher()

  @Before
  fun setUp() {
    Dispatchers.setMain(mainDispatcher)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun backupViewModel_confirmRestoreConsumesPendingSynchronously_andRejectsRepeatConfirmOrCancel() = runTest {
    val context = mockk<Context>(relaxed = true)
    val service = mockk<BackupService>(relaxed = true)
    val settings = mockk<PampaSettingsStore>(relaxed = true)
    val work = mockk<WorkScheduler>(relaxed = true)
    val alignment = mockk<AlignmentScheduler>(relaxed = true)
    val uri = mockk<Uri>(relaxed = true)
    val manifest = BackupManifest(createdAt = 1_700_000_000_000L, app = "Pampa Notes", databaseVersion = 1)
    val restoreGate = CompletableDeferred<BackupManifest>()

    coEvery { settings.current() } returns PampaSettings()
    coEvery { service.preview(any(), any(), any()) } returns manifest
    coEvery { service.inspect(uri) } returns manifest
    coEvery { service.restore(uri, any()) } coAnswers { restoreGate.await() }

    val recordingsLock = mockk<RecordingsLockState>(relaxed = true)
    every { recordingsLock.unlocked } returns MutableStateFlow(false)
    every { settings.settings } returns flowOf(PampaSettings())

    val viewModel = BackupViewModel(context, service, settings, work, alignment, recordingsLock)
    advanceUntilIdle()

    viewModel.inspect(uri)
    advanceUntilIdle()
    assertEquals(BackupStage.CONFIRMING, viewModel.uiState.value.stage)
    assertEquals(manifest, viewModel.uiState.value.pending)

    // Synchronous transition: pending is consumed and stage becomes RESTORING immediately.
    viewModel.confirmRestore()
    assertEquals(BackupStage.RESTORING, viewModel.uiState.value.stage)
    assertNull(viewModel.uiState.value.pending)

    // Repeat confirm and cancel while restoring must be ignored.
    viewModel.confirmRestore()
    viewModel.cancelRestore()
    assertEquals(BackupStage.RESTORING, viewModel.uiState.value.stage)

    restoreGate.complete(manifest)
    advanceUntilIdle()
    assertEquals(BackupStage.RESTARTING, viewModel.uiState.value.stage)
    assertEquals(manifest, viewModel.uiState.value.restored)
    coVerify(exactly = 1) { service.restore(uri, any()) }
  }

  @Test
  fun backupViewModel_secondInspectInvalidatesPriorConfirmation_andCancellationDoesNotClobberState() = runTest {
    val context = mockk<Context>(relaxed = true)
    val service = mockk<BackupService>(relaxed = true)
    val settings = mockk<PampaSettingsStore>(relaxed = true)
    val work = mockk<WorkScheduler>(relaxed = true)
    val alignment = mockk<AlignmentScheduler>(relaxed = true)
    val firstUri = mockk<Uri>(relaxed = true)
    val secondUri = mockk<Uri>(relaxed = true)
    val firstManifest = BackupManifest(createdAt = 1_700_000_000_000L, app = "Pampa Notes", databaseVersion = 1)
    val secondManifest = BackupManifest(createdAt = 1_700_000_100_000L, app = "Pampa Notes", databaseVersion = 1)
    val secondGate = CompletableDeferred<BackupManifest>()

    coEvery { settings.current() } returns PampaSettings()
    coEvery { service.preview(any(), any(), any()) } returns firstManifest
    coEvery { service.inspect(firstUri) } returns firstManifest
    coEvery { service.inspect(secondUri) } coAnswers { secondGate.await() }

    val recordingsLock = mockk<RecordingsLockState>(relaxed = true)
    every { recordingsLock.unlocked } returns MutableStateFlow(false)
    every { settings.settings } returns flowOf(PampaSettings())

    val viewModel = BackupViewModel(context, service, settings, work, alignment, recordingsLock)
    advanceUntilIdle()

    viewModel.inspect(firstUri)
    advanceUntilIdle()
    assertEquals(BackupStage.CONFIRMING, viewModel.uiState.value.stage)

    // Starting a second inspection invalidates the prior confirmation synchronously.
    viewModel.inspect(secondUri)
    assertEquals(BackupStage.IDLE, viewModel.uiState.value.stage)
    assertNull(viewModel.uiState.value.pending)
    // Confirming while second inspection is pending is ignored (first URI was invalidated).
    viewModel.confirmRestore()
    assertEquals(BackupStage.IDLE, viewModel.uiState.value.stage)

    secondGate.complete(secondManifest)
    advanceUntilIdle()
    assertEquals(BackupStage.CONFIRMING, viewModel.uiState.value.stage)
    assertEquals(secondManifest, viewModel.uiState.value.pending)
  }

  @Test
  fun syncViewModel_requeuedRunNeverShowsPreviousSuccess_andCompletesOnTrackedRunId() = runTest {
    val settingsStore = mockk<PampaSettingsStore>(relaxed = true)
    val scheduler = mockk<WorkScheduler>(relaxed = true)
    val alignment = mockk<AlignmentScheduler>(relaxed = true)
    val api = mockk<SyncApi>(relaxed = true)
    val accountSignIn = mockk<AccountSignIn>(relaxed = true)
    val repository = mockk<SyncRepository>(relaxed = true)
    val syncDao = mockk<SyncDao>(relaxed = true)

    val priorWork = mockWorkInfo(
      id = UUID.randomUUID(),
      state = WorkInfo.State.SUCCEEDED,
      outputData = workDataOf(SyncWorker.KEY_PUSHED to 2, SyncWorker.KEY_PULLED to 1),
      runAttemptCount = 0,
    )
    val trackedId = UUID.randomUUID()
    val allSyncFlow = MutableStateFlow(listOf(priorWork))
    val trackedFlow = MutableStateFlow<WorkInfo?>(
      mockWorkInfo(trackedId, WorkInfo.State.ENQUEUED, Data.EMPTY, runAttemptCount = 0),
    )

    every { settingsStore.settings } returns flowOf(PampaSettings(syncEnabled = true, syncServerUrl = "https://sync.example", syncHasToken = true))
    every { settingsStore.syncForeignOwner } returns flowOf("")
    every { syncDao.observeOutboxCount() } returns flowOf(0)
    every { scheduler.observeSync() } returns allSyncFlow
    every { scheduler.syncNow(force = true) } returns trackedId
    every { scheduler.observeWork(trackedId) } returns trackedFlow

    val viewModel = SyncViewModel(settingsStore, scheduler, alignment, api, accountSignIn, repository, syncDao)
    advanceUntilIdle()
    assertEquals(SyncButtonState.IDLE, viewModel.uiState.value.buttonState)

    // User triggers a new sync while a prior successful sync exists in TAG_SYNC history.
    viewModel.syncNow()
    advanceUntilIdle()
    assertEquals(SyncButtonState.WORKING, viewModel.uiState.value.buttonState)

    // Work starts running, then loses connectivity and WorkManager requeues (ENQUEUED, attempt > 0).
    trackedFlow.value = mockWorkInfo(trackedId, WorkInfo.State.RUNNING, Data.EMPTY, runAttemptCount = 0)
    advanceUntilIdle()
    assertEquals(SyncButtonState.WORKING, viewModel.uiState.value.buttonState)

    trackedFlow.value = mockWorkInfo(trackedId, WorkInfo.State.ENQUEUED, Data.EMPTY, runAttemptCount = 1)
    advanceUntilIdle()
    assertEquals(SyncButtonState.FAILED, viewModel.uiState.value.buttonState)

    // Once the tracked run actually succeeds with output data, button transitions to SUCCEEDED.
    trackedFlow.value = mockWorkInfo(
      trackedId,
      WorkInfo.State.SUCCEEDED,
      workDataOf(SyncWorker.KEY_PUSHED to 1, SyncWorker.KEY_PULLED to 0),
      runAttemptCount = 1,
    )
    advanceUntilIdle()
    assertEquals(SyncButtonState.SUCCEEDED, viewModel.uiState.value.buttonState)
  }

  private fun mockWorkInfo(
    id: UUID,
    state: WorkInfo.State,
    outputData: Data,
    runAttemptCount: Int,
  ): WorkInfo = mockk {
    every { this@mockk.id } returns id
    every { this@mockk.state } returns state
    every { this@mockk.outputData } returns outputData
    every { this@mockk.runAttemptCount } returns runAttemptCount
  }
}

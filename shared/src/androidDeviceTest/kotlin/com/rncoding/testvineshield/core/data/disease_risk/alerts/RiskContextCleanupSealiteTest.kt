package com.rncoding.testvineshield.core.data.disease_risk.alerts
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
class RiskContextCleanupSealiteTest {
 private suspend fun runCheck(action:suspend RiskContextCleanupChecks.()->Unit)=withContext(Dispatchers.IO) {
  val root=File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,"context-cleanup-${UUID.randomUUID()}");check(root.mkdirs())
  try {
   io.github.pasichdev.sealite.SealiteKey.raw(ByteArray(32){7}).use {key ->io.github.pasichdev.sealite.SealiteDriver(key).use {driver ->val checks=RiskContextCleanupChecks(driver,File(root,"cleanup.db").absolutePath);checks.initialize();action(checks)}}
  } finally {check(root.deleteRecursively())}
 }
 @Test fun legacyCleanupReproducesLostHistoryReferences()=runTest {runCheck {legacyCleanupReproducesLostHistoryReferences()}}
 @Test fun createIfNotExistsCannotReplaceLegacyBehavior()=runTest {runCheck {createIfNotExistsCannotReplaceLegacyBehavior()}}
 @Test fun replacementChangesOnlyTriggerDefinition()=runTest {runCheck {replacementChangesOnlyTriggerDefinition()}}
 @Test fun latitudeEditPreservesReceiptAndAttemptReferences()=runTest {runCheck {latitudeEditPreservesReceiptAndAttemptReferences()}}
 @Test fun longitudeEditUsesPreservingCleanup()=runTest {runCheck {longitudeEditUsesPreservingCleanup()}}
 @Test fun timezoneEditUsesPreservingCleanup()=runTest {runCheck {timezoneEditUsesPreservingCleanup()}}
 @Test fun ownerColumnEditDoesNotSeverHistoryLinks()=runTest {runCheck {ownerColumnEditDoesNotSeverHistoryLinks()}}
 @Test fun sameLatitudeDoesNotRunCleanup()=runTest {runCheck {sameLatitudeDoesNotRunCleanup()}}
 @Test fun sameLongitudeDoesNotRunCleanup()=runTest {runCheck {sameLongitudeDoesNotRunCleanup()}}
 @Test fun sameTimezoneDoesNotRunCleanup()=runTest {runCheck {sameTimezoneDoesNotRunCleanup()}}
 @Test fun sameOwnerDoesNotRunCleanup()=runTest {runCheck {sameOwnerDoesNotRunCleanup()}}
 @Test fun sameAllContextColumnsDoesNotRunCleanup()=runTest {runCheck {sameAllContextColumnsDoesNotRunCleanup()}}
 @Test fun nameEditKeepsExistingCleanupSemantics()=runTest {runCheck {nameEditKeepsExistingCleanupSemantics()}}
 @Test fun elevationEditIsNotAddedToLegacyTrigger()=runTest {runCheck {elevationEditIsNotAddedToLegacyTrigger()}}
 @Test fun unlinkedEvaluationIsStillRemovedWithNullReferences()=runTest {runCheck {unlinkedEvaluationIsStillRemovedWithNullReferences()}}
 @Test fun bothReferenceKindsPreserveOneEvaluation()=runTest {runCheck {bothReferenceKindsPreserveOneEvaluation()}}
 @Test fun candidateDoesNotRewriteJournalOrPendingRecords()=runTest {runCheck {candidateDoesNotRewriteJournalOrPendingRecords()}}
 @Test fun generationRotatesOnlyForChangedVineyard()=runTest {runCheck {generationRotatesOnlyForChangedVineyard()}}
 @Test fun resetStillClearsOnlyChangedVineyardStateAndCalculations()=runTest {runCheck {resetStillClearsOnlyChangedVineyardStateAndCalculations()}}
 @Test fun legacyActiveAlertsAreInvalidatedWithoutReopeningClosedRows()=runTest {runCheck {legacyActiveAlertsAreInvalidatedWithoutReopeningClosedRows()}}
 @Test fun oldWeatherAndProvenanceAreNotRelabeledOrDeleted()=runTest {runCheck {oldWeatherAndProvenanceAreNotRelabeledOrDeleted()}}
 @Test fun linkedEvaluationBytesAndSequenceArePreserved()=runTest {runCheck {linkedEvaluationBytesAndSequenceArePreserved()}}
 @Test fun credentialsAreNeverModifiedByCleanup()=runTest {runCheck {credentialsAreNeverModifiedByCleanup()}}
 @Test fun failureAfterSourceUpdateRollsBackAllTriggerEffects()=runTest {runCheck {failureAfterSourceUpdateRollsBackAllTriggerEffects()}}
 @Test fun cancellationAfterSourceUpdateRollsBackAllTriggerEffects()=runTest {runCheck {cancellationAfterSourceUpdateRollsBackAllTriggerEffects()}}
 @Test fun replacementDropFailureRollsBackLegacyTrigger()=runTest {runCheck {replacementDropFailureRollsBackLegacyTrigger()}}
 @Test fun replacementCreateFailureRollsBackLegacyTrigger()=runTest {runCheck {replacementCreateFailureRollsBackLegacyTrigger()}}
 @Test fun missingExpectedTriggerStopsReplacement()=runTest {runCheck {missingExpectedTriggerStopsReplacement()}}
 @Test fun replacementSurvivesReopen()=runTest {runCheck {replacementSurvivesReopen()}}
 @Test fun walReaderSeesAtomicOldThenNewState()=runTest {runCheck {walReaderSeesAtomicOldThenNewState()}}
 @Test fun updateThatMatchesNoVineyardIsNoOp()=runTest {runCheck {updateThatMatchesNoVineyardIsNoOp()}}
 @Test fun historicalFixtureRestoresTriggerBeforeRemovingRuntimeTable()=runTest {runCheck {historicalFixtureRestoresTriggerBeforeRemovingRuntimeTable()}}
 @Test fun historicalFixtureCanRenameTableAfterRuntimeRemoval()=runTest {runCheck {historicalFixtureCanRenameTableAfterRuntimeRemoval()}}
 @Test fun retainedNewTriggerReproducesHistoricalFixtureRenameFailure()=runTest {runCheck {retainedNewTriggerReproducesHistoricalFixtureRenameFailure()}}
}

package com.rncoding.testvineshield.core.data.disease_risk.alerts

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class RiskAlertJournalPersistenceTest {
    private suspend fun runCheck(action: suspend RiskAlertJournalChecks.() -> Unit) = withContext(Dispatchers.IO) {
        val root=File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,"risk-alert-test-${UUID.randomUUID()}")
        check(root.mkdirs())
        try {
            val checks=RiskAlertJournalChecks(BundledSQLiteDriver(),File(root,"journal.sqlite").absolutePath)
            checks.initialize();action(checks)
        } finally { check(root.deleteRecursively()) }
    }
    @Test fun commitAndReopen() = runTest { runCheck { commitAndReopen() } }
    @Test fun duplicateDoesNotWriteAgain() = runTest { runCheck { duplicateDoesNotWriteAgain() } }
    @Test fun newerCursorRejectsDelayedResult() = runTest { runCheck { newerCursorRejectsDelayedResult() } }
    @Test fun sameWindowCorrectionAndOldRetryPreserveLatest() = runTest { runCheck { sameWindowCorrectionAndOldRetryPreserveLatest() } }
    @Test fun lateReceiptFailureRollsBackWholeUnit() = runTest { runCheck { lateReceiptFailureRollsBackWholeUnit() } }
    @Test fun auditFailureRollsBackEpisodeAndEvaluation() = runTest { runCheck { auditFailureRollsBackEpisodeAndEvaluation() } }
    @Test fun cancellationAfterEvaluationRollsBack() = runTest { runCheck { cancellationAfterEvaluationRollsBack() } }
    @Test fun authorizationLossAfterWritesRollsBack() = runTest { runCheck { authorizationLossAfterWritesRollsBack() } }
    @Test fun wrongOwnerAndBlockAreRejected() = runTest { runCheck { wrongOwnerAndBlockAreRejected() } }
    @Test fun changedInputSnapshotDoesNotWrite() = runTest { runCheck { changedInputSnapshotDoesNotWrite() } }
    @Test fun concurrentWorkersProduceOneReceipt() = runTest { runCheck { concurrentWorkersProduceOneReceipt() } }
    @Test fun reviewAndEscalationPersistSeparatelyFromConditions() = runTest { runCheck { reviewAndEscalationPersistSeparatelyFromConditions() } }
    @Test fun invalidationAndSourceMutationAreAtomic() = runTest { runCheck { invalidationAndSourceMutationAreAtomic() } }
    @Test fun fingerprintBodyConflictIsRejected() = runTest { runCheck { fingerprintBodyConflictIsRejected() } }
    @Test fun missingEpisodeCannotBeSilentlyOverwritten() = runTest { runCheck { missingEpisodeCannotBeSilentlyOverwritten() } }
    @Test fun malformedStoredPayloadBlocksFurtherWrites() = runTest { runCheck { malformedStoredPayloadBlocksFurtherWrites() } }
    @Test fun deletingEvaluationRetainsCapturedProvenance() = runTest { runCheck { deletingEvaluationRetainsCapturedProvenance() } }
    @Test fun parentDeletionCascadesOnlyJournalGraph() = runTest { runCheck { parentDeletionCascadesOnlyJournalGraph() } }
    @Test fun updateFailurePreservesReviewedPriorState() = runTest { runCheck { updateFailurePreservesReviewedPriorState() } }
    @Test fun mismatchedEvaluationCannotBeAttachedToReceipt() = runTest { runCheck { mismatchedEvaluationCannotBeAttachedToReceipt() } }
    @Test fun privateCatalogueMustBelongToOwnerWorkspace() = runTest { runCheck { privateCatalogueMustBelongToOwnerWorkspace() } }
    @Test fun duplicateDoesNotBypassCurrentAuthority() = runTest { runCheck { duplicateDoesNotBypassCurrentAuthority() } }
    @Test fun portableHistoryPreservesOriginAndRemainsInert() = runTest { runCheck { portableHistoryPreservesOriginAndRemainsInert() } }
    @Test fun productionStateCodecPersistsAlongsideJournal() = runTest { runCheck { productionStateCodecPersistsAlongsideJournal() } }
    @Test fun productionDuplicateDoesNotAdvanceStateAgain() = runTest { runCheck { productionDuplicateDoesNotAdvanceStateAgain() } }
    @Test fun productionReceiptFailureRollsBackActualState() = runTest { runCheck { productionReceiptFailureRollsBackActualState() } }
    @Test fun productionStateFailureRollsBackEvaluation() = runTest { runCheck { productionStateFailureRollsBackEvaluation() } }
    @Test fun productionAuditFailureRestoresPriorState() = runTest { runCheck { productionAuditFailureRestoresPriorState() } }
    @Test fun productionNullNextStateRetainsExistingState() = runTest { runCheck { productionNullNextStateRetainsExistingState() } }
    @Test fun productionInvalidStateIsRejectedBeforeWrites() = runTest { runCheck { productionInvalidStateIsRejectedBeforeWrites() } }
    @Test fun productionWrongStateTypeIsRejectedBeforeWrites() = runTest { runCheck { productionWrongStateTypeIsRejectedBeforeWrites() } }
    @Test fun productionNonfiniteNativeValueIsRejected() = runTest { runCheck { productionNonfiniteNativeValueIsRejected() } }
    @Test fun productionModelStateErrorIsRejected() = runTest { runCheck { productionModelStateErrorIsRejected() } }
    @Test fun productionCancellationAfterStateWriteRollsBack() = runTest { runCheck { productionCancellationAfterStateWriteRollsBack() } }
    @Test fun productionStateUpdateKeepsDependentRows() = runTest { runCheck { productionStateUpdateKeepsDependentRows() } }
    @Test fun productionChangedSnapshotDoesNotWriteState() = runTest { runCheck { productionChangedSnapshotDoesNotWriteState() } }
}

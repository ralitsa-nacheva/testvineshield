package com.rncoding.testvineshield.core.data.disease_risk.alerts
import io.github.pasichdev.sealite.*
import androidx.sqlite.SQLiteDriver
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
class RiskInputSnapshotSealiteTest {
 private suspend fun runCheck(action:suspend RiskInputSnapshotChecks.()->Unit)=withContext(Dispatchers.IO) {
  val root=File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,"risk-snapshot-${UUID.randomUUID()}");check(root.mkdirs())
  try { SealiteKey.raw(ByteArray(32) { 37 }).use { key -> SealiteDriver(key).use { driver ->
   var first=true;val fixture=object : SQLiteDriver { override fun open(fileName:String)=driver.open(fileName,if(first) { first=false;6 } else 2) }
   val checks=RiskInputSnapshotChecks(fixture,File(root,"snapshot.db").absolutePath,AndroidRiskAlertSha256);checks.initialize();action(checks)
  } } }
  finally { check(root.deleteRecursively()) }
 }
 @Test fun unchangedInputCommitsViaRealWriter()=runTest { runCheck { unchangedInputCommitsViaRealWriter() } }
 @Test fun amendedWeatherRejectsStaleResult()=runTest { runCheck { amendedWeatherRejectsStaleResult() } }
 @Test fun changedGenerationRejectsEvenIdenticalWeather()=runTest { runCheck { changedGenerationRejectsEvenIdenticalWeather() } }
 @Test fun disabledConfigurationRejectsStaleResult()=runTest { runCheck { disabledConfigurationRejectsStaleResult() } }
 @Test fun changedStateRejectsStaleResult()=runTest { runCheck { changedStateRejectsStaleResult() } }
 @Test fun insertedOccurrenceRejectsStaleResult()=runTest { runCheck { insertedOccurrenceRejectsStaleResult() } }
 @Test fun newStageObservationRejectsStaleResult()=runTest { runCheck { newStageObservationRejectsStaleResult() } }
 @Test fun changedOwnerRejectsStaleResult()=runTest { runCheck { changedOwnerRejectsStaleResult() } }
 @Test fun deletedBlockRejectsStaleResult()=runTest { runCheck { deletedBlockRejectsStaleResult() } }
 @Test fun unrelatedOwnerChangeDoesNotReject()=runTest { runCheck { unrelatedOwnerChangeDoesNotReject() } }
 @Test fun consumedTicketCannotWriteTwice()=runTest { runCheck { consumedTicketCannotWriteTwice() } }
 @Test fun foreignIssuerCannotUseTicket()=runTest { runCheck { foreignIssuerCannotUseTicket() } }
 @Test fun wrongEvaluationScopeCannotBeCommitted()=runTest { runCheck { wrongEvaluationScopeCannotBeCommitted() } }
 @Test fun partialInputRemainsTypedAndCannotCommit()=runTest { runCheck { partialInputRemainsTypedAndCannotCommit() } }
 @Test fun missingScopeStopsBeforeFactory()=runTest { runCheck { missingScopeStopsBeforeFactory() } }
 @Test fun callerCannotMutateRetainedWeatherList()=runTest { runCheck { callerCannotMutateRetainedWeatherList() } }
 @Test fun privateDiseaseOtherWorkspaceIsRejected()=runTest { runCheck { privateDiseaseOtherWorkspaceIsRejected() } }
 @Test fun oversizedStateFailsBeforeDaoMaterialization()=runTest { runCheck { oversizedStateFailsBeforeDaoMaterialization() } }
 @Test fun malformedUtf8FailsBeforeFactory()=runTest { runCheck { malformedUtf8FailsBeforeFactory() } }
 @Test fun malformedUtf8AmendmentCannotCollapseDuringCommit()=runTest { runCheck { malformedUtf8AmendmentCannotCollapseDuringCommit() } }
 @Test fun concurrentUseOfOneTicketCommitsOnlyOnce()=runTest { runCheck { concurrentUseOfOneTicketCommitsOnlyOnce() } }
 @Test fun cancellationBeforeCommitRollsBackAndConsumesTicket()=runTest { runCheck { cancellationBeforeCommitRollsBackAndConsumesTicket() } }
 @Test fun activeSessionOwnerCommitsActualWriter()=runTest { runCheck { activeSessionOwnerCommitsActualWriter() } }
 @Test fun logoutAfterCapturePreventsActualWriter()=runTest { runCheck { logoutAfterCapturePreventsActualWriter() } }
 @Test fun reloginSameAccountDoesNotReviveCapturedRisk()=runTest { runCheck { reloginSameAccountDoesNotReviveCapturedRisk() } }
 @Test fun loggedOutCaptureStopsBeforeFactory()=runTest { runCheck { loggedOutCaptureStopsBeforeFactory() } }
 @Test fun wrongSessionOwnerStopsBeforeFactory()=runTest { runCheck { wrongSessionOwnerStopsBeforeFactory() } }
 @Test fun genuineActivityRetainsCapturedRiskAuthority()=runTest { runCheck { genuineActivityRetainsCapturedRiskAuthority() } }
 @Test fun inheritedOriginalPermitCommitsActualWriter()=runTest { runCheck { inheritedOriginalPermitCommitsActualWriter() } }
 @Test fun inheritedRevokedPermitCannotAcquireFreshAuthority()=runTest { runCheck { inheritedRevokedPermitCannotAcquireFreshAuthority() } }
 @Test fun inheritedForeignIssuerCannotFallBackToCurrentSession()=runTest { runCheck { inheritedForeignIssuerCannotFallBackToCurrentSession() } }
 @Test fun inheritedPermitCannotCrossVineyardScope()=runTest { runCheck { inheritedPermitCannotCrossVineyardScope() } }
 @Test fun originalWorkerAuthorizationSurvivesOnlyUntilLogout()=runTest { runCheck { originalWorkerAuthorizationSurvivesOnlyUntilLogout() } }
 @Test fun originalWorkerAuthorizationUsesActualOwnerPermit()=runTest { runCheck { originalWorkerAuthorizationUsesActualOwnerPermit() } }
 @Test fun foregroundCarriesPermitThroughWeatherAndRisk()=runTest { runCheck { foregroundCarriesPermitThroughWeatherAndRisk() } }
 @Test fun foregroundLogoutDuringRefreshCannotAdoptNewSession()=runTest { runCheck { foregroundLogoutDuringRefreshCannotAdoptNewSession() } }
    @Test fun newGrantRejectsPreviouslyOffCapture() = runTest { runCheck { newGrantRejectsPreviouslyOffCapture() } }
    @Test fun explicitOffDecisionRejectsMissingDecisionCapture() = runTest { runCheck { explicitOffDecisionRejectsMissingDecisionCapture() } }
    @Test fun revocationRejectsGrantedCapture() = runTest { runCheck { revocationRejectsGrantedCapture() } }
    @Test fun revokeAndGrantAgainCannotReviveOldCapture() = runTest { runCheck { revokeAndGrantAgainCannotReviveOldCapture() } }
    @Test fun unchangedGrantAllowsNormalRiskSave() = runTest { runCheck { unchangedGrantAllowsNormalRiskSave() } }
    @Test fun unchangedExplicitOffAllowsNormalRiskSave() = runTest { runCheck { unchangedExplicitOffAllowsNormalRiskSave() } }
    @Test fun identicalDecisionNoOpDoesNotRejectCapture() = runTest { runCheck { identicalDecisionNoOpDoesNotRejectCapture() } }
    @Test fun missingAuditHeadStopsBeforeInputFactory() = runTest { runCheck { missingAuditHeadStopsBeforeInputFactory() } }
    @Test fun auditHeadChangeAfterCapturePreventsSave() = runTest { runCheck { auditHeadChangeAfterCapturePreventsSave() } }
    @Test fun deletedConsentAfterCapturePreventsSave() = runTest { runCheck { deletedConsentAfterCapturePreventsSave() } }
    @Test fun systemRecipeRevocationRejectsCapture() = runTest { runCheck { systemRecipeRevocationRejectsCapture() } }
    @Test fun priorAuditHistoryChangeDoesNotReplaceCurrentHead() = runTest { runCheck { priorAuditHistoryChangeDoesNotReplaceCurrentHead() } }
    @Test fun unrelatedOwnerConsentDoesNotRejectCapture() = runTest { runCheck { unrelatedOwnerConsentDoesNotRejectCapture() } }
    @Test fun attemptIsDurableBeforeAnyEvaluation() = runTest { runCheck { attemptIsDurableBeforeAnyEvaluation() } }
    @Test fun repeatedCaptureKeyIsIdempotent() = runTest { runCheck { repeatedCaptureKeyIsIdempotent() } }
    @Test fun captureKeyBodyConflictCannotOverwrite() = runTest { runCheck { captureKeyBodyConflictCannotOverwrite() } }
    @Test fun changedConsentPreventsAttemptCapture() = runTest { runCheck { changedConsentPreventsAttemptCapture() } }
    @Test fun changedSourcePreventsAttemptCapture() = runTest { runCheck { changedSourcePreventsAttemptCapture() } }
    @Test fun wrongPreviousStatePreventsAttemptCapture() = runTest { runCheck { wrongPreviousStatePreventsAttemptCapture() } }
    @Test fun attemptInsertRollsBackOnFailure() = runTest { runCheck { attemptInsertRollsBackOnFailure() } }
    @Test fun attemptInsertRollsBackOnCancellation() = runTest { runCheck { attemptInsertRollsBackOnCancellation() } }
    @Test fun attemptHistoryKeepsOriginAndRejectsLegacyKinds() = runTest { runCheck { attemptHistoryKeepsOriginAndRejectsLegacyKinds() } }
    @Test fun attemptHistoryBoundsFailWithoutTruncation() = runTest { runCheck { attemptHistoryBoundsFailWithoutTruncation() } }
    @Test fun attemptHistoryDoesNotLeakAcrossOwners() = runTest { runCheck { attemptHistoryDoesNotLeakAcrossOwners() } }
    @Test fun attemptTableRejectsImpossibleTerminalState() = runTest { runCheck { attemptTableRejectsImpossibleTerminalState() } }
    @Test fun attemptTerminalHistoryUsesAnotherRevisionKey() = runTest { runCheck { attemptTerminalHistoryUsesAnotherRevisionKey() } }
    @Test fun protectionComparisonSupportsHistoryCapsuleBudget() = runTest { runCheck { protectionComparisonSupportsHistoryCapsuleBudget() } }

 @Test fun atomicCompletionPersistsEveryLinkedRow()=runTest { runCheck { atomicCompletionPersistsEveryLinkedRow() } }
 @Test fun negativeCompletionStoresCursorWithoutEpisode()=runTest { runCheck { negativeCompletionStoresCursorWithoutEpisode() } }
 @Test fun lowConfidenceCompletionStoresUnavailableCursor()=runTest { runCheck { lowConfidenceCompletionStoresUnavailableCursor() } }
 @Test fun completionTicketIsSingleUse()=runTest { runCheck { completionTicketIsSingleUse() } }
 @Test fun foreignCompletionIssuerIsRejected()=runTest { runCheck { foreignCompletionIssuerIsRejected() } }
 @Test fun duplicateCaptureNeverIssuesExecutionTicket()=runTest { runCheck { duplicateCaptureNeverIssuesExecutionTicket() } }
 @Test fun completionRejectsWrongResultScope()=runTest { runCheck { completionRejectsWrongResultScope() } }
 @Test fun completionRejectsWrongResultTime()=runTest { runCheck { completionRejectsWrongResultTime() } }
 @Test fun revokedConsentOnlyInvalidatesAttempt()=runTest { runCheck { revokedConsentOnlyInvalidatesAttempt() } }
 @Test fun changedSourceOnlyInvalidatesAttempt()=runTest { runCheck { changedSourceOnlyInvalidatesAttempt() } }
 @Test fun changedOwnerCannotCompleteOrRewriteAttempt()=runTest { runCheck { changedOwnerCannotCompleteOrRewriteAttempt() } }
 @Test fun deniedOriginalAuthorityCannotCaptureAttempt()=runTest { runCheck { deniedOriginalAuthorityCannotCaptureAttempt() } }
 @Test fun deniedOriginalAuthorityCannotCompleteAttempt()=runTest { runCheck { deniedOriginalAuthorityCannotCompleteAttempt() } }
 @Test fun failureAfterEvaluationRollsBackCompletion()=runTest { runCheck { failureAfterEvaluationRollsBackCompletion() } }
 @Test fun failureAfterStreamRollsBackCompletion()=runTest { runCheck { failureAfterStreamRollsBackCompletion() } }
 @Test fun failureAfterReceiptRollsBackCompletion()=runTest { runCheck { failureAfterReceiptRollsBackCompletion() } }
 @Test fun failureAfterEpisodeRollsBackCompletion()=runTest { runCheck { failureAfterEpisodeRollsBackCompletion() } }
 @Test fun failureAfterAuditRollsBackCompletion()=runTest { runCheck { failureAfterAuditRollsBackCompletion() } }
 @Test fun failureAfterTerminalRollsBackCompletion()=runTest { runCheck { failureAfterTerminalRollsBackCompletion() } }
 @Test fun cancellationAfterReceiptRollsBackCompletion()=runTest { runCheck { cancellationAfterReceiptRollsBackCompletion() } }
 @Test fun stateAndJournalAreCommittedTogether()=runTest { runCheck { stateAndJournalAreCommittedTogether() } }
 @Test fun failureAfterStateRollsBackCompletion()=runTest { runCheck { failureAfterStateRollsBackCompletion() } }
 @Test fun identicalConcurrentCapturesUseOneReceipt()=runTest { runCheck { identicalConcurrentCapturesUseOneReceipt() } }
 @Test fun digestCollisionCannotOverwriteCanonicalInput()=runTest { runCheck { digestCollisionCannotOverwriteCanonicalInput() } }
 @Test fun identityExcludesCaptureAndCalculationMetadata()=runTest { runCheck { identityExcludesCaptureAndCalculationMetadata() } }
 @Test fun identityIncludesPreviousStateSourcePolicyAndConsent()=runTest { runCheck { identityIncludesPreviousStateSourcePolicyAndConsent() } }
 @Test fun oversizedCanonicalIdentityFailsBeforeAttemptInsert()=runTest { runCheck { oversizedCanonicalIdentityFailsBeforeAttemptInsert() } }
 @Test fun platformSha256MatchesStandardVectors()=runTest { runCheck { platformSha256MatchesStandardVectors() } }
 @Test fun badDigestLengthFailsBeforeAttemptInsert()=runTest { runCheck { badDigestLengthFailsBeforeAttemptInsert() } }

 @Test fun changedJournalCursorRejectsDelayedDifferentDecision()=runTest { runCheck { changedJournalCursorRejectsDelayedDifferentDecision() } }
 @Test fun retryMetadataLinksOriginalCommittedEvaluation()=runTest { runCheck { retryMetadataLinksOriginalCommittedEvaluation() } }
 @Test fun completionCaptureFailureDoesNotPublishAttempt()=runTest { runCheck { completionCaptureFailureDoesNotPublishAttempt() } }
 @Test fun canonicalIdentityPreservesUnicodeNulAndMissingState()=runTest { runCheck { canonicalIdentityPreservesUnicodeNulAndMissingState() } }

 @Test fun productionBoundCaptureIsDurableBeforeModel()=runTest { runCheck { productionBoundCaptureIsDurableBeforeModel() } }
 @Test fun productionOffCaptureKeepsOrdinaryRiskBehavior()=runTest { runCheck { productionOffCaptureKeepsOrdinaryRiskBehavior() } }
 @Test fun productionMissingConsentNeverCreatesAttempt()=runTest { runCheck { productionMissingConsentNeverCreatesAttempt() } }
 @Test fun productionRevocationInvalidatesWithoutEvaluation()=runTest { runCheck { productionRevocationInvalidatesWithoutEvaluation() } }
 @Test fun productionSourceChangeInvalidatesWithoutEvaluation()=runTest { runCheck { productionSourceChangeInvalidatesWithoutEvaluation() } }
 @Test fun productionLogoutCannotCompleteDurableAttempt()=runTest { runCheck { productionLogoutCannotCompleteDurableAttempt() } }
 @Test fun productionReloginCannotAdoptDurableAttempt()=runTest { runCheck { productionReloginCannotAdoptDurableAttempt() } }
 @Test fun productionGrantCannotRetrofitOffCapture()=runTest { runCheck { productionGrantCannotRetrofitOffCapture() } }
 @Test fun productionRejectsUnregisteredSameVersionModel()=runTest { runCheck { productionRejectsUnregisteredSameVersionModel() } }
 @Test fun productionTypedInputFailureDoesNotInventAttempt()=runTest { runCheck { productionTypedInputFailureDoesNotInventAttempt() } }
 @Test fun productionFutureCalculationFailsBeforeDurableCapture()=runTest { runCheck { productionFutureCalculationFailsBeforeDurableCapture() } }
 @Test fun productionDuplicateTicketsShareOneEvaluation()=runTest { runCheck { productionDuplicateTicketsShareOneEvaluation() } }
 @Test fun productionSingleTicketCannotWriteTwice()=runTest { runCheck { productionSingleTicketCannotWriteTwice() } }
 @Test fun productionWorkerPermitCannotBeReplacedAfterLogout()=runTest { runCheck { productionWorkerPermitCannotBeReplacedAfterLogout() } }
 @Test fun productionReceiptFailureRollsBackEverything()=runTest { runCheck { productionReceiptFailureRollsBackEverything() } }
 @Test fun productionTerminalFailureRollsBackEverything()=runTest { runCheck { productionTerminalFailureRollsBackEverything() } }

 @Test fun productionChangedInputBeforeWriterStopsBeforeModel()=runTest { runCheck { productionChangedInputBeforeWriterStopsBeforeModel() } }
 @Test fun productionEngineUsesActualRegisteredModelAndAtomicSave()=runTest { runCheck { productionEngineUsesActualRegisteredModelAndAtomicSave() } }
 @Test fun productionModelFailureLeavesPendingHistoryWithoutFakeResult()=runTest { runCheck { productionModelFailureLeavesPendingHistoryWithoutFakeResult() } }

 @Test fun startupInterruptsPendingWithoutInventingEvaluation()=runTest { runCheck { startupInterruptsPendingWithoutInventingEvaluation() } }
 @Test fun startupEmptyDatabaseDoesNotInventHistory()=runTest { runCheck { startupEmptyDatabaseDoesNotInventHistory() } }
 @Test fun startupCachedPassDoesNotInterruptCurrentProcessCapture()=runTest { runCheck { startupCachedPassDoesNotInterruptCurrentProcessCapture() } }
 @Test fun startupRuntimeFirstAndLateInitializerShareBarrier()=runTest { runCheck { startupRuntimeFirstAndLateInitializerShareBarrier() } }
 @Test fun startupPreservesTerminalAttemptsAndJournal()=runTest { runCheck { startupPreservesTerminalAttemptsAndJournal() } }
 @Test fun startupNeverChangesCapturedInputOrConsent()=runTest { runCheck { startupNeverChangesCapturedInputOrConsent() } }
 @Test fun startupClockRollbackRetainsUnknownPendingTime()=runTest { runCheck { startupClockRollbackRetainsUnknownPendingTime() } }
 @Test fun startupInvalidClockFailsWithoutCachingSuccess()=runTest { runCheck { startupInvalidClockFailsWithoutCachingSuccess() } }
 @Test fun startupFailureRollsBackBatchAndAllowsSameInstanceRetry()=runTest { runCheck { startupFailureRollsBackBatchAndAllowsSameInstanceRetry() } }
 @Test fun startupCancellationRollsBackWithoutConsumingFutureRetry()=runTest { runCheck { startupCancellationRollsBackWithoutConsumingFutureRetry() } }
 @Test fun startupBatchPaginationPreservesEveryAttempt()=runTest { runCheck { startupBatchPaginationPreservesEveryAttempt() } }
 @Test fun startupPartialBatchProgressIsSafelyRestartable()=runTest { runCheck { startupPartialBatchProgressIsSafelyRestartable() } }
 @Test fun startupConcurrentCallersShareOneSuccessfulPass()=runTest { runCheck { startupConcurrentCallersShareOneSuccessfulPass() } }
 @Test fun startupHistoryReexportsAsInertInterruptedCapsule()=runTest { runCheck { startupHistoryReexportsAsInertInterruptedCapsule() } }
 @Test fun startupDoesNotParseOrTrustLargeInputBodies()=runTest { runCheck { startupDoesNotParseOrTrustLargeInputBodies() } }
 @Test fun startupRejectsMalformedCaptureKeyWithoutMutation()=runTest { runCheck { startupRejectsMalformedCaptureKeyWithoutMutation() } }

 @Test fun inputGapInvalidatesExistingPositiveWithoutNegativeResult()=runTest { runCheck { inputGapInvalidatesExistingPositiveWithoutNegativeResult() } }
 @Test fun inputGapNoNewWeatherKeepsPriorClaimUnchanged()=runTest { runCheck { inputGapNoNewWeatherKeepsPriorClaimUnchanged() } }
 @Test fun inputGapRepeatedFailureDoesNotDuplicateAudit()=runTest { runCheck { inputGapRepeatedFailureDoesNotDuplicateAudit() } }
 @Test fun inputGapInvalidatesEarlierPendingTicketWithoutAnyStream()=runTest { runCheck { inputGapInvalidatesEarlierPendingTicketWithoutAnyStream() } }
 @Test fun inputGapBlocksDelayedPositiveAfterExistingStream()=runTest { runCheck { inputGapBlocksDelayedPositiveAfterExistingStream() } }
 @Test fun inputGapWeatherChangeAfterReaderRejectsStaleFailure()=runTest { runCheck { inputGapWeatherChangeAfterReaderRejectsStaleFailure() } }
 @Test fun inputGapCursorChangeAfterReaderRejectsStaleFailure()=runTest { runCheck { inputGapCursorChangeAfterReaderRejectsStaleFailure() } }
 @Test fun inputGapConfigurationDisabledUsesTypedInvalidation()=runTest { runCheck { inputGapConfigurationDisabledUsesTypedInvalidation() } }
 @Test fun inputGapMissingConfigurationPreservesHistoricalStream()=runTest { runCheck { inputGapMissingConfigurationPreservesHistoricalStream() } }
 @Test fun inputGapInsufficientStageDoesNotResolveEpisode()=runTest { runCheck { inputGapInsufficientStageDoesNotResolveEpisode() } }
 @Test fun inputGapSoilUnavailableDoesNotInventScientificResult()=runTest { runCheck { inputGapSoilUnavailableDoesNotInventScientificResult() } }
 @Test fun inputGapModelStateIncompatibleDoesNotCallFactory()=runTest { runCheck { inputGapModelStateIncompatibleDoesNotCallFactory() } }
 @Test fun inputGapInvalidStateCreatesNoAssessment()=runTest { runCheck { inputGapInvalidStateCreatesNoAssessment() } }
 @Test fun inputGapFailureAfterStreamRollsBackAllEffects()=runTest { runCheck { inputGapFailureAfterStreamRollsBackAllEffects() } }
 @Test fun inputGapFailureAfterEpisodeRollsBackAllEffects()=runTest { runCheck { inputGapFailureAfterEpisodeRollsBackAllEffects() } }
 @Test fun inputGapFailureAfterAuditRollsBackAllEffects()=runTest { runCheck { inputGapFailureAfterAuditRollsBackAllEffects() } }
 @Test fun inputGapFailureAfterPendingInvalidationRollsBackAllEffects()=runTest { runCheck { inputGapFailureAfterPendingInvalidationRollsBackAllEffects() } }
 @Test fun inputGapNoPriorStreamCreatesNoFakeAssessment()=runTest { runCheck { inputGapNoPriorStreamCreatesNoFakeAssessment() } }
 @Test fun inputGapUntrustedErrorMessageIsNotPersisted()=runTest { runCheck { inputGapUntrustedErrorMessageIsNotPersisted() } }
 @Test fun inputGapLogoutBeforeCaptureCannotPublishGap()=runTest { runCheck { inputGapLogoutBeforeCaptureCannotPublishGap() } }
 @Test fun inputGapSameWindowReplayDoesNotReviveInvalidatedEpisode()=runTest { runCheck { inputGapSameWindowReplayDoesNotReviveInvalidatedEpisode() } }
 @Test fun inputGapFreshLaterWindowStartsNewEpisodeAndClearsMarker()=runTest { runCheck { inputGapFreshLaterWindowStartsNewEpisodeAndClearsMarker() } }
 @Test fun inputGapHistoricalFailureDoesNotInvalidateNewerWindow()=runTest { runCheck { inputGapHistoricalFailureDoesNotInvalidateNewerWindow() } }
 @Test fun inputGapPreservesOwnerIsolation()=runTest { runCheck { inputGapPreservesOwnerIsolation() } }

 @Test fun inputGapNegativeCursorAlsoReportsUncertaintyWithoutEpisode()=runTest { runCheck { inputGapNegativeCursorAlsoReportsUncertaintyWithoutEpisode() } }
 @Test fun inputGapCancellationAfterAuditRollsBackPendingAndCursor()=runTest { runCheck { inputGapCancellationAfterAuditRollsBackPendingAndCursor() } }
 @Test fun inputGapPendingBudgetRejectsWithoutPartialInvalidation()=runTest { runCheck { inputGapPendingBudgetRejectsWithoutPartialInvalidation() } }
 @Test fun failureOnlyCapturePersistsWithoutConsentOrStream()=runTest { runCheck { failureOnlyCapturePersistsWithoutConsentOrStream() } }
 @Test fun failureUnknownWindowRemainsNull()=runTest { runCheck { failureUnknownWindowRemainsNull() } }
 @Test fun failureRepeatedAttemptsHaveDistinctReceipts()=runTest { runCheck { failureRepeatedAttemptsHaveDistinctReceipts() } }
 @Test fun failureStaleSourceIsRecordedWithoutInvalidation()=runTest { runCheck { failureStaleSourceIsRecordedWithoutInvalidation() } }
 @Test fun failureStaleCursorIsRecordedWithoutInvalidation()=runTest { runCheck { failureStaleCursorIsRecordedWithoutInvalidation() } }
 @Test fun failureInsertFaultRollsBackGapAndPending()=runTest { runCheck { failureInsertFaultRollsBackGapAndPending() } }
 @Test fun failureInsertCancellationRollsBackEverything()=runTest { runCheck { failureInsertCancellationRollsBackEverything() } }
 @Test fun failureDoesNotPersistFreeFormMessage()=runTest { runCheck { failureDoesNotPersistFreeFormMessage() } }
 @Test fun failureNoNewWeatherHasNoReceipt()=runTest { runCheck { failureNoNewWeatherHasNoReceipt() } }
 @Test fun failureLogoutCannotCreateReceipt()=runTest { runCheck { failureLogoutCannotCreateReceipt() } }
 @Test fun failureHistoryIsOwnerFilteredAndInert()=runTest { runCheck { failureHistoryIsOwnerFilteredAndInert() } }
 @Test fun failureDuplicateKeyIsIdempotentButConflictingBodyFails()=runTest { runCheck { failureDuplicateKeyIsIdempotentButConflictingBodyFails() } }
 @Test fun failureHistoryBudgetRejectsBeforeReturningPartialRows()=runTest { runCheck { failureHistoryBudgetRejectsBeforeReturningPartialRows() } }
 @Test fun sourceWeatherEditInvalidatesClaimAndPendingAtomically():Unit=runTest { runCheck { sourceWeatherEditInvalidatesClaimAndPendingAtomically() } }
 @Test fun sourceHostEditUsesEvidenceRevisionReason():Unit=runTest { runCheck { sourceHostEditUsesEvidenceRevisionReason() } }
 @Test fun sourceConfigurationEditSharesConsentRevocationTransaction():Unit=runTest { runCheck { sourceConfigurationEditSharesConsentRevocationTransaction() } }
 @Test fun sourceNoOpDoesNotInvalidateOrBumpRevision():Unit=runTest { runCheck { sourceNoOpDoesNotInvalidateOrBumpRevision() } }
 @Test fun sourcePendingOnlyNeedsNoInventedStream():Unit=runTest { runCheck { sourcePendingOnlyNeedsNoInventedStream() } }
 @Test fun sourceWithoutAnyAlertStillAppliesOwnedMutation():Unit=runTest { runCheck { sourceWithoutAnyAlertStillAppliesOwnedMutation() } }
 @Test fun sourceForeignActorRejectedBeforeCallback():Unit=runTest { runCheck { sourceForeignActorRejectedBeforeCallback() } }
 @Test fun sourceForeignScopeRejectedBeforeCallback():Unit=runTest { runCheck { sourceForeignScopeRejectedBeforeCallback() } }
 @Test fun sourceOwnerTransferIsRejectedAndRolledBack():Unit=runTest { runCheck { sourceOwnerTransferIsRejectedAndRolledBack() } }
 @Test fun sourceParentDeletionRequiresSeparateProtocol():Unit=runTest { runCheck { sourceParentDeletionRequiresSeparateProtocol() } }
 @Test fun sourceCallbackExceptionRollsBackEdit():Unit=runTest { runCheck { sourceCallbackExceptionRollsBackEdit() } }
 @Test fun sourceCallbackCancellationRollsBackEdit():Unit=runTest { runCheck { sourceCallbackCancellationRollsBackEdit() } }
 @Test fun sourceAuditFailureRollsBackEditAndInvalidation():Unit=runTest { runCheck { sourceAuditFailureRollsBackEditAndInvalidation() } }
 @Test fun sourcePendingFailureRollsBackAuditAndEdit():Unit=runTest { runCheck { sourcePendingFailureRollsBackAuditAndEdit() } }
 @Test fun sourceBackwardsClockRollsBackMutation():Unit=runTest { runCheck { sourceBackwardsClockRollsBackMutation() } }
 @Test fun sourcePendingClockCheckWorksWithoutStream():Unit=runTest { runCheck { sourcePendingClockCheckWorksWithoutStream() } }
 @Test fun sourceDuplicateScopeRejectedBeforeEdit():Unit=runTest { runCheck { sourceDuplicateScopeRejectedBeforeEdit() } }
 @Test fun sourceWeatherRequiresExplicitRange():Unit=runTest { runCheck { sourceWeatherRequiresExplicitRange() } }
 @Test fun sourcePendingBudgetFailureRollsBackMutation():Unit=runTest { runCheck { sourcePendingBudgetFailureRollsBackMutation() } }
 @Test fun sourceNegativeCursorAlsoReportsUncertainty():Unit=runTest { runCheck { sourceNegativeCursorAlsoReportsUncertainty() } }
 @Test fun sourceRepeatedActualEditsKeepSeparateAuditEvents():Unit=runTest { runCheck { sourceRepeatedActualEditsKeepSeparateAuditEvents() } }
 @Test fun sourceJournalMutationInsideCallbackIsRejected():Unit=runTest { runCheck { sourceJournalMutationInsideCallbackIsRejected() } }
 @Test fun sourceBatchForeignScopeRollsBackBeforeCallback():Unit=runTest { runCheck { sourceBatchForeignScopeRollsBackBeforeCallback() } }
 @Test fun sourceBatchHandlesAllSelectedOwnedBlocksOnce():Unit=runTest {runCheck {sourceBatchHandlesAllSelectedOwnedBlocksOnce()}}
 @Test fun monitoringSaveDisablesAndInvalidatesAtomically():Unit=runTest {runCheck {monitoringSaveDisablesAndInvalidatesAtomically()}}
 @Test fun monitoringNoOpPreservesCursorAndPending():Unit=runTest {runCheck {monitoringNoOpPreservesCursorAndPending()}}
 @Test fun monitoringDateChangeResetsOnlySelectedState():Unit=runTest {runCheck {monitoringDateChangeResetsOnlySelectedState()}}
 @Test fun monitoringEnableChangeRetainsSelectedModelState():Unit=runTest {runCheck {monitoringEnableChangeRetainsSelectedModelState()}}
 @Test fun monitoringDeleteKeepsHistoryAndInvalidatesPending():Unit=runTest {runCheck {monitoringDeleteKeepsHistoryAndInvalidatesPending()}}
 @Test fun monitoringInsertWithoutPriorConfigPreservesDisabledChoice():Unit=runTest {runCheck {monitoringInsertWithoutPriorConfigPreservesDisabledChoice()}}
 @Test fun monitoringLoggedOutWriteIsRejected():Unit=runTest {runCheck {monitoringLoggedOutWriteIsRejected()}}
 @Test fun monitoringForeignOwnerCannotWrite():Unit=runTest {runCheck {monitoringForeignOwnerCannotWrite()}}
 @Test fun monitoringInheritedRevokedPermitIsNotReplaced():Unit=runTest {runCheck {monitoringInheritedRevokedPermitIsNotReplaced()}}
 @Test fun monitoringWrongVineyardPermitIsRejected():Unit=runTest {runCheck {monitoringWrongVineyardPermitIsRejected()}}
 @Test fun monitoringForeignPermitIssuerIsRejected():Unit=runTest {runCheck {monitoringForeignPermitIssuerIsRejected()}}
 @Test fun monitoringInheritedValidPermitCanWrite():Unit=runTest {runCheck {monitoringInheritedValidPermitCanWrite()}}
 @Test fun monitoringAuditFailureRollsBackConfigurationAndState():Unit=runTest {runCheck {monitoringAuditFailureRollsBackConfigurationAndState()}}
 @Test fun monitoringPendingFailureRollsBackConfigurationAndAudit():Unit=runTest {runCheck {monitoringPendingFailureRollsBackConfigurationAndAudit()}}
 @Test fun monitoringCancellationRollsBackSourceEdit():Unit=runTest {runCheck {monitoringCancellationRollsBackSourceEdit()}}
 @Test fun monitoringDeleteFaultRestoresConfigurationAndState():Unit=runTest {runCheck {monitoringDeleteFaultRestoresConfigurationAndState()}}
 @Test fun monitoringBackwardsClockRollsBackEdit():Unit=runTest {runCheck {monitoringBackwardsClockRollsBackEdit()}}
 @Test fun monitoringPendingOnlyInvalidatesWithoutFakeAssessment():Unit=runTest {runCheck {monitoringPendingOnlyInvalidatesWithoutFakeAssessment()}}
 @Test fun monitoringDraftCreatesDisabledConfiguration():Unit=runTest {runCheck {monitoringDraftCreatesDisabledConfiguration()}}
 @Test fun monitoringDraftPreservesAlreadyEnabledConfiguration():Unit=runTest {runCheck {monitoringDraftPreservesAlreadyEnabledConfiguration()}}
 @Test fun monitoringDraftUnknownBlockHasTypedOutcome():Unit=runTest {runCheck {monitoringDraftUnknownBlockHasTypedOutcome()}}
 @Test fun monitoringDraftMissingDiseaseHasTypedOutcome():Unit=runTest {runCheck {monitoringDraftMissingDiseaseHasTypedOutcome()}}
 @Test fun monitoringDraftDoesNotUseForeignCustomCatalogueCode():Unit=runTest {runCheck {monitoringDraftDoesNotUseForeignCustomCatalogueCode()}}
 @Test fun monitoringDraftOwnerMustMatchSession():Unit=runTest {runCheck {monitoringDraftOwnerMustMatchSession()}}
}

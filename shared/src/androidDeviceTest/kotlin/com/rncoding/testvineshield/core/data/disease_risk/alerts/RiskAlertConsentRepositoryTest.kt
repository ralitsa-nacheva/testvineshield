package com.rncoding.testvineshield.core.data.disease_risk.alerts
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.nio.file.Files
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
class RiskAlertConsentRepositoryTest {
 private suspend fun runCheck(action:suspend RiskAlertConsentRepositoryChecks.()->Unit)=withContext(Dispatchers.IO) {
  val root=Files.createTempDirectory("risk-snapshot-").toFile()
  try { val checks=RiskAlertConsentRepositoryChecks(BundledSQLiteDriver(),File(root,"snapshot.db").absolutePath);checks.initialize();action(checks) }
  finally { check(root.deleteRecursively()) }
 }
    @Test fun defaultOffPreparationDoesNotCreateDecision() = runTest { runCheck { defaultOffPreparationDoesNotCreateDecision() } }
    @Test fun grantAndRevokeUseTrustedActorAndTime() = runTest { runCheck { grantAndRevokeUseTrustedActorAndTime() } }
    @Test fun missingSessionCannotAcquireReader() = runTest { runCheck { missingSessionCannotAcquireReader() } }
    @Test fun wrongAccountCannotAcquireReader() = runTest { runCheck { wrongAccountCannotAcquireReader() } }
    @Test fun unavailableScopeReturnsNoConfirmation() = runTest { runCheck { unavailableScopeReturnsNoConfirmation() } }
    @Test fun unregisteredModelHasNoConfirmation() = runTest { runCheck { unregisteredModelHasNoConfirmation() } }
    @Test fun consumedConfirmationCannotWriteTwice() = runTest { runCheck { consumedConfirmationCannotWriteTwice() } }
    @Test fun foreignRepositoryCannotUseConfirmation() = runTest { runCheck { foreignRepositoryCannotUseConfirmation() } }
    @Test fun fabricatedConfirmationCannotWrite() = runTest { runCheck { fabricatedConfirmationCannotWrite() } }
    @Test fun logoutInvalidatesOriginalConfirmation() = runTest { runCheck { logoutInvalidatesOriginalConfirmation() } }
    @Test fun sameAccountNewLoginCannotReviveConfirmation() = runTest { runCheck { sameAccountNewLoginCannotReviveConfirmation() } }
    @Test fun lifetimeExpiryDoesNotAcquireWriter() = runTest { runCheck { lifetimeExpiryDoesNotAcquireWriter() } }
    @Test fun clockRollbackDoesNotAcquireWriter() = runTest { runCheck { clockRollbackDoesNotAcquireWriter() } }
    @Test fun modelChangeRequiresFreshConfirmation() = runTest { runCheck { modelChangeRequiresFreshConfirmation() } }
    @Test fun configurationChangeRequiresFreshConfirmation() = runTest { runCheck { configurationChangeRequiresFreshConfirmation() } }
    @Test fun competingConfirmationsCannotOverwrite() = runTest { runCheck { competingConfirmationsCannotOverwrite() } }
    @Test fun unchangedChoiceDoesNotAddAudit() = runTest { runCheck { unchangedChoiceDoesNotAddAudit() } }
    @Test fun ownershipTransferRejectsPendingDecision() = runTest { runCheck { ownershipTransferRejectsPendingDecision() } }
    @Test fun auditFailureRollsBackAndConsumesConfirmation() = runTest { runCheck { auditFailureRollsBackAndConsumesConfirmation() } }
    @Test fun cancellationIsNotConvertedToDatabaseError() = runTest { runCheck { cancellationIsNotConvertedToDatabaseError() } }
    @Test fun writerWaitCannotExtendConfirmationLifetime() = runTest { runCheck { writerWaitCannotExtendConfirmationLifetime() } }
    @Test fun appLockDeniesPendingDecisionBeforeWriter() = runTest { runCheck { appLockDeniesPendingDecisionBeforeWriter() } }
    @Test fun absoluteSessionExpiryDeniesBeforeWriter() = runTest { runCheck { absoluteSessionExpiryDeniesBeforeWriter() } }
    @Test fun concurrentUseOfOneConfirmationProducesOneAudit() = runTest { runCheck { concurrentUseOfOneConfirmationProducesOneAudit() } }
    @Test fun locationChangeRejectsPendingFirstGrant() = runTest { runCheck { locationChangeRejectsPendingFirstGrant() } }
    @Test fun catalogueChangeRejectsPendingFirstGrant() = runTest { runCheck { catalogueChangeRejectsPendingFirstGrant() } }
    @Test fun writerWaitCannotExtendAbsoluteSessionLifetime() = runTest { runCheck { writerWaitCannotExtendAbsoluteSessionLifetime() } }
    @Test fun changedModelRevokesBeforeReturningPreparation() = runTest { runCheck { changedModelRevokesBeforeReturningPreparation() } }
    @Test fun pendingDecisionCannotHideRegistryRevocation() = runTest { runCheck { pendingDecisionCannotHideRegistryRevocation() } }
    @Test fun freshExplicitDecisionCanGrantAfterRecipeRevocation() = runTest { runCheck { freshExplicitDecisionCanGrantAfterRecipeRevocation() } }
}

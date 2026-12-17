package com.rncoding.testvineshield.core.data.disease_risk.alerts
import io.github.pasichdev.sealite.*
import androidx.sqlite.SQLiteDriver
import java.nio.file.Files
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
class RiskAlertConsentSealiteTest {
 private suspend fun runCheck(action:suspend RiskAlertConsentChecks.()->Unit)=withContext(Dispatchers.IO) {
  val root=Files.createTempDirectory("risk-snapshot-").toFile()
  try { SealiteKey.raw(ByteArray(32) { 37 }).use { key -> SealiteDriver(key).use { driver ->
   var first=true;val fixture=object : SQLiteDriver { override fun open(fileName:String)=driver.open(fileName,if(first) { first=false;6 } else 2) }
   val checks=RiskAlertConsentChecks(fixture,File(root,"snapshot.db").absolutePath);checks.initialize();action(checks)
  } } }
  finally { check(root.deleteRecursively()) }
 }
 @Test fun absentDecisionIsOffWithoutCreatingRows()=runTest { runCheck { absentDecisionIsOffWithoutCreatingRows() } }
 @Test fun explicitGrantStoresActorAndAudit()=runTest { runCheck { explicitGrantStoresActorAndAudit() } }
 @Test fun monitoringEnabledDoesNotCreateConsent()=runTest { runCheck { monitoringEnabledDoesNotCreateConsent() } }
 @Test fun anotherActorCannotGrant()=runTest { runCheck { anotherActorCannotGrant() } }
 @Test fun anotherOwnerCannotReadOrGrant()=runTest { runCheck { anotherOwnerCannotReadOrGrant() } }
 @Test fun crossWorkspaceDiseaseIsRejected()=runTest { runCheck { crossWorkspaceDiseaseIsRejected() } }
 @Test fun disabledMonitoringCannotGrantButCanRecordOff()=runTest { runCheck { disabledMonitoringCannotGrantButCanRecordOff() } }
 @Test fun staleRevisionCannotOverwriteGrant()=runTest { runCheck { staleRevisionCannotOverwriteGrant() } }
 @Test fun identicalDecisionDoesNotInventAnotherAuditEvent()=runTest { runCheck { identicalDecisionDoesNotInventAnotherAuditEvent() } }
 @Test fun revocationSurvivesFreshConnection()=runTest { runCheck { revocationSurvivesFreshConnection() } }
 @Test fun changedStartDateDeniesOldConsentAndOldDialog()=runTest { runCheck { changedStartDateDeniesOldConsentAndOldDialog() } }
 @Test fun changedModelRequiresExplicitNewDecision()=runTest { runCheck { changedModelRequiresExplicitNewDecision() } }
 @Test fun failureAfterAuditRollsBackDecisionAndHistory()=runTest { runCheck { failureAfterAuditRollsBackDecisionAndHistory() } }
 @Test fun cancellationAfterAuditRollsBackDecisionAndHistory()=runTest { runCheck { cancellationAfterAuditRollsBackDecisionAndHistory() } }
 @Test fun repeatedChangesHaveMonotonicRevisions()=runTest { runCheck { repeatedChangesHaveMonotonicRevisions() } }
 @Test fun deletedConfigurationCascadesConsentAndAudit()=runTest { runCheck { deletedConfigurationCascadesConsentAndAudit() } }
 @Test fun oversizedStoredVersionFailsBeforeTextMaterialization()=runTest { runCheck { oversizedStoredVersionFailsBeforeTextMaterialization() } }
 @Test fun malformedStoredUtf8IsRejected()=runTest { runCheck { malformedStoredUtf8IsRejected() } }
 @Test fun auditInsertFailureRollsBackDecision()=runTest { runCheck { auditInsertFailureRollsBackDecision() } }
 @Test fun failedRevocationDoesNotLosePriorDecisionOrAudit()=runTest { runCheck { failedRevocationDoesNotLosePriorDecisionOrAudit() } }
 @Test fun monitoringOffOnCannotReviveGrant()=runTest { runCheck { monitoringOffOnCannotReviveGrant() } }
 @Test fun dateChangeAndReturnCannotReviveGrant()=runTest { runCheck { dateChangeAndReturnCannotReviveGrant() } }
 @Test fun ownerTransferAndReturnCannotReviveGrant()=runTest { runCheck { ownerTransferAndReturnCannotReviveGrant() } }
 @Test fun locationChangeAndReturnCannotReviveGrant()=runTest { runCheck { locationChangeAndReturnCannotReviveGrant() } }
 @Test fun noOpSourceUpdatesDoNotRevokeOrAudit()=runTest { runCheck { noOpSourceUpdatesDoNotRevokeOrAudit() } }
 @Test fun modelStateMismatchRevokesWithoutInventingActor()=runTest { runCheck { modelStateMismatchRevokesWithoutInventingActor() } }
 @Test fun matchingModelStateDoesNotRevokeConsent()=runTest { runCheck { matchingModelStateDoesNotRevokeConsent() } }
 @Test fun modelUpdateAndReturnCannotReviveConsent()=runTest { runCheck { modelUpdateAndReturnCannotReviveConsent() } }
 @Test fun catalogueChangeAndReturnCannotReviveConsent()=runTest { runCheck { catalogueChangeAndReturnCannotReviveConsent() } }
 @Test fun explicitRegrantAfterRevocationRecordsRealOwner()=runTest { runCheck { explicitRegrantAfterRevocationRecordsRealOwner() } }
 @Test fun auditFailureAbortsSourceMutationAndRevocation()=runTest { runCheck { auditFailureAbortsSourceMutationAndRevocation() } }
 @Test fun outerRollbackRestoresSourceConsentAndAudit()=runTest { runCheck { outerRollbackRestoresSourceConsentAndAudit() } }
 @Test fun revisionExhaustionAbortsSourceChange()=runTest { runCheck { revisionExhaustionAbortsSourceChange() } }
 @Test fun otherVineyardDoesNotRevokeConsent()=runTest { runCheck { otherVineyardDoesNotRevokeConsent() } }
 @Test fun workspaceTransferAndReturnCannotReviveConsent()=runTest { runCheck { workspaceTransferAndReturnCannotReviveConsent() } }
 @Test fun blockMoveAndReturnCannotReviveConsent()=runTest { runCheck { blockMoveAndReturnCannotReviveConsent() } }
 @Test fun systemRevocationCannotCarryHumanActor()=runTest { runCheck { systemRevocationCannotCarryHumanActor() } }
 @Test fun unrelatedWeatherRowsDoNotRevokeConsent()=runTest { runCheck { unrelatedWeatherRowsDoNotRevokeConsent() } }
 @Test fun historicalCaptureRetainsOriginalGrantAndSystemAudit()=runTest { runCheck { historicalCaptureRetainsOriginalGrantAndSystemAudit() } }
 @Test fun historicalCaptureDoesNotExportOtherOwner()=runTest { runCheck { historicalCaptureDoesNotExportOtherOwner() } }
 @Test fun historicalCaptureLimitsRejectRatherThanTruncate()=runTest { runCheck { historicalCaptureLimitsRejectRatherThanTruncate() } }
 @Test fun historicalCaptureRequiresCompleteAudit()=runTest { runCheck { historicalCaptureRequiresCompleteAudit() } }
}

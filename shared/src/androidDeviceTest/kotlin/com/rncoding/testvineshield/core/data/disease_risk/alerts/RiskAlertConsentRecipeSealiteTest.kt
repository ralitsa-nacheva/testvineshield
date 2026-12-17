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
class RiskAlertConsentRecipeSealiteTest {
 private suspend fun runCheck(action:suspend RiskAlertConsentRecipeChecks.()->Unit)=withContext(Dispatchers.IO) {
  val root=Files.createTempDirectory("risk-snapshot-").toFile()
  try { SealiteKey.raw(ByteArray(32) { 37 }).use { key -> SealiteDriver(key).use { driver ->
   var first=true;val fixture=object : SQLiteDriver { override fun open(fileName:String)=driver.open(fileName,if(first) { first=false;6 } else 2) }
   val checks=RiskAlertConsentRecipeChecks(fixture,File(root,"snapshot.db").absolutePath);checks.initialize();action(checks)
  } } }
  finally { check(root.deleteRecursively()) }
 }
    @Test fun emptyDatabaseDoesNotInventDecisions() = runTest { runCheck { emptyDatabaseDoesNotInventDecisions() } }
    @Test fun matchingGrantStaysEnabledWithoutAudit() = runTest { runCheck { matchingGrantStaysEnabledWithoutAudit() } }
    @Test fun versionChangePersistsSystemRevocation() = runTest { runCheck { versionChangePersistsSystemRevocation() } }
    @Test fun versionRevertCannotReviveGrant() = runTest { runCheck { versionRevertCannotReviveGrant() } }
    @Test fun obsoletePolicyRevokesWithoutRewritingOriginPolicy() = runTest { runCheck { obsoletePolicyRevokesWithoutRewritingOriginPolicy() } }
    @Test fun removedModelRevokesGrant() = runTest { runCheck { removedModelRevokesGrant() } }
    @Test fun returningModelCannotReviveGrant() = runTest { runCheck { returningModelCannotReviveGrant() } }
    @Test fun versionComparisonIsCaseSensitive() = runTest { runCheck { versionComparisonIsCaseSensitive() } }
    @Test fun matchingUnicodeVersionIsNotChanged() = runTest { runCheck { matchingUnicodeVersionIsNotChanged() } }
    @Test fun repeatedReconciliationDoesNotAddAudit() = runTest { runCheck { repeatedReconciliationDoesNotAddAudit() } }
    @Test fun explicitOffIsNotRelabelledAsSystemAction() = runTest { runCheck { explicitOffIsNotRelabelledAsSystemAction() } }
    @Test fun systemStartupCoversAllOwners() = runTest { runCheck { systemStartupCoversAllOwners() } }
    @Test fun ownedOperationReconcilesOnlyItsOwner() = runTest { runCheck { ownedOperationReconcilesOnlyItsOwner() } }
    @Test fun auditFailureRollsBackEveryOwner() = runTest { runCheck { auditFailureRollsBackEveryOwner() } }
    @Test fun failureAfterUpdateRollsBackRevocationAndAudit() = runTest { runCheck { failureAfterUpdateRollsBackRevocationAndAudit() } }
    @Test fun cancellationAfterUpdateRollsBackAndPropagates() = runTest { runCheck { cancellationAfterUpdateRollsBackAndPropagates() } }
    @Test fun invalidClockCannotWrite() = runTest { runCheck { invalidClockCannotWrite() } }
    @Test fun invalidRegistryRecipeFailsBeforeChangingGrants() = runTest { runCheck { invalidRegistryRecipeFailsBeforeChangingGrants() } }
    @Test fun revisionExhaustionCannotPartiallyRevoke() = runTest { runCheck { revisionExhaustionCannotPartiallyRevoke() } }
    @Test fun archiveKeepsOriginalRecipeAndSystemActor() = runTest { runCheck { archiveKeepsOriginalRecipeAndSystemActor() } }
    @Test fun startupFailureRetriesBeforeSeedingAndCachesOnlySuccess() = runTest { runCheck { startupFailureRetriesBeforeSeedingAndCachesOnlySuccess() } }
}

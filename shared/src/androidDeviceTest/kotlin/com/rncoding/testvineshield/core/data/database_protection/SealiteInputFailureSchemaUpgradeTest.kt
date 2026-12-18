package com.rncoding.testvineshield.core.data.database_protection

import io.github.pasichdev.sealite.*
import androidx.sqlite.SQLiteDriver
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class SealiteInputFailureSchemaUpgradeTest {
    private suspend fun runCheck(action: suspend SQLiteInputFailureSchemaUpgradeChecks.() -> Unit) = withContext(Dispatchers.IO) {
        val root=File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,"alert-upgrade-${UUID.randomUUID()}")
        check(root.mkdirs())
        try {
            SealiteKey.raw(ByteArray(32) { 19 }).use { key ->
                SealiteDriver(key).use { driver ->
                    var firstOpen=true
                    val noCreateAfterFixture=object : SQLiteDriver {
                        override fun open(fileName:String)=driver.open(fileName,if(firstOpen) { firstOpen=false;6 } else 2)
                    }
                    val checks=SQLiteInputFailureSchemaUpgradeChecks(noCreateAfterFixture,File(root,"upgrade.sqlite").absolutePath)
                    checks.initialize();action(checks)
                }
            }
        } finally { check(root.deleteRecursively()) }
    }
    @Test fun successfulUpgradePreservesAllOldBytesAndSequences() = runTest { runCheck { successfulUpgradePreservesAllOldBytesAndSequences() } }
    @Test fun currentSchemaRetryPreservesConsentAndAudit() = runTest { runCheck { currentSchemaRetryPreservesConsentAndAudit() } }
    @Test fun everyDdlAndIdentityBoundaryRollsBack() = runTest { runCheck { everyDdlAndIdentityBoundaryRollsBack() } }
    @Test fun cancellationAfterIdentityWriteRollsBack() = runTest { runCheck { cancellationAfterIdentityWriteRollsBack() } }
    @Test fun targetMetadataMismatchRollsBack() = runTest { runCheck { targetMetadataMismatchRollsBack() } }
    @Test fun extraTableRejected() = runTest { runCheck { extraTableRejected() } }
    @Test fun missingIndexRejected() = runTest { runCheck { missingIndexRejected() } }
    @Test fun changedColumnRejected() = runTest { runCheck { changedColumnRejected() } }
    @Test fun unexpectedTriggerRejected() = runTest { runCheck { unexpectedTriggerRejected() } }
    @Test fun partialConsentRejected() = runTest { runCheck { partialConsentRejected() } }
    @Test fun unsupportedVersionRejected() = runTest { runCheck { unsupportedVersionRejected() } }
    @Test fun malformedIdentityRejected() = runTest { runCheck { malformedIdentityRejected() } }
    @Test fun extraIdentityRowRejected() = runTest { runCheck { extraIdentityRowRejected() } }
    @Test fun alreadyCurrentWrongIdentityRejected() = runTest { runCheck { alreadyCurrentWrongIdentityRejected() } }
    @Test fun foreignKeyViolationRejected() = runTest { runCheck { foreignKeyViolationRejected() } }
    @Test fun existingTransactionNotRolledBackByUpgrade() = runTest { runCheck { existingTransactionNotRolledBackByUpgrade() } }
    @Test fun writablePolicyRequired() = runTest { runCheck { writablePolicyRequired() } }
    @Test fun temporaryShadowsRejected() = runTest { runCheck { temporaryShadowsRejected() } }
    @Test fun attachedDatabaseRejected() = runTest { runCheck { attachedDatabaseRejected() } }
    @Test fun committedButUnreportedReopenDoesNotRepeatMigration() = runTest { runCheck { committedButUnreportedReopenDoesNotRepeatMigration() } }
    @Test fun rollbackFailureDoesNotReplaceOriginalFailure() = runTest { runCheck { rollbackFailureDoesNotReplaceOriginalFailure() } }
    @Test fun fifteenUpgradesDirectlyToGeneratedTarget() = runTest { runCheck { fifteenUpgradesDirectlyToGeneratedTarget() } }
    @Test fun seventeenUpgradePreservesExistingConsent() = runTest { runCheck { seventeenUpgradePreservesExistingConsent() } }
 @Test fun eighteenUpgradesWithoutChangingOldRows()=runTest {runCheck {eighteenUpgradesWithoutChangingOldRows()}}
}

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

class RiskEvaluationWriterSealiteTest {
    private suspend fun runCheck(action: suspend RiskAlertJournalChecks.() -> Unit) = withContext(Dispatchers.IO) {
        val root=File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,"risk-alert-test-${UUID.randomUUID()}")
        check(root.mkdirs())
        try {
            SealiteKey.raw(ByteArray(32) { 29 }).use { key -> SealiteDriver(key).use { driver ->
                var first=true
                val fixtureDriver=object : SQLiteDriver {
                    override fun open(fileName:String)=driver.open(fileName,if(first) { first=false;6 } else 2)
                }
                val checks=RiskAlertJournalChecks(fixtureDriver,File(root,"journal.sqlite").absolutePath)
                checks.initialize();action(checks)
            } }
        } finally { check(root.deleteRecursively()) }
    }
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

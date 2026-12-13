package com.rncoding.testvineshield.core.data.database_protection
import com.rncoding.testvineshield.core.domain.database_protection.DatabaseRecoveryReason
import com.rncoding.testvineshield.core.domain.startup.*
import com.rncoding.testvineshield.core.domain.startup.databaseStartupIssue as findIssue
import kotlin.test.*
class DatabaseStartupIssueMappingTest {
    @Test fun stableCodesAreUniqueAndSecretFree() {
        assertEquals(listOf("DB-01","DB-02","DB-03","DB-04","DB-05","DB-06"),DatabaseStartupIssue.entries.map { it.code })
        DatabaseStartupIssue.entries.forEach { issue -> assertEquals("Protected database startup stopped [${issue.code}].",DatabaseStartupFailure(issue).message) }
    }
    @Test fun typedIssueSurvivesWrappedFailure() {
        for(issue in DatabaseStartupIssue.entries) {
            assertEquals(issue,findIssue(IllegalStateException("private wrapper",IllegalArgumentException("private nested",DatabaseStartupFailure(issue)))))
        }
    }
    @Test fun arbitraryExceptionMessagesNeverBecomeRecoveryIssues() {
        assertNull(findIssue(IllegalStateException("DB-02 password=private /private/path")))
        assertNull(findIssue(IllegalArgumentException("Protected database startup stopped [DB-01].")))
    }
    @Test fun causalTraversalIsBoundedForMalformedChains() {
        val cyclic=object:RuntimeException() { override val cause:Throwable get()=this }
        assertNull(findIssue(cyclic))
    }
    @Test fun keyFailuresNeverOfferAPlaintextFallback() {
        for(reason in listOf(DatabaseRecoveryReason.KeyUnavailable,DatabaseRecoveryReason.MissingKey))
            assertEquals(DatabaseStartupIssue.KeyAccess,databaseStartupIssue(DatabaseProtectionOutcome.Recovery(reason)))
        for(reason in listOf(BootstrapStop.KeyUnavailable,BootstrapStop.MissingKey))
            assertEquals(DatabaseStartupIssue.KeyAccess,databaseStartupIssue(DatabaseProtectionOutcome.Stopped(reason)))
    }
    @Test fun uncertainCommitsAndPartialCandidatesRequireRecovery() {
        for(reason in listOf(BootstrapStop.KeyCreationUncertain,BootstrapStop.JournalNotConfirmed,BootstrapStop.IncompleteCandidate,BootstrapStop.CleanupNotConfirmed))
            assertEquals(DatabaseStartupIssue.Interrupted,databaseStartupIssue(DatabaseProtectionOutcome.Stopped(reason)))
    }
    @Test fun failedProofsAreReportedAsVerificationStops() {
        for(reason in listOf(BootstrapStop.InvalidCopy,BootstrapStop.MigrationNotVerified,BootstrapStop.ActiveNotVerified))
            assertEquals(DatabaseStartupIssue.Verification,databaseStartupIssue(DatabaseProtectionOutcome.Stopped(reason)))
    }
    @Test fun everyInventoryRecoveryReasonMapsToSafeGuidance() {
        for(reason in DatabaseRecoveryReason.entries) {
            val expected=when(reason) {
                DatabaseRecoveryReason.StorageUnavailable -> DatabaseStartupIssue.StorageAccess
                DatabaseRecoveryReason.KeyUnavailable,DatabaseRecoveryReason.MissingKey -> DatabaseStartupIssue.KeyAccess
                else -> DatabaseStartupIssue.InconsistentState
            }
            assertEquals(expected,databaseStartupIssue(DatabaseProtectionOutcome.Recovery(reason)))
        }
    }
}

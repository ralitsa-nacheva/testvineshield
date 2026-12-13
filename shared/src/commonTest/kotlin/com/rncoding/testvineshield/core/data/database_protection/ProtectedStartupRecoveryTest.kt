package com.rncoding.testvineshield.core.data.database_protection

import com.rncoding.testvineshield.core.data.local.database.ProtectedRoomResource
import com.rncoding.testvineshield.core.data.local.database.createProtectedVineshieldDatabaseProvider
import com.rncoding.testvineshield.core.domain.database_protection.DatabaseRecoveryReason
import com.rncoding.testvineshield.core.domain.startup.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class ProtectedStartupRecoveryTest {
    private fun provider(failure:Exception)=createProtectedVineshieldDatabaseProvider(
        ScopedProtectedDatabase<ProtectedRoomResource>(object:DatabaseProtectionExclusiveAccess {
            override suspend fun <T> withSession(block:suspend(DatabaseProtectionSession)->T):T=throw failure
        },open={ error("Must not open Room") },close={ error("Must not close unopened Room") }))
    @Test fun startupBoundaryTranslatesTypedRecoveryWithoutOpeningRoom():Unit=runBlocking {
        val p=provider(ProtectedDatabaseNotReady(DatabaseProtectionOutcome.Recovery(DatabaseRecoveryReason.MissingKey)))
        try {
            val failure=assertFailsWith<DatabaseStartupFailure> { p.initialize() }
            assertEquals(DatabaseStartupIssue.KeyAccess,failure.issue)
        } finally { p.closeAndJoin() }
    }
    @Test fun unexpectedDetailsAreRemovedAtProtectedBoundary():Unit=runBlocking {
        val p=provider(IllegalArgumentException("private path and account details"))
        try {
            val failure=assertFailsWith<DatabaseStartupFailure> { p.initialize() }
            assertEquals(DatabaseStartupIssue.Unexpected,failure.issue)
            assertEquals("Protected database startup stopped [DB-06].",failure.message)
            assertNull(failure.cause)
        } finally { p.closeAndJoin() }
    }
    @Test fun cancellationIsNotConvertedToDatabaseRecovery():Unit=runBlocking {
        val p=provider(CancellationException("cancel",null))
        try { assertFailsWith<CancellationException> { p.initialize() } }
        finally { p.closeAndJoin() }
    }
}

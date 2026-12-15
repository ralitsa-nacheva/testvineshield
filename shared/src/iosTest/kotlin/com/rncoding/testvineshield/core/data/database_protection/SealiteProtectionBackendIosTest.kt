@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.rncoding.testvineshield.core.data.database_protection

import androidx.room.Room
import com.rncoding.testvineshield.core.data.local.database.VineshieldDatabase
import kotlinx.coroutines.runBlocking
import platform.Foundation.*
import kotlin.test.Test

class SealiteProtectionBackendIosTest {
    private fun fixture(block:suspend (SealiteProtectionBackendChecks)->Unit): Unit=runBlocking {
        val root=NSTemporaryDirectory()+"backend-"+NSUUID().UUIDString
        check(NSFileManager.defaultManager.createDirectoryAtPath(root,true,null,null))
        try { block(SealiteProtectionBackendChecks(IosProtectionBackendStorage(root)) { path -> Room.databaseBuilder<VineshieldDatabase>(name=path) }) }
        finally { check(NSFileManager.defaultManager.removeItemAtPath(root,null)) }
    }
    @Test fun preservesTwoAccounts()=fixture { it.preservesTwoAccounts() }
    @Test fun freshInstallation()=fixture { it.freshInstallation() }
    @Test fun migratedRestartUsesNewReference()=fixture { it.migratedRestartUsesNewReference() }
    @Test fun partialReferencePreserved()=fixture { it.partialReferencePreserved() }
    @Test fun exhaustedSlotsStop()=fixture { it.exhaustedSlotsStop() }
    @Test fun wrongKeyDoesNotResetCandidate()=fixture { it.wrongKeyDoesNotResetCandidate() }
    @Test fun missingCandidateIsNotCreated()=fixture { it.missingCandidateIsNotCreated() }
    @Test fun noOverwriteOrSourceFallback()=fixture { it.noOverwriteOrSourceFallback() }
    @Test fun activeFifteenUpgradesAndReopensWithoutChangingAccounts()=fixture { it.activeFifteenUpgradesAndReopensWithoutChangingAccounts() }
}

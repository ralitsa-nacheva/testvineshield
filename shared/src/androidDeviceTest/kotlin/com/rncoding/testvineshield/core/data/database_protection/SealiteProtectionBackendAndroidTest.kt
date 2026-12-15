package com.rncoding.testvineshield.core.data.database_protection

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rncoding.testvineshield.core.data.local.database.VineshieldDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SealiteProtectionBackendAndroidTest {
    private fun fixture(block:suspend (SealiteProtectionBackendChecks)->Unit): Unit=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val root=File(context.cacheDir,"backend-${UUID.randomUUID()}").apply { check(mkdirs()) }
        try { block(SealiteProtectionBackendChecks(AndroidProtectionBackendStorage(root)) { path -> Room.databaseBuilder<VineshieldDatabase>(context,path) }) }
        finally { root.deleteRecursively() }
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

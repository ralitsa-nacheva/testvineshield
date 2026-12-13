package com.rncoding.testvineshield.core.data.database_protection

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rncoding.testvineshield.core.data.local.database.*
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class NativeProtectionSessionAndroidTest {
    private fun fixture(block:suspend(NativeProtectionSessionChecks)->Unit): Unit=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val root=File(context.cacheDir,"native-session-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val builder={ path:String -> Room.databaseBuilder<VineshieldDatabase>(context,path) }
        try {
            block(NativeProtectionSessionChecks(AndroidProtectionBackendStorage(root),builder,writeStaged={ current,next ->
                val files=AndroidProtectionJournalFiles(root)
                if(current!=null) { files.writeStaged(ProtectionJournalCodec.encode(current));files.replaceWithStaged();files.confirmDurable() }
                files.writeStaged(ProtectionJournalCodec.encode(next))
            }) { keys ->
                AndroidNativeProtectionAccess(root,keys,roomProtectionAccess(builder),
                    roomSourceSchemaProof { Room.inMemoryDatabaseBuilder<VineshieldDatabase>(context) })
            })
        } finally { root.deleteRecursively() }
    }
    @Test fun currentSourceCompletesCoordinator()=fixture { it.currentSourceCompletesCoordinator() }
    @Test fun fourteenSourceCompletesCoordinatorWithoutUpgradingOriginal()=fixture { it.fourteenSourceCompletesCoordinatorWithoutUpgradingOriginal() }
    @Test fun freshSourceCompletesCoordinator()=fixture { it.freshSourceCompletesCoordinator() }
    @Test fun schemaDriftStopsBeforeIntentAndKey()=fixture { it.schemaDriftStopsBeforeIntentAndKey() }
    @Test fun unsupportedVersionStopsBeforeIntentAndKey()=fixture { it.unsupportedVersionStopsBeforeIntentAndKey() }
    @Test fun escapedSessionAndKeyProxyExpire()=fixture { it.escapedSessionAndKeyProxyExpire() }
    @Test fun protectedPoolStaysUsableUntilScopeEnds()=fixture { it.protectedPoolStaysUsableUntilScopeEnds() }
    @Test fun freshProtectedPoolCanWriteWithoutPlaintextOriginal()=fixture { it.freshProtectedPoolCanWriteWithoutPlaintextOriginal() }
    @Test fun startupOwnerPublishesOneProtectedPool()=fixture { it.startupOwnerPublishesOneProtectedPool() }
    @Test fun startupOwnerFreshInstallationReopensWithoutNewKey()=fixture { it.startupOwnerFreshInstallationReopensWithoutNewKey() }
    @Test fun startupSchemaDriftReportsSafeRecovery()=fixture { it.startupSchemaDriftReportsSafeRecovery() }
    @Test fun stagedInitialIntentResumesAfterSourceValidation()=fixture { it.stagedInitialIntentResumesAfterSourceValidation() }
    @Test fun stagedCopyingResumesWithoutRegeneratingKey()=fixture { it.stagedCopyingResumesWithoutRegeneratingKey() }
    @Test fun stagedActiveNeverBypassesChangedDataProof()=fixture { it.stagedActiveNeverBypassesChangedDataProof() }
    @Test fun verifiedCleanupRecordsCleanedAndIsIdempotent()=fixture { it.verifiedCleanupRecordsCleanedAndIsIdempotent() }
    @Test fun wrongKeyCannotDeleteObsoleteCopies()=fixture { it.wrongKeyCannotDeleteObsoleteCopies() }
    @Test fun newProtectedWritesSurviveCleanup()=fixture { it.newProtectedWritesSurviveCleanup() }
}

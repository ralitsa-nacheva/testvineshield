@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.rncoding.testvineshield.core.data.database_protection

import androidx.room.Room
import com.rncoding.testvineshield.core.data.local.database.*
import kotlinx.coroutines.runBlocking
import platform.Foundation.*
import kotlin.test.Test

class NativeProtectionSessionIosTest {
    private fun fixture(block:suspend(NativeProtectionSessionChecks)->Unit): Unit=runBlocking {
        val root=NSTemporaryDirectory()+"native-session-"+NSUUID().UUIDString
        check(NSFileManager.defaultManager.createDirectoryAtPath(root,true,null,null))
        val builder={ path:String -> Room.databaseBuilder<VineshieldDatabase>(name=path) }
        try {
            block(NativeProtectionSessionChecks(IosProtectionBackendStorage(root),builder,writeStaged={ current,next ->
                val files=IosProtectionJournalFiles(root)
                if(current!=null) { files.writeStaged(ProtectionJournalCodec.encode(current));files.replaceWithStaged();files.confirmDurable() }
                files.writeStaged(ProtectionJournalCodec.encode(next))
            }) { keys ->
                IosNativeProtectionAccess(root,keys,roomProtectionAccess(builder),
                    roomSourceSchemaProof { Room.inMemoryDatabaseBuilder<VineshieldDatabase>(factory=VineshieldConstructor::initialize) })
            })
        } finally { check(NSFileManager.defaultManager.removeItemAtPath(root,null)) }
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

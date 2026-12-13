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
            block(NativeProtectionSessionChecks(IosProtectionBackendStorage(root),builder) { keys ->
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
}

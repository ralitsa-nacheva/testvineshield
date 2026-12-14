@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.rncoding.testvineshield.core.data.database_protection

import kotlinx.cinterop.*
import platform.posix.*
import androidx.room.Room
import com.rncoding.testvineshield.core.data.local.database.*
import kotlinx.coroutines.runBlocking
import platform.Foundation.*
import kotlin.test.Test

class ProtectionInterruptionIosTest {
    private fun fixture(block:suspend(ProtectionInterruptionChecks)->Unit): Unit=runBlocking {
        val root=NSTemporaryDirectory()+"p07b-interruption-"+NSUUID().UUIDString
        check(NSFileManager.defaultManager.createDirectoryAtPath(root,true,null,null))
        val builder={ path:String -> Room.databaseBuilder<VineshieldDatabase>(name=path) }
        try {
            block(ProtectionInterruptionChecks(IosProtectionBackendStorage(root),seed={ legacy -> SealiteProtectionBackendChecks(IosProtectionBackendStorage(root),builder).seedSource(legacy) }, readFixtureFile={ name,size ->
                val file=checkNotNull(fopen("$root/$name","rb"))
                try {
                    ByteArray(size).also { bytes ->
                        val count=bytes.usePinned { fread(it.addressOf(0),1.convert(),size.convert(),file) }
                        check(count.toLong()==size.toLong())
                    }
                } finally { fclose(file) }
            }) { keys ->
                IosNativeProtectionAccess(root,keys,roomProtectionAccess(builder),
                    roomSourceSchemaProof { Room.inMemoryDatabaseBuilder<VineshieldDatabase>(factory=VineshieldConstructor::initialize) })
            })
        } finally { check(NSFileManager.defaultManager.removeItemAtPath(root,null)) }
    }
    @Test fun beforeCopyRestartsWithoutReplacingKey()=fixture { it.beforeCopyRestartsWithoutReplacingKey() }
    @Test fun completedCopyBeforeMarkerResumes()=fixture { it.completedCopyBeforeMarkerResumes() }
    @Test fun copyingMarkerRestartsWithBothAccounts()=fixture { it.copyingMarkerRestartsWithBothAccounts() }
    @Test fun verifiedMarkerRepeatsProofOnRestart()=fixture { it.verifiedMarkerRepeatsProofOnRestart() }
    @Test fun completedMigrationBeforeActivationResumes()=fixture { it.completedMigrationBeforeActivationResumes() }
    @Test fun activeMarkerRestartsWithoutRecopying()=fixture { it.activeMarkerRestartsWithoutRecopying() }
    @Test fun missingKeyStopsWithoutOverwritingFiles()=fixture { it.missingKeyStopsWithoutOverwritingFiles() }
    @Test fun unavailableKeyStopsWithoutOverwritingFiles()=fixture { it.unavailableKeyStopsWithoutOverwritingFiles() }
    @Test fun wrongKeyStopsWithoutOverwritingFiles()=fixture { it.wrongKeyStopsWithoutOverwritingFiles() }
    @Test fun completedCleanupBeforeCallerReturnsReopensCleaned()=fixture { it.completedCleanupBeforeCallerReturnsReopensCleaned() }
    @Test fun emptyCandidateInterruptionPreservesRecoveryState()=fixture { it.emptyCandidateInterruptionPreservesRecoveryState() }
}

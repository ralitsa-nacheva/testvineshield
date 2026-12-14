@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.rncoding.testvineshield.core.data.backup

import androidx.room.Room
import com.rncoding.testvineshield.core.data.database_protection.*
import com.rncoding.testvineshield.core.data.local.database.*
import com.rncoding.testvineshield.core.data.backup.crypto.IosBackupCipher
import kotlinx.coroutines.runBlocking
import platform.Foundation.*
import kotlin.test.Test

class ProtectedRestoreIosTest {
    private fun fixture(block:suspend(ProtectedRestoreChecks)->Unit):Unit=runBlocking {
        val root=NSTemporaryDirectory()+"p07c-restore-"+NSUUID().UUIDString
        val manager=NSFileManager.defaultManager
        check(manager.createDirectoryAtPath(root,true,null,null))
        fun installation(name:String,value:Byte):ProtectedRestoreInstallation {
            val directory="$root/$name"
            check(manager.createDirectoryAtPath(directory,true,null,null))
            val builder={ path:String -> Room.databaseBuilder<VineshieldDatabase>(name=path) }
            return ProtectedRestoreInstallation(IosProtectionBackendStorage(directory),builder,value) { keys ->
                IosNativeProtectionAccess(directory,keys,roomProtectionAccess(builder),
                    roomSourceSchemaProof { Room.inMemoryDatabaseBuilder<VineshieldDatabase>(factory=VineshieldConstructor::initialize) })
            }
        }
        try { block(ProtectedRestoreChecks(installation("source",7),installation("destination",9),IosBackupCipher())) }
        finally { check(manager.removeItemAtPath(root,null)) }
    }
    @Test fun completeGraphRestoresAcrossKeysAndSurvivesReopen()=fixture { it.completeGraphRestoresAcrossKeysAndSurvivesReopen() }
    @Test fun wrongPassphraseTamperAndTruncationDoNotWrite()=fixture { it.wrongPassphraseTamperAndTruncationDoNotWrite() }
    @Test fun lateEncryptedTransactionFailureRollsBackAndCanBeRestaged()=fixture { it.lateEncryptedTransactionFailureRollsBackAndCanBeRestaged() }
    @Test fun previewCannotBeReusedAfterProtectedPoolReopens()=fixture { it.previewCannotBeReusedAfterProtectedPoolReopens() }
    @Test fun changedSessionCannotCommitIntoProtectedDestination()=fixture { it.changedSessionCannotCommitIntoProtectedDestination() }
}

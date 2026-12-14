package com.rncoding.testvineshield.core.data.backup

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rncoding.testvineshield.core.data.database_protection.*
import com.rncoding.testvineshield.core.data.local.database.*
import com.rncoding.testvineshield.core.data.backup.crypto.AndroidBackupCipher
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ProtectedRestoreAndroidTest {
    private fun fixture(block:suspend(ProtectedRestoreChecks)->Unit):Unit=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val root=File(context.cacheDir,"p07c-restore-${UUID.randomUUID()}").apply { check(mkdirs()) }
        fun installation(name:String,value:Byte):ProtectedRestoreInstallation {
            val directory=File(root,name).apply { check(mkdirs()) }
            val builder={ path:String -> Room.databaseBuilder<VineshieldDatabase>(context,path) }
            return ProtectedRestoreInstallation(AndroidProtectionBackendStorage(directory),builder,value) { keys ->
                AndroidNativeProtectionAccess(directory,keys,roomProtectionAccess(builder),
                    roomSourceSchemaProof { Room.inMemoryDatabaseBuilder<VineshieldDatabase>(context) })
            }
        }
        try { block(ProtectedRestoreChecks(installation("source",7),installation("destination",9),AndroidBackupCipher())) }
        finally { check(root.deleteRecursively()) }
    }
    @Test fun completeGraphRestoresAcrossKeysAndSurvivesReopen()=fixture { it.completeGraphRestoresAcrossKeysAndSurvivesReopen() }
    @Test fun wrongPassphraseTamperAndTruncationDoNotWrite()=fixture { it.wrongPassphraseTamperAndTruncationDoNotWrite() }
    @Test fun lateEncryptedTransactionFailureRollsBackAndCanBeRestaged()=fixture { it.lateEncryptedTransactionFailureRollsBackAndCanBeRestaged() }
    @Test fun previewCannotBeReusedAfterProtectedPoolReopens()=fixture { it.previewCannotBeReusedAfterProtectedPoolReopens() }
    @Test fun changedSessionCannotCommitIntoProtectedDestination()=fixture { it.changedSessionCannotCommitIntoProtectedDestination() }
}

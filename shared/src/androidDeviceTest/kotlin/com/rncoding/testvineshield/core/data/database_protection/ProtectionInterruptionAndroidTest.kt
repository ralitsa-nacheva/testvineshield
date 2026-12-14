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
class ProtectionInterruptionAndroidTest {
    private fun fixture(block:suspend(ProtectionInterruptionChecks)->Unit): Unit=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val root=File(context.cacheDir,"p07b-interruption-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val builder={ path:String -> Room.databaseBuilder<VineshieldDatabase>(context,path) }
        try {
            block(ProtectionInterruptionChecks(AndroidProtectionBackendStorage(root),seed={ legacy -> SealiteProtectionBackendChecks(AndroidProtectionBackendStorage(root),builder).seedSource(legacy) }, readFixtureFile={ name,size ->
                val file=File(root,name)
                check(file.length()==size.toLong())
                file.readBytes()
            }) { keys ->
                AndroidNativeProtectionAccess(root,keys,roomProtectionAccess(builder),
                    roomSourceSchemaProof { Room.inMemoryDatabaseBuilder<VineshieldDatabase>(context) })
            })
        } finally { root.deleteRecursively() }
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

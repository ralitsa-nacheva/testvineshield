package com.rncoding.testvineshield.core.data.database_protection

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import com.rncoding.testvineshield.core.domain.database_protection.*

/** Borrowed only inside native exclusion; cleanup completes before the retained Room pool opens. */
internal class NativeDatabaseProtectionSession(
    keyRepository: DatabaseKeyRepository,
    private val inventory: DatabaseBootstrapInventoryRepository,
    private val journal: DatabaseProtectionJournalStore,
    private val backend: SealiteProtectionBackend,
    private val storage: ProtectionBackendStorage,
    private val schema: SQLiteSourceSchemaProof
) : DatabaseProtectionSession {
    private val live=MutableStateFlow(true)
    fun expire() { live.value=false }
    private fun requireLive()=check(live.value) { "Protection session has ended." }
    override val keys: DatabaseKeyRepository=object : DatabaseKeyRepository {
        override suspend fun load(): DatabaseKeyLoadResult {
            requireLive();val result=keyRepository.load()
            if(!live.value) { if(result is DatabaseKeyLoadResult.Available) result.key.close();requireLive() }
            return result
        }
        override suspend fun createCandidate(): DatabaseKeyCreationResult {
            requireLive()
            val state=inventory.inspect()
            check(DatabaseBootstrapPlanner.decide(state,true)==DatabaseBootstrapDecision.PrepareKeyForRecordedIntent) {
                "Key creation is not authorized by the recorded inventory."
            }
            if((state.journal as ProtectionJournal.Record).source==ProtectionSource.Plaintext) {
                check(validatePlaintext()) { "Source schema is unsupported." }
            }
            val result=keyRepository.createCandidate()
            if(!live.value) { if(result is DatabaseKeyCreationResult.Created) result.key.close();requireLive() }
            return result
        }
    }
    override suspend fun inspect(): DatabaseBootstrapInventory {
        requireLive();val result=inventory.inspect();requireLive();return result
    }
    override fun commit(expected: ProtectionJournal.Record?,next: ProtectionJournal.Record): JournalCommit {
        requireLive();return journal.transition(expected,next)
    }
    override suspend fun validatePlaintext(): Boolean {
        requireLive()
        if(!backend.preflightPlaintext()) return false
        val result=BundledSQLiteDriver().open(storage.path(ProtectionDatabaseFile.Source),1).use { schema.verify(it) }
        requireLive();return result
    }
    override suspend fun buildCandidate(source: ProtectionSource,key: OwnedDatabaseKey) {
        requireLive()
        if(source==ProtectionSource.Plaintext) check(validatePlaintext()) { "Source schema is unsupported." }
        backend.buildCandidate(source,key);requireLive()
    }
    override suspend fun verifyCopy(source: ProtectionSource,key: OwnedDatabaseKey): Boolean {
        requireLive()
        if(source==ProtectionSource.Plaintext && !validatePlaintext()) return false
        val result=backend.verifyCopy(source,key);requireLive();return result
    }
    override suspend fun migrateAndVerify(source: ProtectionSource,key: OwnedDatabaseKey): Boolean {
        requireLive()
        if(source==ProtectionSource.Plaintext && !validatePlaintext()) return false
        val result=backend.migrateAndVerify(source,key) && backend.verifyProtectedSchema(key,schema)
        requireLive();return result
    }
    override suspend fun verifyActive(key: OwnedDatabaseKey): Boolean {
        requireLive();val result=backend.verifyActive(key,schema) && backend.verifyProtectedSchema(key,schema)
        requireLive();return result
    }

    override suspend fun cleanupVerified(key:OwnedDatabaseKey):Boolean {
        requireLive()
        try {
            val state=inspect()
            if(DatabaseBootstrapPlanner.decide(state,true) !is DatabaseBootstrapDecision.VerifyActive) return false
            val record=state.journal as? ProtectionJournal.Record ?: return false
            if(record.phase !in listOf(ProtectionPhase.Active,ProtectionPhase.Cleaned)) return false
            if(!verifyActive(key)) return false
            if(record.phase==ProtectionPhase.Cleaned) return obsoleteFilesAbsent(storage.probe)
            val files=storage as? ProtectionCleanupFiles ?: return false
            // Validate every obsolete node before the first removal. No arbitrary path or fallback.
            if(ProtectionCleanupLayout.names.any {
                val node=storage.probe.read(it,0)
                node.kind==ProbeKind.Unavailable || (it in DatabaseProtectionLayout.REFERENCE_LOCKS && node.kind==ProbeKind.Regular && node.length!=0L)
            }) return false
            files.confirmProtectedDurable()
            for(name in ProtectionCleanupLayout.names) {
                currentCoroutineContext().ensureActive();requireLive()
                files.removeObsolete(name)
            }
            if(!obsoleteFilesAbsent(storage.probe) || !verifyActive(key)) return false
            files.confirmProtectedDurable()
            currentCoroutineContext().ensureActive();requireLive()
            return journal.transition(record,record.copy(phase=ProtectionPhase.Cleaned),resumeCleanup=true)==JournalCommit.Confirmed
        } catch(error:CancellationException) { throw error }
        catch(_:Exception) { return false }
    }
}

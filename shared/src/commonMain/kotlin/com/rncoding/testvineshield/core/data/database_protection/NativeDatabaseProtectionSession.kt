package com.rncoding.testvineshield.core.data.database_protection

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.flow.MutableStateFlow
import com.rncoding.testvineshield.core.domain.database_protection.*

/** Borrowed only inside a native exclusion/journal scope. No active application Room lease yet. */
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
        requireLive();val result=backend.verifyActive(key) && backend.verifyProtectedSchema(key,schema)
        requireLive();return result
    }
}

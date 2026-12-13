package com.rncoding.testvineshield.core.data.database_protection

import com.rncoding.testvineshield.core.domain.database_protection.*
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class NativeDatabaseProtectionSessionTest {
    private class Fixture {
        var keyCalls=0;var reads=0
        var onLoad:(()->Unit)?=null
        var returned:OwnedDatabaseKey?=null
        val missing=DatabaseFileState(DatabaseFileKind.Missing)
        val storage=object : ProtectionBackendStorage {
            override val probe=object : DatabaseProtectionFileProbe {
                override fun list():DirectoryProbeResult { reads++;return DirectoryProbeResult(emptySet()) }
                override fun read(name:String,limit:Int):FileProbeResult { reads++;return FileProbeResult(ProbeKind.Missing) }
            }
            override fun path(file:ProtectionDatabaseFile):String=error("Must not open")
            override fun reserveEmpty(file:ProtectionDatabaseFile)=error("Must not create")
        }
        val keys=object : DatabaseKeyRepository {
            override suspend fun load():DatabaseKeyLoadResult {
                keyCalls++;val key=OwnedDatabaseKey(ByteArray(32){7});returned=key;onLoad?.invoke()
                return DatabaseKeyLoadResult.Available(key)
            }
            override suspend fun createCandidate():DatabaseKeyCreationResult { keyCalls++;error("Must not create") }
        }
        val journal=DatabaseProtectionJournalStore(object : ProtectionJournalFiles {
            override fun hasStaged()=error("Must not write")
            override fun readCurrent():ByteArray?=error("Must not write")
            override fun writeStaged(bytes:ByteArray)=error("Must not write")
            override fun replaceWithStaged()=error("Must not write")
            override fun confirmDurable()=error("Must not write")
        })
        val session=NativeDatabaseProtectionSession(keys,object : DatabaseBootstrapInventoryRepository {
            override suspend fun inspect()=DatabaseBootstrapInventory(missing,missing,missing,DatabaseKeyPresence.Missing,ProtectionJournal.Missing)
        },journal,SealiteProtectionBackend(storage,ProtectedRoomAccess { _,_-> error("Must not open") }),storage,
            SQLiteSourceSchemaProof { error("Must not open") })
    }
    @Test fun expiredKeyReadNeverInvokesRepository():Unit=runBlocking {
        val f=Fixture();f.session.expire();assertFailsWith<IllegalStateException> { f.session.keys.load() };assertEquals(0,f.keyCalls)
    }
    @Test fun escapedKeyProxyCannotCreateAfterExpiry():Unit=runBlocking {
        val f=Fixture();val proxy=f.session.keys;f.session.expire()
        assertFailsWith<IllegalStateException> { proxy.createCandidate() };assertEquals(0,f.keyCalls)
    }
    @Test fun expiredNativeVerificationNeverTouchesFiles():Unit=runBlocking {
        val f=Fixture();f.session.expire()
        OwnedDatabaseKey(ByteArray(32){7}).use { assertFailsWith<IllegalStateException> { f.session.verifyActive(it) } }
        assertEquals(0,f.reads)
    }
    @Test fun expiredJournalWriteNeverReachesStore():Unit=runBlocking {
        val f=Fixture();f.session.expire()
        assertFailsWith<IllegalStateException> { f.session.commit(null,ProtectionJournal.Record(ProtectionSource.Fresh,ProtectionPhase.Preparing)) }
    }
    @Test fun lateReturnedKeyIsClosedWhenScopeExpired():Unit=runBlocking {
        val f=Fixture();f.onLoad={ f.session.expire() }
        assertFailsWith<IllegalStateException> { f.session.keys.load() }
        assertFailsWith<IllegalStateException> { checkNotNull(f.returned).withBytes { } }
    }
    @Test fun unrecordedScopeCannotCreateKey():Unit=runBlocking {
        val f=Fixture();assertFailsWith<IllegalStateException> { f.session.keys.createCandidate() };assertEquals(0,f.keyCalls)
    }

    @Test fun expiredCleanupCannotTouchFiles():Unit=runBlocking {
        val f=Fixture();f.session.expire()
        OwnedDatabaseKey(ByteArray(32){7}).use { assertFailsWith<IllegalStateException> { f.session.cleanupVerified(it) } }
        assertEquals(0,f.reads)
    }
}

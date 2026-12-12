@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.rncoding.testvineshield.core.data.database_protection

import com.rncoding.testvineshield.core.domain.database_protection.DatabaseKeyRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import platform.Foundation.NSFileManager
import platform.posix.*

/** Advisory FD lease survives coroutine suspension; all journal/session entry points share it. */
internal object IosProtectionSessionLock {
    private val mutex=Mutex()
    suspend fun <T> withSession(root:String,block:suspend (DatabaseProtectionJournalStore)->T): T = withContext(Dispatchers.Default) {
        mutex.withLock {
            val probe=IosDatabaseProtectionFileProbe(root)
            check(!probe.list().unavailable)
            check(NSFileManager.defaultManager.createDirectoryAtPath(root,true,null,null))
            check(probe.read(DatabaseProtectionLayout.LOCK,0).kind!=ProbeKind.Unavailable)
            val fd=open("$root/${DatabaseProtectionLayout.LOCK}",O_RDWR or O_CREAT or O_NOFOLLOW,0x180)
            check(fd>=0)
            var locked=false
            try {
                while(flock(fd,LOCK_EX or LOCK_NB)!=0) {
                    check(errno==EWOULDBLOCK || errno==EAGAIN) { "Protection lock unavailable." }
                    delay(25)
                }
                locked=true
                val journal=DatabaseProtectionJournalStore(IosProtectionJournalFiles(root))
                try { coroutineScope { block(journal) } } finally { journal.closeSession() }
            } finally {
                if(locked) flock(fd,LOCK_UN)
                close(fd)
            }
        }
    }
}

/** Caller must exclude all ordinary app/worker Room pools until this scope ends. Unbound to DI. */
internal class IosNativeProtectionAccess(
    private val root:String,
    private val keys:DatabaseKeyRepository,
    private val room:ProtectedRoomAccess,
    private val schema:SQLiteSourceSchemaProof
) : DatabaseProtectionExclusiveAccess {
    override suspend fun <T> withSession(block:suspend (DatabaseProtectionSession)->T): T =
        IosProtectionSessionLock.withSession(root) { journal ->
            val storage=IosProtectionBackendStorage(root)
            val session=NativeDatabaseProtectionSession(keys,DatabaseBootstrapInventoryRepositoryImpl(storage.probe,keys),
                journal,SealiteProtectionBackend(storage,room),storage,schema)
            try { coroutineScope { block(session) } } finally { session.expire() }
        }
}

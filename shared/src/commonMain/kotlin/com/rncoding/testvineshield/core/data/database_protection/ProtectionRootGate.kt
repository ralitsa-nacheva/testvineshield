package com.rncoding.testvineshield.core.data.database_protection

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Per-root in-process coordination; OS locks remain authoritative across processes/path aliases. */
internal class ProtectionRootGate {
    private class Entry { val mutex=Mutex();var users=0 }
    private val registry=Mutex()
    private val entries=mutableMapOf<String,Entry>()
    suspend fun <T> withRoot(root:String,block:suspend()->T):T {
        val entry=registry.withLock { entries.getOrPut(root) { Entry() }.also { it.users++ } }
        try { return entry.mutex.withLock { block() } }
        finally { withContext(NonCancellable) {
            registry.withLock { if(--entry.users==0) entries.remove(root) }
        } }
    }
}

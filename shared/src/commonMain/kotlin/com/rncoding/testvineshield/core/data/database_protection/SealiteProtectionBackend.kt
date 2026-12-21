package com.rncoding.testvineshield.core.data.database_protection

import androidx.sqlite.execSQL
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.rncoding.testvineshield.core.domain.database_protection.OwnedDatabaseKey
import com.rncoding.testvineshield.core.domain.database_protection.ProtectionSource
import io.github.pasichdev.sealite.Sealite
import io.github.pasichdev.sealite.SealiteDriver
import io.github.pasichdev.sealite.SealiteKey
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Must close every Room pool before returning, including failure/cancellation. Driver is borrowed. */
internal fun interface ProtectedRoomAccess {
    suspend fun openAndValidate(path: String, driver: SQLiteDriver)
}

/**
 * Concrete native adapter used by the retained protected startup. Caller must hold the complete exclusive
 * protection session, including all app/worker/process writer exclusion. Calls must be serialized.
 * References are never overwritten/deleted/reused across sessions; two occupied slots stop progress.
 */
internal class SealiteProtectionBackend(
    private val storage: ProtectionBackendStorage,
    private val room: ProtectedRoomAccess
) {
    private var referenceOwnedHere: ProtectionDatabaseFile? = null

    /** Engine/version preflight only; the coordinator source-schema contract needs separate proof. */
    suspend fun preflightPlaintext(): Boolean {
        currentCoroutineContext().ensureActive()
        requireRegular(ProtectionDatabaseFile.Source)
        return BundledSQLiteDriver().open(storage.path(ProtectionDatabaseFile.Source),1).use { valid(it) && version(it) in 14..20 }
    }

    suspend fun buildCandidate(source: ProtectionSource, key: OwnedDatabaseKey) {
        currentCoroutineContext().ensureActive()
        check(!storage.hasFootprint(ProtectionDatabaseFile.Candidate)) { "Candidate already exists; preserve it." }
        if (source == ProtectionSource.Plaintext) {
            check(preflightPlaintext()) { "Unsupported source; preserve it." }
            export(ProtectionDatabaseFile.Candidate,key)
        } else {
            check(!storage.hasFootprint(ProtectionDatabaseFile.Source)) { "Fresh source mismatch." }
            createFresh(ProtectionDatabaseFile.Candidate,key)
        }
    }

    suspend fun verifyCopy(source: ProtectionSource, key: OwnedDatabaseKey): Boolean {
        currentCoroutineContext().ensureActive()
        if (source == ProtectionSource.Plaintext) {
            if (!preflightPlaintext()) return false
            return comparePlaintext(ProtectionDatabaseFile.Candidate,key)
        }
        if (storage.hasFootprint(ProtectionDatabaseFile.Source)) return false
        val reference=reference(source,key)
        return compareProtected(reference,ProtectionDatabaseFile.Candidate,key,false)
    }

    suspend fun migrateAndVerify(source: ProtectionSource, key: OwnedDatabaseKey): Boolean {
        currentCoroutineContext().ensureActive()
        if (source == ProtectionSource.Plaintext && !preflightPlaintext()) return false
        if (source == ProtectionSource.Fresh && storage.hasFootprint(ProtectionDatabaseFile.Source)) return false
        // A fresh independently proved reference also handles an already-migrated candidate.
        val expected=reference(source,key)
        if (!keyed(ProtectionDatabaseFile.Candidate,key) { valid(it) && version(it) in 14..20 }) return false
        openRoom(expected,key)
        openRoom(ProtectionDatabaseFile.Candidate,key)
        return compareProtected(expected,ProtectionDatabaseFile.Candidate,key,true)
    }

    suspend fun verifyActive(key: OwnedDatabaseKey, proof: SQLiteSourceSchemaProof): Boolean {
        currentCoroutineContext().ensureActive()
        val old=keyed(ProtectionDatabaseFile.Candidate,key) { c ->
            if(!valid(c) || version(c) !in 15..20 || !proof.verify(c)) return@keyed -1
            version(c)
        }
        if(old<0) return false
        if(old<20) {
            val target=proof.canonicalSnapshot()
            requireRegular(ProtectionDatabaseFile.Candidate)
            raw(key).use { secret -> SealiteDriver(secret).use { driver ->
                // No CREATE; under the session's retained root exclusion, before any Room pool opens.
                driver.open(storage.path(ProtectionDatabaseFile.Candidate),2).use { c ->
                    check(text(c,"PRAGMA cipher_status")=="1")
                    c.prepare("PRAGMA cipher_integrity_check").use { check(!it.step()) }
                    c.execSQL("PRAGMA foreign_keys=ON");c.execSQL("PRAGMA synchronous=FULL")
                    SQLiteContextCleanupSchemaUpgrade().upgrade(c,target)
                }
            } }
        }
        openRoom(ProtectionDatabaseFile.Candidate,key)
        return keyed(ProtectionDatabaseFile.Candidate,key) { valid(it) && version(it)==20 }
    }

    /** Used by the scoped session to require strict canonical schema metadata after keyed reopen. */
    suspend fun verifyProtectedSchema(key: OwnedDatabaseKey,proof: SQLiteSourceSchemaProof): Boolean =
        keyed(ProtectionDatabaseFile.Candidate,key) { proof.verify(it) }

    private suspend fun reference(source: ProtectionSource,key: OwnedDatabaseKey): ProtectionDatabaseFile {
        referenceOwnedHere?.let { return it }
        val file=listOf(ProtectionDatabaseFile.Reference,ProtectionDatabaseFile.RetryReference)
            .firstOrNull { !storage.hasFootprint(it) } ?: error("Verification slots occupied; preserve all files.")
        if (source==ProtectionSource.Plaintext) {
            export(file,key)
            check(comparePlaintext(file,key)) { "Reference copy not verified; preserve all files." }
        } else createFresh(file,key)
        referenceOwnedHere=file
        return file
    }

    private fun export(target: ProtectionDatabaseFile,key: OwnedDatabaseKey) {
        check(!storage.hasFootprint(target))
        raw(key).use { Sealite.encryptPlaintext(storage.path(ProtectionDatabaseFile.Source),storage.path(target),it) }
    }
    private suspend fun createFresh(file: ProtectionDatabaseFile,key: OwnedDatabaseKey) {
        check(!storage.hasFootprint(file))
        storage.reserveEmpty(file) // Exclusive owner; a crash leaves an incomplete file, never overwritten.
        raw(key).use { secret -> SealiteDriver(secret).use { driver -> room.openAndValidate(storage.path(file),driver) } }
        check(keyed(file,key) { valid(it) && version(it)==20 })
    }
    private suspend fun openRoom(file: ProtectionDatabaseFile,key: OwnedDatabaseKey) {
        check(keyed(file,key) { valid(it) && version(it) in 14..20 }) // Never open/create an absent/wrong-key file via Room.
        raw(key).use { secret -> SealiteDriver(secret).use { driver -> room.openAndValidate(storage.path(file),driver) } }
    }
    private suspend fun comparePlaintext(file: ProtectionDatabaseFile,key: OwnedDatabaseKey): Boolean {
        requireRegular(ProtectionDatabaseFile.Source)
        return keyed(file,key) { protected ->
            BundledSQLiteDriver().open(storage.path(ProtectionDatabaseFile.Source),1).use { original ->
                SQLiteContentVerifier(4L*1024*1024).compare(original,protected)==ContentVerification.Equal
            }
        }
    }
    private suspend fun compareProtected(a: ProtectionDatabaseFile,b: ProtectionDatabaseFile,key: OwnedDatabaseKey,migrated: Boolean): Boolean =
        keyed(a,key) { expected -> keyed(b,key) { candidate ->
            if(migrated) SQLiteMigrationVerifier(SQLiteContentVerifier(4L*1024*1024)).compare(expected,candidate,20)==ContentVerification.Equal
            else SQLiteContentVerifier(4L*1024*1024).compare(expected,candidate)==ContentVerification.Equal
        } }

    private suspend fun <T> keyed(file: ProtectionDatabaseFile,key: OwnedDatabaseKey,block: suspend (SQLiteConnection)->T): T {
        currentCoroutineContext().ensureActive()
        requireRegular(file)
        return raw(key).use { secret -> SealiteDriver(secret).use { driver -> driver.open(storage.path(file),1).use { connection ->
            check(text(connection,"PRAGMA cipher_version").isNotBlank())
            check(text(connection,"PRAGMA cipher_status")=="1")
            connection.prepare("PRAGMA cipher_integrity_check").use { check(!it.step()) }
            block(connection)
        } } }
    }
    private fun requireRegular(file: ProtectionDatabaseFile) {
        check(!storage.probe.list().unavailable)
        check(storage.probe.read(file.fileName,0).let { it.kind==ProbeKind.Regular && it.length>0 }) { "Database unavailable; preserve it." }
        // Observe sidecars too; reject non-regular/symlink nodes before native access.
        storage.hasFootprint(file)
    }
    private fun raw(key: OwnedDatabaseKey)=key.withBytes { SealiteKey.raw(it) }
    private fun version(c: SQLiteConnection)=c.prepare("PRAGMA user_version").use { check(it.step());it.getLong(0).toInt() }
    private fun text(c: SQLiteConnection,sql: String)=c.prepare(sql).use { check(it.step());it.getText(0) }
    private suspend fun valid(c: SQLiteConnection): Boolean {
        currentCoroutineContext().ensureActive()
        c.prepare("PRAGMA integrity_check").use { if(!it.step() || it.getText(0)!="ok" || it.step()) return false }
        c.prepare("PRAGMA foreign_key_check").use { if(it.step()) return false }
        return true
    }
}

package com.rncoding.testvineshield.core.data.backup

import androidx.room.RoomDatabase
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.rncoding.testvineshield.core.data.database_protection.*
import com.rncoding.testvineshield.core.data.local.database.VineshieldDatabase
import com.rncoding.testvineshield.core.data.local.database.scopedProtectedRoom
import com.rncoding.testvineshield.core.data.local.database.entities.WeatherHistoryEntity
import com.rncoding.testvineshield.core.data.local.database.entities.UserEntity
import com.rncoding.testvineshield.core.data.local.database.seed.PredefinedDiseaseCatalogue
import com.rncoding.testvineshield.core.domain.auth.AuthState
import com.rncoding.testvineshield.core.domain.backup.*
import com.rncoding.testvineshield.core.domain.database_protection.*
import com.rncoding.testvineshield.core.domain.datamodels.UserDomainModel
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.time.AppClock
import io.github.pasichdev.sealite.SealiteDriver
import io.github.pasichdev.sealite.SealiteKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.datetime.LocalDate
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlin.test.*

/** No @Test methods: native wrappers alone create isolated roots and invoke these checks. */
internal class ProtectedRestoreInstallation(
    val storage: ProtectionBackendStorage,
    private val builder: (String) -> RoomDatabase.Builder<VineshieldDatabase>,
    value: Byte,
    private val access: (DatabaseKeyRepository) -> DatabaseProtectionExclusiveAccess
) {
    private val keyByte = value
    var keyCreations = 0
        private set
    private val keys = object : DatabaseKeyRepository {
        override suspend fun load(): DatabaseKeyLoadResult = if (keyCreations == 0) DatabaseKeyLoadResult.Missing
            else DatabaseKeyLoadResult.Available(OwnedDatabaseKey(ByteArray(32) { keyByte }))
        override suspend fun createCandidate(): DatabaseKeyCreationResult {
            if (keyCreations != 0) return DatabaseKeyCreationResult.AlreadyExists
            keyCreations++
            return DatabaseKeyCreationResult.Created(OwnedDatabaseKey(ByteArray(32) { keyByte }))
        }
    }
    suspend fun use(block: suspend (VineshieldDatabase) -> Unit) {
        scopedProtectedRoom(access(keys), storage.path(ProtectionDatabaseFile.Candidate), builder)
            .withDatabase { block(it.requireOpen().database) }
        assertEquals(1, keyCreations)
        assertFalse(storage.hasFootprint(ProtectionDatabaseFile.Source))
        assertTrue(obsoleteFilesAbsent(storage.probe))
    }
    fun assertEncryptedAndRejectsOtherKey(other: Byte) {
        val header=storage.probe.read(DatabaseProtectionLayout.CANDIDATE,16)
        assertEquals(ProbeKind.Regular,header.kind)
        assertEquals(16,header.prefix.size)
        assertFalse(header.prefix.contentEquals("SQLite format 3\u0000".encodeToByteArray()))
        assertFails {
            BundledSQLiteDriver().open(storage.path(ProtectionDatabaseFile.Candidate), 1).use { c ->
                c.prepare("SELECT count(*) FROM user").use { it.step() }
            }
        }
        OwnedDatabaseKey(ByteArray(32) { other }).use { key -> key.withBytes { SealiteKey.raw(it) }.use { secret ->
            SealiteDriver(secret).use { driver ->
                assertFails { driver.open(storage.path(ProtectionDatabaseFile.Candidate), 1).use { c ->
                    c.prepare("SELECT count(*) FROM user").use { it.step() }
                } }
            }
        } }
    }
}

internal class ProtectedRestoreChecks(
    private val source: ProtectedRestoreInstallation,
    private val destination: ProtectedRestoreInstallation,
    cipher: BackupCipher
) {
    private val codec = BackupArchiveCodecImpl(cipher)
    private val clock = object : AppClock {
        override fun nowMillis() = 1000L
        override fun today(timeZoneId: String) = LocalDate(2026, 12, 14)
    }
    private data class Archive(val bytes: ByteArray, val snapshot: OwnedBackupSnapshot)
    private data class Destination(val owner: Long, val sentinel: Long)
    private suspend fun capture(db: VineshieldDatabase, owner: Long) =
        assertIs<Result.Success<OwnedBackupSnapshot>>(BackupSnapshotRepositoryImpl(db).capture(owner, 100)).data
    private suspend fun execute(db: VineshieldDatabase, sql: String) {
        db.useWriterConnection { c -> c.usePrepared(sql) { it.step() } }
    }
    private suspend fun scalar(db: VineshieldDatabase, sql: String): Long =
        db.useReaderConnection { c -> c.usePrepared(sql) { check(it.step()); it.getLong(0) } }
    private fun auth(owner: Long) = MutableStateFlow<AuthState>(AuthState.Authenticated(UserDomainModel(owner, "destination@example.invalid")))
    private fun engine(db: VineshieldDatabase, state: MutableStateFlow<AuthState>) = BackupRestoreEngineImpl(db, state, codec, clock)
    private suspend fun stage(engine: BackupRestoreEngineImpl, bytes: ByteArray): StagedBackupImport {
        val password = "portable test passphrase".toCharArray()
        return try { assertIs<Result.Success<StagedBackupImport>>(engine.stage(bytes, password)).data }
        finally { password.fill('\u0000') }
    }
    private suspend fun seal(snapshot: OwnedBackupSnapshot): ByteArray {
        val password = "portable test passphrase".toCharArray()
        return try { codec.seal(snapshot, password) } finally { password.fill('\u0000') }
    }
    private suspend fun archive(): Archive {
        var snapshot: OwnedBackupSnapshot? = null
        source.use { db ->
            val owner = db.userDao().insertUser(UserEntity(email="source@example.invalid", passwordHash="SOURCE_HASH", passwordSalt="SOURCE_SALT"))
            db.userDao().insertUser(UserEntity(email="source-other@example.invalid", passwordHash="OTHER_SOURCE_HASH", passwordSalt="OTHER_SOURCE_SALT"))
            seedProtectedRestoreGraph(db, owner)
            val captured = capture(db, owner)
            snapshot = captured
            assertTrue(captured.tables.all { it.rows.isNotEmpty() }, "All portable tables must be populated")
            assertTrue(captured.tables.none { it.name in setOf("user", "security_settings") })
        }
        val captured = checkNotNull(snapshot)
        // Both the source pool and its native exclusion have ended before portable transfer.
        source.assertEncryptedAndRejectsOtherKey(9)
        return Archive(seal(captured), captured)
    }
    private suspend fun initializeDestination(): Destination {
        var identities: Destination? = null
        destination.use { db ->
            val sentinel = db.userDao().insertUser(UserEntity(email="sentinel@example.invalid", passwordHash="SENTINEL_HASH", passwordSalt="SENTINEL_SALT"))
            val owner = db.userDao().insertUser(UserEntity(email="destination@example.invalid", passwordHash="DEST_HASH", passwordSalt="DEST_SALT"))
            identities = Destination(owner, sentinel)
            db.diseaseDao().insertPredefinedDiseases(listOf(PredefinedDiseaseCatalogue.diseases.first().copy(diseaseId=500)))
            execute(db, "INSERT INTO vineyard(vineyard_id,user_id,name,size,country,city,latitude,longitude,time_zone,elevation,sort_order,created_at,updated_at,size_unit) VALUES(100,$sentinel,'SENTINEL',2,'BG','Sofia',42,23,'Europe/Sofia',NULL,0,'2026-12-01','2026-12-01',NULL)")
            execute(db, "INSERT INTO disease(disease_id,code,name,description,vectors,factors,treatment_suggestion,is_predefined,workspace_id) SELECT 501,'private-code','SENTINEL_CUSTOM','','','','',0,workspace_id FROM workspace WHERE owner_user_id=$sentinel")
            execute(db, "INSERT INTO security_settings(user_id,biometric_enabled,app_pin_enabled,inactivity_lock_enabled,inactivity_timeout_millis,device_credential_enabled) VALUES($owner,0,0,0,900000,0),($sentinel,0,0,1,60000,0)")
            assertEquals(0L, scalar(db, "SELECT count(*) FROM vineyard WHERE user_id=$owner"))
        }
        destination.assertEncryptedAndRejectsOtherKey(7)
        return checkNotNull(identities)
    }
    /** Ignore shared canonical additions when testing the sentinel's own data; retain all custom links. */
    private fun owned(snapshot: OwnedBackupSnapshot): List<BackupTable> {
        val customIds = listOf("disease", "symptom").associateWith { name ->
            val table = snapshot.tables.single { it.name == name }
            table.rows.filter { it[table.columns.indexOf("is_predefined")] == BackupValue.Integer(0) }
                .map { it[table.columns.indexOf(name + "_id")] }.toSet()
        }
        return snapshot.tables.map { table -> when (table.name) {
            "disease", "symptom" -> table.copy(rows=table.rows.filter { it[table.columns.indexOf("is_predefined")] == BackupValue.Integer(0) })
            "disease_symptom_cross_ref" -> table.copy(rows=table.rows.filter {
                it[table.columns.indexOf("disease_id")] in customIds.getValue("disease") || it[table.columns.indexOf("symptom_id")] in customIds.getValue("symptom")
            })
            else -> table
        } }
    }
    private suspend fun nonportable(db: VineshieldDatabase): List<List<String>> = db.useReaderConnection { c ->
        buildList {
            c.usePrepared("SELECT user_id,user_email,pass_hash,pass_salt FROM user ORDER BY user_id") { s ->
                while(s.step()) add(listOf("user",s.getLong(0).toString(),s.getText(1),s.getText(2),s.getText(3)))
            }
            c.usePrepared("SELECT user_id,biometric_enabled,app_pin_enabled,inactivity_lock_enabled,inactivity_timeout_millis,device_credential_enabled FROM security_settings ORDER BY user_id") { s ->
                while(s.step()) add(listOf("security") + (0..5).map { s.getLong(it).toString() })
            }
        }
    }
    private suspend fun unchangedView(db: VineshieldDatabase, ids: Destination): List<Any> =
        listOf(capture(db,ids.owner),capture(db,ids.sentinel),nonportable(db),db.useReaderConnection { c ->
            c.usePrepared("SELECT name,seq FROM sqlite_sequence ORDER BY name") { s -> buildList { while(s.step()) add(s.getText(0) to s.getLong(1)) } }
        })

    /** Fixture has one row per table except the canonical/custom disease pair, in stable PK order.
     * Compare every scalar/edge after explicit identity mapping, not only table counts. */
    private fun assertRemappedGraph(before: OwnedBackupSnapshot, after: OwnedBackupSnapshot) {
        val old = before.tables.associateBy { it.name }
        val current = after.tables.associateBy { it.name }
        val identities = BackupTablePolicy.tables.filter { it.primaryKey.size == 1 }.associate { spec ->
            val a = old.getValue(spec.name); val b = current.getValue(spec.name)
            assertEquals(a.rows.size,b.rows.size,spec.name)
            val index = a.columns.indexOf(spec.primaryKey.single())
            spec.name to a.rows.zip(b.rows).associate { (x,y) -> x[index] to y[index] }
        }
        for (spec in BackupTablePolicy.tables) {
            val original = old.getValue(spec.name); val imported = current.getValue(spec.name)
            assertEquals(original.columns,imported.columns)
            assertEquals(original.rows.size,imported.rows.size)
            for ((a,b) in original.rows.zip(imported.rows)) {
                val expected = original.columns.zip(a).toMap().toMutableMap()
                if (spec.primaryKey.size == 1) {
                    val pk = spec.primaryKey.single()
                    expected[pk] = identities.getValue(spec.name).getValue(expected.getValue(pk))
                }
                for (ref in spec.references) {
                    val value = a[original.columns.indexOf(ref.column)]
                    if (value != BackupValue.Null) expected[ref.column] = identities.getValue(ref.table).getValue(value)
                }
                if (spec.name == "vineyard") expected["user_id"] = BackupValue.Integer(after.sourceOwnerId)
                if (spec.name == "workspace") expected["owner_user_id"] = BackupValue.Integer(after.sourceOwnerId)
                if (spec.name == "weather_history_archive") {
                    val archive = Json.decodeFromString<WeatherHistoryEntity>((expected.getValue("row_json") as BackupValue.Text).value)
                    val stored = Json.decodeFromString<WeatherHistoryEntity>((b[original.columns.indexOf("row_json")] as BackupValue.Text).value)
                    assertEquals(archive.copy(vineyardId=(expected.getValue("vineyard_id") as BackupValue.Integer).value,
                        weatherId=(expected.getValue("weather_id") as BackupValue.Integer).value),stored)
                    // Serialized whitespace/order is irrelevant after full typed comparison.
                    expected["row_json"] = b[original.columns.indexOf("row_json")]
                }
                assertEquals(original.columns.map { expected.getValue(it) },b,spec.name)
            }
        }
    }

    suspend fun completeGraphRestoresAcrossKeysAndSurvivesReopen() {
        val archive = archive()
        try {
            val ids = initializeDestination()
            var restored: OwnedBackupSnapshot? = null
            var sentinelBefore: List<BackupTable>? = null
            var credentialsBefore: List<List<String>>? = null
            destination.use { db ->
                sentinelBefore = owned(capture(db, ids.sentinel)); credentialsBefore = nonportable(db)
                val restore = engine(db, auth(ids.owner)); val before = unchangedView(db, ids)
                val staged = stage(restore, archive.bytes)
                assertEquals(before, unchangedView(db,ids), "Authenticated preview must be read-only")
                assertIs<Result.Success<BackupImportOutcome>>(restore.commit(staged))
                assertEquals(Result.Error(BackupImportError(BackupImportFailure.Expired)), restore.commit(staged))
                for(table in listOf("risk_alert_stream","risk_alert_receipt","risk_alert_episode","risk_alert_audit"))
                    assertEquals(0L,scalar(db,"SELECT count(*) FROM $table"),"Imported history must remain inert")
                val imported = capture(db,ids.owner)
                restored = imported
                assertEquals(archive.snapshot.tables.associate { it.name to it.rows.size }, imported.tables.associate { it.name to it.rows.size })
                BackupImportValidation.validate(imported)
                assertRemappedGraph(archive.snapshot,imported)
                assertEquals(1L,scalar(db,"SELECT count(*) FROM vineyard WHERE user_id=${ids.owner} AND vineyard_id<>100"))
                assertEquals(1L,scalar(db,"SELECT count(*) FROM disease WHERE disease_id=500 AND is_predefined=1"))
                assertEquals(2L,scalar(db,"SELECT count(*) FROM disease WHERE code='private-code' AND is_predefined=0"))
                assertEquals(sentinelBefore,owned(capture(db,ids.sentinel)))
                assertEquals(credentialsBefore,nonportable(db))
            }
            destination.assertEncryptedAndRejectsOtherKey(7)
            repeat(2) { destination.use { db ->
                assertEquals(restored,capture(db,ids.owner))
                assertEquals(sentinelBefore,owned(capture(db,ids.sentinel)))
                assertEquals(credentialsBefore,nonportable(db))
                val exported = seal(capture(db,ids.owner))
                val password = "portable test passphrase".toCharArray()
                try { assertEquals(restored,codec.open(exported,password)) } finally { password.fill('\u0000');exported.fill(0) }
            } }
            source.use { db -> assertEquals(archive.snapshot,capture(db,archive.snapshot.sourceOwnerId)) }
        } finally { archive.bytes.fill(0) }
    }
    suspend fun wrongPassphraseTamperAndTruncationDoNotWrite() {
        val archive=archive()
        try {
            val ids=initializeDestination()
            destination.use { db ->
                val restore=engine(db,auth(ids.owner));val before=unchangedView(db,ids)
                val wrong="incorrect portable passphrase".toCharArray()
                try { assertEquals(Result.Error(BackupError(BackupFailure.CannotOpen)),restore.stage(archive.bytes,wrong)) } finally { wrong.fill('\u0000') }
                assertEquals(before,unchangedView(db,ids))
                val tampered=archive.bytes.copyOf().also { it[it.lastIndex]=(it.last().toInt() xor 1).toByte() }
                val truncated=archive.bytes.copyOf(archive.bytes.size-1)
                try {
                    for((bytes,reason) in listOf(tampered to BackupFailure.CannotOpen,truncated to BackupFailure.InvalidData)) {
                        val password="portable test passphrase".toCharArray()
                        try { assertEquals(Result.Error(BackupError(reason)),restore.stage(bytes,password)) } finally { password.fill('\u0000') }
                        assertEquals(before,unchangedView(db,ids))
                    }
                } finally { tampered.fill(0);truncated.fill(0) }
                assertIs<Result.Success<BackupImportOutcome>>(restore.commit(stage(restore,archive.bytes)))
            }
            destination.use { db -> assertEquals(1L,scalar(db,"SELECT count(*) FROM vineyard WHERE user_id=${ids.owner}")) }
        } finally { archive.bytes.fill(0) }
    }
    suspend fun lateEncryptedTransactionFailureRollsBackAndCanBeRestaged() {
        val archive=archive()
        try {
            val ids=initializeDestination()
            destination.use { db ->
                val restore=engine(db,auth(ids.owner));val staged=stage(restore,archive.bytes);val before=unchangedView(db,ids)
                execute(db,"CREATE TRIGGER p07c_fail_restore BEFORE INSERT ON weather_calculation BEGIN SELECT RAISE(ABORT,'synthetic late restore failure'); END")
                try { assertEquals(Result.Error(BackupImportError(BackupImportFailure.Unavailable)),restore.commit(staged));assertEquals(before,unchangedView(db,ids)) }
                finally { execute(db,"DROP TRIGGER p07c_fail_restore") }
            }
            destination.use { db ->
                assertEquals(0L,scalar(db,"SELECT count(*) FROM vineyard WHERE user_id=${ids.owner}"))
                val restore=engine(db,auth(ids.owner));assertIs<Result.Success<BackupImportOutcome>>(restore.commit(stage(restore,archive.bytes)))
            }
        } finally { archive.bytes.fill(0) }
    }
    suspend fun previewCannotBeReusedAfterProtectedPoolReopens() {
        val archive=archive()
        try {
            val ids=initializeDestination();var old:StagedBackupImport?=null
            destination.use { db -> old=stage(engine(db,auth(ids.owner)),archive.bytes) }
            destination.use { db ->
                val restore=engine(db,auth(ids.owner));val before=unchangedView(db,ids)
                assertEquals(Result.Error(BackupImportError(BackupImportFailure.Expired)),restore.commit(checkNotNull(old)))
                assertEquals(before,unchangedView(db,ids))
                assertIs<Result.Success<BackupImportOutcome>>(restore.commit(stage(restore,archive.bytes)))
            }
        } finally { archive.bytes.fill(0) }
    }
    suspend fun changedSessionCannotCommitIntoProtectedDestination() {
        val archive=archive()
        try {
            val ids=initializeDestination()
            destination.use { db ->
                val state=auth(ids.owner);val restore=engine(db,state);val staged=stage(restore,archive.bytes);val before=unchangedView(db,ids)
                state.value=AuthState.Locked(AuthState.Locked.LockReason.InactivityTimeout)
                assertEquals(Result.Error(AuthError.NoActiveSession),restore.commit(staged));assertEquals(before,unchangedView(db,ids))
                state.value=AuthState.Authenticated(UserDomainModel(ids.owner,"destination@example.invalid"))
                assertIs<Result.Success<BackupImportOutcome>>(restore.commit(stage(restore,archive.bytes)))
            }
        } finally { archive.bytes.fill(0) }
    }
}

package com.rncoding.testvineshield.core.data.backup

import androidx.room.RoomDatabase
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import com.rncoding.testvineshield.core.data.database_protection.ContentVerification
import com.rncoding.testvineshield.core.data.database_protection.SQLiteMigrationVerifier
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.rncoding.testvineshield.core.data.local.database.*
import com.rncoding.testvineshield.core.data.local.database.entities.*
import com.rncoding.testvineshield.core.data.local.database.seed.PredefinedDiseaseCatalogue
import com.rncoding.testvineshield.core.data.disease_risk.DiseaseRiskStateCodec
import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskModelType
import com.rncoding.testvineshield.core.domain.disease_risk.powdery.PowderyMildewRiskState
import com.rncoding.testvineshield.core.domain.datamodels.*
import com.rncoding.testvineshield.core.domain.backup.*
import com.rncoding.testvineshield.core.domain.error.*
import io.github.pasichdev.sealite.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.*

/** Test-only paths under a newly created cache/temp directory; never application DI or a live key. */
internal interface QualificationFiles {
    fun path(name: String): String
    fun read(name: String): ByteArray
    fun exists(name: String): Boolean
}

internal class SealiteQualificationChecks(
    private val files: QualificationFiles,
    private val builder: (String) -> RoomDatabase.Builder<VineshieldDatabase>
) {
    // Synthetic disposable fixture key. This code is excluded from all normal build source sets.
    private fun key(seed: Int = 31): SealiteKey {
        val bytes = ByteArray(32) { (seed + it).toByte() }
        return try { SealiteKey.raw(bytes) } finally { bytes.fill(0) }
    }
    private fun SQLiteConnection.execute(sql: String) = prepare(sql).use { while (it.step()) {} }
    private fun SQLiteConnection.number(sql: String): Long = prepare(sql).use { check(it.step()); it.getLong(0) }
    private fun SQLiteConnection.text(sql: String): String = prepare(sql).use { check(it.step()); it.getText(0) }
    private fun driver(seed: Int = 31): SealiteDriver = key(seed).use { SealiteDriver(it) }

    fun statementsAndKeyedIntegrity() {
        driver().use { driver -> driver.open(files.path("statements.db")).use { c ->
            assertTrue(c.text("PRAGMA cipher_version").isNotBlank())
            assertEquals(1L, c.number("PRAGMA cipher_status"))
            c.execute("CREATE TABLE fixture(id INTEGER PRIMARY KEY, text_value TEXT, blob_value BLOB)")
            c.prepare("INSERT INTO fixture VALUES(?1,?2,?3)").use { s ->
                s.bindLong(1, 1); s.bindText(2, "Лоза 🍇\u0000tail"); s.bindBlob(3, byteArrayOf(0, 1, -1))
                assertFalse(s.step()); s.reset(); s.clearBindings()
                s.bindLong(1, 2); s.bindNull(2); s.bindBlob(3, byteArrayOf()); assertFalse(s.step())
            }
            c.prepare("SELECT text_value,blob_value FROM fixture ORDER BY id").use { s ->
                assertTrue(s.step()); assertEquals("Лоза 🍇\u0000tail", s.getText(0))
                assertContentEquals(byteArrayOf(0, 1, -1), s.getBlob(1))
                assertTrue(s.step()); assertTrue(s.isNull(0)); assertContentEquals(byteArrayOf(), s.getBlob(1))
                assertFalse(s.step()); s.reset(); assertTrue(s.step())
            }
            c.execute("BEGIN IMMEDIATE"); c.execute("DELETE FROM fixture"); c.execute("ROLLBACK")
            assertEquals(2L, c.number("SELECT count(*) FROM fixture"))
            assertEquals("ok", c.text("PRAGMA integrity_check"))
            c.prepare("PRAGMA cipher_integrity_check").use { assertFalse(it.step()) }
        } }
        println("P06A provider: ${Sealite.versions}") // Versions only, never key or application data.
    }

    fun wrongKeyAndPlainReaderPreserveCiphertext() {
        driver().use { d -> d.open(files.path("wrong-key.db")).use { c ->
            c.execute("CREATE TABLE fixture(value TEXT)"); c.execute("INSERT INTO fixture VALUES('synthetic')")
        } }
        val before = files.read("wrong-key.db")
        driver(93).use { d ->
            val failure = assertFails { d.open(files.path("wrong-key.db")).close() }
            assertEquals(SealiteError.WRONG_KEY, Sealite.errorOf(failure))
        }
        assertContentEquals(before, files.read("wrong-key.db"))
        assertFails { BundledSQLiteDriver().open(files.path("wrong-key.db")).use { it.number("SELECT count(*) FROM sqlite_schema") } }
        driver().use { d -> d.open(files.path("wrong-key.db")).use { assertEquals(1L, it.number("SELECT count(*) FROM fixture")) } }
        key().use { assertEquals(Sealite.CheckResult.Missing, Sealite.check(files.path("missing.db"), it)) }
        assertFalse(files.exists("missing.db"))
    }

    fun walAndTwoConnections() {
        driver().use { d -> d.open(files.path("wal.db")).use { writer ->
            assertEquals("wal", writer.text("PRAGMA journal_mode=WAL").lowercase())
            writer.execute("PRAGMA wal_autocheckpoint=0")
            writer.execute("CREATE TABLE fixture(value TEXT)")
            val marker = "WAL qualification plaintext marker 0c13b170"
            writer.execute("INSERT INTO fixture VALUES('$marker')")
            assertTrue(files.exists("wal.db-wal")); assertTrue(files.read("wal.db-wal").isNotEmpty())
            val bytes = marker.encodeToByteArray()
            val wal = files.read("wal.db-wal")
            assertFalse((0..wal.size - bytes.size).any { offset -> bytes.indices.all { wal[offset + it] == bytes[it] } })
            d.open(files.path("wal.db")).use { reader ->
                writer.execute("BEGIN IMMEDIATE"); writer.execute("INSERT INTO fixture VALUES('uncommitted')")
                try { assertEquals(1L, reader.number("SELECT count(*) FROM fixture")) }
                finally { writer.execute("ROLLBACK") }
                assertEquals(1L, reader.number("SELECT count(*) FROM fixture"))
            }
        } }
        driver().use { d -> d.open(files.path("wal.db")).use { assertEquals(1L, it.number("SELECT count(*) FROM fixture")) } }
    }

    fun rekeySuccessPath() {
        key().use { old -> key(93).use { next ->
            driver().use { d -> d.open(files.path("rotation.db")).use { c ->
                c.execute("CREATE TABLE fixture(value TEXT)"); c.execute("INSERT INTO fixture VALUES('synthetic')")
            } }
            Sealite.rekey(files.path("rotation.db"), old, next)
            assertEquals(Sealite.CheckResult.WrongKey, Sealite.check(files.path("rotation.db"), old))
            driver(93).use { d -> d.open(files.path("rotation.db")).use { assertEquals(1L, it.number("SELECT count(*) FROM fixture")) } }
        } }
    }

    private fun dump(driver: SQLiteDriver, name: String): Map<String, List<List<String>>> = driver.open(files.path(name)).use { c ->
        val names = c.prepare("SELECT name FROM sqlite_schema WHERE type='table' ORDER BY name").use { s ->
            buildList { while (s.step()) add(s.getText(0)) }
        }
        names.associateWith { table -> c.prepare("SELECT * FROM \"${table.replace("\"", "\"\"")}\"").use { s ->
            buildList { while (s.step()) add(List(s.getColumnCount()) { col ->
                when (s.getColumnType(col)) {
                    1 -> "i:${s.getLong(col)}"
                    2 -> "r:${s.getDouble(col)}"
                    3 -> "t:${s.getText(col)}"
                    4 -> "b:${s.getBlob(col).joinToString(",")}" // synthetic data only, retained in memory
                    5 -> "null"
                    else -> error("Unknown SQLite type")
                }
            }) }.sortedBy { it.joinToString("\u0001") }
        } } + ("__schema__" to c.prepare("SELECT type,name,tbl_name,sql FROM sqlite_schema ORDER BY type,name").use { s ->
            buildList { while (s.step()) add(List(4) { if (s.isNull(it)) "null" else s.getText(it) }) }
        })
    }

    suspend fun fullRoomSchemaConversionAndArchiveCapture() {
        val plain = buildVineshieldDatabase(builder(files.path("room-plain.db")))
        lateinit var captured: OwnedBackupSnapshot
        var source = 0L
        try {
            source = plain.userDao().insertUser(UserEntity(email="qualification@example.invalid", passwordHash="SYNTHETIC_HASH", passwordSalt="SYNTHETIC_SALT"))
            fixture(plain, source)
            val other = plain.userDao().insertUser(UserEntity(email="second-qualification@example.invalid", passwordHash="OTHER_SYNTHETIC_HASH", passwordSalt="OTHER_SYNTHETIC_SALT"))
            plain.useWriterConnection { c -> c.usePrepared("INSERT INTO security_settings(user_id,biometric_enabled,app_pin_enabled,inactivity_lock_enabled) VALUES(?1,0,0,0)") { it.bindLong(1, other); it.step() } }
            plain.useWriterConnection { c -> c.usePrepared("INSERT INTO security_settings(user_id,biometric_enabled,app_pin_enabled,inactivity_lock_enabled) VALUES(?1,0,0,0)") { it.bindLong(1, source); it.step() } }
            captured = assertIs<Result.Success<OwnedBackupSnapshot>>(BackupSnapshotRepositoryImpl(plain).capture(source, 100)).data
            assertEquals(26, captured.tables.size); assertTrue(captured.tables.all { it.rows.isNotEmpty() })
        } finally { plain.close() }
        val beforeBytes = files.read("room-plain.db")
        val before = dump(BundledSQLiteDriver(), "room-plain.db")
        assertTrue((BackupTablePolicy.tables.map { it.name } + listOf("user", "security_settings")).all { before.getValue(it).isNotEmpty() })
        driver().use { d ->
            assertEquals(SealiteError.NOT_ENCRYPTED, Sealite.errorOf(assertFails { d.open(files.path("room-plain.db")).close() }))
        }
        key().use { SealitePreservingConversionBackend().copyAndVerify(files.path("room-plain.db"), files.path("room-encrypted.db"), it) }
        assertContentEquals(beforeBytes, files.read("room-plain.db"))
        driver().use { d -> assertEquals(before, dump(d, "room-encrypted.db"), "All rows/schema/Room metadata/sequences must survive") }
        val protectedBefore = files.read("room-encrypted.db")
        key().use { k -> assertFails { Sealite.encryptPlaintext(files.path("room-plain.db"), files.path("room-encrypted.db"), k) } }
        assertContentEquals(protectedBefore, files.read("room-encrypted.db"))
        driver().use { d ->
            val encrypted = buildVineshieldDatabase(builder(files.path("room-encrypted.db")), d)
            try {
                assertEquals("SYNTHETIC_HASH", encrypted.userDao().getUserById(source)?.passwordHash)
                val recaptured = assertIs<Result.Success<OwnedBackupSnapshot>>(BackupSnapshotRepositoryImpl(encrypted).capture(source, 100)).data
                assertEquals(captured, recaptured); BackupImportValidation.validate(recaptured)
                encrypted.useReaderConnection { c ->
                    c.usePrepared("PRAGMA foreign_key_check") { assertFalse(it.step()) }
                    c.usePrepared("PRAGMA cipher_version") { assertTrue(it.step()); assertTrue(it.getText(0).isNotBlank()) }
                }
            } finally { encrypted.close() }
        }
        driver(93).use { d ->
            val wrong = buildVineshieldDatabase(builder(files.path("room-encrypted.db")), d)
            try { assertEquals(SealiteError.WRONG_KEY, Sealite.errorOf(assertFails { wrong.userDao().getUserById(source) })) }
            finally { wrong.close() }
        }
        // A successful correct-key Room reopen proves the wrong-key attempt did not recreate the store.
        driver().use { d ->
            val reopened = buildVineshieldDatabase(builder(files.path("room-encrypted.db")), d)
            try { assertEquals("SYNTHETIC_HASH", reopened.userDao().getUserById(source)?.passwordHash) }
            finally { reopened.close() }
        }
        assertContentEquals(beforeBytes, files.read("room-plain.db"))
        verifyHistoricalMigrationAndInterruptedActivation()
    }

    /** Real Room14→15 plus independent encrypted references, including already-migrated restart. */
    private suspend fun verifyHistoricalMigrationAndInterruptedActivation() {
        val sourceName = "migration-source.db"
        val candidateName = "migration-candidate.db"
        val source = buildVineshieldDatabase(builder(files.path(sourceName)))
        val owner: Long
        try {
            owner = source.userDao().insertUser(UserEntity(email="migration@example.invalid", passwordHash="MIGRATION_HASH", passwordSalt="MIGRATION_SALT"))
            fixture(source, owner)
        } finally { source.close() }
        // Construct a version14 fixture from the current schema by reversing ONLY14→15's key change.
        // This is a declared historical fixture, not evidence for every earlier application version.
        BundledSQLiteDriver().open(files.path(sourceName)).use { c ->
            c.execute("PRAGMA foreign_keys=OFF")
            c.execute("BEGIN")
            try {
                c.execute("CREATE TABLE occurrence_symptom_cross_ref_old(occurrence_id INTEGER NOT NULL,symptom_id INTEGER NOT NULL,observed_at TEXT NOT NULL,severity TEXT NOT NULL,notes TEXT NOT NULL,PRIMARY KEY(occurrence_id,symptom_id),FOREIGN KEY(occurrence_id) REFERENCES disease_occurrence(occurrence_id) ON DELETE CASCADE,FOREIGN KEY(symptom_id) REFERENCES symptom(symptom_id) ON DELETE RESTRICT)")
                c.execute("INSERT INTO occurrence_symptom_cross_ref_old SELECT * FROM occurrence_symptom_cross_ref")
                c.execute("DROP TABLE occurrence_symptom_cross_ref")
                c.execute("ALTER TABLE occurrence_symptom_cross_ref_old RENAME TO occurrence_symptom_cross_ref")
                c.execute("CREATE INDEX index_occurrence_symptom_cross_ref_symptom_id ON occurrence_symptom_cross_ref(symptom_id)")
                c.execute("CREATE INDEX index_occurrence_symptom_cross_ref_occurrence_id_observed_at ON occurrence_symptom_cross_ref(occurrence_id,observed_at)")
                c.execute("PRAGMA user_version=14")
                c.execute("COMMIT")
            } catch (e: Exception) { c.execute("ROLLBACK"); throw e }
        }
        val before = files.read(sourceName)
        key().use { SealitePreservingConversionBackend().copyAndVerify(files.path(sourceName),files.path(candidateName),it) }
        // Candidate migrates first; on restart it must be verified, never migrated14→15 a second time.
        suspend fun openAndValidate(name: String) {
            driver().use { d ->
                val db=buildVineshieldDatabase(builder(files.path(name)),d)
                try { assertEquals("MIGRATION_HASH",db.userDao().getUserById(owner)?.passwordHash) }
                finally { db.close() }
            }
        }
        openAndValidate(candidateName)
        for (reference in listOf("migration-reference.db","migration-restart-reference.db")) {
            key().use { SealitePreservingConversionBackend().copyAndVerify(files.path(sourceName),files.path(reference),it) }
            openAndValidate(reference)
            openAndValidate(candidateName)
            driver().use { d -> d.open(files.path(reference),1).use { expected -> d.open(files.path(candidateName),1).use { candidate ->
                assertEquals(ContentVerification.Equal,SQLiteMigrationVerifier().compare(expected,candidate,15))
            } } }
        }
        assertContentEquals(before,files.read(sourceName))
    }

    private suspend fun fixture(db: VineshieldDatabase, source: Long) {
        db.diseaseDao().insertPredefinedDiseases(listOf(PredefinedDiseaseCatalogue.diseases.first().copy(diseaseId=100)))
        val ref=ReferenceSymptom.POWDERY_LEAF_PATCH
        val model=DiseaseRiskStateCodec().encode(DiseaseRiskModelType.POWDERY_MILDEW_UC_DAVIS,PowderyMildewRiskState())
        val archived=WeatherHistoryEntity(weatherId=100L,vineyardId=100L,timestamp=1L,hourlyTemp2m=1.0,relativeHumidity2m=1.0,dewPoint2m=1.0,cloudCover=1.0,windSpeed10m=1.0,precipitation=1.0,rain=1.0,showers=1.0,snowfall=1.0,snowDepth=1.0,weatherCode=1,freezingLevelHeight=1.0,visibility=1.0,soilTemperature0cm=1.0,soilTemperature6cm=1.0,soilMoisture0to1cm=1.0,soilMoisture1to3cm=1.0,isDay=true)
        db.useWriterConnection { c ->
            val complete=mutableSetOf("workspace","disease")
            val remaining=BackupTablePolicy.tables.filter { it.name !in complete }.toMutableList()
            while(remaining.isNotEmpty()) {
                val spec=remaining.first { it.references.all { r -> r.table in complete } }
                val row=BackupImportFields.tables.getValue(spec.name).mapValues { (column,type) ->
                    if(type.endsWith('?')) BackupValue.Null else when(type) {
                        "Long","Int" -> BackupValue.Integer(if(column.endsWith("_id")) 100 else 1)
                        "Double" -> BackupValue.Real(1.0)
                        "Boolean" -> BackupValue.Integer(1)
                        "LocalDate" -> BackupValue.Text("2026-12-01")
                        "PhenologicalStage" -> BackupValue.Text("dormancy")
                        "ActivityPriority" -> BackupValue.Text("medium")
                        "ActivityStatus" -> BackupValue.Text("completed")
                        "DiseaseOccurrenceStatus" -> BackupValue.Text("active")
                        "AlertStatus" -> BackupValue.Text("active")
                        "AlertSeverity" -> BackupValue.Text("low")
                        else -> BackupValue.Text("fixture")
                    }
                }.toMutableMap()
                if(spec.name=="vineyard") row["user_id"]=BackupValue.Integer(source)
                if("time_zone" in row) row["time_zone"]=BackupValue.Text("Europe/Sofia")
                if("generation" in row) row["generation"]=BackupValue.Text("original-generation")
                if(spec.name=="block") {row["phenological_stage"]=BackupValue.Text("dormancy");row["stage_observed_on"]=BackupValue.Text("2026-12-01")}
                if(spec.name=="activity") row["completed_at"]=BackupValue.Text("2026-12-01")
                if("model_type" in row) row["model_type"]=BackupValue.Text("POWDERY_MILDEW_UC_DAVIS")
                if(spec.name=="disease_risk_evaluation") {
                    row["evaluation_status"]=BackupValue.Text("CALCULATED");row["risk_level"]=BackupValue.Text("LOW");row["confidence"]=BackupValue.Text("LOW")
                }
                if(spec.name=="disease_risk_model_state") { row["state_type"]=BackupValue.Text(model.stateType);row["state_payload"]=BackupValue.Text(model.statePayload) }
                if(spec.name=="disease_risk_monitoring_configuration") row["monitoring_start_date"]=BackupValue.Text("2026-12-01")
                if(spec.name=="weather_cache_status") {row["kind"]=BackupValue.Text("history");row["state"]=BackupValue.Text("succeeded")}
                if(spec.name=="weather_history_archive") row["row_json"]=BackupValue.Text(Json.encodeToString(archived))
                if(spec.name=="symptom") {
                    row["code"]=BackupValue.Text(ref.code);row["name"]=BackupValue.Text(ref.label);row["plant_part"]=BackupValue.Text(ref.plantPart)
                    row["phenological_stage"]=BackupValue.Text(ref.referenceStage.dbValue);row["notes"]=BackupValue.Text("")
                }
                if(spec.name=="weather_source") c.usePrepared("UPDATE weather_source SET generation='original-generation' WHERE vineyard_id=100") {it.step()}
                else if(spec.name!="block_stage_observation") c.usePrepared("INSERT INTO \"${spec.name}\" (${spec.columns.joinToString(",") { "\"$it\"" }}) VALUES (${spec.columns.indices.joinToString(",") { "?${it+1}" }})") { st ->
                    spec.columns.forEachIndexed { index,col -> when(val v=row.getValue(col)) {
                        BackupValue.Null -> st.bindNull(index+1)
                        is BackupValue.Integer -> st.bindLong(index+1,v.value)
                        is BackupValue.Real -> st.bindDouble(index+1,v.value)
                        is BackupValue.Text -> st.bindText(index+1,v.value)
                    } };st.step()
                }
                complete.add(spec.name);remaining.remove(spec)
            }
            c.usePrepared("INSERT INTO disease(disease_id,code,name,description,vectors,factors,treatment_suggestion,is_predefined,workspace_id) SELECT 101,'private-code','Custom','','','','',0,workspace_id FROM workspace WHERE owner_user_id=?1") {it.bindLong(1,source);it.step()}
        }
    }
}

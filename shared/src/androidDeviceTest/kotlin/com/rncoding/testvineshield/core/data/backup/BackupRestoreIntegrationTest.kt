package com.rncoding.testvineshield.core.data.backup

import androidx.room.immediateTransaction
import com.rncoding.testvineshield.core.data.disease_risk.alerts.*
import com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertConsentScope
import androidx.room.Room
import androidx.room.useWriterConnection
import androidx.room.useReaderConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rncoding.testvineshield.core.data.local.database.*
import com.rncoding.testvineshield.core.data.local.database.entities.*
import com.rncoding.testvineshield.core.data.local.database.seed.PredefinedDiseaseCatalogue
import com.rncoding.testvineshield.core.data.disease_risk.DiseaseRiskStateCodec
import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskModelType
import com.rncoding.testvineshield.core.domain.disease_risk.powdery.PowderyMildewRiskState
import com.rncoding.testvineshield.core.domain.datamodels.*
import com.rncoding.testvineshield.core.domain.auth.*
import com.rncoding.testvineshield.core.domain.backup.*
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.time.AppClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.channels.Channel
import kotlinx.datetime.LocalDate
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Test
import org.junit.Before
import org.junit.After
import org.junit.runner.RunWith
import kotlin.test.*

@RunWith(AndroidJUnit4::class)
class BackupRestoreIntegrationTest {
    private lateinit var db: VineshieldDatabase
    private lateinit var snapshot: OwnedBackupSnapshot
    private lateinit var state: MutableStateFlow<AuthState>
    private lateinit var engine: BackupRestoreEngineImpl
    private var now=1000L
    private var onTick: () -> Unit = {}
    private val clock=object: AppClock {
        override fun nowMillis(): Long { onTick(); return now }
        override fun today(timeZoneId: String)=LocalDate(2026,12,3)
    }
    private var owner=0L
    // Transaction tests isolate the engine. A separate test below uses actual authenticated encryption.
    private val codec=object: BackupArchiveCodec {
        override suspend fun seal(snapshot: OwnedBackupSnapshot, passphrase: CharArray)=error("unused")
        override suspend fun open(envelope: ByteArray, passphrase: CharArray)=snapshot
    }
    @Before fun setup(): Unit = runBlocking {
        db=buildVineshieldDatabase(Room.inMemoryDatabaseBuilder<VineshieldDatabase>(InstrumentationRegistry.getInstrumentation().targetContext))
        val source=db.userDao().insertUser(UserEntity(email="source@example.invalid", passwordHash="SOURCE_SECRET",passwordSalt="SOURCE_SALT"))
        fixture(source)
        snapshot=assertIs<Result.Success<OwnedBackupSnapshot>>(BackupSnapshotRepositoryImpl(db).capture(source,100)).data
        assertTrue(snapshot.tables.all { it.rows.isNotEmpty() }, "Every portable table must be exercised")
        owner=db.userDao().insertUser(UserEntity(email="destination@example.invalid",passwordHash="DEST_SECRET",passwordSalt="DEST_SALT"))
        state=MutableStateFlow(AuthState.Authenticated(UserDomainModel(owner,"destination@example.invalid")))
        engine=BackupRestoreEngineImpl(db,state,codec,clock)
    }
    @After fun close() { db.close() }
    private suspend fun stage()=assertIs<Result.Success<StagedBackupImport>>(engine.stage(byteArrayOf(1),"backup passphrase".toCharArray())).data
    private suspend fun scalar(sql: String): Long = db.useReaderConnection { c -> c.usePrepared(sql) { check(it.step());it.getLong(0) } }
    private suspend fun execute(sql: String) { db.useWriterConnection { c -> c.usePrepared(sql) {it.step()} } }
    private suspend fun counts()=BackupTablePolicy.tables.associate { it.name to scalar("SELECT count(*) FROM \"${it.name}\"") }

    @Test fun attemptHistoryRestoresWithoutLiveAttemptOrConsent(): Unit=runBlocking {
        val source=snapshot.sourceOwnerId
        val ids=db.useReaderConnection {c ->c.usePrepared("SELECT vineyard_id,block_id,disease_id,model_type FROM disease_risk_monitoring_configuration LIMIT 1") {check(it.step());listOf(it.getLong(0).toString(),it.getLong(1).toString(),it.getLong(2).toString(),it.getText(3))}}
        val input=com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskInput(ids[2].toLong(),ids[0].toLong(),ids[1].toLong(),"UTC",listOf(com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskWeatherPoint(0,20.0,null,null,null,null,null,null,null)),emptyList(),com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskHostContext(null,null,emptyList()),LocalDate(1970,1,1))
        val row=listOf("00000000-0000-0000-0000-000000000001",source.toString(),ids[0],ids[1],ids[2],ids[3],"fixture-model","risk-alert-consent-v1","1","3600002","3600001","0","3600000",RiskCapturedInputCodec.encode(input),"risk-input-source-v2;historical-fixture",null,null,"1","CAPTURED",null,null)
        val body=RiskAttemptHistoryCodec.encode(row)
        db.useWriterConnection {c ->c.usePrepared("INSERT INTO risk_alert_attempt(${RiskAlertAttemptSchema.columns.joinToString(",")}) VALUES(${row.indices.joinToString(","){"?${it+1}"}})") {s ->
            val values:List<Any?> =row.mapIndexed {i,v ->if(v==null)null else if(i in RiskAttemptHistoryCodec.numeric)v.toLong() else v};s.bindJournal(values.toTypedArray());check(!s.step())
        }}
        snapshot=assertIs<Result.Success<OwnedBackupSnapshot>>(BackupSnapshotRepositoryImpl(db).capture(source,100)).data
        assertEquals(7,snapshot.payloadVersion);assertEquals(19,snapshot.sourceRoomVersion)
        assertIs<Result.Success<BackupImportOutcome>>(engine.commit(stage()))
        assertEquals(0L,scalar("SELECT count(*) FROM risk_alert_attempt WHERE owner_id=$owner"))
        assertEquals(0L,scalar("SELECT count(*) FROM risk_alert_consent WHERE owner_id=$owner"))
        val destination=assertIs<Result.Success<OwnedBackupSnapshot>>(BackupSnapshotRepositoryImpl(db).capture(owner,101)).data
        assertTrue(destination.tables.single {it.name=="risk_alert_archive"}.rows.any {(it[7] as BackupValue.Text).value==body})
    }
    @Test fun consentHistoryRestoresAsArchiveWithoutDestinationGrant(): Unit = runBlocking {
        val source=snapshot.sourceOwnerId
        db.useWriterConnection { connection -> connection.immediateTransaction {
            val sql=object:RiskAlertJournalSql {
                override suspend fun <T> statement(sql:String,block:(androidx.sqlite.SQLiteStatement)->T):T = usePrepared(sql,block)
            }
            val scope=usePrepared("SELECT vineyard_id,block_id,disease_id,model_type,monitoring_start_date FROM disease_risk_monitoring_configuration LIMIT 1") {
                check(it.step());RiskAlertConsentScope(source,it.getLong(0),it.getLong(1),it.getLong(2),DiseaseRiskModelType.valueOf(it.getText(3)),"consent-test-model",LocalDate.parse(it.getText(4)))
            }
            // Low-level transaction fixture only; production UI must use the session permit guard.
            assertEquals(ConsentWriteOutcome.APPLIED,RiskAlertConsentStore().decide(sql,scope,source,0,true,99).outcome)
        } }
        snapshot=assertIs<Result.Success<OwnedBackupSnapshot>>(BackupSnapshotRepositoryImpl(db).capture(source,100)).data
        assertEquals(7,snapshot.payloadVersion);assertEquals(19,snapshot.sourceRoomVersion)
        val archive=snapshot.tables.single {it.name=="risk_alert_archive"}
        val body=(archive.rows.single { (it[7] as BackupValue.Text).value.contains("CONSENT_HISTORY") }[7] as BackupValue.Text).value
        assertIs<Result.Success<BackupImportOutcome>>(engine.commit(stage()))
        assertEquals(0L,scalar("SELECT count(*) FROM risk_alert_consent WHERE owner_id=$owner"))
        assertEquals(0L,scalar("SELECT count(*) FROM risk_alert_consent_audit WHERE owner_id=$owner"))
        assertEquals(1L,scalar("SELECT count(*) FROM risk_alert_consent WHERE owner_id=$source AND enabled=1"))
        val destination=assertIs<Result.Success<OwnedBackupSnapshot>>(BackupSnapshotRepositoryImpl(db).capture(owner,101)).data
        val restored=destination.tables.single {it.name=="risk_alert_archive"}.rows.map {(it[7] as BackupValue.Text).value}
        assertTrue(body in restored)
        assertEquals(source,RiskConsentHistoryCodec.validate(body).ownerId)
    }
    @Test fun allTablesImportWithRemappedIdsAndDestinationOwnership(): Unit = runBlocking {
        val before=counts(); val staged=stage()
        assertEquals(before,counts(),"Preview must not write")
        assertIs<Result.Success<BackupImportOutcome>>(engine.commit(staged))
        assertEquals(1L,scalar("SELECT count(*) FROM vineyard WHERE user_id=$owner AND vineyard_id<>100"))
        assertEquals(1L,scalar("SELECT count(*) FROM vineyard WHERE user_id<>$owner AND vineyard_id=100"))
        assertEquals(1L,scalar("SELECT count(*) FROM disease WHERE is_predefined=1"))
        assertEquals(1L,scalar("SELECT count(*) FROM disease d JOIN workspace w ON w.workspace_id=d.workspace_id WHERE w.owner_user_id=$owner"))
        for (spec in BackupTablePolicy.tables.filter { it.name !in setOf("workspace","disease_symptom_cross_ref","symptom") })
            assertTrue(counts().getValue(spec.name)>before.getValue(spec.name) || spec.name=="disease",spec.name)
        assertEquals("DEST_SECRET",db.userDao().getUserById(owner)?.passwordHash)
        val recaptured=assertIs<Result.Success<OwnedBackupSnapshot>>(BackupSnapshotRepositoryImpl(db).capture(owner,200)).data
        // This also checks remapped embedded archive vineyard IDs and retained source weather identities.
        BackupImportValidation.validate(recaptured)
    }
    @Test fun failureAfterEarlierInsertsRollsBackEveryTable(): Unit = runBlocking {
        val staged=stage();val before=counts()
        execute("CREATE TRIGGER fail_restore BEFORE INSERT ON weather_calculation BEGIN SELECT RAISE(ABORT,'injected late failure'); END")
        assertIs<Result.Error<*>>(engine.commit(staged));assertEquals(before,counts())
    }
    @Test fun codeConflictAddedAfterPreviewRejectsWholeImport(): Unit = runBlocking {
        val staged=stage()
        execute("INSERT INTO disease(code,name,description,vectors,factors,treatment_suggestion,is_predefined,workspace_id) SELECT 'private-code','Existing','','','','',0,workspace_id FROM workspace WHERE owner_user_id=$owner")
        val before=counts()
        assertEquals(Result.Error(BackupImportError(BackupImportFailure.Conflict)),engine.commit(staged));assertEquals(before,counts())
    }
    @Test fun doubleCommitAndConcurrentCommitProduceOneCopy(): Unit = runBlocking {
        val staged=stage()
        val results=coroutineScope { listOf(async { engine.commit(staged) },async { engine.commit(staged) }).awaitAll() }
        assertEquals(1,results.count { it is Result.Success });assertEquals(1L,scalar("SELECT count(*) FROM vineyard WHERE user_id=$owner"))
        assertEquals(Result.Error(BackupImportError(BackupImportFailure.Expired)),engine.commit(staged))
    }
    @Test fun lockAndSameAccountNewSessionInvalidateTicket(): Unit = runBlocking {
        val staged=stage();val before=counts()
        state.value=AuthState.Locked(AuthState.Locked.LockReason.InactivityTimeout)
        assertEquals(Result.Error(AuthError.NoActiveSession),engine.commit(staged));assertEquals(before,counts())
        state.value=AuthState.Authenticated(UserDomainModel(owner,"destination@example.invalid"));val next=stage()
        state.value=AuthState.Unauthenticated(AuthState.Unauthenticated.Reason.LoggedOut)
        state.value=AuthState.Authenticated(UserDomainModel(owner,"destination@example.invalid"))
        assertEquals(Result.Error(AuthError.NoActiveSession),engine.commit(next));assertEquals(before,counts())
    }
    @Test fun expirationAndClockRollbackPreventWrites(): Unit = runBlocking {
        val staged=stage();now+=BackupRestoreEngineImpl.PREVIEW_TTL_MILLIS+1
        assertEquals(Result.Error(BackupImportError(BackupImportFailure.Expired)),engine.commit(staged))
        val second=stage();now--
        assertEquals(Result.Error(BackupImportError(BackupImportFailure.Expired)),engine.commit(second))
        assertEquals(0L,scalar("SELECT count(*) FROM vineyard WHERE user_id=$owner"))
    }
    @Test fun legacySharedCatalogueRequiresAcknowledgement(): Unit = runBlocking {
        snapshot=snapshot.copy(payloadVersion=1,sourceRoomVersion=12,tables=LegacyBackupTablePolicyV1.tables.map { spec ->
            val source=snapshot.tables.single { it.name==spec.name }
            BackupTable(spec.name,spec.columns,source.rows.map { row -> spec.columns.map { row[source.columns.indexOf(it)] } })
        })
        val staged=stage();assertTrue(staged.preview.requiresLegacyCatalogueAcknowledgement)
        assertEquals(Result.Error(BackupImportError(BackupImportFailure.LegacyAcknowledgement)),engine.commit(staged))
        assertIs<Result.Success<BackupImportOutcome>>(engine.commit(stage(),true))
    }
    @Test fun cancellationAndSessionChangeDuringImportRollBack(): Unit = runBlocking {
        var ticks=0;val staged=stage();val before=counts()
        // Identity allocation checks run first; this threshold reaches the insertion phase for this fixture.
        onTick={ if(++ticks==28) throw CancellationException("injected") }
        assertFailsWith<CancellationException> { engine.commit(staged) };onTick={};assertEquals(before,counts())
        val next=stage();ticks=0
        onTick={ if(++ticks==28) state.value=AuthState.Locked(AuthState.Locked.LockReason.InactivityTimeout) }
        assertEquals(Result.Error(AuthError.NoActiveSession),engine.commit(next));onTick={};assertEquals(before,counts())
    }
    @Test fun badPassphraseAndTamperingDoNotWrite(): Unit = runBlocking {
        val real=BackupArchiveCodecImpl(com.rncoding.testvineshield.core.data.backup.crypto.AndroidBackupCipher())
        val realEngine=BackupRestoreEngineImpl(db,state,real,clock)
        val password="independent backup passphrase".toCharArray()
        val bytes=real.seal(snapshot,password);val before=counts()
        assertEquals(Result.Error(BackupError(BackupFailure.CannotOpen)),realEngine.stage(bytes,"wrong passphrase".toCharArray()))
        bytes[bytes.lastIndex]=(bytes.last().toInt() xor 1).toByte()
        assertEquals(Result.Error(BackupError(BackupFailure.CannotOpen)),realEngine.stage(bytes,password));assertEquals(before,counts());password.fill('\u0000')
    }
    @Test fun realEncryptedRoundTripAndForeignIssuerGuard(): Unit = runBlocking {
        val real=BackupArchiveCodecImpl(com.rncoding.testvineshield.core.data.backup.crypto.AndroidBackupCipher())
        val realEngine=BackupRestoreEngineImpl(db,state,real,clock)
        val password="independent backup passphrase".toCharArray()
        val bytes=real.seal(snapshot,password)
        val staged=assertIs<Result.Success<StagedBackupImport>>(realEngine.stage(bytes,password)).data
        assertEquals(Result.Error(BackupImportError(BackupImportFailure.Expired)),engine.commit(staged))
        assertIs<Result.Success<BackupImportOutcome>>(realEngine.commit(staged));password.fill('\u0000')
    }

    @Test fun everyPortableFieldRejectsWrongTypeAndRequiredNull(): Unit = runBlocking {
        val original=snapshot;val before=counts()
        for (table in original.tables) for ((index,column) in table.columns.withIndex()) {
            val type=BackupImportFields.tables.getValue(table.name).getValue(column)
            val bad=if(type.removeSuffix("?") in setOf("Long","Int","Boolean","Double")) BackupValue.Text("wrong type") else BackupValue.Integer(123)
            val values=if(type.endsWith('?')) listOf(bad) else listOf(bad,BackupValue.Null)
            for(value in values) {
                snapshot=original.copy(tables=original.tables.map { t -> if(t.name!=table.name) t else t.copy(rows=t.rows.map { row -> row.toMutableList().also { it[index]=value } }) })
                assertIs<Result.Error<*>>(engine.stage(byteArrayOf(1),"backup passphrase".toCharArray()),"${table.name}.$column")
            }
        }
        snapshot=original;assertEquals(before,counts())
    }
    @Test fun repeatedSightingsSurviveAndDuplicateDestinationDateIsRejected(): Unit = runBlocking {
        snapshot=snapshot.copy(tables=snapshot.tables.map { table ->
            if(table.name!="occurrence_symptom_cross_ref") table else {
                val secondSighting: List<BackupValue> = table.rows.single().toMutableList().also {
                    it[table.columns.indexOf("observed_at")]=BackupValue.Text("2026-12-02")
                }
                table.copy(rows=table.rows + listOf(secondSighting))
            }
        })
        assertIs<Result.Success<BackupImportOutcome>>(engine.commit(stage()))
        assertEquals(2L,scalar("SELECT count(*) FROM occurrence_symptom_cross_ref s JOIN disease_occurrence o ON o.occurrence_id=s.occurrence_id JOIN vineyard v ON v.vineyard_id=o.vineyard_id WHERE v.user_id=$owner"))
        val table=snapshot.tables.single { it.name=="occurrence_symptom_cross_ref" }
        snapshot=snapshot.copy(tables=snapshot.tables.map {
            if(it.name==table.name) it.copy(rows=it.rows + listOf(it.rows.first())) else it
        })
        assertIs<Result.Error<*>>(engine.stage(byteArrayOf(1),"backup passphrase".toCharArray()))
    }

    @Test fun existingRoomFlowSeesCommittedVineyards(): Unit = runBlocking {
        val events=Channel<Unit>(Channel.UNLIMITED)
        val observer=launch { db.invalidationTracker.createFlow("vineyard").collect { events.send(Unit) } }
        try {
            withTimeout(5000) { events.receive() }
            assertIs<Result.Success<BackupImportOutcome>>(engine.commit(stage()))
            withTimeout(5000) { events.receive() }
            assertEquals(1L,scalar("SELECT count(*) FROM vineyard WHERE user_id=$owner"))
        } finally { observer.cancelAndJoin();events.close() }
    }

    @Test fun exhaustedIdentitySpaceFailsWithoutOverwritingRows(): Unit = runBlocking {
        val staged=stage();val before=counts()
        execute("UPDATE sqlite_sequence SET seq=9223372036854775807 WHERE name='disease'")
        assertEquals(Result.Error(BackupImportError(BackupImportFailure.Unavailable)),engine.commit(staged))
        assertEquals(before,counts())
    }

    private suspend fun fixture(source: Long) = seedProtectedRestoreGraph(db,source)
    @Test fun failedInputHistoryRestoresAsArchiveWithoutLiveReceipt():Unit=runBlocking {
        val source=snapshot.sourceOwnerId
        val ids=db.useReaderConnection {c ->c.usePrepared("SELECT vineyard_id,block_id,disease_id,model_type FROM disease_risk_monitoring_configuration LIMIT 1") {check(it.step());listOf(it.getLong(0).toString(),it.getLong(1).toString(),it.getLong(2).toString(),it.getText(3))}}
        val row=listOf("00000000-0000-0000-0000-000000000001",source.toString(),ids[0],ids[1],ids[2],ids[3],"fixture-model","risk-alert-consent-v1","98","99","STAGE_UNAVAILABLE",null,null,"risk-input-source-v2;historical-fixture",null,null,source.toString(),"PROTECTED")
        val body=RiskInputFailureHistoryCodec.encode(row)
        RoomRiskSnapshotTransactions(db).write {RiskInputFailureStore.insert(it,row)}
        snapshot=assertIs<Result.Success<OwnedBackupSnapshot>>(BackupSnapshotRepositoryImpl(db).capture(source,100)).data
        assertEquals(7,snapshot.payloadVersion);assertEquals(19,snapshot.sourceRoomVersion)
        assertIs<Result.Success<BackupImportOutcome>>(engine.commit(stage()))
        assertEquals(1L,scalar("SELECT count(*) FROM risk_input_failure WHERE owner_id=$source"))
        assertEquals(0L,scalar("SELECT count(*) FROM risk_input_failure WHERE owner_id=$owner"))
        assertEquals(0L,scalar("SELECT count(*) FROM risk_alert_attempt WHERE owner_id=$owner"))
        assertEquals(0L,scalar("SELECT count(*) FROM risk_alert_consent WHERE owner_id=$owner"))
        val destination=assertIs<Result.Success<OwnedBackupSnapshot>>(BackupSnapshotRepositoryImpl(db).capture(owner,101)).data
        assertTrue(destination.tables.single {it.name=="risk_alert_archive"}.rows.any {(it[7] as BackupValue.Text).value==body})
        assertEquals(source,RiskInputFailureHistoryCodec.validate(body).ownerId)
    }

}

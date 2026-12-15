package com.rncoding.testvineshield.core.data.disease_risk.alerts

import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL
import com.rncoding.testvineshield.core.domain.disease_risk.*
import com.rncoding.testvineshield.core.domain.disease_risk.alerts.*
import kotlinx.coroutines.*
import kotlin.test.*

/** No @Test / native driver initialization in common host tests. Platform wrappers own disposable files. */
internal class RiskAlertJournalChecks(private val driver: SQLiteDriver, private val path: String) {
    private var allowed = true
    private var busyTimeout = 10000
    private val db = object : RiskAlertJournalDatabase {
        override suspend fun <T> transaction(block: suspend RiskAlertJournalSql.() -> T): T {
            return driver.open(path).use { connection ->
                connection.execSQL("PRAGMA foreign_keys=ON");connection.execSQL("PRAGMA busy_timeout=$busyTimeout")
                connection.execSQL("BEGIN IMMEDIATE")
                val sql=object : RiskAlertJournalSql {
                    override suspend fun <R> statement(sql: String, block: (SQLiteStatement)->R): R = connection.prepare(sql).use(block)
                }
                try { val value=block(sql);currentCoroutineContext().ensureActive();connection.execSQL("COMMIT");value }
                catch(failure:Throwable) { try { connection.execSQL("ROLLBACK") } catch(rollback:Throwable) { failure.addSuppressed(rollback) };throw failure }
            }
        }
    }
    private fun store()=RiskAlertJournalStore(db) { owner,actor -> allowed && owner==actor }
    suspend fun initialize() {
        driver.open(path).use { it.execSQL("PRAGMA journal_mode=WAL") }
        db.transaction {
            listOf(
                "CREATE TABLE vineyard(vineyard_id INTEGER PRIMARY KEY,user_id INTEGER NOT NULL)",
                "CREATE TABLE block(block_id INTEGER PRIMARY KEY,vineyard_id INTEGER NOT NULL)",
                "CREATE TABLE workspace(workspace_id INTEGER PRIMARY KEY,owner_user_id INTEGER)",
                "CREATE TABLE disease(disease_id INTEGER PRIMARY KEY,is_predefined INTEGER NOT NULL,workspace_id INTEGER)",
                "CREATE TABLE disease_risk_evaluation(evaluation_id INTEGER PRIMARY KEY AUTOINCREMENT,vineyard_id INTEGER NOT NULL,block_id INTEGER NOT NULL,disease_id INTEGER NOT NULL,calculated_at INTEGER NOT NULL,model_type TEXT NOT NULL,model_version TEXT NOT NULL,evaluation_status TEXT NOT NULL,risk_level TEXT NOT NULL,confidence TEXT NOT NULL,event TEXT,native_risk_value REAL)",
                "CREATE TABLE journal_test_state(id INTEGER PRIMARY KEY,payload TEXT NOT NULL)",
                "CREATE TABLE journal_test_source(id INTEGER PRIMARY KEY,value TEXT NOT NULL)",
                "INSERT INTO vineyard VALUES(2,1)","INSERT INTO block VALUES(3,2)","INSERT INTO disease VALUES(4,1,NULL)",
                "INSERT INTO journal_test_source VALUES(1,'snapshot-v1')"
            ).forEach { execute(it) }
            RiskAlertJournalSchema.statements.forEach { execute(it) }
        }
    }
    private suspend fun write(sql: RiskAlertJournalSql, item: RiskAlertEvidence): Long {
        val r=item.result
        sql.statement("""INSERT INTO disease_risk_evaluation(vineyard_id,block_id,disease_id,calculated_at,model_type,
            model_version,evaluation_status,risk_level,confidence,event,native_risk_value) VALUES(?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11)""") {
            it.bindJournal(arrayOf<Any?>(r.vineyardId,r.blockId,r.diseaseId,r.calculatedAt,r.modelType.name,r.modelVersion,
                r.evaluationStatus.name,r.riskLevel.name,r.confidence.name,r.event?.name))
            if(r.nativeRiskValue==null) it.bindNull(11) else it.bindDouble(11,r.nativeRiskValue)
            check(!it.step())
        }
        val id=sql.statement("SELECT last_insert_rowid()") { check(it.step());it.getLong(0) }
        sql.execute("INSERT INTO journal_test_state(id,payload) VALUES(1,?1) ON CONFLICT(id) DO UPDATE SET payload=excluded.payload",item.canonicalKey)
        return id
    }
    private suspend fun commit(item: RiskAlertEvidence=evidence(), old: StoredRiskAlertSeries?=null,
        snapshot:String="snapshot-v1", afterWrite:suspend (RiskAlertJournalSql)->Unit = {}): JournalResult = store().commit(
        assess(item),old?.revision,old?.value?.latest?.canonicalKey,1,123,snapshot,
        { sql -> sql.statement("SELECT value FROM journal_test_source WHERE id=1") { check(it.step());it.getText(0)==snapshot } },
        { sql -> val id=write(sql,item);afterWrite(sql);id })
    private suspend fun count(table:String):Long {
        require(table in setOf("disease_risk_evaluation","risk_alert_stream","risk_alert_receipt","risk_alert_episode","risk_alert_audit","journal_test_state"))
        return db.transaction { statement("SELECT count(*) FROM $table") { check(it.step());it.getLong(0) } }
    }
    suspend fun portableHistoryPreservesOriginAndRemainsInert() {
        commit()
        val first=db.transaction {
            val sql=this
            val pooled=object : androidx.room.PooledConnection {
                override suspend fun <R> usePrepared(query:String, block:(SQLiteStatement)->R):R = sql.statement(query,block)
            }
            com.rncoding.testvineshield.core.data.backup.captureAlertHistory(pooled,1,123,
                com.rncoding.testvineshield.core.domain.backup.BackupTable("risk_alert_archive",emptyList(),emptyList()),100,32L*1024*1024)
        }
        val row=first.rows.single();val body=(row.last() as com.rncoding.testvineshield.core.domain.backup.BackupValue.Text).value
        val origin=RiskAlertHistoryCodec.validate(body)
        assertEquals(1L,origin.ownerId);assertEquals(alertScope().canonicalKey,origin.streamKey)
        // Destination aliases live OUTSIDE this body. Re-exporting the stored capsule preserves it exactly.
        val remapped=row.toMutableList().also {
            it[0]=com.rncoding.testvineshield.core.domain.backup.BackupValue.Integer(777)
            it[1]=com.rncoding.testvineshield.core.domain.backup.BackupValue.Integer(888)
        }
        assertEquals(body,(remapped.last() as com.rncoding.testvineshield.core.domain.backup.BackupValue.Text).value)
        assertFails { RiskAlertHistoryCodec.validate(body.replace("\"audit\":", "\"unexpected\":")) }
        assertFails { RiskAlertHistoryCodec.validate(body+" ") }
        assertEquals(1L,count("risk_alert_receipt"))
    }

    suspend fun commitAndReopen() {
        val saved=checkNotNull(commit().stored)
        val reopened=checkNotNull(store().load(alertScope(),1))
        assertEquals(saved.revision,reopened.revision)
        assertEquals(saved.value.latest.canonicalKey,reopened.value.latest.canonicalKey)
        for(table in listOf("disease_risk_evaluation","risk_alert_stream","risk_alert_receipt","risk_alert_episode","risk_alert_audit","journal_test_state"))
            assertEquals(1L,count(table),table)
    }
    suspend fun duplicateDoesNotWriteAgain() {
        val first=commit()
        val again=commit(evidence(calculatedAt=999_999_999))
        assertEquals(JournalOutcome.DUPLICATE,again.outcome)
        assertEquals(first.stored?.revision,again.stored?.revision)
        assertEquals(1L,count("disease_risk_evaluation"));assertEquals(1L,count("risk_alert_audit"))
    }
    suspend fun newerCursorRejectsDelayedResult() {
        val first=commit(evidence(26,level=DiseaseRiskLevel.NONE,event=null)).stored
        assertNull(first?.value?.episode)
        val stale=commit(evidence(25))
        assertEquals(JournalOutcome.STALE_SNAPSHOT,stale.outcome)
        val ignored=commit(evidence(25),first)
        assertEquals(JournalOutcome.NO_CHANGE,ignored.outcome)
        assertEquals(1L,count("disease_risk_evaluation"));assertEquals(0L,count("risk_alert_episode"))
    }
    suspend fun sameWindowCorrectionAndOldRetryPreserveLatest() {
        val first=checkNotNull(commit().stored)
        val revised=commit(evidence(digest="c".repeat(64)),first)
        assertEquals(2L,revised.stored?.value?.episodeCount)
        assertEquals(2L,count("risk_alert_episode"))
        val retry=commit()
        assertEquals(JournalOutcome.DUPLICATE,retry.outcome)
        assertEquals(revised.stored?.revision,retry.stored?.revision)
        assertEquals(2L,retry.stored?.value?.episodeCount)
    }
    suspend fun lateReceiptFailureRollsBackWholeUnit() {
        db.transaction { execute("CREATE TRIGGER fail_receipt BEFORE INSERT ON risk_alert_receipt BEGIN SELECT RAISE(ABORT,'controlled'); END") }
        assertFails { commit() }
        for(table in listOf("disease_risk_evaluation","risk_alert_stream","risk_alert_receipt","risk_alert_episode","risk_alert_audit","journal_test_state"))
            assertEquals(0L,count(table),table)
        db.transaction { execute("DROP TRIGGER fail_receipt") };assertEquals(JournalOutcome.APPLIED,commit().outcome)
    }
    suspend fun auditFailureRollsBackEpisodeAndEvaluation() {
        db.transaction { execute("CREATE TRIGGER fail_audit BEFORE INSERT ON risk_alert_audit BEGIN SELECT RAISE(ABORT,'controlled'); END") }
        assertFails { commit() }
        assertEquals(0L,count("disease_risk_evaluation"));assertEquals(0L,count("risk_alert_episode"));assertEquals(0L,count("risk_alert_stream"))
    }
    suspend fun cancellationAfterEvaluationRollsBack() {
        assertFailsWith<CancellationException> { commit(afterWrite={ throw CancellationException("controlled") }) }
        assertEquals(0L,count("disease_risk_evaluation"));assertEquals(0L,count("journal_test_state"));assertEquals(0L,count("risk_alert_stream"))
        assertEquals(JournalOutcome.APPLIED,commit().outcome)
    }
    suspend fun authorizationLossAfterWritesRollsBack() {
        assertFails { commit(afterWrite={ allowed=false }) }
        allowed=true
        assertEquals(0L,count("disease_risk_evaluation"));assertEquals(0L,count("risk_alert_audit"));assertNull(store().load(alertScope(),1))
    }
    suspend fun wrongOwnerAndBlockAreRejected() {
        val other=evidence(scope=alertScope(owner=2))
        assertFails { store().commit(assess(other),null,null,2,123,"snapshot-v1",{true},{write(it,other)}) }
        assertEquals(0L,count("disease_risk_evaluation"))
        db.transaction { execute("UPDATE block SET vineyard_id=8 WHERE block_id=3") }
        assertFails { commit() };assertEquals(0L,count("risk_alert_stream"))
    }
    suspend fun changedInputSnapshotDoesNotWrite() {
        db.transaction { execute("UPDATE journal_test_source SET value='changed' WHERE id=1") }
        assertEquals(JournalOutcome.STALE_SNAPSHOT,commit().outcome)
        assertEquals(0L,count("disease_risk_evaluation"))
    }
    suspend fun concurrentWorkersProduceOneReceipt() = coroutineScope {
        busyTimeout=1000
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val first=async(Dispatchers.IO) { commit(afterWrite={ entered.complete(Unit);release.await() }) }
        entered.await()
        try {
            // A second real connection contends while the first writer is deliberately held open.
            val blocked=withContext(Dispatchers.IO) { runCatching { commit() } }
            assertTrue(blocked.isFailure)
            val message=blocked.exceptionOrNull()?.message.orEmpty()
            assertTrue(message.contains("locked",ignoreCase=true) || message.contains("busy",ignoreCase=true))
        } finally { release.complete(Unit) }
        assertEquals(JournalOutcome.APPLIED,first.await().outcome)
        assertEquals(JournalOutcome.DUPLICATE,withContext(Dispatchers.IO) { commit() }.outcome)
        assertEquals(1L,count("disease_risk_evaluation"));assertEquals(1L,count("risk_alert_receipt"));assertEquals(1L,count("risk_alert_episode"))
    }
    suspend fun reviewAndEscalationPersistSeparatelyFromConditions() {
        val first=checkNotNull(commit(evidence(level=DiseaseRiskLevel.MODERATE)).stored);val e=checkNotNull(first.value.episode)
        val reviewed=store().review(alertScope(),first.revision,first.value.latest.canonicalKey,e.key,e.revision,1,150)
        assertEquals(GeneratedRiskAlertStatus.ACTIVE,reviewed.stored?.value?.episode?.status)
        assertEquals(150L,reviewed.stored?.value?.episode?.reviewedAt)
        assertEquals(JournalOutcome.STALE_SNAPSHOT,store().review(alertScope(),first.revision,first.value.latest.canonicalKey,e.key,e.revision,1,160).outcome)
        val escalated=commit(evidence(25),reviewed.stored)
        assertNull(escalated.stored?.value?.episode?.reviewedAt)
        assertEquals(2L,count("disease_risk_evaluation"));assertEquals(3L,count("risk_alert_audit"))
    }
    suspend fun invalidationAndSourceMutationAreAtomic() {
        val first=checkNotNull(commit().stored)
        db.transaction { execute("CREATE TRIGGER fail_audit BEFORE INSERT ON risk_alert_audit BEGIN SELECT RAISE(ABORT,'controlled'); END") }
        assertFails { store().invalidate(alertScope(),first.revision,RiskAlertInvalidationReason.WEATHER_REPLACED,1,160) {
            it.execute("UPDATE journal_test_source SET value='changed' WHERE id=1") } }
        db.transaction { assertEquals("snapshot-v1",statement("SELECT value FROM journal_test_source") {check(it.step());it.getText(0)});execute("DROP TRIGGER fail_audit") }
        val changed=store().invalidate(alertScope(),first.revision,RiskAlertInvalidationReason.WEATHER_REPLACED,1,170) {
            it.execute("UPDATE journal_test_source SET value='changed' WHERE id=1") }
        assertEquals(GeneratedRiskAlertStatus.INVALIDATED,changed.stored?.value?.episode?.status)
        assertEquals(GeneratedRiskAlertStatus.INVALIDATED,commit().stored?.value?.episode?.status)
    }
    suspend fun fingerprintBodyConflictIsRejected() {
        commit()
        assertFails { commit(snapshot="different-body") }
        assertEquals(1L,count("risk_alert_audit"))
    }
    suspend fun missingEpisodeCannotBeSilentlyOverwritten() {
        val first=checkNotNull(commit().stored)
        db.transaction { execute("DELETE FROM risk_alert_episode") }
        assertFails { commit(evidence(25),first) }
        assertEquals(1L,count("disease_risk_evaluation"));assertFails { store().load(alertScope(),1) }
        db.transaction { assertEquals(first.revision,statement("SELECT revision FROM risk_alert_stream") { check(it.step());it.getLong(0) }) }
    }
    suspend fun malformedStoredPayloadBlocksFurtherWrites() {
        commit();db.transaction { execute("UPDATE risk_alert_stream SET payload='{}'") }
        assertFails { store().load(alertScope(),1) };assertFails { commit(evidence(25)) }
        assertEquals(1L,count("disease_risk_evaluation"))
    }
    suspend fun deletingEvaluationRetainsCapturedProvenance() {
        commit();db.transaction { execute("DELETE FROM disease_risk_evaluation") }
        assertEquals(1L,count("risk_alert_receipt"));assertNotNull(store().load(alertScope(),1)?.value?.episode?.supportingEvidence)
    }
    suspend fun updateFailurePreservesReviewedPriorState() {
        val first=checkNotNull(commit().stored);val e=checkNotNull(first.value.episode)
        val reviewed=checkNotNull(store().review(alertScope(),first.revision,first.value.latest.canonicalKey,e.key,e.revision,1,150).stored)
        db.transaction { execute("CREATE TRIGGER fail_audit BEFORE INSERT ON risk_alert_audit BEGIN SELECT RAISE(ABORT,'controlled'); END") }
        assertFails { commit(evidence(25),reviewed) }
        val reopened=checkNotNull(store().load(alertScope(),1))
        assertEquals(reviewed.revision,reopened.revision);assertEquals(150L,reopened.value.episode?.reviewedAt)
        assertEquals(reviewed.value.latest.canonicalKey,reopened.value.latest.canonicalKey)
        assertEquals(1L,count("disease_risk_evaluation"));assertEquals(1L,count("risk_alert_receipt"));assertEquals(2L,count("risk_alert_audit"))
        db.transaction { assertEquals(reviewed.value.latest.evidence.canonicalKey,statement("SELECT payload FROM journal_test_state") {check(it.step());it.getText(0)}) }
    }
    suspend fun mismatchedEvaluationCannotBeAttachedToReceipt() {
        val item=evidence()
        assertFails { store().commit(assess(item),null,null,1,123,"snapshot-v1",{true},
            {write(it,evidence(level=DiseaseRiskLevel.NONE,event=null))}) }
        assertEquals(0L,count("disease_risk_evaluation"));assertEquals(0L,count("risk_alert_stream"));assertEquals(0L,count("journal_test_state"))
    }
    suspend fun privateCatalogueMustBelongToOwnerWorkspace() {
        db.transaction { execute("INSERT INTO workspace VALUES(8,9)");execute("UPDATE disease SET is_predefined=0,workspace_id=8 WHERE disease_id=4") }
        assertFails { commit() };assertEquals(0L,count("disease_risk_evaluation"))
        db.transaction { execute("UPDATE workspace SET owner_user_id=1 WHERE workspace_id=8") }
        assertEquals(JournalOutcome.APPLIED,commit().outcome)
    }
    suspend fun duplicateDoesNotBypassCurrentAuthority() {
        commit();allowed=false
        assertFails { commit() };allowed=true
        assertEquals(1L,count("risk_alert_audit"));assertEquals(1L,count("disease_risk_evaluation"))
    }
    suspend fun parentDeletionCascadesOnlyJournalGraph() {
        commit();db.transaction { execute("DELETE FROM vineyard WHERE vineyard_id=2") }
        for(table in listOf("risk_alert_stream","risk_alert_receipt","risk_alert_episode","risk_alert_audit")) assertEquals(0L,count(table))
    }
}

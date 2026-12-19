package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.*
import com.rncoding.testvineshield.core.domain.disease_risk.alerts.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class StoredRiskAlertSeries(val revision: Long, val value: RiskAlertSeriesState,
    val inputGap:RiskAlertInvalidationReason?=null) {
    val coverageUncertain:Boolean get()=value.coverageUncertain || inputGap!=null
}
internal enum class JournalOutcome { APPLIED, DUPLICATE, STALE_SNAPSHOT, NO_CHANGE }
internal data class JournalResult(val outcome: JournalOutcome, val stored: StoredRiskAlertSeries?)

/** SQL persistence kernel, not a live input capturer or activation switch. No permissive authority/snapshot defaults. */
internal class RiskAlertJournalStore(
    private val database: RiskAlertJournalDatabase,
    private val isAuthorized: suspend (ownerId: Long, actorId: Long) -> Boolean
) {
    suspend fun load(scope: RiskAlertScope, actorId: Long): StoredRiskAlertSeries? = database.transaction {
        authorize(scope, actorId); read(scope)
    }

    suspend fun commit(assessment: RiskAlertAssessment, expectedRevision: Long?,
        expectedPreviousAssessmentKey: String?, actorId: Long, actedAt: Long, inputSnapshot: String,
        validateCapturedInputs: suspend (RiskAlertJournalSql) -> Boolean,
        writeEvaluationAndState: suspend (RiskAlertJournalSql) -> Long
    ): JournalResult = database.transaction {
        val scope = assessment.evidence.scope
        require(actedAt >= 0 && inputSnapshot.encodeToByteArray(throwOnInvalidSequence = true).size <= 1_048_576)
        authorize(scope, actorId)
        val current = read(scope)
        val duplicate = statement("""SELECT length(CAST(assessment_payload AS BLOB)), CAST(assessment_payload AS BLOB),
            length(CAST(input_snapshot AS BLOB)), CAST(input_snapshot AS BLOB) FROM risk_alert_receipt
            WHERE stream_key=?1 AND assessment_key=?2""") {
            it.bindJournal(arrayOf(scope.canonicalKey, assessment.canonicalKey))
            if (!it.step()) false else {
                check(it.getColumnType(0)==1 && it.getColumnType(2)==1 && it.getColumnType(1)==4 && it.getColumnType(3)==4)
                check(it.getLong(0) in 0..524288 && it.getLong(2) in 0..1_048_576)
                check(RiskAlertJournalCodec.decodeAssessment(it.getBlob(1).decodeToString(throwOnInvalidSequence=true)).canonicalKey == assessment.canonicalKey)
                check(it.getBlob(3).decodeToString(throwOnInvalidSequence=true) == inputSnapshot) { "Input fingerprint/body conflict" }
                check(!it.step()); true
            }
        }
        if (duplicate) {
            check(current != null); authorize(scope, actorId)
            return@transaction JournalResult(JournalOutcome.DUPLICATE, current)
        }
        if (current?.revision != expectedRevision) return@transaction JournalResult(JournalOutcome.STALE_SNAPSHOT, current)
        if (!validateCapturedInputs(this)) return@transaction JournalResult(JournalOutcome.STALE_SNAPSHOT, current)
        currentCoroutineContext().ensureActive()
        val transition = RiskAlertLifecycle.apply(current?.value, assessment, expectedPreviousAssessmentKey)
        if (transition.kind == RiskAlertTransitionKind.STALE_SNAPSHOT)
            return@transaction JournalResult(JournalOutcome.STALE_SNAPSHOT, current)
        if (transition.kind == RiskAlertTransitionKind.UNCHANGED)
            return@transaction JournalResult(JournalOutcome.NO_CHANGE, current)
        val evaluationId = writeEvaluationAndState(this)
        verifyEvaluation(assessment.evidence, evaluationId)
        val stored = save(current, transition.state)
        execute("""INSERT INTO risk_alert_receipt(stream_key,assessment_key,evidence_key,input_fingerprint,
            window_start,window_end,assessment_payload,input_snapshot,evaluation_id) VALUES(?1,?2,?3,?4,?5,?6,?7,?8,?9)""",
            scope.canonicalKey, assessment.canonicalKey, assessment.evidence.canonicalKey,
            assessment.evidence.inputFingerprint, assessment.evidence.window.startInclusive,
            assessment.evidence.window.endExclusive, RiskAlertJournalCodec.encodeAssessment(assessment), inputSnapshot, evaluationId)
        persistEpisodes(current?.value?.episode, transition)
        audit(stored, actorId, actedAt, transition.kind.name)
        authorize(scope, actorId)
        JournalResult(JournalOutcome.APPLIED, stored)
    }

    suspend fun review(scope: RiskAlertScope, expectedRevision: Long, expectedAssessmentKey: String,
        expectedEpisodeKey: String, expectedEpisodeRevision: Long, actorId: Long, actedAt: Long): JournalResult = database.transaction {
        authorize(scope, actorId)
        val current = read(scope)
        if (current == null || current.revision != expectedRevision)
            return@transaction JournalResult(JournalOutcome.STALE_SNAPSHOT, current)
        val transition = RiskAlertLifecycle.review(current.value, expectedEpisodeKey, expectedEpisodeRevision, actedAt, expectedAssessmentKey)
        if (transition.kind == RiskAlertTransitionKind.UNCHANGED)
            return@transaction JournalResult(JournalOutcome.NO_CHANGE, current)
        val stored = save(current, transition.state)
        persistEpisodes(current.value.episode, transition); audit(stored, actorId, actedAt, "REVIEWED")
        authorize(scope, actorId)
        JournalResult(JournalOutcome.APPLIED, stored)
    }

    /** Caller must verify its typed failed-input source on this SAME writer, under the original session guard.
     * Records uncertainty about prior claims; never constructs a replacement assessment/evaluation/window. */
    suspend fun recordInputGap(scope:RiskAlertScope,expectedRevision:Long,reason:RiskAlertInvalidationReason,actorId:Long,actedAt:Long):JournalResult=database.transaction {
        require(actedAt>=0 && reason in setOf(RiskAlertInvalidationReason.COVERAGE_GAP,RiskAlertInvalidationReason.CONFIGURATION_CHANGED,RiskAlertInvalidationReason.MODEL_CHANGED))
        authorize(scope,actorId)
        val current=read(scope)
        if(current==null || current.revision!=expectedRevision)return@transaction JournalResult(JournalOutcome.STALE_SNAPSHOT,current)
        val repeated=statement("SELECT length(CAST(action AS BLOB)),CAST(action AS BLOB),stream_revision FROM risk_alert_audit WHERE stream_key=?1 ORDER BY audit_id DESC LIMIT 1") {row ->
            row.bindText(1,scope.canonicalKey)
            if(!row.step())false else {
                check(row.getColumnType(0)==1 && row.getLong(0) in 1..64 && row.getColumnType(1)==4 && row.getColumnType(2)==1)
                row.getBlob(1).decodeToString(throwOnInvalidSequence=true)=="INVALIDATE:${reason.name}" && row.getLong(2)==current.revision
            }
        }
        if(repeated && current.value.episode?.status!=GeneratedRiskAlertStatus.ACTIVE)return@transaction JournalResult(JournalOutcome.NO_CHANGE,current)
        val transition=RiskAlertLifecycle.invalidate(current.value,reason)
        val stored=save(current,transition.state)
        persistEpisodes(current.value.episode,transition);audit(stored,actorId,actedAt,"INVALIDATE:${reason.name}")
        authorize(scope,actorId);JournalResult(JournalOutcome.APPLIED,stored.copy(inputGap=reason))
    }

    /** The verified configuration/source mutation is part of this same transaction. No parent-row deletion here. */
    suspend fun invalidate(scope: RiskAlertScope, expectedRevision: Long, reason: RiskAlertInvalidationReason,
        actorId: Long, actedAt: Long, mutateConfigurationOrSource: suspend (RiskAlertJournalSql) -> Unit): JournalResult = database.transaction {
        require(actedAt >= 0); authorize(scope, actorId)
        val current = read(scope)
        if (current == null || current.revision != expectedRevision)
            return@transaction JournalResult(JournalOutcome.STALE_SNAPSHOT, current)
        mutateConfigurationOrSource(this)
        val transition = RiskAlertLifecycle.invalidate(current.value, reason)
        // Bump stream revision even if the historical episode was already resolved.
        val stored = save(current, transition.state)
        persistEpisodes(current.value.episode, transition); audit(stored, actorId, actedAt, "INVALIDATE:${reason.name}")
        authorize(scope, actorId)
        JournalResult(JournalOutcome.APPLIED, stored)
    }

    private suspend fun RiskAlertJournalSql.authorize(scope: RiskAlertScope, actorId: Long) {
        currentCoroutineContext().ensureActive()
        check(actorId > 0 && isAuthorized(scope.ownerId, actorId)) { "Alert authority unavailable" }
        val owned = statement("""SELECT 1 FROM vineyard v JOIN block b ON b.vineyard_id=v.vineyard_id
            JOIN disease d ON d.disease_id=?1 WHERE v.vineyard_id=?2 AND b.block_id=?3 AND v.user_id=?4
            AND (d.is_predefined=1 OR d.workspace_id IN (SELECT workspace_id FROM workspace WHERE owner_user_id=?4))""") {
            it.bindJournal(arrayOf(scope.diseaseId, scope.vineyardId, scope.blockId, scope.ownerId)); it.step()
        }
        check(owned) { "Alert scope unavailable" }
        currentCoroutineContext().ensureActive()
    }
    private suspend fun RiskAlertJournalSql.read(scope: RiskAlertScope): StoredRiskAlertSeries? {
        val stored = statement(
        "SELECT revision,assessment_key,length(CAST(payload AS BLOB)),payload,owner_id,vineyard_id,block_id,disease_id FROM risk_alert_stream WHERE stream_key=?1") {
        it.bindText(1, scope.canonicalKey)
        if (!it.step()) null else {
            check(it.getLong(0) > 0 && it.getLong(2) <= 524288)
            val state = RiskAlertJournalCodec.decodeState(it.getText(3))
            check(state.scope == scope && state.latest.canonicalKey == it.getText(1))
            check(listOf(it.getLong(4),it.getLong(5),it.getLong(6),it.getLong(7)) ==
                listOf(scope.ownerId,scope.vineyardId,scope.blockId,scope.diseaseId))
            val result = StoredRiskAlertSeries(it.getLong(0), state); check(!it.step()); result
        }
    }
        stored?.value?.episode?.let { episode ->
            statement("SELECT revision,status,length(CAST(payload AS BLOB)),payload FROM risk_alert_episode WHERE stream_key=?1 AND episode_no=?2") {
                it.bindJournal(arrayOf<Any?>(scope.canonicalKey,episode.number))
                check(it.step() && it.getLong(0)==episode.revision && it.getText(1)==episode.status.name && it.getLong(2)<=524288)
                check(it.getText(3)==RiskAlertJournalCodec.encodeEpisode(episode) && !it.step()) { "Alert episode metadata mismatch" }
            }
        }
        val gap=stored?.let {current -> statement("SELECT length(CAST(action AS BLOB)),CAST(action AS BLOB),stream_revision FROM risk_alert_audit WHERE stream_key=?1 ORDER BY audit_id DESC LIMIT 1") {row ->
            row.bindText(1,scope.canonicalKey)
            if(!row.step())null else {
                check(row.getColumnType(0)==1 && row.getLong(0) in 1..64 && row.getColumnType(1)==4 && row.getColumnType(2)==1)
                val action=row.getBlob(1).decodeToString(throwOnInvalidSequence=true)
                if(row.getLong(2)!=current.revision)null else when(action) {
                    "INVALIDATE:COVERAGE_GAP" ->RiskAlertInvalidationReason.COVERAGE_GAP
                    "INVALIDATE:CONFIGURATION_CHANGED" ->RiskAlertInvalidationReason.CONFIGURATION_CHANGED
                    "INVALIDATE:MODEL_CHANGED" ->RiskAlertInvalidationReason.MODEL_CHANGED
                    "INVALIDATE:EVIDENCE_REVISED" ->RiskAlertInvalidationReason.EVIDENCE_REVISED
                    "INVALIDATE:WEATHER_REPLACED" ->RiskAlertInvalidationReason.WEATHER_REPLACED
                    else ->null
                }
            }
        }}
        return stored?.copy(inputGap=gap)
    }
    private suspend fun RiskAlertJournalSql.save(previous: StoredRiskAlertSeries?, state: RiskAlertSeriesState): StoredRiskAlertSeries {
        val scope = state.scope; val revision = previous?.revision ?: 0L
        check(revision < Long.MAX_VALUE); val next = revision + 1
        val payload = RiskAlertJournalCodec.encodeState(state)
        if (previous == null) execute("""INSERT INTO risk_alert_stream(stream_key,owner_id,vineyard_id,block_id,disease_id,
            revision,assessment_key,payload) VALUES(?1,?2,?3,?4,?5,?6,?7,?8)""", scope.canonicalKey,
            scope.ownerId,scope.vineyardId,scope.blockId,scope.diseaseId,next,state.latest.canonicalKey,payload)
        else {
            execute("UPDATE risk_alert_stream SET revision=?1,assessment_key=?2,payload=?3 WHERE stream_key=?4 AND revision=?5",
                next,state.latest.canonicalKey,payload,scope.canonicalKey,revision)
            check(changed() == 1L) { "Alert stream changed" }
        }
        return StoredRiskAlertSeries(next,state)
    }
    private suspend fun RiskAlertJournalSql.persistEpisodes(previous: GeneratedRiskAlert?, transition: RiskAlertTransition) {
        transition.archivedEpisode?.takeIf { it != previous }?.let { writeEpisode(previous, it) }
        transition.state.episode?.let { current ->
            if (current != previous) writeEpisode(previous?.takeIf { it.number == current.number }, current)
        }
    }
    private suspend fun RiskAlertJournalSql.writeEpisode(previous: GeneratedRiskAlert?, current: GeneratedRiskAlert) {
        val key = current.firstEvidence.scope.canonicalKey
        if (previous == null) execute("INSERT INTO risk_alert_episode(stream_key,episode_no,revision,status,payload) VALUES(?1,?2,?3,?4,?5)",
            key,current.number,current.revision,current.status.name,RiskAlertJournalCodec.encodeEpisode(current))
        else {
            execute("UPDATE risk_alert_episode SET revision=?1,status=?2,payload=?3 WHERE stream_key=?4 AND episode_no=?5 AND revision=?6",
                current.revision,current.status.name,RiskAlertJournalCodec.encodeEpisode(current),key,current.number,previous.revision)
            check(changed() == 1L) { "Alert episode changed" }
        }
    }
    private suspend fun RiskAlertJournalSql.audit(stored: StoredRiskAlertSeries, actorId: Long, at: Long, action: String) =
        execute("INSERT INTO risk_alert_audit(stream_key,actor_id,acted_at,action,assessment_key,stream_revision) VALUES(?1,?2,?3,?4,?5,?6)",
            stored.value.scope.canonicalKey,actorId,at,action,stored.value.latest.canonicalKey,stored.revision)

    private suspend fun RiskAlertJournalSql.verifyEvaluation(evidence: RiskAlertEvidence, id: Long) {
        check(id > 0)
        val r = evidence.result
        val matches = statement("""SELECT vineyard_id,block_id,disease_id,calculated_at,model_type,model_version,
            evaluation_status,risk_level,confidence,event,native_risk_value FROM disease_risk_evaluation WHERE evaluation_id=?1""") {
            it.bindLong(1,id)
            it.step() && it.getLong(0)==r.vineyardId && it.getLong(1)==r.blockId && it.getLong(2)==r.diseaseId &&
                it.getLong(3)==r.calculatedAt && it.getText(4)==r.modelType.name && it.getText(5)==r.modelVersion &&
                it.getText(6)==r.evaluationStatus.name && it.getText(7)==r.riskLevel.name && it.getText(8)==r.confidence.name &&
                (if(r.event==null) it.isNull(9) else !it.isNull(9) && it.getText(9)==r.event.name) &&
                (if(r.nativeRiskValue==null) it.isNull(10) else !it.isNull(10) && it.getDouble(10)==r.nativeRiskValue)
        }
        check(matches) { "Evaluation does not match captured evidence" }
    }
}

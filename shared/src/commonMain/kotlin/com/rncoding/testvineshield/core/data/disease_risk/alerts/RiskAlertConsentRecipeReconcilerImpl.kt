package com.rncoding.testvineshield.core.data.disease_risk.alerts

import androidx.room.RoomDatabase
import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskModelRegistry
import com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertConsentRecipeReconciler
import com.rncoding.testvineshield.core.domain.time.AppClock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One immediate transaction: any trigger/audit failure rolls back every revocation. Never grants. */
class RiskAlertConsentRecipeReconcilerImpl internal constructor(
    private val transactions:RiskSnapshotTransactions,
    private val registry:DiseaseRiskModelRegistry,
    private val clock:AppClock
):RiskAlertConsentRecipeReconciler {
    constructor(database:RoomDatabase,registry:DiseaseRiskModelRegistry,clock:AppClock):
        this(RoomRiskSnapshotTransactions(database),registry,clock)
    override suspend fun reconcile():Long=transactions.write {sql -> reconcile(sql,null)}

    /** Borrow the caller's writer; explicit null is the system-wide startup scope. */
    internal suspend fun reconcile(sql:RiskAlertJournalSql,ownerId:Long?):Long {
        require(ownerId==null || ownerId>0)
        currentCoroutineContext().ensureActive()
        val models=registry.getAllModels().sortedBy {it.modelType.name}.map {model ->
            val version=model.modelVersion
            require(version.isNotBlank() && version.encodeToByteArray(throwOnInvalidSequence=true).size<=128)
            model.modelType.name to version
        }
        val now=clock.nowMillis();check(now>=0)
        // Bound values only. Binary comparison keeps case/Unicode recipe identities distinct.
        val matches=models.joinToString(" OR ") {"(model_type COLLATE BINARY=? AND model_version COLLATE BINARY=?)"}.ifEmpty {"0"}
        val owner=if(ownerId==null) "" else " AND owner_id=?"
        val values=mutableListOf<Any?>(now,RiskAlertConsentPolicy.VERSION)
        models.forEach {(type,version)->values+=type;values+=version}
        if(ownerId!=null) values+=ownerId
        sql.execute("""UPDATE risk_alert_consent SET revision=revision+1,enabled=0,updated_by=NULL,
            updated_at=?,last_action='MODEL_CHANGED'
            WHERE enabled=1 AND (policy_version COLLATE BINARY<>? OR NOT ($matches))$owner""",*values.toTypedArray())
        val changed=sql.changed()
        currentCoroutineContext().ensureActive()
        return changed
    }
}

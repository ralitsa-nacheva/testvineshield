package com.rncoding.testvineshield.core.data.disease_risk.alerts

import androidx.room.RoomDatabase
import com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertAttemptStartupReconciler
import com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAttemptStartupOutcome
import com.rncoding.testvineshield.core.domain.time.AppClock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One singleton per live database/process, shared by startup and EVERY runtime capturer.
 * No session acquisition: this is system interruption bookkeeping before runtime capture is admitted.
 * Each bounded batch commits separately; retry after failure/cancellation safely scans pending rows again. */
class RoomRiskAlertAttemptStartupReconciler internal constructor(
 private val transactions:RiskSnapshotTransactions,private val clock:AppClock
):RiskAlertAttemptStartupReconciler {
 constructor(database:RoomDatabase,clock:AppClock):this(RoomRiskSnapshotTransactions(database),clock)
 private val mutex=Mutex();private var completed:RiskAttemptStartupOutcome?=null
 override suspend fun reconcile():RiskAttemptStartupOutcome=mutex.withLock {
  currentCoroutineContext().ensureActive();completed?.let {return@withLock it}
  val at=clock.nowMillis();require(at>=0) {"Attempt startup clock is invalid."}
  var cursor:String?=null;var interrupted=0L;var retained=0L
  while(true) {
   currentCoroutineContext().ensureActive()
   val context=currentCoroutineContext()
   val batch=transactions.write {sql ->
    val rows=sql.statement("""SELECT length(CAST(capture_key AS BLOB)),CAST(capture_key AS BLOB),captured_at
     FROM risk_alert_attempt WHERE outcome='CAPTURED' AND revision=1 AND (?1 IS NULL OR capture_key COLLATE BINARY > ?1)
     ORDER BY capture_key COLLATE BINARY LIMIT 128""") {s ->
     if(cursor==null)s.bindNull(1) else s.bindText(1,cursor!!);buildList {
      while(s.step()) {
       context.ensureActive()
       check(s.getColumnType(0)==1 && s.getLong(0)==36L && s.getColumnType(1)==4 && s.getColumnType(2)==1)
       val key=s.getBlob(1).decodeToString(throwOnInvalidSequence=true)
       check(key.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")))
       val captured=s.getLong(2);check(captured>=0);add(key to captured)
      }
     }
    }
    var changed=0L;var blocked=0L
    for((key,captured) in rows) {
     currentCoroutineContext().ensureActive()
     if(at<captured) {blocked++;continue}
     sql.execute("""UPDATE risk_alert_attempt SET revision=2,outcome='INTERRUPTED',finished_at=?1,evaluation_id=NULL
      WHERE capture_key=?2 AND captured_at=?3 AND outcome='CAPTURED' AND revision=1""",at,key,captured)
     check(sql.changed()==1L);changed++
    }
    currentCoroutineContext().ensureActive();Triple(rows.lastOrNull()?.first,changed,blocked)
   }
   interrupted+=batch.second;retained+=batch.third
   val last=batch.first ?:break
   cursor=last
  }
  currentCoroutineContext().ensureActive()
  RiskAttemptStartupOutcome(interrupted,retained).also {completed=it}
 }
}

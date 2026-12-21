package com.rncoding.testvineshield.core.data.disease_risk.alerts

import androidx.sqlite.*
import kotlinx.coroutines.*
import kotlin.test.*

/** Reduced parent schema, actual compiled journal/attempt FK DDL. Each wrapper owns a disposable file.
 * Candidate trigger installed only here; not generated Room or a production schema migration proof.
 */
internal class RiskContextCleanupChecks(private val driver:SQLiteDriver,private val path:String) {
 private val legacy="CREATE TRIGGER IF NOT EXISTS weather_source_change AFTER UPDATE OF latitude,longitude,time_zone,user_id ON vineyard WHEN OLD.latitude IS NOT NEW.latitude OR OLD.longitude IS NOT NEW.longitude OR OLD.time_zone IS NOT NEW.time_zone OR OLD.user_id IS NOT NEW.user_id BEGIN UPDATE weather_source SET generation=lower(hex(randomblob(16))) WHERE vineyard_id=NEW.vineyard_id; DELETE FROM disease_risk_model_state WHERE vineyard_id=NEW.vineyard_id; DELETE FROM disease_risk_evaluation WHERE vineyard_id=NEW.vineyard_id; DELETE FROM weather_calculation WHERE vineyard_id=NEW.vineyard_id; UPDATE disease_alert SET alert_status='invalidated' WHERE vineyard_id=NEW.vineyard_id AND alert_status='active'; END"
 private fun open()=driver.open(path).also {it.execSQL("PRAGMA foreign_keys=ON");it.execSQL("PRAGMA synchronous=FULL")}
 private fun update(sql:String="UPDATE vineyard SET latitude=43 WHERE vineyard_id=2")=open().use {it.execSQL(sql)}
 private fun long(sql:String)=open().use {c ->c.prepare(sql).use {check(it.step());it.getLong(0)}}
 private fun text(sql:String)=open().use {c ->c.prepare(sql).use {check(it.step());if(it.isNull(0))null else it.getText(0)}}
 private suspend fun <T> writer(block:suspend(SQLiteConnection)->T):T=open().use {c ->
  c.execSQL("BEGIN IMMEDIATE")
  try {val value=block(c);currentCoroutineContext().ensureActive();c.execSQL("COMMIT");value}
  catch(t:Throwable) {try {c.execSQL("ROLLBACK")}catch(rollback:Throwable){if(rollback!==t)t.addSuppressed(rollback)};throw t}
 }
 private suspend fun install()=writer {c ->RiskContextCleanupTrigger.replacementStatements.forEach(c::execSQL)}
 private fun rows(table:String)=open().use {c ->
  val names=c.prepare("PRAGMA table_info(\"$table\")").use {s ->buildList {while(s.step())add(s.getText(1))}}
  val fields=names.joinToString(",") {"typeof(\"$it\"),hex(CAST(\"$it\" AS BLOB))"}
  c.prepare("SELECT $fields FROM \"$table\"").use {s ->buildList {while(s.step())add(List(s.getColumnCount()){s.getText(it)}.joinToString("|"))}.sorted()}
 }
 private fun snapshot()=listOf("user","vineyard","block","disease","weather_source","weather_history","weather_history_source","weather_calculation","disease_alert","disease_risk_model_state","disease_risk_evaluation","risk_alert_stream","risk_alert_receipt","risk_alert_episode","risk_alert_audit","risk_alert_attempt","sqlite_sequence").associateWith(::rows)
 private fun trigger()=open().use {c ->c.prepare("SELECT sql FROM sqlite_schema WHERE type='trigger' AND name='weather_source_change'").use {s ->if(s.step())s.getText(0) else null}}
 private fun integrity()=open().use {c ->c.prepare("PRAGMA foreign_key_check").use {assertFalse(it.step())};c.prepare("PRAGMA integrity_check").use {assertTrue(it.step());assertEquals("ok",it.getText(0));assertFalse(it.step())}}
 fun initialize()=open().use {c ->
  c.execSQL("PRAGMA journal_mode=WAL")
  listOf(
   "CREATE TABLE user(user_id INTEGER PRIMARY KEY,credential BLOB,label TEXT)",
   "CREATE TABLE vineyard(vineyard_id INTEGER PRIMARY KEY,user_id INTEGER NOT NULL,latitude REAL,longitude REAL,time_zone TEXT,elevation REAL,name TEXT,FOREIGN KEY(user_id) REFERENCES user(user_id))",
   "CREATE TABLE block(block_id INTEGER PRIMARY KEY,vineyard_id INTEGER NOT NULL,FOREIGN KEY(vineyard_id) REFERENCES vineyard(vineyard_id))",
   "CREATE TABLE disease(disease_id INTEGER PRIMARY KEY)",
   "CREATE TABLE weather_source(vineyard_id INTEGER PRIMARY KEY,generation TEXT NOT NULL,FOREIGN KEY(vineyard_id) REFERENCES vineyard(vineyard_id))",
   "CREATE TABLE weather_history(weather_id INTEGER PRIMARY KEY,vineyard_id INTEGER,timestamp INTEGER,payload BLOB)",
   "CREATE TABLE weather_history_source(weather_id INTEGER PRIMARY KEY,generation TEXT,FOREIGN KEY(weather_id) REFERENCES weather_history(weather_id))",
   "CREATE TABLE weather_calculation(vineyard_id INTEGER PRIMARY KEY,payload TEXT)",
   "CREATE TABLE disease_alert(alert_id INTEGER PRIMARY KEY,vineyard_id INTEGER,alert_status TEXT)",
   "CREATE TABLE disease_risk_model_state(vineyard_id INTEGER PRIMARY KEY,payload TEXT)",
   "CREATE TABLE disease_risk_evaluation(evaluation_id INTEGER PRIMARY KEY AUTOINCREMENT,vineyard_id INTEGER,payload BLOB,label TEXT)",
   "INSERT INTO user VALUES(1,X'000180FF','α'),(9,X'8000','other')",
   "INSERT INTO vineyard VALUES(2,1,42,23,'UTC',500,'first'),(20,9,40,22,'UTC',300,'other')",
   "INSERT INTO block VALUES(3,2),(30,20)","INSERT INTO disease VALUES(4)",
   "INSERT INTO weather_source VALUES(2,'old-generation'),(20,'other-generation')",
   "INSERT INTO weather_history VALUES(1,2,3600000,X'00FF'),(2,20,3600000,X'8000')",
   "INSERT INTO weather_history_source VALUES(1,'old-generation'),(2,'other-generation')",
   "INSERT INTO weather_calculation VALUES(2,'old-calculation'),(20,'other-calculation')",
   "INSERT INTO disease_risk_model_state VALUES(2,'old-state'),(20,'other-state')",
   "INSERT INTO disease_alert VALUES(1,2,'active'),(2,2,'closed'),(3,2,'reviewed'),(4,20,'active')",
   "INSERT INTO disease_risk_evaluation VALUES(11,2,X'800000FF','receipt'),(12,2,X'0080','attempt'),(13,2,X'00FF','unlinked'),(14,20,X'00FF','other'),(15,2,X'FF0080','both')"
  ).forEach(c::execSQL)
  (RiskAlertJournalSchema.statements+RiskAlertAttemptSchema.statements).forEach(c::execSQL)
  c.execSQL("INSERT INTO risk_alert_stream VALUES('stream',1,2,3,4,1,'assessment','opaque-state')")
  c.execSQL("INSERT INTO risk_alert_receipt VALUES('stream','r11','e11','fingerprint',0,1,'receipt11','input11',11),('stream','r15','e15','fingerprint',0,1,'receipt15','input15',15),('stream','null','enull','fingerprint',0,1,'receipt-null','input-null',NULL)")
  c.execSQL("INSERT INTO risk_alert_episode VALUES('stream',1,1,'ACTIVE','opaque-episode')")
  c.execSQL("INSERT INTO risk_alert_audit VALUES(1,'stream',1,101,'CREATED','assessment',1)")
  fun attempt(key:String,id:Long?) {
   val values=listOf<Any?>(key,1L,2L,3L,4L,"DOWNY_MILDEW_SECONDARY","model","policy",1L,100L,99L,0L,1L,"input","source",null,null,if(id==null)1L else 2L,if(id==null)"CAPTURED" else "COMMITTED",if(id==null)null else 101L,id)
   c.prepare("INSERT INTO risk_alert_attempt(${RiskAlertAttemptSchema.columns.joinToString(",")}) VALUES(${values.indices.joinToString(","){"?${it+1}"}})").use {s ->
    values.forEachIndexed {i,v ->when(v){null->s.bindNull(i+1);is Long->s.bindLong(i+1,v);is String->s.bindText(i+1,v);else->error("fixture")}};check(!s.step())
   }
  }
  attempt("attempt12",12);attempt("attempt15",15);attempt("pending",null)
  c.prepare("UPDATE user SET label=?1 WHERE user_id=1").use {it.bindText(1,"before\u0000after 🌿");check(!it.step())}
  c.execSQL(legacy);c.execSQL("PRAGMA user_version=19")
 }
 suspend fun legacyCleanupReproducesLostHistoryReferences() {update();assertNull(text("SELECT evaluation_id FROM risk_alert_receipt WHERE assessment_key='r11'"));assertNull(text("SELECT evaluation_id FROM risk_alert_attempt WHERE capture_key='attempt12'"));assertEquals(1L,long("SELECT count(*) FROM disease_risk_evaluation"));integrity()}
 suspend fun createIfNotExistsCannotReplaceLegacyBehavior() {open().use {it.execSQL(RiskContextCleanupTrigger.createStatement.replace("CREATE TRIGGER ","CREATE TRIGGER IF NOT EXISTS "))};update();assertNull(text("SELECT evaluation_id FROM risk_alert_receipt WHERE assessment_key='r11'"))}
 suspend fun replacementChangesOnlyTriggerDefinition() {val before=snapshot();val old=trigger();install();assertNotEquals(old,trigger());assertEquals(before,snapshot());assertEquals(19L,long("PRAGMA user_version"));integrity()}
 suspend fun latitudeEditPreservesReceiptAndAttemptReferences() {install();update();assertEquals("11",text("SELECT evaluation_id FROM risk_alert_receipt WHERE assessment_key='r11'"));assertEquals("12",text("SELECT evaluation_id FROM risk_alert_attempt WHERE capture_key='attempt12'"));assertEquals(4L,long("SELECT count(*) FROM disease_risk_evaluation"));integrity()}
 suspend fun longitudeEditUsesPreservingCleanup() {install();update("UPDATE vineyard SET longitude=24 WHERE vineyard_id=2");assertEquals(4L,long("SELECT count(*) FROM disease_risk_evaluation"));assertNotEquals("old-generation",text("SELECT generation FROM weather_source WHERE vineyard_id=2"))}
 suspend fun timezoneEditUsesPreservingCleanup() {install();update("UPDATE vineyard SET time_zone='Europe/Sofia' WHERE vineyard_id=2");assertEquals(4L,long("SELECT count(*) FROM disease_risk_evaluation"));assertEquals(0L,long("SELECT count(*) FROM disease_risk_model_state WHERE vineyard_id=2"))}
 suspend fun ownerColumnEditDoesNotSeverHistoryLinks() {install();update("UPDATE vineyard SET user_id=9 WHERE vineyard_id=2");assertEquals("11",text("SELECT evaluation_id FROM risk_alert_receipt WHERE assessment_key='r11'"));assertEquals("1",text("SELECT owner_id FROM risk_alert_stream"));integrity()}
 suspend fun sameLatitudeDoesNotRunCleanup() {install();val before=snapshot();update("UPDATE vineyard SET latitude=latitude WHERE vineyard_id=2");assertEquals(before,snapshot())}
 suspend fun sameLongitudeDoesNotRunCleanup() {install();val before=snapshot();update("UPDATE vineyard SET longitude=longitude WHERE vineyard_id=2");assertEquals(before,snapshot())}
 suspend fun sameTimezoneDoesNotRunCleanup() {install();val before=snapshot();update("UPDATE vineyard SET time_zone=time_zone WHERE vineyard_id=2");assertEquals(before,snapshot())}
 suspend fun sameOwnerDoesNotRunCleanup() {install();val before=snapshot();update("UPDATE vineyard SET user_id=user_id WHERE vineyard_id=2");assertEquals(before,snapshot())}
 suspend fun sameAllContextColumnsDoesNotRunCleanup() {install();val before=snapshot();update("UPDATE vineyard SET latitude=latitude,longitude=longitude,time_zone=time_zone,user_id=user_id WHERE vineyard_id=2");assertEquals(before,snapshot())}
 suspend fun nameEditKeepsExistingCleanupSemantics() {install();update("UPDATE vineyard SET name='renamed' WHERE vineyard_id=2");assertEquals("old-generation",text("SELECT generation FROM weather_source WHERE vineyard_id=2"));assertEquals(5L,long("SELECT count(*) FROM disease_risk_evaluation"))}
 suspend fun elevationEditIsNotAddedToLegacyTrigger() {install();update("UPDATE vineyard SET elevation=501 WHERE vineyard_id=2");assertEquals("old-generation",text("SELECT generation FROM weather_source WHERE vineyard_id=2"));assertEquals(5L,long("SELECT count(*) FROM disease_risk_evaluation"))}
 suspend fun unlinkedEvaluationIsStillRemovedWithNullReferences() {install();update();assertEquals(0L,long("SELECT count(*) FROM disease_risk_evaluation WHERE evaluation_id=13"));assertNull(text("SELECT evaluation_id FROM risk_alert_receipt WHERE assessment_key='null'"))}
 suspend fun bothReferenceKindsPreserveOneEvaluation() {install();update();assertEquals(1L,long("SELECT count(*) FROM disease_risk_evaluation WHERE evaluation_id=15"));assertEquals("15",text("SELECT evaluation_id FROM risk_alert_receipt WHERE assessment_key='r15'"));assertEquals("15",text("SELECT evaluation_id FROM risk_alert_attempt WHERE capture_key='attempt15'"))}
 suspend fun candidateDoesNotRewriteJournalOrPendingRecords() {install();val before=listOf("risk_alert_stream","risk_alert_receipt","risk_alert_episode","risk_alert_audit","risk_alert_attempt").associateWith(::rows);update();assertEquals(before,before.keys.associateWith(::rows));assertEquals("CAPTURED",text("SELECT outcome FROM risk_alert_attempt WHERE capture_key='pending'"))}
 suspend fun generationRotatesOnlyForChangedVineyard() {install();update();assertNotEquals("old-generation",text("SELECT generation FROM weather_source WHERE vineyard_id=2"));assertEquals("other-generation",text("SELECT generation FROM weather_source WHERE vineyard_id=20"))}
 suspend fun resetStillClearsOnlyChangedVineyardStateAndCalculations() {install();update();assertEquals(listOf("20"),listOf(text("SELECT vineyard_id FROM disease_risk_model_state")));assertEquals("other-calculation",text("SELECT payload FROM weather_calculation WHERE vineyard_id=20"));assertEquals(1L,long("SELECT count(*) FROM weather_calculation"))}
 suspend fun legacyActiveAlertsAreInvalidatedWithoutReopeningClosedRows() {install();update();assertEquals("invalidated",text("SELECT alert_status FROM disease_alert WHERE alert_id=1"));assertEquals("closed",text("SELECT alert_status FROM disease_alert WHERE alert_id=2"));assertEquals("reviewed",text("SELECT alert_status FROM disease_alert WHERE alert_id=3"));assertEquals("active",text("SELECT alert_status FROM disease_alert WHERE alert_id=4"))}
 suspend fun oldWeatherAndProvenanceAreNotRelabeledOrDeleted() {install();val before=listOf("weather_history","weather_history_source").associateWith(::rows);update();assertEquals(before,before.keys.associateWith(::rows))}
 suspend fun linkedEvaluationBytesAndSequenceArePreserved() {
  install();val ids=listOf(11L,12L,14L,15L)
  val query="SELECT typeof(payload)||':'||hex(payload)||':'||typeof(label)||':'||hex(CAST(label AS BLOB)) FROM disease_risk_evaluation WHERE evaluation_id="
  val before=ids.map {text(query+it)};val sequence=rows("sqlite_sequence")
  update();assertEquals(before,ids.map {text(query+it)});assertEquals(4L,long("SELECT count(*) FROM disease_risk_evaluation"));assertEquals(sequence,rows("sqlite_sequence"));assertEquals("800000FF",text("SELECT hex(payload) FROM disease_risk_evaluation WHERE evaluation_id=11"))
 }
 suspend fun credentialsAreNeverModifiedByCleanup() {install();val before=rows("user");update();assertEquals(before,rows("user"))}
 suspend fun failureAfterSourceUpdateRollsBackAllTriggerEffects() {install();val before=snapshot();assertFailsWith<IllegalStateException>{writer {it.execSQL("UPDATE vineyard SET latitude=43 WHERE vineyard_id=2");error("controlled post-trigger failure")}};assertEquals(before,snapshot());integrity()}
 suspend fun cancellationAfterSourceUpdateRollsBackAllTriggerEffects() {install();val before=snapshot();assertFailsWith<CancellationException>{writer {it.execSQL("UPDATE vineyard SET latitude=43 WHERE vineyard_id=2");throw CancellationException("controlled post-trigger cancellation")}};assertEquals(before,snapshot());integrity()}
 suspend fun replacementDropFailureRollsBackLegacyTrigger() {val before=snapshot();val ddl=trigger();assertFailsWith<IllegalStateException>{writer {it.execSQL(RiskContextCleanupTrigger.replacementStatements.first());error("controlled replacement failure")}};assertEquals(ddl,trigger());assertEquals(before,snapshot())}
 suspend fun replacementCreateFailureRollsBackLegacyTrigger() {val ddl=trigger();assertFailsWith<IllegalStateException>{writer {c ->RiskContextCleanupTrigger.replacementStatements.forEach(c::execSQL);error("controlled after create failure")}};assertEquals(ddl,trigger())}
 suspend fun missingExpectedTriggerStopsReplacement() {open().use {it.execSQL("DROP TRIGGER weather_source_change")};assertFails {install()};assertNull(trigger())}
 suspend fun replacementSurvivesReopen() {install();val ddl=trigger();assertEquals(ddl,trigger());update();assertEquals("11",text("SELECT evaluation_id FROM risk_alert_receipt WHERE assessment_key='r11'"))}
 suspend fun walReaderSeesAtomicOldThenNewState() {install();open().use {reader ->reader.execSQL("BEGIN DEFERRED");reader.prepare("SELECT generation FROM weather_source WHERE vineyard_id=2").use {check(it.step());assertEquals("old-generation",it.getText(0))};writer {it.execSQL("UPDATE vineyard SET latitude=43 WHERE vineyard_id=2")};reader.prepare("SELECT generation FROM weather_source WHERE vineyard_id=2").use {check(it.step());assertEquals("old-generation",it.getText(0))};reader.execSQL("ROLLBACK")};assertNotEquals("old-generation",text("SELECT generation FROM weather_source WHERE vineyard_id=2"));integrity()}
 suspend fun updateThatMatchesNoVineyardIsNoOp() {install();val before=snapshot();update("UPDATE vineyard SET latitude=43 WHERE vineyard_id=999");assertEquals(before,snapshot())}

 suspend fun historicalFixtureRestoresTriggerBeforeRemovingRuntimeTable() {
  install();val receipts=rows("risk_alert_receipt")
  writer {c ->
   com.rncoding.testvineshield.core.data.database_protection.restoreLegacyContextTriggerForFixture(c)
   c.execSQL("DROP TABLE risk_alert_attempt")
   c.execSQL("ALTER TABLE user ADD COLUMN fixture_marker TEXT")
  }
  assertEquals(RiskContextCleanupTrigger.legacyCreateStatement,trigger());assertEquals(receipts,rows("risk_alert_receipt"));integrity()
 }
 suspend fun historicalFixtureCanRenameTableAfterRuntimeRemoval() {
  install()
  writer {c ->
   c.execSQL("CREATE TABLE fixture_history(id INTEGER PRIMARY KEY,payload TEXT)")
   com.rncoding.testvineshield.core.data.database_protection.restoreLegacyContextTriggerForFixture(c)
   c.execSQL("DROP TABLE risk_alert_attempt")
   c.execSQL("ALTER TABLE fixture_history RENAME TO fixture_history_legacy")
  }
  assertEquals(1L,long("SELECT count(*) FROM sqlite_schema WHERE name='fixture_history_legacy'"));assertEquals(RiskContextCleanupTrigger.legacyCreateStatement,trigger());integrity()
 }
 suspend fun retainedNewTriggerReproducesHistoricalFixtureRenameFailure() {
  install();val before=rows("risk_alert_attempt")
  val error=assertFails {writer {c ->c.execSQL("CREATE TABLE fixture_history(id INTEGER PRIMARY KEY,payload TEXT)");c.execSQL("DROP TABLE risk_alert_attempt");c.execSQL("ALTER TABLE fixture_history RENAME TO fixture_history_legacy")}}
  assertTrue(error.message.orEmpty().contains("risk_alert_attempt"),"Expected missing runtime dependency: $error")
  assertEquals(before,rows("risk_alert_attempt"));integrity()
 }

}

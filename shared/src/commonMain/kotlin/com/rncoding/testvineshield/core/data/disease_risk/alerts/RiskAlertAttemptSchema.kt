package com.rncoding.testvineshield.core.data.disease_risk.alerts

/** Schema18 capture records are independent of post-assessment journal streams. */
internal object RiskAlertAttemptSchema {
 val columns=listOf("capture_key","owner_id","vineyard_id","block_id","disease_id","model_type","model_version","policy_version","consent_revision","captured_at","calculated_at","window_start","window_end","input_snapshot","source_snapshot","previous_state_type","previous_state_payload","revision","outcome","finished_at","evaluation_id")
 val statements=listOf(
 """CREATE TABLE risk_alert_attempt (
 capture_key TEXT NOT NULL PRIMARY KEY,owner_id INTEGER NOT NULL,vineyard_id INTEGER NOT NULL,block_id INTEGER NOT NULL,disease_id INTEGER NOT NULL,
 model_type TEXT NOT NULL,model_version TEXT NOT NULL,policy_version TEXT NOT NULL,consent_revision INTEGER NOT NULL CHECK(consent_revision>0),
 captured_at INTEGER NOT NULL CHECK(captured_at>=0),calculated_at INTEGER NOT NULL CHECK(calculated_at>=0 AND calculated_at<=captured_at),
 window_start INTEGER NOT NULL CHECK(window_start>=0),window_end INTEGER NOT NULL CHECK(window_end>window_start AND window_end<=calculated_at),
 input_snapshot TEXT NOT NULL,source_snapshot TEXT NOT NULL,previous_state_type TEXT,previous_state_payload TEXT,
 revision INTEGER NOT NULL,outcome TEXT NOT NULL,finished_at INTEGER,evaluation_id INTEGER,
 CHECK((previous_state_type IS NULL)=(previous_state_payload IS NULL)),
 CHECK((outcome='CAPTURED' AND revision=1 AND finished_at IS NULL AND evaluation_id IS NULL) OR
 (outcome IN ('COMMITTED','INVALIDATED','INTERRUPTED') AND revision=2 AND finished_at IS NOT NULL AND finished_at>=captured_at AND (outcome='COMMITTED' OR evaluation_id IS NULL))),
 FOREIGN KEY(owner_id) REFERENCES user(user_id) ON DELETE CASCADE,
 FOREIGN KEY(vineyard_id) REFERENCES vineyard(vineyard_id) ON DELETE CASCADE,
 FOREIGN KEY(block_id) REFERENCES block(block_id) ON DELETE CASCADE,
 FOREIGN KEY(disease_id) REFERENCES disease(disease_id) ON DELETE CASCADE,
 FOREIGN KEY(evaluation_id) REFERENCES disease_risk_evaluation(evaluation_id) ON DELETE SET NULL)""",
 "CREATE INDEX index_risk_attempt_owner ON risk_alert_attempt(owner_id,vineyard_id)",
 "CREATE INDEX index_risk_attempt_vineyard ON risk_alert_attempt(vineyard_id)",
 "CREATE INDEX index_risk_attempt_block ON risk_alert_attempt(block_id)",
 "CREATE INDEX index_risk_attempt_disease ON risk_alert_attempt(disease_id)",
 "CREATE INDEX index_risk_attempt_evaluation ON risk_alert_attempt(evaluation_id)")
}

package com.rncoding.testvineshield.core.data.disease_risk.alerts

internal enum class RiskInputFailureKind { WEATHER_UNAVAILABLE,STAGE_UNAVAILABLE,SOIL_UNAVAILABLE,CONFIGURATION_MISSING,MONITORING_DISABLED,VINEYARD_UNAVAILABLE,TIME_ZONE_INVALID,INPUT_FAILURE,STATE_INVALID,STATE_INCOMPATIBLE }
internal object RiskInputFailureSchema {
 val columns=listOf("failure_key","owner_id","vineyard_id","block_id","disease_id","model_type","model_version","policy_version","calculated_at","recorded_at","reason","window_start","window_end","source_snapshot","previous_state_type","previous_state_payload","actor_id","effect")
 val statements=listOf(
 """CREATE TABLE risk_input_failure (
 failure_key TEXT NOT NULL PRIMARY KEY,owner_id INTEGER NOT NULL,vineyard_id INTEGER NOT NULL,block_id INTEGER NOT NULL,disease_id INTEGER NOT NULL,
 model_type TEXT NOT NULL,model_version TEXT NOT NULL,policy_version TEXT NOT NULL,
 calculated_at INTEGER NOT NULL CHECK(calculated_at>=0),recorded_at INTEGER NOT NULL CHECK(recorded_at>=calculated_at),
 reason TEXT NOT NULL CHECK(reason IN ('WEATHER_UNAVAILABLE','STAGE_UNAVAILABLE','SOIL_UNAVAILABLE','CONFIGURATION_MISSING','MONITORING_DISABLED','VINEYARD_UNAVAILABLE','TIME_ZONE_INVALID','INPUT_FAILURE','STATE_INVALID','STATE_INCOMPATIBLE')),
 window_start INTEGER,window_end INTEGER,source_snapshot TEXT NOT NULL,previous_state_type TEXT,previous_state_payload TEXT,
 actor_id INTEGER NOT NULL CHECK(actor_id=owner_id),effect TEXT NOT NULL CHECK(effect IN ('PROTECTED','STALE_SOURCE','STALE_CURSOR')),
 CHECK((window_start IS NULL AND window_end IS NULL) OR (window_start IS NOT NULL AND window_end IS NOT NULL AND window_start>=0 AND window_end>window_start AND window_end<=calculated_at)),
 CHECK((previous_state_type IS NULL)=(previous_state_payload IS NULL)),
 FOREIGN KEY(owner_id) REFERENCES user(user_id) ON DELETE CASCADE,
 FOREIGN KEY(actor_id) REFERENCES user(user_id) ON DELETE CASCADE,
 FOREIGN KEY(vineyard_id) REFERENCES vineyard(vineyard_id) ON DELETE CASCADE,
 FOREIGN KEY(block_id) REFERENCES block(block_id) ON DELETE CASCADE,
 FOREIGN KEY(disease_id) REFERENCES disease(disease_id) ON DELETE CASCADE)""",
 "CREATE INDEX index_risk_failure_owner ON risk_input_failure(owner_id,vineyard_id)",
 "CREATE INDEX index_risk_failure_vineyard ON risk_input_failure(vineyard_id)",
 "CREATE INDEX index_risk_failure_block ON risk_input_failure(block_id)",
 "CREATE INDEX index_risk_failure_disease ON risk_input_failure(disease_id)",
 "CREATE INDEX index_risk_failure_actor ON risk_input_failure(actor_id)")
}

package com.rncoding.testvineshield.core.data.disease_risk.alerts

/** Compiled schema16 journal DDL shared by the guarded upgrade and Room migration. */
internal object RiskAlertJournalSchema {
    val statements = listOf(
        """CREATE TABLE risk_alert_stream (
            stream_key TEXT NOT NULL PRIMARY KEY, owner_id INTEGER NOT NULL,
            vineyard_id INTEGER NOT NULL, block_id INTEGER NOT NULL, disease_id INTEGER NOT NULL,
            revision INTEGER NOT NULL, assessment_key TEXT NOT NULL, payload TEXT NOT NULL,
            FOREIGN KEY(vineyard_id) REFERENCES vineyard(vineyard_id) ON DELETE CASCADE,
            FOREIGN KEY(block_id) REFERENCES block(block_id) ON DELETE CASCADE,
            FOREIGN KEY(disease_id) REFERENCES disease(disease_id) ON DELETE CASCADE
        )""",
        "CREATE INDEX index_risk_alert_stream_owner ON risk_alert_stream(owner_id)",
        "CREATE INDEX index_risk_alert_stream_vineyard ON risk_alert_stream(vineyard_id)",
        "CREATE INDEX index_risk_alert_stream_block ON risk_alert_stream(block_id)",
        "CREATE INDEX index_risk_alert_stream_disease ON risk_alert_stream(disease_id)",
        """CREATE TABLE risk_alert_receipt (
            stream_key TEXT NOT NULL, assessment_key TEXT NOT NULL, evidence_key TEXT NOT NULL,
            input_fingerprint TEXT NOT NULL, window_start INTEGER NOT NULL, window_end INTEGER NOT NULL,
            assessment_payload TEXT NOT NULL, input_snapshot TEXT NOT NULL, evaluation_id INTEGER,
            PRIMARY KEY(stream_key,assessment_key),
            FOREIGN KEY(evaluation_id) REFERENCES disease_risk_evaluation(evaluation_id) ON DELETE SET NULL,
            FOREIGN KEY(stream_key) REFERENCES risk_alert_stream(stream_key) ON DELETE CASCADE
        )""",
        "CREATE INDEX index_risk_alert_receipt_evaluation ON risk_alert_receipt(evaluation_id)",
        """CREATE TABLE risk_alert_episode (
            stream_key TEXT NOT NULL, episode_no INTEGER NOT NULL,
            revision INTEGER NOT NULL, status TEXT NOT NULL,
            payload TEXT NOT NULL, PRIMARY KEY(stream_key,episode_no),
            FOREIGN KEY(stream_key) REFERENCES risk_alert_stream(stream_key) ON DELETE CASCADE
        )""",
        """CREATE TABLE risk_alert_audit (
            audit_id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, stream_key TEXT NOT NULL,
            actor_id INTEGER NOT NULL, acted_at INTEGER NOT NULL, action TEXT NOT NULL,
            assessment_key TEXT NOT NULL, stream_revision INTEGER NOT NULL,
            FOREIGN KEY(stream_key) REFERENCES risk_alert_stream(stream_key) ON DELETE CASCADE
        )""",
        "CREATE INDEX index_risk_alert_audit_stream ON risk_alert_audit(stream_key)"
    )
}

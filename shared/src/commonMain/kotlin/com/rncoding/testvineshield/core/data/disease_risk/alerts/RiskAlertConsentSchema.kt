package com.rncoding.testvineshield.core.data.disease_risk.alerts

/** Proposed next-schema DDL; not registered with live Room/protected upgrades in this slice. */
internal object RiskAlertConsentSchema {
    val statements = listOf(
        """CREATE TABLE risk_alert_consent (
            owner_id INTEGER NOT NULL, vineyard_id INTEGER NOT NULL, block_id INTEGER NOT NULL,
            disease_id INTEGER NOT NULL, model_type TEXT NOT NULL,
            revision INTEGER NOT NULL CHECK(revision>0), enabled INTEGER NOT NULL CHECK(enabled IN (0,1)),
            monitoring_start_date TEXT NOT NULL, model_version TEXT NOT NULL, policy_version TEXT NOT NULL,
            updated_by INTEGER, updated_at INTEGER NOT NULL CHECK(updated_at>=0), last_action TEXT NOT NULL,
            PRIMARY KEY(owner_id,vineyard_id,block_id,disease_id,model_type),
            FOREIGN KEY(owner_id) REFERENCES user(user_id) ON DELETE CASCADE,
            FOREIGN KEY(vineyard_id,block_id,disease_id,model_type) REFERENCES disease_risk_monitoring_configuration(vineyard_id,block_id,disease_id,model_type) ON DELETE CASCADE
        )""",
        "CREATE INDEX index_risk_alert_consent_scope ON risk_alert_consent(vineyard_id,block_id,disease_id,model_type)",
        """CREATE TABLE risk_alert_consent_audit (
            owner_id INTEGER NOT NULL, vineyard_id INTEGER NOT NULL, block_id INTEGER NOT NULL,
            disease_id INTEGER NOT NULL, model_type TEXT NOT NULL, revision INTEGER NOT NULL CHECK(revision>0),
            enabled INTEGER NOT NULL CHECK(enabled IN (0,1)), monitoring_start_date TEXT NOT NULL,
            model_version TEXT NOT NULL, policy_version TEXT NOT NULL,
            actor_id INTEGER, acted_at INTEGER NOT NULL CHECK(acted_at>=0), action TEXT NOT NULL,
            PRIMARY KEY(owner_id,vineyard_id,block_id,disease_id,model_type,revision),
            FOREIGN KEY(owner_id,vineyard_id,block_id,disease_id,model_type) REFERENCES risk_alert_consent(owner_id,vineyard_id,block_id,disease_id,model_type) ON DELETE CASCADE
        )"""
    )
}

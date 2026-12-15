package com.rncoding.testvineshield.core.data.disease_risk.alerts

/** Historical imports are separate from live cursors. No User FK: actor/owner IDs belong to origin. */
internal object RiskAlertHistoryArchiveSchema {
    val statements = listOf(
        """CREATE TABLE risk_alert_archive (
            archive_id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            vineyard_id INTEGER NOT NULL, block_id INTEGER NOT NULL, disease_id INTEGER NOT NULL,
            source_owner_id INTEGER NOT NULL, source_stream_key TEXT NOT NULL,
            captured_at INTEGER NOT NULL, journal_payload TEXT NOT NULL,
            FOREIGN KEY(vineyard_id) REFERENCES vineyard(vineyard_id) ON DELETE CASCADE,
            FOREIGN KEY(block_id) REFERENCES block(block_id) ON DELETE CASCADE,
            FOREIGN KEY(disease_id) REFERENCES disease(disease_id) ON DELETE CASCADE
        )""",
        "CREATE INDEX index_risk_alert_archive_vineyard ON risk_alert_archive(vineyard_id)",
        "CREATE INDEX index_risk_alert_archive_block ON risk_alert_archive(block_id)",
        "CREATE INDEX index_risk_alert_archive_disease ON risk_alert_archive(disease_id)"
    )
}

package com.rncoding.testvineshield.core.data.disease_risk.alerts

/** Schema17 revocation hooks, installed on fresh creation and ordinary/protected upgrades. */
internal object RiskAlertConsentRevocationSchema {
    private const val now = "CAST(strftime('%s','now') AS INTEGER)*1000"
    private fun revoke(name: String, on: String, whenChanged: String, where: String, action: String) =
        """CREATE TRIGGER $name AFTER $on WHEN $whenChanged BEGIN
            UPDATE risk_alert_consent SET revision=revision+1,enabled=0,updated_by=NULL,
                updated_at=$now,last_action='$action' WHERE enabled=1 AND ($where);
        END"""
    val statements = listOf(
        """CREATE TRIGGER risk_alert_consent_system_audit AFTER UPDATE ON risk_alert_consent
            WHEN NEW.last_action<>'USER_DECISION' BEGIN
            SELECT CASE WHEN NEW.enabled<>0 OR NEW.updated_by IS NOT NULL OR typeof(NEW.revision)<>'integer'
                OR NEW.revision<>OLD.revision+1 OR NEW.last_action NOT IN ('MONITORING_CHANGED','VINEYARD_CHANGED','MODEL_CHANGED','CATALOGUE_CHANGED')
                THEN RAISE(ABORT,'Invalid automatic consent revocation') END;
            INSERT INTO risk_alert_consent_audit(owner_id,vineyard_id,block_id,disease_id,model_type,revision,
                enabled,monitoring_start_date,model_version,policy_version,actor_id,acted_at,action)
                VALUES(NEW.owner_id,NEW.vineyard_id,NEW.block_id,NEW.disease_id,NEW.model_type,NEW.revision,
                    NEW.enabled,NEW.monitoring_start_date,NEW.model_version,NEW.policy_version,NULL,NEW.updated_at,NEW.last_action);
        END""",
        revoke("risk_alert_consent_monitoring_change", "UPDATE OF enabled,monitoring_start_date ON disease_risk_monitoring_configuration",
            "OLD.enabled IS NOT NEW.enabled OR OLD.monitoring_start_date IS NOT NEW.monitoring_start_date",
            "vineyard_id=OLD.vineyard_id AND block_id=OLD.block_id AND disease_id=OLD.disease_id AND model_type=OLD.model_type", "MONITORING_CHANGED"),
        revoke("risk_alert_consent_vineyard_change", "UPDATE OF user_id,latitude,longitude,time_zone,elevation ON vineyard",
            "OLD.user_id IS NOT NEW.user_id OR OLD.latitude IS NOT NEW.latitude OR OLD.longitude IS NOT NEW.longitude OR OLD.time_zone IS NOT NEW.time_zone OR OLD.elevation IS NOT NEW.elevation",
            "vineyard_id=OLD.vineyard_id", "VINEYARD_CHANGED"),
        revoke("risk_alert_consent_block_change", "UPDATE OF vineyard_id ON block", "OLD.vineyard_id IS NOT NEW.vineyard_id",
            "block_id=OLD.block_id", "VINEYARD_CHANGED"),
        revoke("risk_alert_consent_disease_change", "UPDATE OF code,is_predefined,workspace_id ON disease",
            "OLD.code IS NOT NEW.code OR OLD.is_predefined IS NOT NEW.is_predefined OR OLD.workspace_id IS NOT NEW.workspace_id",
            "disease_id=OLD.disease_id", "CATALOGUE_CHANGED"),
        revoke("risk_alert_consent_workspace_change", "UPDATE OF owner_user_id ON workspace", "OLD.owner_user_id IS NOT NEW.owner_user_id",
            "disease_id IN (SELECT disease_id FROM disease WHERE workspace_id=OLD.workspace_id)", "CATALOGUE_CHANGED"),
        revoke("risk_alert_consent_state_update", "UPDATE OF model_version ON disease_risk_model_state", "OLD.model_version IS NOT NEW.model_version",
            "vineyard_id=NEW.vineyard_id AND block_id=NEW.block_id AND disease_id=NEW.disease_id AND model_type=NEW.model_type AND model_version IS NOT NEW.model_version", "MODEL_CHANGED"),
        revoke("risk_alert_consent_state_insert", "INSERT ON disease_risk_model_state", "1",
            "vineyard_id=NEW.vineyard_id AND block_id=NEW.block_id AND disease_id=NEW.disease_id AND model_type=NEW.model_type AND model_version IS NOT NEW.model_version", "MODEL_CHANGED")
    )
    val names = statements.map { it.substringAfter("CREATE TRIGGER ").substringBefore(' ') }.toSet()
}

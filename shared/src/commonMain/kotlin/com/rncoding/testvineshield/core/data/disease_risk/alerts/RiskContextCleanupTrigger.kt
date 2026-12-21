package com.rncoding.testvineshield.core.data.disease_risk.alerts

/** Qualified replacement candidate only: NOT registered in migrations, callbacks or live edit paths.
 * Installation requires coordinated Room/protected-startup canonical metadata migration. The caller
 * must retain one writer through replacement; these are trusted compiled statements, never input SQL.
 * This preserves history references; it does not authorize an edit or invalidate generated claims.
 */
internal object RiskContextCleanupTrigger {
 const val name="weather_source_change"
 val createStatement="""CREATE TRIGGER weather_source_change AFTER UPDATE OF latitude,longitude,time_zone,user_id ON vineyard
 WHEN OLD.latitude IS NOT NEW.latitude OR OLD.longitude IS NOT NEW.longitude OR OLD.time_zone IS NOT NEW.time_zone OR OLD.user_id IS NOT NEW.user_id
 BEGIN
 UPDATE weather_source SET generation=lower(hex(randomblob(16))) WHERE vineyard_id=NEW.vineyard_id;
 DELETE FROM disease_risk_model_state WHERE vineyard_id=NEW.vineyard_id;
 DELETE FROM disease_risk_evaluation WHERE vineyard_id=NEW.vineyard_id AND evaluation_id NOT IN (
 SELECT evaluation_id FROM risk_alert_receipt WHERE evaluation_id IS NOT NULL
 UNION SELECT evaluation_id FROM risk_alert_attempt WHERE evaluation_id IS NOT NULL);
 DELETE FROM weather_calculation WHERE vineyard_id=NEW.vineyard_id;
 UPDATE disease_alert SET alert_status='invalidated' WHERE vineyard_id=NEW.vineyard_id AND alert_status='active';
 END""".trimIndent()
 // Deliberately fail if the expected old trigger is absent; the future installer must prove its source.
 val replacementStatements=listOf("DROP TRIGGER weather_source_change",createStatement)
}

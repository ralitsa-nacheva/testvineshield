"""Schema17 declaration/SQL parity plus live-binding checks. Not generated Room/device execution."""
from pathlib import Path
import re, sqlite3, unittest
ROOT=Path(__file__).resolve().parents[1]
CORE=ROOT/'shared/src/commonMain/kotlin/com/rncoding/testvineshield/core'
def text(path):return (CORE/path).read_text(encoding='utf-8')
class Contracts(unittest.TestCase):
 def test_room_declarations_match_actual_consent_sql(self):
  source=text('data/disease_risk/alerts/RiskAlertConsentSchema.kt')
  ddl=re.findall(r'"""(CREATE TABLE.*?)"""|"(CREATE INDEX[^"\n]+)"',source,re.S)
  with sqlite3.connect(':memory:') as db:
   for pair in ddl:db.execute(next(x for x in pair if x))
   for table,entity in [('risk_alert_consent','RiskAlertConsentEntity'),('risk_alert_consent_audit','RiskAlertConsentAuditEntity')]:
    declaration=text('data/local/database/entities/'+entity+'.kt')
    fields=re.findall(r'@ColumnInfo\(name="([^"]+)"\) val \w+: (Long\??|String)',declaration)
    actual=db.execute('PRAGMA table_info('+table+')').fetchall()
    self.assertEqual([(n,'TEXT' if t=='String' else 'INTEGER',0 if '?' in t else 1) for n,t in fields],[(r[1],r[2],r[3]) for r in actual])
    pk=re.search(r'primaryKeys=\[(.*?)\]',declaration)[1]
    self.assertEqual(re.findall(r'"([^"]+)"',pk),[r[1] for r in sorted(actual,key=lambda r:r[5]) if r[5]])
    self.assertTrue(db.execute('PRAGMA foreign_key_list('+table+')').fetchall())
   self.assertEqual(['vineyard_id','block_id','disease_id','model_type'],[r[2] for r in db.execute('PRAGMA index_info(index_risk_alert_consent_scope)')])
 def test_room_and_protected_paths_target_same_schema(self):
  self.assertIn('version = 20)',text('data/local/database/VineshieldDatabase.kt'))
  builder=text('data/local/database/buildVineshieldDatabase.kt')
  self.assertIn('MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20)',builder)
  self.assertIn('.addCallback(RISK_CONSENT_CALLBACK)',builder)
  backend=text('data/database_protection/SealiteProtectionBackend.kt')
  self.assertIn('SQLiteContextCleanupSchemaUpgrade().upgrade(c,target)',backend)
  self.assertNotIn('SQLiteAlertJournalUpgrade().upgrade',backend)
  self.assertIn('expected,candidate,20',backend)
 def test_context_cleanup_is_versioned_and_creation_ordered(self):
  builder=text('data/local/database/buildVineshieldDatabase.kt')
  self.assertLess(builder.index('.addCallback(WEATHER_SOURCE_CALLBACK)'),builder.index('.addCallback(CONTEXT_CLEANUP_CALLBACK)'))
  migration=text('data/local/database/migrations/Migration19To20.kt')
  self.assertIn('Migration(19,20)',migration)
  self.assertIn('RiskContextCleanupTrigger.legacyCreateStatement',migration)
  upgrade=text('data/database_protection/SQLiteContextCleanupSchemaUpgrade.kt')
  self.assertIn('legacyContextTriggers(canonical)',upgrade)
  self.assertIn('PRAGMA user_version=20',upgrade)
  self.assertIn('sourceSchemaSnapshot(connection) == canonical',upgrade)
 def test_portable_consent_is_history_only(self):
  policy=text('data/backup/BackupTablePolicy.kt')
  excluded=re.search(r'val excluded = setOf\((.*?)\)',policy)[1]
  self.assertTrue(all('"'+n+'"' in excluded for n in ['risk_alert_consent','risk_alert_consent_audit']))
  self.assertNotIn('"risk_alert_consent"',text('data/backup/BackupImportFields.kt'))
  self.assertIn('payloadVersion = 7',text('data/backup/BackupSnapshotRepositoryImpl.kt'))
  self.assertIn('captureRiskConsentHistory(',text('data/backup/BackupAlertHistoryCapture.kt'))
  self.assertIn('snapshot.payloadVersion == 4 && snapshot.sourceRoomVersion == 16 -> LegacyBackupTablePolicyV4.tables',text('data/backup/BackupSnapshotValidation.kt'))
  self.assertIn('snapshot.payloadVersion == 5 && snapshot.sourceRoomVersion == 17 -> LegacyBackupTablePolicyV5.tables',text('data/backup/BackupSnapshotValidation.kt'))
  self.assertIn('InertRiskHistoryCodec.validate',text('data/backup/BackupImportValidation.kt'))
 def test_attempt_declaration_matches_compiled_sql(self):
  source=text('data/disease_risk/alerts/RiskAlertAttemptSchema.kt')
  ddl=re.findall(r'"""(CREATE TABLE.*?)"""|"(CREATE INDEX[^"\n]+)"',source,re.S)
  with sqlite3.connect(':memory:') as db:
   for pair in ddl:db.execute(next(x for x in pair if x))
   declaration=text('data/local/database/entities/RiskAlertAttemptEntity.kt')
   fields=re.findall(r'@ColumnInfo\(name="([^"]+)"\) val \w+: (Long\??|String\??)',declaration)
   actual=db.execute('PRAGMA table_info(risk_alert_attempt)').fetchall()
   self.assertEqual([(n,'TEXT' if t.rstrip('?')=='String' else 'INTEGER',0 if '?' in t else 1) for n,t in fields],[(r[1],r[2],r[3]) for r in actual])
   self.assertEqual(['capture_key'],[r[1] for r in actual if r[5]])
   self.assertEqual(5,len(db.execute('PRAGMA foreign_key_list(risk_alert_attempt)').fetchall()))
  self.assertIn('.addCallback(RISK_ATTEMPT_CALLBACK)',text('data/local/database/buildVineshieldDatabase.kt'))
  self.assertIn('snapshot.payloadVersion == 6 && snapshot.sourceRoomVersion == 18 -> LegacyBackupTablePolicyV6.tables',text('data/backup/BackupSnapshotValidation.kt'))
 def test_failure_entity_matches_compiled_sql(self):
  source=text('data/disease_risk/alerts/RiskInputFailureSchema.kt')
  ddl=re.findall(r'"""(CREATE TABLE.*?)"""|"(CREATE INDEX[^"\n]+)"',source,re.S)
  with sqlite3.connect(':memory:') as db:
   for pair in ddl:db.execute(next(x for x in pair if x))
   declaration=text('data/local/database/entities/RiskInputFailureEntity.kt')
   fields=re.findall(r'@ColumnInfo\(name="([^"]+)"\) val \w+: (Long\??|String\??)',declaration)
   actual=db.execute('PRAGMA table_info(risk_input_failure)').fetchall()
   self.assertEqual([(n,'TEXT' if t.rstrip('?')=='String' else 'INTEGER',0 if '?' in t else 1) for n,t in fields],[(r[1],r[2],r[3]) for r in actual])
   self.assertEqual(5,len(db.execute('PRAGMA foreign_key_list(risk_input_failure)').fetchall()))
   self.assertEqual(5,len([x for x in db.execute('PRAGMA index_list(risk_input_failure)') if x[3]=='c']))
  self.assertIn('.addCallback(RISK_FAILURE_CALLBACK)',text('data/local/database/buildVineshieldDatabase.kt'))
  self.assertIn('snapshot.payloadVersion == 7 && snapshot.sourceRoomVersion in 19..20 -> BackupTablePolicy.tables',text('data/backup/BackupSnapshotValidation.kt'))
if __name__=='__main__':unittest.main(verbosity=2)

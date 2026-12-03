from pathlib import Path
import re,sqlite3,unittest
ROOT=Path(__file__).resolve().parents[1]
CORE=ROOT/'shared/src/commonMain/kotlin/com/rncoding/testvineshield/core'
SOURCE=(CORE/'data/local/database/daos/DiseaseOccurrenceDao.kt').read_text()
def migration():
 s=(CORE/'data/local/database/migrations/Migration14To15.kt').read_text()
 return [a or b for a,b in re.findall(r'connection.execSQL\((?:"""(.*?)"""\.trimIndent\(\)|"([^"\n]*)")\)',s,re.S)]
def query(name):
 for m in re.finditer(r'@Query\((?:"""(.*?)"""|"([^"\n]*)")\)\s*(?:suspend )?fun (\w+)',SOURCE,re.S):
  if m[3]==name:
   sql=m[1] or m[2]
   if '$REFERENCE_SYMPTOM_MATCH' in sql:
    match=re.search(r'private const val REFERENCE_SYMPTOM_MATCH = """(.*?)"""',SOURCE,re.S)[1]
    codes={}
    for path in [CORE/'domain/disease_risk/DiseaseCatalogueCodes.kt',CORE/'domain/datamodels/ReferenceSymptom.kt']:
     for key,val in re.findall(r'const val (\w+)\s*=\s*"([^"]+)"',path.read_text()):codes[key]=val
    codes['LEAF_OIL_SPOT']='downy_mildew_oil_spot'
    match=re.sub(r'\$\{\w+\.(\w+)\}',lambda x:codes[x[1]],match)
    sql=sql.replace('$REFERENCE_SYMPTOM_MATCH',match)
   return sql
 raise AssertionError(name)
def setup():
 d=sqlite3.connect(':memory:');d.execute('PRAGMA foreign_keys=ON')
 d.executescript('''
 CREATE TABLE user(user_id INTEGER PRIMARY KEY);INSERT INTO user VALUES(1),(2);
 CREATE TABLE workspace(workspace_id INTEGER PRIMARY KEY,owner_user_id INTEGER);INSERT INTO workspace VALUES(1,1),(2,2);
 CREATE TABLE vineyard(vineyard_id INTEGER PRIMARY KEY,user_id INTEGER);INSERT INTO vineyard VALUES(10,1),(11,2);
 CREATE TABLE block(block_id INTEGER PRIMARY KEY,vineyard_id INTEGER);INSERT INTO block VALUES(20,10),(21,11);
 CREATE TABLE disease(disease_id INTEGER PRIMARY KEY,name TEXT,code TEXT,is_predefined INTEGER,workspace_id INTEGER);
 INSERT INTO disease VALUES(30,'Built-in','grape_downy_mildew',1,NULL),(31,'Owned',NULL,0,1),(32,'Other',NULL,0,2),(33,'Unknown',NULL,0,NULL);
 CREATE TABLE symptom(symptom_id INTEGER PRIMARY KEY,name TEXT,code TEXT,is_predefined INTEGER,workspace_id INTEGER);
 INSERT INTO symptom VALUES(40,'Reference','downy_mildew_oil_spot',1,NULL),(41,'Owned sign',NULL,0,1),(42,'Other sign',NULL,0,2);
 CREATE TABLE disease_symptom_cross_ref(disease_id INTEGER,symptom_id INTEGER);INSERT INTO disease_symptom_cross_ref VALUES(31,41);
 CREATE TABLE disease_occurrence(occurrence_id INTEGER PRIMARY KEY,disease_id INTEGER,vineyard_id INTEGER,block_id INTEGER,observed_at TEXT,severity INTEGER,status TEXT,notes TEXT,cured_at TEXT,updated_at INTEGER);
 INSERT INTO disease_occurrence VALUES(50,30,10,20,'2026-01-01',10,'active',NULL,NULL,100),(51,31,10,20,'2026-01-01',20,'active',NULL,NULL,100);
 CREATE TABLE occurrence_symptom_cross_ref(occurrence_id INTEGER NOT NULL,symptom_id INTEGER NOT NULL,observed_at TEXT NOT NULL,severity TEXT NOT NULL,notes TEXT NOT NULL,
 PRIMARY KEY(occurrence_id,symptom_id),FOREIGN KEY(occurrence_id) REFERENCES disease_occurrence(occurrence_id) ON DELETE CASCADE,FOREIGN KEY(symptom_id) REFERENCES symptom(symptom_id) ON DELETE RESTRICT);
 CREATE INDEX index_occurrence_symptom_cross_ref_symptom_id ON occurrence_symptom_cross_ref(symptom_id);
 CREATE INDEX index_occurrence_symptom_cross_ref_occurrence_id_observed_at ON occurrence_symptom_cross_ref(occurrence_id,observed_at);
 INSERT INTO occurrence_symptom_cross_ref VALUES(50,40,'2026-01-02','','original');
 CREATE TABLE activity(activity_id INTEGER PRIMARY KEY,block_id INTEGER,vineyard_id INTEGER,activity_type TEXT,activity_description TEXT,status TEXT,completed_at TEXT);
 INSERT INTO activity VALUES(60,20,10,'spray','recorded treatment','completed','2026-01-03');
 CREATE TABLE OccurrenceActivityCrossRef(occurrence_id INTEGER,activity_id INTEGER,applied_at TEXT,created_at TEXT,notes TEXT);
 PRAGMA user_version=14;''');d.commit();return d
class Checks(unittest.TestCase):
 def setUp(self):self.d=setup()
 def tearDown(self):self.d.close()
 def migrate(self):
  for sql in migration():self.d.execute(sql)
  self.d.execute('PRAGMA user_version=15');self.d.commit()
 def test_migration_preserves_old_row_and_supports_distinct_dates(self):
  before=self.d.execute('SELECT * FROM occurrence_symptom_cross_ref').fetchall();self.migrate()
  self.assertEqual(before,self.d.execute('SELECT * FROM occurrence_symptom_cross_ref').fetchall())
  self.d.execute("INSERT INTO occurrence_symptom_cross_ref VALUES(50,40,'2026-01-03','','later')")
  with self.assertRaises(sqlite3.IntegrityError):self.d.execute("INSERT INTO occurrence_symptom_cross_ref VALUES(50,40,'2026-01-03','','duplicate')")
  self.assertEqual([],self.d.execute('PRAGMA foreign_key_check').fetchall())
 def test_failed_migration_rolls_back_table_and_version(self):
  self.d.execute('BEGIN')
  for sql in migration():self.d.execute(sql)
  self.d.rollback()
  self.assertEqual((14,),self.d.execute('PRAGMA user_version').fetchone())
  self.assertEqual((1,),self.d.execute('SELECT count(*) FROM occurrence_symptom_cross_ref').fetchone())
  pk=[r[1] for r in self.d.execute('PRAGMA table_info(occurrence_symptom_cross_ref)') if r[5]]
  self.assertEqual(['occurrence_id','symptom_id'],pk)
 def test_owned_catalogue_visibility_and_unknown_owner_denial(self):
  for did,owner,expected in [(30,1,1),(31,1,1),(31,2,0),(32,1,0),(33,1,0)]:
   self.assertEqual((expected,),self.d.execute(query('isAvailableObservationDisease'),dict(ownerId=owner,diseaseId=did)).fetchone())
  rows=self.d.execute(query('observeOwnedBlockOccurrences'),dict(ownerId=1,vineyardId=10,blockId=20)).fetchall()
  self.assertEqual({50,51},{row[0] for row in rows})
  self.assertEqual([],self.d.execute(query('observeOwnedBlockOccurrences'),dict(ownerId=2,vineyardId=10,blockId=20)).fetchall())
 def test_reference_repeat_guard_is_date_specific(self):
  self.migrate();params=dict(ownerId=1,vineyardId=10,blockId=20,occurrenceId=50,expectedUpdatedAt=100,observedOn='2026-01-02',diseaseCode='grape_downy_mildew',symptomCode='downy_mildew_oil_spot')
  self.assertEqual((0,),self.d.execute(query('canRecordReferenceSymptom'),params).fetchone())
  params['observedOn']='2026-01-03';self.assertEqual((1,),self.d.execute(query('canRecordReferenceSymptom'),params).fetchone())
 def test_edit_and_remove_target_only_original_date_and_notes(self):
  self.migrate();self.d.execute("INSERT INTO occurrence_symptom_cross_ref VALUES(50,40,'2026-01-03','','later')")
  args=dict(ownerId=1,vineyardId=10,blockId=20,occurrenceId=50,expectedUpdatedAt=100,symptomId=40,previousDate='2026-01-02',previousNotes='original',observedOn='2026-01-03',notes='replace')
  self.assertEqual(0,self.d.execute(query('updateOwnedReferenceSymptom'),args).rowcount)
  args['observedOn']='2026-01-04';self.assertEqual(1,self.d.execute(query('updateOwnedReferenceSymptom'),args).rowcount)
  self.assertEqual(0,self.d.execute(query('removeOwnedReferenceSymptom'),args).rowcount)
  args.update(previousDate='2026-01-04',previousNotes='replace')
  self.assertEqual(1,self.d.execute(query('removeOwnedReferenceSymptom'),args).rowcount)
  self.assertEqual([('2026-01-03','later')],self.d.execute('SELECT observed_at,notes FROM occurrence_symptom_cross_ref').fetchall())
 def test_custom_symptom_catalogue_link_and_owner_are_required(self):
  for owner,did,sid,expected in [(1,31,41,1),(2,31,41,0),(1,31,42,0),(1,30,41,0)]:
   self.assertEqual((expected,),self.d.execute(query('availableCustomSymptom'),dict(ownerId=owner,diseaseId=did,symptomId=sid)).fetchone())
 def test_custom_status_details_and_treatment_link_queries(self):
  args=dict(ownerId=1,vineyardId=10,blockId=20,occurrenceId=51,expectedUpdatedAt=100,status='resolved',curedAt='2026-01-04',updatedAt=200)
  self.assertEqual(1,self.d.execute(query('updateOwnedBlockOccurrenceStatus'),args).rowcount)
  args.update(expectedUpdatedAt=200,observedOn='2026-01-02',severity=30,notes='review',updatedAt=300)
  self.assertEqual(1,self.d.execute(query('updateOwnedBlockOccurrenceDetails'),args).rowcount)
  args.update(expectedUpdatedAt=300,activityId=60,completedOn='2026-01-03')
  self.assertEqual((1,),self.d.execute(query('canLinkCompletedActivity'),args).fetchone())
  args['ownerId']=2;self.assertEqual((0,),self.d.execute(query('canLinkCompletedActivity'),args).fetchone())
 def test_catalogue_history_remains_after_definition_link_removed(self):
  self.migrate();self.d.execute("INSERT INTO occurrence_symptom_cross_ref VALUES(51,41,'2026-01-02','','note')");self.d.execute('DELETE FROM disease_symptom_cross_ref')
  self.assertEqual([(51,41,'Owned sign','2026-01-02','note')],self.d.execute(query('observeOwnedCatalogueSymptoms'),dict(ownerId=1,vineyardId=10,blockId=20)).fetchall())
 def test_resolution_cannot_predate_a_recorded_sighting(self):
  self.migrate();self.d.execute("INSERT INTO occurrence_symptom_cross_ref VALUES(51,41,'2026-01-05','','later sighting')")
  args=dict(ownerId=1,vineyardId=10,blockId=20,occurrenceId=51,expectedUpdatedAt=100,status='resolved',curedAt='2026-01-04',updatedAt=200)
  self.assertEqual(0,self.d.execute(query('updateOwnedBlockOccurrenceStatus'),args).rowcount)
  args['curedAt']='2026-01-05';self.assertEqual(1,self.d.execute(query('updateOwnedBlockOccurrenceStatus'),args).rowcount)
if __name__=='__main__':unittest.main(verbosity=2)

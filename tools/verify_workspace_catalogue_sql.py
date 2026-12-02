from pathlib import Path
import re,sqlite3,unittest,json
ROOT=Path(__file__).resolve().parents[1]
CORE=ROOT/'shared/src/commonMain/kotlin/com/rncoding/testvineshield/core'
MIG=CORE/'data/local/database/migrations/Migration12To13.kt'
DAO=CORE/'data/local/database/daos/WorkspaceCatalogueDao.kt'

def statements():
 s=MIG.read_text();return [a or b for a,b in re.findall(r'connection.execSQL\((?:"""(.*?)"""\.trimIndent\(\)|"([^"\n]*)")\)',s,re.S)]
def query(name):
 s=DAO.read_text()
 for m in re.finditer(r'@Query\((?:"""(.*?)"""|"([^"\n]*)")\)\s*(?:suspend )?fun (\w+)',s,re.S):
  if m[3]==name:return m[1] or m[2]
 raise AssertionError(name)
def setup():
 d=sqlite3.connect(':memory:');d.execute('PRAGMA foreign_keys=ON')
 d.executescript('''CREATE TABLE user(user_id INTEGER PRIMARY KEY AUTOINCREMENT,user_email TEXT UNIQUE,pass_hash TEXT,pass_salt TEXT);
 CREATE TABLE disease(disease_id INTEGER PRIMARY KEY AUTOINCREMENT,code TEXT,name TEXT NOT NULL,description TEXT,vectors TEXT,factors TEXT,treatment_suggestion TEXT,is_predefined INTEGER NOT NULL DEFAULT 0);
 CREATE UNIQUE INDEX index_disease_code ON disease(code);
 CREATE TABLE symptom(symptom_id INTEGER PRIMARY KEY AUTOINCREMENT,code TEXT,name TEXT,plant_part TEXT,phenological_stage TEXT,notes TEXT);
 CREATE TABLE disease_occurrence(occurrence_id INTEGER PRIMARY KEY,disease_id INTEGER);
 CREATE TABLE disease_alert(alert_id INTEGER PRIMARY KEY,disease_id INTEGER);
 CREATE TABLE disease_risk_monitoring_configuration(disease_id INTEGER);
 CREATE TABLE disease_risk_evaluation(disease_id INTEGER);
 CREATE TABLE disease_risk_model_state(disease_id INTEGER);
 CREATE TABLE disease_symptom_cross_ref(disease_id INTEGER,symptom_id INTEGER);
 CREATE TABLE observed_symptom(symptom_id INTEGER);
 CREATE TABLE occurrence_symptom_cross_ref(symptom_id INTEGER);
 INSERT INTO user VALUES(1,'one','private','salt'); INSERT INTO user VALUES(2,'two','private','salt');
 INSERT INTO disease VALUES(11,'legacy','Legacy custom','description','','','',0);
 INSERT INTO symptom VALUES(12,NULL,'Legacy symptom','Leaf','leaf_development','');
 PRAGMA user_version=12;''');d.commit();return d

def migrate(d):
 for sql in statements():d.execute(sql)
 d.execute('PRAGMA user_version=13');d.commit()
def disease(d,id,scope=None,builtin=0,code=None):
 d.execute('INSERT INTO disease(disease_id,code,name,is_predefined,workspace_id) VALUES(?,?,?,?,?)',(id,code,str(id),builtin,scope))

class Checks(unittest.TestCase):
 def setUp(self):self.d=setup();migrate(self.d)
 def tearDown(self):self.d.close()
 def test_migration_preserves_legacy_without_claiming_creator(self):
  self.assertEqual(self.d.execute('SELECT name,workspace_id FROM disease WHERE disease_id=11').fetchone(),('Legacy custom',None))
  self.assertEqual(self.d.execute('SELECT workspace_id,is_predefined FROM symptom WHERE symptom_id=12').fetchone(),(None,0))
  self.assertEqual(self.d.execute('SELECT owner_user_id FROM workspace ORDER BY workspace_id').fetchall(),[(1,),(2,)])
  self.assertEqual(self.d.execute('PRAGMA foreign_key_check').fetchall(),[])
 def test_registration_creates_new_workspace_atomically(self):
  self.d.execute("INSERT INTO user(user_email) VALUES('three')")
  self.assertEqual(self.d.execute('SELECT owner_user_id FROM workspace ORDER BY workspace_id').fetchall(),[(1,),(2,),(3,)])
 def test_account_delete_preserves_scope_and_cannot_reassign_it(self):
  disease(self.d,20,1)
  self.d.execute('DELETE FROM user WHERE user_id=1')
  self.assertEqual(self.d.execute('SELECT owner_user_id FROM workspace WHERE workspace_id=1').fetchone(),(None,))
  self.assertEqual(self.d.execute('SELECT workspace_id FROM disease WHERE disease_id=20').fetchone(),(1,))
 def test_read_and_write_are_workspace_scoped(self):
  disease(self.d,20,1);disease(self.d,21,2);disease(self.d,22,None,1,'builtin')
  rows=self.d.execute(query('observeDiseases'),{'ownerId':1}).fetchall()
  self.assertEqual({row[0] for row in rows},{20,22})
  self.assertEqual(self.d.execute(query('deleteDisease'),{'ownerId':2,'id':20}).rowcount,0)
  self.assertEqual(self.d.execute(query('deleteDisease'),{'ownerId':1,'id':20}).rowcount,1)
 def test_codes_are_unique_within_workspace(self):
  disease(self.d,20,1,code='local');disease(self.d,21,2,code='local')
  with self.assertRaises(sqlite3.IntegrityError):disease(self.d,23,1,code='local')
 def test_builtins_and_scope_cannot_be_changed(self):
  disease(self.d,20,None,1,'builtin')
  for sql in ["UPDATE disease SET name='changed' WHERE disease_id=20",'DELETE FROM disease WHERE disease_id=20']:
   with self.assertRaises(sqlite3.IntegrityError):self.d.execute(sql)
  disease(self.d,21,1)
  with self.assertRaises(sqlite3.IntegrityError):self.d.execute('UPDATE disease SET workspace_id=2 WHERE disease_id=21')
 def test_every_disease_reference_blocks_delete(self):
  for number,table in enumerate(['disease_occurrence','disease_alert','disease_risk_monitoring_configuration','disease_risk_evaluation','disease_risk_model_state','disease_symptom_cross_ref']):
   ident=30+number;disease(self.d,ident,1)
   self.d.execute(f'INSERT INTO {table}(disease_id) VALUES(?)',(ident,))
   self.assertEqual(self.d.execute(query('deleteDisease'),{'ownerId':1,'id':ident}).rowcount,0)
   self.assertEqual(self.d.execute(query('isDiseaseReferenced'),{'id':ident}).fetchone(),(1,))
 def test_symptom_scope_and_reference_guards(self):
  self.d.execute("INSERT INTO symptom(symptom_id,name,workspace_id) VALUES(20,'private',1)")
  self.assertEqual(self.d.execute(query('deleteSymptom'),{'ownerId':2,'id':20}).rowcount,0)
  for table in ['observed_symptom','occurrence_symptom_cross_ref','disease_symptom_cross_ref']:
   self.d.execute(f'INSERT INTO {table}(symptom_id) VALUES(20)')
   self.assertEqual(self.d.execute(query('deleteSymptom'),{'ownerId':1,'id':20}).rowcount,0)
   self.d.execute(f'DELETE FROM {table}')
  self.assertEqual(self.d.execute(query('deleteSymptom'),{'ownerId':1,'id':20}).rowcount,1)
 def test_scope_and_builtin_symptom_protection(self):
  self.d.execute("INSERT INTO symptom(symptom_id,name,is_predefined) VALUES(20,'reference',1)")
  with self.assertRaises(sqlite3.IntegrityError):self.d.execute('DELETE FROM symptom WHERE symptom_id=20')
  with self.assertRaises(sqlite3.IntegrityError):self.d.execute("UPDATE symptom SET notes='changed' WHERE symptom_id=20")
 def test_failed_migration_rolls_back_schema_and_data(self):
  d=setup()
  try:
   before=d.execute('SELECT * FROM disease').fetchall();d.execute('BEGIN')
   try:
    for sql in statements():d.execute(sql)
    raise RuntimeError('injected')
   except RuntimeError:d.rollback()
   self.assertEqual(d.execute('PRAGMA user_version').fetchone(),(12,))
   self.assertEqual(d.execute('SELECT * FROM disease').fetchall(),before)
   self.assertFalse(d.execute("SELECT 1 FROM sqlite_master WHERE name='workspace'").fetchall())
   migrate(d)
  finally:d.close()

if __name__=='__main__':unittest.main(verbosity=2)

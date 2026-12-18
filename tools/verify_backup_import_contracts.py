"""Trusted contract/SQLite checks only; Kotlin engine execution is a separate device gate."""
from pathlib import Path
import re,sqlite3,unittest,hashlib
ROOT=Path(__file__).resolve().parents[1]
CORE=ROOT/'shared/src/commonMain/kotlin/com/rncoding/testvineshield/core'
ENGINE=(CORE/'data/backup/BackupRestoreEngineImpl.kt').read_text(encoding='utf-8')
FIELDS={name:dict(v.split(':') for v in values.split()) for name,values in re.findall(r'"([^"\n]+)" to "([^"\n]+)"',(CORE/'data/backup/BackupImportFields.kt').read_text(encoding='utf-8'))}
def policy():
    source = (CORE / 'data/backup/BackupTablePolicy.kt').read_text(encoding='utf-8')
    result = []
    for match in re.finditer(r'name = "([^"]+)",\s*columns = listOf\((.*?)\),\s*primaryKey = listOf\((.*?)\),\s*references = (.*?),\s*ownerBound = (true|false),\s*selectSql = """(.*?)"""', source, re.S):
        name, columns, pk, refs, owner, sql = match.groups()
        result.append(dict(name=name, columns=re.findall(r'"([^"]+)"', columns),
                           pk=re.findall(r'"([^"]+)"', pk),
                           refs=re.findall(r'BackupReference\("([^"]+)", "([^"]+)", "([^"]+)"\)', refs),
                           owner=owner == 'true', sql=sql.strip()))
    assert len(result) == 27, 'Policy parser/table count drift'
    return result


SPECS=policy()
def source_fields():
 result={}
 for path in (CORE/'data/local/database/entities').glob('*.kt'):
  source=re.sub(r'//[^\n]*','',path.read_text(encoding='utf-8'))
  for match in re.finditer(r'data class (\w+)\s*\(',source):
   begin=match.end();i=begin;depth=1
   while depth:
    if source[i]=='(':depth+=1
    if source[i]==')':depth-=1
    i+=1
   prefix=source[:match.start()];prefix=prefix[prefix.rfind('@Entity'):]
   table=re.search(r'tableName\s*=\s*"([^"]+)"',prefix)
   name=table[1] if table else match[1];fields={};last=0;body=source[begin:i-1]
   for prop in re.finditer(r'val\s+(\w+)\s*:\s*(\w+\??)',body):
    col=re.findall(r'@ColumnInfo\(name\s*=\s*"([^"]+)"',body[last:prop.start()])
    fields[col[-1] if col else prop[1]]=prop[2];last=prop.end()
   if name not in ('user','security_settings','risk_alert_stream','risk_alert_receipt','risk_alert_episode','risk_alert_audit', 'risk_alert_consent', 'risk_alert_consent_audit', 'risk_alert_attempt', 'risk_input_failure'):result[name]=fields
 return result
def ordered():
 done=set();left=SPECS.copy();result=[]
 while left:
  spec=next(s for s in left if all(r[1] in done for r in s['refs']))
  result.append(spec);done.add(spec['name']);left.remove(spec)
 return result
def schema():
 db=sqlite3.connect(':memory:');db.execute('PRAGMA foreign_keys=ON')
 for spec in ordered():
  cols=[];surrogate=len(spec['pk'])==1 and not any(r[0]==spec['pk'][0] for r in spec['refs'])
  for col in spec['columns']:
   t=FIELDS[spec['name']][col];base=t.rstrip('?');sqltype='INTEGER' if base in ('Long','Int','Boolean') else 'REAL' if base=='Double' else 'TEXT'
   decl='"'+col+'" '+sqltype+('' if t.endswith('?') else ' NOT NULL')
   if surrogate and col==spec['pk'][0]:decl+=' PRIMARY KEY AUTOINCREMENT'
   cols.append(decl)
  if not surrogate:cols.append('PRIMARY KEY('+','.join('"'+c+'"' for c in spec['pk'])+')')
  for col,table,target in spec['refs']:cols.append(f'FOREIGN KEY("{col}") REFERENCES "{table}"("{target}")')
  db.execute('CREATE TABLE "'+spec['name']+'" ('+','.join(cols)+')')
 return db

def numbered_bindings(parameters):
 # sqlite3 treats ?1, ?2, ... as named placeholders; bind by name, not a sequence.
 return {str(index+1):value for index,value in enumerate(parameters)}

def insert_sql(spec):return 'INSERT INTO "'+spec['name']+'" ('+','.join('"'+c+'"' for c in spec['columns'])+') VALUES ('+','.join('?'+str(i+1) for i in range(len(spec['columns'])))+')'
def values(spec,id=1):
 return [None if FIELDS[spec['name']][c].endswith('?') and c not in spec['pk'] and not any(r[0]==c for r in spec['refs']) else
  1 if FIELDS[spec['name']][c].rstrip('?') in ('Long','Int','Boolean') else
  1.0 if FIELDS[spec['name']][c].rstrip('?')=='Double' else "'); DROP TABLE vineyard; --" for c in spec['columns']]
class Checks(unittest.TestCase):
 def test_static_contract_matches_every_trusted_entity_field_and_nullability(self):self.assertEqual(FIELDS,source_fields())
 def test_all_27_policy_column_sets_match(self):
  self.assertEqual(len(FIELDS),27)
  for s in SPECS:self.assertEqual(set(s['columns']),set(FIELDS[s['name']]),s['name'])
 def test_reference_fields_are_long_identifiers(self):
  for s in SPECS:
   for c,t,p in s['refs']:
    self.assertEqual(FIELDS[s['name']][c].rstrip('?'),'Long');self.assertEqual(FIELDS[t][p].rstrip('?'),'Long')
 def test_dependency_order_is_acyclic_and_complete(self):self.assertEqual(len(ordered()),27)
 def test_all_parameterized_insert_shapes_bind_on_sqlite(self):
  d=schema()
  for s in ordered():d.execute(insert_sql(s),numbered_bindings(values(s)))
  self.assertEqual([],d.execute('PRAGMA foreign_key_check').fetchall())
  self.assertEqual(1,d.execute('SELECT count(*) FROM vineyard').fetchone()[0]);d.close()
 def test_late_constraint_failure_rolls_back_all_27_tables(self):
  d=schema();d.execute('BEGIN IMMEDIATE')
  try:
   for s in ordered():d.execute(insert_sql(s),numbered_bindings(values(s)))
   s=SPECS[-1];d.execute(insert_sql(s),numbered_bindings(values(s)))
   self.fail('Duplicate primary key accepted')
  except sqlite3.IntegrityError:d.rollback()
  for s in SPECS:self.assertEqual(0,d.execute('SELECT count(*) FROM "'+s['name']+'"').fetchone()[0])
  d.close()
 def test_actual_identity_query_respects_deleted_autoincrement_high_water(self):
  d=schema();d.execute("INSERT INTO vineyard(vineyard_id,user_id,name,size,country,city,latitude,longitude,time_zone,sort_order,created_at,updated_at) VALUES(900,1,'',1,'','',1,1,'UTC',0,'','')")
  d.execute('DELETE FROM vineyard')
  text=re.search(r'usePrepared\("(SELECT MAX\(COALESCE.*?sqlite_sequence.*?)"\)',ENGINE)[1].replace('\\"','"')
  text=text.replace('${spec.primaryKey.single()}','vineyard_id').replace('${spec.name}','vineyard')
  self.assertEqual(900,d.execute(text,{'1':'vineyard'}).fetchone()[0]);d.close()
 def test_actual_cleanup_queries_only_touch_new_parent(self):
  d=schema()
  v=next(s for s in SPECS if s['name']=='vineyard');d.execute(insert_sql(v),numbered_bindings(values(v)))
  row=values(v);row[v['columns'].index('vineyard_id')]=2;d.execute(insert_sql(v),numbered_bindings(row))
  d.execute("INSERT INTO weather_source VALUES(1,'old'),(2,'new')")
  sql=re.search(r'usePrepared\("(DELETE FROM weather_source WHERE vineyard_id=\?1)"\)',ENGINE)[1]
  d.execute(sql,{'1':2});self.assertEqual([(1,'old')],d.execute('SELECT * FROM weather_source').fetchall());d.close()
 def test_legacy_policies_remain_frozen(self):
  expected={'LegacyBackupTablePolicyV6.kt': '34ebf16ead07537835d2abf44605789cad1b4ed0a9a6aaedcbe91d07095ecdaf', 'LegacyBackupTablePolicyV5.kt': '5e1b1a26b0369d26dd66bff52fd2e4380d23ec4573095a60eb5a50f58e47b68f', 'LegacyBackupTablePolicyV4.kt': 'e9381765d6b9ba56d5898c065fb5396e7ae6efdd623aa5a44dea6a5511ca3a4a', 'LegacyBackupTablePolicyV3.kt': 'c9c86a676e889603106b21dc0f4cd0d3f207e78ca6d122e69462afefa2bf511d', 'LegacyBackupTablePolicyV1.kt': 'aeb826e132fa7d2a757bbabd0a971d714459de41aea409324e5f6723f1dac81c', 'LegacyBackupTablePolicyV2.kt': 'e533b1c87b8ba1862350a793d326586efc852c3ab4022c732901e3452c00a7c8'}
  for name,digest in expected.items():self.assertEqual(digest,hashlib.sha256((CORE/'data/backup'/name).read_text(encoding='utf-8').encode('utf-8')).hexdigest())
 def test_writer_bound_once_and_no_schema_or_credential_import(self):
  di=(CORE.parent/'di/CommonModule.kt').read_text(encoding='utf-8')
  self.assertEqual(1,di.count('single<com.rncoding.testvineshield.core.domain.backup.BackupRestoreEngine>'))
  self.assertNotIn('"user"',FIELDS);self.assertNotIn('"security_settings"',FIELDS)
  self.assertNotRegex(ENGINE,r'(INSERT|UPDATE|DELETE).*\b(pass_hash|pass_salt|security_settings)\b')
  self.assertIn('version = 19)',(CORE/'data/local/database/VineshieldDatabase.kt').read_text(encoding='utf-8'))
if __name__=='__main__':unittest.main(verbosity=2)

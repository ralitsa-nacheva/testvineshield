"""Run the actual capture SELECTs over a 2-owner SQL fixture, not a Room schema export.

Also check that every @Database entity is explicitly captured or excluded.
The fixture intentionally tests query shape/scope, not every Room field constraint.
"""
from pathlib import Path
import json
import re
import sqlite3
import tempfile

ROOT = Path(__file__).resolve().parents[1]
CORE = ROOT / 'shared/src/commonMain/kotlin/com/rncoding/testvineshield/core'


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


def entity_names():
    classes = {}
    for path in (CORE / 'data/local/database/entities').glob('*.kt'):
        text = path.read_text(encoding='utf-8')
        for chunk in re.split(r'(?=@Entity\s*\()', text)[1:]:
            name = re.search(r'data class\s+(\w+)\s*\(', chunk)
            if name:
                table = re.search(r'tableName\s*=\s*"([^"]+)"', chunk[:name.start()])
                classes[name[1]] = table[1] if table else name[1]
    database = (CORE / 'data/local/database/VineshieldDatabase.kt').read_text(encoding='utf-8')
    declaration = database.split('@Database(entities = [', 1)[1].split('],', 1)[0]
    return {classes[c] for c in re.findall(r'(\w+)::class', declaration)}


def run():
    specs = policy()
    assert entity_names() == {s['name'] for s in specs} | {'user', 'security_settings', 'risk_alert_stream', 'risk_alert_receipt', 'risk_alert_episode', 'risk_alert_audit', 'risk_alert_consent', 'risk_alert_consent_audit', 'risk_alert_attempt', 'risk_input_failure'}
    # Minimal source tables with every selected column; full runtime schema is checked by Room tests.
    with sqlite3.connect(':memory:') as db:
        for spec in specs:
            db.execute('CREATE TABLE "' + spec['name'] + '" (' + ','.join('"' + c + '"' for c in spec['columns']) + ')')
        db.execute('CREATE TABLE user(user_id INTEGER,password_hash TEXT,password_salt TEXT)')
        db.execute('CREATE TABLE security_settings(user_id INTEGER)')
        db.executemany('INSERT INTO user VALUES(?,?,?)', [(1, 'NEVER_EXPORT_1', 'salt1'), (2, 'NEVER_EXPORT_2', 'salt2')])
        ids = {'vineyard': 10, 'block': 11, 'activity': 12, 'disease_occurrence': 13, 'weather_history': 14,
               'disease': 100, 'symptom': 101}
        def identity(table, owner):
            table = {'spray_application': 'activity', 'weather_history_source': 'weather_history', 'weather_source': 'vineyard'}.get(table, table)
            if table in ('disease', 'symptom'): return ids[table] + (owner - 1) * 1000
            return ids.get(table, 30 + next(i for i,s in enumerate(specs) if s['name'] == table)) + (owner - 1) * 1000
        for spec in specs:
            for owner in ([1, 2] if spec['owner'] else [1]):
                row = dict.fromkeys(spec['columns'])
                for key in spec['pk']:
                    row[key] = ('fixture' if key in ('model_type', 'kind', 'observed_on') else identity(spec['name'], owner))
                for column, table, target in spec['refs']:
                    row[column] = identity(table, owner)
                if 'user_id' in row: row['user_id'] = owner
                if 'owner_user_id' in row: row['owner_user_id'] = owner
                if 'is_predefined' in row: row['is_predefined'] = 0
                if 'name' in row: row['name'] = 'Owned' if owner == 1 else 'PRIVATE_OTHER_OWNER'
                db.execute('INSERT INTO "' + spec['name'] + '" VALUES(' + ','.join('?' for _ in row) + ')', list(row.values()))
        for spec in specs:
            for owner in (1, 2):
                cursor = db.execute(spec['sql'], {'1':owner} if spec['owner'] else {})
                rows = cursor.fetchall()
                assert [c[0] for c in cursor.description] == spec['columns']
                assert len(rows) == 1, (spec['name'], owner, rows)
                if owner == 1: assert 'PRIVATE_OTHER_OWNER' not in str(rows)
                assert 'NEVER_EXPORT_' not in str(rows)
            if spec['owner']: assert not db.execute(spec['sql'], {'1':999}).fetchall()
        # A cross-owner treatment link is captured only under its occurrence owner;
        # graph validation must then reject its missing activity, not export private activity content.
        spec = next(s for s in specs if s['name'] == 'OccurrenceActivityCrossRef')
        db.execute('UPDATE OccurrenceActivityCrossRef SET activity_id=1012 WHERE occurrence_id=13')
        row = db.execute(spec['sql'], {'1':1}).fetchone()
        assert row[spec['columns'].index('activity_id')] == 1012
    # Verify an ordinary SQLite WAL read transaction observes one point in time.
    with tempfile.TemporaryDirectory() as folder:
        path = str(Path(folder) / 'snapshot.db')
        reader = sqlite3.connect(path)
        writer = sqlite3.connect(path)
        try:
            reader.execute('PRAGMA journal_mode=WAL')
            reader.execute('CREATE TABLE vineyard(vineyard_id INTEGER,user_id INTEGER,name TEXT)')
            reader.execute("INSERT INTO vineyard VALUES(10,1,'before')"); reader.commit()
            reader.execute('BEGIN')
            assert reader.execute('SELECT name FROM vineyard').fetchone()[0] == 'before'
            writer.execute("UPDATE vineyard SET name='after'"); writer.commit()
            assert reader.execute('SELECT name FROM vineyard').fetchone()[0] == 'before'
            reader.rollback()
            assert reader.execute('SELECT name FROM vineyard').fetchone()[0] == 'after'
        finally:
            writer.close(); reader.close()
    return {'status': 'passed', 'queries': len(specs), 'classified_application_tables': 33,
            'checks': ['two-owner scope for every SELECT', 'unknown owner has no owned rows',
                       'explicit columns/no credential table selection', 'cross-owner link fixture', 'SQLite WAL snapshot consistency'],
            'limits': 'Minimal SQL fixtures and bounded source parsing, not Kotlin/Room/native execution or restore validation.'}


if __name__ == '__main__':
    print(json.dumps(run(), indent=2))

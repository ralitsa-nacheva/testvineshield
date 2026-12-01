"""Dependency-free envelope header/PBKDF2/HMAC and Kotlin fixture parity checks.
AES correctness is checked separately by the Java verifier and native Kotlin suites.
"""
from pathlib import Path
import hashlib
import hmac
import json
import re
import struct

ROOT = Path(__file__).resolve().parents[1]


def run():
    values = {}
    for line in (ROOT / 'tools/fixtures/backup_envelope_v1.properties').read_text(encoding='utf-8').splitlines():
        if line and not line.startswith('#'):
            key, value = line.split('=', 1)
            values[key] = value
    kotlin = (ROOT / 'shared/src/commonTest/kotlin/com/rncoding/testvineshield/core/data/backup/crypto/BackupEnvelopeVectors.kt').read_text(encoding='utf-8')
    rows = re.findall(r'        Vector\("([0-9a-f]*)", "([0-9a-f]*)", "([0-9a-f]*)", "([0-9a-f]*)", "([0-9a-f]*)"\)', kotlin)
    assert len(rows) == int(values['count']) == 3
    for i, row in enumerate(rows):
        assert list(row) == [values[f'{i}.{field}'] for field in ('password_utf8', 'plaintext', 'salt', 'iv', 'envelope')]
        password, plain, salt, iv, data = map(bytes.fromhex, row)
        assert data[:9] == b'VSHLDBK1\1'
        assert struct.unpack('>I', data[9:13])[0] == 600_000
        assert data[13:45] == salt and data[49:65] == iv
        length = struct.unpack('>I', data[45:49])[0]
        assert length == (len(plain)//16 + 1)*16 and len(data) == 65+length+32
        key = hashlib.pbkdf2_hmac('sha256', password, salt, 600_000, 64)
        expected = hmac.digest(key[:32], data[:-32] + struct.pack('>Q', 49*8), 'sha512')[:32]
        assert hmac.compare_digest(expected, data[-32:])
        for offset in (13, 49, 65, len(data)-1):
            modified = bytearray(data); modified[offset] ^= 1
            new_salt = modified[13:45]
            new_key = hashlib.pbkdf2_hmac('sha256', password, new_salt, 600_000, 64)
            tag = hmac.digest(new_key[:32], modified[:-32] + struct.pack('>Q', 49*8), 'sha512')[:32]
            assert not hmac.compare_digest(tag, modified[-32:])
    return {'status': 'passed', 'vectors': 3, 'checks': ['binary bounds/header', 'PBKDF2/HMAC',
        'salt/IV/ciphertext/tag tamper rejection', 'Kotlin fixture parity'],
        'limits': 'Python stdlib checks do not execute AES or Kotlin/native providers.'}


if __name__ == '__main__':
    print(json.dumps(run(), indent=2))

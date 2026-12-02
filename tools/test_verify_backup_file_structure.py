from pathlib import Path
import tempfile
import unittest
from inspect_backup_envelope import inspect


class BackupFileStructureTest(unittest.TestCase):
    def setUp(self):
        values = {}
        fixture = Path(__file__).parent / 'fixtures/backup_envelope_v1.properties'
        for line in fixture.read_text(encoding='utf-8').splitlines():
            if line and not line.startswith('#'):
                key, value = line.split('=', 1); values[key] = value
        self.vectors = [bytes.fromhex(values[f'{i}.envelope']) for i in range(3)]
        self.temp = tempfile.TemporaryDirectory(); self.addCleanup(self.temp.cleanup)
        self.file = Path(self.temp.name) / 'fixture.vshieldbackup'

    def test_all_reference_envelopes_have_expected_structure_only(self):
        for data in self.vectors:
            self.file.write_bytes(data)
            result = inspect(self.file)
            self.assertEqual('matches_v1', result['structure'])
            self.assertFalse(result['authentication_verified'])
            self.assertFalse(result['restore_verified'])

    def test_truncation_is_rejected(self):
        self.file.write_bytes(self.vectors[0][:-1])
        with self.assertRaises(ValueError): inspect(self.file)

    def test_unknown_suite_is_rejected(self):
        data = bytearray(self.vectors[0]); data[8] = 2; self.file.write_bytes(data)
        with self.assertRaises(ValueError): inspect(self.file)

    def test_forged_ciphertext_length_is_rejected(self):
        data = bytearray(self.vectors[0]); data[45:49] = b'\x7f\xff\xff\xf0'; self.file.write_bytes(data)
        with self.assertRaises(ValueError): inspect(self.file)

    def test_tag_corruption_is_never_misreported_as_authenticated(self):
        data = bytearray(self.vectors[0]); data[-1] ^= 1; self.file.write_bytes(data)
        self.assertFalse(inspect(self.file)['authentication_verified'])

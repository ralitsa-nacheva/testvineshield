"""Inspect public v1 framing ONLY. Does not authenticate, decrypt or prove restore readiness."""
import argparse
import json
from pathlib import Path
import struct


def inspect(path):
    with Path(path).open('rb') as source:
        header = source.read(65)
        size = source.seek(0, 2)
    if len(header) != 65 or header[:9] != b'VSHLDBK1\1':
        raise ValueError('Unrecognized or truncated backup header.')
    iterations = struct.unpack('>I', header[9:13])[0]
    length = struct.unpack('>I', header[45:49])[0]
    if iterations != 600_000 or not (16 <= length <= 64*1024*1024+16) or length % 16 or size != 97+length:
        raise ValueError('The file does not match the supported v1 bounds.')
    return {'structure': 'matches_v1', 'file_bytes': size,
            'authentication_verified': False, 'payload_validated': False, 'restore_verified': False,
            'meaning': 'Public framing only; a matching header does not prove a valid backup.'}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('file', type=Path)
    args = parser.parse_args()
    try:
        result = inspect(args.file)
    except (OSError, ValueError) as error:
        result = {'structure': 'failed', 'authentication_verified': False,
                  'error': str(error) if isinstance(error, ValueError) else 'Unable to read the selected file.'}
    print(json.dumps(result, indent=2))
    return 0 if result['structure'] == 'matches_v1' else 1


if __name__ == '__main__':
    raise SystemExit(main())

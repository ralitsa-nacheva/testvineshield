"""Reproduce a disposable JVM probe; no app files, credentials, or database paths accepted."""
from pathlib import Path
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile
import urllib.request

root = Path(__file__).resolve().parent
java = shutil.which('java')
if java is None:
    raise SystemExit('Install a JDK 17+ (including its compiler) and put java on PATH.')
lock = json.loads((root / 'host-artifact-lock.json').read_text(encoding='utf-8'))
with tempfile.TemporaryDirectory(prefix='vineshield-sealite-host-') as scratch:
    paths = []
    for name, artifact in lock.items():
        path = Path(scratch) / name
        with urllib.request.urlopen(artifact['url'], timeout=60) as response:
            data = response.read(32 * 1024 * 1024 + 1)
        if len(data) > 32 * 1024 * 1024 or hashlib.sha256(data).hexdigest() != artifact['sha256']:
            raise SystemExit(f'Artifact verification failed: {name}')
        path.write_bytes(data)
        paths.append(str(path))
    run = subprocess.run([java, '--enable-native-access=ALL-UNNAMED', '--class-path',
        os.pathsep.join(paths), str(root / 'SealiteHostProbe.java'), sys.executable],
        capture_output=True, text=True, encoding='utf-8')
    output = run.stdout + run.stderr
    (root / 'HOST_RESULT_LOCAL.txt').write_text(output, encoding='utf-8')
    print(output, end='')
    if run.returncode:
        raise SystemExit(run.returncode)
    if 'RESULT=HOST_PROBE_PASSED_NOT_ANDROID_OR_IOS_QUALIFICATION' not in output:
        raise SystemExit('Probe ended without its acceptance marker.')

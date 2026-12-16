#!/usr/bin/env python3
"""Build an isolated Android DEX testing the real SDK's View persistence."""
import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import zipfile

ROOT = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--variant', choices=['official', 'patched'], required=True)
parser.add_argument('--output', type=Path, required=True)
args = parser.parse_args()
spec = importlib.util.spec_from_file_location('sdk_patch', ROOT / 'scripts/build-ft-sdk-patch.py')
patch = importlib.util.module_from_spec(spec)
spec.loader.exec_module(patch)
aar = (patch.WORK / 'ft-sdk-1.7.5.aar' if args.variant == 'official' else
       patch.WORK / 'maven' / patch.GROUP / 'ft-sdk' / patch.SDK_VERSION / f'ft-sdk-{patch.SDK_VERSION}.aar')
if args.variant == 'official':
    expected_sha = patch.HASHES[aar.name]
else:
    manifest = json.loads((patch.WORK / 'manifest.json').read_text())
    expected_sha = next(item['patched_sha256'] for item in manifest['artifacts']
                        if item['module'] == 'ft-sdk' and item['version'] == patch.SDK_VERSION)
if hashlib.sha256(aar.read_bytes()).hexdigest() != expected_sha:
    raise RuntimeError('SDK checksum mismatch; rebuild the pinned SDK artifacts')
out = args.output.resolve()
out.mkdir(parents=True, exist_ok=True)
sdk_jar = out / 'sdk.jar'
with zipfile.ZipFile(aar) as archive:
    sdk_jar.write_bytes(archive.read('classes.jar'))
android = Path(os.environ['ANDROID_HOME'])
android_jar = android / 'platforms/android-36/android.jar'
javac = Path(os.environ['JAVA_HOME']) / 'bin/javac'
classes = out / 'fixture'
classes.mkdir(exist_ok=True)
subprocess.run([str(javac), '--release', '8', '-cp', os.pathsep.join(map(str, [android_jar, sdk_jar])),
                '-d', str(classes), str(ROOT / 'scripts/fixtures/ReplayViewFlagCheck.java')], check=True)
subprocess.run([str(android / 'build-tools/36.0.0/d8'), '--min-api', '29', '--lib', str(android_jar),
                '--output', str(out), str(sdk_jar), *map(str, classes.rglob('*.class'))], check=True)
print(f'CLASSPATH={out}/classes.dex app_process /system/bin ReplayViewFlagCheck {args.variant}')

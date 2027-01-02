#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Recipient-side source preparation and replacement SDK build; never used by release jobs."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile


def guide(lock):
    return f'''# Replacement, relinking and independent signing

The archive includes librime `{lock['librime_commit']}`, all ten locked dependency snapshots,
the original downstream build/patch recipes, per-ABI provenance and original licenses.
`REBUILD_NATIVE.py` verifies SHA256SUMS and seeds the upstream source cache from these archives.
It materializes the supplied source snapshot in a new recipient-owned Git repository: that local
commit is a tooling baseline, **not** the original upstream commit. The recorded archive hash
and SOURCE_MATERIALS preserve upstream attribution. No maintainer signing key is needed.

## Native replacement

On Linux install Python 3.12+, Git, Ninja, a host C/C++ compiler, NDK `28.0.13004108` and
CMake `3.31.6`. Their versions and download locations are also in the bundled upstream
`downstream/android/README.zh-CN.md` and `sources.lock.json`. Run:

```sh
python3 REBUILD_NATIVE.py prepare /absolute/path/to/recipient-work
# Edit recipient-work/librime (or downstream patches/source lock) as desired.
export ANDROID_NDK_ROOT=/path/to/android-sdk/ndk/28.0.13004108
export CMAKE_BIN=/path/to/android-sdk/cmake/3.31.6/bin/cmake
python3 REBUILD_NATIVE.py build /absolute/path/to/recipient-work --abi arm64-v8a
```

The `build` command uses the upstream `--development` source snapshot and
`package.py --development-output` verification. It outputs `recipient-work/replacement-sdk`;
repeat with a new work directory for another ABI. Delivered source archives remain unchanged.
For modified dependency inputs update their hashes and patches in the recipient copy of the
upstream source lock; the original archive inventories remain unchanged. The packaged recipe
can rebuild every listed ABI. No original object files are necessary because all native and JNI
link inputs are built from the delivered source. The SDK uses Marisa's BSD-2-Clause option;
its LGPL alternative does not create an additional selected SDK library obligation.

## Android replacement, relinking and signing

Verify the release SHA256SUMS, then extract all three corresponding source archives. From the
Android source tree first run `python3 -B tools/lince/rebuild_android.py prepare` on the
freshly extracted archive. It verifies the original archive, initializes independent recipient
Git baselines (including submodules), retains original provenance in RECIPIENT_SOURCE.json,
and restores the recorded ordinal resourceEpoch for a development checkout. This permits
resource edits through the normal Debug dirty-source path; it does not disable the Release
source, upstream, SDK or signing checks. Then use Java 17, Python 3.12+, Lua 5.4, the pinned Gradle wrapper and the Android
SDK/NDK/CMake versions in `build-logic/convention/src/main/kotlin/Versions.kt`. Install the
standard SDK packages with sdkmanager and set ANDROID_HOME; obtain standard Maven build tools
from the repositories in settings.gradle.kts (the Maven archive also contains runtime binaries
and source forms). The Gradle wrapper and build scripts are delivered, without credentials.

```sh
./gradlew -PbuildABI=arm64-v8a \
  -PlocalRimeSdkDir=/absolute/path/to/recipient-work/replacement-sdk :app:assembleDebug
```

The supported development SDK path compiles and relinks the Android/JNI application against
your replacements. The resource snapshots and presets are already expanded in the source
archive, so no moving resource branch is required. Edit ClearURLs, rime-prelude, stroke and
other LGPL resource source files in that tree before building; the normal asset generators
include the replacements. Frontend code is LGPL-2.1-or-later; rime-prelude, ClearURLs, rime-stroke,
and the resource Credits' LGPLv3 English/essay/script materials keep their original notices.
Their inclusion does not change the GPL-3.0-only scheme or independently licensed dependencies.

A Debug APK uses the recipient's local Debug certificate. To sign the replacement APK with
another certificate you control, use the following commands; passwords are prompted rather
than stored in this archive. Set APK_INPUT to the actual APK emitted under app/build/outputs/apk/debug.

```sh
keytool -genkeypair -keystore recipient.jks -alias recipient -keyalg RSA -keysize 3072 -validity 3650
export APK_INPUT=/absolute/path/to/your-built-debug.apk
"$ANDROID_HOME/build-tools/36.1.0/apksigner" sign --ks recipient.jks --ks-key-alias recipient --out replacement.apk "$APK_INPUT"
"$ANDROID_HOME/build-tools/36.1.0/apksigner" verify --verbose --print-certs replacement.apk
```

The original maintainer's private key is neither supplied nor requested. A different certificate
cannot upgrade someone else's signed installation; export your data before changing installed
signing identities. For non-debug distribution in an independent fork, maintain that fork's own
SDK/source/version pins and Actions signing configuration; do not disable provenance checks or
present a modified build as the original release. Debug replacement/relinking above already uses
the delivered sources and does not require modifying the original release policy.
These instructions enable modification/relinking and independent signing; reproducibility of
four ABI builds and installation remain CI/recipient acceptance checks, not a claim of byte-for-byte
reproduction of the original APK. The desugar configuration package is pinned to R8 commit
c331a820ddae7dea41f41a04375b784486d0f705 with all 29 classes, source files and generation inputs
verified; its desugar.json is canonically equivalent rather than byte-reproducible due to R8
ordering nondeterminism (SOURCE_DELIVERY.md).
'''



def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def verify(materials):
    listed = {}
    for line in (materials / 'SHA256SUMS').read_text().splitlines():
        value, name = line.split('  ', 1)
        path = Path(name)
        if path.is_absolute() or '..' in path.parts or name in listed:
            raise ValueError('Invalid source checksum path')
        listed[name] = value
    actual = {p.relative_to(materials).as_posix(): digest(p)
              for p in materials.rglob('*') if p.is_file() and p.name != 'SHA256SUMS'}
    if listed != actual:
        raise ValueError('Source delivery checksum inventory differs')
    record = json.loads((materials / 'SOURCE_MATERIALS.json').read_text())
    for archive in record['archives']:
        if listed.get(archive['file']) != archive['sha256']:
            raise ValueError('Source archive checksum differs')
    return record


def prepare(materials, work):
    record = verify(materials)
    # Refuse to overwrite recipient changes or an existing checkout.
    work.mkdir(parents=True, exist_ok=False)
    core = next(a for a in record['archives'] if a['component'] == 'librime-and-downstream-build')
    with tarfile.open(materials / core['file']) as archive:
        archive.extractall(work / 'unpack', filter='data')
    roots = list((work / 'unpack').iterdir())
    if len(roots) != 1 or not roots[0].is_dir():
        raise ValueError('Expected a single librime source root')
    roots[0].rename(work / 'librime')
    (work / 'unpack').rmdir()
    cache = work / 'cache'
    cache.mkdir()
    for item in record['archives']:
        if item is not core:
            shutil.copyfile(materials / item['file'], cache / item['sha256'])
    source = work / 'librime'
    def git(*args):
        subprocess.run(['git', '-C', str(source), *args], check=True)
    git('init', '-q')
    git('add', '.')
    git('-c', 'user.name=Source recipient', '-c', 'user.email=recipient@example.invalid',
        '-c', 'commit.gpgsign=false', 'commit', '-qm',
        'Materialize delivered librime snapshot ' + record['sdkCommit'])
    print('Edit sources in ' + str(source) + '; then run the build subcommand.')


def build(work, abi):
    source = work / 'librime'
    ndk = Path(os.environ['ANDROID_NDK_ROOT'])
    if not ndk.is_dir():
        raise ValueError('ANDROID_NDK_ROOT must identify the installed locked NDK')
    if not (source / '.git').is_dir():
        raise ValueError('Run prepare first')
    commit = subprocess.check_output(['git', '-C', str(source), 'rev-parse', 'HEAD'], text=True).strip()
    subprocess.run([sys.executable, str(source / 'downstream/android/build.py'),
                    '--development', '--abi', abi, '--work', str(work / 'build'),
                    '--cache', str(work / 'cache')], cwd=source, check=True)
    subprocess.run([sys.executable, str(source / 'downstream/android/package.py'),
                    str(work / 'build/product'), '--commit', commit,
                    '--development-output', str(work / 'replacement-sdk'), '--abis', abi],
                   cwd=source, check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    command = commands.add_parser('prepare')
    command.add_argument('work', type=Path)
    command.add_argument('--materials', type=Path, default=Path(__file__).resolve().parent)
    command = commands.add_parser('build')
    command.add_argument('work', type=Path)
    command.add_argument('--abi', choices=('arm64-v8a', 'armeabi-v7a', 'x86', 'x86_64'), required=True)
    args = parser.parse_args()
    if args.command == 'prepare':
        prepare(args.materials.resolve(), args.work.resolve())
    else:
        build(args.work.resolve(), args.abi)


if __name__ == '__main__':
    main()

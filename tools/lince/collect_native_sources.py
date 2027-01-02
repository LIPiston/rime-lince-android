#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Collect the actual pinned SDK's source archives and downstream build/patch materials.

This is one part of corresponding source, not a claim about Maven dependencies or
public distribution eligibility. Downloads are verified against the SDK provenance.
"""
import argparse
import hashlib
import json
import shutil
import tarfile
import urllib.request
import sys
from pathlib import Path
from bundle import ROOT, encoded, sha
sys.path.insert(0, str(ROOT / "tools"))
from source_delivery import SDK_PROVENANCE
from rebuild_native import guide as rebuild_guide


def digest(path):
    h = hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            h.update(chunk)
    return h.hexdigest()


def fetch(url, target, expected=None):
    if target.is_file() and (expected is None or digest(target) == expected):
        return digest(target)
    temporary = target.with_suffix(target.suffix + '.part')
    request = urllib.request.Request(url, headers={'User-Agent': 'rime-lince-source-collector/1'})
    with urllib.request.urlopen(request, timeout=120) as response, temporary.open('wb') as output:
        shutil.copyfileobj(response, output)
    actual = digest(temporary)
    if expected and actual != expected:
        temporary.unlink()
        raise ValueError('Source archive hash mismatch: ' + url)
    temporary.replace(target)
    return actual




def collect(output, sdk_root=None):
    output.mkdir(parents=True, exist_ok=True)
    lock = json.loads((ROOT / 'native/rime-sdk.lock.json').read_bytes())
    sdk_root = Path(sdk_root).resolve() if sdk_root else ROOT / 'native/rime-sdk'
    record = sdk_root / 'librime/arm64-v8a/share/rime/source-manifest.json'
    manifest = json.loads(record.read_bytes())
    if (lock['librime_commit'] != SDK_PROVENANCE['commit'] or lock['sha256'] != SDK_PROVENANCE['archiveSha256']
            or digest(sdk_root / 'sdk-manifest.json') != SDK_PROVENANCE['manifestSha256']
            or manifest['librime_commit'] != lock['librime_commit']):
        raise ValueError('Prepared SDK differs from native/rime-sdk.lock.json')
    for abi in lock['abis']:
        abi_path = sdk_root / f'librime/{abi}/share/rime/source-manifest.json'
        if digest(abi_path) != SDK_PROVENANCE['sourceManifestSha256'][abi]:
            raise ValueError('SDK ABI source provenance mismatch: ' + abi)
        destination = output / 'sdk-source-manifests' / (abi + '.json')
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(abi_path, destination)
        other = json.loads(abi_path.read_bytes())
        if other['sources'] != manifest['sources'] or other['librime_commit'] != manifest['librime_commit']:
            raise ValueError('SDK ABI source mismatch: ' + abi)
    records = []
    # GitHub generates this archive from the exact commit. Its downstream source lock
    # and every patch are checked against the hashes recorded in the built SDK.
    url = f'https://codeload.github.com/{lock["repository"]}/tar.gz/{lock["librime_commit"]}'
    target = output / ('librime-' + lock['librime_commit'] + '.tar.gz')
    actual = fetch(url, target, SDK_PROVENANCE['coreSourceSha256'])
    with tarfile.open(target) as archive:
        members = {m.name.split('/', 1)[-1]: m for m in archive.getmembers() if m.isfile()}
        prefix = 'downstream/android/'
        candidates = [p for p in members if p.startswith(prefix) and p.endswith('sources.lock.json')]
        if len(candidates) != 1:
            raise ValueError('Cannot locate SDK source lock in pinned librime archive')
        if sha(archive.extractfile(members[candidates[0]]).read()) != manifest['sources_lock_sha256']:
            raise ValueError('Pinned SDK source lock hash mismatch')
        for source in manifest['sources'].values():
            for patch in source['patches']:
                matches = [p for p in members if p.startswith(prefix) and p.endswith('/' + patch['file'])]
                if len(matches) != 1 or sha(archive.extractfile(members[matches[0]]).read()) != patch['sha256']:
                    raise ValueError('SDK patch mismatch: ' + patch['file'])
    records.append(dict(component='librime-and-downstream-build', url=url, file=target.name, sha256=actual,
                        verification='exact commit URL; embedded source lock and patches match built SDK'))
    for name, source in manifest['sources'].items():
        extension = '.tar.xz' if source['url'].endswith('.xz') else '.tar.gz'
        target = output / (name + '-' + source.get('commit', source.get('version', 'source')) + extension)
        actual = fetch(source['url'], target, source['sha256'])
        records.append(dict(component=name, url=source['url'], file=target.name, sha256=actual,
                            verification='SHA-256 from built SDK source-manifest'))
        print(name + ': verified ' + actual, flush=True)
    shutil.copyfile(record, output / 'sdk-source-manifest.json')
    shutil.copyfile(ROOT / 'native/rime-sdk.lock.json', output / 'android-sdk.lock.json')
    shutil.copyfile(sdk_root / 'sdk-manifest.json', output / 'prepared-sdk-manifest.json')
    licenses = output / 'sdk-licenses'
    shutil.copytree(sdk_root / 'licenses', licenses, dirs_exist_ok=True)
    shutil.copyfile(Path(__file__).with_name('rebuild_native.py'), output / 'REBUILD_NATIVE.py')
    (output / 'REBUILD.md').write_text(rebuild_guide(lock), encoding='utf-8')
    (output / 'SOURCE_MATERIALS.json').write_bytes(encoded(dict(formatVersion=2, archives=records,
        sdkLockSha256=digest(ROOT / 'native/rime-sdk.lock.json'),
        sourceManifestSha256=digest(record),
        sdkCommit=manifest['librime_commit'],
        rebuildScript='REBUILD_NATIVE.py', rebuildScriptSha256=digest(output / 'REBUILD_NATIVE.py'),
        rebuildGuide='REBUILD.md',
        rebuildGuideSha256=digest(output / 'REBUILD.md'))))
    listed = sorted(p for p in output.rglob('*') if p.is_file() and p.name != 'SHA256SUMS')
    (output / 'SHA256SUMS').write_text(''.join(
        f'{digest(p)}  {p.relative_to(output).as_posix()}\n' for p in listed))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    parser.add_argument('--sdk-root', type=Path,
                        help='Prepared SDK directory; defaults to native/rime-sdk')
    args = parser.parse_args()
    collect(args.output.resolve(), args.sdk_root)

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
from pathlib import Path
from bundle import ROOT, encoded, safe, sha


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


def collect(output):
    output.mkdir(parents=True, exist_ok=True)
    lock = json.loads((ROOT / 'native/rime-sdk.lock.json').read_bytes())
    record = ROOT / 'native/rime-sdk/librime/arm64-v8a/share/rime/source-manifest.json'
    manifest = json.loads(record.read_bytes())
    if manifest['librime_commit'] != lock['librime_commit']:
        raise ValueError('Prepared SDK differs from lock')
    for abi in lock['abis']:
        other = json.loads((ROOT / f'native/rime-sdk/librime/{abi}/share/rime/source-manifest.json').read_bytes())
        if other['sources'] != manifest['sources'] or other['librime_commit'] != manifest['librime_commit']:
            raise ValueError('SDK ABI source mismatch: ' + abi)
    records = []
    # GitHub generates this archive from the exact commit. Its downstream source lock
    # and every patch are checked against the hashes recorded in the built SDK.
    url = f'https://codeload.github.com/{lock["repository"]}/tar.gz/{lock["librime_commit"]}'
    target = output / ('librime-' + lock['librime_commit'] + '.tar.gz')
    actual = fetch(url, target)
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
    shutil.copyfile(ROOT / 'native/rime-sdk/sdk-manifest.json', output / 'prepared-sdk-manifest.json')
    licenses = output / 'sdk-licenses'
    shutil.copytree(ROOT / 'native/rime-sdk/licenses', licenses, dirs_exist_ok=True)
    (output / 'SOURCE_MATERIALS.json').write_bytes(encoded(dict(formatVersion=1, archives=records,
        remaining=['Maven source jars and transitive license/source obligation review',
                   'Android toolchain/NDK availability and build instructions',
                   'final product license and device acceptance gates'])))
    (output / 'SHA256SUMS').write_text(''.join(f'{digest(p)}  {p.name}\n' for p in sorted(output.iterdir())
        if p.is_file() and p.name != 'SHA256SUMS'))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    collect(parser.parse_args().output.resolve())

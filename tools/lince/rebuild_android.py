#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Verify delivered Android sources, then create an independent recipient development checkout."""
import argparse
import json
from pathlib import Path
import subprocess
import sys

sys.dont_write_bytecode = True

from source_archive import verify
from bundle import encoded, sha


def prepare(root):
    if (root / '.git').exists():
        raise ValueError('Use a fresh extracted Android source archive, not an existing checkout')
    marker = root / 'SOURCE_ARCHIVE.json'
    original = marker.read_bytes()
    snapshot = json.loads(original)
    selected = snapshot['resourceSelection']
    epoch = selected['baseEpoch']
    if not isinstance(epoch, int) or not 0 < epoch < 2148:
        raise ValueError('The archive does not record a valid resource baseline epoch')
    # Validate before any mutation; do not bless edits or missing files as an original snapshot.
    verify(root)
    for name in snapshot['submodules']:
        if (root / name / '.git').exists():
            raise ValueError('Use fresh expanded submodules without existing Git state')

    def git(directory, *args):
        return subprocess.check_output(['git', '-C', str(directory), *args], text=True).strip()

    def baseline(directory, paths):
        git(directory, 'init', '-q')
        # Materialize even tracked-but-ignored original inputs, without staging generated files.
        subprocess.run(['git', '-C', str(directory), '-c', 'advice.addEmbeddedRepo=false', 'add', '--force', '--pathspec-from-file=-', '--pathspec-file-nul'],
            input=b''.join(b':(literal)' + name.encode() + b'\0' for name in sorted(paths)), check=True)
        git(directory, '-c', 'user.name=Source recipient', '-c', 'user.email=recipient@example.invalid',
            '-c', 'commit.gpgsign=false', 'commit', '-qm', 'Materialize verified delivered source snapshot')
        return git(directory, 'rev-parse', 'HEAD')

    local_submodules = {name: baseline(root / name, record['files'])
                        for name, record in snapshot['submodules'].items()}
    # A release snapshot's expanded epoch is not a new baseline epoch. Development derives
    # its own epoch once, using the recorded ordinal, rather than multiplying the frozen epoch.
    policy = root / 'rime/bundle-policy.json'
    data = json.loads(policy.read_bytes())
    data['resourceEpoch'] = epoch
    policy.write_bytes(encoded(data))
    record = dict(formatVersion=1, originalAndroidCommit=snapshot['androidHead'],
        originalSourceManifestSha256=sha(original), originalResourceSelection=selected,
        originalSubmoduleCommits={name: item['commit'] for name, item in snapshot['submodules'].items()},
        recipientSubmoduleCommits=local_submodules,
        scope='Independent development baselines of verified delivered sources; not original upstream commits')
    (root / 'RECIPIENT_SOURCE.json').write_bytes(encoded(record))
    main_paths = {name for name in snapshot['files'] if not any(
        name.startswith(sub + '/') for sub in snapshot['submodules'])}
    baseline(root, main_paths | set(local_submodules) | {'SOURCE_ARCHIVE.json', 'RECIPIENT_SOURCE.json'})
    print('Recipient development checkout prepared; edit sources, then build Debug with your replacement SDK.')
    return record


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('command', choices=('prepare',))
    parser.add_argument('--source', type=Path, default=Path(__file__).resolve().parents[2])
    args = parser.parse_args()
    prepare(args.source.resolve())

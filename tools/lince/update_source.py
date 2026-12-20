#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Select rime-lince/main once, then apply the same resource snapshot in every job."""
import argparse
import json
import os
import re
import subprocess
from pathlib import Path

from bundle import ROOT, encoded

SUBMODULE = 'rime/rime-lince'
POLICY = 'rime/bundle-policy.json'
SNAPSHOT = Path('build/lince/resource-selection.json')


def command(*args, cwd=ROOT):
    return subprocess.check_output(['git', '-C', str(cwd), *args], text=True, timeout=180,
                                   env={**os.environ, 'GIT_TERMINAL_PROMPT': '0'}).strip()


def git(*args, cwd=None):
    return command(*args, cwd=ROOT if cwd is None else cwd)


def baseline():
    policy = json.loads(git('show', 'HEAD:' + POLICY))
    commit = git('ls-tree', 'HEAD', SUBMODULE).split()[2]
    return policy, commit


def fetch(source, repository, reference):
    options = ['--no-tags']
    if command('rev-parse', '--is-shallow-repository', cwd=source) == 'true':
        options.append('--unshallow')
    command('fetch', *options, repository, reference, cwd=source)
    return command('rev-parse', 'FETCH_HEAD^{commit}', cwd=source)


def resource_epoch(base_epoch, distance=0):
    # Reserve a range per Android policy revision. Bumping the base epoch also
    # advances overlays/notices when resource main itself has not moved.
    epoch = base_epoch * 1_000_000 + distance
    if base_epoch <= 0 or not 0 <= distance < 1_000_000 or not 0 < epoch < 2**31:
        raise ValueError('Resource epoch exceeds the Android Int range')
    return epoch


def selection(policy, base, commit, source):
    if not re.fullmatch('[a-f0-9]{40}', commit):
        raise ValueError('Invalid resource commit')
    command('merge-base', '--is-ancestor', base, commit, cwd=source)
    distance = int(command('rev-list', '--count', base + '..' + commit, cwd=source))
    epoch = resource_epoch(policy['resourceEpoch'], distance)
    return dict(formatVersion=1, repository=policy['repository'], baseCommit=base, commit=commit,
                baseEpoch=policy['resourceEpoch'], resourceEpoch=epoch)


def build_policy(policy):
    """Use one epoch range and policy digest for baseline and snapshot bundles."""
    snapshot = check_snapshot()
    epoch = snapshot['resourceEpoch'] if snapshot else resource_epoch(policy['resourceEpoch'])
    return dict(policy, resourceEpoch=epoch)


def check_snapshot():
    """A frozen build is checked locally; moving main cannot alter it midway."""
    archive = ROOT / 'SOURCE_ARCHIVE.json'
    path = ROOT / SNAPSHOT
    if not (ROOT / '.git').exists() and archive.is_file():
        record = json.loads(archive.read_bytes()).get('resourceSelection')
    else:
        record = json.loads(path.read_bytes()) if path.is_file() else None
    if record is None:
        return None
    policy = json.loads((ROOT / POLICY).read_bytes())
    if record['formatVersion'] != 1 or record['repository'] != policy['repository'] or record['resourceEpoch'] != policy['resourceEpoch']:
        raise ValueError('Resource snapshot differs from bundle policy')
    if (ROOT / '.git').exists():
        base_policy, base = baseline()
        expected = selection(base_policy, base, record['commit'], ROOT / SUBMODULE)
        if record != expected or git('ls-files', '--stage', SUBMODULE).split()[1] != record['commit']:
            raise ValueError('Resource snapshot differs from baseline or selected Gitlink')
    elif json.loads(archive.read_bytes())['submodules'][SUBMODULE]['commit'] != record['commit']:
        raise ValueError('Resource snapshot differs from source archive')
    return record


def update(record=None):
    if record is not None and not re.fullmatch('[a-f0-9]{40}', record['commit']):
        raise ValueError('Invalid resource commit')
    source = ROOT / SUBMODULE
    policy, base = baseline()
    if git('status', '--porcelain', '--untracked-files=all', cwd=source):
        raise ValueError('Refusing to replace locally modified rime-lince sources')
    # These mutations are confined to disposable build checkouts. Do not replace
    # a maintainer's policy edits or an independently staged resource update.
    existing = check_snapshot()
    expected_policy = dict(policy, resourceEpoch=existing['resourceEpoch']) if existing else policy
    if json.loads((ROOT / POLICY).read_bytes()) != expected_policy:
        raise ValueError('Refusing to replace local bundle policy changes')
    expected_commit = existing['commit'] if existing else base
    if git('ls-files', '--stage', SUBMODULE).split()[1] != expected_commit or git('rev-parse', 'HEAD', cwd=source) != expected_commit:
        raise ValueError('Refusing to replace an independently changed resource Gitlink/HEAD')
    commit = fetch(source, policy['repository'], record['commit'] if record else 'refs/heads/main')
    selected = selection(policy, base, commit, source)
    if record is not None and record != selected:
        raise ValueError('Downloaded resource snapshot does not match the fixed baseline/history')
    command('checkout', '--detach', commit, cwd=source)
    git('update-index', '--cacheinfo', '160000,' + commit + ',' + SUBMODULE)
    (ROOT / POLICY).write_text(json.dumps(dict(policy, resourceEpoch=selected['resourceEpoch']), ensure_ascii=False, indent=2) + '\n')
    target = ROOT / SNAPSHOT
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_bytes(encoded(selected))
    print(f'Resource snapshot: {commit}; epoch {selected["resourceEpoch"]}')
    return selected


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('command', choices=('select', 'apply'))
    parser.add_argument('snapshot', type=Path, nargs='?')
    args = parser.parse_args()
    if args.command == 'apply' and args.snapshot is None:
        parser.error('apply requires a snapshot file')
    update(json.loads(args.snapshot.read_bytes()) if args.command == 'apply' else None)


if __name__ == '__main__':
    main()

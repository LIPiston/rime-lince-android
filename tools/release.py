#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Validate release identity and assemble the assets used by GitHub workflows."""
import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import subprocess
import sys
import tarfile
import time
import zipfile
import io

import source_delivery
from lince.rebuild_native import guide as rebuild_guide

ROOT = Path(__file__).resolve().parents[1]
ABI_IDS = {'armeabi-v7a': 1, 'arm64-v8a': 2, 'x86': 3, 'x86_64': 4}
TAG = re.compile(r'(?P<base>(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)'
                 r'(?:-hotfix\.[1-9]\d*)?)(?:-(?P<prerelease>alpha|beta|rc)\.[1-9]\d*)?')
APPLICATION_ID = 'io.github.lipiston.rimelince'
CONTRIBUTORS = '## 本次更新贡献者'
RESOURCE_SUBMODULE = 'rime/rime-lince'
RESOURCE_SELECTION = Path('build/lince/resource-selection.json')
COMMIT_SHA = re.compile(r'[a-f0-9]{40}')


def run(*command):
    return subprocess.check_output(command, cwd=ROOT, text=True).strip()


def read(path):
    return json.loads(path.read_text(encoding='utf-8'))


def write(path, data):
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2, sort_keys=True) + '\n', encoding='utf-8')


def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def versions():
    text = (ROOT / 'build-logic/convention/src/main/kotlin/Versions.kt').read_text()
    def value(name):
        match = re.search(r'const val ' + name + r' = (?:"([^"]+)"|(\d+))', text)
        if match is None:
            raise ValueError('Cannot read pinned build version: ' + name)
        return match[1] or match[2]
    return value


def tag_version(tag, channel=None):
    match = TAG.fullmatch(tag)
    if match is None:
        raise ValueError('Expected X.Y.Z or X.Y.Z-hotfix.N, optionally followed by -{alpha,beta,rc}.N (without a v prefix)')
    version = match[0]
    actual = 'prerelease' if match['prerelease'] else 'stable'
    if channel is not None and channel != actual:
        raise ValueError('Tag does not match requested release channel')
    if match['base'] != versions()('baseVersionName'):
        raise ValueError('Tag does not match Versions.baseVersionName')
    return version


def identity(tag, channel, github_output):
    version = tag_version(tag, channel)
    commit = run('git', 'rev-parse', 'HEAD')
    if run('git', 'rev-parse', f'refs/tags/{tag}^{{commit}}') != commit:
        raise ValueError('Checkout is not the requested tag')
    subprocess.run(['git', 'merge-base', '--is-ancestor', commit, 'refs/remotes/origin/main'], cwd=ROOT, check=True)
    data = dict(version=version, commit=commit, timestamp=str(int(run('git', 'show', '-s', '--format=%ct', commit)) * 1000))
    if github_output:
        with github_output.open('a', encoding='utf-8') as stream:
            stream.write(''.join(f'{key}={value}\n' for key, value in data.items()))
    print(json.dumps(data))


def github_repository():
    repository = os.environ['GITHUB_REPOSITORY']
    if not re.fullmatch(r'[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+', repository):
        raise ValueError('Invalid GitHub repository')
    return repository


def changelog(tag, output):
    if TAG.fullmatch(tag) is None:
        raise ValueError('Invalid release tag')
    repository = github_repository()
    commit = run('git', 'rev-parse', 'HEAD')
    if run('git', 'rev-parse', f'refs/tags/{tag}^{{commit}}') != commit:
        raise ValueError('Checkout is not the requested tag')
    try:
        text = commit_changelog(tag, repository, commit)
    except (OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError) as error:
        print(f'Automatic changelog generation failed: {error}', file=sys.stderr)
        text = '## 更新日志\n\n请自行添加本版本的更新内容。\n'
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(text, encoding='utf-8')


def release_order(tag):
    """Order a numbered hotfix after its base release and before the next X.Y.Z."""
    base = TAG.fullmatch(tag)['base']
    core, _, hotfix = base.partition('-hotfix.')
    return (*map(int, core.split('.')), int(hotfix or 0))


def markdown_text(value):
    return re.sub(r'([\\`*{}\[\]()<>_!|])', r'\\\1', value)


def resource_commit(value):
    if not isinstance(value, str) or COMMIT_SHA.fullmatch(value) is None:
        raise ValueError('Invalid rime-lince commit SHA-1')
    return value


def resource_repository(value):
    """Accept only a plain HTTPS GitHub owner/repo URL for generated links."""
    if not isinstance(value, str):
        raise ValueError('Invalid rime-lince repository URL')
    match = re.fullmatch(r'https://github\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)', value)
    if match is None:
        raise ValueError('Invalid rime-lince repository URL')
    owner, repository = match.groups()
    if (re.fullmatch(r'[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?', owner) is None or
            '--' in owner or len(repository) > 104):
        raise ValueError('Invalid rime-lince repository URL')
    repository = repository.removesuffix('.git')
    if not repository or len(repository) > 100 or repository in ('.', '..'):
        raise ValueError('Invalid rime-lince repository URL')
    return f'https://github.com/{owner}/{repository}'


def gitlink(android_commit):
    resource_commit(android_commit)
    record = run('git', 'ls-tree', android_commit, RESOURCE_SUBMODULE)
    fields = record.split('\t', 1)
    metadata = fields[0].split() if len(fields) == 2 else []
    if len(metadata) != 3 or metadata[:2] != ['160000', 'commit'] or fields[1] != RESOURCE_SUBMODULE:
        raise ValueError(f'Missing {RESOURCE_SUBMODULE} gitlink at {android_commit}')
    return resource_commit(metadata[2])


def current_resource(android_commit):
    snapshot = ROOT / RESOURCE_SELECTION
    if snapshot.is_file():
        try:
            selection = read(snapshot)
            return resource_commit(selection['commit']), resource_repository(selection['repository'])
        except (OSError, ValueError, KeyError, TypeError, json.JSONDecodeError) as error:
            print(f'Cannot read current resource selection; falling back to the Android gitlink: {error}',
                  file=sys.stderr)
    policy = read(ROOT / 'rime/bundle-policy.json')
    repository = resource_repository(policy['repository'])
    return gitlink(android_commit), repository


def previous_release_resource(repository, tag):
    """Read the resource snapshot attached to a previously published release."""
    release = json.loads(run('gh', 'api', f'repos/{github_repository()}/releases/tags/{tag}'))
    if not isinstance(release, dict):
        raise ValueError('previous release response is not an object')
    assets = release.get('assets')
    if not isinstance(assets, list):
        raise ValueError('previous release has no valid asset list')
    matches = [asset for asset in assets if isinstance(asset, dict) and
               asset.get('name') == 'resource-selection.json']
    if len(matches) != 1:
        raise ValueError('previous release has no unique resource-selection.json asset')
    asset_id = matches[0].get('id')
    if not isinstance(asset_id, int) or isinstance(asset_id, bool) or asset_id <= 0:
        raise ValueError('previous resource-selection asset has an invalid ID')
    selection = json.loads(run('gh', 'api', f'repos/{github_repository()}/releases/assets/{asset_id}',
                               '-H', 'Accept: application/octet-stream'))
    selected_repository = resource_repository(selection['repository'])
    if selected_repository != repository:
        raise ValueError('previous release uses a different rime-lince repository')
    return resource_commit(selection['commit'])


def resource_changelog(previous_tag, previous_android_commit, current_android_commit):
    heading = '### 词库与方案资源（rime-lince）'
    try:
        current, repository = current_resource(current_android_commit)
    except (OSError, ValueError, KeyError, TypeError, json.JSONDecodeError,
            subprocess.SubprocessError) as error:
        print(f'Cannot read current rime-lince commit; keeping Android changelog: {error}', file=sys.stderr)
        return [heading, '', '无法读取本次资源提交，未列出资源变更。', '']

    try:
        previous = previous_release_resource(repository, previous_tag)
    except (OSError, ValueError, KeyError, TypeError, json.JSONDecodeError,
            subprocess.SubprocessError) as error:
        print(f'Cannot read previous release resource snapshot; falling back to its tag gitlink: {error}',
              file=sys.stderr)
        try:
            previous = gitlink(previous_android_commit)
        except (OSError, ValueError, subprocess.SubprocessError) as fallback_error:
            print(f'Cannot read previous rime-lince gitlink: {fallback_error}', file=sys.stderr)
            return [heading, '', '无法读取上一版资源提交，未列出资源变更。', '']

    if previous == current:
        return [heading, '', '此范围内词库与方案资源没有新增提交。', '']

    url = repository
    revision = f'{previous}..{current}'
    compare = f'[资源完整差异]({url}/compare/{previous}...{current})'
    source = ROOT / RESOURCE_SUBMODULE
    check = subprocess.run(['git', '-C', str(source), 'merge-base', '--is-ancestor', previous, current],
                           cwd=ROOT, text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if check.returncode != 0:
        reason = '提交对象缺失或上一版资源提交不是本次资源提交的祖先'
        detail = check.stderr.strip()
        print(f'Cannot list rime-lince range {revision}: {reason}' + (f': {detail}' if detail else ''),
              file=sys.stderr)
        return [heading, '', f'资源提交范围 `{revision}` 因{reason}无法列出明细。', compare, '']

    try:
        records = run('git', '-C', str(source), 'log', '--reverse', '--topo-order',
                      '--format=%H%x00%s', revision, '--')
        entries = []
        for record in records.splitlines():
            sha, separator, subject = record.partition('\0')
            if not separator:
                raise ValueError('Malformed rime-lince log record')
            sha = resource_commit(sha)
            subject = markdown_text(''.join(' ' if ord(char) < 0x20 else char for char in subject))
            entries.append(f'- {subject} ([`{sha[:9]}`]({url}/commit/{sha}))')
        if not entries:
            raise ValueError('No commits found for a non-empty rime-lince range')
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        print(f'Cannot list rime-lince range {revision}: {error}', file=sys.stderr)
        return [heading, '', f'资源提交范围 `{revision}` 无法安全列出明细。', compare, '']
    return [heading, '', *entries, '', compare, '']


def contributor_links(repository, commits, authors):
    owner, repo = repository.split('/')
    accounts = {}
    # Resolve only authors of commits in the changelog, including co-authors.
    for start in range(0, len(commits), 40):
        fields = ' '.join(
            f'c{i}:object(oid:"{sha}"){{... on Commit{{authors(first:100){{nodes{{email user{{login}}}}}}}}}}'
            for i, sha in enumerate(commits[start:start + 40]))
        query = f'query{{repository(owner:"{owner}",name:"{repo}"){{{fields}}}}}'
        try:
            data = json.loads(run('gh', 'api', 'graphql', '-f', f'query={query}'))
            for commit in data['data']['repository'].values():
                if not commit:
                    continue
                for actor in commit['authors']['nodes']:
                    login = (actor.get('user') or {}).get('login')
                    if login and re.fullmatch(r'[A-Za-z0-9_-]+', login):
                        accounts[actor['email'].lower()] = login
        except (subprocess.CalledProcessError, ValueError, KeyError, TypeError, AttributeError):
            print('GitHub contributor lookup failed; using Git names where needed.', file=sys.stderr)
            break
    avatars, labels = {}, {}
    for line in authors.splitlines():
        identity = line.partition('\t')[2]
        name, _, email = identity.rpartition(' <')
        login = accounts.get(email.rstrip('>').lower())
        if login:
            profile = f'https://github.com/{login}'
            avatars[login] = f'[![{login}]({profile}.png?size=64)]({profile})'
            labels[login] = f'[@{login}]({profile})'
        elif name:
            labels[identity] = markdown_text(name)
    return (' '.join(avatars.values()) + '\n\n' if avatars else '') + '、'.join(dict.fromkeys(labels.values()))


def commit_changelog(tag, repository, commit):
    resource_commit(commit)
    version = release_order(tag)
    pages = json.loads(run('gh', 'api', f'repos/{repository}/releases?per_page=100', '--paginate', '--slurp'))
    candidates = []
    for page in pages:
        for item in page:
            previous = item['tag_name']
            if item['draft'] or item['prerelease'] or not item['published_at']:
                continue
            match = TAG.fullmatch(previous)
            if match is None or match['prerelease']:
                continue
            previous_version = release_order(previous)
            if previous_version < version:
                candidates.append((previous_version, previous))
    for _, previous in sorted(candidates, reverse=True):
        base = run('git', 'rev-parse', f'refs/tags/{previous}^{{commit}}')
        ancestry = subprocess.run(['git', 'merge-base', '--is-ancestor', base, commit], cwd=ROOT)
        if ancestry.returncode == 0:
            break
        if ancestry.returncode != 1:
            ancestry.check_returncode()
    else:
        raise ValueError('No previous published stable release on this history; provide release notes manually')
    resource_commit(base)
    revision = f'{base}..{commit}'
    records = run('git', 'log', '--reverse', '--topo-order', '--format=%H%x00%s', revision, '--')
    url = f'https://github.com/{repository}'
    lines = ['## 更新日志', '', f'自正式版 `{previous}` 至 `{tag}` 的提交：', '']
    for record in records.splitlines():
        sha, subject = record.split('\0', 1)
        sha = resource_commit(sha)
        subject = markdown_text(''.join(' ' if ord(char) < 0x20 else char for char in subject))
        lines.append(f'- {subject} ([`{sha[:9]}`]({url}/commit/{sha}))')
    if not records:
        lines.append('此范围内没有新增提交。')
    lines.extend(['', f'[完整差异]({url}/compare/{base}...{commit})', ''])
    lines.extend(resource_changelog(previous, base, commit))
    try:
        authors = run('git', 'shortlog', '-se', '--group=author', '--group=trailer:co-authored-by', revision, '--')
    except subprocess.CalledProcessError as error:
        print(f'Cannot list contributors: {error}', file=sys.stderr)
        authors = ''
    if authors:
        commits = [record.split('\0', 1)[0] for record in records.splitlines()]
        credits = contributor_links(repository, commits, authors)
        if credits:
            lines.extend([CONTRIBUTORS, '', credits, ''])
    return '\n'.join(lines)


def normalized_certificate(value):
    value = value.replace(':', '').lower()
    if not re.fullmatch(r'[a-f0-9]{64}', value):
        raise ValueError('RELEASE_CERT_SHA256 must be the 64-digit signing certificate SHA-256')
    return value


def apk_source_identity(path):
    with zipfile.ZipFile(path) as archive:
        runtime_bytes = archive.read('assets/bundled/maven-licenses/runtime-components.json')
        sdk_bytes = archive.read('assets/bundled/rime-sdk-manifest.json')
        sdk_sources = {abi: archive.read(f'assets/bundled/rime-sdk-sources/{abi}/source-manifest.json')
                       for abi in ABI_IDS}
        resource_bytes = archive.read('assets/bundled/rime-lince/manifest.json')
    return runtime_bytes, sdk_bytes, sdk_sources, resource_bytes


def stage_apk(abi, output):
    version = os.environ['BUILD_VERSION_NAME']
    tag_version(version)
    commit = os.environ['BUILD_COMMIT_HASH']
    if run('git', 'rev-parse', 'HEAD') != commit:
        raise ValueError('Build commit differs from checkout')
    candidates = list((ROOT / 'app/build/outputs/apk/release').glob('*.apk'))
    if len(candidates) != 1:
        raise ValueError('Expected exactly one Release APK per ABI job')
    apk = candidates[0]
    sdk = Path(os.environ['ANDROID_HOME']) / 'build-tools' / versions()('defaultBuildTools')
    certificates = run(str(sdk / 'apksigner'), 'verify', '--verbose', '--print-certs', str(apk))
    actual = re.findall(r'^Signer #\d+ certificate SHA-256 digest: ([a-fA-F0-9]+)$', certificates, re.M)
    expected = normalized_certificate(os.environ['RELEASE_CERT_SHA256'])
    if [normalized_certificate(item) for item in actual] != [expected] or 'CN=Android Debug' in certificates:
        raise ValueError('APK certificate differs from the pinned release identity')
    badging = run(str(sdk / 'aapt'), 'dump', 'badging', str(apk))
    package = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging, re.M)
    code = int(versions()('baseVersionCode')) * 10 + ABI_IDS[abi]
    if package is None or package.groups() != (APPLICATION_ID, str(code), version) or 'application-debuggable' in badging:
        raise ValueError('APK package/version/debuggability differs from release inputs')
    with zipfile.ZipFile(apk) as archive:
        abis = {name.split('/')[1] for name in archive.namelist() if name.startswith('lib/') and name.endswith('.so')}
        manifest_bytes = archive.read('assets/bundled/rime-lince/manifest.json')
    if abis != {abi}:
        raise ValueError('APK ABI differs from matrix entry')
    runtime_bytes, sdk_bytes, sdk_sources, _ = apk_source_identity(apk)
    runtime = json.loads(runtime_bytes)
    if runtime.get('androidCommit') != commit:
        raise ValueError('APK Maven inventory differs from build commit')
    if source_delivery.sha(sdk_bytes) != source_delivery.SDK_PROVENANCE['manifestSha256']:
        raise ValueError('APK SDK provenance differs from verified source-delivery pin')
    manifest = json.loads(manifest_bytes)
    if manifest['dirty']:
        raise ValueError('APK contains dirty resource provenance')
    output.mkdir(parents=True, exist_ok=True)
    target = output / f'rime-lince-{version}-{abi}.apk'
    shutil.copyfile(apk, target)
    (output / f'resources-{abi}.json').write_bytes(manifest_bytes)
    write(output / f'apk-{abi}.json', dict(abi=abi, version=version, versionCode=code, commit=commit,
        applicationId=APPLICATION_ID, certificateSha256=expected, file=target.name, sha256=digest(target),
        mavenRuntimeSha256=source_delivery.sha(runtime_bytes), sdkManifestSha256=source_delivery.sha(sdk_bytes),
        sdkSourceManifestSha256={abi: source_delivery.sha(data) for abi, data in sdk_sources.items()},
        resourceManifestSha256=hashlib.sha256(manifest_bytes).hexdigest(),
        resourceCommit=manifest['commit'], resourceContentSha256=manifest['contentSha256']))


def pack(directory, target):
    # These inputs are generated source-only directories, never the whole build tree.
    with tarfile.open(target, 'w:gz') as archive:
        archive.add(directory, arcname=directory.name)


def archive_entries(path):
    with tarfile.open(path, 'r:gz') as archive:
        entries = {}
        roots = set()
        for member in archive.getmembers():
            name = member.name
            parts = PurePosixPath(name)
            if parts.is_absolute() or any(part in ('', '.', '..') for part in parts.parts):
                raise ValueError('Unsafe path in source archive')
            if member.issym() or member.islnk() or not (member.isfile() or member.isdir()):
                raise ValueError('Unsupported entry in source archive')
            if member.isfile():
                if name in entries:
                    raise ValueError('Duplicate file in source archive: ' + name)
                entries[name] = archive.extractfile(member).read()
                roots.add(parts.parts[0])
        if len(roots) != 1:
            raise ValueError('Source archive must have one root directory')
        return next(iter(roots)) + '/', entries


def tracked_source_records(commit):
    raw = subprocess.check_output(['git', 'ls-tree', '-rz', commit], cwd=ROOT)
    return {path.decode(): metadata.decode().split() for metadata, path in
            (entry.split(b'\t', 1) for entry in raw.split(b'\0') if entry)}


def blob_id(data):
    return hashlib.sha1(b'blob ' + str(len(data)).encode() + b'\0' + data).hexdigest()


def git_object_id(kind, data):
    return hashlib.sha1(kind.encode() + b' ' + str(len(data)).encode() + b'\0' + data).hexdigest()


def git_tree_id(records):
    tree = {}
    for path, record in records.items():
        source_delivery.safe_path(path)
        node = tree
        parts = path.split('/')
        for part in parts[:-1]:
            node = node.setdefault(part, {})
        node[parts[-1]] = (record['mode'], record['object'])
    def encode(node):
        result = []
        for name, value in node.items():
            mode, object_id = ('40000', encode(value)) if isinstance(value, dict) else value
            result.append((name + ('/' if mode == '40000' else ''),
                           mode.encode() + b' ' + name.encode() + b'\0' + bytes.fromhex(object_id)))
        return git_object_id('tree', b''.join(data for _, data in sorted(result)))
    return encode(tree)


def verify_android_sources(path, commit, selected):
    prefix, entries = archive_entries(path)
    marker_name = prefix + 'SOURCE_ARCHIVE.json'
    if marker_name not in entries:
        raise ValueError('Android source archive has no SOURCE_ARCHIVE.json')
    marker_bytes = entries[marker_name]
    marker = json.loads(marker_bytes)
    if marker.get('androidHead') != commit or marker.get('resourceSelection') != selected:
        raise ValueError('Android source archive differs from the tagged checkout/snapshot')
    files = marker.get('files')
    if not isinstance(files, dict) or set(entries) != {marker_name} | {prefix + name for name in files}:
        raise ValueError('Android source archive file inventory differs from its manifest')
    for name, record in files.items():
        data = entries[prefix + name]
        if hashlib.sha256(data).hexdigest() != record.get('sha256') or len(data) != record.get('size'):
            raise ValueError('Android source archive file/hash mismatch: ' + name)
    tagged = tracked_source_records(commit)
    expected_files = {name for name, record in tagged.items() if record[1] == 'blob'}
    actual_files = {name for name in files if not any(name.startswith(sub + '/')
                    for sub, record in tagged.items() if record[1] == 'commit')}
    if actual_files != expected_files:
        raise ValueError('Android source archive omits/adds tagged files')
    for name in expected_files:
        data = entries[prefix + name]
        if blob_id(data) == tagged[name][2]:
            continue
        if tagged[name][0] == '120000':
            import posixpath
            target = posixpath.normpath(posixpath.join(posixpath.dirname(name), run('git', 'show', commit + ':' + name)))
            if target not in tagged or tagged[target][1] != 'blob' or blob_id(data) != tagged[target][2]:
                raise ValueError('Materialized source alias differs from tagged target: ' + name)
        elif name == 'rime/bundle-policy.json':
            original = json.loads(run('git', 'show', commit + ':' + name))
            expected = dict(original, resourceEpoch=selected['resourceEpoch'])
            if json.loads(data) != expected:
                raise ValueError('Android source policy has changes beyond frozen resource epoch')
        elif blob_id(data) != tagged[name][2]:
            raise ValueError('Android source differs from tagged Git object: ' + name)
    submodules = marker.get('submodules', {})
    if set(submodules) != {name for name, record in tagged.items() if record[1] == 'commit'}:
        raise ValueError('Android source submodule inventory differs from tagged Gitlinks')
    policy = json.loads(entries[prefix + 'rime/bundle-policy.json'])
    for name, record in submodules.items():
        expected_commit = selected['commit'] if name == RESOURCE_SUBMODULE else tagged[name][2]
        raw_commit = record.get('gitCommit', '').encode()
        if record.get('commit') != expected_commit or git_object_id('commit', raw_commit) != expected_commit:
            raise ValueError('Submodule commit object does not match expected commit: ' + name)
        tree = record.get('gitFiles', {})
        if not raw_commit.startswith(('tree ' + git_tree_id(tree) + '\n').encode()):
            raise ValueError('Submodule source tree differs from its commit: ' + name)
        omitted = record.get('omittedFiles', {})
        if set(omitted) != (set(policy['excludedFiles']) & set(tree) if name == RESOURCE_SUBMODULE else set()):
            raise ValueError('Submodule omission policy mismatch: ' + name)
        expanded = {path[len(name) + 1:] for path in files if path.startswith(name + '/')}
        if expanded != set(tree) - set(omitted):
            raise ValueError('Submodule source file coverage mismatch: ' + name)
        for relative in expanded:
            data = entries[prefix + name + '/' + relative]
            if tree[relative]['kind'] != 'blob' or blob_id(data) != tree[relative]['object']:
                raise ValueError('Submodule source differs from Git object: ' + name + '/' + relative)
    lock_bytes = entries.get(prefix + 'native/rime-sdk.lock.json')
    if lock_bytes is None:
        raise ValueError('Android source archive lacks the native SDK lock')
    return marker, hashlib.sha256(marker_bytes).hexdigest(), lock_bytes


def verify_native_sources(path, android_lock_bytes):
    prefix, entries = archive_entries(path)
    sums_name = prefix + 'SHA256SUMS'
    materials_name = prefix + 'SOURCE_MATERIALS.json'
    if sums_name not in entries or materials_name not in entries:
        raise ValueError('Native source archive lacks its inventory')
    records = {}
    for line in entries[sums_name].decode('utf-8').splitlines():
        match = re.fullmatch(r'([a-f0-9]{64})  ([A-Za-z0-9_./-]+)', line)
        if match is None or match[2] in records:
            raise ValueError('Invalid native source checksum inventory')
        safe = PurePosixPath(match[2])
        if safe.is_absolute() or any(part in ('', '.', '..') for part in safe.parts):
            raise ValueError('Unsafe native source checksum path')
        records[match[2]] = match[1]
    actual = {name[len(prefix):]: hashlib.sha256(data).hexdigest() for name, data in entries.items()
              if name not in (sums_name,)}
    if records != actual:
        raise ValueError('Native source inventory/checksums differ')
    materials_bytes = entries[materials_name]
    materials = json.loads(materials_bytes)
    lock_path = 'android-sdk.lock.json'
    lock = entries.get(prefix + lock_path)
    if lock is None or lock != android_lock_bytes:
        raise ValueError('Native source SDK lock differs from Android source lock')
    if materials.get('formatVersion') != 2:
        raise ValueError('Native source schema is not finalized')
    lock_manifest = json.loads(lock)
    pinned = source_delivery.SDK_PROVENANCE
    if lock_manifest.get('sha256') != pinned['archiveSha256'] or lock_manifest.get('librime_commit') != pinned['commit']:
        raise ValueError('Native SDK lock differs from verified source-delivery pin')
    if (hashlib.sha256(lock).hexdigest() != materials.get('sdkLockSha256') or
            lock_manifest.get('librime_commit') != materials.get('sdkCommit')):
        raise ValueError('Native source lock/commit identity mismatch')
    source_manifest_bytes = entries.get(prefix + 'sdk-source-manifest.json')
    if (source_manifest_bytes is None or
            hashlib.sha256(source_manifest_bytes).hexdigest() != materials.get('sourceManifestSha256')):
        raise ValueError('Native SDK source manifest hash mismatch')
    if source_delivery.sha(source_manifest_bytes) != pinned['sourceManifestSha256']['arm64-v8a']:
        raise ValueError('Native SDK source inventory differs from locked ARM64 provenance')
    source_manifest = json.loads(source_manifest_bytes)
    prepared_bytes = entries[prefix + 'prepared-sdk-manifest.json']
    if source_delivery.sha(prepared_bytes) != pinned['manifestSha256']:
        raise ValueError('Native prepared SDK manifest differs from verified locked asset')
    prepared_manifest = json.loads(prepared_bytes)
    for abi, expected in pinned['sourceManifestSha256'].items():
        data = entries.get(prefix + 'sdk-source-manifests/' + abi + '.json')
        if data is None or source_delivery.sha(data) != expected:
            raise ValueError('Native per-ABI provenance differs from locked SDK: ' + abi)
    for name, expected in prepared_manifest['files'].items():
        if name.startswith('licenses/'):
            data = entries.get(prefix + 'sdk-licenses/' + name[len('licenses/'):])
            if data is None or source_delivery.sha(data) != expected:
                raise ValueError('Native original license is missing/changed: ' + name)
    if (source_manifest.get('librime_commit') != materials['sdkCommit'] or
            prepared_manifest.get('librime_commit') != materials['sdkCommit'] or
            source_manifest.get('sources_lock_sha256') != prepared_manifest.get('sources_lock_sha256')):
        raise ValueError('Prepared SDK provenance differs from source manifest')
    guide = entries.get(prefix + materials.get('rebuildGuide', ''))
    if (guide is None or source_delivery.sha(guide) != materials.get('rebuildGuideSha256') or
            guide != rebuild_guide(lock_manifest).encode('utf-8')):
        raise ValueError('Native rebuild instructions changed')
    script = entries.get(prefix + materials.get('rebuildScript', ''))
    if script is None or source_delivery.sha(script) != materials.get('rebuildScriptSha256') or script != (ROOT / 'tools/lince/rebuild_native.py').read_bytes():
        raise ValueError('Native executable rebuild recipe is missing/changed')
    archive_records = {item['component']: item for item in materials.get('archives', [])}
    if len(archive_records) != len(materials.get('archives', [])) or set(archive_records) != {'librime-and-downstream-build'} | set(source_manifest['sources']):
        raise ValueError('Native source component coverage mismatch')
    for item in materials.get('archives', []):
        data = entries.get(prefix + item['file'])
        if data is None or hashlib.sha256(data).hexdigest() != item.get('sha256'):
            raise ValueError('Native upstream source archive hash mismatch: ' + item.get('component', 'unknown'))
    core = archive_records.get('librime-and-downstream-build')
    expected_url = f'https://codeload.github.com/{lock_manifest["repository"]}/tar.gz/{pinned["commit"]}'
    if core is None or core['sha256'] != pinned['coreSourceSha256'] or core['url'] != expected_url:
        raise ValueError('Native source archive lacks the pinned librime source identity')
    with tarfile.open(fileobj=io.BytesIO(entries[prefix + core['file']]), mode='r:gz') as archive:
        lock_members = [item for item in archive.getmembers() if item.isfile() and
                        item.name.endswith('/downstream/android/sources.lock.json')]
        if len(lock_members) != 1 or hashlib.sha256(archive.extractfile(lock_members[0]).read()).hexdigest() != source_manifest.get('sources_lock_sha256'):
            raise ValueError('Pinned librime downstream source lock mismatch')
        for source in source_manifest.get('sources', {}).values():
            for patch in source.get('patches', []):
                matches = [item for item in archive.getmembers() if item.isfile() and
                           item.name.endswith('/downstream/android/patches/' + patch['file'])]
                if len(matches) != 1 or hashlib.sha256(archive.extractfile(matches[0]).read()).hexdigest() != patch['sha256']:
                    raise ValueError('Pinned native patch mismatch: ' + patch['file'])
    for component, source in source_manifest.get('sources', {}).items():
        item = archive_records.get(component)
        if item is None or item.get('sha256') != source.get('sha256') or item.get('url') != source.get('url'):
            raise ValueError('Native dependency source is missing or mismatched: ' + component)
    return materials, hashlib.sha256(materials_bytes).hexdigest()


def source_coverage(commit, selected, android_sha, native_sha, maven_sha,
                    android_manifest_sha, native_manifest_sha, maven_manifest, maven_manifest_bytes,
                    native_manifest):
    missing = [item['coordinate'] for item in maven_manifest['components']
               if not item.get('sources') and not item.get('sourceForms')]
    count = len(maven_manifest['components'])
    return dict(
        commit=commit, resourceSelection=selected,
        androidSourcesSha256=android_sha, nativeSourcesSha256=native_sha, mavenSourcesSha256=maven_sha,
        androidSourceManifestSha256=android_manifest_sha,
        nativeSourceMaterialsSha256=native_manifest_sha,
        mavenManifestSha256=hashlib.sha256(maven_manifest_bytes).hexdigest(),
        mavenComponents=count, sourceCoveredMavenComponents=count,
        componentsWithoutCorrespondingSource=missing,
        desugarUpstreamCommit=source_delivery.UPSTREAM.get(source_delivery.DESUGAR_COORDINATE, {}).get('commit'),
        okhttpUpstreamCommit=source_delivery.UPSTREAM.get(source_delivery.PSL_COORDINATE, {}).get('commit'),
        sdkCommit=native_manifest['sdkCommit'],
        scope='Android sources and expanded submodules; exact SDK sources, patches, build guide; '
              'all Maven runtime binaries and corresponding published or pinned upstream source forms')


def source_materials(output):
    output.mkdir(parents=True, exist_ok=True)
    subprocess.run([sys.executable, '-B', str(ROOT / 'tools/lince/source_archive.py'), 'create',
                    str(output / 'android-sources.tar.gz')], check=True, cwd=ROOT)
    maven = ROOT / 'app/build/release-maven-sources'
    native = ROOT / 'build/release-native-sources'
    if not (native / 'SOURCE_MATERIALS.json').is_file():
        raise ValueError('Source collection did not produce an inventory')
    subprocess.run([sys.executable, '-B', str(ROOT / 'tools/source_delivery.py'), 'collect',
                    '--directory', str(maven)], check=True, cwd=ROOT)
    pack(maven, output / 'maven-sources.tar.gz')
    pack(native, output / 'native-sources.tar.gz')
    selection = read(ROOT / 'build/lince/resource-selection.json')
    android = output / 'android-sources.tar.gz'
    android_manifest, android_manifest_sha, android_lock = verify_android_sources(
        android, run('git', 'rev-parse', 'HEAD'), selection)
    native_report, native_manifest_sha = verify_native_sources(output / 'native-sources.tar.gz', android_lock)
    maven_report, maven_manifest_bytes = source_delivery.verify_tar(output / 'maven-sources.tar.gz')
    coverage = source_coverage(
        run('git', 'rev-parse', 'HEAD'), selection, digest(android), digest(output / 'native-sources.tar.gz'),
        digest(output / 'maven-sources.tar.gz'), android_manifest_sha, native_manifest_sha,
        maven_report, maven_manifest_bytes, native_report)
    if coverage['componentsWithoutCorrespondingSource']:
        raise ValueError('Maven corresponding source is missing: ' +
                         ', '.join(coverage['componentsWithoutCorrespondingSource']))
    write(output / 'source-coverage.json', coverage)


def validate_assets(directory, tag, commit):
    version = tag_version(tag)
    selected = read(directory / 'resource-selection.json')
    if not re.fullmatch('[a-f0-9]{40}', selected['commit']) or not 0 < selected['resourceEpoch'] < 2**31:
        raise ValueError('Invalid selected resource identity')
    reports = [read(directory / f'apk-{abi}.json') for abi in ABI_IDS]
    certificates = set()
    manifests = set()
    runtime_sets = []
    for abi, report in zip(ABI_IDS, reports):
        if report['abi'] != abi or report['version'] != version or report['commit'] != commit:
            raise ValueError('APK matrix has inconsistent identity')
        if report['versionCode'] != int(versions()('baseVersionCode')) * 10 + ABI_IDS[abi]:
            raise ValueError('APK matrix has inconsistent version codes')
        certificates.add(normalized_certificate(report['certificateSha256']))
        expected_name = f'rime-lince-{version}-{abi}.apk'
        if report['file'] != expected_name or digest(directory / expected_name) != report['sha256']:
            raise ValueError('Staged APK changed')
        runtime_bytes, sdk_bytes, sdk_sources, resource_bytes = apk_source_identity(directory / expected_name)
        if (source_delivery.sha(runtime_bytes) != report.get('mavenRuntimeSha256') or
                source_delivery.sha(sdk_bytes) != report.get('sdkManifestSha256') or
                source_delivery.sha(sdk_bytes) != source_delivery.SDK_PROVENANCE['manifestSha256'] or
                {a: source_delivery.sha(data) for a, data in sdk_sources.items()} != report.get('sdkSourceManifestSha256') or
                report.get('sdkSourceManifestSha256') != source_delivery.SDK_PROVENANCE['sourceManifestSha256']):
            raise ValueError('APK source provenance changed or differs from pinned SDK')
        runtime = json.loads(runtime_bytes)
        if runtime.get('formatVersion') != 1 or runtime.get('androidCommit') != commit:
            raise ValueError('APK runtime inventory differs from tagged commit')
        runtime_sets.append(runtime['components'])
        manifest_path = directory / f'resources-{abi}.json'
        if resource_bytes != manifest_path.read_bytes():
            raise ValueError('APK resources differ from staged resource manifest')
        if digest(manifest_path) != report['resourceManifestSha256']:
            raise ValueError('Staged resource manifest changed')
        resource = read(manifest_path)
        if resource['commit'] != selected['commit'] or resource['resourceEpoch'] != selected['resourceEpoch'] or report['resourceCommit'] != selected['commit']:
            raise ValueError('APK resources differ from the selected release snapshot')
        manifests.add(report['resourceManifestSha256'])
    if len(certificates) != 1 or len(manifests) != 1:
        raise ValueError('ABIs have different signing certificates or resources')
    for name in ('android-sources.tar.gz', 'native-sources.tar.gz', 'maven-sources.tar.gz'):
        if not (directory / name).is_file() or (directory / name).stat().st_size == 0:
            raise ValueError('Missing source asset: ' + name)
    coverage = read(directory / 'source-coverage.json')
    if coverage['commit'] != commit or coverage['resourceSelection'] != selected:
        raise ValueError('Source materials do not match APK commit')
    source_manifest, source_manifest_sha, android_lock = verify_android_sources(
        directory / 'android-sources.tar.gz', commit, selected)
    if source_manifest['submodules']['rime/rime-lince']['commit'] != selected['commit']:
        raise ValueError('Android source archive differs from the selected release snapshot')
    native_manifest, native_manifest_sha = verify_native_sources(directory / 'native-sources.tar.gz', android_lock)
    maven_manifest, maven_manifest_bytes = source_delivery.verify_tar(directory / 'maven-sources.tar.gz')
    if maven_manifest.get('androidCommit') != commit or any(
            runtime != source_delivery.runtime_components(maven_manifest) for runtime in runtime_sets):
        raise ValueError('APK Maven component/version/hash coverage differs from source archive')
    expected_coverage = source_coverage(
        commit, selected, digest(directory / 'android-sources.tar.gz'),
        digest(directory / 'native-sources.tar.gz'), digest(directory / 'maven-sources.tar.gz'),
        source_manifest_sha, native_manifest_sha, maven_manifest, maven_manifest_bytes, native_manifest)
    if coverage != expected_coverage or coverage['componentsWithoutCorrespondingSource']:
        raise ValueError('Source coverage does not match archive contents and component obligations')
    return reports, coverage


def apk_downloads(tag, reports):
    base = f'https://github.com/{github_repository()}/releases/download/{tag}'
    files = {report['abi']: report['file'] for report in reports}
    devices = {
        'arm64-v8a': '大多数安卓手机和平板（推荐）',
        'armeabi-v7a': '32 位 ARM 设备',
        'x86_64': '64 位 x86 设备或模拟器',
        'x86': '32 位 x86 设备或模拟器',
    }
    rows = ['## APK 下载', '', '| 适用设备 | 下载链接 |', '| --- | --- |']
    for abi, device in devices.items():
        rows.append(f'| {device} | [{abi}]({base}/{files[abi]}) |')
    return '\n'.join(rows)


def version_manifest(directory, tag, reports, release_notes):
    base = f'https://github.com/{github_repository()}/releases/download/{tag}'
    assets = [
        dict(
            name=report['file'],
            browserDownloadUrl=f'{base}/{report["file"]}',
            sizeBytes=(directory / report['file']).stat().st_size,
            sha256=report['sha256'],
        )
        for report in reports
    ]
    match = TAG.fullmatch(tag.lstrip('v'))
    return dict(
        tagName=tag,
        releaseName=f'猞猁拼音 {tag}',
        releaseBody=release_notes,
        publishedAt=int(time.time() * 1000),
        draft=False,
        prerelease=bool(match['prerelease']) if match is not None else ('-' in tag.lstrip('v')),
        assets=assets,
    )


def finalize(directory, tag):
    commit = run('git', 'rev-parse', 'HEAD')
    reports, coverage = validate_assets(directory, tag, commit)
    write(directory / 'release-manifest.json', dict(tag=tag, commit=commit, apks=reports, sources=coverage))
    changes = (directory / 'CHANGELOG.md').read_text(encoding='utf-8').strip()
    if not changes:
        raise ValueError('Missing commit changelog')
    changes, _, authors = changes.partition(f'\n\n{CONTRIBUTORS}\n\n')
    credits = f'{CONTRIBUTORS}\n\n{authors}\n\n' if authors else ''
    notes = (changes + '\n\n---\n\n' + f'猞猁拼音 {tag}，用于非商业自用与免费分享。\n\n'
             f'源码提交：`{commit}`。按设备 ABI 选择 APK，使用 `SHA256SUMS` 核对附件。\n\n'
             f'资源提交：`{coverage["resourceSelection"]["commit"]}`；资源序号：{coverage["resourceSelection"]["resourceEpoch"]}。\n\n'
             '随附 Android、固定资源子模块、SDK 原生源码／补丁／重建重链接材料及全部 Maven 对应源形式；'
             '来源覆盖见 `source-coverage.json`，许可及交付说明见源码包 `docs/CREDITS.zh-CN.md`、'
             '`docs/notices/SOURCE_DELIVERY.md`。自动构建不包含真实设备验收。\n\n'
             f'{credits}{apk_downloads(tag, reports)}\n')
    (directory / 'RELEASE_NOTES.md').write_text(notes, encoding='utf-8')
    write(directory / 'version.json', version_manifest(directory, tag, reports, notes))
    assets = sorted(p for p in directory.iterdir() if p.name != 'SHA256SUMS')
    if any(not p.is_file() or p.is_symlink() or p.stat().st_size >= 2**31 for p in assets):
        raise ValueError('Release assets must be regular files smaller than 2 GiB')
    (directory / 'SHA256SUMS').write_text(''.join(f'{digest(p)}  {p.name}\n' for p in assets), encoding='utf-8')


def verify(directory, tag, commit):
    reports, coverage = validate_assets(directory, tag, commit)
    manifest = read(directory / 'release-manifest.json')
    if manifest != dict(tag=tag, commit=commit, apks=reports, sources=coverage):
        raise ValueError('Release manifest differs from staged assets')
    records = {}
    for line in (directory / 'SHA256SUMS').read_text().splitlines():
        match = re.fullmatch(r'([a-f0-9]{64})  ([A-Za-z0-9_.-]+)', line)
        if match is None or match[2] in records:
            raise ValueError('Invalid checksum inventory')
        records[match[2]] = match[1]
    actual = {p.name: digest(p) for p in directory.iterdir() if p.name != 'SHA256SUMS' and p.is_file() and not p.is_symlink()}
    if records != actual or len(actual) + 1 != len(list(directory.iterdir())):
        raise ValueError('Release asset inventory/checksums differ')
    print(f'Verified {tag} at {commit}: four signed APK records and source assets')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    command = commands.add_parser('identity')
    command.add_argument('--tag', required=True)
    command.add_argument('--channel', choices=('prerelease', 'stable'), required=True)
    command.add_argument('--github-output', type=Path)
    command = commands.add_parser('changelog')
    command.add_argument('--tag', required=True)
    command.add_argument('--output', type=Path, required=True)
    command = commands.add_parser('apk')
    command.add_argument('--abi', choices=ABI_IDS, required=True)
    command.add_argument('--output', type=Path, required=True)
    command = commands.add_parser('sources')
    command.add_argument('--output', type=Path, required=True)
    command = commands.add_parser('finalize')
    command.add_argument('--directory', type=Path, required=True)
    command.add_argument('--tag', required=True)
    command = commands.add_parser('verify')
    command.add_argument('directory', type=Path)
    command.add_argument('--tag', required=True)
    command.add_argument('--commit', required=True)
    args = parser.parse_args()
    if args.command == 'identity':
        identity(args.tag, args.channel, args.github_output)
    elif args.command == 'changelog':
        changelog(args.tag, args.output)
    elif args.command == 'apk':
        stage_apk(args.abi, args.output)
    elif args.command == 'sources':
        source_materials(args.output.resolve())
    elif args.command == 'finalize':
        finalize(args.directory, args.tag)
    else:
        verify(args.directory, args.tag, args.commit)


if __name__ == '__main__':
    main()

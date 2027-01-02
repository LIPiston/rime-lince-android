# SPDX-License-Identifier: LGPL-2.1-or-later
"""Regression checks for cross-job release identity and asset integrity."""
from pathlib import Path
import io
import json
import os
import re
import subprocess
import tempfile
import unittest
import zipfile
from unittest.mock import patch

import release
import source_delivery
from test_source_delivery import source_fixture, zip_bytes


@patch.dict(os.environ, GITHUB_REPOSITORY='test/repo')
class ReleaseTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.directory = Path(self.temporary.name)
        self.version = release.versions()('baseVersionName')
        self.tag = self.version + '-rc.1'
        self.commit = 'a' * 40
        self.certificate = 'b' * 64
        upstream = patch.object(source_delivery, 'UPSTREAM', {})
        upstream.start()
        self.addCleanup(upstream.stop)

    def fixture(self, prerelease=True):
        self.tag = self.version + '-rc.1' if prerelease else self.version
        (self.directory / 'CHANGELOG.md').write_text(
            '## 更新日志\n\n- 提交记录\n\n## 本次更新贡献者\n\nAlice、Test\n', encoding='utf-8')
        fixture = source_fixture(self.directory, self.commit)
        selected = fixture['selected']
        context = patch.object(source_delivery, 'SDK_PROVENANCE', fixture['pin'])
        context.start()
        self.addCleanup(context.stop)
        context = patch.object(release, 'tracked_source_records', return_value=fixture['tracked'])
        context.start()
        self.addCleanup(context.stop)
        release.write(self.directory / 'resource-selection.json', selected)
        for abi, index in release.ABI_IDS.items():
            apk = self.directory / f'rime-lince-{self.tag}-{abi}.apk'
            runtime = json.dumps(dict(formatVersion=1, androidCommit=self.commit,
                components=source_delivery.runtime_components(fixture['maven']))).encode()
            apk.write_bytes(zip_bytes({
                'assets/bundled/maven-licenses/runtime-components.json': runtime,
                'assets/bundled/rime-sdk-manifest.json': fixture['sdk'],
                'assets/bundled/rime-lince/manifest.json': json.dumps(selected, ensure_ascii=False, indent=2, sort_keys=True).encode() + b'\n',
                **{f'assets/bundled/rime-sdk-sources/{a}/source-manifest.json': fixture['sdk_sources'] for a in release.ABI_IDS}}))
            manifest = self.directory / f'resources-{abi}.json'
            release.write(manifest, selected)
            release.write(self.directory / f'apk-{abi}.json', dict(abi=abi, version=self.tag,
                versionCode=int(release.versions()('baseVersionCode')) * 10 + index, commit=self.commit,
                certificateSha256=self.certificate, file=apk.name, sha256=release.digest(apk),
                mavenRuntimeSha256=source_delivery.sha(runtime), sdkManifestSha256=fixture['pin']['manifestSha256'],
                sdkSourceManifestSha256=fixture['pin']['sourceManifestSha256'],
                resourceManifestSha256=release.digest(manifest), resourceCommit=selected['commit']))

    def test_version_manifest_prerelease_flag(self):
        self.assertFalse(release.version_manifest(Path('.'), '0.3.2', [], '')['prerelease'])
        self.assertFalse(release.version_manifest(Path('.'), '0.3.2-hotfix.1', [], '')['prerelease'])
        self.assertTrue(release.version_manifest(Path('.'), '0.3.2-hotfix.1-rc.1', [], '')['prerelease'])
        self.assertTrue(release.version_manifest(Path('.'), '0.3.2-rc.1', [], '')['prerelease'])

    def test_tags_and_channels(self):
        for channel in ('alpha', 'beta', 'rc'):
            self.assertEqual(release.tag_version(self.version + '-' + channel + '.1', 'prerelease'),
                             self.version + '-' + channel + '.1')
        self.assertEqual(release.tag_version(self.version, 'stable'), self.version)
        for tag in (self.version + '-rc.0', self.version + '\n', '01.2.3', '99.0.0',
                    'v' + self.version, 'v' + self.tag, '$(id)'):
            with self.subTest(tag=tag), self.assertRaises(ValueError):
                release.tag_version(tag)
        with self.assertRaises(ValueError):
            release.tag_version(self.tag, 'stable')
        with self.assertRaises(ValueError):
            release.tag_version(self.version, 'prerelease')

    def test_plain_and_hotfix_version_identity(self):
        for base in ('0.2.2', '0.2.2-hotfix.1', '0.2.2-hotfix.10'):
            with self.subTest(base=base), patch.object(release, 'versions', return_value=lambda key: base):
                self.assertEqual(release.tag_version(base, 'stable'), base)
                self.assertEqual(release.tag_version(base + '-rc.1', 'prerelease'), base + '-rc.1')
                for tag, channel in ((base, 'prerelease'), (base + '-rc.1', 'stable'),
                                     ('0.2.3-hotfix.1', 'stable')):
                    with self.assertRaises(ValueError):
                        release.tag_version(tag, channel)
        for tag in ('0.2.2-hotfix.0', '0.2.2-hotfix.01', '0.2.2-hotfix',
                    '0.2.2-hotfix.1.2', 'v0.2.2-hotfix.1', '0.2.2-hotfix.1\n'):
            with self.subTest(tag=tag), self.assertRaises(ValueError):
                release.tag_version(tag)

    def assert_downloads(self):
        notes = (self.directory / 'RELEASE_NOTES.md').read_text()
        body, table = notes.split('\n\n## APK 下载\n\n')
        changes = (self.directory / 'CHANGELOG.md').read_text()
        self.assertTrue(body.startswith(changes.split('## 本次更新贡献者')[0]))
        if '## 本次更新贡献者' in changes:
            self.assertEqual(body.count('## 本次更新贡献者'), 1)
            self.assertTrue(body.endswith('\n\n## 本次更新贡献者\n\nAlice、Test'))
        else:
            self.assertNotIn('## 本次更新贡献者', body)
        self.assertIn('docs/notices/SOURCE_DELIVERY.md', body)
        self.assertTrue(table.startswith('| 适用设备 | 下载链接 |\n| --- | --- |\n'))
        self.assertEqual(len(table.splitlines()), 2 + len(release.ABI_IDS))
        links = re.findall(r'\[([^]]+)\]\(([^)]+)\)', table)
        self.assertEqual(links[0][0], 'arm64-v8a')
        self.assertCountEqual(links, [(abi, f'https://github.com/test/repo/releases/download/{self.tag}/'
                                     f'rime-lince-{self.tag}-{abi}.apk') for abi in release.ABI_IDS])

    def test_stable_matrix_finalize_and_verify(self):
        self.fixture(prerelease=False)
        with patch.object(release, 'run', return_value=self.commit):
            release.finalize(self.directory, self.tag)
        release.verify(self.directory, self.tag, self.commit)
        self.assert_downloads()

    def test_matrix_finalize_and_verify(self):
        self.fixture()
        with patch.object(release, 'run', return_value=self.commit):
            release.finalize(self.directory, self.tag)
        release.verify(self.directory, self.tag, self.commit)
        self.assertIn('SHA256SUMS', {p.name for p in self.directory.iterdir()})
        self.assert_downloads()

    def test_fallback_notes_reach_release_body_and_checksums(self):
        self.fixture()
        with patch.object(release, 'run', return_value=self.commit), \
                patch.object(release, 'commit_changelog', side_effect=ValueError('No previous release')), \
                patch('sys.stderr', new_callable=io.StringIO):
            release.changelog(self.tag, self.directory / 'CHANGELOG.md')
            release.finalize(self.directory, self.tag)
        release.verify(self.directory, self.tag, self.commit)
        changes = (self.directory / 'CHANGELOG.md').read_text()
        self.assertEqual(changes, '## 更新日志\n\n请自行添加本版本的更新内容。\n')
        self.assert_downloads()
        self.assertIn('  CHANGELOG.md\n', (self.directory / 'SHA256SUMS').read_text())

    def test_missing_abi_is_rejected(self):
        self.fixture()
        (self.directory / 'apk-x86.json').unlink()
        with self.assertRaises(FileNotFoundError):
            release.validate_assets(self.directory, self.tag, self.commit)

    def test_different_selected_resources_or_source_snapshot_is_rejected(self):
        self.fixture()
        release.write(self.directory / 'resource-selection.json', dict(commit='e' * 40, resourceEpoch=8000003))
        with self.assertRaisesRegex(ValueError, 'selected release snapshot'):
            release.validate_assets(self.directory, self.tag, self.commit)
        self.fixture()
        path = self.directory / 'source-coverage.json'
        coverage = release.read(path)
        coverage['resourceSelection']['commit'] = 'e' * 40
        release.write(path, coverage)
        with self.assertRaisesRegex(ValueError, 'Source materials'):
            release.validate_assets(self.directory, self.tag, self.commit)

    def test_mixed_certificates_or_resources_are_rejected(self):
        for key, value in (('certificateSha256', 'c' * 64), ('resourceManifestSha256', 'c' * 64)):
            with self.subTest(key=key):
                self.fixture()
                path = self.directory / 'apk-x86.json'
                report = release.read(path)
                report[key] = value
                release.write(path, report)
                with self.assertRaises(ValueError):
                    release.validate_assets(self.directory, self.tag, self.commit)

    def test_changed_apk_or_source_identity_is_rejected(self):
        self.fixture()
        next(self.directory.glob('*.apk')).write_bytes(b'tampered')
        with self.assertRaises(ValueError):
            release.validate_assets(self.directory, self.tag, self.commit)
        self.fixture()
        release.write(self.directory / 'source-coverage.json', dict(commit='d' * 40))
        with self.assertRaises(ValueError):
            release.validate_assets(self.directory, self.tag, self.commit)

    def test_prepare_and_publish_reject_actual_apk_component_omission(self):
        for operation in ('finalize', 'verify'):
            with self.subTest(operation=operation):
                self.fixture()
                if operation == 'verify':
                    with patch.object(release, 'run', return_value=self.commit):
                        release.finalize(self.directory, self.tag)
                # Change actual APK inventories and update every self-reported digest.
                for abi in release.ABI_IDS:
                    path = self.directory / f'apk-{abi}.json'
                    report = release.read(path)
                    apk = self.directory / report['file']
                    with zipfile.ZipFile(apk) as archive:
                        contents = {name: archive.read(name) for name in archive.namelist()}
                    name = 'assets/bundled/maven-licenses/runtime-components.json'
                    runtime = json.loads(contents[name])
                    runtime['components'] = []
                    contents[name] = json.dumps(runtime).encode()
                    apk.write_bytes(zip_bytes(contents))
                    report['sha256'] = release.digest(apk)
                    report['mavenRuntimeSha256'] = source_delivery.sha(contents[name])
                    release.write(path, report)
                with patch.object(release, 'run', return_value=self.commit), self.assertRaisesRegex(ValueError, 'component/version/hash coverage'):
                    if operation == 'finalize':
                        release.finalize(self.directory, self.tag)
                    else:
                        release.verify(self.directory, self.tag, self.commit)

    def test_checksum_inventory_cannot_hide_extra_file(self):
        self.fixture()
        with patch.object(release, 'run', return_value=self.commit):
            release.finalize(self.directory, self.tag)
        (self.directory / 'extra.txt').write_text('unexpected')
        with self.assertRaises(ValueError):
            release.verify(self.directory, self.tag, self.commit)

    def test_incomplete_signing_identity_is_rejected(self):
        with self.assertRaises(ValueError):
            release.normalized_certificate('')
        self.assertEqual(release.normalized_certificate(':'.join(['BB'] * 32)), 'b' * 64)


class ChangelogTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.git('init', '-q', '-b', 'main')
        self.git('config', 'user.name', 'Test')
        self.git('config', 'user.email', 'test@example.invalid')
        self.resource_root = self.root / 'rime/rime-lince'
        self.resource_root.mkdir(parents=True)
        subprocess.run(['git', 'init', '-q', '-b', 'main', str(self.resource_root)], check=True)
        self.resource_git('config', 'user.name', 'Resource Test')
        self.resource_git('config', 'user.email', 'resource@example.invalid')
        self.resource_git('config', 'commit.gpgsign', 'false')
        self.resource_baseline = self.resource_commit('词库初始基线')
        self.tag_resource = self.resource_commit('resource: 上版标签中的资源')
        self.previous_release_resource = self.resource_commit('resource: 上版 Release 实际资源')
        self.current_resource = self.resource_commit('fix: GitHub [词库] <候选>')
        policy = self.root / 'rime/bundle-policy.json'
        policy.parent.mkdir(parents=True, exist_ok=True)
        policy.write_text(json.dumps(dict(repository='https://github.com/test/rime-lince.git')),
                          encoding='utf-8')
        self.git('add', 'rime/bundle-policy.json')
        self.set_gitlink(self.tag_resource)
        self.commit('继承的上游历史', '0.0.1')
        self.base = self.commit('上个正式版内容', '0.1.0')
        self.set_gitlink(self.current_resource)
        self.first = self.commit('feat: 新功能 [label] <script>', '0.1.1-rc.1')
        self.commit('fix: 修复问题', '0.1.2')  # A tag alone is not a published release.
        self.commit('ci: 构建调整', '0.1.3')
        self.commit('docs: 文档更新', '0.1.4')
        self.git('tag', '0.2.0')
        self.snapshot_path = self.root / 'build/lince/resource-selection.json'
        self.write_snapshot(self.current_resource)
        self.pages = [[self.published('0.0.1'), self.published('0.1.0')], [
            self.published('0.1.1-rc.1', prerelease=True),
            self.published('0.1.3', draft=True),
            self.published('0.1.4', prerelease=True),
            self.published('0.2.0'), self.published('1.0.0')]]
        self.api_error = None
        self.release_api_error = None
        self.release_asset_overrides = {
            '0.1.0': dict(commit=self.previous_release_resource,
                          repository='https://github.com/test/rime-lince.git')}
        self.downloaded_asset = None
        self.actors = []
        original_run = release.run

        def run(*command):
            if command[:3] == ('gh', 'api', 'graphql'):
                return json.dumps({'data': {'repository': {'c0': {'authors': {'nodes': self.actors}}}}})
            if command[:2] == ('gh', 'api') and len(command) == 3 and '/releases/tags/' in command[2]:
                if self.release_api_error:
                    raise self.release_api_error
                tag = command[2].rsplit('/', 1)[1]
                override = self.release_asset_overrides.get(tag, 'from_gitlink')
                self.downloaded_asset = None
                if isinstance(override, BaseException):
                    raise override
                if override == 'missing':
                    assets = []
                else:
                    if override == 'from_gitlink':
                        try:
                            previous_android = self.git('rev-parse', f'refs/tags/{tag}^{{commit}}')
                            selected = dict(commit=self.gitlink(previous_android),
                                            repository='https://github.com/test/rime-lince.git')
                        except (subprocess.CalledProcessError, ValueError):
                            selected = None
                    else:
                        selected = override
                    assets = [] if selected is None else [dict(id=101, name='resource-selection.json')]
                    self.downloaded_asset = selected
                return json.dumps(dict(assets=assets))
            if command[:2] == ('gh', 'api') and '/releases/assets/' in command[2]:
                if self.downloaded_asset is None:
                    raise subprocess.CalledProcessError(1, command, 'asset missing')
                return json.dumps(self.downloaded_asset)
            if command[0] == 'gh':
                self.assertEqual(command, ('gh', 'api', 'repos/test/repo/releases?per_page=100',
                                           '--paginate', '--slurp'))
                if self.api_error:
                    raise self.api_error
                return json.dumps(self.pages)
            return original_run(*command)

        self.enterContext(patch.object(release, 'ROOT', self.root))
        self.enterContext(patch.object(release, 'run', side_effect=run))
        self.enterContext(patch.dict(os.environ, GITHUB_REPOSITORY='test/repo'))
        self.errors = self.enterContext(patch('sys.stderr', new_callable=io.StringIO))
        self.output = self.root / 'generated/CHANGELOG.md'

    def git(self, *args):
        return subprocess.check_output(['git', *args], cwd=self.root, text=True, stderr=subprocess.PIPE).strip()

    def resource_git(self, *args):
        return subprocess.check_output(['git', '-C', str(self.resource_root), *args], text=True,
                                        stderr=subprocess.PIPE).strip()

    def resource_commit(self, subject):
        path = self.resource_root / 'resources.txt'
        with path.open('a', encoding='utf-8') as stream:
            stream.write(subject + '\n')
        self.resource_git('add', 'resources.txt')
        self.resource_git('commit', '-q', '-m', subject)
        return self.resource_git('rev-parse', 'HEAD')

    def set_gitlink(self, commit):
        self.git('update-index', '--add', '--cacheinfo', f'160000,{commit},rime/rime-lince')

    def gitlink(self, android_commit):
        fields = self.git('ls-tree', android_commit, 'rime/rime-lince').split('\t', 1)[0].split()
        return fields[2]

    def write_snapshot(self, commit, repository='https://github.com/test/rime-lince.git'):
        self.snapshot_path.parent.mkdir(parents=True, exist_ok=True)
        self.snapshot_path.write_text(json.dumps(dict(commit=commit, repository=repository)), encoding='utf-8')

    def commit(self, subject, tag):
        self.git('-c', 'commit.gpgsign=false', 'commit', '-q', '--allow-empty', '-m', subject)
        self.git('tag', tag)
        return self.git('rev-parse', 'HEAD')

    @staticmethod
    def published(tag, draft=False, prerelease=False):
        return dict(tag_name=tag, draft=draft, prerelease=prerelease, published_at='2026-12-20T00:00:00Z')

    def test_published_stable_range_pagination_and_markdown(self):
        release.changelog('0.2.0', self.output)
        text = self.output.read_text()
        self.assertIn('自正式版 `0.1.0` 至 `0.2.0`', text)
        self.assertNotIn('继承的上游历史', text)
        self.assertNotIn('上个正式版内容', text)
        self.assertIn(r'feat: 新功能 \[label\] \<script\>', text)
        self.assertIn('fix: 修复问题', text)
        self.assertIn(f'https://github.com/test/repo/commit/{self.first}', text)
        self.assertIn(f'/compare/{self.base}...', text)
        self.assertIn('### 词库与方案资源（rime-lince）', text)
        self.assertIn(r'fix: GitHub \[词库\] \<候选\>', text)
        self.assertIn(f'https://github.com/test/rime-lince/commit/{self.current_resource}', text)
        self.assertIn(f'https://github.com/test/rime-lince/compare/{self.previous_release_resource}...'
                      f'{self.current_resource}', text)
        self.assertNotIn('resource: 上版标签中的资源', text)
        self.assertNotIn('resource: 上版 Release 实际资源', text)
        self.assertLess(text.index('词库与方案资源'), text.index(release.CONTRIBUTORS))
        self.assertLess(text.index('新功能'), text.index('修复问题'))
        self.assertEqual(self.errors.getvalue(), '')

    def test_previous_release_without_resource_asset_falls_back_to_tag_gitlink(self):
        self.release_asset_overrides['0.1.0'] = 'missing'
        release.changelog('0.2.0', self.output)
        text = self.output.read_text()
        self.assertIn(f'https://github.com/test/rime-lince/compare/{self.tag_resource}...'
                      f'{self.current_resource}', text)
        self.assertIn('resource: 上版 Release 实际资源', text)
        self.assertIn('fix: GitHub', text)
        self.assertIn('falling back to its tag gitlink', self.errors.getvalue())
        self.assertIn('no unique resource-selection.json asset', self.errors.getvalue())

    def test_previous_release_resource_api_failure_falls_back_to_tag_gitlink(self):
        self.release_api_error = subprocess.CalledProcessError(1, ['gh', 'api'], 'not found')
        release.changelog('0.2.0', self.output)
        self.assertIn(f'/compare/{self.tag_resource}...{self.current_resource}', self.output.read_text())
        self.assertIn('falling back to its tag gitlink', self.errors.getvalue())

    def test_invalid_previous_snapshot_sha_falls_back_without_losing_android_log(self):
        self.release_asset_overrides['0.1.0'] = dict(
            commit='Z' * 40, repository='https://github.com/test/rime-lince.git')
        release.changelog('0.2.0', self.output)
        text = self.output.read_text()
        self.assertIn('fix: 修复问题', text)
        self.assertIn(f'/compare/{self.tag_resource}...{self.current_resource}', text)
        self.assertIn('Invalid rime-lince commit SHA-1', self.errors.getvalue())

    def test_equal_resource_commits_are_reported_explicitly(self):
        self.release_asset_overrides['0.1.0'] = dict(
            commit=self.current_resource, repository='https://github.com/test/rime-lince.git')
        release.changelog('0.2.0', self.output)
        text = self.output.read_text()
        self.assertIn('此范围内词库与方案资源没有新增提交。', text)
        self.assertNotIn('/commit/', text.split('### 词库与方案资源（rime-lince）', 1)[1])

    def test_invalid_current_snapshot_uses_current_gitlink(self):
        self.write_snapshot('invalid-sha')
        release.changelog('0.2.0', self.output)
        text = self.output.read_text()
        self.assertIn(f'https://github.com/test/rime-lince/commit/{self.current_resource}', text)
        self.assertIn('falling back to the Android gitlink', self.errors.getvalue())

    def test_missing_current_snapshot_falls_back_to_tag_gitlink(self):
        self.snapshot_path.unlink()
        release.changelog('0.2.0', self.output)
        text = self.output.read_text()
        self.assertIn(f'https://github.com/test/rime-lince/commit/{self.current_resource}', text)
        self.assertIn('### 词库与方案资源（rime-lince）', text)

    def test_resource_repository_url_is_validated_before_markdown_links(self):
        self.assertEqual(release.resource_repository('https://github.com/test/rime-lince.git'),
                         'https://github.com/test/rime-lince')
        for value in ('https://github.com/test/rime-lince/extra',
                      'https://github.com/test/rime-lince?query=1',
                      'https://github.com/test/rime-lince#fragment',
                      'https://user@github.com/test/rime-lince',
                      'https://github.com/test/rime-lince/../../evil'):
            with self.subTest(value=value), self.assertRaisesRegex(ValueError, 'repository URL'):
                release.resource_repository(value)

    def test_invalid_current_repository_uses_policy_and_preserves_log(self):
        self.write_snapshot(self.current_resource, 'https://github.com/test/rime-lince/../../evil')
        release.changelog('0.2.0', self.output)
        text = self.output.read_text()
        self.assertIn('fix: 修复问题', text)
        self.assertIn(f'https://github.com/test/rime-lince/commit/{self.current_resource}', text)
        self.assertIn('Invalid rime-lince repository URL', self.errors.getvalue())

    def test_non_ancestor_resource_range_keeps_android_changelog_and_compare_link(self):
        self.resource_git('checkout', '--orphan', 'unrelated')
        other = self.resource_root / 'unrelated.txt'
        other.write_text('unrelated resource history\n', encoding='utf-8')
        self.resource_git('add', '-A')
        self.resource_git('commit', '-q', '-m', 'resource: 不相关分支')
        unrelated = self.resource_git('rev-parse', 'HEAD')
        self.release_asset_overrides['0.1.0'] = dict(
            commit=unrelated, repository='https://github.com/test/rime-lince.git')
        release.changelog('0.2.0', self.output)
        text = self.output.read_text()
        self.assertIn('fix: 修复问题', text)
        self.assertIn(f'资源提交范围 `{unrelated}..{self.current_resource}`', text)
        self.assertIn(f'/compare/{unrelated}...{self.current_resource}', text)
        self.assertIn('不是本次资源提交的祖先', text)

    def test_missing_resource_objects_keeps_android_changelog(self):
        self.release_asset_overrides['0.1.0'] = dict(
            commit='e' * 40, repository='https://github.com/test/rime-lince.git')
        release.changelog('0.2.0', self.output)
        text = self.output.read_text()
        self.assertIn('fix: 修复问题', text)
        self.assertIn(f'`{"e" * 40}..{self.current_resource}`', text)
        self.assertIn('Cannot list rime-lince range', self.errors.getvalue())

    def test_resource_section_survives_finalize_before_contributors_and_downloads(self):
        self.git('config', 'user.name', 'Alice')
        self.git('config', 'user.email', 'alice@example.invalid')
        self.commit('feat: finalize resource section\n\nCo-authored-by: Test <test@example.invalid>',
                    '0.2.4-rc.1')
        release.changelog('0.2.4-rc.1', self.output)
        staged = ReleaseTest()
        project_root = Path(release.__file__).resolve().parents[1]
        with patch.object(release, 'ROOT', project_root):
            staged.setUp()
        self.addCleanup(staged.temporary.cleanup)
        with patch.object(release, 'ROOT', project_root):
            staged.fixture()
        (staged.directory / 'CHANGELOG.md').write_text(self.output.read_text(), encoding='utf-8')
        with patch.object(release, 'ROOT', project_root), \
                patch.object(release, 'run', return_value=staged.commit):
            release.finalize(staged.directory, staged.tag)
            release.verify(staged.directory, staged.tag, staged.commit)
        notes = (staged.directory / 'RELEASE_NOTES.md').read_text(encoding='utf-8')
        self.assertIn('### 词库与方案资源（rime-lince）', notes)
        self.assertLess(notes.index('词库与方案资源'), notes.index(release.CONTRIBUTORS))
        staged.assert_downloads()

    def test_contributors_only_include_current_authors_and_coauthors_once(self):
        self.git('config', 'user.name', 'Alice')
        for tag in ('0.3.0-rc.1', '0.3.0'):
            self.commit('feat: 新功能\n\nCo-authored-by: Bob [B] <bob@example.invalid>', tag)
        release.changelog('0.3.0', self.output)
        self.assertEqual(self.output.read_text().split('## 本次更新贡献者\n\n')[1].strip(), r'Alice、Bob \[B\]')

    def test_avatar_and_profile_once_for_two_git_identities(self):
        self.actors = [dict(email=email, user=dict(login='alice'))
                       for email in ('test@example.invalid', 'alice@example.invalid')]
        self.commit('feat: 新功能\n\nCo-authored-by: A <alice@example.invalid>', '0.3.0')
        release.changelog('0.3.0', self.output)
        credits = self.output.read_text().split('## 本次更新贡献者\n\n')[1].strip()
        self.assertEqual(credits, '[![alice](https://github.com/alice.png?size=64)](https://github.com/alice)'
                         '\n\n[@alice](https://github.com/alice)')

    def test_non_ancestor_stable_release_is_skipped(self):
        self.git('checkout', '-q', '--orphan', 'other-line')
        self.commit('不相关的发行分支', '0.1.9')
        self.git('checkout', '-q', 'main')
        self.pages.append([self.published('0.1.9')])
        release.changelog('0.2.0', self.output)
        self.assertIn('自正式版 `0.1.0`', self.output.read_text())

    def test_first_hotfix_starts_at_published_base_release(self):
        self.commit('fix: 旧 Android 启动权限', '0.2.0-hotfix.1')
        release.changelog('0.2.0-hotfix.1', self.output)
        text = self.output.read_text()
        self.assertIn('自正式版 `0.2.0` 至 `0.2.0-hotfix.1`', text)
        self.assertIn('fix: 旧 Android 启动权限', text)
        self.assertNotIn('feat: 新功能', text)
        self.assertEqual(self.errors.getvalue(), '')

    def test_hotfix_order_and_next_plain_release(self):
        for tag in ('0.2.0-hotfix.2', '0.2.0-hotfix.10', '0.2.0-hotfix.20-rc.1'):
            self.commit('fix: ' + tag, tag)
            self.pages[0].append(self.published(tag))
        self.pages[0].append(self.published('0.3.0'))
        self.commit('fix: 最新修复', '0.2.0-hotfix.11')
        release.changelog('0.2.0-hotfix.11', self.output)
        self.assertIn('自正式版 `0.2.0-hotfix.10` 至 `0.2.0-hotfix.11`', self.output.read_text())
        self.pages[0].append(self.published('0.2.0-hotfix.11'))
        self.commit('feat: 下个普通版本', '0.3.0')
        release.changelog('0.3.0', self.output)
        self.assertIn('自正式版 `0.2.0-hotfix.11` 至 `0.3.0`', self.output.read_text())
        self.assertEqual(self.errors.getvalue(), '')

    def test_no_previous_stable_leaves_placeholder_without_dumping_upstream(self):
        self.pages = [[]]
        release.changelog('0.2.0', self.output)
        text = self.output.read_text()
        self.assertEqual(text, '## 更新日志\n\n请自行添加本版本的更新内容。\n')
        self.assertNotIn('继承的上游历史', text)
        self.assertNotIn('新功能', text)
        self.assertIn('No previous published stable', self.errors.getvalue())

    def test_api_failure_is_logged_and_leaves_placeholder(self):
        self.api_error = subprocess.CalledProcessError(1, ['gh'])
        release.changelog('0.2.0', self.output)
        self.assertIn('请自行添加本版本的更新内容。', self.output.read_text())
        self.assertIn('returned non-zero exit status 1', self.errors.getvalue())
        self.assertNotIn('No previous published stable', self.errors.getvalue())

    def test_malformed_api_response_replaces_stale_changelog(self):
        self.pages = [[{'tag_name': '0.1.0'}]]
        self.output.parent.mkdir(parents=True)
        self.output.write_text('旧版日志，不得复用')
        release.changelog('0.2.0', self.output)
        self.assertNotIn('旧版日志', self.output.read_text())
        self.assertIn('请自行添加本版本的更新内容。', self.output.read_text())
        self.assertIn('Automatic changelog generation failed', self.errors.getvalue())

    def test_missing_comparison_tag_leaves_placeholder(self):
        self.pages = [[self.published('0.1.9')]]
        release.changelog('0.2.0', self.output)
        self.assertIn('请自行添加本版本的更新内容。', self.output.read_text())
        self.assertIn('rev-parse', self.errors.getvalue())

    def test_future_release_uses_same_placeholder(self):
        self.pages = [[]]
        self.git('tag', '0.3.0')
        release.changelog('0.3.0', self.output)
        self.assertEqual(self.output.read_text(), '## 更新日志\n\n请自行添加本版本的更新内容。\n')

    def test_output_write_failure_still_fails(self):
        self.pages = [[]]
        with patch.object(Path, 'write_text', side_effect=PermissionError('Cannot write artifact')):
            with self.assertRaises(PermissionError):
                release.changelog('0.2.0', self.output)

    def test_invalid_tag_or_repository_still_fails(self):
        with self.assertRaisesRegex(ValueError, 'Invalid release tag'):
            release.changelog('../0.2.0', self.output)
        with patch.dict(os.environ, GITHUB_REPOSITORY='test/repo/extra'):
            with self.assertRaisesRegex(ValueError, 'Invalid GitHub repository'):
                release.changelog('0.2.0', self.output)
        self.assertFalse(self.output.exists())

    def test_checkout_must_match_release_tag(self):
        with self.assertRaisesRegex(ValueError, 'Checkout is not'):
            release.changelog('0.1.0', self.output)
        self.assertFalse(self.output.exists())


if __name__ == '__main__':
    unittest.main()

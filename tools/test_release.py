# SPDX-License-Identifier: LGPL-2.1-or-later
"""Regression checks for cross-job release identity and asset integrity."""
from pathlib import Path
import io
import json
import tarfile
import tempfile
import unittest
from unittest.mock import patch

import release


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.directory = Path(self.temporary.name)
        self.version = release.versions()('baseVersionName')
        self.tag = self.version + '-rc.1'
        self.commit = 'a' * 40
        self.certificate = 'b' * 64

    def fixture(self):
        selected = dict(commit='d' * 40, resourceEpoch=8000002)
        release.write(self.directory / 'resource-selection.json', selected)
        for abi, index in release.ABI_IDS.items():
            apk = self.directory / f'rime-lince-{self.version}-rc.1-{abi}.apk'
            apk.write_bytes(('apk-' + abi).encode())
            manifest = self.directory / f'resources-{abi}.json'
            release.write(manifest, selected)
            release.write(self.directory / f'apk-{abi}.json', dict(abi=abi, version=self.version + '-rc.1',
                versionCode=int(release.versions()('baseVersionCode')) * 10 + index, commit=self.commit,
                certificateSha256=self.certificate, file=apk.name, sha256=release.digest(apk),
                resourceManifestSha256=release.digest(manifest), resourceCommit=selected['commit']))
        for name in ('native-sources', 'maven-sources'):
            (self.directory / (name + '.tar.gz')).write_bytes(b'source fixture')
        with tarfile.open(self.directory / 'android-sources.tar.gz', 'w:gz') as archive:
            content = json.dumps(dict(androidHead=self.commit, resourceSelection=selected,
                submodules={'rime/rime-lince': dict(commit=selected['commit'])})).encode()
            entry = tarfile.TarInfo('rime-lince-android/SOURCE_ARCHIVE.json')
            entry.size = len(content)
            archive.addfile(entry, io.BytesIO(content))
        release.write(self.directory / 'source-coverage.json', dict(commit=self.commit, resourceSelection=selected))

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

    def test_matrix_finalize_and_verify(self):
        self.fixture()
        with patch.object(release, 'run', return_value=self.commit):
            release.finalize(self.directory, self.tag)
        release.verify(self.directory, self.tag, self.commit)
        self.assertIn('SHA256SUMS', {p.name for p in self.directory.iterdir()})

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


if __name__ == '__main__':
    unittest.main()

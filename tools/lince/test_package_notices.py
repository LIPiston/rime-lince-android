# SPDX-License-Identifier: LGPL-2.1-or-later
import contextlib
import io
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import package_notices as notices


class PackagedNoticesTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory()
        cls.output = Path(cls.temp.name)
        with contextlib.redirect_stdout(io.StringIO()):
            notices.generate(cls.output)
        cls.manifest = json.loads((cls.output / notices.PROJECT / 'link-manifest.json').read_bytes())

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def test_offline_license_links_and_source_delivery_are_distinct(self):
        credits = (self.output / notices.PROJECT / 'CREDITS.zh-CN.md').read_text()
        self.assertIn('[根 LICENSE](LICENSE)', credits)
        self.assertIn('[图标来源](branding-NOTICE.md)', credits)
        self.assertIn('[资源 Credits](../rime-lince/licenses/Credits.md)', credits)
        self.assertIn('[英语主词库说明](../rime-lince/licenses/English-Dictionary.md)', credits)
        self.assertEqual(
            'bundled/rime-lince/licenses/English-Dictionary.md',
            notices.aliases(notices.ROOT, {}).get('rime/rime-lince/others/docs/English-Dictionary.md'))
        clearurls = (self.output / 'clearurls/NOTICE.md').read_text()
        self.assertIn('[LICENSE.LGPL-3.0.txt](LICENSE.LGPL-3.0.txt)', clearurls)
        branding = (self.output / notices.PROJECT / 'branding-NOTICE.md').read_text()
        self.assertIn('lince-source:///branding/lince-gemini-original.png', branding)

    def test_privacy_policy_is_available_offline_with_the_project_contact(self):
        policy = (self.output / notices.PROJECT / 'PRIVACY.zh-CN.md').read_text()
        self.assertIn('猞猁拼音隐私政策', policy)
        self.assertIn('记录剪贴板历史', policy)
        self.assertIn('https://github.com/LIPiston/rime-lince-android/issues', policy)
        records = [r for r in self.manifest['files'] if r['source'] == 'docs/PRIVACY.zh-CN.md']
        self.assertEqual(1, len(records))
        self.assertEqual(notices.sha(policy.encode()), records[0]['sha256'])

    def test_original_license_and_copyright_bodies_are_verbatim(self):
        declarations, files = notices.inventory(notices.ROOT)
        for source, asset in files.items():
            if source not in declarations:
                with self.subTest(source=source):
                    self.assertEqual((notices.ROOT / source).read_bytes(), (self.output / asset).read_bytes())

    def test_qwen_model_notice_and_upstream_gpl_license_are_packaged(self):
        notice = (self.output / notices.PROJECT / 'long-sentence-model/NOTICE.md').read_text()
        self.assertIn('qwen-zh-hans.gram', notice)
        self.assertIn('a8f3b5ca80dd1754b103bb760b24472a022bf45bc6d2f5f3f9bd60c1726ab173', notice)
        self.assertIn('raw.githubusercontent.com/LufsX/rime/01f2125a13f0d8feb22c2582d2e2582c133ba320', notice)
        self.assertIn('GNU General Public License', notice)
        self.assertIn('[离线原文](LICENSE)', notice)
        license_text = notices.ROOT / 'docs/notices/long-sentence-model/LICENSE'
        self.assertTrue(license_text.is_file())
        self.assertEqual('3972dc9744f6499f0f9b2dbf76696f2ae7ad8af9b23dde66d6af86c9dfb36986',
                         notices.sha(license_text.read_bytes()))

    def test_merged_asset_verifier_rejects_missing_targets_and_tampering(self):
        contents = {p.relative_to(self.output).as_posix(): p.read_bytes()
                    for p in self.output.rglob('*') if p.is_file()}
        # Assets produced by the other existing build tasks.
        for source, asset in notices.aliases(notices.ROOT, {}).items():
            contents.setdefault(asset, (notices.ROOT / source).read_bytes())
        with contextlib.redirect_stdout(io.StringIO()):
            notices.verify_assets(contents.__getitem__, contents)
        missing = dict(contents)
        del missing['clearurls/LICENSE.LGPL-3.0.txt']
        with self.assertRaisesRegex(ValueError, 'Missing packaged notice target'):
            notices.verify_assets(missing.__getitem__, missing)
        changed = dict(contents)
        changed[notices.PROJECT + 'branding-NOTICE.md'] += b'altered'
        with self.assertRaisesRegex(ValueError, 'Packaged notice changed'):
            notices.verify_assets(changed.__getitem__, changed)

    def test_invalid_source_links_fail_before_replacing_output(self):
        for target in ('../../outside-repository', 'does-not-exist.md', '/etc/passwd'):
            with self.subTest(target=target), self.assertRaises(ValueError):
                notices.resolve_link(notices.ROOT, 'docs/CREDITS.zh-CN.md',
                                     notices.PROJECT + 'CREDITS.zh-CN.md', target, {})
        original = (self.output / notices.PROJECT / 'LICENSE').read_bytes()
        with patch.object(notices, 'resolve_link', side_effect=ValueError('invalid')):
            with self.assertRaisesRegex(ValueError, 'invalid'):
                notices.generate(self.output)
        self.assertEqual(original, (self.output / notices.PROJECT / 'LICENSE').read_bytes())


if __name__ == '__main__':
    unittest.main()

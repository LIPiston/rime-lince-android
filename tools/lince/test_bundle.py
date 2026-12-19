# SPDX-License-Identifier: LGPL-2.1-or-later
import contextlib
import io
import json
import re
import tempfile
import subprocess
import shutil
import unittest
from pathlib import Path
from unittest.mock import patch
import bundle
import source_archive


class BundleTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory()
        cls.output = Path(cls.temp.name) / 'bundle'
        cls.manifest = bundle.generate(cls.output, release=True)
        cls.names = [p.relative_to(cls.output).as_posix() for p in cls.output.rglob('*') if p.is_file()]
        cls.data = {r['path']: (cls.output / 'data' / r['path']).read_bytes() for r in cls.manifest['files']}

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def test_statistics_privacy_notifiers_and_source_boundary(self):
        executable = shutil.which('lua')
        self.assertIsNotNone(executable, 'Install host Lua to check the generated statistics overlay')
        subprocess.run([executable, str(bundle.ROOT / 'tools/lince/test_statistics_privacy.lua'),
                        str(self.output / 'data/lua/input_statistics.lua')], check=True)
        with self.assertRaisesRegex(ValueError, 'privacy overlay target'):
            bundle.statistics_privacy(b'-- incompatible upstream statistics module')

    def test_statistics_snapshot_is_on_demand_and_read_only(self):
        subprocess.run([shutil.which('lua'), str(bundle.ROOT / 'tools/lince/test_statistics_snapshot.lua'),
                        str(self.output / 'data/lua/input_statistics.lua')], check=True)

    def test_determinism_and_stale_removal(self):
        (self.output / 'data/stale.txt').write_text('obsolete')
        repeated = bundle.generate(self.output, release=True)
        self.assertEqual(self.manifest, repeated)
        self.assertFalse((self.output / 'data/stale.txt').exists())
        bundle.audit(lambda p: (self.output / p).read_bytes(), self.names)

    def test_exact_schema_inventory_and_seeds(self):
        self.assertEqual(['lince', 'double_pinyin', 'double_pinyin_mspy', 'double_pinyin_flypy'],
                         self.manifest['schemas'])
        self.assertEqual(6, len([p for p in self.data if p.endswith('.schema.yaml')]))
        self.assertIn('lince_prediction.yaml', self.data)
        self.assertEqual({'custom_phrase.txt', 'lua/cold_word_drop/drop_words.lua',
                         'lua/cold_word_drop/hide_words.lua', 'lua/cold_word_drop/reduce_freq_words.lua'},
                         {r['path'] for r in self.manifest['files'] if r['install'] == 'seed'})
        self.assertTrue(all(r['licenses'] for r in self.manifest['files']))
        self.assertNotIn('custom_phrase_double.txt', self.data)

    def test_credits_links_and_verbatim_license_notices(self):
        source = bundle.ROOT / 'rime/rime-lince'
        credits = (self.output / 'licenses/Credits.md').read_text()
        self.assertIn('/blob/' + self.manifest['commit'] + '/cn_dicts/cpd.dict.yaml', credits)
        self.assertIn('Android 修改', credits)
        self.assertIn('萌娘百科及其贡献者', credits)
        self.assertIn('MIT 仅适用于构建代码', credits)
        for target in re.findall(r'\]\(([^)]+)\)', credits):
            if not target.startswith(('http://', 'https://', '#')):
                self.assertTrue((self.output / 'licenses' / target).is_file(), target)
        for file in (source / 'others/docs/licenses').iterdir():
            if file.is_file():
                self.assertEqual(file.read_bytes(), (self.output / 'licenses' / file.name).read_bytes())
        self.assertEqual((source / 'LICENSE').read_bytes(),
                         (self.output / 'licenses/COPYING.lince').read_bytes())

    def test_every_declared_schema_dependency_is_required(self):
        for path in ('melt_eng.schema.yaml', 'radical_pinyin.schema.yaml', 'melt_eng.dict.yaml',
                     'lince.dict.yaml', 'cn_dicts/cpd.dict.yaml', 'lua/lunar.db',
                     'lua/convert_ar_num_to_zh.lua', 'opencc/emoji.txt', 'symbols_v.yaml'):
            with self.subTest(path=path):
                self.assertIn(path, self.data)
                with self.assertRaises(ValueError):
                    bundle.validate({p: c for p, c in self.data.items() if p != path}, self.manifest)

    def test_new_unknown_include_lua_and_opencc_are_rejected(self):
        for line in ('\nextra:\n  __include: missing:/path\n',
                     '\nextra:\n  lua_translator@*missing\n',
                     '\nextra:\n  opencc_config: missing.json\n'):
            data = dict(self.data)
            data['lince.schema.yaml'] += line.encode()
            with self.assertRaises(ValueError):
                bundle.validate(data, self.manifest)

    def test_tampered_bytes_manifest_and_inventory_fail_audit(self):
        def read(path): return (self.output / path).read_bytes()
        for target in ('manifest.json', 'data/default.yaml', 'licenses/COPYING.lince'):
            def altered(path):
                if path == target:
                    if path == 'manifest.json':
                        m = json.loads(read(path)); m['dirty'] = True; return bundle.encoded(m)
                    return read(path) + b'changed'
                return read(path)
            with self.subTest(target=target), self.assertRaises(ValueError):
                bundle.audit(altered, self.names)
        with self.assertRaises(ValueError):
            bundle.audit(read, self.names + ['data/user.yaml'])

    def test_distribution_has_specific_unresolved_license_failures(self):
        with self.assertRaisesRegex(ValueError, 'Distribution blocked') as error:
            bundle.audit(lambda p: (self.output / p).read_bytes(), self.names, distribution=True)
        for name in ('moegirl', 'minecraft', 'hko', 'english-corpus', 'sogou-hotwords'):
            self.assertIn(name, str(error.exception))

    def test_user_palette_is_exact_without_enabling_other_optional_presets(self):
        path = 'assets/bundled/themes/LIPiston.json'
        content = (bundle.ROOT / 'app/src/main' / path).read_bytes()
        self.assertEqual('LIPiston', json.loads(content)['name'])
        bundle.validate_optional_presets(lambda _: content, [path])
        with self.assertRaisesRegex(ValueError, 'digest mismatch'):
            bundle.validate_optional_presets(lambda _: content + b' ', [path])
        for other in ('themes/other.json', 'icon_themes/other.json', 'fonts/font.ttf',
                      'skins/other.tgskin', 'icon_sources/icons.svg',
                      'keyboard_layouts/TextKeyboardLayout.other.json'):
            with self.subTest(other=other), self.assertRaisesRegex(ValueError, 'Unreviewed optional'):
                bundle.validate_optional_presets(lambda _: content, [path, 'assets/bundled/' + other])

    def test_gitlink_mismatch_and_dirty_release_cannot_be_built(self):
        def fake(*args, **kwargs):
            if args[0] == 'ls-files': return '160000 ' + 'a' * 40 + ' 0 rime/rime-lince'
            if args[0] == 'rev-parse': return 'b' * 40
            return ''
        with patch.object(bundle, 'git', side_effect=fake), self.assertRaisesRegex(ValueError, 'Gitlink'):
            bundle.provenance(False)
        def dirty(*args, **kwargs):
            if args[0] == 'ls-files': return '160000 ' + 'a' * 40 + ' 0 rime/rime-lince'
            if args[0] == 'rev-parse': return 'a' * 40
            return ' M lince.schema.yaml'
        with patch.object(bundle, 'git', side_effect=dirty):
            self.assertTrue(bundle.provenance(False)[2])
            with self.assertRaisesRegex(ValueError, 'dirty'):
                bundle.provenance(True)

    def test_missing_submodule_has_actionable_initialization_command(self):
        with tempfile.TemporaryDirectory() as folder, patch.object(bundle, 'ROOT', Path(folder)):
            with self.assertRaisesRegex(ValueError, 'git submodule update --init'):
                bundle.provenance(False)

    def test_protected_and_escaping_paths_never_enter_resources(self):
        for path in ('../escape', '/absolute', 'a/../b', '.git/config', 'user.yaml', 'installation.yaml',
                     'default.custom.yaml', 'lince.userdb/data', 'build/lince.table.bin',
                     'sync/data', 't9.schema.yaml', 'lince_14jian.schema.yaml', 'foo.gram'):
            self.assertFalse(bundle.resource(path), path)

    def test_shared_opencc_dictionary_closure(self):
        bundle.validate_shared_opencc(lambda _: b'{"file":"ST.ocd2"}', ['s2t.json','ST.ocd2'], ['s2t.json'])
        with self.assertRaisesRegex(ValueError, 'dictionary'):
            bundle.validate_shared_opencc(lambda _: b'{"file":"ST.ocd2"}', ['s2t.json'], ['s2t.json'])

    def test_expanded_archive_provenance_rejects_changes_and_extra_source(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            source = root / 'rime/rime-lince'
            source.mkdir(parents=True)
            (source / 'LICENSE').write_bytes(b'license')
            record = dict(commit='a' * 40, files={'LICENSE': bundle.sha(b'license')})
            (root / 'SOURCE_ARCHIVE.json').write_bytes(bundle.encoded(dict(submodules={'rime/rime-lince': record})))
            with patch.object(bundle, 'ROOT', root):
                self.assertEqual((source, 'a' * 40, False), bundle.provenance(True))
                (source / 'extra.txt').write_text('unexpected')
                with self.assertRaisesRegex(ValueError, 'inventory'):
                    bundle.provenance(True)
                (source / 'extra.txt').unlink()
                (source / 'LICENSE').write_text('changed')
                with self.assertRaisesRegex(ValueError, 'inventory'):
                    bundle.provenance(True)

    def test_source_archive_checks_submodule_build_inputs_and_local_secrets(self):
        for path in ('local.properties', 'release.jks', 'private.key', '.env', 'app/build/outputs/a.apk'):
            self.assertFalse(source_archive.allowed(path), path)
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            path = 'rime/rime-lince/build/.gitkeep'
            file = root / path
            file.parent.mkdir(parents=True)
            file.write_bytes(b'')
            (root / 'SOURCE_ARCHIVE.json').write_bytes(bundle.encoded(dict(androidHead='base',
                files={path: dict(sha256=bundle.sha(b''))},
                submodules={'rime/rime-lince': dict(files={'build/.gitkeep': bundle.sha(b'')})})))
            source_archive.verify(root)
            file.write_text('tampered')
            with self.assertRaisesRegex(ValueError, 'changed/missing'):
                source_archive.verify(root)


if __name__ == '__main__':
    unittest.main()

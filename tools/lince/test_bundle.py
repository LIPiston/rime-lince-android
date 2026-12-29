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
import update_source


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

    def test_correction_metadata_is_probe_only_and_declared_in_all_schemas(self):
        subprocess.run([shutil.which('lua'), str(bundle.ROOT / 'tools/lince/test_correction_score.lua'),
                        str(self.output / 'data/lua/lince_correction_score.lua')], check=True)
        for schema in self.manifest['schemas']:
            self.assertRegex(self.data[schema + '.schema.yaml'],
                             rb'- uniquifier[^\n]*\n    - lua_filter@\*lince_correction_score')
        record = next(r for r in self.manifest['files'] if r['path'] == 'lua/lince_correction_score.lua')
        self.assertEqual('rime/android/lince_correction_score.lua', record['source'])
        with self.assertRaisesRegex(ValueError, 'overlay target changed'):
            bundle.correction_assets({'lince.schema.yaml': b'engine:\n'}, ['lince'])
        with self.assertRaisesRegex(ValueError, 'collides'):
            bundle.correction_assets({'lua/lince_correction_score.lua': b'upstream'}, ['lince'])

    def test_correction_prior_is_generated_from_bundled_base_and_tracked(self):
        from correction_prior import generate
        name = 'lince-correction-prior.bin'
        self.assertEqual(generate(self.data['cn_dicts/base.dict.yaml']), self.data[name])
        record = next(r for r in self.manifest['files'] if r['path'] == name)
        self.assertEqual('tools/lince/correction_prior.py:cn_dicts/base.dict.yaml', record['source'])
        self.assertEqual('managed', record['install'])
        self.assertIn('lince', record['licenses'])
        with self.assertRaisesRegex(ValueError, 'collides'):
            bundle.correction_assets({name: b'upstream'}, ['lince'])

    def test_determinism_and_stale_removal(self):
        (self.output / 'data/stale.txt').write_text('obsolete')
        repeated = bundle.generate(self.output, release=True)
        self.assertEqual(self.manifest, repeated)
        self.assertFalse((self.output / 'data/stale.txt').exists())
        bundle.audit(lambda p: (self.output / p).read_bytes(), self.names)

    def test_baseline_and_snapshot_at_same_commit_generate_identical_manifests(self):
        policy = json.loads((bundle.ROOT / 'rime/bundle-policy.json').read_bytes())
        # Exercise both build modes even when CI itself has selected a snapshot.
        snapshot = update_source.check_snapshot()
        baseline_epoch = snapshot['baseEpoch'] if snapshot else policy['resourceEpoch']
        policy = dict(policy, resourceEpoch=baseline_epoch)
        path = bundle.ROOT / 'rime/bundle-policy.json'
        read_text = Path.read_text
        def read_policy(file, *args, **kwargs):
            return json.dumps(policy) if file == path else read_text(file, *args, **kwargs)
        with tempfile.TemporaryDirectory() as folder:
            output = Path(folder) / 'bundle'
            with patch.object(Path, 'read_text', read_policy), patch.object(update_source, 'check_snapshot', return_value=None):
                baseline = bundle.generate(output, release=True)
            selected_epoch = baseline_epoch * 1000000
            selected_policy = dict(policy, resourceEpoch=selected_epoch)
            with patch.object(Path, 'read_text', lambda file, *args, **kwargs:
                    json.dumps(selected_policy) if file == path else read_text(file, *args, **kwargs)), \
                    patch.object(update_source, 'check_snapshot', return_value=dict(resourceEpoch=selected_epoch)):
                frozen = bundle.generate(output, release=True)
        self.assertEqual(baseline_epoch * 1000000, baseline['resourceEpoch'])
        self.assertGreater(baseline['resourceEpoch'], 12000002)
        self.assertEqual(baseline, frozen)

    def test_exact_schema_inventory_and_seeds(self):
        self.assertEqual(['lince', 'lince_14', 'lince_9', 'double_pinyin', 'double_pinyin_14',
                          'double_pinyin_flypy', 'double_pinyin_flypy_14', 'double_pinyin_shoudao'],
                         self.manifest['schemas'])
        self.assertEqual(14, len([p for p in self.data if p.endswith('.schema.yaml')]))
        self.assertIn('radical_pinyin_double_pinyin.schema.yaml', self.data)
        self.assertIn('radical_pinyin_flypy.schema.yaml', self.data)
        for schema in ('lince_14', 'double_pinyin_14', 'double_pinyin_flypy_14'):
            alphabet = next(line for line in self.data[schema + '.schema.yaml'].splitlines()
                            if line.startswith(b'  alphabet:'))
            self.assertNotIn(b';', alphabet, schema + ' must treat semicolon as punctuation')
        self.assertIn('lince_prediction.yaml', self.data)
        self.assertEqual({'custom_phrase.txt', 'lua/cold_word_drop/drop_words.lua',
                         'lua/cold_word_drop/hide_words.lua', 'lua/cold_word_drop/reduce_freq_words.lua'},
                         {r['path'] for r in self.manifest['files'] if r['install'] == 'seed'})
        self.assertTrue(all(r['licenses'] for r in self.manifest['files']))
        self.assertNotIn('custom_phrase_double.txt', self.data)

    def test_double_pinyin_preedit_defaults_to_raw_and_shares_one_saved_switch(self):
        script = 'lua/double_pinyin_preedit.lua'
        subprocess.run([shutil.which('lua'), str(bundle.ROOT / 'tools/lince/test_double_pinyin_preedit.lua'),
                        str(self.output / 'data' / script)], check=True)
        record = next(r for r in self.manifest['files'] if r['path'] == script)
        self.assertEqual('rime/android/double_pinyin_preedit.lua', record['source'])
        self.assertEqual('managed', record['install'])
        self.assertIn(b'    - double_pinyin_preedit\n', self.data['default.yaml'])
        for schema in self.manifest['schemas']:
            text = self.data[schema + '.schema.yaml']
            if schema.startswith('double_pinyin'):
                self.assertIn('  - name: double_pinyin_preedit\n    states: [原码, 拼音]\n'.encode(), text)
                self.assertNotRegex(text, rb'name: double_pinyin_preedit\n(?:    [^\n]*\n)*    reset:')
                self.assertIn(b'    - lua_filter@*lince_correction_score\n    - lua_filter@*double_pinyin_preedit\n', text)
                if schema.endswith('_14'):
                    self.assertNotIn(b'preedit_format:', text)
                else:
                    # Preserve upstream formats and every earlier filter's input semantics.
                    self.assertIn(b'  preedit_format:', text)
            else:
                self.assertNotIn(b'double_pinyin_preedit', text)
        with self.assertRaisesRegex(ValueError, 'collides'):
            bundle.double_pinyin_preedit_assets({script: b'upstream'}, [])
        with self.assertRaisesRegex(ValueError, 'overlay target changed'):
            bundle.double_pinyin_preedit_assets({'double_pinyin.schema.yaml': b'engine:\n'}, ['double_pinyin'])

    def test_prediction_has_both_native_data_and_active_schema_references(self):
        self.assertIn('predict.db', self.data)
        self.assertIn('lince-prediction-resources/keys.bin', self.data)
        for schema in self.manifest['schemas']:
            self.assertIn(('__patch:\n  - lince_prediction:/patch\n'
                           f'  - {schema}.custom:/patch?\n').encode(), self.data[schema + '.schema.yaml'])
        self.assertNotIn(b'reset:', self.data['lince_prediction.yaml'])
        self.assertNotIn(b'prediction_direct_backspace', self.data['lince_prediction.yaml'])
        self.assertIn(b'initial_options:\n    prediction: true\n    emoji: true', self.data['default.yaml'])
        self.assertNotIn(b'prediction_direct_backspace', self.data['default.yaml'])
        self.assertIn(b'save_options:\n    - ascii_mode\n    - prediction', self.data['default.yaml'])
        for schema in self.manifest['schemas']:
            self.assertNotRegex(self.data[schema + '.schema.yaml'],
                                rb'name: emoji\n    states: [^\n]+\n    reset:')
        for path in ('attribution.tsv.bz2', 'Tatoeba-NOTICE.txt', 'LufsX-rime-NOTICE.txt', 'manifest.json'):
            self.assertTrue((self.output / 'licenses/prediction' / path).is_file())
        modified = dict(self.data)
        with patch.object(bundle, 'sha', return_value='invalid'):
            with self.assertRaisesRegex(ValueError, 'Prediction asset checksum'):
                bundle.prediction_assets(modified, self.manifest['schemas'])

    def test_prediction_chat_requires_simple_exact_nonpersonal_match(self):
        subprocess.run([shutil.which('lua'), str(bundle.ROOT / 'tools/lince/test_prediction_chat.lua'),
                        str(self.output / 'data/lua/lince_prediction_filter.lua')], check=True)

    def test_prediction_learning_requires_owner_and_accepted_commit(self):
        subprocess.run([shutil.which('lua'), str(bundle.ROOT / 'tools/lince/test_prediction_learning.lua'),
                        str(self.output / 'data/lua/lince_prediction_learning.lua')], check=True)
        overlay = self.data['lince_prediction.yaml']
        self.assertIn(b'experimental_learning: true', overlay)
        self.assertIn(b'lua_translator@*lince_prediction_learning', overlay)
        self.assertNotIn(b'prediction_learning:', self.data['default.yaml'])
        self.assertNotIn(b'name: prediction_learning', overlay)

    def test_prediction_backspace_dismisses_without_deleting_editor_text(self):
        executable = shutil.which('lua')
        self.assertIsNotNone(executable, 'Install host Lua to check the generated prediction overlay')
        subprocess.run([executable, str(bundle.ROOT / 'tools/lince/test_prediction_backspace.lua'),
                        str(self.output / 'data/lua/lince_prediction.lua')], check=True)

    def test_prediction_hook_is_added_when_upstream_keeps_only_select_character(self):
        source = (bundle.ROOT / 'rime/rime-lince/lua/select_character.lua').read_text()
        hook = (bundle.ROOT / 'rime/android/prediction/select_character.lua.inc').read_text()
        # Older pinned baselines still contain this Android-only hook. Model the
        # cleaned upstream file by removing it before exercising the overlay.
        cleaned = source.replace(hook, '', 1)
        generated = bundle.prediction_select_character(cleaned.encode()).decode()
        self.assertEqual(1, generated.count(hook))
        self.assertIn('context:set_property("lince_stats_commit", part1)', generated)
        self.assertIn('context:clear()', generated)

    def test_prediction_build_does_not_read_submodule_prediction_files(self):
        source = bundle.ROOT / 'rime/rime-lince'
        forbidden = {source / path for path in bundle.PREDICTION_RUNTIME}
        forbidden.update(source / 'others/docs/licenses' / name for name in bundle.PREDICTION_NOTICES)
        read_bytes = Path.read_bytes

        def without_legacy(file):
            self.assertNotIn(file, forbidden, 'Android must build after upstream removes prediction')
            return read_bytes(file)

        with tempfile.TemporaryDirectory() as folder, patch.object(Path, 'read_bytes', without_legacy):
            manifest = bundle.generate(Path(folder) / 'bundle')
        records = {r['path']: r for r in manifest['files']}
        for path in bundle.PREDICTION_RUNTIME:
            self.assertEqual('rime/android/prediction/runtime/' + path, records[path]['source'])
            self.assertIn('prediction-adapter', records[path]['licenses'])

    def test_prediction_character_hook_keeps_base_character_selection(self):
        original = (bundle.ROOT / 'rime/rime-lince/lua/select_character.lua').read_bytes()
        hook = (bundle.ROOT / 'rime/android/prediction/select_character.lua.inc').read_bytes()
        cleaned = original.replace(hook, b'')
        anchor = b'        context:set_property("lince_stats_commit", part1)\n'
        expected = cleaned.replace(anchor, anchor + hook, 1)
        generated = bundle.prediction_select_character(original)
        self.assertEqual(expected, generated)
        self.assertEqual(expected, bundle.prediction_select_character(cleaned))
        self.assertEqual(expected, bundle.prediction_select_character(generated))
        self.assertIn(b'engine:commit_text(part1)', cleaned)
        self.assertIn(b'context:push_input(part2)', cleaned)
        for incompatible in (b'-- changed base script', original + original,
                             cleaned + b'\ncontext:set_property("lince_prediction_unknown", "x")'):
            with self.subTest(content=incompatible[:40]), self.assertRaisesRegex(ValueError, 'select_character'):
                bundle.prediction_select_character(incompatible)

    def test_scowl_dictionary_replaces_retired_google_path_and_keeps_notice(self):
        self.assertIn('en_dicts/scowl.dict.yaml', self.data)
        self.assertNotIn('en_dicts/en.dict.yaml', self.data)
        self.assertEqual('scowl', re.search(
            rb'^name:\s*(\S+)', self.data['en_dicts/scowl.dict.yaml'], re.MULTILINE).group(1).decode())
        record = next(r for r in self.manifest['files'] if r['path'] == 'en_dicts/scowl.dict.yaml')
        self.assertEqual(['lince', 'english-scowl'], record['licenses'])
        notice = next(n for n in self.manifest['notices'] if n['path'] == 'SCOWL-Copyright.txt')
        self.assertEqual((bundle.ROOT / 'rime/rime-lince/others/docs/licenses/SCOWL-Copyright.txt').read_bytes(),
                         (self.output / 'licenses/SCOWL-Copyright.txt').read_bytes())
        self.assertEqual(7178, notice['size'])

    def test_sogou_hotwords_data_and_import_are_excluded(self):
        path = 'cn_dicts/hotwords.dict.yaml'
        self.assertNotIn(path, self.data)
        self.assertNotIn(b'cn_dicts/hotwords', self.data['lince.dict.yaml'])
        self.assertNotIn('sogou-hotwords', {r['id'] for r in self.manifest['licenses']})
        self.assertIn('Android 排除：搜狗热词', (self.output / 'licenses/Credits.md').read_text())
        source = bundle.ROOT / 'rime/rime-lince'
        restored_import = dict(self.data)
        restored_import['lince.dict.yaml'] = self.data['lince.dict.yaml'].replace(b'import_tables:', b'import_tables:\n  - cn_dicts/hotwords')
        with self.assertRaisesRegex(ValueError, 'Missing resource dependency: cn_dicts/hotwords'):
            bundle.validate(restored_import, self.manifest)
        with self.assertRaisesRegex(ValueError, 'Excluded or unsafe'):
            bundle.validate({**self.data, path: b'retired data'}, self.manifest)
        removed = b'---\nimport_tables:\n  - other\n...\n'
        self.assertEqual(removed, bundle.without_sogou_hotwords(removed))
        for content in (b'---\nunknown:\n  - other\n...\n',
                        b'---\nimport_tables:\n  - cn_dicts/hotwords\n  - cn_dicts/hotwords\n...\n'):
            with self.assertRaisesRegex(ValueError, 'Sogou hotwords import overlay target'):
                bundle.without_sogou_hotwords(content)

    def test_credits_links_and_verbatim_license_notices(self):
        source = bundle.ROOT / 'rime/rime-lince'
        credits = (self.output / 'licenses/Credits.md').read_text()
        self.assertIn('/blob/' + self.manifest['commit'] + '/cn_dicts/cpd.dict.yaml', credits)
        self.assertIn('/blob/' + self.manifest['commit'] + '/others/docs/licenses/Language-Models-NOTICE.md', credits)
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

    def test_wiki_notices_preserve_entries_and_do_not_claim_complete_attribution(self):
        source = bundle.ROOT / 'rime/rime-lince'
        for path in ('cn_dicts/moegirl.dict.yaml', 'cn_dicts/minecraft-cn.dict.yaml'):
            with self.subTest(path=path):
                original = (source / path).read_bytes()
                annotated = self.data[path]
                self.assertEqual(original.partition(b'\n---\n')[2], annotated.partition(b'\n---\n')[2])
                header = annotated.partition(b'\n---\n')[0].decode()
                self.assertIn('非商业', header)
                self.assertIn('示例仅说明链接写法，不代表全词库已逐条匹配原页面', header)
                self.assertIn('未修改原有词条、注音、权重或顺序', header)
        self.assertIn(b'https://meta.weirdgloop.org/w/Licensing', self.data['cn_dicts/minecraft-cn.dict.yaml'])
        with self.assertRaisesRegex(ValueError, 'notice overlay'):
            bundle.wiki_dictionary_notice('cn_dicts/moegirl.dict.yaml', b'missing dictionary header')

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

    def test_distribution_review_accepts_disclosed_noncommercial_data_sources(self):
        self.assertEqual(set(),
                         {r['id'] for r in self.manifest['licenses'] if r['status'] != 'reviewed'})
        bundle.audit(lambda p: (self.output / p).read_bytes(), self.names, distribution=True)
        reviewed = {r['id']: r['status'] for r in self.manifest['licenses']}
        self.assertTrue(all(reviewed[name] == 'reviewed' for name in ('moegirl', 'minecraft', 'hko')))
        self.assertEqual((bundle.ROOT / 'rime/rime-lince/others/docs/licenses/HKO-Data.txt').read_bytes(),
                         (self.output / 'licenses/HKO-Data.txt').read_bytes())

    def test_distribution_still_rejects_a_source_that_requires_review(self):
        pending = json.loads((self.output / 'manifest.json').read_bytes())
        next(r for r in pending['licenses'] if r['id'] == 'minecraft')['status'] = 'restricted'
        pending.pop('contentSha256')
        pending['contentSha256'] = bundle.sha(bundle.encoded(pending))

        def read(path):
            return bundle.encoded(pending) if path == 'manifest.json' else (self.output / path).read_bytes()

        with self.assertRaisesRegex(ValueError, 'Distribution blocked:\nminecraft: CC-BY-NC-SA-3.0'):
            bundle.audit(read, self.names, distribution=True)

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
                     'sync/data', 't9.schema.yaml', 'lince_14jian.schema.yaml', 'foo.gram',
                     'en_dicts/en.dict.yaml', 'cn_dicts/hotwords.dict.yaml'):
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

# SPDX-License-Identifier: LGPL-2.1-or-later
"""Exercise selection against real Git histories, including a moving remote."""
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import update_source


class ResourceSelectionTest(unittest.TestCase):
    def git(self, cwd, *args):
        return subprocess.check_output(['git', '-C', str(cwd), *args], text=True, stderr=subprocess.PIPE).strip()

    def init(self, folder):
        folder.mkdir(parents=True)
        self.git(folder, 'init', '-b', 'main')
        self.git(folder, 'config', 'user.name', 'Resource test')
        self.git(folder, 'config', 'user.email', 'test@example.invalid')

    def commit(self, text):
        (self.remote / 'LICENSE').write_text(text)
        self.git(self.remote, 'add', 'LICENSE')
        self.git(self.remote, 'commit', '-m', text)
        return self.git(self.remote, 'rev-parse', 'HEAD')

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        folder = Path(self.temp.name)
        self.remote = folder / 'remote'
        self.init(self.remote)
        self.base = self.commit('base')
        self.root = folder / 'android'
        self.init(self.root)
        self.source = self.root / update_source.SUBMODULE
        self.source.parent.mkdir()
        subprocess.run(['git', 'clone', '--depth=1', self.remote.as_uri(), str(self.source)], check=True, capture_output=True)
        policy = self.root / update_source.POLICY
        policy.write_text(json.dumps(dict(resourceEpoch=8, repository=self.remote.as_uri())))
        self.git(self.root, 'add', update_source.POLICY)
        self.git(self.root, 'update-index', '--add', '--cacheinfo', '160000,' + self.base + ',' + update_source.SUBMODULE)
        self.git(self.root, 'commit', '-m', 'Android baseline')
        self.latest = self.commit('new resource')
        self.patcher = patch.object(update_source, 'ROOT', self.root)
        self.patcher.start()
        self.addCleanup(self.patcher.stop)

    def test_latest_is_selected_with_clean_submodule_and_reproducible_epoch(self):
        selected = update_source.update()
        self.assertEqual(self.latest, selected['commit'])
        self.assertEqual(8000001, selected['resourceEpoch'])
        self.assertEqual('', self.git(self.source, 'status', '--porcelain'))
        self.assertEqual(selected, update_source.check_snapshot())
        self.assertEqual(self.latest, self.git(self.root, 'ls-files', '--stage', update_source.SUBMODULE).split()[1])

    def test_frozen_selection_does_not_follow_main_mid_build(self):
        selected = update_source.update()
        self.commit('later resource')
        # Another matrix runner starts at the original shallow Gitlink.
        self.git(self.source, 'checkout', '--detach', self.base)
        self.git(self.root, 'reset', 'HEAD', '--', update_source.SUBMODULE, update_source.POLICY)
        self.git(self.root, 'restore', update_source.POLICY)
        (self.root / update_source.SNAPSHOT).unlink()
        self.assertEqual(selected, update_source.update(selected))
        self.assertEqual(self.latest, self.git(self.source, 'rev-parse', 'HEAD'))

    def test_local_resource_and_policy_edits_are_preserved(self):
        (self.source / 'LICENSE').write_text('personal edit')
        with self.assertRaisesRegex(ValueError, 'locally modified'):
            update_source.update()
        self.assertEqual('personal edit', (self.source / 'LICENSE').read_text())
        self.git(self.source, 'restore', 'LICENSE')
        path = self.root / update_source.POLICY
        path.write_text(json.dumps(dict(resourceEpoch=9, repository=self.remote.as_uri())))
        with self.assertRaisesRegex(ValueError, 'local bundle policy'):
            update_source.update()

    def test_forged_epoch_and_source_rewrites_fail(self):
        selected = update_source.update()
        selected['resourceEpoch'] += 1
        with self.assertRaisesRegex(ValueError, 'snapshot does not match'):
            update_source.update(selected)
        self.git(self.remote, 'checkout', '--orphan', 'rewritten')
        self.commit('rewritten root')
        self.git(self.remote, 'branch', '-f', 'main', 'HEAD')
        with self.assertRaises(subprocess.CalledProcessError):
            update_source.update()

    def test_changed_policy_range_exceeds_previous_resource_updates(self):
        selected = update_source.update()
        policy = dict(resourceEpoch=9, repository=self.remote.as_uri())
        newer = update_source.selection(policy, self.base, self.latest, self.source)
        self.assertGreater(newer['resourceEpoch'], selected['resourceEpoch'])

    def test_baseline_snapshot_and_next_baseline_share_one_epoch_order(self):
        policy = json.loads((self.root / update_source.POLICY).read_bytes())
        self.assertEqual(8000000, update_source.build_policy(policy)['resourceEpoch'])
        selected = update_source.update()
        frozen_policy = json.loads((self.root / update_source.POLICY).read_bytes())
        self.assertEqual(8000001, update_source.build_policy(frozen_policy)['resourceEpoch'])
        # A newer Android policy must supersede the preceding policy's snapshots.
        self.git(self.root, 'reset', 'HEAD', '--', update_source.SUBMODULE)
        self.git(self.source, 'checkout', '--detach', self.base)
        (self.root / update_source.SNAPSHOT).unlink()
        policy['resourceEpoch'] = 9
        (self.root / update_source.POLICY).write_text(json.dumps(policy))
        self.assertEqual(9000000, update_source.build_policy(policy)['resourceEpoch'])
        self.assertGreater(update_source.build_policy(policy)['resourceEpoch'], selected['resourceEpoch'])

    def test_build_policy_rejects_tampered_snapshot_and_out_of_range_baseline(self):
        selected = update_source.update()
        policy = json.loads((self.root / update_source.POLICY).read_bytes())
        selected['resourceEpoch'] += 1
        (self.root / update_source.SNAPSHOT).write_text(json.dumps(selected))
        with self.assertRaisesRegex(ValueError, 'snapshot differs'):
            update_source.build_policy(policy)
        (self.root / update_source.SNAPSHOT).unlink()
        for epoch in (0, -1, 2148):
            with self.subTest(epoch=epoch), self.assertRaisesRegex(ValueError, 'Int range'):
                update_source.build_policy(dict(policy, resourceEpoch=epoch))

    def test_source_archive_uses_frozen_epoch_without_git_or_rescaling(self):
        selected = update_source.update()
        policy = json.loads((self.root / update_source.POLICY).read_bytes())
        archive_root = Path(self.temp.name) / 'archive'
        (archive_root / 'rime').mkdir(parents=True)
        (archive_root / update_source.POLICY).write_text(json.dumps(policy))
        (archive_root / 'SOURCE_ARCHIVE.json').write_text(json.dumps(dict(
            resourceSelection=selected,
            submodules={update_source.SUBMODULE: dict(commit=selected['commit'])})))
        with patch.object(update_source, 'ROOT', archive_root), \
                patch.object(update_source, 'command', side_effect=AssertionError('archive must not query Git')):
            self.assertEqual(policy, update_source.build_policy(policy))
            self.assertEqual(8000001, update_source.build_policy(policy)['resourceEpoch'])

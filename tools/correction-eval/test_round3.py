# SPDX-License-Identifier: LGPL-2.1-or-later
import contextlib
import io
import json
from pathlib import Path
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import round3 as r
from test_round2 import candidate


def capture(hits, model=None):
    data = dict(samples=[], searches={'baseline': {}, 'prior': {}}, queries={}, model=model)
    for i in range(10):
        raw, fixed = 'wom' + 'a' * i, 'nihao' + 'a' * i
        data['samples'].append(dict(kind='omission', raw=raw, target='你好'))
        data['queries'][raw] = dict(input=raw, whole=True, ms=1, candidates=[
            candidate(t, raw) for t in ('原始', '次选', '三选', '四选', '五选', '六选')])
        data['queries'][fixed] = dict(input=fixed, whole=True, ms=1,
                                    candidates=[candidate('你好', fixed)])
        data['searches']['baseline'][raw] = dict(search_ms=1, variants=[])
        data['searches']['prior'][raw] = dict(search_ms=2, variants=[
            dict(input=fixed, cost=1)] if i < hits else [])
    return data


class RoundThreeValidityTest(unittest.TestCase):
    def test_new_corpus_keeps_long_sentences_and_all_input_classes(self):
        rows = r.samples()  # Also rejects any exposed input from the earlier rounds.
        self.assertEqual(232, len(rows))
        self.assertEqual(232, len({s['raw'] for s in rows}))
        self.assertEqual(40, sum(s['kind'] == 'clean' for s in rows))
        self.assertEqual(15, sum(s['kind'] == 'clean' and len(s['raw']) > 24 for s in rows))
        self.assertEqual(32, sum(s['kind'] == 'protected' for s in rows))
        for kind in ('omission', 'duplicate', 'substitution', 'transposition'):
            self.assertEqual(40, sum(s['kind'] == kind for s in rows))

    def test_search_rejects_changes_to_spellings_or_keyboard_cost(self):
        args = SimpleNamespace(baseline='old.jar', variants='new.jar', prior='prior.bin')
        original = 'RAW\tniho\t1\nVAR\tnihao\t1.75\nEND\n'
        for changed in ('VAR\tnaho\t1.75', 'VAR\tnihao\t1.5'):
            with patch.object(r.subprocess, 'run', side_effect=[
                SimpleNamespace(stdout=original),
                SimpleNamespace(stdout=original.replace('VAR\tnihao\t1.75', changed)),
            ]), self.assertRaises(AssertionError):
                r.search(args, ['niho'])

    def test_android_followup_corpus_is_disjoint_from_exposed_third_round(self):
        rows = r.samples(r.e.HERE / 'heldout-v4.json')
        self.assertEqual(232, len(rows))
        self.assertEqual(232, len({s['raw'] for s in rows}))
        self.assertFalse({s['raw'] for s in rows} & {s['raw'] for s in r.samples()})
        self.assertEqual(100, sum(len(s['raw']) <= 24 and s['kind'] not in
            ('clean', 'protected') for s in rows))
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'exposed.json'
            corpus = json.loads((r.e.HERE / 'heldout-v4.json').read_text())
            corpus['protected'].append(r.samples()[0]['raw'])
            path.write_text(json.dumps(corpus))
            with self.assertRaisesRegex(AssertionError, 'exposed input'):
                r.samples(path)

    def test_budget_is_charged_in_each_search_order(self):
        data = capture(10)
        raw = data['samples'][0]['raw']
        data['queries'][data['searches']['prior'][raw]['variants'][0]['input']]['ms'] = 30
        comparison = r.compare(data)
        self.assertEqual(0, comparison['within24']['baseline']['top3'])
        self.assertEqual(10, comparison['within24']['prior']['top3'])
        self.assertEqual(30, comparison['within24']['prior']['host_ms']['max'])

    def test_frozen_minimum_must_pass_separately_with_each_model(self):
        for hits, expected in ((8, True), (7, False)):
            with self.subTest(hits=hits), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                frozen = root / 'frozen.json'
                frozen.write_text(json.dumps(dict(min_added_top3_within24=8)))
                paths = [root / 'off.json', root / 'on.json']
                for path, data in zip(paths, [capture(10), capture(hits, {'sha256': 'test'})]):
                    data['frozen_sha256'] = r.r.digest(frozen)
                    path.write_text(json.dumps(data))
                output = root / 'report.json'
                argv = ['round3.py', 'analyze', *map(str, paths), '--frozen', str(frozen),
                        '--output', str(output)]
                with patch.object(sys, 'argv', argv), contextlib.redirect_stdout(io.StringIO()):
                    r.main()
                self.assertEqual(expected, json.loads(output.read_text())['ranking_gate'])


if __name__ == '__main__':
    unittest.main()

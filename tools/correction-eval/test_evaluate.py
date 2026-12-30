#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Tests for evaluation validity, independent of Chinese decoder success."""
import unittest

import evaluate as e


def query(raw, text, score, ms=1, whole=True):
    return dict(input=raw, whole=whole, ms=ms,
                candidates=[dict(text=text, comment=f'LC1:0:{len(raw)}:{score}')])


def capture(root=-30):
    original = query('numenhao', '原始', root)
    original['candidates'] += [dict(text=t, comment='') for t in ('次选', '三选', '四选', '五选', '六选', '七选')]
    return dict(original=original, search_ms=1, variants=[
        dict(input='nimenhao', cost=1, query=query('nimenhao', '你们好', -10)),
        dict(input='nimehhao', cost=1, query=query('nimehhao', '你们号', -10.5)),
    ])


class EvaluationValidityTest(unittest.TestCase):
    def test_baseline_retains_original_first_and_tail_slot(self):
        words, position = e.menu(capture(), e.BASELINE)
        self.assertEqual(['原始', '你们好', '次选', '三选', '四选', '五选', '你们号', '六选', '七选'], words)
        self.assertEqual('second', position)

    def test_empty_original_menu_can_only_show_correction_first(self):
        value = capture()
        value['original']['candidates'] = []
        words, position = e.menu(value, e.BASELINE)
        self.assertEqual(['你们好'], words)
        self.assertEqual('first', position)

    def test_all_parameters_with_fixed_second_preserve_an_existing_first(self):
        for coefficient in (4, 6, 8):
            for maximum in (1, 2, 3):
                words, _ = e.menu(capture(), (coefficient, 3, maximum, 96, None, None, None, None))
                self.assertEqual('原始', words[0])

    def test_one_visible_correction_does_not_erase_runner_up_uncertainty(self):
        # maximum=1 and window=0.1 exclude the competing text from the display,
        # but its score still prevents an unjustified automatic first choice.
        words, position = e.menu(capture(), (6, 0.1, 1, 96, 2, 1, 2, -2))
        self.assertEqual('second', position)
        self.assertEqual('原始', words[0])

    def test_strong_but_unambiguous_correction_can_move_first(self):
        value = capture()
        value['variants'][1]['query']['candidates'][0]['comment'] = 'LC1:0:8:-20'
        words, position = e.menu(value, (6, 3, 3, 96, 2, 1, 2, -2))
        self.assertEqual('first', position)
        self.assertEqual(['你们好', '原始', '次选'], words[:3])

    def test_soft_deadline_finishes_started_call_but_stops_next(self):
        value = capture()
        value['variants'][0]['query']['ms'] = 30
        self.assertEqual(['原始', '你们好', '次选', '三选', '四选', '五选', '六选', '七选'],
                         e.menu(value, e.BASELINE)[0])
        self.assertIn('你们号', e.menu(value, e.BASELINE, 1e9)[0])

    def test_partial_or_malformed_root_never_promotes_automatically(self):
        for change in ('partial', 'nan', 'wrong_length'):
            value = capture()
            if change == 'partial':
                value['original']['whole'] = False
            else:
                value['original']['candidates'][0]['comment'] = (
                    'LC1:0:8:nan' if change == 'nan' else 'LC1:0:7:-50')
            self.assertNotEqual('first', e.menu(value, (6, 3, 3, 96, 2, 0, 2, -2))[1])

    def test_exponent_and_invalid_weight_metadata(self):
        value = query('nihao', '你好', -10)
        for encoded, expected in [('LC1:0:5:-1e-05', -.00001), ('LC1:0:5:1..2', None),
                                  ('LC1:0:5:-10000', None), ('LC1:0:5:1', None),
                                  ('LC1:0:5:-1e999', None)]:
            value['candidates'][0]['comment'] = encoded
            self.assertEqual(expected, e.weight(value))

    def test_lc2_metadata_valid_and_malformed(self):
        value = query('nihao', '你好', -10)
        for encoded, expected in [
                ('LC2:0:5:-10:phrase:2', -10),
                ('LC2:0:5:-1e-05:sentence:2', -.00001),
                ('LC2:0:5:0:completion:4096', 0),
                ('LC2:0:5:-10:' + 'a' * 24 + ':2', -10),
                ('LC2:0:5:-10:Phrase:2', None),
                ('LC2:0:5:-10:ph2:2', None),
                ('LC2:0:5:-10::2', None),
                ('LC2:0:5:-10:' + 'a' * 25 + ':2', None),
                ('LC2:0:5:-10:phrase:4097', None),
                ('LC2:0:5:-10:phrase:-1', None),
                ('LC2:0:5:-10:phrase:1.5', None),
                ('LC2:0:5:-10:phrase:2x', None),
                ('LC2:0:5:-10:phrase:2:', None),
                ('LC2:0:5:-10:phrase', None),
                ('LC2:0:5:-10:phrase:2:3', None),
                ('LC2:0:5:nan:phrase:2', None),
                ('LC2:0:5:1:phrase:2', None),
                ('LC2:0:5:-10000:phrase:2', None),
                ('LC2:0:5:-10:phrase:2 ', None),
                ('LC2:0:4:-10:phrase:2', None),
                ('LC2:1:5:-10:phrase:2', None),
                ('LC2:0:5:-10:phrase:+2', None),
                ('LC2:0:5:-10:phrase: 2', None)]:
            value['candidates'][0]['comment'] = encoded
            self.assertEqual(expected, e.weight(value), encoded)
        value['candidates'][0]['comment'] = 'LC2:0:5:-10:phrase:' + '0' * 108 + '2'
        self.assertEqual(128, len(value['candidates'][0]['comment']))
        self.assertEqual(-10, e.weight(value))
        value['candidates'][0]['comment'] = 'LC2:0:5:-10:phrase:' + '0' * 109 + '2'
        self.assertIsNone(e.weight(value))

    def test_timing_records_budget_overrun(self):
        value = capture()
        value['variants'][0]['query']['ms'] = 30
        measured = e.timing({'example': value}, 96, 24)
        self.assertEqual(1, measured['visited']['max'])
        self.assertEqual(30, measured['probe_ms']['max'])

    def test_existing_first_two_are_not_counted_as_new_corrections(self):
        value = capture()
        value['original']['candidates'][1]['text'] = '你们好'
        words, _ = e.menu(value, e.BASELINE)
        self.assertEqual(1, words.count('你们好'))
        self.assertEqual('你们号', words[1])

    def test_corpus_split_and_count_are_independent_of_decoder(self):
        rows = e.samples()
        self.assertEqual(292, len(rows))
        self.assertEqual(96, sum(r['split'] == 'validation' and r['kind'] not in ('clean', 'protected') for r in rows))
        self.assertEqual(46, sum(r['split'] == 'validation' and r['kind'] in ('clean', 'protected') for r in rows))
        for row in rows:
            self.assertRegex(row['raw'], "^[a-z']{2,25}$")

    def test_truncated_capture_fails(self):
        with self.assertRaises(AssertionError):
            list(e.blocks('RAW\tnihao\t1\t1\nCAND\t你好\tLC1:0:5:-10\n'))


if __name__ == '__main__':
    unittest.main()

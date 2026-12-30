#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
import unittest

import evaluate as e
import round2 as r
from prepare_profile import model_settings


def candidate(text, raw, score=-10, ms=1):
    return dict(text=text, comment=f'LC1:0:{len(raw)}:{score}', ms=ms)


def fixture():
    raw, fixed = 'womenhao', 'nimenhao'
    original = dict(input=raw, whole=True, ms=1,
                    candidates=[candidate(t, raw, -30) for t in ('原始', '次选', '三选', '四选', '五选', '六选', '七选')])
    query = dict(input=fixed, whole=True, ms=1,
                 candidates=[candidate('你们号', fixed, -22, 1), candidate('你们好', fixed, -10, 30)])
    return dict(queries={raw: original, fixed: query}, searches={
        'baseline': {raw: dict(search_ms=1, variants=[dict(input=fixed, cost=1)])}})


class RoundTwoValidityTest(unittest.TestCase):
    def test_legal_segmentation_does_not_mean_intended_spelling(self):
        self.assertTrue(r.legal('niao'))
        self.assertTrue(r.legal("chang'an"))
        self.assertTrue(r.legal('womenhao'))
        self.assertFalse(r.legal('wom'))
        self.assertFalse(r.legal("'an"))
        self.assertFalse(r.legal('qs'))

    def test_secondary_chinese_requires_its_own_full_metadata(self):
        data = fixture()
        self.assertEqual('你们好', r.menu(data, 'womenhao', ['baseline', 4, 6, 'second'], 24)[0][1])
        data = fixture()
        data['queries']['nimenhao']['candidates'][1]['comment'] = 'LC1:0:3:-10'
        self.assertEqual('你们号', r.menu(data, 'womenhao', ['baseline', 4, 6, 'second'], 24)[0][1])

    def test_secondary_chinese_accepts_strict_lc2_metadata(self):
        data = fixture()
        data['queries']['nimenhao']['candidates'][1]['comment'] = 'LC2:0:8:-10:sentence:3'
        self.assertEqual('你们好', r.menu(data, 'womenhao', ['baseline', 4, 6, 'second'], 24)[0][1])
        data = fixture()
        data['queries']['nimenhao']['candidates'][1]['comment'] = 'LC2:0:8:-10:bad-kind:3'
        self.assertEqual('你们号', r.menu(data, 'womenhao', ['baseline', 4, 6, 'second'], 24)[0][1])

    def test_lc2_candidate_weight_validation(self):
        query = dict(input='nimenhao', candidates=[candidate('你们好', 'nimenhao', -10)])
        item = query['candidates'][0]
        for comment, expected in [
                ('LC2:0:8:-10:phrase:3', -10),
                ('LC2:0:8:-1.5:sentence:3', -1.5),
                ('LC2:0:8:0:table:0', 0),
                ('LC2:0:8:-10:Phrase:3', None),
                ('LC2:0:8:-10:phrase:4097', None),
                ('LC2:0:8:-10:phrase:-1', None),
                ('LC2:0:8:-10:phrase:3x', None),
                ('LC2:0:8:-10:phrase', None),
                ('LC2:0:7:-10:phrase:3', None),
                ('LC2:0:8:1:phrase:3', None),
                ('LC1:0:8:-10', -10)]:
            item['comment'] = comment
            self.assertEqual(expected, r.candidate_weight(query, item), comment)

    def test_multi_candidate_work_is_charged_before_next_variant(self):
        data = fixture()
        _, _, _, visits, elapsed = r.alternatives(data, 'womenhao', ['baseline', 4, 6, 'second'], 24)
        self.assertEqual(1, visits)
        self.assertEqual(30, elapsed)

    def test_secondary_candidate_cannot_be_used_when_first_is_partial(self):
        data = fixture()
        data['queries']['nimenhao']['whole'] = False
        self.assertEqual([], r.menu(data, 'womenhao', ['baseline', 4, 6, 'second'], 24)[1])

    def test_legal_protection_and_relaxation_are_independent_policies(self):
        data = fixture()
        self.assertEqual('你们好', r.menu(data, 'womenhao', ['baseline', 4, 6, 'relaxed_legal'], 24)[0][0])
        self.assertEqual('原始', r.menu(data, 'womenhao', ['baseline', 4, 6, 'protect_legal'], 24)[0][0])
        self.assertEqual('原始', r.menu(data, 'womenhao', ['baseline', 4, 6, 'second'], 24)[0][0])

    def test_incomplete_second_original_blocks_automatic_promotion(self):
        data = fixture()
        data['queries']['womenhao']['candidates'][1]['comment'] = ''
        self.assertEqual('原始', r.menu(data, 'womenhao', ['baseline', 4, 6, 'relaxed_legal'], 24)[0][0])

    def test_baseline_matches_previous_evaluator_with_scored_metadata(self):
        data = fixture()
        old = dict(original=data['queries']['womenhao'], search_ms=1,
                   variants=[dict(input='nimenhao', cost=1, query=data['queries']['nimenhao'])])
        self.assertEqual(e.menu(old, e.BASELINE)[0], r.menu(data, 'womenhao', r.BASELINE, 24)[0])

    def test_new_validation_is_disjoint_and_keeps_length_boundary(self):
        rows = r.samples('validation')
        self.assertEqual(144, len(rows))
        clean = [row for row in rows if row['kind'] == 'clean']
        self.assertEqual(24, len(clean))
        self.assertEqual(4, sum(len(row['raw']) > 24 for row in clean))
        self.assertEqual(96, sum(row['kind'] not in ('clean', 'protected') for row in rows))

    def test_model_parameters_are_taken_from_the_product(self):
        constants, patch = model_settings()
        self.assertEqual(21443628, constants['size'])
        self.assertEqual('qwen-zh-hans', patch['grammar/language'])
        self.assertEqual(-14, patch['grammar/collocation_penalty'])
        self.assertIs(True, patch['translator/contextual_suggestions'])

    def test_harm_to_normal_input_cannot_be_offset_by_typo_gains(self):
        self.assertFalse(r.gate(dict(top1=0, top3=1), dict(top1=10, top3=10, changed_first=1)))


if __name__ == '__main__':
    unittest.main()

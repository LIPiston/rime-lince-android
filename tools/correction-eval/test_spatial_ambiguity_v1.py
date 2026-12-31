# SPDX-License-Identifier: LGPL-2.1-or-later
"""Validate the frozen spatial-ambiguity-v1 acceptance corpus and its zero-overlap contract."""
import hashlib
import json
from pathlib import Path
import unittest

import evaluate as e
import round2 as r
import test_heldout_v7

CORPUS = e.HERE / 'spatial-ambiguity-v1.json'
MULTI_TYPO = e.ROOT / 'build/correction-eval/w19/multi-typo-dev.json'
PREVIOUS = ('corpus.json', 'heldout-v2.json', 'heldout-v3.json',
            'heldout-v4.json', 'heldout-v5.json', 'heldout-v6.json',
            'heldout-v7.json', 'short-collision-dev.json')
BUCKETS = ('spatial_single', 'confusion_mixed', 'ambiguous_short', 'clean_phrases')
BASE_COUNTS = {'spatial_single': 26, 'confusion_mixed': 20,
               'ambiguous_short': 20, 'clean_phrases': 44}
ROW_COUNTS = {'spatial_single': 180, 'confusion_mixed': 200,
              'ambiguous_short': 60, 'clean_phrases': 44, 'protected': 30}
TOTAL_ROWS = 514
SPATIAL_ERROR_KINDS = ('neighbor', 'diagonal', 'omission', 'duplicate',
                       'insertion', 'transposition')
CONFUSION_SPATIAL_KINDS = ('neighbor', 'omission', 'insertion')
AMBIGUOUS_ERROR_KINDS = ('neighbor', 'diagonal')
CONFUSION_KINDS = (
    {'kind': 'h_f', 'from': 'h', 'to': 'f'},
    {'kind': 'l_n', 'from': 'l', 'to': 'n'},
    {'kind': 'n_l', 'from': 'n', 'to': 'l'},
)
CONFUSION_COMBOS = ('h_f+neighbor', 'l_n+omission', 'n_l+insertion')
PROTECTED_GROUPS = ('short', 'english', 'ambiguous', 'abbreviation', 'incomplete')
PROTECTED_COUNTS = {name: 6 for name in PROTECTED_GROUPS}
GATES = {
    'flag_off_byte_identical': True,
    'changed_normal_top1': 0,
    'changed_protected_top1': 0,
    'min_top3_gain_model_on': 8,
    'min_top3_gain_model_off': 8,
    'top1_non_regression': True,
    'top8_non_regression': True,
    'max_budget_exhausted_increase_pp': 1.0,
    'max_action_p95_ratio': 1.10,
}
EXPECTED_KEYS = {
    'description', 'schema_version', 'frozen_before_decode', 'previous_corpora',
    'gates', 'spatial_single_error_kinds', 'ambiguous_short_error_kinds',
    'confusion_kinds', 'confusion_combo_kinds', 'spatial_single',
    'confusion_mixed', 'ambiguous_short', 'clean_phrases', 'protected',
}
EXPOSED_ROWS = 2138
V7_ROWS = 476
ROWS = ('qwertyuiop', 'asdfghjkl', 'zxcvbnm')
POSITIONS = {}
for _row, _keys in enumerate(ROWS):
    for _col, _key in enumerate(_keys):
        POSITIONS[_key] = (_col + 0.5 * _row, _row)


def normalize(value):
    """Canonical comparison string: lowercase, no whitespace or separators."""
    return ''.join(ch for ch in value.strip().lower()
                   if not ch.isspace() and ch not in "'’-·")


def _pick(items, key):
    digest = hashlib.sha256(key.encode()).digest()
    return items[int.from_bytes(digest[:2], 'big') % len(items)]


def _index(base, kind):
    digest = hashlib.sha256((base + kind).encode()).digest()
    return int.from_bytes(digest[:2], 'big') % len(base)


def _horizontal(key):
    for row in ROWS:
        if key in row:
            col = row.index(key)
            result = []
            if col:
                result.append(row[col - 1])
            if col + 1 < len(row):
                result.append(row[col + 1])
            return result
    raise AssertionError(key)


def _diagonal(key):
    x, y = POSITIONS[key]
    result = []
    for row_index, row in enumerate(ROWS):
        if abs(row_index - y) != 1:
            continue
        for col, other in enumerate(row):
            if abs(col + 0.5 * row_index - x) == 0.5:
                result.append(other)
    return result


def neighbor(base):
    at = _index(base, 'neighbor')
    near = _pick(_horizontal(base[at]), base + 'neighbor' + str(at))
    return base[:at] + near + base[at + 1:]


def diagonal(base):
    at = _index(base, 'diagonal')
    near = _pick(_diagonal(base[at]), base + 'diagonal' + str(at))
    return base[:at] + near + base[at + 1:]


def omission(base):
    at = _index(base, 'omission')
    return base[:at] + base[at + 1:]


def duplicate(base):
    at = _index(base, 'duplicate')
    return base[:at] + base[at] + base[at:]


def insertion(base):
    at = _index(base, 'insertion')
    near = _pick(_horizontal(base[at]), base + 'insertion' + str(at))
    return base[:at + 1] + near + base[at + 1:]


def transposition(base):
    positions = [index for index in range(len(base) - 1) if base[index] != base[index + 1]]
    at = _pick(positions, base + 'transposition')
    return base[:at] + base[at + 1] + base[at] + base[at + 2:]


SPATIAL_MUTATIONS = {
    'neighbor': neighbor,
    'diagonal': diagonal,
    'omission': omission,
    'duplicate': duplicate,
    'insertion': insertion,
    'transposition': transposition,
}


def confusion_index(base, mapping):
    positions = [index for index, ch in enumerate(base) if ch == mapping['to']]
    assert positions, (base, mapping)
    return _pick(positions, base + mapping['kind'])


def confusion_single(base, mapping):
    at = confusion_index(base, mapping)
    return base[:at] + mapping['from'] + base[at + 1:]


def confusion_combos(base):
    """Return the three deterministic two-error combinations in frozen order."""
    result = {}
    mapping = CONFUSION_KINDS[0]
    at = confusion_index(base, mapping)
    chars = list(base)
    chars[at] = mapping['from']
    other = _pick([index for index in range(len(base)) if index != at],
                  base + CONFUSION_COMBOS[0])
    chars[other] = _pick(_horizontal(base[other]),
                         base + CONFUSION_COMBOS[0] + str(other))
    result[CONFUSION_COMBOS[0]] = ''.join(chars)

    mapping = CONFUSION_KINDS[1]
    at = confusion_index(base, mapping)
    chars = list(base)
    chars[at] = mapping['from']
    substituted = ''.join(chars)
    other = _pick([index for index in range(len(base)) if index != at],
                  base + CONFUSION_COMBOS[1])
    result[CONFUSION_COMBOS[1]] = substituted[:other] + substituted[other + 1:]

    mapping = CONFUSION_KINDS[2]
    at = confusion_index(base, mapping)
    chars = list(base)
    chars[at] = mapping['from']
    substituted = ''.join(chars)
    other = _pick([index for index in range(len(base)) if index != at],
                  base + CONFUSION_COMBOS[2])
    near = _pick(_horizontal(base[other]),
                 base + CONFUSION_COMBOS[2] + str(other))
    result[CONFUSION_COMBOS[2]] = substituted[:other + 1] + near + substituted[other + 1:]
    return result


def verify_corpus(corpus):
    assert corpus['description']
    assert type(corpus['schema_version']) is int and corpus['schema_version'] == 1
    assert corpus['frozen_before_decode'] is True
    assert corpus['previous_corpora'] == list(PREVIOUS)
    assert corpus['spatial_single_error_kinds'] == list(SPATIAL_ERROR_KINDS)
    assert corpus['ambiguous_short_error_kinds'] == list(AMBIGUOUS_ERROR_KINDS)
    assert corpus['confusion_kinds'] == list(CONFUSION_KINDS)
    assert corpus['confusion_combo_kinds'] == list(CONFUSION_COMBOS)
    gates = corpus['gates']
    assert set(gates) == set(GATES)
    for key, expected in GATES.items():
        assert type(gates[key]) is type(expected), (key, type(gates[key]))
        assert gates[key] == expected, (key, gates[key])
    assert set(corpus) == EXPECTED_KEYS, set(corpus) ^ EXPECTED_KEYS


def samples(path=CORPUS):
    corpus = json.loads(Path(path).read_text())
    verify_corpus(corpus)
    result = []
    bases = {}
    for bucket in BUCKETS:
        for segmented, target in corpus[bucket]:
            tokens = segmented.split()
            assert tokens and ' '.join(tokens) == segmented, segmented
            assert all(token.isascii() and token.isalpha() and token.islower()
                       for token in tokens), segmented
            assert all(token in r.syllables() for token in tokens), segmented
            assert target and not any(ch.isascii() or ch.isspace() for ch in target), target
            base = ''.join(tokens)
            assert base not in bases, base
            bases[base] = target
            result.append(dict(bucket=bucket, kind='clean', raw=base, base=base, target=target))
            if bucket == 'spatial_single':
                assert 4 <= len(base) <= 24, base
                kinds = SPATIAL_ERROR_KINDS
            elif bucket == 'confusion_mixed':
                assert len(base) <= 23, base
                assert all(ch in base for ch in 'fln'), base
                kinds = CONFUSION_SPATIAL_KINDS
                for mapping in CONFUSION_KINDS:
                    raw = confusion_single(base, mapping)
                    assert raw != base and raw.isascii() and raw.isalpha() and raw.islower(), raw
                    assert 3 <= len(raw) <= 24, raw
                    result.append(dict(bucket=bucket, kind=mapping['kind'], raw=raw,
                                       base=base, target=target))
            elif bucket == 'ambiguous_short':
                assert 2 <= len(target) <= 4, target
                assert len(tokens) in (2, 3), segmented
                kinds = AMBIGUOUS_ERROR_KINDS
            else:
                assert bucket == 'clean_phrases' and 4 <= len(base) <= 24, base
                kinds = ()
            for kind in kinds:
                raw = SPATIAL_MUTATIONS[kind](base)
                if len(raw) > 24:
                    continue
                assert raw != base and raw.isascii() and raw.isalpha() and raw.islower(), (kind, raw)
                assert 3 <= len(raw) <= 24, (kind, raw)
                result.append(dict(bucket=bucket, kind=kind, raw=raw, base=base, target=target))
            if bucket == 'confusion_mixed':
                for kind, raw in confusion_combos(base).items():
                    assert raw != base and raw.isascii() and raw.isalpha() and raw.islower(), (kind, raw)
                    assert 3 <= len(raw) <= 24, (kind, raw)
                    result.append(dict(bucket=bucket, kind=kind, raw=raw,
                                       base=base, target=target))
    groups = corpus['protected']
    assert set(groups) == set(PROTECTED_GROUPS), (set(groups), set(PROTECTED_GROUPS))
    for name in PROTECTED_GROUPS:
        assert groups[name], name
        for raw in groups[name]:
            assert isinstance(raw, str) and raw == raw.strip() and ' ' not in raw, raw
            assert raw.isascii() and raw == raw.lower(), raw
            result.append(dict(bucket='protected', kind='protected', group=name,
                               raw=raw, base=raw, target=None))
    return result


def prior_rows():
    """All rows of v1–v7 and short-collision-dev via the frozen v7 parser helpers."""
    exposed = test_heldout_v7.exposed_rows()
    v7 = test_heldout_v7.samples()
    assert len(exposed) == EXPOSED_ROWS, len(exposed)
    assert len(v7) == V7_ROWS, len(v7)
    return exposed + v7


class SpatialAmbiguityV1ValidityTest(unittest.TestCase):
    def test_layout_and_bucket_counts(self):
        corpus = json.loads(CORPUS.read_text())
        verify_corpus(corpus)
        for bucket, count in BASE_COUNTS.items():
            self.assertEqual(count, len(corpus[bucket]), bucket)
        for name, count in PROTECTED_COUNTS.items():
            self.assertEqual(count, len(corpus['protected'][name]), name)
        rows = samples()
        for bucket, count in ROW_COUNTS.items():
            self.assertEqual(count, sum(1 for row in rows if row['bucket'] == bucket), bucket)
        self.assertEqual(TOTAL_ROWS, len(rows))
        self.assertEqual(sum(BASE_COUNTS.values()),
                         sum(1 for row in rows if row['kind'] == 'clean'))
        self.assertEqual(sum(PROTECTED_COUNTS.values()),
                         sum(1 for row in rows if row['bucket'] == 'protected'))

    def test_deterministic_expansion(self):
        first = samples()
        second = samples()
        self.assertEqual(first, second)
        for row in first:
            if row['kind'] != 'clean':
                continue
            errors = [other for other in first
                      if other['bucket'] == row['bucket']
                      and other['base'] == row['base']
                      and other['kind'] != 'clean']
            if row['bucket'] == 'spatial_single':
                expected = 4 if len(row['base']) == 24 else 6
            else:
                expected = {'confusion_mixed': 9, 'ambiguous_short': 2,
                            'clean_phrases': 0}[row['bucket']]
            self.assertEqual(expected, len(errors), row)
            raws = {other['raw'] for other in errors}
            self.assertEqual(expected, len(raws), row)
            self.assertNotIn(row['raw'], raws, row)
            for other in errors:
                self.assertEqual(row['target'], other['target'], row)
                self.assertTrue(other['raw'].isascii() and other['raw'] == other['raw'].lower(), other)
        kinds = {row['kind'] for row in first if row['bucket'] != 'protected'}
        expected_kinds = ({'clean'} | set(SPATIAL_ERROR_KINDS) | set(AMBIGUOUS_ERROR_KINDS)
                          | set(CONFUSION_COMBOS) | {item['kind'] for item in CONFUSION_KINDS})
        self.assertEqual(expected_kinds, kinds)

    def test_all_raw_inputs_are_unique_and_all_targets_are_unique(self):
        rows = samples()
        for row in rows:
            raw = row['raw']
            self.assertTrue(raw.isascii() and raw == raw.lower(), raw)
            if row['bucket'] == 'protected' and row['group'] == 'ambiguous':
                self.assertIn("'", raw)
                self.assertFalse(raw.startswith("'") or raw.endswith("'") or "''" in raw, raw)
            else:
                self.assertTrue(raw.isalpha(), raw)
        raws = [row['raw'] for row in rows]
        self.assertEqual(len(raws), len(set(raws)))
        normalized = [normalize(raw) for raw in raws]
        self.assertEqual(len(normalized), len(set(normalized)))
        targets = [row['target'] for row in rows if row['kind'] == 'clean']
        self.assertEqual(len(targets), len(set(targets)))
        normalized_targets = [normalize(target) for target in targets]
        self.assertEqual(len(normalized_targets), len(set(normalized_targets)))

    def test_zero_overlap_with_prior_corpora(self):
        new = samples()
        old = prior_rows()
        self.assertEqual(EXPOSED_ROWS + V7_ROWS, len(old))
        old_raws = {normalize(row['raw']) for row in old}
        old_targets = {normalize(row['target']) for row in old if row['target']}
        new_raws = {normalize(row['raw']) for row in new}
        new_targets = {normalize(row['target']) for row in new if row['target']}
        self.assertFalse(new_raws & old_raws, sorted(new_raws & old_raws)[:10])
        self.assertFalse(new_targets & old_targets, sorted(new_targets & old_targets)[:10])

    def test_zero_overlap_with_optional_multi_typo_dev(self):
        if not MULTI_TYPO.exists():
            self.skipTest('optional ignored corpus build/correction-eval/w19/multi-typo-dev.json is absent')
        data = json.loads(MULTI_TYPO.read_text())
        rows = data['rows']
        self.assertTrue(rows)
        old_raws = {normalize(row['raw']) for row in rows}
        old_raws.update(normalize(row['base']) for row in rows if row.get('base'))
        old_targets = {normalize(row['target']) for row in rows if row.get('target')}
        new = samples()
        new_raws = {normalize(row['raw']) for row in new}
        new_targets = {normalize(row['target']) for row in new if row['target']}
        self.assertFalse(new_raws & old_raws, sorted(new_raws & old_raws)[:10])
        self.assertFalse(new_targets & old_targets, sorted(new_targets & old_targets)[:10])

    def test_sources_use_valid_segmented_syllables(self):
        corpus = json.loads(CORPUS.read_text())
        for bucket in BUCKETS:
            for segmented, target in corpus[bucket]:
                tokens = segmented.split()
                self.assertEqual(' '.join(tokens), segmented)
                for token in tokens:
                    self.assertIn(token, r.syllables(), segmented)
                self.assertTrue(target, segmented)
                self.assertFalse(any(ch.isascii() or ch.isspace() for ch in target), target)

    def test_spatial_single_expands_full_length_and_all_error_kinds(self):
        corpus = json.loads(CORPUS.read_text())
        bases = {segmented.replace(' ', ''): target
                 for segmented, target in corpus['spatial_single']}
        self.assertEqual(BASE_COUNTS['spatial_single'], len(bases))
        self.assertEqual(set(range(4, 25)), {len(base) for base in bases})
        rows = [row for row in samples() if row['bucket'] == 'spatial_single']
        self.assertEqual(set(SPATIAL_ERROR_KINDS) | {'clean'}, {row['kind'] for row in rows})
        for base, target in bases.items():
            expected = [kind for kind in SPATIAL_ERROR_KINDS
                        if 3 <= len(SPATIAL_MUTATIONS[kind](base)) <= 24]
            got = [row['kind'] for row in rows if row['base'] == base and row['kind'] != 'clean']
            self.assertEqual(expected, got, base)
            for kind in expected:
                row = next(row for row in rows if row['base'] == base and row['kind'] == kind)
                self.assertEqual(SPATIAL_MUTATIONS[kind](base), row['raw'])
                self.assertEqual(target, row['target'])

    def test_confusion_mixed_covers_directional_mappings_and_combinations(self):
        corpus = json.loads(CORPUS.read_text())
        bases = {segmented.replace(' ', ''): target
                 for segmented, target in corpus['confusion_mixed']}
        self.assertEqual(BASE_COUNTS['confusion_mixed'], len(bases))
        for base in bases:
            self.assertTrue(all(ch in base for ch in 'fln'), base)
            self.assertLessEqual(len(base), 23, base)
        rows = [row for row in samples() if row['bucket'] == 'confusion_mixed']
        clean = {row['base']: row['target'] for row in rows if row['kind'] == 'clean'}
        self.assertEqual(bases, clean)
        for mapping in CONFUSION_KINDS:
            kind_rows = [row for row in rows if row['kind'] == mapping['kind']]
            self.assertEqual(len(clean), len(kind_rows), mapping['kind'])
            for row in kind_rows:
                base, raw = row['base'], row['raw']
                self.assertEqual(clean[base], row['target'])
                changed = [index for index, (old, new) in enumerate(zip(base, raw)) if old != new]
                self.assertEqual(1, len(changed), row)
                at = changed[0]
                self.assertEqual(mapping['to'], base[at], row)
                self.assertEqual(mapping['from'], raw[at], row)
                positions = [index for index, ch in enumerate(base) if ch == mapping['to']]
                self.assertEqual(_pick(positions, base + mapping['kind']), at, row)
        for kind in CONFUSION_SPATIAL_KINDS:
            kind_rows = [row for row in rows if row['kind'] == kind]
            self.assertEqual(len(clean), len(kind_rows), kind)
        deltas = {'h_f+neighbor': 0, 'l_n+omission': -1, 'n_l+insertion': 1}
        for kind in CONFUSION_COMBOS:
            kind_rows = [row for row in rows if row['kind'] == kind]
            self.assertEqual(len(clean), len(kind_rows), kind)
            for row in kind_rows:
                self.assertEqual(len(row['base']) + deltas[kind], len(row['raw']), row)
                self.assertNotEqual(row['base'], row['raw'])
                self.assertEqual(clean[row['base']], row['target'])

    def test_ambiguous_short_are_short_collision_words(self):
        corpus = json.loads(CORPUS.read_text())
        self.assertEqual(BASE_COUNTS['ambiguous_short'], len(corpus['ambiguous_short']))
        syllables = set()
        for segmented, target in corpus['ambiguous_short']:
            tokens = segmented.split()
            self.assertIn(len(tokens), (2, 3), segmented)
            self.assertTrue(2 <= len(target) <= 4, target)
            base = ''.join(tokens)
            self.assertTrue(4 <= len(base) <= 12, base)
            syllables.add(len(tokens))
        self.assertEqual({2, 3}, syllables)

    def test_protected_classes_are_meaningful(self):
        corpus = json.loads(CORPUS.read_text())
        groups = corpus['protected']
        self.assertEqual(set(PROTECTED_GROUPS), set(groups))
        for name in PROTECTED_GROUPS:
            self.assertEqual(PROTECTED_COUNTS[name], len(groups[name]), name)
        for raw in groups['short']:
            self.assertTrue(raw.isascii() and raw.isalpha() and raw.islower(), raw)
            self.assertLessEqual(len(raw), 4)
            self.assertIn(raw, r.syllables(), raw)
        for raw in groups['english']:
            self.assertTrue(raw.isascii() and raw.isalpha() and raw.islower(), raw)
            self.assertTrue(4 <= len(raw) <= 8, raw)
        for raw in groups['ambiguous']:
            self.assertIn("'", raw)
            self.assertTrue(raw.isascii() and raw == raw.lower(), raw)
            self.assertFalse(raw.startswith("'") or raw.endswith("'"), raw)
            self.assertNotIn("''", raw, raw)
            self.assertTrue(all(part.isalpha() and part.islower() for part in raw.split("'")), raw)
            self.assertTrue(r.legal(raw), raw)
        for raw in groups['abbreviation']:
            self.assertTrue(raw.isascii() and raw.isalpha() and raw.islower(), raw)
            self.assertTrue(2 <= len(raw) <= 4, raw)
        rows = samples()
        bases = {row['base'] for row in rows if row['kind'] == 'clean'}
        for raw in groups['incomplete']:
            self.assertTrue(raw.isascii() and raw.isalpha() and raw.islower(), raw)
            self.assertFalse(r.legal(raw), raw)
            self.assertTrue(any(base.startswith(raw) and len(raw) < len(base)
                                for base in bases), raw)

    def test_length_boundaries_cover_full_range(self):
        rows = [row for row in samples() if row['bucket'] != 'protected']
        lengths = [len(row['raw']) for row in rows]
        self.assertTrue(all(3 <= length <= 24 for length in lengths), sorted(set(lengths)))
        self.assertEqual(3, min(lengths))
        self.assertEqual(24, max(lengths))
        self.assertTrue(any(length <= 7 for length in lengths))
        self.assertTrue(any(8 <= length <= 15 for length in lengths))
        self.assertTrue(any(16 <= length <= 24 for length in lengths))


if __name__ == '__main__':
    unittest.main()

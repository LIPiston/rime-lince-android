# SPDX-License-Identifier: LGPL-2.1-or-later
"""Validate the frozen heldout-v6 blind-test corpus and its zero-overlap contract."""
import hashlib
import json
from pathlib import Path
import unittest

import evaluate as e
import round2 as r
import round3

CORPUS = e.HERE / 'heldout-v6.json'
PREVIOUS = ('corpus.json', 'heldout-v2.json', 'heldout-v3.json',
            'heldout-v4.json', 'heldout-v5.json', 'short-collision-dev.json')
SOURCES = ('phrases', 'short_words', 'proper_names')
PROTECTED_GROUPS = ('short', 'abbreviation', 'ambiguous', 'incomplete', 'english')
ERROR_KINDS = ('substitution', 'duplicate', 'omission', 'insertion', 'transposition')
BUCKET_COUNTS = {'phrases': 50, 'short_words': 20, 'proper_names': 16,
                 'prefix_truncations': 10, 'protected': 30}


def normalize(value):
    """Canonical comparison string: lowercase, no whitespace or separators."""
    return ''.join(ch for ch in value.strip().lower()
                   if not ch.isspace() and ch not in "'’-·")


def mutations(segmented):
    base = segmented.replace(' ', '')
    at = int.from_bytes(hashlib.sha256(base.encode()).digest()[:2], 'big') % (len(base) - 1)
    row = next(row for row in e.ROWS if base[at] in row)
    column = row.index(base[at])
    near = row[column + 1] if column + 1 < len(row) else row[column - 1]
    swap = next(i for i in list(range(at, len(base) - 1)) + list(range(at))
                if base[i] != base[i + 1])
    return {
        'substitution': base[:at] + near + base[at + 1:],
        'duplicate': base[:at] + base[at] + base[at:],
        'omission': base[:at] + base[at + 1:],
        'insertion': base[:at + 1] + near + base[at + 1:],
        'transposition': base[:swap] + base[swap + 1] + base[swap] + base[swap + 2:],
    }


def verify_corpus(corpus):
    assert corpus['description']
    assert corpus['previous_corpora'] == list(PREVIOUS)
    assert tuple(corpus['error_kinds']) == ERROR_KINDS
    assert set(corpus) == {'description', 'previous_corpora', 'error_kinds', 'phrases',
                           'short_words', 'proper_names', 'prefix_truncations', 'protected'}


def samples(path=CORPUS):
    corpus = json.loads(Path(path).read_text())
    verify_corpus(corpus)
    result = []
    bases = {}
    for source in SOURCES:
        for segmented, target in corpus[source]:
            tokens = segmented.split()
            assert tokens and ' '.join(tokens) == segmented, segmented
            assert all(token.isascii() and token.isalpha() and token.islower()
                       for token in tokens), segmented
            assert all(token in r.syllables() for token in tokens), segmented
            assert target and not any(ch.isascii() or ch.isspace() for ch in target), target
            base = ''.join(tokens)
            assert base not in bases, base
            bases[base] = target
            result.append(dict(split='blind', kind='clean', source=source, raw=base,
                               base=base, target=target))
            for kind, raw in mutations(segmented).items():
                assert raw != base and raw.isascii() and raw.isalpha() and raw.islower(), (kind, raw)
                result.append(dict(split='blind', kind=kind, source=source, raw=raw,
                                   base=base, target=target))
    for raw, base, target in corpus['prefix_truncations']:
        assert base in bases, base
        assert bases[base] == target, (base, target)
        assert raw.startswith(base) and len(raw) > len(base), (raw, base)
        assert raw.isascii() and raw.isalpha() and raw.islower() and len(raw) <= 24, raw
        result.append(dict(split='blind', kind='prefix_truncation', source='prefix_truncation',
                           raw=raw, base=base, target=target))
    groups = corpus['protected']
    assert set(groups) == set(PROTECTED_GROUPS), (set(groups), set(PROTECTED_GROUPS))
    for name in PROTECTED_GROUPS:
        assert groups[name], name
        for raw in groups[name]:
            assert isinstance(raw, str) and raw == raw.strip() and ' ' not in raw, raw
            assert raw.isascii() and raw == raw.lower(), raw
            result.append(dict(split='blind', kind='protected', source='protected',
                               raw=raw, base=raw, target=None))
    return result


def _v5_rows():
    corpus = json.loads((e.HERE / 'heldout-v5.json').read_text())
    rows = []
    for split in ('dev', 'validation'):
        section = corpus[split]
        for source in ('phrases', 'proper_names'):
            for segmented, target in section[source]:
                base = segmented.replace(' ', '')
                rows.append(dict(raw=base, target=target))
                for raw in mutations(segmented).values():
                    rows.append(dict(raw=raw, target=target))
        for raw, base, target in section['prefix_truncations']:
            rows.append(dict(raw=raw, target=target))
        groups = section['protected']
        for name in PROTECTED_GROUPS:
            for raw in groups[name]:
                rows.append(dict(raw=raw, target=None))
    return rows


def _short_rows():
    data = json.loads((e.HERE / 'short-collision-dev.json').read_text())
    rows = []
    for group in ('target_corrections', 'normal', 'protect'):
        for item in data['groups'][group]:
            rows.append(dict(raw=item['raw'], target=item.get('target')))
    return rows


def exposed_rows():
    rows = []
    for row in (e.samples() + r.samples('validation') +
                round3.samples(e.HERE / 'heldout-v3.json') +
                round3.samples(e.HERE / 'heldout-v4.json') + _v5_rows() + _short_rows()):
        rows.append(dict(raw=row['raw'], target=row.get('target')))
    return rows


class HeldoutV6ValidityTest(unittest.TestCase):
    def test_layout_and_bucket_counts(self):
        corpus = json.loads(CORPUS.read_text())
        verify_corpus(corpus)
        self.assertEqual(BUCKET_COUNTS['phrases'], len(corpus['phrases']))
        self.assertEqual(BUCKET_COUNTS['short_words'], len(corpus['short_words']))
        self.assertEqual(BUCKET_COUNTS['proper_names'], len(corpus['proper_names']))
        self.assertEqual(BUCKET_COUNTS['prefix_truncations'], len(corpus['prefix_truncations']))
        self.assertEqual(BUCKET_COUNTS['protected'],
                         sum(len(v) for v in corpus['protected'].values()))
        rows = samples()
        clean = [row for row in rows if row['kind'] == 'clean']
        self.assertEqual(sum(BUCKET_COUNTS[s] for s in SOURCES), len(clean))
        self.assertEqual(len(clean) * len(ERROR_KINDS),
                         sum(1 for row in rows if row['kind'] in ERROR_KINDS))
        self.assertEqual(BUCKET_COUNTS['prefix_truncations'],
                         sum(1 for row in rows if row['kind'] == 'prefix_truncation'))
        self.assertEqual(BUCKET_COUNTS['protected'],
                         sum(1 for row in rows if row['kind'] == 'protected'))
        self.assertEqual(556, len(rows))

    def test_deterministic_expansion(self):
        first = samples()
        second = samples()
        self.assertEqual(first, second)
        for row in first:
            if row['kind'] == 'clean':
                errs = {r['raw'] for r in first
                        if r['kind'] in ERROR_KINDS and r['base'] == row['base']}
                self.assertEqual(len(ERROR_KINDS), len(errs))
                self.assertNotIn(row['raw'], errs)
            self.assertTrue(row['raw'].isascii() and row['raw'] == row['raw'].lower(), row)

    def test_all_raw_inputs_are_unique_and_all_targets_are_unique(self):
        rows = samples()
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
        old = exposed_rows()
        self.assertEqual(1582, len(old))
        old_raws = {normalize(row['raw']) for row in old}
        old_targets = {normalize(row['target']) for row in old if row['target']}
        new_raws = {normalize(row['raw']) for row in new}
        new_targets = {normalize(row['target']) for row in new if row['target']}
        self.assertFalse(new_raws & old_raws, sorted(new_raws & old_raws)[:10])
        self.assertFalse(new_targets & old_targets, sorted(new_targets & old_targets)[:10])

    def test_short_words_are_common_two_or_three_character_words(self):
        corpus = json.loads(CORPUS.read_text())
        for segmented, target in corpus['short_words']:
            base = segmented.replace(' ', '')
            self.assertGreaterEqual(len(base), 4)
            self.assertLessEqual(len(base), 10)
            self.assertGreaterEqual(len(target), 2)
            self.assertLessEqual(len(target), 3)
            self.assertTrue(all(token in r.syllables() for token in segmented.split()))

    def test_prefix_truncations_pressure_strict_prefix_variants(self):
        corpus = json.loads(CORPUS.read_text())
        bases = {segmented.replace(' ', ''): target
                 for source in SOURCES for segmented, target in corpus[source]}
        for raw, base, target in corpus['prefix_truncations']:
            self.assertTrue(raw.startswith(base) and len(raw) > len(base), (raw, base))
            self.assertEqual(bases[base], target)
            self.assertLessEqual(len(raw), 24)
            self.assertEqual(5, len(mutations(base)))

    def test_protected_classes_are_meaningful(self):
        corpus = json.loads(CORPUS.read_text())
        groups = corpus['protected']
        for name in PROTECTED_GROUPS:
            self.assertTrue(groups[name], name)
        for raw in groups['short']:
            self.assertTrue(raw.isascii() and raw.isalpha() and raw.islower(), raw)
            self.assertLessEqual(len(raw), 4)
        for raw in groups['ambiguous']:
            self.assertIn("'", raw)
            self.assertTrue(r.legal(raw), raw)
        for raw in groups['abbreviation']:
            self.assertTrue(raw.isascii() and raw.isalpha() and raw.islower(), raw)
            self.assertLessEqual(len(raw), 4)
        for raw in groups['english']:
            self.assertTrue(raw.isascii() and raw.isalpha() and raw.islower(), raw)
            self.assertGreaterEqual(len(raw), 4)
        for raw in groups['incomplete']:
            self.assertTrue(raw.isascii() and raw.isalpha() and raw.islower(), raw)


if __name__ == '__main__':
    unittest.main()

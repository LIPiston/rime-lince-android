# SPDX-License-Identifier: LGPL-2.1-or-later
"""Validate the frozen heldout-v5 corpus and its zero-overlap contract."""
import hashlib
import json
from pathlib import Path
import unittest

import evaluate as e
import round2 as r
import round3

CORPUS = e.HERE / 'heldout-v5.json'
SPLITS = ('dev', 'validation')
PROTECTED_GROUPS = ('short', 'abbreviation', 'ambiguous', 'incomplete', 'english')
ERROR_KINDS = ('substitution', 'duplicate', 'omission', 'insertion', 'transposition')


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


def protected_raws(section):
    groups = section['protected']
    assert set(groups) == set(PROTECTED_GROUPS), (set(groups), set(PROTECTED_GROUPS))
    result = []
    for name in PROTECTED_GROUPS:
        assert groups[name], name
        for raw in groups[name]:
            assert isinstance(raw, str) and raw == raw.strip() and ' ' not in raw, raw
            result.append(raw)
    return result


def samples(path=CORPUS):
    corpus = json.loads(Path(path).read_text())
    verify_corpus(corpus)
    result = []
    for split in SPLITS:
        section = corpus[split]
        bases = {}
        for source in ('phrases', 'proper_names'):
            for segmented, target in section[source]:
                tokens = segmented.split()
                assert tokens and ' '.join(tokens) == segmented, segmented
                assert all(token.isascii() and token.isalpha() and token.islower() for token in tokens), segmented
                assert all(token in r.syllables() for token in tokens), segmented
                assert target and not any(ch.isascii() or ch.isspace() for ch in target), target
                base = ''.join(tokens)
                assert base not in bases, base
                bases[base] = target
                result.append(dict(split=split, kind='clean', source=source, raw=base,
                                   base=base, target=target))
                for kind, raw in mutations(segmented).items():
                    assert raw != base and raw.isascii() and raw.isalpha(), (kind, raw)
                    result.append(dict(split=split, kind=kind, source=source, raw=raw,
                                       base=base, target=target))
        protected = protected_raws(section)
        for raw in protected:
            result.append(dict(split=split, kind='protected', source='protected',
                               raw=raw, base=raw, target=None))
        for raw, base, target in section['prefix_truncations']:
            assert base in bases, base
            assert bases[base] == target, (base, target)
            assert raw.startswith(base) and len(raw) > len(base), (raw, base)
            assert raw.isascii() and raw.isalpha() and len(raw) <= 24, raw
            result.append(dict(split=split, kind='prefix_truncation',
                               source='prefix_truncation', raw=raw, base=base, target=target))
    return result


def verify_corpus(corpus):
    assert corpus['description']
    assert corpus['previous_corpora'] == [
        'corpus.json', 'heldout-v2.json', 'heldout-v3.json', 'heldout-v4.json']
    assert tuple(corpus['error_kinds']) == ERROR_KINDS
    assert 'phrases' not in corpus and 'protected' not in corpus
    for split in SPLITS:
        section = corpus[split]
        assert set(section) == {'phrases', 'proper_names', 'prefix_truncations', 'protected'}


def exposed_rows():
    return (e.samples() + r.samples('validation') +
            round3.samples(e.HERE / 'heldout-v3.json') +
            round3.samples(e.HERE / 'heldout-v4.json'))


class HeldoutV5ValidityTest(unittest.TestCase):
    def test_layout_and_layered_counts(self):
        corpus = json.loads(CORPUS.read_text())
        verify_corpus(corpus)
        for split in SPLITS:
            section = corpus[split]
            names = len(section['phrases']) + len(section['proper_names'])
            self.assertEqual(names, sum(1 for row in samples()
                                        if row['split'] == split and row['kind'] == 'clean'))
            self.assertEqual(len(section['prefix_truncations']),
                             sum(1 for row in samples()
                                 if row['split'] == split and row['kind'] == 'prefix_truncation'))
            self.assertEqual(names * len(ERROR_KINDS),
                             sum(1 for row in samples()
                                 if row['split'] == split and row['kind'] in ERROR_KINDS))
        self.assertEqual(30, len(corpus['dev']['phrases']))
        self.assertEqual(12, len(corpus['dev']['proper_names']))
        self.assertEqual(40, len(corpus['validation']['phrases']))
        self.assertEqual(16, len(corpus['validation']['proper_names']))
        self.assertEqual(8, len(corpus['dev']['prefix_truncations']))
        self.assertEqual(10, len(corpus['validation']['prefix_truncations']))

    def test_all_raw_inputs_and_targets_are_unique_within_v5(self):
        rows = samples()
        raws = [row['raw'] for row in rows]
        self.assertEqual(len(raws), len(set(raws)))
        clean_targets = [row['target'] for row in rows if row['kind'] == 'clean']
        self.assertEqual(len(clean_targets), len(set(clean_targets)))
        self.assertEqual(98, len(clean_targets))
        self.assertFalse({r['raw'] for r in rows if r['split'] == 'dev'} &
                         {r['raw'] for r in rows if r['split'] == 'validation'})
        self.assertFalse({r['target'] for r in rows if r['split'] == 'dev' and r['target']} &
                         {r['target'] for r in rows if r['split'] == 'validation' and r['target']})

    def test_zero_overlap_with_exposed_v1_to_v4(self):
        new = samples()
        old = exposed_rows()
        old_raws = {row['raw'] for row in old}
        old_targets = {row['target'] for row in old if row['target'] is not None}
        new_raws = {row['raw'] for row in new}
        new_targets = {row['target'] for row in new if row['target'] is not None}
        self.assertFalse(new_raws & old_raws, sorted(new_raws & old_raws)[:10])
        self.assertFalse(new_targets & old_targets, sorted(new_targets & old_targets)[:10])
        # The old corpora must cover every previous source with real content.
        self.assertEqual(292, sum(1 for row in e.samples()))
        self.assertEqual(144, sum(1 for row in r.samples('validation')))
        self.assertEqual(232, sum(1 for row in round3.samples(e.HERE / 'heldout-v3.json')))
        self.assertEqual(232, sum(1 for row in round3.samples(e.HERE / 'heldout-v4.json')))

    def test_protected_classes_are_meaningful(self):
        corpus = json.loads(CORPUS.read_text())
        for split in SPLITS:
            section = corpus[split]
            groups = section['protected']
            for name in PROTECTED_GROUPS:
                self.assertTrue(groups[name], (split, name))
            for raw in groups['short'] + groups['ambiguous']:
                for part in raw.split("'"):
                    self.assertTrue(all(syllable in r.syllables() for syllable in [part]),
                                    (raw, part))
                self.assertTrue(r.legal(raw), raw)
            for raw in groups['abbreviation']:
                self.assertTrue(raw.isascii() and raw.isalpha() and raw.islower(), raw)
                self.assertLessEqual(len(raw), 4)
            for raw in groups['english']:
                self.assertTrue(raw.isascii() and raw.isalpha() and raw.islower(), raw)
                self.assertGreaterEqual(len(raw), 4)
            for raw in groups['incomplete']:
                self.assertTrue(raw.isascii() and raw.isalpha() and raw.islower(), raw)

    def test_prefix_truncation_samples_pressure_strict_prefix_variants(self):
        corpus = json.loads(CORPUS.read_text())
        for split in SPLITS:
            bases = {segmented.replace(' ', ''): target
                     for name in ('phrases', 'proper_names')
                     for segmented, target in corpus[split][name]}
            for raw, base, target in corpus[split]['prefix_truncations']:
                self.assertTrue(raw.startswith(base) and len(raw) > len(base), (raw, base))
                self.assertEqual(bases[base], target)
                self.assertLessEqual(len(raw), 24)
                self.assertEqual(5, len(mutations(base)))

    def test_both_length_boundaries_are_covered_in_each_split(self):
        rows = samples()
        for split in SPLITS:
            clean = [row for row in rows if row['split'] == split and row['kind'] == 'clean']
            self.assertTrue(any(len(row['raw']) <= 24 for row in clean), split)
            self.assertTrue(any(len(row['raw']) > 24 for row in clean), split)
            errors = [row for row in rows if row['split'] == split and row['kind'] in ERROR_KINDS]
            self.assertTrue(any(len(row['raw']) <= 24 for row in errors), split)
            self.assertTrue(any(len(row['raw']) > 24 for row in errors), split)

    def test_rare_proper_names_cover_low_frequency_syllable_bigrams(self):
        rows = samples()
        proper = [row for row in rows if row['kind'] == 'clean' and row['source'] == 'proper_names']
        self.assertEqual(28, len(proper))
        self.assertEqual(12, sum(row['split'] == 'dev' for row in proper))
        # Use at least five distinct name/place syllable sources rather than repeated templates.
        bigrams = {(a, b) for row in proper for a, b in zip(
            row['raw'], row['raw'][1:])}
        self.assertGreaterEqual(len(bigrams), 30)


if __name__ == '__main__':
    unittest.main()

# SPDX-License-Identifier: LGPL-2.1-or-later
"""Validate the frozen heldout-v7 evaluation corpus and its zero-overlap contract."""
import hashlib
import json
from pathlib import Path
import unittest

import evaluate as e
import round2 as r
import round3

CORPUS = e.HERE / 'heldout-v7.json'
PREVIOUS = ('corpus.json', 'heldout-v2.json', 'heldout-v3.json',
            'heldout-v4.json', 'heldout-v5.json', 'short-collision-dev.json',
            'heldout-v6.json')
SOURCES = ('phrases', 'short_words', 'proper_names')
PROTECTED_GROUPS = ('short', 'abbreviation', 'ambiguous', 'incomplete', 'english')
PROTECTED_COUNTS = {'short': 6, 'abbreviation': 6, 'ambiguous': 4,
                    'incomplete': 4, 'english': 4}
ERROR_KINDS = ('substitution', 'duplicate', 'omission', 'insertion', 'transposition')
CONFUSION_KINDS = (
    {'kind': 'h_f', 'from': 'h', 'to': 'f'},
    {'kind': 'l_n', 'from': 'l', 'to': 'n'},
    {'kind': 'n_l', 'from': 'n', 'to': 'l'},
)
CONFUSION_NAMES = tuple(item['kind'] for item in CONFUSION_KINDS)
BUCKET_COUNTS = {'phrases': 30, 'short_words': 16, 'proper_names': 12,
                 'prefix_truncations': 10, 'protected': 24}
MIN_CONFUSION_ROWS = 15
TOTAL_ROWS = 476
EXPOSED_ROWS = 2138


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


def confusions(base):
    """One deterministic replacement per mapping of intended `to` with typed `from` in base."""
    result = {}
    for item in CONFUSION_KINDS:
        positions = [index for index, ch in enumerate(base) if ch == item['to']]
        if not positions:
            continue
        at = int.from_bytes(
            hashlib.sha256((base + item['kind']).encode()).digest()[:2], 'big') % len(positions)
        index = positions[at]
        result[item['kind']] = base[:index] + item['from'] + base[index + 1:]
    return result


def verify_corpus(corpus):
    assert corpus['description']
    assert corpus['previous_corpora'] == list(PREVIOUS)
    assert tuple(corpus['error_kinds']) == ERROR_KINDS
    assert corpus['confusion_kinds'] == list(CONFUSION_KINDS)
    assert set(corpus) == {'description', 'previous_corpora', 'error_kinds', 'confusion_kinds',
                           'phrases', 'short_words', 'proper_names', 'prefix_truncations',
                           'protected'}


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
            for kind, raw in confusions(base).items():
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


def _v6_rows():
    corpus = json.loads((e.HERE / 'heldout-v6.json').read_text())
    rows = []
    for source in SOURCES:
        for segmented, target in corpus[source]:
            base = segmented.replace(' ', '')
            rows.append(dict(raw=base, target=target))
            for raw in mutations(segmented).values():
                rows.append(dict(raw=raw, target=target))
    for raw, base, target in corpus['prefix_truncations']:
        rows.append(dict(raw=raw, target=target))
    groups = corpus['protected']
    for name in PROTECTED_GROUPS:
        for raw in groups[name]:
            rows.append(dict(raw=raw, target=None))
    return rows


def exposed_rows():
    rows = []
    for row in (e.samples() + r.samples('validation') +
                round3.samples(e.HERE / 'heldout-v3.json') +
                round3.samples(e.HERE / 'heldout-v4.json') + _v5_rows() + _short_rows() +
                _v6_rows()):
        rows.append(dict(raw=row['raw'], target=row.get('target')))
    return rows


class HeldoutV7ValidityTest(unittest.TestCase):
    def test_layout_and_bucket_counts(self):
        corpus = json.loads(CORPUS.read_text())
        verify_corpus(corpus)
        for name in SOURCES + ('prefix_truncations',):
            self.assertEqual(BUCKET_COUNTS[name], len(corpus[name]), name)
        self.assertEqual(BUCKET_COUNTS['protected'],
                         sum(len(v) for v in corpus['protected'].values()))
        rows = samples()
        clean = [row for row in rows if row['kind'] == 'clean']
        self.assertEqual(sum(BUCKET_COUNTS[s] for s in SOURCES), len(clean))
        for kind in ERROR_KINDS:
            self.assertEqual(len(clean), sum(1 for row in rows if row['kind'] == kind), kind)
        self.assertEqual(BUCKET_COUNTS['prefix_truncations'],
                         sum(1 for row in rows if row['kind'] == 'prefix_truncation'))
        self.assertEqual(BUCKET_COUNTS['protected'],
                         sum(1 for row in rows if row['kind'] == 'protected'))
        self.assertEqual(set(ERROR_KINDS) | set(CONFUSION_NAMES),
                         {row['kind'] for row in rows} - {'clean', 'prefix_truncation',
                                                          'protected'})
        self.assertEqual(TOTAL_ROWS, len(rows))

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
        self.assertEqual(292, len(e.samples()))
        self.assertEqual(144, len(r.samples('validation')))
        self.assertEqual(232, len(round3.samples(e.HERE / 'heldout-v3.json')))
        self.assertEqual(232, len(round3.samples(e.HERE / 'heldout-v4.json')))
        self.assertEqual(653, len(_v5_rows()))
        self.assertEqual(29, len(_short_rows()))
        self.assertEqual(556, len(_v6_rows()))
        self.assertEqual(EXPOSED_ROWS, len(old))
        old_raws = {normalize(row['raw']) for row in old}
        old_targets = {normalize(row['target']) for row in old if row['target']}
        new_raws = {normalize(row['raw']) for row in new}
        new_targets = {normalize(row['target']) for row in new if row['target']}
        self.assertFalse(new_raws & old_raws, sorted(new_raws & old_raws)[:10])
        self.assertFalse(new_targets & old_targets, sorted(new_targets & old_targets)[:10])

    def test_sources_use_valid_segmented_syllables(self):
        corpus = json.loads(CORPUS.read_text())
        for source in SOURCES:
            for segmented, target in corpus[source]:
                tokens = segmented.split()
                self.assertEqual(' '.join(tokens), segmented)
                for token in tokens:
                    self.assertIn(token, r.syllables(), segmented)
                self.assertTrue(target, segmented)

    def test_confusion_rows_cover_each_mapping_deterministically(self):
        rows = samples()
        clean = {row['base']: row['target'] for row in rows if row['kind'] == 'clean'}
        confusion_rows = [row for row in rows if row['kind'] in CONFUSION_NAMES]
        self.assertEqual(set(CONFUSION_NAMES), {row['kind'] for row in confusion_rows})
        for name in CONFUSION_NAMES:
            mapping = next(item for item in CONFUSION_KINDS if item['kind'] == name)
            kind_rows = [row for row in confusion_rows if row['kind'] == name]
            self.assertGreaterEqual(len(kind_rows), MIN_CONFUSION_ROWS, name)
            expected_bases = {base for base in clean if mapping['to'] in base}
            self.assertEqual(expected_bases, {row['base'] for row in kind_rows})
            self.assertEqual(len(kind_rows), len(expected_bases))
            for row in kind_rows:
                base = row['base']
                raw = row['raw']
                self.assertIn(row['source'], SOURCES)
                self.assertEqual(clean[base], row['target'])
                self.assertEqual(len(base), len(raw), row)
                changed = [index for index, (old, new) in enumerate(zip(base, raw)) if old != new]
                self.assertEqual(1, len(changed), row)
                at = changed[0]
                self.assertEqual(mapping['to'], base[at], row)
                self.assertEqual(mapping['from'], raw[at], row)
                self.assertEqual(base, raw[:at] + mapping['to'] + raw[at + 1:], row)
                positions = [index for index, ch in enumerate(base) if ch == mapping['to']]
                chosen = positions[int.from_bytes(
                    hashlib.sha256((base + name).encode()).digest()[:2], 'big') % len(positions)]
                self.assertEqual(chosen, at, row)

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
        self.assertEqual(set(PROTECTED_GROUPS), set(groups))
        for name in PROTECTED_GROUPS:
            self.assertEqual(PROTECTED_COUNTS[name], len(groups[name]), name)
        for raw in groups['short']:
            self.assertTrue(raw.isascii() and raw.isalpha() and raw.islower(), raw)
            self.assertLessEqual(len(raw), 4)
            self.assertTrue(r.legal(raw), raw)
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

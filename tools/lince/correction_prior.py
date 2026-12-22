#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Build a pinyin-only search prior from the bundled base dictionary, without labels."""
import collections
import io
import math
import re
import struct


def generate(dictionary):
    counts = collections.Counter()
    pairs = collections.Counter()
    for line in dictionary.decode('utf-8-sig').splitlines():
        if line.startswith('#'):
            continue
        fields = line.split('\t')
        if len(fields) < 3:
            continue
        syllables = fields[1].split()
        if len(syllables) < 2 or not all(re.fullmatch('[a-z]{1,6}', s) for s in syllables):
            continue
        try:
            frequency = float(fields[2])
        except ValueError:
            continue
        if not math.isfinite(frequency) or frequency <= 0:
            continue
        # Temper dictionary frequencies so a few very frequent entries cannot dominate.
        weight = math.sqrt(frequency)
        counts.update({s: syllables.count(s) * weight for s in set(syllables)})
        for a, b in zip(syllables, syllables[1:]):
            pairs[a, b] += weight
    labels = sorted(counts)
    if not 1 <= len(labels) <= 512:
        raise ValueError('Unexpected correction syllabary')
    total = sum(counts.values())
    outgoing = collections.Counter()
    for (a, b), value in pairs.items():
        outgoing[a] += value
    output = io.BytesIO()
    output.write(b'LCP1' + struct.pack('>H', len(labels)))
    for label in labels:
        output.write(bytes([len(label)]) + label.encode('ascii'))
    for previous in [''] + labels:
        for current in labels:
            unigram = (counts[current] + 1) / (total + len(labels))
            probability = ((pairs[previous, current] + 1000 * unigram) /
                           (outgoing[previous] + 1000)) if previous else unigram
            output.write(struct.pack('>H', round(-math.log(probability) * 256)))
    return output.getvalue()

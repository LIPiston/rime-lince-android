#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Compile production and two one-constant search experiments into a new directory."""
import argparse
import hashlib
import json
import subprocess
from pathlib import Path

HERE = Path(__file__).resolve().parent
SOURCE = HERE.parents[1] / 'app/src/main/java/org/fcitx/fcitx5/android/core/PinyinCorrection.kt'
PRIOR = SOURCE.with_name('PinyinCorrectionPrior.kt')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    source = SOURCE.read_text()
    token = 'private const val SYLLABLE_COST = 1.25'
    if source.count(token) != 1:
        raise ValueError('production search changed; review experiment')
    args.output.mkdir(parents=True, exist_ok=False)
    identity = dict(source_sha256=hashlib.sha256(SOURCE.read_bytes()).hexdigest(),
                    prior_source_sha256=hashlib.sha256(PRIOR.read_bytes()).hexdigest(), experiments={})
    for name, value in [('baseline', '1.25'), ('half', '0.5'), ('zero', '0.0')]:
        copy = args.output / (name + '.kt')
        copy.write_text(source.replace(token, 'private const val SYLLABLE_COST = ' + value))
        jar = args.output / (name + '.jar')
        subprocess.run(['kotlinc', str(copy), str(PRIOR), str(HERE / 'Variants.kt'), '-jvm-target', '17',
                        '-include-runtime', '-d', str(jar)], check=True)
        identity['experiments'][name] = dict(syllable_cost=value, source_sha256=hashlib.sha256(copy.read_bytes()).hexdigest(),
                                            jar_sha256=hashlib.sha256(jar.read_bytes()).hexdigest())
    (args.output / 'identity.json').write_text(json.dumps(identity, indent=2) + '\n')


if __name__ == '__main__':
    main()

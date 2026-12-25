#!/usr/bin/env python3
"""Offline statistical experiment from frozen attributed public sentences.

Uses OpenCC's installed Python binding (t2s); no downloads or user histories.
The Rime base/ext lexicons are read only for maximum matching, never exported.
"""
import argparse
import bz2
from collections import Counter
import csv
import hashlib
import importlib.metadata
import json
from pathlib import Path
import re
import subprocess
from urllib.parse import quote

from opencc import OpenCC
from prediction import ROOT, RESOURCES, han, sha, write_json


def tokens(text, words):
    result, offset = [], 0
    while offset < len(text):
        word = text[offset]
        for size in range(min(8, len(text) - offset), 1, -1):
            if text[offset:offset + size] in words:
                word = text[offset:offset + size]
                break
        result.append(word)
        offset += len(word)
    return result


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--output', type=Path, required=True)
    p.add_argument('--native-tool', type=Path, required=True)
    p.add_argument('--min-count', type=int, default=2)
    args = p.parse_args()
    if args.min_count < 2:
        p.error('min-count must be >=2; one-off arbitrary pairs are not a coverage target')
    data = RESOURCES / 'data'
    lock = json.loads((data / 'sources.lock.json').read_text())
    for item in (lock['tatoeba'], lock['lufsx']):
        if sha(data / item['file']) != item['sha256']:
            raise ValueError('source snapshot hash mismatch')
    args.output.mkdir(parents=True, exist_ok=False)
    cc = OpenCC('t2s')
    dictionaries = [ROOT / 'rime/rime-lince/cn_dicts' / (name + '.dict.yaml') for name in ('base', 'ext')]
    words = set()
    for path in dictionaries:
        with path.open() as stream:
            for line in stream:
                word, sep, _ = line.partition('\t')
                if sep and han(word) and len(word) <= 8:
                    words.add(word)
    # De-duplicate before splitting. All normalized copies stay in the same split.
    counts, heldout, seen, attribution = Counter(), [], set(), []
    split_counts = Counter()
    with bz2.open(data / lock['tatoeba']['file'], 'rt') as stream:
        for line in stream:
            row = line.rstrip('\n').split('\t')  # Tatoeba TSV is not CSV-quoted
            if len(row) != 6 or row[1] != 'cmn' or row[3] in ('', '\\N'):
                continue  # no unknown attribution
            identifier, _, original, author, *_ = row
            text = cc.convert(original).strip()
            digest = hashlib.sha256(text.encode()).hexdigest()
            if digest in seen:
                continue
            seen.add(digest)
            bucket = int(digest[:8], 16) % 100
            split = 'test' if bucket < 10 else 'dev' if bucket < 20 else 'train'
            split_counts[split] += 1
            pairs = set()
            # Never bridge punctuation, Latin letters or digits.
            for chunk in re.findall(r'[\u3400-\u4dbf\u4e00-\u9fff]+', text):
                if not 2 <= len(chunk) <= 80:
                    continue
                parts = tokens(chunk, words)
                for index in range(len(parts) - 1):
                    for size in (1, 2):
                        if index + 1 >= size:
                            context = ''.join(parts[index + 1 - size:index + 1])
                            if len(context) <= 8:
                                pairs.add((context, parts[index + 1]))
            if not pairs:
                continue
            attribution.append((identifier, author,
                f'https://tatoeba.org/en/sentences/show/{quote(identifier, safe="")}',
                f'https://tatoeba.org/en/user/profile/{quote(author, safe="")}', split, digest))
            if split == 'train':
                for context, candidate in pairs:
                    context_bucket = int(hashlib.sha256(context.encode()).hexdigest()[:8], 16) % 100
                    if context_bucket >= 20:
                        counts[(context, candidate)] += 1
            elif split == 'test':
                for index, (context, candidate) in enumerate(sorted(pairs)):
                    context_bucket = int(hashlib.sha256(context.encode()).hexdigest()[:8], 16) % 100
                    if context_bucket < 10:
                        heldout.append({'id': f'tatoeba-{identifier}-{index}', 'context': context,
                                        'acceptable': [candidate]})
    rows = [(a, b, min(count, 100000), 'tatoeba-cmn-20261219')
            for (a, b), count in sorted(counts.items()) if count >= args.min_count]
    # A reviewed subset of the hand-authored file, before its meme section, plus
    # the later conversational additions. No everyday/generated/legacy data.
    with (data / lock['lufsx']['file']).open() as stream:
        include = True
        for line in stream:
            if line.startswith('# 日常对话'):
                include = True
            fields = line.rstrip('\n').split('\t')
            if fields[0] == '叮咚鸡': include = False
            if not include or len(fields) < 2 or not han(fields[0]): continue
            for rank, word in enumerate(fields[1].split(',')[:4]):
                if han(word): rows.append((fields[0], word, 900000 - rank, 'lufsx-manual-01f2125'))
    trained_contexts = {row[0] for row in rows}
    heldout = [case for case in heldout if case['context'] not in trained_contexts]
    input_path = args.output / 'input.tsv'
    with input_path.open('w') as stream:
        writer = csv.writer(stream, delimiter='\t', lineterminator='\n')
        writer.writerow(['context', 'candidate', 'weight', 'source'])
        writer.writerows(rows)
    attribution_text = 'sentence_id\tauthor\tsentence_url\tauthor_url\tsplit\tnormalized_sha256\n' + ''.join(
        '\t'.join(row) + '\n' for row in attribution)
    (args.output / 'attribution.tsv.bz2').write_bytes(bz2.compress(attribution_text.encode()))
    cases = args.output / 'heldout.jsonl'
    cases.write_text(''.join(json.dumps(row, ensure_ascii=False) + '\n' for row in heldout))
    registry = {'format': 1, 'sources': {
        'tatoeba-cmn-20261219': {'title': 'Tatoeba Mandarin statistical sentence continuations',
            'author': 'Tatoeba contributors; see attribution.tsv.bz2 and frozen source sentence IDs',
            'license': 'CC-BY-2.0-FR', 'origin': lock['tatoeba']['url'],
            'license_url': lock['tatoeba']['license_url'], 'purpose': 'experimental-public-corpus',
            'changes': 't2s normalization, deduplication, maximum-match tokenization, adjacent-token counts, Top4',
            'snapshot_sha256': lock['tatoeba']['sha256']},
        'lufsx-manual-01f2125': {'title': 'LufsX hand-authored conversational overrides (reviewed subset)',
            'author': 'LufsX and contributors', 'license': 'GPL-3.0-only',
            'origin': lock['lufsx']['origin'], 'purpose': 'experimental-manual-overrides',
            'changes': 'first four conversational continuations; meme block and fixed completions excluded'}}}
    write_json(args.output / 'sources.json', registry)
    subprocess.run(['python3', '-B', str(Path(__file__).with_name('prediction.py')), 'build',
                    '--input', str(input_path), '--sources', str(args.output / 'sources.json'),
                    '--native-tool', str(args.native_tool), '--generic',
                    '--dictionary', str(dictionaries[0]), '--dictionary', str(dictionaries[1]),
                    '--output', str(args.output / 'bundle')], check=True)
    bundle = args.output / 'bundle'
    for name in ('attribution.tsv.bz2', 'sources.json'):
        (bundle / name).write_bytes((args.output / name).read_bytes())
    notice = (ROOT / 'rime/android/prediction/Tatoeba-NOTICE.txt').read_bytes()
    (bundle / 'Tatoeba-NOTICE.txt').write_bytes(notice)
    for name in ('LufsX-rime-NOTICE.txt', 'LufsX-rime-GPL-3.0.txt'):
        (bundle / name).write_bytes((ROOT / 'rime/android/prediction' / name).read_bytes())
    manifest_path = bundle / 'manifest.json'
    manifest = json.loads(manifest_path.read_text())
    for path in sorted(bundle.iterdir()):
        if path != manifest_path:
            manifest['files'][path.name] = {'bytes': path.stat().st_size, 'sha256': sha(path)}
    manifest['corpus_build'] = {'script_sha256': sha(Path(__file__)), 'source_lock': lock,
        'parameters': {'min_count_sentences': args.min_count, 'context_tokens': [1, 2],
                       'maximum_match': 8, 'split': 'normalized-sha256-first8-mod100: test0..9/dev10..19/train20..99'},
        'context_split': 'sha256(context)-first8-mod100: heldout0..9/dev10..19/train20..99; no train or manual key overlap',
        'split_sentences': dict(split_counts), 'normalization': 'OpenCC t2s',
        'opencc_package_version': importlib.metadata.version('opencc'),
        'opencc_assets': {name: sha(Path(OpenCC('t2s').config).parent / name) for name in
            ('t2s.json', 'CJK_Compatibility_Ideographs.ocd2', 'TSPhrases.ocd2',
             'TSCharactersExt.ocd2', 'TSCharacters.ocd2')},
        'dictionary_hashes': {path.name: sha(path) for path in dictionaries},
        'heldout_sha256': sha(cases), 'attribution_sha256': sha(bundle / 'attribution.tsv.bz2')}
    write_json(manifest_path, manifest)
    subprocess.run(['python3', '-B', str(Path(__file__).with_name('prediction.py')), 'evaluate',
                    '--bundle', str(bundle), '--cases', str(cases), '--output', str(args.output / 'evaluation.json')], check=True)
    print(json.dumps({'split_sentences': dict(split_counts), 'training_pairs': len(rows),
                      'heldout_pairs': len(heldout), 'output': str(args.output)}, ensure_ascii=False))


if __name__ == '__main__':
    main()

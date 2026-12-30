#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Disposable host decoding and candidate-position experiments; no product hooks."""
import argparse
import hashlib
import itertools
import json
import math
import re
import subprocess
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
ROWS = ('qwertyuiop', 'asdfghjkl', 'zxcvbnm')
NUMBER = r'-?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?'
LC1_METADATA = re.compile(r'LC1:0:(\d+):(' + NUMBER + r')')
LC2_METADATA = re.compile(r'LC2:0:(\d+):(' + NUMBER + r'):([a-z]{1,24}):(\d+)')
METADATA_LIMIT = 128


def metadata_weight(comment, input_length):
    if not isinstance(comment, str) or len(comment.encode('utf-8')) > METADATA_LIMIT:
        return None
    match = LC1_METADATA.fullmatch(comment)
    if match is not None:
        end, weight = int(match[1]), float(match[2])
    else:
        match = LC2_METADATA.fullmatch(comment)
        if match is None:
            return None
        end = int(match[1])
        if int(match[4]) > 4096:
            return None
        weight = float(match[2])
    if end != input_length or not math.isfinite(weight) or not -10000 < weight <= 0:
        return None
    return weight


def samples():
    corpus = json.loads((HERE / 'corpus.json').read_text())
    result = []
    for split in ('dev', 'validation'):
        for base, target in corpus[split]:
            assert re.fullmatch('[a-z]{3,24}', base), base
            result.append(dict(split=split, kind='clean', raw=base, target=target, base=base))
            # One fixed example per operation and phrase, independent of decoder output.
            at = int.from_bytes(hashlib.sha256(base.encode()).digest()[:2], 'big') % (len(base) - 1)
            row = next(row for row in ROWS if base[at] in row)
            column = row.index(base[at])
            neighbor = row[column + 1] if column + 1 < len(row) else row[column - 1]
            swap = next((i for i in list(range(at, len(base) - 1)) + list(range(at))
                         if base[i] != base[i + 1]), None)
            assert swap is not None
            mutations = {
                'substitution': base[:at] + neighbor + base[at + 1:],
                'duplicate': base[:at] + base[at] + base[at:],
                'omission': base[:at] + base[at + 1:],
                'transposition': base[:swap] + base[swap + 1] + base[swap] + base[swap + 2:],
            }
            for kind, raw in mutations.items():
                result.append(dict(split=split, kind=kind, raw=raw, target=target, base=base))
        for raw in corpus['protected'][split]:
            result.append(dict(split=split, kind='protected', raw=raw, target=None, base=raw))
    for raw, target in corpus['regressions']:
        result.append(dict(split='regression', kind='regression', raw=raw, target=target, base=raw))
    dev = {s['raw'] for s in result if s['split'] == 'dev'}
    validation = {s['raw'] for s in result if s['split'] == 'validation'}
    assert not dev.intersection(validation), dev.intersection(validation)
    return result


def blocks(text):
    current = None
    for line in text.splitlines():
        fields = line.split('\t')
        if fields[0] == 'RAW':
            assert current is None
            current = [fields]
        elif fields[0] == 'END':
            assert current is not None
            yield current
            current = None
        else:
            assert current is not None, line
            current.append(fields)
    assert current is None, 'truncated capture'


def capture(args):
    if args.output.exists():
        raise ValueError('output already exists; use a new path to preserve evidence')
    data = samples()
    spellings = sorted({item['raw'] for item in data})
    generated = subprocess.run(['java', '-jar', str(args.variants)], input='\n'.join(spellings) + '\n',
                               text=True, capture_output=True, check=True)
    variants = {}
    for block in blocks(generated.stdout):
        variants[block[0][1]] = (float(block[0][2]), [dict(input=b[1], cost=float(b[2])) for b in block[1:]])
    assert set(variants) == set(spellings)
    inputs = []
    for raw in spellings:
        inputs.append(raw)
        inputs.extend(v['input'] for v in variants[raw][1])
    process = subprocess.run([str(args.probe.resolve()), str(args.shared.resolve()),
                              str(args.user.resolve()), str(args.plugins.resolve())],
                             input='\n'.join(inputs) + '\n', text=True, capture_output=True, check=True)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.with_suffix('.stderr.log').write_text(process.stderr)
    decoded = list(blocks(process.stdout))
    assert len(decoded) == len(inputs)
    queries = []
    for expected, block in zip(inputs, decoded):
        assert block[0][1] == expected
        queries.append(dict(input=expected, whole=block[0][2] == '1', ms=float(block[0][3]),
                            candidates=[dict(text=b[1], comment=b[2]) for b in block[1:]]))
    index = 0
    captures = {}
    for raw in spellings:
        search_ms, edits = variants[raw]
        captures[raw] = dict(original=queries[index], variants=[dict(**v, query=q) for v, q in
                            zip(edits, queries[index + 1:index + 1 + len(edits)])], search_ms=search_ms)
        index += 1 + len(edits)
    identity_files = [HERE / 'corpus.json', HERE / 'evaluate.py', HERE / 'probe.cpp', HERE / 'Variants.kt',
                      HERE / 'prepare_profile.py', args.user / '.correction-eval-profile.json',
                      ROOT / 'app/src/main/java/org/fcitx/fcitx5/android/core/PinyinCorrection.kt',
                      ROOT / 'rime/android/lince_correction_score.lua', args.variants, args.probe]
    identity = {str(p.relative_to(ROOT) if p.is_relative_to(ROOT) else p.name):
                hashlib.sha256(p.read_bytes()).hexdigest() for p in identity_files}
    git_head = subprocess.check_output(['git', '-C', str(ROOT), 'rev-parse', 'HEAD'], text=True).strip()
    args.output.write_text(json.dumps(dict(version=1, git_head=git_head, identity=identity, samples=data, captures=captures),
                                     ensure_ascii=False, indent=2) + '\n')
    print(f'{len(data)} samples, {len(spellings)} raw inputs, {len(queries)} decode calls -> {args.output}')


def weight(query):
    if not query['whole'] or not query['candidates']:
        return None
    return metadata_weight(query['candidates'][0]['comment'], len(query['input']))


def shortlist(capture, coefficient, window, maximum, probes, budget_ms=24):
    key = (coefficient, window, maximum, probes, budget_ms)
    cache = capture.setdefault('_shortlists', {})
    if key in cache:
        return cache[key]
    original = [c['text'] for c in capture['original']['candidates']]
    seen = {}
    elapsed = 0
    for variant in capture['variants'][:probes]:
        if elapsed >= budget_ms:
            break
        query = variant['query']
        elapsed += query['ms']
        if not query['whole'] or not query['candidates']:
            continue
        text = query['candidates'][0]['text']
        if not text or len(text.encode('utf-8')) > 512 or any(ord(c) < 0x2e80 for c in text) or text in original[:2]:
            continue
        w = weight(query)
        score = None if w is None else w - coefficient * variant['cost']
        candidate = dict(text=text, score=score, cost=variant['cost'], input=variant['input'])
        if text not in seen or (score is not None and (seen[text]['score'] is None or score > seen[text]['score'])):
            seen[text] = candidate
    candidates = list(seen.values())
    scored = [c for c in candidates if c['score'] is not None]
    if scored:
        candidates = sorted(scored, key=lambda c: -c['score'])
        # Gap is measured BEFORE filtering/truncation; maximum=1 must not imply certainty.
        gap = candidates[0]['score'] - candidates[1]['score'] if len(candidates) > 1 else math.inf
        candidates = [c for c in candidates if c['score'] >= candidates[0]['score'] - window]
    else:
        gap = None
    candidates = candidates[:maximum]
    promoted = sum(c['text'] in original for c in candidates)
    if len(original) - promoted < 5:
        candidates = candidates[:1]
    cache[key] = (original, candidates, gap)
    return cache[key]


def menu(capture, policy, budget_ms=24):
    coefficient, window, maximum, probes, delta_min, gap_min, cost_max, second_min = policy
    original, fixes, gap = shortlist(capture, coefficient, window, maximum, probes, budget_ms)
    if not fixes:
        return original, 'none'
    position = min(1, len(original))
    if delta_min is not None:
        root = weight(capture['original'])
        score = fixes[0]['score']
        delta = None if root is None or score is None else score - root
        if (delta is not None and delta >= delta_min and gap is not None and gap >= gap_min and
                fixes[0]['cost'] <= cost_max and len(capture['original']['input']) >= 6 and len(fixes[0]['text']) >= 2):
            position = 0
        elif score is None or (delta is not None and delta < second_min):
            position = 6
    remaining = [text for text in original if text not in {c['text'] for c in fixes}]
    if position == 6:
        # Append on a short menu; never invent an unreachable gap.
        result = remaining[:6] + [c['text'] for c in fixes] + remaining[6:]
    else:
        result = remaining[:position] + [fixes[0]['text']] + remaining[position:]
        result[6:6] = [c['text'] for c in fixes[1:]]
    # An empty original menu necessarily shows the correction first. A short
    # tail can also be closer than slot 7; report the actual visible location.
    actual = result.index(fixes[0]['text'])
    return result, 'first' if actual == 0 else 'second' if actual == 1 else 'tail'


BASELINE = (6, 3, 3, 96, None, None, None, None)


def metrics(rows, captures, policy, budget_ms=24):
    out = dict(typos=0, top1=0, top3=0, top8=0, protected=0, changed_first=0,
               clean=0, clean_target_top1=0, first=0, second=0, tail=0, none=0,
               offered_0=0, offered_1=0, offered_2=0, offered_3=0)
    for row in rows:
        c = captures[row['raw']]
        words, position = menu(c, policy, budget_ms)
        out[position] += 1
        count = len(shortlist(c, *policy[:4], budget_ms)[1])
        out[f'offered_{count}'] += 1
        if row['kind'] in ('clean', 'protected'):
            out['protected'] += 1
            original = c['original']['candidates']
            out['changed_first'] += words[:1] != [word['text'] for word in original[:1]]
            if row['kind'] == 'clean':
                out['clean'] += 1
                out['clean_target_top1'] += row['target'] in words[:1]
        else:
            out['typos'] += 1
            for top in (1, 3, 8):
                out[f'top{top}'] += row['target'] in words[:top]
    return out


def timing(captures, probes, budget_ms):
    """Host work only: exclude deployment, session creation and Android scheduling."""
    counts, times, searches = [], [], []
    for capture in captures.values():
        elapsed, visited = 0, 0
        for variant in capture['variants'][:probes]:
            if elapsed >= budget_ms:
                break
            elapsed += variant['query']['ms']
            visited += 1
        counts.append(visited)
        times.append(elapsed)
        searches.append(capture['search_ms'])

    def distribution(values):
        ordered = sorted(values)
        return {name: ordered[max(0, math.ceil(len(ordered) * q) - 1)]
                for name, q in [('min', 0), ('median', .5), ('p95', .95), ('max', 1)]}
    return dict(unique_raw=len(counts), visited=distribution(counts), probe_ms=distribution(times),
                kotlin_search_ms=distribution(searches))


def analyze(args):
    if args.output.exists():
        raise ValueError('output already exists; use a new path to preserve evidence')
    content = args.capture.read_bytes()
    data = json.loads(content)
    rows, captures = data['samples'], data['captures']
    dev = [r for r in rows if r['split'] == 'dev']
    def measure(subset, policy):
        # Shortlists depend on search parameters, not on the position thresholds.
        return metrics(subset, captures, policy, args.budget_ms)
    baseline_dev = measure(dev, BASELINE)
    grid = []
    policies = () if args.policy else itertools.product(
        (4, 6, 8), (2, 4, 6), (0, 1, 2), (2, 3), (1, 2, 3), (1.5, 3, 6), (24, 48, 96), (-2, 0))
    for coef, delta, gap, cost, maximum, window, probes, second in policies:
        policy = (coef, window, maximum, probes, delta, gap, cost, second)
        value = measure(dev, policy)
        if value['changed_first'] == 0 and value['top1'] >= baseline_dev['top1'] and value['top3'] >= baseline_dev['top3']:
            grid.append((policy, value))
    # Selection reads DEVELOPMENT ONLY. Prefer top1, then top3/top8, fewer items/probes,
    # then conservative margins. The independent split is evaluated only afterwards.
    grid.sort(key=lambda p: (p[1]['top1'], p[1]['top3'], p[1]['top8'], -p[0][2], -p[0][3],
                             p[0][4], p[0][5], -p[0][6], p[0][0], -p[0][1], p[0][7]), reverse=True)
    selected = args.policy or (grid[0][0] if grid else BASELINE)
    report = dict(budget_ms=args.budget_ms, policy_fields=['coefficient', 'window', 'maximum', 'probes', 'delta', 'gap', 'cost', 'second_delta'],
                  baseline=BASELINE, selected=selected, selection='frozen' if args.policy else 'development_grid',
                  development_eligible=None if args.policy else len(grid), splits={},
                  capture_sha256=hashlib.sha256(content).hexdigest(),
                  analysis_sha256=hashlib.sha256(Path(__file__).read_bytes()).hexdigest())
    for split in ('dev', 'validation', 'regression'):
        subset = [r for r in rows if r['split'] == split]
        report['splits'][split] = {name: measure(subset, policy) for name, policy in
                                  [('baseline', BASELINE), ('selected', selected)]}
    report['by_error'] = {kind: {name: measure([r for r in rows if r['split'] == 'validation' and r['kind'] == kind], policy)
                                for name, policy in [('baseline', BASELINE), ('selected', selected)]}
                          for kind in ('substitution', 'duplicate', 'omission', 'transposition')}
    report['host_work'] = {name: timing(captures, policy[3], args.budget_ms)
                           for name, policy in [('baseline', BASELINE), ('selected', selected)]}
    validation = report['splits']['validation']
    a, b = validation['baseline'], validation['selected']
    report['ranking_gate'] = (b['changed_first'] == 0 and b['top1'] >= a['top1'] and b['top3'] >= a['top3']
                              and (b['top1'] > a['top1'] or b['top3'] > a['top3']))
    report['differences'] = []
    for row in rows:
        c = captures[row['raw']]
        old, _ = menu(c, BASELINE, args.budget_ms)
        new, position = menu(c, selected, args.budget_ms)
        if old[:8] != new[:8]:
            report['differences'].append(dict(**row, baseline=old[:8], selected=new[:8], position=position))
    report['ablation'] = []
    for maximum, probes, window in itertools.product((1, 2, 3), (24, 48, 96), (1.5, 3, 6)):
        policy = (6, window, maximum, probes, None, None, None, None)
        report['ablation'].append(dict(maximum=maximum, probes=probes, window=window,
                                      metrics=measure([r for r in rows if r['split'] == 'validation'], policy)))
    report['coefficient_ablation'] = {
        str(coefficient): measure([r for r in rows if r['split'] == 'validation'],
                                 (coefficient, 3, 3, 96, None, None, None, None))
        for coefficient in (4, 6, 8)}
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n')
    print(json.dumps({k: v for k, v in report.items() if k not in ('differences', 'ablation', 'by_error')}, ensure_ascii=False, indent=2))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    cap = commands.add_parser('capture')
    for option in ('variants', 'probe', 'shared', 'user', 'plugins', 'output'):
        cap.add_argument('--' + option, type=Path, required=True)
    cap.set_defaults(func=capture)
    ana = commands.add_parser('analyze')
    ana.add_argument('capture', type=Path)
    ana.add_argument('--output', type=Path, required=True)
    ana.add_argument('--budget-ms', type=float, default=24,
                     help='host call time cutoff; use a large finite value for all probes')
    ana.add_argument('--policy', type=json.loads,
                     help='frozen eight-element JSON policy; skips development tuning (e.g. on repeat captures)')
    ana.set_defaults(func=analyze)
    args = parser.parse_args()
    if args.command == 'analyze':
        if not math.isfinite(args.budget_ms) or args.budget_ms <= 0:
            parser.error('--budget-ms must be finite and positive')
        if args.policy is not None and (not isinstance(args.policy, list) or len(args.policy) != 8 or
                any(v is not None and (type(v) not in (int, float) or not math.isfinite(v)) for v in args.policy) or
                args.policy[0] not in (4, 6, 8) or args.policy[1] not in (1.5, 3, 6) or
                args.policy[2] not in (1, 2, 3) or args.policy[3] not in (24, 48, 96) or
                not (args.policy[4:] == [None] * 4 or
                     (args.policy[4] in (2, 4, 6) and args.policy[5] in (0, 1, 2) and
                      args.policy[6] in (2, 3) and args.policy[7] in (-2, 0)))):
            parser.error('--policy must contain eight values from the documented experiment grid')
    args.func(args)


if __name__ == '__main__':
    main()

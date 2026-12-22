#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Second-round host experiments. Freeze development decisions before held-out decoding."""
import argparse
import hashlib
import itertools
import json
import math
import re
import subprocess
from functools import cache
from pathlib import Path

import evaluate as e
from prepare_profile import model_settings

SOURCE = e.ROOT / 'app/src/main/java/org/fcitx/fcitx5/android/core/PinyinCorrection.kt'


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


@cache
def syllables():
    return set(SOURCE.read_text().split('private val syllables = ("""', 1)[1].split('"""', 1)[0].split())


@cache
def legal(raw):
    lexicon = syllables()
    for part in raw.split("'"):
        ends = {0}
        for end in range(1, len(part) + 1):
            if any(start in ends and part[start:end] in lexicon for start in range(max(0, end - 6), end)):
                ends.add(end)
        if not part or len(part) not in ends:
            return False
    return True


def samples(split):
    if split == 'dev':
        # Both old splits have been exposed. Neither is independent validation now.
        return [dict(row, split='dev') for row in e.samples()]
    heldout = json.loads((e.HERE / 'heldout-v2.json').read_text())
    result = []
    for segmented, target in heldout['phrases']:
        assert all(s in syllables() for s in segmented.split()), segmented
        base = segmented.replace(' ', '')
        result.append(dict(split='validation', kind='clean', raw=base, base=base, target=target))
        at = int.from_bytes(hashlib.sha256(base.encode()).digest()[:2], 'big') % (len(base) - 1)
        row = next(row for row in e.ROWS if base[at] in row)
        col = row.index(base[at])
        near = row[col + 1] if col + 1 < len(row) else row[col - 1]
        swap = next(i for i in list(range(at, len(base) - 1)) + list(range(at)) if base[i] != base[i + 1])
        for kind, raw in dict(substitution=base[:at] + near + base[at + 1:],
                              duplicate=base[:at] + base[at] + base[at:],
                              omission=base[:at] + base[at + 1:],
                              transposition=base[:swap] + base[swap + 1] + base[swap] + base[swap + 2:]).items():
            result.append(dict(split='validation', kind=kind, raw=raw, base=base, target=target))
    result.extend(dict(split='validation', kind='protected', raw=raw, base=raw, target=None)
                  for raw in heldout['protected'])
    old = {r['raw'] for r in e.samples()}
    assert not old.intersection(r['raw'] for r in result), 'held-out raw leakage'
    return result


def capture(args):
    if args.output.exists():
        raise ValueError('refusing to overwrite a capture')
    if (args.split == 'validation') != bool(args.frozen):
        raise ValueError('held-out capture requires a frozen development report; dev capture must not use one')
    identity_files = [SOURCE, e.HERE / 'corpus.json', e.HERE / 'heldout-v2.json', Path(__file__),
                      e.HERE / 'Variants.kt', e.HERE / 'probe.cpp', e.HERE / 'prepare_profile.py',
                      e.HERE / 'evaluate.py', args.probe, args.user / '.correction-eval-profile.json']
    if args.frozen:
        decision = json.loads(args.frozen.read_text())
        if decision['selection'] != 'development_only':
            raise ValueError('expected a development decision')
        identity_files.append(args.frozen)
    source_identity = {str(p.relative_to(e.ROOT) if p.is_relative_to(e.ROOT) else p): digest(p)
                       for p in identity_files}
    rows = samples(args.split)
    raw_inputs = sorted({r['raw'] for r in rows})
    searches, identities = {}, {}
    for spec in args.variants:
        name, filename = spec.split('=', 1)
        if name not in ('baseline', 'half', 'zero') or name in searches:
            raise ValueError('expected each of baseline/half/zero exactly once')
        jar = Path(filename)
        process = subprocess.run(['java', '-jar', str(jar)], input='\n'.join(raw_inputs) + '\n',
                                 text=True, capture_output=True, check=True)
        searches[name] = {b[0][1]: dict(search_ms=float(b[0][2]), variants=[
            dict(input=v[1], cost=float(v[2])) for v in b[1:]]) for b in e.blocks(process.stdout)}
        assert set(searches[name]) == set(raw_inputs)
        identities[name + '_jar'] = digest(jar)
    if set(searches) != {'baseline', 'half', 'zero'}:
        raise ValueError('all three search adapters required')
    inputs = sorted(set(raw_inputs).union(v['input'] for search in searches.values()
                    for item in search.values() for v in item['variants']))
    roots = set(raw_inputs)
    if args.reverse:
        inputs.reverse()
    process = subprocess.run([str(args.probe.resolve()), str(args.shared.resolve()), str(args.user.resolve()),
                              str(args.plugins.resolve())],
                             input='\n'.join(('32' if s in roots else '4') + '\t' + s for s in inputs) + '\n',
                             text=True, capture_output=True, check=True)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.with_suffix('.stderr.log').write_text(process.stderr)
    queries = {}
    for expected, b in zip(inputs, e.blocks(process.stdout), strict=True):
        assert b[0][1] == expected
        queries[expected] = dict(input=expected, whole=b[0][2] == '1', ms=float(b[0][3]),
                                candidates=[dict(text=c[1], comment=c[2], ms=float(c[3])) for c in b[1:]])
    # Validate the deployed schema and actual mapping, rather than trusting an enabled flag.
    import yaml
    deployed = args.user / 'build/lince.schema.yaml'
    compiled = yaml.safe_load(deployed.read_text())
    marker = json.loads((args.user / '.correction-eval-profile.json').read_text())
    maps = [s for s in process.stderr.splitlines() if s.startswith('MODEL_MAP\t')]
    expected = marker['model']
    language = compiled.get('grammar', {}).get('language')
    if expected:
        constants, patch = model_settings()
        assert expected['sha256'] == constants['MODEL_SHA256']
        assert digest(args.user / expected['file']) == expected['sha256']
        for key, value in patch.items():
            section, field = key.split('/')
            actual = compiled[section][field]
            # Rime's YAML exporter quotes negative numeric scalars.
            if type(value) is int:
                actual = int(actual)
            assert actual == value, (key, actual, value)
        assert maps and all(str((args.user / expected['file']).resolve()) in line for line in maps), maps
    else:
        assert not language and not maps, (language, maps)
    assert source_identity == {str(p.relative_to(e.ROOT) if p.is_relative_to(e.ROOT) else p): digest(p)
                               for p in identity_files}, 'inputs changed during capture; do not use this run'
    identities.update(source_identity)
    identities['deployed_schema'] = digest(deployed)
    identities.update({str(p.resolve()): digest(p.resolve()) for p in args.plugins.glob('librime-*.so')})
    identities['head'] = subprocess.check_output(['git', 'rev-parse', 'HEAD'], text=True).strip()
    args.output.write_text(json.dumps(dict(version=2, split=args.split, model=expected, identity=identities,
                                         model_maps=maps, order='reverse' if args.reverse else 'sorted',
                                         samples=rows, searches=searches, queries=queries), ensure_ascii=False) + '\n')
    print(f'{args.split}: {len(rows)} samples, {len(inputs)} unique queries; model mapped={bool(maps)} -> {args.output}', flush=True)


def candidate_weight(query, candidate):
    # For candidates after the first, LC1 itself supplies complete coverage.
    match = re.fullmatch(r'LC1:0:(\d+):(-?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?)', candidate['comment'])
    if match is None or int(match[1]) != len(query['input']):
        return None
    score = float(match[2])
    return score if math.isfinite(score) and -10000 < score <= 0 else None


def alternatives(data, raw, policy, budget):
    search, count, coefficient, first = policy
    key = (raw, search, count, coefficient, budget)
    cached = data.setdefault('_alternatives', {})
    if key in cached:
        return cached[key]
    original = data['queries'][raw]
    words = [c['text'] for c in original['candidates']]
    seen, elapsed, visited = {}, 0.0, 0
    for variant in data['searches'][search][raw]['variants']:
        if elapsed >= budget:
            break
        query = data['queries'][variant['input']]
        # Baseline reproduces the original measurement. Multi-candidate evaluation
        # charges cumulative iteration time through the last inspected candidate.
        inspected = query['candidates'][:count]
        elapsed += query['ms'] if count == 1 else max(query['ms'], inspected[-1]['ms'] if inspected else 0)
        visited += 1
        if not query['whole']:
            continue
        for index, candidate in enumerate(inspected):
            text = candidate['text']
            if not text or len(text.encode()) > 512 or any(ord(c) < 0x2e80 for c in text) or text in words[:2]:
                continue
            weight = candidate_weight(query, candidate)
            if weight is None:
                continue
            score = weight - coefficient * variant['cost']
            item = dict(text=text, input=variant['input'], score=score, cost=variant['cost'], chinese_index=index)
            if text not in seen or score > seen[text]['score']:
                seen[text] = item
    fixes = sorted(seen.values(), key=lambda c: -c['score'])
    gap = fixes[0]['score'] - fixes[1]['score'] if len(fixes) > 1 else math.inf
    if fixes:
        fixes = [c for c in fixes if c['score'] >= fixes[0]['score'] - 3][:3]
    if len(words) - sum(c['text'] in words for c in fixes) < 5:
        fixes = fixes[:1]
    cached[key] = words, fixes, gap, visited, elapsed
    return cached[key]


BASELINE = ['baseline', 1, 6, 'second']


def menu(data, raw, policy, budget):
    words, fixes, gap, visited, elapsed = alternatives(data, raw, policy, budget)
    if not fixes:
        return words, fixes, visited, elapsed
    first = policy[3]
    root = data['queries'][raw]
    root_score = e.weight(root)
    position = min(1, len(words))
    # Full first AND second original interpretations are required for experimental promotion.
    root_second = len(root['candidates']) > 1 and candidate_weight(root, root['candidates'][1]) is not None
    if first != 'second' and root_score is not None and root_second and len(raw) >= 6 and len(fixes[0]['text']) >= 2:
        valid = legal(raw)
        delta_min, gap_min = (2, 1) if first == 'relaxed_legal' and valid else (4, 2)
        if (first != 'protect_legal' or not valid) and fixes[0]['cost'] <= 2 and gap >= gap_min and fixes[0]['score'] - root_score >= delta_min:
            position = 0
    remaining = [t for t in words if t not in {f['text'] for f in fixes}]
    result = remaining[:position] + [fixes[0]['text']] + remaining[position:]
    result[6:6] = [f['text'] for f in fixes[1:]]
    return result, fixes, visited, elapsed


def distribution(values):
    values = sorted(values)
    return {k: values[max(0, math.ceil(q * len(values)) - 1)] if values else None
            for k, q in [('min', 0), ('median', .5), ('p95', .95), ('max', 1)]}


def metrics(data, policy, budget, rows=None):
    rows = data['samples'] if rows is None else rows
    out = dict(typos=0, top1=0, top3=0, top8=0, clean=0, clean_top1=0, normal=0, changed_first=0,
               fixes=0, raw_top1=0, raw_top3=0, raw_top8=0)
    visits, elapsed = [], []
    for row in rows:
        words, fixes, count, ms = menu(data, row['raw'], policy, budget)
        original = [c['text'] for c in data['queries'][row['raw']]['candidates']]
        out['fixes'] += len(fixes)
        visits.append(count)
        elapsed.append(ms)
        if row['kind'] in ('clean', 'protected'):
            out['normal'] += 1
            out['changed_first'] += words[:1] != original[:1]
            if row['kind'] == 'clean':
                out['clean'] += 1
                out['clean_top1'] += row['target'] in words[:1]
        else:
            out['typos'] += 1
            for top in (1, 3, 8):
                out[f'top{top}'] += row['target'] in words[:top]
                out[f'raw_top{top}'] += row['target'] in original[:top]
    out['visited'] = distribution(visits)
    out['host_ms'] = distribution(elapsed)
    return out


def load(paths):
    data = [json.loads(p.read_text()) for p in paths]
    assert len(data) == 2 and sorted(bool(d['model']) for d in data) == [False, True]
    assert data[0]['samples'] == data[1]['samples']
    return sorted(data, key=lambda d: bool(d['model']))


def gate(a, b):
    return b['changed_first'] == 0 and b['top1'] >= a['top1'] and b['top3'] >= a['top3']


def attribution(data, policy, budget):
    totals, details = {}, []
    for row in data['samples']:
        if row['kind'] in ('clean', 'protected', 'regression'):
            continue
        raw, target = row['raw'], row['target']
        words, _, visited, _ = menu(data, raw, policy, budget)
        variants = data['searches'][policy[0]][raw]['variants']
        rank = next((i for i, v in enumerate(variants) if v['input'] == row['base']), None)
        chinese_rank = None
        if rank is not None:
            query = data['queries'][row['base']]
            chinese_rank = next((i for i, c in enumerate(query['candidates'][:4])
                                 if c['text'] == target and candidate_weight(query, c) is not None), None)
        if target in words[:3]:
            reason = 'top3_hit'
        elif len(raw) > 24:
            reason = 'input_over24'
        else:
            available = []
            for i, v in enumerate(variants):
                query = data['queries'][v['input']]
                if query['whole'] and any(c['text'] == target and candidate_weight(query, c) is not None
                                          for c in query['candidates'][:policy[1]]):
                    available.append(i)
            if any(i < visited for i in available):
                reason = 'ranking_or_menu_filter'
            elif available:
                reason = 'correct_chinese_beyond_budget'
            elif rank is None:
                reason = 'canonical_spelling_absent96'
            elif chinese_rank is not None and chinese_rank >= policy[1]:
                reason = 'canonical_chinese_below_candidate_limit'
            else:
                reason = 'canonical_chinese_not_in_first4'
        totals[reason] = totals.get(reason, 0) + 1
        details.append(dict(**row, reason=reason, canonical_spelling_rank=None if rank is None else rank + 1,
                            canonical_chinese_rank=None if chinese_rank is None else chinese_rank + 1,
                            visited=visited))
    return dict(counts=totals, details=details)


def analyze(args):
    if args.output.exists():
        raise ValueError('refusing to overwrite analysis')
    data = load(args.captures)
    policies = [list(p) for p in itertools.product(('baseline', 'half', 'zero'), (1, 4), (4, 6, 8),
                                                  ('second', 'strict', 'protect_legal', 'relaxed_legal'))]
    base = [metrics(d, BASELINE, args.budget_ms) for d in data]
    frozen = json.loads(args.frozen.read_text())['selected'] if args.frozen else None
    if frozen is not None and frozen not in policies:
        raise ValueError('frozen policy is outside this experiment grid')
    assert all(d['split'] == ('validation' if frozen else 'dev') for d in data)
    measurements = [(p, [metrics(d, p, args.budget_ms) for d in data]) for p in policies] if not frozen else []
    eligible = [(p, m) for p, m in measurements if all(gate(a, b) for a, b in zip(base, m))]
    eligible.sort(key=lambda item: (sum(m['top1'] for m in item[1]), sum(m['top3'] for m in item[1]),
                                   sum(m['top8'] for m in item[1]), -item[0][1], item[0][3] == 'second',
                                   -sum(m['host_ms']['median'] for m in item[1])), reverse=True)
    selected = frozen or (eligible[0][0] if eligible else BASELINE)
    report = dict(selected=selected, budget_ms=args.budget_ms, selection='frozen' if frozen else 'development_only',
                  capture_sha256={p.name: digest(p) for p in args.captures}, analyzer_sha256=digest(Path(__file__)),
                  eligible=len(eligible) if not frozen else None, models={}, development_grid=measurements)
    for d, a in zip(data, base):
        name = 'on' if d['model'] else 'off'
        b = metrics(d, selected, args.budget_ms)
        groups = {}
        for group, rows in [('legal', [r for r in d['samples'] if legal(r['raw'])]),
                            ('nonlegal', [r for r in d['samples'] if not legal(r['raw'])]),
                            ('over24', [r for r in d['samples'] if len(r['raw']) > 24]),
                            ('within24', [r for r in d['samples'] if len(r['raw']) <= 24])]:
            groups[group] = dict(baseline=metrics(d, BASELINE, args.budget_ms, rows),
                                 selected=metrics(d, selected, args.budget_ms, rows))
        first_ablation = {}
        for first in ('second', 'strict', 'protect_legal', 'relaxed_legal'):
            policy = selected[:3] + [first]
            first_ablation[first] = dict(metrics=metrics(d, policy, args.budget_ms), normal_changes=[])
            for row in d['samples']:
                if row['kind'] in ('clean', 'protected'):
                    old = [c['text'] for c in d['queries'][row['raw']]['candidates']]
                    new = menu(d, row['raw'], policy, args.budget_ms)[0]
                    if old[:1] != new[:1]:
                        first_ablation[first]['normal_changes'].append(dict(**row, original=old[:3], result=new[:3]))
        differences = []
        for row in d['samples']:
            old = menu(d, row['raw'], BASELINE, args.budget_ms)[0]
            new = menu(d, row['raw'], selected, args.budget_ms)[0]
            if old[:8] != new[:8]:
                differences.append(dict(**row, baseline=old[:8], selected=new[:8]))
        report['models'][name] = dict(baseline=a, selected=b, gate=gate(a, b) and (b['top1'] > a['top1'] or b['top3'] > a['top3']),
                                      groups=groups, first_ablation=first_ablation, differences=differences,
                                      attribution={label: attribution(d, policy, args.budget_ms)
                                                   for label, policy in [('baseline', BASELINE), ('selected', selected)]},
                                      kotlin_search_ms={label: distribution([s['search_ms'] for s in d['searches'][name].values()])
                                                        for label, name in [('baseline', 'baseline'), ('selected', selected[0])]})
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n')
    print(json.dumps({k: v for k, v in report.items() if k not in ('models', 'development_grid')}, ensure_ascii=False))
    for name, result in report['models'].items():
        print(name, 'baseline', result['baseline'], 'selected', result['selected'], 'gate', result['gate'])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='command', required=True)
    cap = sub.add_parser('capture')
    cap.add_argument('--split', choices=['dev', 'validation'], required=True)
    cap.add_argument('--variants', action='append', required=True, help='baseline|half|zero=jar')
    for key in ('probe', 'shared', 'user', 'plugins', 'output'):
        cap.add_argument('--' + key, type=Path, required=True)
    cap.add_argument('--reverse', action='store_true')
    cap.add_argument('--frozen', type=Path, help='mandatory development report for held-out capture')
    cap.set_defaults(func=capture)
    ana = sub.add_parser('analyze')
    ana.add_argument('captures', type=Path, nargs=2)
    ana.add_argument('--budget-ms', type=float, default=24)
    ana.add_argument('--output', type=Path, required=True)
    ana.add_argument('--frozen', type=Path, help='development report; required for held-out data')
    ana.set_defaults(func=analyze)
    args = parser.parse_args()
    if args.command == 'analyze' and (not math.isfinite(args.budget_ms) or args.budget_ms <= 0):
        parser.error('budget must be finite and positive')
    args.func(args)


if __name__ == '__main__':
    main()

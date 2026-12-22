#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Compare the production pinyin prior to the frozen original search, without retuning."""
import argparse
import hashlib
import json
import subprocess
from pathlib import Path

import evaluate as e
import round2 as r

POLICIES = [['baseline', 1, 6, 'second'], ['prior', 1, 6, 'second']]
SOURCES = [r.SOURCE, r.SOURCE.with_name('PinyinCorrectionPrior.kt'),
           e.ROOT / 'tools/lince/correction_prior.py', e.HERE / 'Variants.kt',
           Path(__file__), e.HERE / 'round2.py',
           e.HERE / 'evaluate.py', e.HERE / 'probe.cpp']


def identity(paths):
    return {str(p.resolve()): r.digest(p) for p in paths}


def search(args, inputs):
    result = {}
    for name, command in [('baseline', ['java', '-jar', str(args.baseline)]),
                          ('prior', ['java', '-jar', str(args.variants), str(args.prior)])]:
        process = subprocess.run(command, input='\n'.join(inputs) + '\n', text=True,
                                 capture_output=True, check=True)
        result[name] = {b[0][1]: dict(search_ms=float(b[0][2]), variants=[
            dict(input=v[1], cost=float(v[2])) for v in b[1:]]) for b in e.blocks(process.stdout)}
        assert set(result[name]) == set(inputs)
    for raw in inputs:
        # The prior is only allowed to reorder exactly the same spellings and keyboard costs.
        assert {v['input']: v['cost'] for v in result['baseline'][raw]['variants']} == {
            v['input']: v['cost'] for v in result['prior'][raw]['variants']}, raw
    return result


def samples(corpus_path=None):
    corpus_path = corpus_path or e.HERE / 'heldout-v3.json'
    corpus = json.loads(corpus_path.read_text())
    result = []
    for segmented, target in corpus['phrases']:
        assert all(s in r.syllables() for s in segmented.split()), segmented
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
                  for raw in corpus['protected'])
    old = {row['raw'] for split in ('dev', 'validation') for row in r.samples(split)}
    for previous in corpus.get('previous_corpora', []):
        previous_path = e.HERE / previous
        assert previous_path.resolve().parent == e.HERE.resolve()
        assert previous_path.resolve() != corpus_path.resolve()
        old.update(row['raw'] for row in samples(previous_path))
    assert not old.intersection(row['raw'] for row in result), 'exposed input in held-out corpus'
    assert len({row['base'] for row in result if row['kind'] == 'clean'}) == len(corpus['phrases'])
    return result


def compare(data, budget=24):
    result = {}
    groups = dict(all=data['samples'], within24=[s for s in data['samples'] if len(s['raw']) <= 24],
                  over24=[s for s in data['samples'] if len(s['raw']) > 24])
    groups.update({kind: [s for s in data['samples'] if s['kind'] == kind]
                   for kind in ('substitution', 'duplicate', 'omission', 'transposition')})
    for group, rows in groups.items():
        result[group] = {p[0]: r.metrics(data, p, budget, rows) for p in POLICIES}
    changes = []
    for row in data['samples']:
        before = r.menu(data, row['raw'], POLICIES[0], budget)[0]
        after = r.menu(data, row['raw'], POLICIES[1], budget)[0]
        if before[:8] != after[:8]:
            changes.append(dict(row, before=before[:8], after=after[:8]))
    result['changes'] = changes
    result['search_ms'] = {k: r.distribution([s['search_ms'] for s in values.values()])
                            for k, values in data['searches'].items()}
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='command', required=True)
    for name in ('develop', 'capture'):
        command = sub.add_parser(name)
        command.add_argument('--baseline', type=Path, required=True)
        command.add_argument('--variants', type=Path, required=True)
        command.add_argument('--prior', type=Path, required=True)
        command.add_argument('--output', type=Path, required=True)
        command.add_argument('--corpus', type=Path, default=e.HERE / 'heldout-v3.json')
        if name == 'develop':
            command.add_argument('captures', type=Path, nargs='+')
        else:
            command.add_argument('--frozen', type=Path, required=True)
            for option in ('shared', 'user', 'plugins', 'probe'):
                command.add_argument('--' + option, type=Path, required=True)
            command.add_argument('--reverse', action='store_true')
    command = sub.add_parser('analyze')
    command.add_argument('captures', type=Path, nargs=2)
    command.add_argument('--frozen', type=Path, required=True)
    command.add_argument('--output', type=Path, required=True)
    command.add_argument('--budget-ms', type=float, default=24)
    args = parser.parse_args()
    if args.output.exists():
        raise ValueError('refusing to overwrite evidence')
    if args.command == 'analyze':
        decision = json.loads(args.frozen.read_text())
        captures = r.load(args.captures)
        assert all(d['frozen_sha256'] == r.digest(args.frozen) for d in captures)
        result = [compare(data, args.budget_ms) for data in captures]
        gates = []
        for item in result:
            before, after = (item['within24'][k] for k in ('baseline', 'prior'))
            gates.append(after['top3'] - before['top3'] >= decision['min_added_top3_within24'] and
                         r.gate(before, after) and after['top8'] >= before['top8'])
        output = dict(frozen_sha256=r.digest(args.frozen), budget_ms=args.budget_ms,
                      capture_identity=identity(args.captures), results=result, ranking_gate=all(gates))
    else:
        corpus = json.loads(args.corpus.read_text())
        exposed = [e.HERE / name for name in corpus.get('previous_corpora', [])]
        files = SOURCES + [args.corpus, *exposed, args.baseline, args.variants, args.prior]
        if args.command == 'develop':
            before = identity(files + args.captures)
            results = []
            for path in args.captures:
                data = json.loads(path.read_text())
                data['searches'] = search(args, sorted({s['raw'] for s in data['samples']}))
                data.pop('_alternatives', None)
                results.append(compare(data))
            assert before == identity(files + args.captures)
            output = dict(selection='development_only', policies=POLICIES, identity=before,
                          min_added_top3_within24=8, results=results,
                          notes='Freeze current production prior; no first promotion, extra queries or model parameter changes.')
        else:
            decision = json.loads(args.frozen.read_text())
            assert decision['selection'] == 'development_only' and decision['policies'] == POLICIES
            assert all(decision['identity'][key] == value for key, value in identity(files).items())
            files += [args.frozen, args.probe, args.user / '.correction-eval-profile.json']
            before = identity(files)
            rows = samples(args.corpus)
            searches = search(args, sorted({s['raw'] for s in rows}))
            roots = {s['raw'] for s in rows}
            inputs = sorted(roots.union(v['input'] for search_ in searches.values()
                            for s in search_.values() for v in s['variants']), reverse=args.reverse)
            process = subprocess.run([str(args.probe.resolve()), str(args.shared.resolve()),
                str(args.user.resolve()), str(args.plugins.resolve())],
                input='\n'.join(('32' if s in roots else '4') + '\t' + s for s in inputs) + '\n',
                text=True, capture_output=True, check=True)
            args.output.with_suffix('.stderr.log').write_text(process.stderr)
            queries = {}
            for expected, b in zip(inputs, e.blocks(process.stdout), strict=True):
                assert b[0][1] == expected
                queries[expected] = dict(input=expected, whole=b[0][2] == '1', ms=float(b[0][3]),
                    candidates=[dict(text=c[1], comment=c[2], ms=float(c[3])) for c in b[1:]])
            import yaml
            compiled = yaml.safe_load((args.user / 'build/lince.schema.yaml').read_text())
            marker = json.loads((args.user / '.correction-eval-profile.json').read_text())
            maps = [s for s in process.stderr.splitlines() if s.startswith('MODEL_MAP\t')]
            model = marker['model']
            if model:
                constants, patch = r.model_settings()
                assert model['sha256'] == constants['MODEL_SHA256']
                assert r.digest(args.user / model['file']) == model['sha256']
                for key, expected in patch.items():
                    section, field = key.split('/')
                    actual = compiled[section][field]
                    assert (int(actual) if type(expected) is int else actual) == expected
                assert maps and all(str((args.user / model['file']).resolve()) in m for m in maps)
            else:
                assert not maps and not compiled.get('grammar', {}).get('language')
            assert before == identity(files)
            output = dict(version=3, split='validation', frozen_sha256=r.digest(args.frozen), identity=before,
                samples=rows, searches=searches, queries=queries, model=model, model_maps=maps,
                deployed_schema_sha256=r.digest(args.user / 'build/lince.schema.yaml'),
                runtime_identity=identity(list(args.plugins.glob('librime-*.so'))), reverse=args.reverse)
    args.output.write_text(json.dumps(output, ensure_ascii=False, indent=None) + '\n')
    if args.command == 'analyze':
        for i, result in enumerate(output['results']):
            print('model', bool(i), json.dumps(result['all']), flush=True)
            print('within24', json.dumps(result['within24']), flush=True)
        print('ranking_gate', output['ranking_gate'])
    else:
        print(args.command, args.output, flush=True)


if __name__ == '__main__':
    main()

#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Verify saved instrumentation and model evidence without rerunning or rewriting it."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import zipfile


def digest(path):
    value = hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b''):
            value.update(block)
    return value.hexdigest()


def deployed_parameters(text):
    result = {}
    section = None
    for line in text.splitlines():
        top = re.fullmatch(r'([a-z_]+):\s*', line)
        if line and not line[0].isspace():
            section = top.group(1) if top else None
        item = re.fullmatch(r'  ([a-z_]+):\s*(.+)', line)
        if section and item:
            value = item.group(2)
            try:
                value = json.loads(value)
            except ValueError:
                value = value.strip("'\"")
            result[section + '/' + item.group(1)] = value
    return result


def verify_parameters(actual, expected):
    for key, value in expected.items():
        found = actual.get(key)
        # Rime emits negative integers as quoted YAML scalars. Its config API
        # reads these numerically; accept that representation, still require
        # the exact integer, and never coerce booleans or arbitrary strings.
        if type(value) is int and isinstance(found, str) and re.fullmatch(r'-?\d+', found):
            found = int(found)
        assert type(found) is type(value) and found == value, 'Deployed model parameter: ' + key


def verify(bundle, evidence):
    manifest = json.loads((bundle / 'manifest.json').read_text())
    for name, expected in manifest['files'].items():
        path = bundle / name
        assert path.stat().st_size == expected['bytes'] and digest(path) == expected['sha256'], name
    with zipfile.ZipFile(bundle / manifest['fixture']) as archive:
        model = archive.read('qwen-zh-hans.gram')
        assert len(model) == manifest['model']['bytes']
        assert hashlib.sha256(model).hexdigest() == manifest['model']['sha256']
    original = json.loads((evidence / 'result.json').read_text())
    assert original['manifestSha256'] == digest(bundle / 'manifest.json')
    assert original['status'] == 'passed' or original.get('error') == (
        'AssertionError: Deployed model parameter: grammar/collocation_penalty')
    for command in original['commands']:
        assert command['exitCode'] == 0 and not command['timedOut'], command['log']
    for name in ('prior-asset', 'correction-off', 'correction-on'):
        text = (evidence / ('instrument-' + name + '.log')).read_text()
        assert re.findall(r'^INSTRUMENTATION_STATUS_CODE:\s*(-?\d+)\s*$', text,
                          re.MULTILINE) == ['1', '0'], name
        assert 'OK (1 test)' in text and 'INSTRUMENTATION_CODE: -1' in text, name
        assert not any(word in text for word in ('FAILURES!!!', 'INSTRUMENTATION_FAILED', 'shortMsg=')), name
    model = json.loads((evidence / 'model-evidence.json').read_text())
    assert model['modelBytes'] == manifest['model']['bytes']
    assert re.search(r'^\S+\s+r--s\s+.*\/qwen-zh-hans\.gram$',
                     model['modelMappings'], re.MULTILINE)
    verify_parameters(json.loads(model['lince.custom.yaml'])['patch'], manifest['model']['parameters'])
    verify_parameters(deployed_parameters(model['build/lince.schema.yaml']), manifest['model']['parameters'])
    return dict(status='passed', instrumentationPassed=3, modelEvidenceVerified=True,
                evidence=str(evidence.resolve()), originalStatus=original['status'],
                originalError=original.get('error'),
                identity={str(p.resolve()): digest(p) for p in [
                    Path(__file__), bundle / 'manifest.json', *sorted(evidence.glob('*.json')),
                    *sorted(evidence.glob('instrument-*.log'))]})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for option in ('bundle', 'evidence', 'output'):
        parser.add_argument('--' + option, type=Path, required=True)
    args = parser.parse_args()
    result = verify(args.bundle, args.evidence)
    with args.output.open('x') as stream:
        json.dump(result, stream, indent=2, ensure_ascii=False)
        stream.write('\n')
    print('Three instrumentation checks and all model parameters verified:', args.output)


if __name__ == '__main__':
    main()

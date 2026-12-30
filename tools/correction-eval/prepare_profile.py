#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Copy a generated bundle into a NEW disposable host profile (never user data)."""
import argparse
import hashlib
import json
import re
import shutil
from pathlib import Path


SETTINGS = Path(__file__).resolve().parents[2] / 'app/src/main/java/org/fcitx/fcitx5/android/data/LinceInputSettings.kt'


def model_settings():
    """Read the existing product's fixed model identity/parameters, without a second policy."""
    source = SETTINGS.read_text()
    constants = {key: re.search(r'const val ' + key + r' = "([^"]+)"', source)[1]
                 for key in ('MODEL', 'MODEL_SHA256')}
    constants['size'] = int(re.search(r'const val MODEL_SIZE = ([\d_]+)L', source)[1].replace('_', ''))
    numbers = source.split('private val modelNumbers = linkedMapOf(', 1)[1].split('\n    private val modelPaths', 1)[0]
    patch = {key: int(value) for key, value in re.findall(r'"([^"]+)" to (-?\d+)', numbers)}
    if len(patch) != 8:
        raise ValueError('product model parameters changed; review adapter')
    contextual = re.search(r'set\("translator/contextual_suggestions",\s*yaml\.scalar\((true|false)\)\)', source)
    if contextual is None:
        raise ValueError('product contextual_suggestions setting changed; review adapter')
    patch.update({'grammar/language': constants['MODEL'],
                  'translator/contextual_suggestions': contextual[1] == 'true'})
    return constants, patch


def prepare(bundle, prelude, opencc, output, model=None):
    for required in (bundle / 'manifest.json', bundle / 'data/lince.schema.yaml',
                     prelude / 'key_bindings.yaml', opencc / 't2s.json'):
        if not required.is_file():
            raise ValueError('missing input: ' + str(required))
    model_info = False
    if model is not None:
        constants, patch = model_settings()
        digest = hashlib.sha256(model.read_bytes()).hexdigest()
        if model.stat().st_size != constants['size'] or digest != constants['MODEL_SHA256']:
            raise ValueError('model size or SHA-256 does not match the fixed product model')
        model_info = dict(file=constants['MODEL'] + '.gram', size=constants['size'], sha256=digest,
                          patch=patch, settings_sha256=hashlib.sha256(SETTINGS.read_bytes()).hexdigest())
    output.mkdir(parents=True, exist_ok=False)
    shared, user = output / 'shared', output / 'user'
    shared.mkdir()
    shutil.copytree(bundle / 'data', user)
    for path in prelude.glob('*.yaml'):
        shutil.copy2(path, shared / path.name)
    shutil.copytree(opencc, shared / 'opencc')
    # Ubuntu's host librime has Lua/octagram but no predictor. This deliberately
    # modifies only the disposable copy, so it is not Android acceptance evidence.
    prediction = user / 'lince_prediction.yaml'
    before = hashlib.sha256(prediction.read_bytes()).hexdigest()
    prediction.write_text('# Host experiment only: no post-commit predictor.\npatch: {}\n')
    (user / 'default.custom.yaml').write_text('patch:\n  schema_list:\n    - schema: lince\n')
    if model_info:
        shutil.copyfile(model, user / model_info['file'])
        # JSON is a YAML subset; values match LinceInputSettings.Document.model(true).
        (user / 'lince.custom.yaml').write_text(json.dumps({'patch': patch}, indent=2) + '\n')
    marker = dict(purpose='lince-correction-eval-disposable', schema='lince', model=model_info,
                  prediction=False, manifest=json.loads((bundle / 'manifest.json').read_text()),
                  host_override=dict(path='lince_prediction.yaml', original_sha256=before,
                                     sha256=hashlib.sha256(prediction.read_bytes()).hexdigest()))
    (user / '.correction-eval-profile.json').write_text(json.dumps(marker, ensure_ascii=False, indent=2) + '\n')
    print(output)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('bundle', 'prelude', 'opencc', 'output'):
        parser.add_argument('--' + name, type=Path, required=True)
    parser.add_argument('--model', type=Path, help='existing fixed Qwen .gram; verified before copying')
    args = parser.parse_args()
    prepare(args.bundle, args.prelude, args.opencc, args.output, args.model)

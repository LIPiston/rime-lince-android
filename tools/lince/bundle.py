#!/usr/bin/env python3
"""Deterministic, stdlib-only Android Rime resource builder and verifier."""
import argparse
import fnmatch
import hashlib
import json
import posixpath
import re
import shutil
import subprocess
import tempfile
import zipfile
from pathlib import Path, PurePosixPath
from urllib.parse import quote

ROOT = Path(__file__).resolve().parents[2]
INIT = 'git submodule update --init rime/rime-lince native/rime-prelude'
USER_PRESETS = {
    'assets/bundled/themes/LIPiston.json':
        '9b383709df94bf9bad7623ad8b5515160b4095df97d811e534504ff94a6211cd',
}
RETIRED_RESOURCE_PATHS = {'en_dicts/en.dict.yaml', 'cn_dicts/hotwords.dict.yaml'}
PREDICTION_RUNTIME = ('lince_prediction.yaml', 'lua/lince_prediction.lua',
                      'lua/lince_prediction_filter.lua', 'lua/lince_prediction_fallback.lua',
                      'lua/lince_prediction_learning.lua')
PREDICTION_NOTICES = ('Tatoeba-NOTICE.txt', 'LufsX-rime-NOTICE.txt', 'LufsX-rime-GPL-3.0.txt')


def sha(data):
    return hashlib.sha256(data).hexdigest()


def encoded(value):
    return (json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(',', ':')) + '\n').encode()


def git(*args, cwd=ROOT):
    return subprocess.check_output(['git', '-C', str(cwd), *args], text=True).strip()


def safe(path):
    p = PurePosixPath(path)
    return bool(path) and not p.is_absolute() and '\\' not in path and ':' not in path and all(
        x not in ('', '.', '..') for x in path.split('/'))


def resource(path):
    return safe(path) and path not in RETIRED_RESOURCE_PATHS and not any(x.startswith('.') or x in ('build', 'sync') or x.endswith('.userdb')
                                  for x in path.split('/')) and not any(
        fnmatch.fnmatch(path, pattern) for pattern in ('*.custom.yaml', '*.log', '*.userdb*', '*.gram',
            '*.table.bin', '*.prism.bin', '*user.yaml', '*installation.yaml', '*t9.schema.yaml',
            '*lince_14jian.schema.yaml', 'weasel*', 'squirrel*'))


def active(text):
    return '\n'.join(line for line in text.splitlines() if not line.lstrip().startswith('#'))


def validate(data, policy, shared_opencc=None):
    """Explicit closure checks for the pinned Rime dialect, not a general YAML interpreter."""
    def require(path):
        if path not in data:
            raise ValueError('Missing resource dependency: ' + path)
    if any(not resource(p) for p in data):
        raise ValueError('Excluded or unsafe resource in bundle')
    schemas = policy['schemas'] + policy['dependencies']
    actual_schemas = sorted(p[:-12] for p in data if p.endswith('.schema.yaml'))
    if actual_schemas != sorted(schemas):
        raise ValueError('Unexpected schema inventory: ' + str(actual_schemas))
    listed = re.findall(r'^\s*-\s*schema:\s*(\w+)', data['default.yaml'].decode(), re.M)
    if listed != policy['schemas']:
        raise ValueError('default.yaml schema_list differs from policy')
    for path, content in data.items():
        if path.endswith('.yaml'):
            # Dictionaries contain large tab-separated bodies after the header.
            text = active(content.decode('utf-8-sig').split('\n...')[0] if path.endswith('.dict.yaml')
                          else content.decode('utf-8-sig'))
            for value in re.findall(r'^\s*dictionary:\s*([^\s#]+)', text, re.M):
                value = value.strip('"\'')
                if value:
                    require(value + '.dict.yaml')
            for block in re.findall(r'^\s*(?:dependencies|import_tables):\s*\n((?:[ \t]+[^\n]*\n?)+)', text, re.M):
                for value in re.findall(r'^\s*-\s*([\w/-]+)', block, re.M):
                    require(value + ('.dict.yaml' if 'import_tables:' in text else '.schema.yaml'))
            for value in re.findall(r'__include:\s*[\'\"]?([\w.-]+):/', text):
                require(value if value.endswith('.yaml') else value + '.yaml')
            for value in re.findall(r'lua_\w+@\*([\w.]+)', text):
                require('lua/' + value.replace('.', '/') + '.lua')
            for value in re.findall(r'opencc_config:\s*([\w.-]+)', text):
                if 'opencc/' + value not in data:
                    if shared_opencc is not None and value not in shared_opencc:
                        raise ValueError('Missing SDK OpenCC config: ' + value)
                    if value not in policy.get('sharedOpencc', []):
                        raise ValueError('Undeclared shared OpenCC config: ' + value)
            for value in re.findall(r'^\s*user_dict:\s*([\w/]+)', text, re.M):
                if value != 'custom_phrase_double':
                    require(value + '.txt')
        elif path.endswith('.lua'):
            text = content.decode('utf-8-sig')
            for value in re.findall(r'require\s*\(?\s*[\'\"]([\w./]+)[\'\"]', text):
                require('lua/' + value.replace('.', '/') + '.lua')
        elif path.startswith('opencc/') and path.endswith('.json'):
            for value in re.findall(r'"file"\s*:\s*"([^"]+)"', content.decode()):
                require('opencc/' + value)
    require('lua/lunar.db')


def validate_shared_opencc(read, names, configs):
    names = set(names)
    for config in configs:
        if config not in names:
            raise ValueError('Missing SDK OpenCC config: ' + config)
        text = read(config).decode()
        for path in re.findall(r'"file"\s*:\s*"([^"]+)"', text):
            if not safe(path) or path not in names:
                raise ValueError('Missing SDK OpenCC dictionary: ' + path)


def provenance(release):
    source = ROOT / 'rime/rime-lince'
    if not (source / 'LICENSE').is_file():
        raise ValueError('Missing submodule. Run: ' + INIT)
    if not (ROOT / '.git').exists() and (ROOT / 'SOURCE_ARCHIVE.json').is_file():
        archive = json.loads((ROOT / 'SOURCE_ARCHIVE.json').read_bytes())
        record = archive['submodules']['rime/rime-lince']
        actual = {p.relative_to(source).as_posix(): sha(p.read_bytes())
                  for p in source.rglob('*') if p.is_file() and not p.is_symlink()}
        if actual != record['files'] or any(p.is_symlink() for p in source.rglob('*')):
            raise ValueError('Expanded source archive submodule differs from fixed inventory')
        return source, record['commit'], False
    entry = git('ls-files', '--stage', 'rime/rime-lince').split()
    if len(entry) < 2 or entry[0] != '160000':
        raise ValueError('Resource Gitlink missing. Run: ' + INIT)
    head = git('rev-parse', 'HEAD', cwd=source)
    if head != entry[1]:
        raise ValueError('Resource HEAD does not match Gitlink. Run: ' + INIT)
    dirty = bool(git('status', '--porcelain', '--untracked-files=all', cwd=source))
    if release and dirty:
        raise ValueError('Release refuses a dirty rime-lince submodule')
    return source, head, dirty


def statistics_privacy(content):
    # Android sets these existing Rime flags before admitting sensitive input.
    # Patch only the generated copy, and fail if the pinned source stops matching.
    text = content.decode('utf-8')
    guard = """    -- Android overlay: private/password input never enters uvv aggregates.
    if context:get_option("_no_learning") or context:get_option("private_mode") then
        reset_samples(env)
        env.last_input, env.committing = "", false
        return
    end
"""
    for signature in ('local function observe(context, env)\n',
                      'local function record(context, env, text)\n'):
        if text.count(signature) != 1:
            raise ValueError('Cannot locate input statistics privacy overlay target')
        text = text.replace(signature, signature + guard)
    helper = (ROOT / 'rime/android/input_statistics_snapshot.lua.inc').read_text()
    signature = 'local function read_stats(env, day)\n'
    request = '    env.direct_connection = context.property_update_notifier:connect(function(ctx, property)\n'
    if text.count(signature) != 1 or text.count(request) != 1:
        raise ValueError('Cannot locate uvv snapshot overlay target')
    text = text.replace(signature, helper + '\n' + signature)
    text = text.replace(request, request + '''        if property == "lince_uvv_request" then
            if ctx:get_property(property) == "1" then android_statistics_snapshot(ctx, env) end
            return
        end
''')
    return text.encode('utf-8')


def without_sogou_hotwords(content):
    # Only patch the generated dictionary header, never its word body or source.
    header, separator, body = content.decode('utf-8').partition('\n...')
    header, count = re.subn(r'(?m)^[ \t]+-[ \t]+cn_dicts/hotwords[ \t]*(?:#[^\n]*)?(?:\n|$)', '', header)
    if not separator or not re.search(r'(?m)^import_tables:\s*$', header) or count > 1:
        raise ValueError('Cannot locate Sogou hotwords import overlay target')
    return (header + separator + body).encode('utf-8')


def wiki_dictionary_notice(path, content):
    """Append attribution comments to the generated header, preserving all entries."""
    header, separator, body = content.partition(b'\n---\n')
    notice = (ROOT / 'rime/android/notices' / (PurePosixPath(path).name + '.inc')).read_bytes()
    if not separator or not notice or any(not line.startswith(b'#') for line in notice.splitlines()):
        raise ValueError('Invalid Wiki dictionary notice overlay: ' + path)
    return header + b'\n' + notice.rstrip(b'\n') + b'\n' + separator + body


def resource_doc_notice(source, commit):
    """Adapt resource documentation links while preserving its text and attribution."""
    base = f'https://github.com/LIPiston/rime-lince/blob/{commit}/'
    text = source.read_text(encoding='utf-8')

    def link(match):
        label, target = match.groups()
        if target.startswith(('https://', 'http://', '#')):
            return match.group(0)
        if target in ('Credits.md', 'English-Dictionary.md'):
            target = posixpath.basename(target)
        elif target == '../../LICENSE':
            target = 'COPYING.lince'
        elif target.startswith('licenses/') and not target.endswith('.md'):
            target = target[len('licenses/'):]
        else:
            target = base + quote(posixpath.normpath('others/docs/' + target), safe='/')
        return f'[{label}]({target})'

    text = re.sub(r'\[([^\]\n]+)\]\(([^)\n]+)\)', link, text)
    return text.encode('utf-8')


def credits_notice(source, commit):
    """Adapt only links in the generated copy; preserve upstream attribution."""
    base = f'https://github.com/LIPiston/rime-lince/blob/{commit}/'
    text = resource_doc_notice(source / 'others/docs/Credits.md', commit).decode('utf-8')
    return (f'> Android 生成副本；资源提交 `{commit}`。原文：{base}others/docs/Credits.md\n'
            '> 仅调整链接以适配 APK：许可正文指向同目录，源文件指向固定提交。\n'
            '> Android 修改：限制默认方案列表；为统计 Lua 添加敏感输入保护和按需只读快照；追加仅供不学习纠错探测使用的词句权重滤镜。\n'
            '> Android 双拼显示：默认按真实音节边界显示按键原码；共享的“双拼显示拼音编码”开关使用当前候选的词典编码显示全拼，覆盖自然码／小鹤 26／14 键；仅修改展示，不替换真实候选。\n'
            '> Android 纠错搜索表：lince-correction-prior.bin 由 tools/lince/correction_prior.py 从本提交 cn_dicts/base.dict.yaml 的拼音及词频生成，仅含音节搭配统计；沿用下方基础词库来源及许可。\n'
            '> Android 声明补充：萌娘和 Minecraft 词库头加入非商业用途、数据许可、修改说明和页面链接示例；示例不表示完整原页面映射。\n'
            '> Android 排除：搜狗热词 cn_dicts/hotwords.dict.yaml 及其主词典引用；下方原始来源表仍保留上游记录，不表示 Android 包含该词库。\n'
            '> Android 联想：[来源、修改与署名](prediction/Tatoeba-NOTICE.txt)、[LufsX 声明](prediction/LufsX-rime-NOTICE.txt)；完整逐句署名位于同目录 attribution.tsv.bz2。\n'
            '> Android 联想源码、数据工具及交互现由 Android 仓库维护，见 [迁移与来源](prediction/Android-MIGRATION.md)；联想时退格收起当前联想并交由编辑器直接删字，保留联想开关。\n'
            '> 本声明不表示全部资源已获公开分发授权。\n\n' + text).encode('utf-8')


def prediction_assets(data, schemas):
    """Use a checked, reproducible public snapshot; normal builds need no host Rime tools."""
    directory = ROOT / 'rime/android/prediction'
    manifest = json.loads((directory / 'manifest.json').read_bytes())
    contents = {}
    for path, record in manifest['files'].items():
        if not safe(path):
            raise ValueError('Unsafe prediction asset: ' + path)
        content = (directory / path).read_bytes()
        if len(content) != record['bytes'] or sha(content) != record['sha256']:
            raise ValueError('Prediction asset checksum mismatch: ' + path)
        contents[path] = content
    for path in ('predict.db', 'lince_prediction.reverse.bin', 'attribution.tsv.bz2',
                 'Tatoeba-NOTICE.txt', 'LufsX-rime-NOTICE.txt', 'LufsX-rime-GPL-3.0.txt'):
        if path not in contents:
            raise ValueError('Missing prediction asset: ' + path)
    data['predict.db'] = contents.pop('predict.db')
    data['lince-prediction-resources/keys.bin'] = contents.pop('lince_prediction.reverse.bin')
    for path in PREDICTION_RUNTIME:
        data[path] = (directory / 'runtime' / path).read_bytes()
    data['lua/select_character.lua'] = prediction_select_character(data['lua/select_character.lua'])
    for schema in schemas:
        path = schema + '.schema.yaml'
        if re.search(r'^__patch:', data[path].decode(), re.M):
            raise ValueError('Prediction schema overlay target changed: ' + schema)
        text, count = re.subn(r'(?m)(  - name: emoji\n    states: [^\n]+\n)    reset: 1\n',
                              r'\1', data[path].decode())
        if count != 1:
            raise ValueError('Emoji switch overlay target changed: ' + schema)
        data[path] = text.encode()
        # An explicit root __patch disables Rime's automatic *.custom.yaml patch.
        # Apply the optional user patch last, just as the automatic patch would.
        data[path] += ('\n# Android: activate prediction and retain scheme custom settings.\n'
                       '__patch:\n  - lince_prediction:/patch\n'
                       f'  - {schema}.custom:/patch?\n').encode()
    contents['manifest.json'] = (directory / 'manifest.json').read_bytes()
    contents['Android-MIGRATION.md'] = (directory / 'Android-MIGRATION.md').read_bytes()
    contents['source-migration.json'] = (directory / 'source-migration.json').read_bytes()
    return {'prediction/' + path: content for path, content in contents.items()}


def prediction_select_character(content):
    """Own the prediction hook; accept both the old source and the cleaned base script."""
    text = content.decode('utf-8')
    hook = (ROOT / 'rime/android/prediction/select_character.lua.inc').read_text()
    anchor = '        context:set_property("lince_stats_commit", part1)\n'
    if text.count(anchor) != 1 or text.count(hook) > 1:
        raise ValueError('Prediction select_character overlay target changed')
    if hook in text:
        text = text.replace(hook, '', 1)
    if 'lince_prediction' in '\n'.join(line for line in text.splitlines() if not line.lstrip().startswith('--')):
        raise ValueError('Prediction select_character contains an unknown legacy hook')
    return text.replace(anchor, anchor + hook, 1).encode('utf-8')


def correction_assets(data, schemas):
    from correction_prior import generate
    prior = 'lince-correction-prior.bin'
    if prior in data:
        raise ValueError('Correction prior collides with upstream resource')
    path = 'lua/lince_correction_score.lua'
    if path in data:
        raise ValueError('Correction overlay collides with upstream resource')
    data[path] = (ROOT / 'rime/android/lince_correction_score.lua').read_bytes()
    for schema in schemas:
        path = schema + '.schema.yaml'
        text, count = re.subn(r'(?m)^(    - uniquifier[^\n]*\n)',
                             r'\1    - lua_filter@*lince_correction_score\n', data[path].decode())
        if count != 1:
            raise ValueError('Correction filter overlay target changed: ' + schema)
        data[path] = text.encode()
    data[prior] = generate(data['cn_dicts/base.dict.yaml'])


def double_pinyin_preedit_assets(data, schemas):
    path = 'lua/double_pinyin_preedit.lua'
    if path in data:
        raise ValueError('Double-pinyin preedit overlay collides with upstream resource')
    data[path] = (ROOT / 'rime/android/double_pinyin_preedit.lua').read_bytes()
    for schema in ('double_pinyin', 'double_pinyin_14', 'double_pinyin_flypy', 'double_pinyin_flypy_14', 'double_pinyin_shoudao'):
        if schema not in schemas:
            raise ValueError('Double-pinyin preedit schema missing from resource policy: ' + schema)
        path = schema + '.schema.yaml'
        text = data[path].decode('utf-8')
        text, switches = re.subn(r'(?m)(  - name: ascii_mode\n    states:[^\n]*\n)',
            r'\1' + '  # Android: shared saved option; unset means literal pressed codes.\n'
            '  - name: double_pinyin_preedit\n    states: [原码, 拼音]\n', text)
        text, filters = re.subn(r'(?m)^(    - lua_filter@\*lince_correction_score\n)',
            r'\1    - lua_filter@*double_pinyin_preedit\n', text)
        if switches != 1 or filters != 1:
            raise ValueError('Double-pinyin preedit overlay target changed: ' + schema)
        data[path] = text.encode('utf-8')


def generate(destination, release=False):
    from update_source import build_policy
    source, head, dirty = provenance(release)
    policy = build_policy(json.loads((ROOT / 'rime/bundle-policy.json').read_text()))
    overlay = (ROOT / 'rime/android/overrides.json').read_bytes()
    overlay_policy = json.loads(overlay)
    if overlay_policy['defaultSchema'] != policy['schemas'][0]:
        raise ValueError('Android overlay default differs from schema policy')
    from compact_schemas import generate as compact_schemas
    compact = compact_schemas(source)
    if not set(p[:-12] for p in compact).issubset(policy['schemas']):
        raise ValueError('Compact schemas missing from resource policy')
    paths = list(policy['rootFiles']) + [s + '.schema.yaml' for s in policy['schemas'] + policy['dependencies']]
    for directory in policy['directories']:
        paths += [p.relative_to(source).as_posix() for p in (source / directory).rglob('*') if p.is_file()]
    excluded = set(policy['excludedFiles'])
    if excluded != {'cn_dicts/hotwords.dict.yaml'}:
        raise ValueError('Unexpected Android resource exclusions')
    data = {}
    # Prediction belongs to Android, including when the pinned baseline still has old copies.
    for path in sorted(set(paths) - excluded - compact.keys() - set(PREDICTION_RUNTIME)):
        file = source / path
        if not resource(path) or file.is_symlink() or not file.is_file():
            raise ValueError('Missing/unsafe required file: ' + path)
        data[path] = file.read_bytes()
    data.update(compact)
    default = data['default.yaml'].decode()
    default, count = re.subn(r'(?m)^schema_list:\n(?:[ \t]+[^\n]*\n|\n)*',
        'schema_list:\n' + ''.join('  - schema: ' + s + '\n' for s in policy['schemas']) + '\n', default, count=1)
    if count != 1:
        raise ValueError('Cannot locate schema_list overlay target')
    if default.count('  save_options:\n') != 1:
        raise ValueError('Cannot locate saved switch overlay target')
    default = default.replace('  save_options:\n',
        '  # Android: seed defaults once; saved user choices take precedence.\n'
        '  initial_options:\n    prediction: true\n    emoji: true\n'
        '  save_options:\n    - ascii_mode\n    - prediction\n    - double_pinyin_preedit\n')
    data['default.yaml'] = default.encode()
    data['lince.dict.yaml'] = without_sogou_hotwords(data['lince.dict.yaml'])
    data['lua/input_statistics.lua'] = statistics_privacy(data['lua/input_statistics.lua'])
    prediction_notices = prediction_assets(data, policy['schemas'])
    correction_assets(data, policy['schemas'])
    double_pinyin_preedit_assets(data, policy['schemas'])
    for path in ('cn_dicts/moegirl.dict.yaml', 'cn_dicts/minecraft-cn.dict.yaml'):
        data[path] = wiki_dictionary_notice(path, data[path])
    validate(data, policy)
    records = []
    for path, content in sorted(data.items()):
        records.append(dict(path=path, sha256=sha(content), size=len(content),
            source='rime/android/prediction/' + ('lince_prediction.reverse.bin' if path.endswith('/keys.bin') else path)
                if path in ('predict.db', 'lince-prediction-resources/keys.bin') else
                'rime/android/prediction/runtime/' + path if path in PREDICTION_RUNTIME else
                'rime/android/prediction/select_character.lua.inc:lua/select_character.lua'
                if path == 'lua/select_character.lua' else
                'tools/lince/correction_prior.py:cn_dicts/base.dict.yaml' if path == 'lince-correction-prior.bin' else
                'rime/android/lince_correction_score.lua' if path == 'lua/lince_correction_score.lua' else
                'rime/android/double_pinyin_preedit.lua' if path == 'lua/double_pinyin_preedit.lua' else
                'tools/lince/compact_schemas.py:' + path if path in compact else path,
            install='seed' if path in policy['seedOnly'] else 'managed',
            licenses=[r['id'] for r in policy['licenses'] if any(fnmatch.fnmatch(path, p) for p in r['patterns'])]))
    notices = {'COPYING.lince': (source / 'LICENSE').read_bytes(),
               'Credits.md': credits_notice(source, head),
               'English-Dictionary.md': resource_doc_notice(source / 'others/docs/English-Dictionary.md', head)}
    notices.update(prediction_notices)
    for p in (source / 'others/docs/licenses').glob('*'):
        if p.is_file() and p.name not in PREDICTION_NOTICES:
            notices[p.name] = p.read_bytes()
    # Retain the old flat notice paths used by historical Credits links, independently of upstream.
    for name in PREDICTION_NOTICES:
        notices[name] = (ROOT / 'rime/android/prediction' / name).read_bytes()
    manifest = dict(formatVersion=1, policyVersion=policy['policyVersion'], resourceEpoch=policy['resourceEpoch'],
        repository=policy['repository'], commit=head, dirty=dirty,
        releaseId=head + ('-dirty' if dirty else ''), androidUpstreamCommit=policy['androidUpstreamCommit'],
        policySha256=sha(encoded(policy)), overlaySha256=sha(overlay),
        sdkLockSha256=sha((ROOT / 'native/rime-sdk.lock.json').read_bytes()),
        schemas=policy['schemas'], dependencies=policy['dependencies'], defaultSchema='lince',
        sharedOpencc=policy['sharedOpencc'], files=records, licenses=policy['licenses'],
        notices=[dict(path=p, sha256=sha(c), size=len(c)) for p, c in sorted(notices.items())])
    manifest['contentSha256'] = sha(encoded(manifest))
    destination = destination.resolve()
    if destination == ROOT or ROOT in destination.parents and 'build' not in destination.relative_to(ROOT).parts:
        raise ValueError('Output must be under build/ or outside the repository')
    destination.parent.mkdir(parents=True, exist_ok=True)
    stage = Path(tempfile.mkdtemp(prefix='.lince-', dir=destination.parent))
    try:
        for prefix, contents in [('data', data), ('licenses', notices)]:
            for path, content in contents.items():
                target = stage / prefix / path
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(content)
        (stage / 'manifest.json').write_bytes(encoded(manifest))
        if destination.exists():
            shutil.rmtree(destination)
        stage.rename(destination)
    finally:
        if stage.exists():
            shutil.rmtree(stage)
    print(f'Generated {len(records)} files, {sum(r["size"] for r in records)} bytes; {manifest["contentSha256"]}')
    return manifest


def audit(read, names, distribution=False):
    manifest = json.loads(read('manifest.json'))
    digest = manifest.pop('contentSha256')
    if sha(encoded(manifest)) != digest:
        raise ValueError('Manifest digest mismatch')
    expected = {'manifest.json'}
    data = {}
    for prefix, entries in [('data', manifest['files']), ('licenses', manifest['notices'])]:
        for entry in entries:
            if not safe(entry['path']):
                raise ValueError('Unsafe manifest path')
            path = prefix + '/' + entry['path']
            if path in expected:
                raise ValueError('Duplicate manifest path')
            expected.add(path)
            content = read(path)
            if len(content) != entry['size'] or sha(content) != entry['sha256']:
                raise ValueError('Resource digest mismatch: ' + path)
            if prefix == 'data':
                data[entry['path']] = content
    if set(names) != expected:
        raise ValueError('Bundle inventory mismatch: ' + str(set(names) ^ expected))
    validate(data, manifest)
    if distribution:
        blockers = [r['id'] + ': ' + r['license'] for r in manifest['licenses'] if r['status'] != 'reviewed']
        if manifest['dirty']:
            blockers.append('dirty submodule')
        if blockers:
            raise ValueError('Distribution blocked:\n' + '\n'.join(blockers))
    print(f'Verified bundle {digest}: {len(data)} resources')


def validate_optional_presets(read, names):
    """Only the exact user-supplied palette bypasses the upstream preset exclusion."""
    for path in names:
        if path in USER_PRESETS:
            if sha(read(path)) != USER_PRESETS[path]:
                raise ValueError('User preset digest mismatch: ' + path)
            continue
        if any(path.startswith('assets/bundled/' + directory + '/') for directory in
               ('themes', 'icon_themes', 'fonts', 'skins', 'icon_sources')) or path.startswith(
                   'assets/bundled/keyboard_layouts/TextKeyboardLayout.'):
            raise ValueError('Unreviewed optional preset in APK: ' + path)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='command', required=True)
    build = sub.add_parser('generate')
    build.add_argument('--output', type=Path, default=ROOT / 'app/build/generated/lince-assets/bundled/rime-lince')
    build.add_argument('--release', action='store_true')
    check = sub.add_parser('audit')
    check.add_argument('target', type=Path)
    check.add_argument('--distribution', action='store_true')
    args = parser.parse_args()
    if args.command == 'generate':
        generate(args.output, args.release)
    elif args.target.suffix == '.apk':
        with zipfile.ZipFile(args.target) as apk:
            if any(p.startswith('assets/assistants/') for p in apk.namelist()):
                raise ValueError('Excluded AI assistant material in APK')
            validate_optional_presets(apk.read, apk.namelist())
            prefix = 'assets/bundled/rime-lince/'
            if len(apk.namelist()) != len(set(apk.namelist())):
                raise ValueError('Duplicate APK entries')
            audit(lambda p: apk.read(prefix + p), [p[len(prefix):] for p in apk.namelist()
                  if p.startswith(prefix) and not p.endswith('/')], args.distribution)
            manifest = json.loads(apk.read(prefix + 'manifest.json'))
            shared = 'assets/usr/share/opencc/'
            validate_shared_opencc(lambda p: apk.read(shared + p),
                [p[len(shared):] for p in apk.namelist() if p.startswith(shared)], manifest['sharedOpencc'])
    else:
        audit(lambda p: (args.target / p).read_bytes(),
              [p.relative_to(args.target).as_posix() for p in args.target.rglob('*') if p.is_file()], args.distribution)


if __name__ == '__main__':
    try:
        main()
    except (ValueError, OSError, subprocess.CalledProcessError) as error:
        raise SystemExit(str(error))

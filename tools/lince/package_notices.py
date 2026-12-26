#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Package notices and resolve repository links without changing license bodies."""
import argparse
import json
import posixpath
import re
import shutil
from pathlib import Path
from urllib.parse import quote, unquote, urlsplit

from bundle import ROOT, encoded, safe, sha

PROJECT = 'bundled/project-licenses/'
MARKDOWN_LINK = re.compile(r'(?<!!)\[([^\]\n]+)\]\(([^)\s]+)\)')


def inventory(root):
    # Only these maintained declarations have their Markdown links rewritten.
    # License/COPYING/copyright files below are always copied byte for byte.
    declarations = {
        'docs/PRIVACY.zh-CN.md': PROJECT + 'PRIVACY.zh-CN.md',
        'docs/CREDITS.zh-CN.md': PROJECT + 'CREDITS.zh-CN.md',
        'docs/DOCUMENTATION.zh-CN.md': PROJECT + 'DOCUMENTATION.zh-CN.md',
        'docs/LICENSE_AUDIT.zh-CN.md': PROJECT + 'LICENSE_AUDIT.zh-CN.md',
        'docs/branding/NOTICE.md': PROJECT + 'branding-NOTICE.md',
        'docs/notices/SOURCE_DELIVERY.md': PROJECT + 'SOURCE_DELIVERY.md',
        'docs/notices/material-icons/NOTICE.md': PROJECT + 'material-icons-call-NOTICE.md',
        'docs/notices/ndk/NOTICE.md': PROJECT + 'ndk-runtime-NOTICE.md',
        'docs/notices/long-sentence-model/NOTICE.md': PROJECT + 'long-sentence-model/NOTICE.md',
        'docs/notices/spdx/README.md': PROJECT + 'spdx-README.md',
        'docs/notices/clearurls/NOTICE.md': 'clearurls/NOTICE.md',
        'docs/tools/stroke-data/NOTICE.md': 'bundled/stroke-licenses/NOTICE.md',
        'docs/tools/settings-ui-palettes/README.md': PROJECT + 'palette-README.md',
    }
    files = dict(declarations)
    files.update({
        'LICENSE': PROJECT + 'LICENSE',
        'native/rime-prelude/LICENSE': PROJECT + 'rime-prelude-LICENSE',
        'native/rime-sdk.lock.json': PROJECT + 'rime-sdk.lock.json',
        'rime/bundle-policy.json': PROJECT + 'bundle-policy.json',
        'artwork/material-symbols-LICENSE.txt': PROJECT + 'material-symbols-LICENSE.txt',
        'tools/settings-ui-palettes/LICENSE-Material-Color-Utilities.txt': PROJECT + 'LICENSE-Material-Color-Utilities.txt',
        'docs/notices/material-icons/CC-BY-4.0.txt': PROJECT + 'CC-BY-4.0.txt',
        'docs/notices/ndk/NOTICE-LLVM-NDK-28.0.13004108.txt': PROJECT + 'NOTICE-LLVM-NDK-28.0.13004108.txt',
        'tools/stroke-data/manifest.json': 'bundled/stroke-licenses/manifest.json',
    })
    for directory in ('desugar', 'native-headers', 'okhttp', 'long-sentence-model'):
        for file in sorted((root / 'docs/notices' / directory).iterdir()):
            if file.is_file():
                source = file.relative_to(root).as_posix()
                files[source] = PROJECT + directory + '/' + file.name
                if file.name == 'NOTICE.md':
                    declarations[source] = files[source]
    for name in ('LICENSE.rime-stroke', 'COPYING.GPL-3.0', 'stroke-order.tsv'):
        files['tools/stroke-data/sources/' + name] = 'bundled/stroke-licenses/' + name
    return declarations, files


def aliases(root, files):
    result = dict(files)
    result['rime/rime-lince/LICENSE'] = 'bundled/rime-lince/licenses/COPYING.lince'
    result['rime/rime-lince/others/docs/Credits.md'] = 'bundled/rime-lince/licenses/Credits.md'
    result['rime/rime-lince/others/docs/English-Dictionary.md'] = \
        'bundled/rime-lince/licenses/English-Dictionary.md'
    for file in (root / 'rime/rime-lince/others/docs/licenses').iterdir():
        if file.is_file():
            result[file.relative_to(root).as_posix()] = 'bundled/rime-lince/licenses/' + file.name
    for file in (root / 'docs/notices/spdx').glob('*.txt'):
        result[file.relative_to(root).as_posix()] = 'bundled/spdx-licenses/' + file.name
    for prefix in ('clearurls', 'bundled/symbols', 'candidate-rerank'):
        for file in (root / 'app/src/main/assets' / prefix).iterdir():
            if file.is_file():
                result[file.relative_to(root).as_posix()] = prefix + '/' + file.name
    return result


def resolve_link(root, source, asset, target, locations):
    parsed = urlsplit(target)
    if parsed.scheme or parsed.netloc or target.startswith('#'):
        if parsed.scheme not in ('', 'http', 'https', 'mailto'):
            raise ValueError('Unsupported notice link: ' + target)
        return target
    path = posixpath.normpath(posixpath.join(posixpath.dirname(source), unquote(parsed.path)))
    if not safe(path) or not (root / path).exists():
        raise ValueError(f'Missing/unsafe repository link in {source}: {target}')
    suffix = ('#' + parsed.fragment) if parsed.fragment else ''
    if path in locations:
        return quote(posixpath.relpath(locations[path], posixpath.dirname(asset)), safe='/.-_') + suffix
    if path == 'rime/rime-lince/others/docs/licenses':
        return posixpath.relpath('bundled/rime-lince/licenses', posixpath.dirname(asset)) + '/'
    # Keep source-only files as explicit package paths. Do not point local
    # modifications at an unrelated upstream repository or imply APK inclusion.
    return 'lince-source:///' + quote(path, safe='/.-_') + suffix


def render_declaration(root, source, asset, original, locations):
    """Apply only the documented link conversion, also used by the APK auditor."""
    links = []
    def replace(match):
        target = resolve_link(root, source, asset, match[2], locations)
        links.append(dict(original=match[2], target=target))
        return f'[{match[1]}]({target})'
    content = MARKDOWN_LINK.sub(replace, original.decode()).encode()
    return content, links


def generate(output, root=ROOT):
    declarations, files = inventory(root)
    locations = aliases(root, files)
    contents, records = {}, []
    for source, asset in sorted(files.items()):
        original = (root / source).read_bytes()
        content = original
        links = []
        if source in declarations:
            content, links = render_declaration(root, source, asset, original, locations)
        contents[asset] = content
        records.append(dict(source=source, asset=asset, sourceSha256=sha(original),
                            sha256=sha(content), links=links))
    contents['bundled/stroke-licenses/COPYING.project'] = (root / 'LICENSE').read_bytes()
    contents[PROJECT + 'link-manifest.json'] = encoded(dict(formatVersion=1, files=records))
    # Resolve everything before replacing the previous successful output.
    if output.exists():
        shutil.rmtree(output)
    for asset, content in contents.items():
        target = output / asset
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(content)
    print(f'Packaged {len(files)} notices/texts; {sum(len(r["links"]) for r in records)} links resolved')


def verify_assets(read, names):
    """Verify the actual merged asset directory or APK, not only this task's files."""
    names = set(names)
    manifest = json.loads(read(PROJECT + 'link-manifest.json'))
    for record in manifest['files']:
        asset = record['asset']
        if sha(read(asset)) != record['sha256']:
            raise ValueError('Packaged notice changed: ' + asset)
        for link in record['links']:
            parsed = urlsplit(link['target'])
            if parsed.scheme or parsed.netloc or not parsed.path:
                continue
            path = posixpath.normpath(posixpath.join(posixpath.dirname(asset), unquote(parsed.path)))
            if not safe(path) or not (path in names or any(n.startswith(path + '/') for n in names)):
                raise ValueError(f'Missing packaged notice target: {asset} -> {path}')
    print(f'Verified {len(manifest["files"])} packaged notice hashes and their local links')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('command', choices=('generate', 'verify'))
    parser.add_argument('directory', type=Path)
    args = parser.parse_args()
    directory = args.directory.resolve()
    if args.command == 'generate':
        generate(directory)
    else:
        verify_assets(lambda p: (directory / p).read_bytes(),
                      (p.relative_to(directory).as_posix() for p in directory.rglob('*') if p.is_file()))

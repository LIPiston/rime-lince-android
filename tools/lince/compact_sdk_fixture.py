#!/usr/bin/env python3
"""Package generated production compact schemas with a small public test lexicon.

Usage: python3 tools/lince/compact_sdk_fixture.py <generated-bundle> <output.zip>
Pass the zip to CompactLayoutsSdkTest with instrumentation argument compactProfile.
Only the dictionary and schema_list change: processors, algebra, Lua and OpenCC
are the production generated resources. This is not an installable user profile.
"""
import re
import sys
import zipfile
from pathlib import Path
from compact_schemas import VARIANTS


def generate(bundle: Path, output: Path):
    data = bundle / 'data'
    output.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(output, 'w', zipfile.ZIP_DEFLATED) as archive:
        for file in sorted(data.rglob('*')):
            if not file.is_file():
                continue
            name = file.relative_to(data).as_posix()
            if name.startswith(('cn_dicts/', 'en_dicts/')) or name.endswith('.dict.yaml'):
                continue
            if name.endswith('.schema.yaml') and name[:-12] not in VARIANTS:
                continue
            content = file.read_bytes()
            if name == 'default.yaml':
                content = re.sub(r'(?m)^schema_list:\n(?:[ \t]+[^\n]*\n|\n)*',
                    'schema_list:\n' + ''.join('  - schema: ' + s + '\n' for s in VARIANTS) + '\n',
                    content.decode(), count=1).encode()
            archive.writestr(name, content)
        archive.writestr('lince.dict.yaml', '''---
name: lince
version: 'compact-sdk-1'
sort: by_weight
...
你	ni	100
泥	ni	80
好	hao	100
你好	ni hao	10000
清	qing	100
情	qing	80
冰	bing	100
白	bai	100
哦	o	100
女	nv	100
绿	lv	100
西	xi	100
安	an	100
西安	xi an	1000
''')


if __name__ == '__main__':
    generate(Path(sys.argv[1]), Path(sys.argv[2]))

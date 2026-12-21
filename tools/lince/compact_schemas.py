#!/usr/bin/env python3
"""Android compact schemas; dictionaries and double-pinyin algebra stay upstream.

Inspired by CyIME's uppercase merged/lowercase exact 14-key convention.  The
schemas use standard librime components, not CyIME's t9 processor or JNI.
"""
import re
from pathlib import Path

VARIANTS = {
    'lince_14': ('lince', '猞猁拼音·14键', 14),
    'lince_9': ('lince', '猞猁拼音·九键', 9),
    'double_pinyin_14': ('double_pinyin', '自然码双拼·14键', 14),
    'double_pinyin_flypy_14': ('double_pinyin_flypy', '小鹤双拼·14键', 14),
}
GROUPS = ('qw', 'er', 'ty', 'ui', 'op', 'as', 'df', 'gh', 'jk', 'zx', 'cv', 'bn')


def algebra(source: str, base: str, keys: int) -> list[str]:
    # Fail closed when upstream moves algebra out of the final speller block.
    match = re.search(r'^speller:\n(.*)\Z', source, re.M | re.S)
    if not match or re.search(r'^\w', match[1], re.M):
        raise ValueError('Cannot locate final speller block: ' + base)
    block = match[1].split('  algebra:\n', 1)
    if len(block) != 2:
        raise ValueError('Cannot locate spelling algebra: ' + base)
    # Desktop transposition correction creates unnecessary ambiguity on merged
    # keyboards. Keep full-pinyin abbreviation and u/v rules, not QWERTY typos.
    if base == 'lince' and '    ### 自动纠错' not in block[1]:
        raise ValueError('Cannot locate desktop correction boundary')
    body = block[1].split('    ### 自动纠错', 1)[0] if base == 'lince' else block[1]
    rules = re.findall(r'^    - ([^\n]+)', body, re.M)
    if not rules or (base != 'lince' and not any('xlit/' in r for r in rules)):
        raise ValueError('Unexpected source spelling algebra: ' + base)
    result = ['erase/.*[^a-z].*/'] + rules
    if keys == 9:
        # Keep the literal branch for SDK spelling tabs; only the uppercase
        # branch is encoded, so selecting a syllable never invents a fuzzy rule.
        result += [r'derive/^([a-z]+)$/\U$1/',
                   'xlit/ABCDEFGHIJKLMNOPQRSTUVWXYZ/22233344455566677778889999/']
    else:
        # Maximum pinyin syllable length is six; seven also covers the upstream
        # zero-initial spelling. Double-pinyin encodings have at most two keys.
        # Derive each position independently to allow mixed taps/exact swipes.
        for position in range(7 if base == 'lince' else 2):
            for group in GROUPS:
                result.append(f'derive/^(.{{{position}}})[{group}](.*)$/$1{group[0].upper()}$2/')
    return result


def generate(source_dir: Path) -> dict[str, bytes]:
    generated = {}
    for schema, (base, name, keys) in VARIANTS.items():
        source = (source_dir / (base + '.schema.yaml')).read_text(encoding='utf-8')
        rules = algebra(source, base, keys)
        alphabet = 'abcdefghijklmnopqrstuvwxyz' + ('23456789' if keys == 9 else 'QETUOADGJZCB')
        # The compact semicolon key is punctuation; it is not a spelling symbol.
        text = f'''# Rime schema — Android generated compact variant.
# Source: LIPiston/rime-lince; iDvel/rime-ice; rime/rime-double-pinyin.
# GPL-3.0-only and upstream notices; see bundled licenses/Credits.md.
# Android changes: dedicated processing chain and prism; compact encoding.
schema:
  schema_id: {schema}
  name: {name}
  version: "1"
  language: zh
  input_scheme: {'pinyin' if base == 'lince' else 'double_pinyin'}
  author: LIPiston, Dvel, Rime contributors
switches:
  - name: ascii_mode
    states: [中, Ａ]
  - name: ascii_punct
    states: [¥, $]
  - name: traditionalization
    states: [简, 繁]
  - name: emoji
    states: [💀, 😄]
    reset: 1
  - name: full_shape
    states: [半角, 全角]
engine:
  processors: [ascii_composer, key_binder, speller, punctuator, selector, navigator, express_editor]
  segmentors: [ascii_segmentor, abc_segmentor, punct_segmentor, fallback_segmentor]
  translators: [punct_translator, script_translator, lua_translator@*input_statistics]
  filters:
    - simplifier@emoji
    - simplifier@traditionalize
    - uniquifier
speller:
  alphabet: {alphabet}
  initials: {alphabet}
  delimiter: " '"
  algebra:
''' + ''.join('    - ' + r + '\n' for r in rules) + f'''translator:
  dictionary: lince
  prism: {schema}
  enable_word_completion: true
  spelling_hints: 8
  always_show_comments: true
  initial_quality: 1.2
emoji:
  opencc_config: emoji.json
  option_name: emoji
  tips: all
traditionalize:
  opencc_config: s2t.json
  option_name: traditionalization
  tips: none
  tags: [abc]
punctuator:
  import_preset: default
key_binder:
  import_preset: default
  bindings:
    - {{when: has_menu, accept: minus, send: Page_Up}}
    - {{when: has_menu, accept: equal, send: Page_Down}}
editor:
  bindings:
    space: confirm
    Return: commit_raw_input
    BackSpace: revert
    Escape: cancel
'''
        generated[schema + '.schema.yaml'] = text.encode('utf-8')
    return generated

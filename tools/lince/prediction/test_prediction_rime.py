#!/usr/bin/env python3
"""Run real deployed Rime with original dictionaries in disposable user directories.

No mocks. --work must be a NEW directory. --cache-user may supply previously built
dictionary binaries only. Never point --work at an active Rime directory.
"""
import argparse
import csv
import json
import re
from pathlib import Path
import shutil
import subprocess
import sys
import statistics

ROOT = Path(__file__).resolve().parents[3]
RESOURCES = Path(__file__).resolve().parent / "resources"
RIME_SOURCE = ROOT / "rime/rime-lince"
RUNTIME = ROOT / "rime/android/prediction/runtime"
SCHEMAS = {"lince": "nihao", "double_pinyin": "nihk",
           "double_pinyin_flypy": "nihc"}


class Probe:
    def __init__(self, args, user, plugin, transcript):
        self.log = (user / "probe-stderr.log").open("w")
        self.transcript = transcript
        self.process = subprocess.Popen([str(args.native / "rime_probe"), str(args.shared), str(user),
                                         str(args.lua), str(plugin)], stdin=subprocess.PIPE,
                                        stdout=subprocess.PIPE, stderr=self.log, text=True, bufsize=1)

    def send(self, command):
        self.process.stdin.write(command + "\n")
        self.process.stdin.flush()
        line = self.process.stdout.readline()
        if not line:
            raise RuntimeError(f"Rime exited: {self.process.poll()}; see {self.log.name}")
        result = json.loads(line)
        self.transcript.append({"command": command, **result})
        return result

    def close(self):
        self.process.stdin.close()
        code = self.process.wait(timeout=60)
        self.log.close()
        if code: raise RuntimeError(f"probe exit {code}")


def stage(user, bundle, prediction, cache):
    user.mkdir()
    for pattern in ("*.schema.yaml", "*.dict.yaml", "symbols*.yaml"):
        for source in RIME_SOURCE.glob(pattern): shutil.copy2(source, user / source.name)
    for name in ("default.yaml", "custom_phrase.txt"):
        shutil.copy2(RIME_SOURCE / name, user / name)
    for name in ("cn_dicts", "en_dicts", "opencc", "lua"):
        shutil.copytree(RIME_SOURCE / name, user / name)
    shutil.copytree(RUNTIME, user, dirs_exist_ok=True)
    if cache and (cache / "build").is_dir():
        (user / "build").mkdir()
        for pattern in ("*.table.bin", "*.reverse.bin", "*.prism.bin"):
            for source in (cache / "build").glob(pattern):
                shutil.copy2(source, user / "build" / source.name)
    (user / "default.custom.yaml").write_text("patch:\n  schema_list:\n" +
        "".join(f"    - schema: {schema}\n" for schema in SCHEMAS), encoding="utf-8")
    if prediction:
        shutil.copy2(bundle / "predict.db", user / "predict.db")
        (user / 'lince-prediction-resources').mkdir()
        shutil.copy2(bundle / "lince_prediction.reverse.bin", user / "lince-prediction-resources/keys.bin")
        for schema in SCHEMAS:
            (user / f"{schema}.custom.yaml").write_text("patch:\n  __include: lince_prediction:/patch\n", encoding="utf-8")


def check(result, **expected):
    for key, value in expected.items():
        assert result[key] == value, (key, value, result)


def exercise(p, prediction):
    checks = []

    def normal(code="nihao", expected="你好"):
        p.send("clear:")
        state = p.send("keys:" + code)
        assert expected in state["candidates"], state
        result = p.send("select:" + str(state["candidates"].index(expected)))
        check(result, ok=True, commit=expected)
        return result

    def start():
        state = normal()
        check(state, candidates=["学习", "朋友", "世界", "再见"])
        return state

    for schema, code in SCHEMAS.items():
        check(p.send("schema:" + schema), ok=True)
        p.send("option:emoji:0")
        p.send("option:traditionalization:0")
        if prediction: p.send("option:prediction:1")
        state = normal(code)
        check(state, candidates=["学习", "朋友", "世界", "再见"] if prediction else [])
        if prediction:
            for index, word in enumerate(["学习", "中文", "输入法", "测试"]):
                result = p.send("select:0")
                check(result, ok=True, commit=word)
                if index < 3: assert result["candidates"], result
                else: check(result, candidates=[])
            # This also distinguishes last-commit 中文 from accumulated 学习中文 → 错误.
            state = normal(code)
            check(state, candidates=["学习", "朋友", "世界", "再见"])
        checks.append(f"{schema}:normal-and-{'four-selections' if prediction else 'no-plugin'}")

    if not prediction: return checks
    p.send("schema:lince")
    p.send("option:emoji:0")
    p.send("option:prediction:1")
    p.send("clear:")
    primary = p.send("key:65473 0")  # F4, folded schema menu
    assert primary["candidates"][0] == "猞猁拼音", primary
    assert "联" in primary["candidates"][1], primary
    settings = p.send("select:1")
    assert "联想" in settings["candidates"][2], settings
    assert settings["candidates"][5] in ("💀", "😄"), settings
    assert all("持续联想" not in text and "关联优先" not in text
               for text in settings["candidates"]), settings
    p.send("key:65307 0")
    checks.append("folded-menu-settings-second-emoji-on-first-page")
    # Partial chain followed by a normal commit must reset the selection counter.
    start()
    p.send("select:0"); p.send("select:0")
    start()
    for word in ["学习", "中文", "输入法", "测试"]:
        check(p.send("select:0"), commit=word)
    check(p.send("state:"), candidates=[])
    checks.append("normal-commit-resets-counter")

    for command, expected in [("key:65288 0", {"ok": True}), # Android: first BackSpace dismisses only
                              ("key:65535 0", {"ok": False}), # Delete
                              ("key:65307 0", {"ok": True}), # Escape consumed
                              ("key:32 0", {"ok": False}),
                              ("key:65293 0", {"ok": False}),
                              ("key:49 0", {"ok": False}),
                              ("key:52 0", {"ok": False}),
                              ("key:48 0", {"ok": False})]:
        start()
        check(p.send(command), candidates=[], commit="", **expected)
        check(p.send("state:"), candidates=[])
    checks.append("backspace-delete-escape-space-return-digits-do-not-predict-commit")
    for digit, word in enumerate(["学习", "朋友", "世界", "再见"], 1):
        start()
        check(p.send("key:96 0"), ok=True, commit="", candidates=["学习", "朋友", "世界", "再见"])
        check(p.send(f"key:{48 + digit} 0"), ok=True, commit=word,
              candidates=["中文"] if digit == 1 else [])
    checks.append("grave-then-1-through-4-native-selection")
    start()
    for word in ["学习", "中文", "输入法", "测试"]:
        check(p.send("key:96 0"), ok=True, commit="")
        check(p.send("key:49 0"), ok=True, commit=word)
    check(p.send("state:"), candidates=[])
    checks.append("grave-selection-four-round-limit")
    for command in ("key:49 4", "key:52 4", # Former Ctrl bindings
                    "key:49 8", "key:52 8", # Former Alt bindings
                    "key:53 8", "key:48 8", # Alt+5 / Alt+0 out of range
                    "key:49 12", "key:49 9"): # Ctrl+Alt / Shift+Alt
        start()
        check(p.send(command), ok=False, commit="", candidates=[])
    checks.append("old-control-out-of-range-and-extra-modifiers-do-not-select")
    for command, handled in (("key:53 0", False), ("key:48 0", False),
                             ("key:65288 0", False), ("key:65307 0", True),
                             ("key:32 0", False), ("key:65293 0", False)):
        start()
        p.send("key:96 0")
        check(p.send(command), ok=handled, commit="", candidates=[])
    start()
    p.send("key:96 0")
    p.send("clear:")
    start()
    check(p.send("key:49 0"), ok=False, commit="", candidates=[])
    start()
    p.send("key:96 0")
    p.send("option:prediction:0")
    p.send("option:prediction:1")
    start()
    check(p.send("key:49 0"), ok=False, commit="", candidates=[])
    checks.append("grave-prefix-invalid-key-clear-and-toggle-reset")

    start()
    result = p.send("keys:ni")
    check(result, commit="")
    assert "学习" not in result["candidates"] and result["preedit"], result
    check(p.send("key:65288 0"), ok=True, commit="")
    result = p.send("key:65307 0")
    check(result, commit="", candidates=[])
    checks.append("new-composition-backspace-and-escape")

    start()
    result = p.send("key:44 0")
    check(result, commit="，", candidates=[])
    checks.append("punctuation-stops")
    start()
    check(p.send("select:3"), commit="再见", candidates=[])
    checks.append("no-result-clears")

    check(normal("xuexizhongwen", "学习中文"), candidates=["错误"])
    checks.append("whole-current-sentence-commit-is-query")

    start()
    check(p.send("clear:"), candidates=[], commit="")
    check(p.send("state:"), candidates=[])
    checks.append("external-clear-does-not-resurrect")
    for option in ("private_mode", "_no_learning", "ascii_mode"):
        start()
        check(p.send(f"option:{option}:1"), candidates=[], commit="")
        if option != "ascii_mode": check(normal(), candidates=[])
        p.send(f"option:{option}:0")
        check(p.send("state:"), candidates=[])
        start()
    checks.append("privacy-options-clear-and-suppress")
    start()
    check(p.send("option:prediction:0"), candidates=[])
    check(normal(), candidates=[])
    check(p.send("option:prediction:1"), candidates=[])
    start()
    checks.append("off-on-does-not-replay-history")
    p.send("clear:")
    check(p.send("state:"), candidates=[])
    fallback = normal("qilin", "麒麟")
    check(fallback, candidates=["的", "了", "呢", "吗"])
    assert fallback["comments"] == ["通用"] * 4, fallback
    p.send("clear:")
    check(p.send("state:"), candidates=[])
    check(p.send("select:0"), commit="", candidates=[], ok=False)
    checks.append("generic-fallback-labelled-and-requires-legal-han-commit")

    p.send("option:traditionalization:1")
    check(normal(), candidates=["學習", "朋友", "世界", "再見"])
    for word in ["學習", "中文", "輸入法", "測試"]:
        check(p.send("select:0"), commit=word)
    check(p.send("state:"), candidates=[])
    p.send("option:traditionalization:0")
    start()
    p.send("option:emoji:1")
    check(p.send("state:"), candidates=[])
    start()
    check(p.send("select:0"), commit="学习", candidates=["中文"])
    p.send("option:emoji:0")
    checks.append("emoji-keeps-four-chinese-predictions")
    start()
    check(p.send("schema:double_pinyin_flypy"), candidates=[], commit="")
    checks.append("traditional-query-chain-limit-and-schema-reset")
    return checks


def ordinary_inputs(p):
    """Compare actual output/handling with the base engine, including active prediction."""
    scenarios = {}
    for keys in ("hello ", "hello{Return}", "codex{Return}", "{grave}1", "nihao ", "nihao{Return}", "nihao{BackSpace}{Escape}",
                 "v1{Escape}", "cC1+2{Escape}", "uhelp{Escape}", "uvv{Escape}",
                 "123 ", "nihao,", "R12{Escape}"):
        p.send("schema:lince")
        p.send("option:emoji:0")
        p.send("option:traditionalization:0")
        p.send("option:full_shape:0")
        p.send("option:prediction:1")
        p.send("clear:")
        scenarios[keys] = p.send("keys:" + keys)
    p.send("clear:")
    p.send("option:ascii_mode:1")
    scenarios["ascii-mode-English"] = p.send("keys:hello123 ")
    p.send("option:ascii_mode:0")
    check(scenarios["hello{Return}"], commit="hello")
    check(scenarios["codex{Return}"], commit="codex")
    return scenarios


def exercise_paging(p):
    """Exercise actual switcher and normal candidate pages without toggling options."""
    checks = []
    p.send("schema:lince")
    p.send("clear:")
    p.send("option:prediction:0")
    p.send("option:full_shape:0")
    primary = p.send("key:65473 0")
    assert len(primary["candidates"]) == min(6, len(SCHEMAS) + 1), primary
    assert primary["candidates"][0] == "猞猁拼音", primary
    for next_key, previous_key in ((61, 45), (65366, 65365)):
        second = p.send(f"key:{next_key} 0")
        check(second, ok=True, commit="")
        if len(SCHEMAS) + 1 > 6:
            assert second["candidates"] != primary["candidates"], second
        else:
            check(second, candidates=primary["candidates"])
        check(p.send(f"key:{previous_key} 0"), ok=True, commit="", candidates=primary["candidates"])
    check(p.send("key:45 0"), commit="", candidates=primary["candidates"])
    checks.append("primary-menu-minus-equal-and-page-keys")

    settings = p.send("select:1")
    assert settings["candidates"][0] == "猞猁拼音", settings
    for next_key, previous_key in ((61, 45), (65366, 65365)):
        second = p.send(f"key:{next_key} 0")
        pages = settings["candidates"] + second["candidates"]
        comments = settings["comments"] + second["comments"]
        assert "半角" in pages and any("全角" in text for text in comments), second
        check(second, ok=True, commit="")
        check(p.send(f"key:{previous_key} 0"), ok=True, commit="", candidates=settings["candidates"])
    # Walk to the end, then ensure another '=' neither commits nor exits.
    for _ in range(8):
        last = p.send("key:61 0")
        check(last, ok=True, commit="", preedit="「方案选单」")
    check(p.send("key:61 0"), ok=True, commit="", candidates=last["candidates"])
    for _ in range(8):
        p.send("key:45 0")
    check(p.send("state:"), commit="", candidates=settings["candidates"])
    p.send("key:65307 0")
    checks.append("settings-menu-halfwidth-visible-and-page-boundaries-no-commit")

    # Selector has four distinct keymaps. Exercise each with ordinary candidates.
    for vertical, linear in ((0, 0), (0, 1), (1, 0), (1, 1)):
        p.send(f"option:_vertical:{vertical}")
        p.send(f"option:_linear:{linear}")
        first = p.send("keys:ni")
        assert len(first["candidates"]) == 6, first
        for next_key, previous_key in ((61, 45), (65366, 65365)):
            second = p.send(f"key:{next_key} 0")
            assert second["candidates"] != first["candidates"], second
            check(second, ok=True, commit="")
            check(p.send(f"key:{previous_key} 0"), ok=True, commit="", candidates=first["candidates"])
        check(p.send("key:45 0"), ok=True, commit="", candidates=first["candidates"])
        p.send("clear:")
    p.send("option:_vertical:0")
    p.send("option:_linear:0")
    checks.append("ordinary-candidates-four-layouts-minus-equal-and-page-keys")
    return checks


def exercise_menu_separator(p):
    """A native one-option radio item separates settings from other schemas."""
    checks = []
    label = "──── 其他方案 ────"
    for schema in SCHEMAS:
        p.send("schema:" + schema)
        p.send("clear:")
        initial = p.send("key:65473 0")
        for selection in ("api", "number", "return"):
            p.send("select:1")
            second = p.send("key:61 0")
            index = second["candidates"].index(label)
            assert index > 0 and second["candidates"][index - 1] in ("正常", "单字"), second
            assert second["comments"][index].strip() == "✓", second
            assert second["candidates"][index + 1] not in ("正常", "单字", label), second
            if selection == "api":
                result = p.send(f"select:{6 + index}")
            elif selection == "number":
                result = p.send(f"key:{49 + index} 0")
            else:
                p.send("key:65360 0")  # Home: page-down retains the previous row offset.
                for _ in range(6 + index):
                    p.send("key:65364 0")  # Down
                result = p.send("key:65293 0")
            check(result, ok=True, commit="", candidates=[], preedit="")
            # Same schema and switch summary after each selection, including
            # prediction, Emoji, full_shape and the single-character option.
            check(p.send("key:65473 0"), commit="", candidates=initial["candidates"])
        p.send("key:65307 0")
        checks.append(f"{schema}:separator-after-single-char-selection-does-not-change-schema-or-settings")
    return checks


def statistics_privacy_observation(p):
    # Record the existing statistics module's boundary instead of claiming the
    # prediction switch disables all persistence in the entire scheme.
    p.send("schema:lince")
    p.send("option:emoji:0")
    p.send("option:prediction:1")

    def count():
        p.send("clear:")
        state = p.send("keys:uvv")
        value = re.search(r"字数 (\d+)", state["candidates"][0])
        assert value, state
        p.send("clear:")
        return int(value.group(1))

    observations = {}
    for option in ("private_mode", "_no_learning"):
        before = count()
        p.send(f"option:{option}:1")
        state = p.send("keys:nihao")
        state = p.send("select:" + str(state["candidates"].index("你好")))
        check(state, commit="你好", candidates=[])
        after = count()
        p.send(f"option:{option}:0")
        observations[option] = {"prediction_suppressed": True, "existing_statistics_character_delta": after - before}
    return observations


def exercise_public(p):
    p.send("schema:lince")
    p.send("option:emoji:0")
    p.send("option:traditionalization:0")
    p.send("option:prediction:0")
    check(p.send("state:"), candidates=[])
    p.send("option:prediction:1")
    timings = []

    def commit(code, word):
        p.send("clear:")
        state = p.send("keys:" + code)
        assert word in state["candidates"], state
        state = p.send("select:" + str(state["candidates"].index(word)))
        check(state, commit=word)
        timings.append(state["elapsed_us"])
        return state

    state = commit("jintianxiaban", "今天下班")
    check(state, candidates=["回家", "了", "路上", "一起吃饭"])
    assert state["comments"] == ["词尾"] * 4 and state["lince_prediction_source"] == "suffix", state
    state = commit("qilin", "麒麟")
    check(state, candidates=["的", "了", "呢", "吗"])
    assert state["comments"] == ["通用"] * 4 and state["lince_prediction_source"] == "generic", state
    state = p.send("select:0")
    check(state, commit="的", candidates=["时候", "话", "人", "东西"])
    state = commit("nihao", "你好")
    check(state, candidates=["呀", "啊", "请问", "吗"])
    p.send("clear:")
    check(p.send("state:"), candidates=[])
    p.send("option:prediction:0")
    state = commit("qilin", "麒麟")
    check(state, candidates=[])
    state = p.send("key:44 0")
    check(state, commit="，", candidates=[])
    return {"checks": ["default-off", "exact", "reviewed-suffix", "labelled-generic-once",
                       "total-switch-suppresses-generic", "clear", "punctuation"],
            "commands": len(p.transcript),
            "commit_to_visible_us": {"samples": timings,
                "p50": statistics.median(timings), "max": max(timings)},
            "note": "probe wall timing; not a UI frame-time or device benchmark"}


def native_diagnostics(args, cache):
    observations = {}
    for mode in ("official", "fork"):
        user = args.work / ("native-" + mode)
        stage(user, args.bundle, True, cache)
        (user / "lince.custom.yaml").write_text('''patch:
  "switches/+":
    - name: prediction
      reset: 1
  "engine/processors/@before 0": predictor
  "engine/translators/@before 0": predict_translator
  predictor:
    db: predict.db
    legacy_mode: true
    max_candidates: 4
    max_iterations: 5
''')
        # Deliberately uncapped ORIGINAL functional fixture to measure the native
        # fork's candidate-limit behaviour. It is never shipped as the bundle.
        with (RESOURCES / "fixture.tsv").open() as stream:
            rows = list(csv.DictReader(stream, delimiter="\t"))
        text = "".join(f"{r['context']}\t{r['candidate']}\t{r['weight']}\n" for r in rows)
        subprocess.run([str(args.native / "native_tool"), "build", str(user / "predict.db")],
                       input=text, text=True, check=True, capture_output=True)
        transcript = []
        p = Probe(args, user, args.native / f"librime-predict-{mode}.so", transcript)
        try:
            p.send("schema:lince")
            p.send("option:emoji:0")
            p.send("option:prediction:1")

            def seed():
                p.send("key:65307 0")
                p.send("keys:nihao")
                return p.send("select:0")

            count = len(seed()["candidates"])
            backspace = p.send("key:65288 0")
            seed()
            digit = p.send("key:49 0")
            seed()
            p.send("option:private_mode:1")
            private = p.send("state:")
            p.send("option:private_mode:0")
            seed()
            p.send("select:0"); p.send("select:0")
            p.send("keys:nihao")
            state = p.send("select:0")
            following = []
            while state["candidates"] and len(following) < 6:
                state = p.send("select:0")
                following.append(state["commit"])
            observations[mode] = {"native_candidate_count_with_limit_4": count,
                                  "backspace_consumed": backspace["ok"],
                                  "digit_1_commit": digit["commit"],
                                  "private_mode_kept_menu": bool(private["candidates"]),
                                  "selections_after_partial_chain_and_new_commit": following}
        finally:
            p.close()
            (user / "transcript.json").write_text(json.dumps(transcript, ensure_ascii=False, indent=2) + "\n")
    return observations


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--native", type=Path, required=True)
    parser.add_argument("--bundle", type=Path, required=True)
    parser.add_argument("--public-bundle", type=Path)
    parser.add_argument("--cache-user", type=Path)
    parser.add_argument("--shared", type=Path, default=Path("/usr/share/rime-data"))
    parser.add_argument("--lua", type=Path, default=Path("/usr/lib/rime-plugins/librime-lua.so"))
    args = parser.parse_args()
    args.work = args.work.resolve()
    args.bundle = args.bundle.resolve()
    if args.public_bundle: args.public_bundle = args.public_bundle.resolve()
    args.work.mkdir(parents=True, exist_ok=False)
    report = {"kind": "real-rime-functional-integration", "device_acceptance": False, "modes": {}}
    cache = args.cache_user
    baseline = None
    try:
        for mode in ("base", "official", "fork"):
            print(f"Deploying {mode}…", flush=True)
            user = args.work / mode
            stage(user, args.bundle, mode != "base", cache)
            plugin = "none" if mode == "base" else args.native / f"librime-predict-{mode}.so"
            transcript = []
            p = Probe(args, user, plugin, transcript)
            try:
                checks = exercise(p, mode != "base")
                checks += exercise_paging(p)
                checks += exercise_menu_separator(p)
                ordinary = ordinary_inputs(p)
                # Successful normal Chinese commit may add a prediction menu. Compare
                # committed output and handled result; menus are tested separately.
                comparable = {key: {field: state[field] for field in ("ok", "commit", "preedit")}
                              for key, state in ordinary.items()}
                if mode == "base": baseline = comparable
                else: assert comparable == baseline, (mode, comparable, baseline)
                checks.append("ordinary-english-pinyin-raw-symbols-calculator-help-statistics-match-base")
                privacy_scope = statistics_privacy_observation(p) if mode != "base" else {}
            finally:
                p.close()
                (user / "transcript.json").write_text(json.dumps(transcript, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
            # Lua notifier exceptions are otherwise swallowed by librime-lua.
            logs = "\n".join(f.read_text(errors="replace") for f in user.glob("*.ERROR.log"))
            assert not logs.strip(), logs[-4000:]
            assert not list(user.glob("predict.userdb*")), "unexpected personal prediction database"
            report["modes"][mode] = {"checks": checks, "commands": len(transcript), "passed": True,
                                      "privacy_scope_observation": privacy_scope}
            print(f"PASS {mode}: {len(checks)} checks, {len(transcript)} commands", flush=True)
            cache = user
        report["native_without_adapter"] = native_diagnostics(args, cache)
        if args.public_bundle:
            report["public_bundle_modes"] = {}
            for mode in ("official", "fork"):
                user = args.work / ("public-" + mode)
                stage(user, args.public_bundle, True, cache)
                transcript = []
                plugin = args.native / f"librime-predict-{mode}.so"
                p = Probe(args, user, plugin, transcript)
                try:
                    observation = exercise_public(p)
                finally:
                    p.close()
                    (user / "transcript.json").write_text(
                        json.dumps(transcript, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
                logs = "\n".join(f.read_text(errors="replace") for f in user.glob("*.ERROR.log"))
                assert not logs.strip(), logs[-4000:]
                assert not list(user.glob("predict.userdb*"))
                report["public_bundle_modes"][mode] = observation
    except Exception as error:
        report["failure"] = repr(error)
        raise
    finally:
        try:
            (args.work / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        except OSError:
            pass  # preserve the original test failure if a disposable volume is full


if __name__ == "__main__":
    main()

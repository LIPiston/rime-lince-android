#!/usr/bin/env python3
"""Deterministic static prediction import, audit, native build and independent evaluation.

Only Python's standard library is needed. No network access or corpus downloads.
"""
import argparse
import csv
import hashlib
import json
import math
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[3]
RESOURCES = Path(__file__).resolve().parent / "resources"


def sha(path):
    with Path(path).open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def write_json(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, sort_keys=True, indent=2) + "\n", encoding="utf-8")


def han(text):
    return 1 <= len(text) <= 16 and all(
        0x3400 <= ord(c) <= 0x4DBF or 0x4E00 <= ord(c) <= 0x9FFF or
        0x20000 <= ord(c) <= 0x323AF for c in text)


def read_rows(path, sources, top_k):
    by_pair = {}
    count = 0
    with path.open(encoding="utf-8", newline="") as stream:
        reader = csv.DictReader(stream, delimiter="\t")
        if reader.fieldnames != ["context", "candidate", "weight", "source"]:
            raise ValueError("TSV header must be context/candidate/weight/source")
        for line, row in enumerate(reader, 2):
            count += 1
            if None in row or None in row.values():
                raise ValueError(f"{path.name}:{line}: wrong column count")
            context, candidate, weight, source = (row[k] for k in reader.fieldnames)
            if not han(context) or not han(candidate):
                raise ValueError(f"{path.name}:{line}: only 1..16 Han characters allowed")
            value = float(weight)
            if not math.isfinite(value) or not 0 < value <= 1_000_000:
                raise ValueError(f"{path.name}:{line}: weight must be finite, positive and <= 1000000")
            if source not in sources:
                raise ValueError(f"{path.name}:{line}: undeclared source {source!r}")
            key = (context, candidate)
            # A repeated source does not boost a candidate; preserve every provenance ID.
            if key not in by_pair:
                by_pair[key] = [value, set()]
            by_pair[key][0] = max(by_pair[key][0], value)
            by_pair[key][1].add(source)
    grouped = {}
    for (context, candidate), (weight, origins) in sorted(by_pair.items()):
        grouped.setdefault(context, []).append({"candidate": candidate, "weight": weight,
                                               "sources": sorted(origins)})
    for context, entries in grouped.items():
        grouped[context] = sorted(entries, key=lambda e: (-e["weight"], e["candidate"]))[:top_k]
    if not grouped:
        raise ValueError("empty prediction data")
    return grouped, {"input_rows": count, "unique_pairs": len(by_pair),
                     "contexts": len(grouped), "candidates": sum(map(len, grouped.values()))}


def native_input(grouped):
    return "".join(f"{key}\t{e['candidate']}\t{e['weight']:.17g}\n"
                   for key, entries in grouped.items() for e in entries)


def coverage(grouped, dictionary_paths):
    targets = set(grouped) | {e["candidate"] for entries in grouped.values() for e in entries}
    found = set()
    for path in dictionary_paths:
        # Read only; never parse or rewrite a whole dictionary in memory.
        with path.open(encoding="utf-8") as stream:
            for line in stream:
                word, sep, _ = line.partition("\t")
                if sep and word in targets:
                    found.add(word)
    return {"checked": bool(dictionary_paths), "target_words": len(targets),
            "covered": len(found), "missing": sorted(targets - found) if dictionary_paths else [],
            "dictionaries": [{"file": p.name, "sha256": sha(p)} for p in dictionary_paths]}


def build(args):
    registry = json.loads(args.sources.read_text(encoding="utf-8"))
    sources = registry["sources"]
    for key, source in sources.items():
        if any(not source.get(k) for k in ("title", "author", "license", "origin", "purpose")):
            raise ValueError(f"incomplete provenance: {key}")
    grouped, counts = read_rows(args.input, sources, args.top_k)
    used = sorted({s for entries in grouped.values() for e in entries for s in e["sources"]})
    dictionary_paths = sorted(args.dictionary)
    audit = coverage(grouped, dictionary_paths)
    # Never overwrite an existing bundle; a failed native build leaves no published bundle.
    output = args.output
    if output.exists():
        raise ValueError(f"output already exists: {output}")
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".prediction-", dir=output.parent) as temporary:
        args.output = Path(temporary)
        build_bundle(args, registry, grouped, counts, used, audit)
        args.output.rename(output)


def build_bundle(args, registry, grouped, counts, used, audit):
    sources = registry["sources"]
    suffixes = set((RESOURCES / "suffixes.txt").read_text().split())
    # Explicit, labelled generic suggestions. '$' is never accepted from TSV.
    if args.generic:
        sources.setdefault("lince-generic-v1", {
            "title": "猞猁原创通用低相关兜底", "author": "LIPiston / rime-lince contributors",
            "license": "GPL-3.0-only", "origin": "tools/lince/prediction/prediction.py",
            "purpose": "labelled-generic-fallback"})
        grouped["$"] = [{"candidate": word, "weight": 4 - i, "sources": ["lince-generic-v1"]}
                        for i, word in enumerate(["的", "了", "呢", "吗"])]
        grouped = dict(sorted(grouped.items()))
    text = native_input(grouped)
    (args.output / "predict.tsv").write_text(text, encoding="utf-8")
    write_json(args.output / "entries.json", grouped)
    write_json(args.output / "coverage.json", audit)
    tool = args.native_tool.resolve()
    database = args.output / "predict.db"
    subprocess.run([str(tool), "build", str(database)], input=text, text=True, check=True)
    result = subprocess.run([str(tool), "verify", str(database)], input=text, text=True,
                            stdout=subprocess.PIPE, check=True)
    expected = "".join(f"{k}\t{e['candidate']}\n" for k, es in grouped.items() for e in es)
    if result.stdout != expected:
        raise ValueError("native full-key roundtrip differs")
    index = args.output / "lince_prediction.reverse.bin"
    index_text = "".join(f"{key}\t{'s' if key in suffixes else 'e'}\n" for key in grouped)
    subprocess.run([str(tool), "index-build", str(index)], input=index_text, text=True, check=True)
    subprocess.run([str(tool), "index-verify", str(index)], input=index_text, text=True, check=True)
    if database.stat().st_size + index.stat().st_size > 8 * 1024 * 1024:
        raise ValueError("combined static indexes exceed 8 MiB prototype budget")
    used = sorted({s for entries in grouped.values() for e in entries for s in e["sources"]})
    files = ["predict.tsv", "entries.json", "coverage.json", "predict.db", "lince_prediction.reverse.bin"]
    manifest = {"format": 1, "kind": "rime-static-prediction", "db_format": "Rime::Predict/1.0",
                "status": "functional-fixture" if any(sources[s]["purpose"] == "functional-fixture" for s in used) else "experimental",
                "query_contract": "last-commit-exact-reviewed-suffix-generic-v2", "counts": counts,
                "parameters": {"top_k": args.top_k, "max_characters": 16, "deduplicate": "max-weight",
                               "generic": args.generic, "generic_source": "LIPiston original functional suggestions",
                               "suffix_allowlist_sha256": sha(RESOURCES / "suffixes.txt")},
                "input_sha256": sha(args.input), "source_registry_sha256": sha(args.sources),
                "sources": {s: sources[s] for s in used}, "builder_sha256": sha(Path(__file__)),
                "librime_runtime": subprocess.check_output([str(tool), "version"], text=True).strip(),
                "tool_provenance": json.loads((tool.parent / "sources.json").read_text(encoding="utf-8")),
                "native_tool_sha256": sha(tool), "native_roundtrip": "all-input-keys-and-candidates",
                "files": {name: {"bytes": (args.output / name).stat().st_size,
                                  "sha256": sha(args.output / name)} for name in files}}
    write_json(args.output / "manifest.json", manifest)
    print(json.dumps({"status": manifest["status"], **counts, "db_bytes": database.stat().st_size}, ensure_ascii=False))


def verify(args):
    manifest = json.loads((args.bundle / "manifest.json").read_text(encoding="utf-8"))
    for name in manifest["files"]:
        if Path(name).name != name:
            raise ValueError("manifest contains a non-basename path")
        expected = manifest["files"][name]
        path = args.bundle / name
        if path.stat().st_size != expected["bytes"] or sha(path) != expected["sha256"]:
            raise ValueError(f"bundle mismatch: {name}")
    print("bundle hashes OK (trust the manifest source before native loading)")


def evaluate(args):
    verify(argparse.Namespace(bundle=args.bundle))
    grouped = json.loads((args.bundle / "entries.json").read_text(encoding="utf-8"))
    seen, hits, disjoint_hits, empty, overlap, overlap_cases = set(), {1: 0, 3: 0, 4: 0}, {1: 0, 3: 0, 4: 0}, 0, 0, 0
    # JSONL: {id, context, acceptable: [word, ...]}; never bundled with training data.
    for line in args.cases.read_text(encoding="utf-8").splitlines():
        case = json.loads(line)
        if (not isinstance(case, dict) or not isinstance(case.get("id"), str) or not case["id"]
                or case["id"] in seen or not isinstance(case.get("context"), str)
                or not han(case["context"]) or not isinstance(case.get("acceptable"), list)
                or not case["acceptable"]
                or any(not isinstance(word, str) or not han(word) for word in case["acceptable"])):
            raise ValueError("evaluation requires unique nonempty string IDs, Han context and a nonempty Han word list")
        seen.add(case["id"])
        candidates = [e["candidate"] for e in grouped.get(case["context"], [])]
        acceptable = set(case["acceptable"])
        empty += not candidates
        overlap_words = set(candidates) & acceptable
        leaked = bool(overlap_words)
        overlap += len(overlap_words)
        overlap_cases += leaked
        for k in hits:
            hits[k] += bool(set(candidates[:k]) & acceptable)
            disjoint_hits[k] += (not leaked) and bool(set(candidates[:k]) & acceptable)
    if not seen:
        raise ValueError("empty evaluation")
    write_json(args.output, {"format": 1, "cases_sha256": sha(args.cases),
                            "manifest_sha256": sha(args.bundle / "manifest.json"), "cases": len(seen),
                            "top_k_hits": hits, "top_k_hits_excluding_any_known_pair_overlap": disjoint_hits,
                            "overlapping_evaluation_cases": overlap_cases,
                            "no_result": empty, "covered_contexts": len(seen) - empty,
                            "known_acceptable_pairs": overlap,
                            "note": "Offline labelled evaluation only; overlap is reported, not proof of independence or adoption."})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    p = commands.add_parser("build")
    p.add_argument("--input", type=Path, required=True)
    p.add_argument("--sources", type=Path, required=True)
    p.add_argument("--output", type=Path, required=True)
    p.add_argument("--native-tool", type=Path, required=True)
    p.add_argument("--top-k", type=int, choices=range(1, 5), default=4)
    p.add_argument("--generic", action="store_true", help="include explicitly labelled generic fallback")
    p.add_argument("--dictionary", type=Path, action="append", default=[])
    p.set_defaults(run=build)
    p = commands.add_parser("verify")
    p.add_argument("bundle", type=Path)
    p.set_defaults(run=verify)
    p = commands.add_parser("evaluate")
    p.add_argument("--bundle", type=Path, required=True)
    p.add_argument("--cases", type=Path, required=True)
    p.add_argument("--output", type=Path, required=True)
    p.set_defaults(run=evaluate)
    args = parser.parse_args()
    try:
        args.run(args)
    except (ValueError, OSError, KeyError, subprocess.CalledProcessError) as e:
        parser.exit(1, f"prediction: {e}\n")


if __name__ == "__main__":
    main()

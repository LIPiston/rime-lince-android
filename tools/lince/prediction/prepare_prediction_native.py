#!/usr/bin/env python3
"""Build Linux host test tools in an explicit scratch directory; never install them.

Requires librime 1.18.0, C++17, boost/leveldb/marisa headers and system linker deps.
Downloads only fixed BSD source archives (about 4 MiB), not language data or models.
"""
import argparse
import hashlib
import io
import json
from pathlib import Path
import subprocess
import tarfile
import urllib.request

ROOT = Path(__file__).resolve().parents[3]
RESOURCES = Path(__file__).resolve().parent / "resources"
ARCHIVES = {
    "librime": ("rime/librime", "1.18.0", "5768b3ac14b9b033891771d48d78fdb399860672cb864a937c5a1050068ab72c"),
    "official": ("rime/librime-predict", "920bd41ebf6f9bf6855d14fbe80212e54e749791", "38b2f32254e1a35ac04dba376bc8999915c8fbdb35be489bffdf09079983400c"),
    "fork": ("fxliang/librime-predict-leveldb", "0c30981a7c178e62a94e02d611e866db66951bfe", "7f957dbd8182aa465b3b54154f88aefc41646ce4f08e198f2edd98e38f0ef951"),
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--work", type=Path, required=True)
    args = parser.parse_args()
    version = subprocess.check_output(["pkg-config", "--modversion", "rime"], text=True).strip()
    if version != "1.18.0":
        raise SystemExit(f"this pinned host harness requires librime 1.18.0; found {version}")
    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    for name, (repo, rev, digest) in ARCHIVES.items():
        archive = work / f"{name}.tar.gz"
        if not archive.exists():
            archive.write_bytes(urllib.request.urlopen(f"https://codeload.github.com/{repo}/tar.gz/{rev}", timeout=90).read())
        if hashlib.sha256(archive.read_bytes()).hexdigest() != digest:
            raise SystemExit(f"source archive hash mismatch: {archive}")
        dest = work / name
        if not dest.exists():
            dest.mkdir()
            with tarfile.open(fileobj=io.BytesIO(archive.read_bytes())) as tar:
                for member in tar.getmembers():
                    parts = Path(member.name).parts[1:]
                    if not parts: continue
                    member.name = str(Path(*parts))
                    tar.extract(member, dest, filter="data")
        # An old/edited scratch checkout must not silently masquerade as pinned code.
        with tarfile.open(fileobj=io.BytesIO(archive.read_bytes())) as tar:
            expected_files = set()
            for member in tar.getmembers():
                if not member.isfile(): continue
                relative = Path(*Path(member.name).parts[1:])
                expected_files.add(relative)
                if (dest / relative).read_bytes() != tar.extractfile(member).read():
                    raise SystemExit(f"extracted source differs from pinned archive: {dest / relative}")
            actual_files = {p.relative_to(dest) for p in dest.rglob("*") if p.is_file() or p.is_symlink()}
            if actual_files != expected_files:
                raise SystemExit(f"unexpected files in pinned source directory: {dest}")
    generated = work / "generated/rime"
    generated.mkdir(parents=True, exist_ok=True)
    (generated / "build_config.h").write_text("#pragma once\n")
    core = work / "librime"
    flags = ["g++", "-std=c++17", "-O2", f"-I{work / 'generated'}", f"-I{core / 'src'}", f"-I{core / 'include'}"]
    subprocess.run(flags + [f"-I{work / 'official/src'}", str(RESOURCES / "native_tool.cc"),
                           str(work / "official/src/predict_db.cc"), "-lrime", "-lmarisa", "-o", str(work / "native_tool")], check=True)
    for name in ("official", "fork"):
        files = sorted(str(p) for p in (work / name / "src").glob("*.cc") if p.name != "predict_data_tool.cc")
        subprocess.run(flags + ["-fPIC", "-shared", f"-I{work / name / 'src'}"] + files +
                       ["-lrime", "-lleveldb", "-pthread", "-o", str(work / f"librime-predict-{name}.so")], check=True)
    subprocess.run(["g++", "-std=c++17", "-O2", str(RESOURCES / "rime_probe.cc"),
                    "-lrime", "-ldl", "-o", str(work / "rime_probe")], check=True)
    provenance = {"archives": ARCHIVES,
                  "librime_runtime": subprocess.check_output([str(work / "native_tool"), "version"], text=True).strip(),
                  "compiler": subprocess.check_output(["g++", "--version"], text=True).splitlines()[0],
                  "flags": ["-std=c++17", "-O2", "RIME_ENABLE_LOGGING=undefined"],
                  "native_tool_source_sha256": hashlib.sha256((RESOURCES / "native_tool.cc").read_bytes()).hexdigest()}
    (work / "sources.json").write_text(json.dumps(provenance, indent=2) + "\n")
    print(work)


if __name__ == "__main__":
    main()

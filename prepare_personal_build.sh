#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"

# Fixed submodules supply shared presets and Lince resources. Engine artifacts are
# downloaded from the pinned librime SDK release with checksum verification.
if [[ -d .git || -f .git ]]; then
    git submodule update --init --depth 1 native/rime-prelude rime/rime-lince
elif [[ -f SOURCE_ARCHIVE.json ]]; then
    python3 tools/lince/source_archive.py verify
else
    echo "缺少 Git checkout 或展开后的 SOURCE_ARCHIVE.json" >&2
    exit 1
fi
# Local Debug builds intentionally use the checked-in Gitlink baseline. Only
# CI/release snapshot selection should require the upstream main branch to match.
python3 tools/lince/check_source.py
./gradlew prepareRimeSdk

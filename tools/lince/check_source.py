#!/usr/bin/env python3
"""Always-run Gradle provenance guard; no copying or network access."""
import sys
from pathlib import Path
from bundle import provenance, encoded
_, commit, dirty = provenance('--release' in sys.argv)
if '--stamp' in sys.argv:
    path = Path(sys.argv[sys.argv.index('--stamp') + 1])
    content = encoded(dict(commit=commit, dirty=dirty))
    path.parent.mkdir(parents=True, exist_ok=True)
    if not path.exists() or path.read_bytes() != content:
        path.write_bytes(content)

"""Fetch the pinned meow-rs fork source and check it against the Root module.

Fails when the fork archive does not match SOURCE_SHA256 or when a file the fork
shares with the module (the protection policy parser) has drifted. Leaves the
source in build/meow-source for the host tests that read fork files.
"""

from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from build_rust_core import COMMIT, REPOSITORY, source_tree  # noqa: E402


if __name__ == "__main__":
    source_tree()
    print(f"{REPOSITORY}@{COMMIT[:12]}: source verified, shared files in sync")

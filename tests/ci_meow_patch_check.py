"""Apply the Android patches to the pinned meow-rs source without building it.

Fails when an upstream anchor is missing, duplicated or out of order, or when an
overlay file collides with upstream. Used by CI; safe to run locally.
"""

from pathlib import Path
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

from build import DOWNLOADS, download  # noqa: E402
from build_core import extract_source  # noqa: E402
from build_rust_core import COMMIT, SOURCE_SHA256  # noqa: E402
from meow_patches import apply  # noqa: E402


def main():
    DOWNLOADS.mkdir(parents=True, exist_ok=True)
    archive = download(f"meow-{COMMIT}.tar.gz", f"https://codeload.github.com/meow-rs/meow-rs/tar.gz/{COMMIT}",
                       SOURCE_SHA256)
    with tempfile.TemporaryDirectory() as temporary:
        source = Path(temporary).resolve()
        extract_source(archive, source, f"meow-rs-{COMMIT}/")
        apply(source)
    print(f"meow-rs {COMMIT[:12]}: Android patches apply cleanly")


if __name__ == "__main__":
    main()

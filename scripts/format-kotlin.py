#!/usr/bin/env python3
"""Format the Android client's Kotlin with ktfmt (kotlinlang style, 100 columns).

Usage: scripts/format-kotlin.py [--check]

ktfmt is one self-contained jar. It is downloaded once from Maven Central, verified against the
pinned checksum and cached, so the Gradle build keeps working offline and gains no plugin.
Set KTFMT_JAR to use a local copy instead.
"""

from __future__ import annotations

import argparse
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
SOURCES = ROOT / "client/android-xr/app/src"
VERSION = "0.64"
SHA256 = "5b3d5286fd2defcc7dc8e28c21ddf156cc6b2d8682bdcd929ce4333e7a6201f2"
URL = (
    "https://repo1.maven.org/maven2/com/facebook/ktfmt/"
    f"{VERSION}/ktfmt-{VERSION}-with-dependencies.jar"
)
STUDIO_JAVA = Path("/opt/android-studio/jbr/bin/java")


def formatter_jar() -> Path:
    if override := os.environ.get("KTFMT_JAR"):
        return Path(override)
    cache = Path(os.environ.get("XDG_CACHE_HOME", Path.home() / ".cache"))
    jar = cache / f"floatdesk/ktfmt-{VERSION}.jar"
    if not jar.exists():
        jar.parent.mkdir(parents=True, exist_ok=True)
        with urllib.request.urlopen(URL, timeout=60) as response:
            data = response.read()
        if hashlib.sha256(data).hexdigest() != SHA256:
            raise SystemExit(f"Checksum mismatch for {URL}")
        partial = jar.with_suffix(".partial")
        partial.write_bytes(data)
        partial.replace(jar)
    return jar


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument(
        "--check", action="store_true", help="Report unformatted files, change nothing"
    )
    args = parser.parse_args()
    java = str(STUDIO_JAVA) if STUDIO_JAVA.exists() else shutil.which("java")
    if java is None:
        raise SystemExit("Java was not found; install a JDK or Android Studio")
    files = sorted(map(str, SOURCES.rglob("*.kt")))
    mode = ["--dry-run", "--set-exit-if-changed"] if args.check else []
    command = [java, "-jar", str(formatter_jar()), "--kotlinlang-style", "--quiet"]
    return subprocess.run([*command, *mode, *files]).returncode


if __name__ == "__main__":
    raise SystemExit(main())

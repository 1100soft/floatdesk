#!/usr/bin/env python3
"""Static integration guards for Android-native paths outside the JVM behavior harness."""

from pathlib import Path
import re

ROOT = (
    Path(__file__).resolve().parents[1]
    / "client/android-xr/app/src/main/java/dev/floatdesk/client"
)


def android_refuses(pattern):
    """Whether a regular expression has a loose bracket or brace.

    Android's engine refuses to compile it, while the JVM of the other checks takes it literally.
    """
    rest = re.sub(r"\\.", "x", pattern)
    rest = re.sub(r"\[[^\]]*\]", "x", rest)
    rest = re.sub(r"(?<!^)\{\d+(,\d*)?\}", "", rest)
    return bool(re.search(r"[\[\]{}]", rest))


def main():
    literal = re.compile(r'\bRegex\(\s*"((?:[^"\\]|\\.)*)"')
    for path in sorted(ROOT.rglob("*.kt")):
        for text in literal.findall(path.read_text()):
            pattern = re.sub(r"\\(.)", r"\1", text)
            if android_refuses(pattern):
                raise SystemExit(f"{path.name}: Android refuses the pattern {pattern}")

    # Native canvas replacement must remain under the surface owner and transaction gate.
    for path in sorted((ROOT / "pane").glob("*.kt")):
        if re.search(r"\bentity\s*\.\s*shape\s*=", path.read_text()):
            raise SystemExit(f"{path.name} directly mutates the native video shape")

    # A joint newly used by any native consumer must be included in the scalar snapshot.
    snapshot = ROOT / "tracking/HandJointSnapshot.kt"
    joint_pattern = r"HandJointType\.([A-Z_]+)"
    required = {
        joint
        for path in ROOT.rglob("*.kt")
        if path != snapshot
        for joint in re.findall(joint_pattern, path.read_text())
    }
    selected = set(re.findall(joint_pattern, snapshot.read_text()))
    missing = required - selected
    if missing:
        raise SystemExit(
            f"HandJointSnapshot is missing required joints: {', '.join(sorted(missing))}"
        )

    # A second activity of the running app cannot open the ports that the first one holds.
    manifest = (ROOT.parents[3] / "AndroidManifest.xml").read_text()
    if 'android:launchMode="singleTask"' not in manifest:
        raise SystemExit("MainActivity can be started twice")
    print("PASS patterns, native video ownership, hand-joint coverage, single activity")


if __name__ == "__main__":
    main()

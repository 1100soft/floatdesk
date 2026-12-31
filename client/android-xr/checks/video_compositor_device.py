#!/usr/bin/env python3
"""Compile the Java smokes against the debug app and run them on the headset, off screen.

With `--compile-only` it needs neither a headset nor ffmpeg. It then checks only that the smokes still
fit the app that was built last, including the names they look up by reflection.
"""

import argparse
import base64
import os
from pathlib import Path
import re
import shlex
import subprocess
import tempfile

CHECKS = Path(__file__).resolve().parent
CLASSES = (
    CHECKS.parent
    / "app/build/intermediates/compile_app_classes_jar/debug/bundleDebugClassesToCompileJar/classes.jar"
)
SDK = Path(os.environ.get("ANDROID_HOME", str(Path.home() / "Android/Sdk")))
REMOTE_DEX = "/data/local/tmp/floatdesk-compositor-smoke.dex"
REMOTE_PATTERN = "/data/local/tmp/floatdesk-detail-pattern.h264"


def java_tools() -> Path:
    """Return the bin directory of a JDK that can compile for Java 17."""
    for home in [os.environ.get("JAVA_HOME", ""), "/opt/android-studio/jbr"]:
        javac = Path(home) / "bin/javac"
        if not javac.is_file():
            continue
        version = subprocess.check_output(
            [str(javac), "-version"], stderr=subprocess.STDOUT, text=True
        )
        major = re.search(r"javac (\d+)", version)
        if major and int(major.group(1)) >= 17:
            return javac.parent
    raise SystemExit("Set JAVA_HOME to a JDK version 17 or newer")


def kotlin_stdlib() -> Path:
    caches = [
        Path(os.environ.get("GRADLE_USER_HOME", str(Path.home() / ".gradle"))),
        Path.home() / ".gradle",
    ]
    for cache in caches:
        for jar in cache.glob(
            "wrapper/dists/gradle-*/*/gradle-*/lib/kotlin-stdlib-*.jar"
        ):
            return jar
    raise SystemExit("Build once first, or set GRADLE_USER_HOME to the Gradle cache")


def encode(source: list[str], *options: str, data: bytes | None = None) -> bytes:
    """Return one H.264 frame of an ffmpeg input."""
    return subprocess.check_output(
        ["ffmpeg", "-v", "error", *source, "-frames:v", "1", "-c:v", "libx264"]
        + ["-pix_fmt", "yuv420p", "-threads", "2", *options]
        + ["-tune", "zerolatency", "-f", "h264", "pipe:1"],
        input=data,
    )


def red_frame(size: str) -> bytes:
    return encode(["-f", "lavfi", "-i", f"color=red:size={size}"])


def detail_pattern() -> bytes:
    """Return a frame with single-pixel columns, which only full resolution keeps."""
    pixels = (bytes([255, 255, 255, 255, 0, 0, 0, 255]) * 1024) * 1024 + bytes(
        [80, 80, 80, 255]
    ) * (2048 * 512)
    raw = ["-f", "rawvideo", "-pixel_format", "bgra", "-video_size", "2048x1536"]
    return encode(
        [*raw, "-i", "pipe:0"], "-preset", "ultrafast", "-crf", "10", data=pixels
    )


def striped_window() -> bytes:
    """Return a frame of 208 by 128 pixels with a window of 200 by 101 whose rows alternate."""
    white, black = (bytes([v]) * 200 + bytes(8) for v in (255, 0))
    rows = (white + black) * 50 + white + bytes(208 * 27)
    raw = ["-f", "rawvideo", "-pixel_format", "gray", "-video_size", "208x128"]
    return encode([*raw, "-i", "pipe:0"], "-crf", "4", data=rows)


def opus_tone() -> bytes:
    """Return 20 stereo Opus packets of 20 ms, each after its length as a big-endian u16."""
    ogg = subprocess.check_output(
        ["ffmpeg", "-v", "error", "-f", "lavfi"]
        + ["-i", "sine=frequency=440:sample_rate=48000:duration=0.39,volume=4"]
        + ["-ac", "2", "-c:a", "libopus", "-b:a", "128k", "-frame_duration", "20"]
        + ["-f", "ogg", "pipe:1"]
    )
    packets, packet, at = [], b"", 0
    while at < len(ogg):
        sizes = ogg[at + 27 : at + 27 + ogg[at + 26]]
        at += 27 + len(sizes)
        for size in sizes:
            packet += ogg[at : at + size]
            at += size
            if size < 255:  # A packet ends with the first segment that is not full.
                packets.append(packet)
                packet = b""
    sound = packets[2:]  # After the two headers.
    return b"".join(len(packet).to_bytes(2, "big") + packet for packet in sound)


def fixture(name: str, frames: dict[str, bytes]) -> str:
    """Return a Java class that holds encoded frames as constants."""
    fields = "".join(
        f'static final byte[] {field}=java.util.Base64.getDecoder().decode("{base64.b64encode(data).decode()}");'
        for field, data in frames.items()
    )
    return f"final class {name} {{{fields}}}"


def compile_smokes(folder: Path, frames: dict[str, bytes], platform: Path) -> None:
    """Compile every smoke with its fixtures into `folder`/classes."""
    (folder / "classes").mkdir()
    fixtures = {
        "WindowFrameFixture": {"DATA": frames["512x384"]},
        "ThinPanelFixture": {"WIDE": frames["590x128"], "TALL": frames["128x1600"]},
        "WindowPatchFixture": {"DATA": frames["stripes"]},
        "OpusToneFixture": {"DATA": frames["opus"]},
    }
    for name, fields in fixtures.items():
        (folder / f"{name}.java").write_text(fixture(name, fields))
    subprocess.run(
        [
            str(java_tools() / "javac"),
            *["--release", "17"],
            *["-cp", f"{platform}:{CLASSES}:{kotlin_stdlib()}"],
            *["-d", str(folder / "classes")],
            *map(str, sorted(CHECKS.glob("*.java"))),
            *[str(folder / f"{name}.java") for name in fixtures],
        ],
        check=True,
    )


# Which app class a smoke looks into, by the start of the expression that does it.
REFLECTED = {
    r"DeskConnection\.class\.": "net.DeskConnection",
    r"(?<![\w.])": "net.DeskConnection",  # The `field("...")` helper of ControlRecoverySmoke.
    r"VideoCompositor\.class\.": "media.VideoCompositor",
    r"VideoPass\.class\.": "media.VideoPass",
    r"decoderType\.": "media.MonitorDecoder",
    r"owner\.getClass\(\)\.": "net.ControlLoopOwnership",
    r"location\.getClass\(\)\.": "cursor.CursorLocation",
}


def reflected_members(source: str) -> set[tuple[str, str, tuple[str, ...] | None]]:
    """Return (class, member, parameter types) for each lookup, with None for a field."""
    found = set()
    for start, owner in REFLECTED.items():
        for name in re.findall(
            start + r'(?:getDeclaredField|field)\("(\w+)"\)', source
        ):
            found.add((owner, name, None))
        for name, types in re.findall(
            start + r'get(?:Declared)?Method\("(\w+)"((?:,[\w.]+\.class)*)\)', source
        ):
            found.add((owner, name, tuple(re.findall(r"(\w+)\.class", types))))
    return found


def check_reflection() -> None:
    """Fail if the app no longer has a member that a smoke looks up by its name."""
    members = set()
    for smoke in CHECKS.glob("*Smoke.java"):
        members |= reflected_members(smoke.read_text())
    assert len(members) > 15, "The smokes look up members in a way this check misses"
    missing = []
    for owner in sorted({owner for owner, _, _ in members}):
        listing = subprocess.check_output(
            [str(java_tools() / "javap"), "-p", "-cp", str(CLASSES)]
            + [f"dev.floatdesk.client.{owner}"],
            text=True,
        )
        fields = set(re.findall(r"(\w+);$", listing, re.M))
        methods = {
            (name, tuple(re.split(r"[.$]", t)[-1] for t in types.split(", ") if t))
            for name, types in re.findall(r"(\w+)\((.*?)\);$", listing, re.M)
        }
        for _, name, types in sorted(
            (m for m in members if m[0] == owner), key=lambda m: m[1]
        ):
            if name not in fields if types is None else (name, types) not in methods:
                missing.append(
                    f"{owner}.{name}" + ("" if types is None else str(types))
                )
    if missing:
        raise SystemExit("The app no longer has: " + ", ".join(missing))
    print(f"PASS smokes compile, and all {len(members)} reflected members exist")


def run_on_headset(folder: Path, platform: Path) -> None:
    adb = str(SDK / "platform-tools/adb")
    installed = (
        subprocess.check_output(
            [adb, "shell", "pm", "path", "dev.floatdesk.client"], text=True
        )
        .strip()
        .removeprefix("package:")
    )
    assert installed.startswith("/data/app/") and "\n" not in installed, installed
    frames = {size: red_frame(size) for size in ("512x384", "590x128", "128x1600")}
    frames["opus"] = opus_tone()
    frames["stripes"] = striped_window()
    (folder / "pattern.h264").write_bytes(detail_pattern())
    compile_smokes(folder, frames, platform)
    (folder / "dex").mkdir()
    subprocess.run(
        [
            str(sorted((SDK / "build-tools").glob("*/d8"))[-1]),
            *["--lib", str(platform)],
            *["--classpath", str(kotlin_stdlib())],
            *["--output", str(folder / "dex")],
            *[str(file) for file in (folder / "classes").glob("*.class")],
        ],
        check=True,
    )
    subprocess.run(
        [adb, "push", str(folder / "dex/classes.dex"), REMOTE_DEX], check=True
    )
    subprocess.run(
        [adb, "push", str(folder / "pattern.h264"), REMOTE_PATTERN], check=True
    )
    try:
        for main in os.environ.get(
            "FLOATDESK_DEVICE_CHECKS",
            "VideoCompositorSmoke,DecoderIdleSmoke,SharpenSmoke,WindowPatchSmoke,WindowHandoffSmoke,OpusDecoderSmoke",
        ).split(","):
            print("Running " + main, flush=True)
            subprocess.run(
                [
                    adb,
                    "shell",
                    f"CLASSPATH={shlex.quote(REMOTE_DEX + ':' + installed)} app_process /system/bin DeviceSmokeMain {main}",
                ],
                check=True,
                timeout=45,
            )
    finally:
        subprocess.run([adb, "shell", "rm", REMOTE_DEX, REMOTE_PATTERN], check=True)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compile-only", action="store_true")
    args = parser.parse_args()
    platform = sorted((SDK / "platforms").glob("android-*"))[-1] / "android.jar"
    with tempfile.TemporaryDirectory(prefix="floatdesk-compositor-") as temp:
        if args.compile_only:
            sizes = ("512x384", "590x128", "128x1600", "opus", "stripes")
            compile_smokes(Path(temp), dict.fromkeys(sizes, b""), platform)
            check_reflection()
        else:
            run_on_headset(Path(temp), platform)


if __name__ == "__main__":
    main()

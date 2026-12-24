#!/usr/bin/env python3
"""Compile and run the real offscreen compositor check against the installed debug app."""

from pathlib import Path
import os
import base64
import shlex
import re
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
sdk = Path(os.environ.get("ANDROID_HOME", str(Path.home() / "Android/Sdk")))
javac = None
for home in [os.environ.get("JAVA_HOME", ""), "/opt/android-studio/jbr"]:
    candidate = Path(home) / "bin/javac"
    if not candidate.is_file():
        continue
    version = subprocess.check_output(
        [str(candidate), "-version"], stderr=subprocess.STDOUT, text=True
    )
    major = re.search(r"javac (\d+)", version)
    if major and int(major.group(1)) >= 17:
        javac = candidate
        break
assert javac is not None, "Set JAVA_HOME to a JDK version 17 or newer"
platform = sorted((sdk / "platforms").glob("android-*"))[-1] / "android.jar"
d8 = sorted((sdk / "build-tools").glob("*/d8"))[-1]
adb = str(sdk / "platform-tools/adb")
gradle_roots = [
    Path(os.environ.get("GRADLE_USER_HOME", str(Path.home() / ".gradle"))),
    Path.home() / ".gradle",
]
stdlib_candidates = [
    jar
    for cache in gradle_roots
    for jar in cache.glob("wrapper/dists/gradle-*/*/gradle-*/lib/kotlin-stdlib-*.jar")
]
assert stdlib_candidates, (
    "Build once first, or set GRADLE_USER_HOME to the Gradle cache"
)
stdlib = stdlib_candidates[0]
classes = (
    root
    / "app/build/intermediates/compile_app_classes_jar/debug/bundleDebugClassesToCompileJar/classes.jar"
)
installed = (
    subprocess.check_output(
        [adb, "shell", "pm", "path", "dev.floatdesk.client"], text=True
    )
    .strip()
    .removeprefix("package:")
)
assert installed.startswith("/data/app/") and "\n" not in installed, installed
with tempfile.TemporaryDirectory(prefix="floatdesk-compositor-") as temp:
    folder = Path(temp)
    (folder / "classes").mkdir()
    (folder / "dex").mkdir()
    pattern = (bytes([255, 255, 255, 255, 0, 0, 0, 255]) * 1024) * 1024 + bytes(
        [80, 80, 80, 255]
    ) * (2048 * 512)
    pattern_video = subprocess.check_output(
        [
            "ffmpeg",
            "-v",
            "error",
            "-f",
            "rawvideo",
            "-pixel_format",
            "bgra",
            "-video_size",
            "2048x1536",
            "-i",
            "pipe:0",
            "-frames:v",
            "1",
            "-c:v",
            "libx264",
            "-pix_fmt",
            "yuv420p",
            "-threads",
            "2",
            "-preset",
            "ultrafast",
            "-tune",
            "zerolatency",
            "-crf",
            "10",
            "-f",
            "h264",
            "pipe:1",
        ],
        input=pattern,
    )
    pattern_file = folder / "pattern.h264"
    pattern_file.write_bytes(pattern_video)
    window_data = subprocess.check_output(
        [
            "ffmpeg",
            "-v",
            "error",
            "-f",
            "lavfi",
            "-i",
            "color=red:size=512x384",
            "-frames:v",
            "1",
            "-c:v",
            "libx264",
            "-pix_fmt",
            "yuv420p",
            "-threads",
            "2",
            "-tune",
            "zerolatency",
            "-f",
            "h264",
            "pipe:1",
        ]
    )
    window_fixture = folder / "WindowFrameFixture.java"
    window_fixture.write_text(
        'final class WindowFrameFixture {static final byte[] DATA=java.util.Base64.getDecoder().decode("'
        + base64.b64encode(window_data).decode()
        + '");}'
    )
    panel_frames = []
    for dimensions in ("590x128", "128x1600"):
        panel_frames.append(
            subprocess.check_output(
                [
                    "ffmpeg",
                    "-v",
                    "error",
                    "-f",
                    "lavfi",
                    "-i",
                    "color=red:size=" + dimensions,
                    "-frames:v",
                    "1",
                    "-c:v",
                    "libx264",
                    "-pix_fmt",
                    "yuv420p",
                    "-threads",
                    "2",
                    "-tune",
                    "zerolatency",
                    "-f",
                    "h264",
                    "pipe:1",
                ]
            )
        )
    panel_fixture = folder / "ThinPanelFixture.java"
    panel_fixture.write_text(
        "final class ThinPanelFixture {"
        + "".join(
            "static final byte[] "
            + name
            + '=java.util.Base64.getDecoder().decode("'
            + base64.b64encode(data).decode()
            + '");'
            for name, data in zip(("WIDE", "TALL"), panel_frames)
        )
        + "}"
    )
    subprocess.run(
        [
            str(javac),
            "--release",
            "17",
            "-cp",
            f"{platform}:{classes}:{stdlib}",
            "-d",
            str(folder / "classes"),
            str(root / "checks/DeviceSmokeMain.java"),
            str(root / "checks/ControlRecoverySmoke.java"),
            str(root / "checks/VideoCropSmoke.java"),
            str(root / "checks/ThinPanelSmoke.java"),
            str(root / "checks/VideoCompositorSmoke.java"),
            str(root / "checks/DecoderIdleSmoke.java"),
            str(root / "checks/SharpenSmoke.java"),
            str(root / "checks/CodecCapacitySmoke.java"),
            str(root / "checks/WindowVideoSmoke.java"),
            str(root / "checks/InPlaceWindowSmoke.java"),
            str(root / "checks/WindowFanoutSmoke.java"),
            str(panel_fixture),
            str(window_fixture),
        ],
        check=True,
    )
    subprocess.run(
        [
            str(d8),
            "--lib",
            str(platform),
            "--classpath",
            str(stdlib),
            "--output",
            str(folder / "dex"),
            *[str(file) for file in (folder / "classes").glob("*.class")],
        ],
        check=True,
    )
    remote = "/data/local/tmp/floatdesk-compositor-smoke.dex"
    subprocess.run([adb, "push", str(folder / "dex/classes.dex"), remote], check=True)
    subprocess.run(
        [
            adb,
            "push",
            str(pattern_file),
            "/data/local/tmp/floatdesk-detail-pattern.h264",
        ],
        check=True,
    )
    try:
        for main in os.environ.get(
            "FLOATDESK_DEVICE_CHECKS",
            "VideoCompositorSmoke,DecoderIdleSmoke,SharpenSmoke",
        ).split(","):
            print("Running " + main, flush=True)
            subprocess.run(
                [
                    adb,
                    "shell",
                    f"CLASSPATH={shlex.quote(remote + ':' + installed)} app_process /system/bin DeviceSmokeMain {main}",
                ],
                check=True,
                timeout=45,
            )
    finally:
        subprocess.run(
            [
                adb,
                "shell",
                "rm",
                remote,
                "/data/local/tmp/floatdesk-detail-pattern.h264",
            ],
            check=True,
        )

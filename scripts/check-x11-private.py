#!/usr/bin/env python3
"""Run the host tests that need an X server, on private Xvfb servers only.

These tests draw, move windows and change the layout, so cargo ignores them by default. The ones
that need a window manager run in check-gaze-focus.py.
"""

import os
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
WITHOUT_DAMAGE = "capture_and_doctor_work_without_damage"
# Run elsewhere, or meant for an explicitly chosen live display or device.
SKIPPED = (
    "private_kwin",
    "virtual_mouse_",
    "live_move_and_restore",
    "capture_cadence_read_only",
    "benchmark_full_vs_scaled_readback",
    "raw_motion_survives_another_clients_implicit_grab",
    "creates_classified_touchpad_without_emitting_touches",
)


def run(tests: list[str], minimum: int, xvfb_options: list[str]) -> None:
    """Run ignored tests against a new Xvfb. Fail if fewer than `minimum` ran."""
    with tempfile.TemporaryDirectory(prefix="floatdesk-x11-") as folder:
        # -noreset keeps the server alive between tests, when no client is connected.
        with subprocess.Popen(
            ["Xvfb", "-displayfd", "1", "-screen", "0", "5120x4800x24"]
            + ["-nolisten", "tcp", "-noreset", *xvfb_options],
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            text=True,
        ) as server:
            try:
                number = server.stdout.readline().strip()
                if not number.isdigit():
                    raise RuntimeError("Xvfb did not start")
                env = dict(
                    os.environ,
                    DISPLAY=":" + number,
                    XDG_STATE_HOME=folder,
                    FLOATDESK_SYNTHETIC_DISPLAY="1",
                    FLOATDESK_INPUT_TEST_DISPLAY="1",
                )
                env.pop("XAUTHORITY", None)
                result = subprocess.run(
                    ["cargo", "test", "--offline", "-p", "floatdesk"]
                    + ["--", "--ignored", "--test-threads=1", *tests],
                    cwd=ROOT,
                    env=env,
                    capture_output=True,
                    text=True,
                    timeout=240,
                )
            finally:
                server.terminate()
                server.wait(timeout=5)
    print(result.stdout, result.stderr[-2000:])
    result.check_returncode()
    passed = result.stdout.count(" ... ok\n")
    if passed < minimum:
        raise RuntimeError(f"Expected at least {minimum} tests, but {passed} ran")


skip = [part for name in (*SKIPPED, WITHOUT_DAMAGE) for part in ("--skip", name)]
run(skip, 12, [])
run([WITHOUT_DAMAGE], 1, ["-extension", "DAMAGE"])
print("Private X11 tests passed.")

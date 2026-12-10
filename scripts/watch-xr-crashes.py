#!/usr/bin/env python3
"""Save bounded Floatdesk crash reports as the host ADB journal receives them."""

import argparse
from collections import deque
from pathlib import Path
import re
import subprocess
import sys
import time

PACKAGE = r"dev\.floatdesk\.client"
HEADER = re.compile(
    rf"(?:F DEBUG\s*:\s*pid: (\d+), tid: \d+, name: .*? >>> {PACKAGE} <<<"
    rf"|[FE] AndroidRuntime\s*:\s*Process: {PACKAGE}, PID: (\d+)\b)"
)
REPORTER = Path(__file__).with_name("xr-crash-report.py")


def watch(lines, output):
    recent = deque(maxlen=32)
    for line in lines:
        match = HEADER.search(line)
        if not match:
            continue
        pid = match.group(1) or match.group(2)
        event = (line[:18], pid)
        if event in recent:
            continue
        recent.append(event)
        # Native tombstone headers arrive before the frames written by crash_dump.
        time.sleep(2)
        command = [sys.executable, str(REPORTER), "--pid", pid, "--keep", "50"]
        if output:
            command.extend(("--out", output))
        if subprocess.run(command, check=False).returncode:
            time.sleep(2)
            subprocess.run(command, check=False)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--stdin", action="store_true", help="Read a saved journal from stdin."
    )
    parser.add_argument("--out", help="Override the report directory.")
    args = parser.parse_args()
    if args.stdin:
        watch(sys.stdin, args.out)
        return
    command = [
        "journalctl",
        "--user",
        "-u",
        "floatdesk-xr-log.service",
        "--follow",
        "-n",
        "0",
        "-o",
        "cat",
        "--no-pager",
    ]
    with subprocess.Popen(
        command, stdout=subprocess.PIPE, text=True, errors="replace"
    ) as log:
        assert log.stdout is not None
        watch(log.stdout, args.out)
        raise SystemExit(log.wait() or 1)


if __name__ == "__main__":
    main()

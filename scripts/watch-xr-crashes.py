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
REPORT_DIR = REPORTER.resolve().parents[1] / ".agent-artifacts/crash-reports"


def watch(lines, output):
    recent = deque(maxlen=32)
    directory = Path(output) if output else REPORT_DIR
    for line in lines:
        match = HEADER.search(line)
        if not match:
            continue
        pid = match.group(1) or match.group(2)
        event = (line[:18], pid)
        if event in recent:
            continue
        # ADB reconnect replays the retained crash buffer. Existing reports
        # identify the incident by its device timestamp and process ID.
        if any(
            any(
                saved[:18] == event[0] and HEADER.search(saved)
                for saved in report.read_text(errors="replace").splitlines()
            )
            for report in directory.glob(f"xr-crash-*-pid{pid}.txt")
        ):
            recent.append(event)
            continue
        # Native tombstone headers arrive before the frames written by crash_dump.
        time.sleep(2)
        command = [sys.executable, str(REPORTER), "--pid", pid, "--keep", "50"]
        if output:
            command.extend(("--out", output))
        result = subprocess.run(command, check=False)
        if result.returncode:
            time.sleep(2)
            result = subprocess.run(command, check=False)
        if not result.returncode:
            recent.append(event)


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

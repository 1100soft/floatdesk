#!/usr/bin/env python3
"""Install the host as a persistent user service and start it.

Usage: manage-host.py [floatdesk serve options]

Options such as `--fps 30 --encoder vah264enc` are written into the unit. Without options an
installed unit keeps the ones it has, so starting the server from the tray does not reset them.
A running host is never stopped, because stopping it would tear down its virtual outputs. New
options therefore apply at its next start.
"""

import os
from pathlib import Path
import subprocess
import sys


def quoted(value):
    """Quote one ExecStart argument. This is systemd's quoting, not the shell's."""
    return (
        '"'
        + str(value)
        .replace("\\", "\\\\")
        .replace('"', '\\"')
        .replace("%", "%%")
        .replace("$", "$$")
        + '"'
    )


def main():
    options = sys.argv[1:]
    if options and not options[0].startswith("-"):
        raise SystemExit(
            f"Unexpected argument {options[0]!r}. To restart the host, run: "
            "systemctl --user restart floatdesk-live"
        )
    root = Path(__file__).resolve().parents[1]
    binary = Path(
        os.environ.get("FLOATDESK_BIN", root / "target/release/floatdesk")
    ).resolve()
    if not binary.is_file() or not os.access(binary, os.X_OK):
        raise SystemExit(
            "Build the host with cargo build --release, or set FLOATDESK_BIN."
        )
    if not os.environ.get("DISPLAY"):
        raise SystemExit("Start Floatdesk from the X11 desktop session.")
    folder = (
        Path(os.environ.get("XDG_CONFIG_HOME", Path.home() / ".config"))
        / "systemd/user"
    )
    folder.mkdir(parents=True, exist_ok=True)
    command = " ".join(map(quoted, [binary, "serve", "--existing", *options]))
    unit = (
        "[Unit]\nDescription=Floatdesk desktop streaming\nAfter=graphical-session-pre.target\n"
        "PartOf=graphical-session.target\n\n[Service]\nType=simple\n"
        f"ExecStart={command}\nRestart=on-failure\nRestartSec=2\nLimitFSIZE=infinity\n"
        "StandardOutput=journal\nStandardError=journal\n\n[Install]\nWantedBy=graphical-session.target\n"
    )
    path = folder / "floatdesk-live.service"
    if options or "FLOATDESK_BIN" in os.environ or not path.exists():
        temporary = path.with_suffix(".tmp")
        temporary.write_text(unit)
        temporary.replace(path)
    env_keys = [key for key in ("DISPLAY", "XAUTHORITY") if os.environ.get(key)]
    subprocess.run(["systemctl", "--user", "import-environment", *env_keys], check=True)
    subprocess.run(["systemctl", "--user", "daemon-reload"], check=True)
    # A running legacy transient unit shadows enable's name lookup. Install the
    # standard Wants link directly; do not stop it and tear down virtual outputs.
    wants = folder / "graphical-session.target.wants"
    wants.mkdir(exist_ok=True)
    link = wants / path.name
    if link.is_symlink() and link.resolve() != path.resolve():
        raise SystemExit("Floatdesk startup link points to a different service.")
    if not link.exists():
        link.symlink_to(path)
    subprocess.run(
        ["systemctl", "--user", "start", "floatdesk-live.service"], check=True
    )


if __name__ == "__main__":
    main()

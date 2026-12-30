#!/usr/bin/env python3
"""Private Xvfb: a headset on a cable gets control, video and window streams over TCP alone.

The host listens on loopback, so it is not published on a real headset. `--pulse-server` names a
private sound server whose sound must arrive. Without it there is none, and the rest must work.
"""

import argparse
import json
import os
from pathlib import Path
import signal
import socket
import struct
import subprocess
import tempfile
import time

ROOT = Path(__file__).resolve().parents[1]
CONTROL, BEACON, VIDEO, AUDIO = 0, 47001, 48000, 48010


def packet(kind: int, payload: bytes) -> bytes:
    return b"FDC1" + struct.pack("<BBHII", 1, kind, 0, len(payload), 0) + payload


HELLO = packet(1, b"\x04test" + struct.pack("<HH", VIDEO, AUDIO))


class Cable:
    """The connection of a headset, as adb hands it to the host."""

    def __init__(self, port: int):
        self.stream = socket.create_connection(("127.0.0.1", port), 5)
        self.stream.settimeout(5)
        self.input = self.stream.makefile("rb")

    def send(self, datagram: bytes) -> None:
        self.stream.sendall(struct.pack("<HH", len(datagram), CONTROL) + datagram)

    def until(self, what: str, wanted) -> bytes:
        """Return the first datagram for which `wanted(port, datagram)` holds."""
        deadline = time.monotonic() + 10
        while time.monotonic() < deadline:
            size, port = struct.unpack("<HH", self.input.read(4))
            datagram = self.input.read(size)
            if wanted(port, datagram):
                return datagram
        raise AssertionError(f"Not received over the cable: {what}")

    def close(self) -> None:
        self.input.close()
        self.stream.close()


def is_keyframe(port: int, datagram: bytes) -> bool:
    """An SPS, alone in its packet, precedes every keyframe."""
    return port == VIDEO and datagram[12] & 0x1F == 7


def connect(port: int) -> tuple[Cable, int]:
    """Connect and say hello. Returns the session ID that the host answers with."""
    cable = Cable(port)
    beacon = cable.until("beacon", lambda to, _: to == BEACON)
    assert struct.unpack_from("<H", beacon, 16)[0] == 47000, "Wrong port on the headset"
    cable.send(HELLO)
    answer = cable.until("hello", lambda to, data: to == CONTROL and data[5] == 2)
    return cable, struct.unpack_from("<Q", answer, 16)[0]


def window_reply(port: int, session: int) -> bytes:
    """Ask for a paused window stream. Only the current client gets an answer."""
    request = json.dumps({"sessionId": session, "windowId": 1, "paused": True}).encode()
    with socket.create_connection(("127.0.0.1", port + 2), 5) as stream:
        stream.settimeout(5)
        try:
            stream.sendall(struct.pack(">I", len(request)) + request)
            with stream.makefile("rb") as reply:
                size = reply.read(4)
                return reply.read(struct.unpack(">I", size)[0]) if size else b""
        except ConnectionError:
            return b""


def check(port: int, sound: bool) -> None:
    cable, session = connect(port)
    cable.until("keyframe", is_keyframe)
    assert b"window-paused-v1" in window_reply(port, session), "No window stream"
    if sound:
        opus = cable.until("sound", lambda to, _: to == AUDIO)
        assert opus[1] == 111 and opus[12] == 0xFC, opus[:13]
        silent = HELLO[:-2] + b"\0\0"
        cable.send(silent)
        end = time.monotonic() + 1
        cable.until("a second of video", lambda *_: time.monotonic() > end)
        end = time.monotonic() + 1
        late = lambda to, _: to == AUDIO or time.monotonic() > end  # noqa: E731
        assert cable.until("quiet", late)[1] != 111, "Sound was not switched off"
    # Unplugging says goodbye, and the same headset gets a new picture when it returns.
    cable.close()
    deadline = time.monotonic() + 5
    while window_reply(port, session):
        assert time.monotonic() < deadline, "The host kept the unplugged client"
        time.sleep(0.05)
    cable, _ = connect(port)
    cable.until("keyframe after a reconnect", is_keyframe)
    cable.close()


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--pulse-server")
    args = parser.parse_args()
    screen = "-screen 0 800x600x24 -nolisten tcp -ac".split()
    x = subprocess.Popen(
        ["Xvfb", "-displayfd", "1", *screen],
        stdout=subprocess.PIPE,
        stderr=subprocess.DEVNULL,
        text=True,
    )
    with tempfile.TemporaryFile("w+") as log:
        host = None
        try:
            env = dict(os.environ, DISPLAY=":" + x.stdout.readline().strip())
            env.pop("XAUTHORITY", None)
            env["PULSE_SERVER"] = args.pulse_server or "unix:/nonexistent"
            with socket.create_server(("127.0.0.1", 0)) as free:
                port = free.getsockname()[1]
            command = [str(ROOT / "target/release/floatdesk"), "serve", "--existing"]
            options = ["--listen", f"127.0.0.1:{port}", "--encoder", "x264enc"]
            host = subprocess.Popen(
                [*command, *options], env=env, stdout=log, stderr=log
            )
            deadline = time.monotonic() + 15
            while True:
                try:
                    socket.create_connection(("127.0.0.1", port), 1).close()
                    break
                except ConnectionRefusedError:
                    assert host.poll() is None, "The host ended"
                    assert time.monotonic() < deadline, "The host did not listen"
                    time.sleep(0.05)
            check(port, bool(args.pulse_server))
            print("PASS USB relay: beacon, control, video, windows, goodbye, reconnect")
        except BaseException:
            log.seek(0)
            print(log.read())
            raise
        finally:
            if host:
                host.send_signal(signal.SIGTERM)
                host.wait(timeout=5)
            x.terminate()
            x.wait(timeout=5)


if __name__ == "__main__":
    main()

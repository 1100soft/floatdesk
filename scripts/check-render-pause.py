#!/usr/bin/env python3
"""Check in a private Xvfb how a client slows down and stops the desktop stream.

An inactive client stops the capture without losing control, and a client that asks for fewer
pictures gets them without a new encoder.
"""

from pathlib import Path
import json
import os
import signal
import socket
import struct
import subprocess
import tempfile
import threading
import time

root = Path(__file__).resolve().parents[1]
with tempfile.TemporaryDirectory(prefix="floatdesk-pause-") as temp:
    folder = Path(temp)
    x = subprocess.Popen(
        [
            "Xvfb",
            "-displayfd",
            "1",
            "-screen",
            "0",
            "800x600x24",
            "-nolisten",
            "tcp",
            "-ac",
        ],
        stdout=subprocess.PIPE,
        stderr=subprocess.DEVNULL,
        text=True,
    )
    number = x.stdout.readline().strip()
    assert number.isdigit()
    env = dict(os.environ, DISPLAY=":" + number)
    env.pop("XAUTHORITY", None)
    control = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    control.bind(("127.0.0.1", 0))
    port = control.getsockname()[1]
    control.close()
    video = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    video.bind(("127.0.0.1", 0))
    video.settimeout(0.1)
    client = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    client.bind(("127.0.0.1", 0))
    client.settimeout(0.1)
    log = open(folder / "host.log", "w")
    host = subprocess.Popen(
        [
            str(root / "target/release/floatdesk"),
            "serve",
            "--existing",
            "--listen",
            f"127.0.0.1:{port}",
            "--encoder",
            "x264enc",
            "--fps",
            "30",
        ],
        env=env,
        stdout=log,
        stderr=log,
    )

    def send(kind, payload):
        client.sendto(
            b"FDC1" + struct.pack("<BBHII", 1, kind, 0, len(payload), 0) + payload,
            ("127.0.0.1", port),
        )

    def state(active, **limit):
        message = {"type": "renderState", "active": active, **limit}
        send(15, json.dumps(message).encode())

    def packets(seconds):
        end = time.monotonic() + seconds
        count = 0
        while time.monotonic() < end:
            try:
                video.recvfrom(65535)
                count += 1
            except socket.timeout:
                pass
        return count

    def frame_rate(seconds):
        """Frames per second, counted by the RTP marker on the last packet of each."""
        start = time.monotonic()
        count = 0
        while time.monotonic() < start + seconds:
            try:
                count += video.recv(65535)[1] >> 7
            except socket.timeout:
                pass
        return count / (time.monotonic() - start)

    still = threading.Event()

    def animate():
        """Change the whole screen faster than the stream's rate."""
        shade = 0
        while not still.wait(0.01):
            shade = (shade + 37) % 256
            color = f"#{shade:02x}{255 - shade:02x}40"
            subprocess.run(["xsetroot", "-solid", color], env=env, check=False)

    animation = threading.Thread(target=animate)
    try:
        deadline = time.monotonic() + 15
        while True:
            send(1, b"\x04test" + struct.pack("<H", video.getsockname()[1]))
            try:
                reply, _ = client.recvfrom(65535)
                if reply[5] == 2:
                    break
            except socket.timeout:
                pass
            assert time.monotonic() < deadline, "Host hello timed out"
        assert packets(1) > 0, "No initial video"
        state(False)
        packets(0.4)
        assert packets(0.6) == 0, (
            "Inactive client still received encoded desktop frames"
        )
        send(1, b"\x04test" + struct.pack("<H", video.getsockname()[1]))
        assert client.recvfrom(65535)[0], "Paused control stopped responding"
        state(True)
        send(4, bytes([0]))
        assert packets(1.5) > 0, "Video did not resume"
        animation.start()
        rates = []
        for limit in ({}, {"maxFps": 15}, {}):
            state(True, **limit)
            frame_rate(0.5)
            rates.append(frame_rate(3))
        full, eased, again = rates
        assert 11 < eased < 17, f"Not 15 frames per second: {rates}"
        assert min(full, again) > eased * 1.4, f"No full rate without a limit: {rates}"
        print("frames per second:", ", ".join(f"{rate:.1f}" for rate in rates))
        print(
            "PASS video pauses, control stays alive, video resumes, and the rate is limited"
        )
    finally:
        still.set()
        if animation.is_alive():
            animation.join()
        host.send_signal(signal.SIGTERM)
        host.wait(timeout=5)
        x.terminate()
        x.wait(timeout=5)
        video.close()
        client.close()
        log.close()

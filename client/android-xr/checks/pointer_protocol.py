#!/usr/bin/env python3
"""Check the production Android pointer packet against the Rust protocol's wire fixture."""

from pathlib import Path
import struct
import tempfile

from kotlin_harness import production, run_check

code = (
    production(
        "Protocol.kt", "Packet.kt", "MonitorStatusDecoder.kt", "CursorAssembler.kt"
    )
    + """
fun main(args: Array<String>) {
    java.io.File(args[0]).writeBytes(Protocol.pointerMove(2,.25f,1f,-1))
    java.io.File(args[1]).writeBytes(Protocol.pointerClick(2,.25f,1f,3,-1))
    java.io.File(args[2]).writeBytes(Protocol.touchpad(2,.25f,1f,-1))
    java.io.File(args[4]).writeBytes(Protocol.clientHello("xr",48000,48010))
    java.io.File(args[3]).writeBytes(Protocol.videoNack(2,-1,65535))
    check(runCatching { Protocol.touchpad(1,.5f,.5f,0) }.isFailure)
    for (bad in listOf(Float.NaN,Float.POSITIVE_INFINITY,-.001f,1.001f)) {
        check(runCatching { Protocol.pointerMove(0,bad,0f,0) }.isFailure)
        check(runCatching { Protocol.pointerMove(0,0f,bad,0) }.isFailure)
    }
}
"""
)
with tempfile.TemporaryDirectory(prefix="floatdesk-pointer-") as temp:
    path = Path(temp)
    run_check(
        "PointerProtocolCheck",
        code,
        path / "packet.bin",
        path / "click.bin",
        path / "pad.bin",
        path / "nack.bin",
        path / "hello.bin",
    )
    expected = (
        b"FDC1"
        + struct.pack("<BBHII", 1, 8, 0, 14, 0)
        + struct.pack("<BffIB", 2, 0.25, 1, 0xFFFFFFFF, 0)
    )
    assert (path / "packet.bin").read_bytes() == expected
    assert (path / "click.bin").read_bytes() == b"FDC1" + struct.pack(
        "<BBHII", 1, 9, 0, 14, 0
    ) + struct.pack("<BffBI", 2, 0.25, 1, 3, 0xFFFFFFFF)
    assert (path / "pad.bin").read_bytes() == b"FDC1" + struct.pack(
        "<BBHII", 1, 10, 0, 13, 0
    ) + struct.pack("<BffI", 2, 0.25, 1, 0xFFFFFFFF)
    assert (path / "hello.bin").read_bytes() == b"FDC1" + struct.pack(
        "<BBHII", 1, 1, 0, 7, 0
    ) + b"\x02xr" + struct.pack("<HH", 48000, 48010)
    assert (path / "nack.bin").read_bytes() == b"FDC1" + struct.pack(
        "<BBHII", 1, 14, 0, 7, 0
    ) + struct.pack("<BIH", 2, 0xFFFFFFFF, 65535)
print(
    "Passed: Android/Rust pointer and hello wire fixtures, unsigned sequence, finite normalized coordinates"
)

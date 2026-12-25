"""Optional: pass three local captures to a dedicated emulator test through an ADB-only test pipe.
No files containing pictures are written to Android storage. No relay is involved.
Run from the project root after the connected Android tests.
"""

import argparse
import os
from pathlib import Path
import secrets
import socket
import time
import struct
import subprocess


def run():
    args = argparse.ArgumentParser()
    args.add_argument(
        "frames", type=Path, nargs=3, help="Scoreboard, then two partial roster screens"
    )
    args.add_argument("--serial", default="emulator-5554")
    args.add_argument("--out", default="C:/forge-war-build/app/build/outputs/apk")
    options = args.parse_args()
    adb = [
        str(Path(os.environ["LOCALAPPDATA"]) / "Android/Sdk/platform-tools/adb.exe"),
        "-s",
        options.serial,
    ]
    if not options.serial.startswith("emulator-"):
        raise RuntimeError("Use a dedicated test emulator")

    def call(*cmd, **kwargs):
        return subprocess.run(
            [*adb, *cmd], check=True, capture_output=True, timeout=60, **kwargs
        ).stdout

    if call("emu", "avd", "name").decode().splitlines()[0].strip() != "forge_war_test":
        raise RuntimeError("Use the dedicated project emulator")
    root = Path(options.out)
    for file in ("debug/app-debug.apk", "androidTest/debug/app-debug-androidTest.apk"):
        call("install", "-r", str(root / file))
    buf = b"".join(
        struct.pack(">I", item.stat().st_size) + item.read_bytes() for item in options.frames
    )
    tag = secrets.token_hex(8)
    port = int(call("forward", "tcp:0", "localabstract:fw-" + tag).strip())
    try:
        with subprocess.Popen(
            [
                *adb,
                "shell",
                "am",
                "instrument",
                "-w",
                "-r",
                "-e",
                "class",
                "kr.forgewar.app.CaptureProbeTest",
                "-e",
                "forgePipe",
                tag,
                "kr.forgewar.app.test/androidx.test.runner.AndroidJUnitRunner",
            ],
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
        ) as test:
            try:
                for _ in range(90):
                    try:
                        with socket.create_connection(("127.0.0.1", port), timeout=3) as peer:
                            if peer.makefile("rb").read(16) == tag.encode():
                                peer.sendall(buf)
                                break
                    except OSError:
                        pass
                    if test.poll() is not None:
                        break
                    time.sleep(0.15)
                else:
                    raise RuntimeError("Local emulator pipe unavailable")
                out = test.communicate(timeout=90)[0].decode(errors="replace")
            finally:
                if test.poll() is None:
                    test.kill()
            for line in out.splitlines():
                if "probe=" in line or "Error" in line or "FAILURES" in line or "OK (" in line:
                    print(line)
            if "OK (1 test)" not in out:
                raise RuntimeError("Capture test failed")
    finally:
        call("forward", "--remove", "tcp:" + str(port))


if __name__ == "__main__":
    run()

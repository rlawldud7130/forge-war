"""Supervise a single ASGI worker; keep the Docker socket outside this service."""

import asyncio
import os
import signal
import subprocess
import sys
import time
import urllib.request

from .check import check


def run():
    asyncio.run(check())
    child = subprocess.Popen(
        [
            sys.executable,
            "-m",
            "uvicorn",
            "server.main:create_app",
            "--factory",
            "--host",
            "0.0.0.0",
            "--port",
            "8000",
            "--no-proxy-headers",
            "--ws-max-size",
            "4096",
            "--no-access-log",
        ]
    )

    def stop(*args):
        if child.poll() is None:
            child.terminate()

    signal.signal(signal.SIGTERM, stop)
    errors = 0
    while child.poll() is None:
        try:
            child.wait(timeout=10)
        except subprocess.TimeoutExpired:
            try:
                with urllib.request.urlopen("http://127.0.0.1:8000/healthz", timeout=3) as response:
                    assert response.status == 200
                errors = 0
            except Exception:
                errors += 1
                if errors >= 3:
                    print("Service unhealthy. Restart requested.", flush=True)
                    stop()
                    try:
                        child.wait(timeout=12)
                    except subprocess.TimeoutExpired:
                        child.kill()
                    break
    sys.exit(child.wait())


if __name__ == "__main__":
    run()

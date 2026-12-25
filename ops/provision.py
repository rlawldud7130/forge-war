"""Create the NAS verifier file and a Windows DPAPI-protected operator copy. Never log a credential."""

import argparse
import base64
import ctypes
from ctypes import wintypes
import hashlib
import json
import os
from pathlib import Path
import secrets
from argon2 import PasswordHasher


class Blob(ctypes.Structure):
    _fields_ = [("size", wintypes.DWORD), ("bytes", ctypes.c_void_p)]


def seal(payload):
    buf = ctypes.create_string_buffer(payload)
    inp = Blob(len(payload), ctypes.addressof(buf))
    out = Blob()
    if not ctypes.windll.crypt32.CryptProtectData(
        ctypes.byref(inp), None, None, None, None, 1, ctypes.byref(out)
    ):
        raise ctypes.WinError()
    try:
        return base64.b64encode(ctypes.string_at(out.bytes, out.size))
    finally:
        ctypes.windll.kernel32.LocalFree(ctypes.c_void_p(out.bytes))


def provision(dest, protected, origin):
    if dest.exists() or protected.exists():
        raise SystemExit("이미 구성된 파일은 덮어쓰지 않습니다")
    admin_code = secrets.token_urlsafe(21)
    code = secrets.token_urlsafe(13)
    verifier = PasswordHasher(time_cost=2, memory_cost=32768, parallelism=1).hash(admin_code)
    value = dict(name="director", adminCode=admin_code, code=code)
    protected.parent.mkdir(parents=True, exist_ok=True)
    with protected.open("xb") as fp:
        fp.write(seal(json.dumps(value).encode()))
    with dest.open("x", encoding="ascii", newline="\n") as fp:
        fp.write(
            f"ADMIN_NAME=director\nADMIN_VERIFIER_B64={base64.b64encode(verifier.encode()).decode()}\n"
        )
        fp.write(
            f"GUILD_DIGEST={hashlib.sha256(code.encode()).hexdigest()}\nPUBLIC_ORIGIN={origin}\n"
        )
    print("Provisioned. Encrypted operator copy:", protected)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("dest", type=Path)
    parser.add_argument("protected", type=Path)
    parser.add_argument("--origin", default="http://127.0.0.1:18765")
    args = parser.parse_args()
    provision(args.dest, args.protected, args.origin)

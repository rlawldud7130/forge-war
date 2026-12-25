"""Isolated loopback smoke test before serving production requests."""

import asyncio
import json
import secrets
import socket
import tempfile
from pathlib import Path

import httpx
import uvicorn
from websockets.asyncio.client import connect

from .main import create_app
from .models import Settings, now


async def until(ws, test):
    async with asyncio.timeout(4):
        while True:
            event = json.loads(await ws.recv())
            if test(event):
                return event


async def check():
    with tempfile.TemporaryDirectory() as folder, socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
        url = f"http://127.0.0.1:{port}"
        cfg = Settings(
            str(Path(folder) / "test.sqlite"),
            secrets.token_urlsafe(),
            "probe",
            secrets.token_urlsafe(),
            url,
        )
        app = create_app(cfg)
        server = uvicorn.Server(uvicorn.Config(app, log_level="error", access_log=False))
        task = asyncio.create_task(server.serve(sockets=[sock]))
        try:
            async with asyncio.timeout(10):
                while not server.started:
                    if task.done():
                        await task
                        raise RuntimeError("Startup failed")
                    await asyncio.sleep(0.02)
            async with httpx.AsyncClient(base_url=url, trust_env=False) as client:
                auth = dict(name=cfg.admin, code=cfg.admin_code)
                admin = (await client.post("/api/login", json=auth)).raise_for_status().json()
                auth = dict(name="receiver", code=cfg.code)
                rx = (await client.post("/api/login", json=auth)).raise_for_status().json()
                second = (await client.post("/api/login", json=auth)).raise_for_status().json()
                blank = (
                    (await client.post("/api/login", json={"code": cfg.code}))
                    .raise_for_status()
                    .json()
                )
                assert rx["token"] != second["token"] and blank["role"] == "member"
                assert (
                    await client.post("/api/login", json={"code": "bad", "name": cfg.admin})
                ).status_code == 401
                assert (
                    await client.get(
                        "/api/admin", headers={"Authorization": "Bearer " + rx["token"]}
                    )
                ).status_code == 403
                uri = url.replace("http:", "ws:") + "/ws"
                async with connect(uri, proxy=None) as tx, connect(uri, proxy=None) as viewer:
                    for ws, token in [(tx, admin["token"]), (viewer, rx["token"])]:
                        await ws.send(json.dumps(dict(type="auth", token=token, tx=True, rx=True)))
                        assert json.loads(await ws.recv())["type"] == "hello"
                    s = dict(
                        type="score",
                        left=1024,
                        right=1011,
                        seq=1,
                        confidence=0.98,
                        capturedAt=now(),
                        ocrMs=1,
                        captureMs=1,
                    )
                    await tx.send(json.dumps(s))
                    assert (await until(tx, lambda m: m["type"] == "ack"))["ok"]
                    state = await until(viewer, lambda m: m.get("score"))
                    assert (
                        state["score"]["left"] == 1024
                        and state["active"] == 1
                        and state["total"] == 2
                    )
                    c = dict(type="command", action="hold", seq=2, sentAt=now())
                    await viewer.send(json.dumps(c))
                    assert not (await until(viewer, lambda m: m["type"] == "ack"))["ok"]
                    await tx.send(json.dumps(c))
                    assert (await until(viewer, lambda m: m.get("command")))["command"][
                        "action"
                    ] == "hold"
                    await tx.send(json.dumps(c))
                    await until(tx, lambda m: m["type"] == "ack" and not m["ok"])
                    await tx.send(json.dumps(dict(type="surveyStart", war=state["war"])))
                    ticket = (await until(tx, lambda m: m["type"] == "survey"))["ticket"]
                    await tx.send(
                        json.dumps(
                            dict(
                                type="surveyDone",
                                ticket=ticket,
                                online=2,
                                total=5,
                                unique=5,
                                completedAt=now(),
                            )
                        )
                    )
                    assert (await until(viewer, lambda m: m.get("online")))["online"]["online"] == 2
                    await app.state.relay.db.q.join()
                    assert len((await app.state.relay.db.reports())["commands"]) == 1
                    assert (await client.get("/healthz")).is_success
                    print(
                        "PASS isolated self-test: code only (blank + duplicate) + roles + score + command + replay + survey + SQLite",
                        flush=True,
                    )
        finally:
            server.should_exit = True
            await task


if __name__ == "__main__":
    asyncio.run(check())

"""Isolated many-client WebSocket test, no user or game data. python -m tests.load"""

import asyncio
import contextlib
import json
import socket
import tempfile
import time
from pathlib import Path

import httpx
import uvicorn
from websockets.asyncio.client import connect

from server.main import create_app
from server.models import Settings, now, Metrics


async def benchmark():
    with tempfile.TemporaryDirectory() as tmp, socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
        url = f"http://127.0.0.1:{port}"
        cfg = Settings(
            str(Path(tmp) / "load.sqlite"), "test-code-local", "director", "private-load-test", url
        )
        app = create_app(cfg)
        server = uvicorn.Server(uvicorn.Config(app, log_level="error", access_log=False))
        task = asyncio.create_task(server.serve(sockets=[sock]))
        while not server.started:
            await asyncio.sleep(0.05)
        try:
            async with contextlib.AsyncExitStack() as stack:
                clients = []
                async with httpx.AsyncClient(base_url=url, trust_env=False) as http:
                    for i in range(24):
                        data = dict(
                            name=f"user{i}" if i else cfg.admin,
                            code=cfg.code if i else cfg.admin_code,
                        )
                        token = (
                            (await http.post("/api/login", json=data))
                            .raise_for_status()
                            .json()["token"]
                        )
                        ws = await stack.enter_async_context(
                            connect(
                                url.replace("http:", "ws:") + "/ws", proxy=None, compression=None
                            )
                        )
                        await ws.send(
                            json.dumps(dict(type="auth", token=token, tx=i < 4, rx=i >= 4))
                        )
                        assert json.loads(await ws.recv())["type"] == "hello"
                        clients.append(ws)
                stats = Metrics()
                last = [None] * 24
                switched = asyncio.Event()
                mark = [0]

                async def listen(i, ws):
                    seen = set()
                    async for raw in ws:
                        event = json.loads(raw)
                        if event["type"] == "ack":
                            assert event["ok"], event["reason"]
                        if event["type"] == "state" and i >= 4:
                            last[i] = event["primary"]
                            if mark[0] and event["primary"] == "user1":
                                switched.set()
                            for kind in ("score", "command"):
                                item = event.get(kind)
                                if item and item["id"] not in seen:
                                    seen.add(item["id"])
                                    stats.add(
                                        kind + "SocketMs",
                                        max(0, now() - item.get("sentAt", item.get("capturedAt"))),
                                    )

                jobs = [asyncio.create_task(listen(i, ws)) for i, ws in enumerate(clients)]
                seq = [0] * 4

                async def send(i, **body):
                    seq[i] += 1
                    await clients[i].send(json.dumps(dict(seq=seq[i], **body)))

                async def point(i, n):
                    await send(
                        i,
                        type="score",
                        left=10000 + n,
                        right=9700 + n,
                        confidence=0.99,
                        captureMs=0,
                        ocrMs=0,
                        capturedAt=now() - i * 15,
                    )

                for n in range(100):
                    for i in range(4):
                        await point(i, n)
                    if n % 5 == 2:
                        await send(
                            0,
                            type="command",
                            action="hold" if n % 10 == 2 else "fire",
                            sentAt=now(),
                        )
                    await asyncio.sleep(0.05)
                assert last[-1] == "director"
                mark[0] = time.perf_counter()
                for _ in range(12):
                    if switched.is_set():
                        break
                    for i in (1, 2, 3):
                        await point(i, 99)
                    try:
                        await asyncio.wait_for(switched.wait(), 0.05)
                    except TimeoutError:
                        pass
                switch = round((time.perf_counter() - mark[0]) * 1000, 2)
                assert switched.is_set()
                for w in clients:
                    await w.close()
                await asyncio.gather(*jobs)
                report = stats.summary()
                assert (
                    report["scoreSocketMs"]["n"] == 2000 and report["commandSocketMs"]["n"] == 400
                )
                report.update(app.state.relay.metrics.summary())
                report["failoverMsAfterSilence"] = switch
                report["environment"] = (
                    "local Python loopback, 4 TX + 20 RX, simulated frames, no device/DOM"
                )
                print(json.dumps(report, indent=2))
        finally:
            server.should_exit = True
            await task


if __name__ == "__main__":
    asyncio.run(benchmark())

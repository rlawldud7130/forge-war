import asyncio
import contextlib
import json
import mimetypes
import os
import secrets
import signal
import time
from collections import defaultdict, deque
from contextlib import asynccontextmanager
from pathlib import Path

import httpx
import psutil
from fastapi import Depends, FastAPI, HTTPException, Request, WebSocket, WebSocketDisconnect
from fastapi.exceptions import RequestValidationError
from fastapi.responses import FileResponse, JSONResponse
from fastapi.staticfiles import StaticFiles
from pydantic import ValidationError

from .models import (
    Auth,
    Command,
    Config,
    Login,
    Mode,
    Officer,
    Ping,
    Render,
    Role,
    Score,
    Settings,
    War,
    now,
)
from .relay import Peer, Relay
from .resources import Bonus, Column, Device, Entry, Owner, RowAction, Shift, Table, Values
from .store import Store, digest

ROOT = Path(__file__).resolve().parent.parent
BOARD_PARENT = "https://gptjyp-ops.github.io"
# The short address reaches the same relay through Cloudflare. PUBLIC_ORIGIN stays the direct one.
# Other sites live on other nddhub.link names, so only this exact name is allowed.
EXTRA_ORIGINS = ("https://forge.nddhub.link",)
DEVICE_COOKIE = "resource_key"


class Limit:
    def __init__(self):
        self.log = defaultdict(deque)

    def allow(self, key, count, seconds=60):
        at = time.monotonic()
        if len(self.log) > 4096:
            for k in list(self.log):
                if self.log[k][-1] < at - 60:
                    del self.log[k]
            if len(self.log) > 4096 and key not in self.log:
                return False
        q = self.log[key]
        while q and q[0] < at - seconds:
            q.popleft()
        if len(q) >= count:
            return False
        q.append(at)
        return True


def create_app(settings=None):
    cfg = settings or Settings.env()
    origins = {cfg.origin, *EXTRA_ORIGINS}
    sockets = " ".join(o.replace("http", "ws", 1) for o in sorted(origins))
    db = Store(cfg)
    relay = Relay(db)
    table = Table(db)
    limiter = Limit()
    started = time.monotonic()
    system = dict(cpu=0, ram=0, netIn=0, netOut=0, uptime=0)
    alive = set()

    async def monitor():
        # Opt-in destination. Never send user names, measurements or credentials.
        path = Path(cfg.db).parent / "recovery.json"
        if not cfg.restart:
            return
        try:
            attempts = json.loads(path.read_text(encoding="utf8")) if path.is_file() else []
            attempts = [a for a in attempts if now() - a < 300000]
            attempts.append(now())
            path.write_text(json.dumps(attempts), encoding="utf8")
            if len(attempts) == 4:
                db.log("5분 안에 네 차례 서버 시작. 관리자 점검이 필요합니다")
                endpoint = os.getenv("FAILURE_WEBHOOK", "")
                if endpoint.startswith("https://"):
                    async with httpx.AsyncClient(timeout=5, trust_env=False) as client:
                        (
                            await client.post(
                                endpoint,
                                json={
                                    "text": "포지마스터 서버가 반복 재시작 중입니다. DSM 로그를 확인하세요."
                                },
                            )
                        ).raise_for_status()
        except (OSError, ValueError, httpx.HTTPError):
            db.log("복구 알림 기록 또는 전달 실패")

    async def watch():
        traffic, tick = psutil.net_io_counters(), time.monotonic()
        last_cleanup = last_probe = tick
        while True:
            await asyncio.sleep(0.04)
            t, ms = time.monotonic(), now()
            relay.survey.tick()
            if t - tick >= 1:
                net = psutil.net_io_counters()
                system.update(
                    cpu=psutil.cpu_percent(),
                    ram=psutil.virtual_memory().percent,
                    netIn=max(0, round((net.bytes_recv - traffic.bytes_recv) / (t - tick))),
                    netOut=max(0, round((net.bytes_sent - traffic.bytes_sent) / (t - tick))),
                    uptime=int(t - started),
                )
                tick, traffic = t, net
                relay.publish()
                for p in list(relay.peers):
                    if p.expires <= ms or ms - p.last_msg > 16000:
                        with contextlib.suppress(Exception):
                            await p.socket.close(4401 if p.expires <= ms else 4408)
            else:
                relay.publish(False)
            if t - last_cleanup > 3600:
                last_cleanup = t
                await db.cleanup()

    @asynccontextmanager
    async def lifespan(app):
        await db.start()
        await table.start()
        await relay.restore()
        task = asyncio.create_task(watch())
        alive.add(task)
        notification = asyncio.create_task(monitor())
        try:
            yield
        finally:
            task.cancel()
            notification.cancel()
            await asyncio.gather(task, notification, return_exceptions=True)
            await db.close()

    app = FastAPI(lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)
    app.state.relay = relay

    @app.exception_handler(RequestValidationError)
    async def validation(request, exc):
        return JSONResponse({"detail": "입력한 항목의 형식과 범위를 확인하세요"}, 422)

    @app.middleware("http")
    async def guard(request, call_next):
        origin = request.headers.get("origin")
        if origin and origin not in origins:
            response = JSONResponse({"detail": "허용되지 않은 출처"}, 403)
        elif request.method == "POST" and not valid_length(request.headers.get("content-length", "")):
            response = JSONResponse({"detail": "요청 크기를 확인하세요"}, 413)
        elif not limiter.allow(("http", request.client.host), 240, 10):
            response = JSONResponse({"detail": "요청 한도 초과"}, 429)
        else:
            response = await call_next(request)
        # Match the handler, not the path alone: static files and error responses stay locked.
        is_board = request.scope.get("endpoint") is board and response.status_code == 200
        ancestors = BOARD_PARENT if is_board else "'none'"
        if not is_board:
            response.headers["X-Frame-Options"] = "DENY"
        response.headers.update(
            {
                "Cache-Control": "public, max-age=604800"
                if request.url.path.endswith(".woff2") and response.status_code == 200
                else "no-store",
                "X-Content-Type-Options": "nosniff",
                "Referrer-Policy": "no-referrer",
                "Content-Security-Policy": "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; connect-src 'self' "
                + sockets
                + f"; media-src 'self'; img-src 'self' data:; manifest-src 'self'; frame-ancestors {ancestors}; object-src 'none'; base-uri 'none'",
            }
        )
        return response

    def valid_length(length):
        return length.isdigit() and len(length) <= 7 and int(length) <= 65536

    async def authorized(request: Request):
        auth = request.headers.get("authorization", "")
        if auth.startswith("Bearer ") and len(auth) < 150:
            info = await db.user(auth[7:])
            if info:
                return info
        raise HTTPException(401, "다시 로그인하세요")

    async def admin(user=Depends(authorized)):
        if user["role"] != "admin":
            raise HTTPException(403, "관리자 전용입니다")
        return user

    @app.get("/healthz")
    async def health(request: Request):
        # Both the container health check and the supervisor use loopback.
        if request.client is None or request.client.host not in {"127.0.0.1", "::1"}:
            raise HTTPException(404)
        ok = not db.broken and not db.task.done() and all(not t.done() for t in alive)
        return JSONResponse(dict(ok=ok), status_code=200 if ok else 503)

    @app.post("/api/login")
    async def signin(data: Login, request: Request):
        ip = request.client.host
        if not limiter.allow(("auth", ip), 120):
            raise HTTPException(429, "로그인 시도가 잦습니다. 잠시 후 다시 시도하세요")
        session = await db.authenticate(data)
        return session

    @app.post("/api/guest")
    async def guest(request: Request):
        # DSM proxies every visitor through one address, so this limit is shared by the guild.
        if not limiter.allow(("guest", request.client.host), 120):
            raise HTTPException(429, "접속이 몰리고 있습니다. 잠시 후 다시 시도하세요")
        session = await db.guest()
        return session

    @app.get("/api/me")
    async def me(request: Request, user=Depends(authorized)):
        state = relay.state()
        return dict(
            active=state["active"],
            **{k: v for k, v in user.items() if k != "principal"}
        )

    @app.post("/api/logout")
    async def logout(request: Request, user=Depends(authorized)):
        token_hash = digest(request.headers["authorization"][7:])
        async with db.lock:
            await db.db.execute("DELETE FROM sessions WHERE digest=?", (token_hash,))
        for p in list(relay.peers):
            if p.token_hash == token_hash:
                p.expires = 0
                with contextlib.suppress(Exception):
                    await p.socket.close(4401)
        return {"ok": True}

    @app.get("/api/admin")
    async def dashboard(request: Request, user=Depends(admin)):
        return dict(
            system=system,
            state=relay.state(),
            senders=relay.senders(),
            metrics=relay.metrics.summary(),
            config=relay.config.model_dump(),
            onlineHistory=list(relay.survey.history),
            pending=relay.pending,
            **await db.reports()
        )

    @app.post("/api/admin/officer")
    async def officer(data: Officer, user=Depends(admin)):
        return dict(ok=True, code=await db.add_officer(data.label, data.code))

    @app.post("/api/admin/role")
    async def role(data: Role, user=Depends(admin)):
        code = await db.change_role(data.name, data.role)
        for p in list(relay.peers):
            if p.principal == data.name and p.role == "officer":
                p.role = "member"
                p.tx = False
                p.expires = 0
                with contextlib.suppress(Exception):
                    await p.socket.close(4401)
        return dict(ok=True, code=code) if code else dict(ok=True)

    @app.post("/api/admin/war")
    async def war(data: War, user=Depends(admin)):
        relay.new_war(data.guilds)
        return {"ok": True}

    @app.post("/api/admin/config")
    async def config(data: Config, user=Depends(admin)):
        relay.change_config(data)
        return {"ok": True}

    @app.post("/api/admin/restart")
    async def restart(user=Depends(admin)):
        if not cfg.restart or os.name != "posix":
            raise HTTPException(409, "컨테이너 환경에서만 재시작할 수 있습니다")
        asyncio.get_running_loop().call_later(0.7, os.kill, os.getpid(), signal.SIGTERM)
        return {"ok": True}

    async def officer_only(user=Depends(authorized)):
        if user["role"] not in ("officer", "admin"):
            raise HTTPException(403, "간부로 로그인해야 합니다")
        return user

    async def writer(request: Request, user=Depends(authorized)):
        if not limiter.allow(("resource", digest(request.headers["authorization"][7:])), 60):
            raise HTTPException(429, "저장이 너무 잦습니다. 잠시 후 다시 시도하세요")
        return user

    @app.get("/api/resources")
    async def resources(user=Depends(authorized)):
        return await table.view(user["role"] != "member")

    @app.post("/api/resources")
    async def save_resources(data: Entry, user=Depends(writer)):
        await table.save(data, user["role"] != "member")
        return {"ok": True}

    @app.post("/api/resources/mine")
    async def my_resources(data: Owner, user=Depends(writer)):
        return await table.mine(data.name, data.key)

    @app.post("/api/resources/shift")
    async def resource_shift(data: Shift, user=Depends(writer)):
        await table.shift(data)
        return {"ok": True}

    @app.post("/api/resources/device")
    async def resource_device(data: Device, request: Request, user=Depends(writer)):
        """Safari clears what a page stored after a week without a visit, but keeps a server cookie."""
        saved = request.cookies.get(DEVICE_COOKIE, "")
        key = data.key or (saved if 20 <= len(saved) <= 100 else secrets.token_hex(24))
        response = JSONResponse(dict(key=key))
        response.set_cookie(
            DEVICE_COOKIE,
            key,
            max_age=400 * 86400,
            path="/api/resources",
            secure=cfg.origin.startswith("https:"),
            httponly=True,
            samesite="strict",
        )
        return response

    @app.post("/api/resources/estimate")
    async def expected_points(data: Values, user=Depends(authorized)):
        return await table.estimate(data)

    @app.post("/api/resources/column")
    async def resource_column(data: Column, user=Depends(officer_only)):
        await table.column(data)
        return {"ok": True}

    @app.post("/api/resources/row")
    async def resource_row(data: RowAction, user=Depends(officer_only)):
        await table.row(data)
        return {"ok": True}

    @app.post("/api/resources/bonus")
    async def resource_bonus(data: Bonus, user=Depends(officer_only)):
        await table.bonus(data)
        return {"ok": True}

    @app.websocket("/ws")
    async def stream(ws: WebSocket):
        if ws.headers.get("origin", cfg.origin) not in origins or not limiter.allow(
            ("ws", ws.client.host), 150
        ):
            return await ws.close(4403)
        await ws.accept()
        peer = writer = None
        try:
            hello = await asyncio.wait_for(ws.receive_json(), 5)
            if not isinstance(hello, dict) or hello.pop("type", "") != "auth":
                db.log("연결 실패 · 첫 메시지가 인증이 아닙니다")
                return await ws.close(4401)
            login = Auth(**hello)
            user = await db.user(login.token)
            if not user:
                db.log("연결 실패 · 유효한 세션 없음")
                return await ws.close(4401)
            if (
                len(relay.peers) >= 300
                or sum(p.token_hash == digest(login.token) for p in relay.peers) >= 10
            ):
                return await ws.close(4429)
            peer = Peer(**user, token_hash=digest(login.token), socket=ws)
            relay.peers.add(peer)
            peer.put(
                dict(
                    type="hello",
                    name=peer.name,
                    role=peer.role,
                    serverAt=now(),
                    config=relay.config.model_dump(),
                    history=list(relay.history),
                    onlineHistory=list(relay.survey.history),
                ),
                True,
            )
            relay.set_mode(peer, login.tx, login.rx)
            writer = asyncio.create_task(peer.write())
            rate = Limit()
            while True:
                data = await ws.receive_text()
                if len(data) > 4096 or not rate.allow("m", 80, 1):
                    return await ws.close(4429)
                if now() >= peer.expires:
                    return await ws.close(4401)
                peer.last_msg = now()
                try:
                    obj = json.loads(data)
                    if not isinstance(obj, dict):
                        raise ValueError
                    kind = obj.pop("type", "")
                    if kind == "ping":
                        ping = Ping(**obj)
                        peer.rtt = ping.rtt
                        relay.metrics.add("rttMs", ping.rtt)
                        peer.put(dict(type="pong", at=ping.at, serverAt=now()))
                    elif kind == "mode":
                        m = Mode(**obj)
                        relay.set_mode(peer, m.tx, m.rx)
                    elif kind == "lost":
                        peer.seen = 0
                        relay.publish(False)
                    elif kind in ("score", "command"):
                        event = (Command if kind == "command" else Score)(**obj)
                        reason = relay.handle(peer, event, kind == "command")
                        peer.put(
                            dict(
                                type="ack",
                                seq=event.seq,
                                ok=not reason,
                                reason=reason or "",
                                serverAt=now(),
                            ),
                            kind == "command",
                        )
                    elif kind in ("surveyStart", "surveyCancel", "surveyDone"):
                        if not rate.allow("survey", 10, 5):
                            peer.put(dict(type="survey", ok=False, reason="요청이 너무 잦습니다"))
                        else:
                            relay.survey.request(peer, kind, obj)
                    elif kind == "roster":
                        if not rate.allow("survey", 10, 5):
                            peer.put(dict(type="roster", ok=False, reason="요청이 너무 잦습니다"))
                        else:
                            relay.survey.roster(peer, obj)
                    elif kind == "render":
                        relay.render(peer, Render(**obj))
                    else:
                        raise ValueError
                except (ValueError, TypeError, RecursionError):
                    peer.put(dict(type="error", reason="잘못된 메시지 형식"))
                    if not rate.allow("invalid", 6, 10):
                        return await ws.close(4400)
        except (
            WebSocketDisconnect,
            asyncio.TimeoutError,
            RuntimeError,
            ValueError,
            KeyError,
            RecursionError,
        ):
            with contextlib.suppress(Exception):
                await ws.close(4401 if not peer else 4400)
        finally:
            if writer:
                writer.cancel()
                await asyncio.gather(writer, return_exceptions=True)
            if peer:
                relay.peers.discard(peer)
                relay.publish()

    @app.get("/")
    async def board():
        return FileResponse(ROOT / "web/index.html")

    @app.get("/resources")
    async def resource_page():
        return FileResponse(ROOT / "web/resources.html")

    @app.get("/admin")
    async def admin_page():
        return FileResponse(ROOT / "web/admin.html")

    # Slim images do not know this type, and browsers would show the app file as text.
    mimetypes.add_type("application/vnd.android.package-archive", ".apk")
    app.mount("/static", StaticFiles(directory=ROOT / "web"))
    if cfg.fixture:
        folder = ROOT / "tests/ocr"
        if folder.is_dir():
            app.mount("/fixture", StaticFiles(directory=folder, html=True))
    return app

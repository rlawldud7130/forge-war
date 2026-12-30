import asyncio
import json
import time
from contextlib import contextmanager
import pytest
import pytest_asyncio
from starlette.websockets import WebSocketDisconnect
from pydantic import ValidationError
from fastapi.testclient import TestClient

from server.models import Settings, Config, Score, Command, now
from server.main import create_app
from server.store import Store
from server.relay import Relay, Peer, HEALTH_MS


def params(path):
    return Settings(
        str(path / "war.sqlite"),
        "testing-guildcode",
        "master",
        "test-password-long",
        "http://testserver",
    )


def join(r, name, role="member"):
    p = Peer(name, role, name, now() + 60000, tx=True)
    r.peers.add(p)
    return p


def update(r, p, left, right, age=3, confidence=0.98):
    stamp = max(p.capture + 1, now() - age)
    return r.handle(
        p,
        Score(
            seq=p.seq + 1,
            left=left,
            right=right,
            confidence=confidence,
            capturedAt=stamp,
            ocrMs=1.4,
            captureMs=0.3,
        ),
        False,
    )


@pytest.mark.asyncio
async def test_selection_dedup_and_restoration(tmp_path):
    db = Store(params(tmp_path))
    await db.start()
    try:
        r = Relay(db)
        await r.restore()
        first, second = join(r, "fast"), join(r, "slow")
        assert not update(r, first, 4000000, 2700000)
        assert not update(r, second, 4000000, 2700000, 90)
        assert len(r.history) == 1 and r.state()["primary"] == "fast"
        assert not update(r, second, 4000001, 2700001, 80)
        assert r.state()["score"]["left"] == 4000001
        assert update(r, first, 4000000, 2700000)
        assert r.state()["score"]["left"] == 4000001
        assert update(r, second, 4000002, 2700001, confidence=0.1)
        assert not r.state()["live"] and r.state()["lastSeen"]
        assert not update(r, first, 4000001, 2700001)
        assert update(r, second, 9000000, 2700001)
        assert r.state()["score"]["left"] == 4000001
        assert not update(r, first, 9000000, 2700001)
        assert r.state()["score"]["left"] == 9000000
        assert not update(r, second, 9000000, 2700001)
        first.seen = now() - HEALTH_MS - 1
        assert r.state()["primary"] == "slow"
        await db.q.join()
        restored = Relay(db)
        await restored.restore()
        assert restored.score == r.score and list(restored.history) == list(r.history)
        assert restored.state()["live"] is False
    finally:
        await db.close()


@pytest.mark.asyncio
async def test_ambiguous_reset_then_confirm(tmp_path):
    db = Store(params(tmp_path))
    await db.start()
    try:
        r = Relay(db)
        await r.restore()
        a, b = join(r, "officer", "officer"), join(r, "other")
        assert not update(r, a, 200000, 300000)
        assert not r.handle(a, Command(seq=2, sentAt=now(), action="fire"), True)
        assert r.command and r.command["action"] == "fire"
        assert update(r, b, 0, 0)
        assert r.war == 1 and r.command
        r.last_seen -= r.cfg.reset_gap * 1000 + 100
        assert update(r, b, 1, 3)
        assert r.pending and r.war == 1
        assert not update(r, a, 1, 3)
        assert r.war == 2 and not r.command and len(r.history) == 1
        assert update(r, b, 200000, 300000)
        await db.q.join()
        assert len((await db.reports())["wars"]) == 2
    finally:
        await db.close()


def wait_message(ws, kind, pred=lambda m: True):
    while True:
        m = ws.receive_json()
        if m["type"] == kind and pred(m):
            return m


def auth(client, name, code=None):
    result = client.post(
        "/api/login",
        json=dict(
            name=name,
            code=code or ("test-password-long" if name == "master" else "testing-guildcode"),
        ),
    )
    assert result.status_code == 200
    return result.json()["token"]


@contextmanager
def settled_websocket(client, path, **kwargs):
    """Let the application finish its disconnect cleanup before TestClient cancels its task."""
    relay = client.app.state.relay
    with client.websocket_connect(path, **kwargs) as sock:
        peer = None
        original_send = sock.send_json

        def send_json(message, *args, **options):
            nonlocal peer
            before = set(relay.peers)
            original_send(message, *args, **options)
            if message.get("type") == "auth":
                # These sessions authenticate one at a time, even when nested.
                deadline = time.monotonic() + 2
                while peer is None:
                    added = set(relay.peers) - before
                    if added:
                        assert len(added) == 1
                        peer = next(iter(added))
                    elif time.monotonic() >= deadline:
                        pytest.fail("WebSocket peer did not authenticate")
                    else:
                        time.sleep(0.01)

        sock.send_json = send_json
        try:
            yield sock
        finally:
            sock.close()
            deadline = time.monotonic() + 2
            while peer is not None and peer in relay.peers:
                if time.monotonic() >= deadline:
                    pytest.fail("WebSocket peer was not released after disconnect")
                time.sleep(0.01)


def ws_login(sock, token):
    sock.send_json(dict(type="auth", token=token, tx=True, rx=True))
    return wait_message(sock, "hello")


def test_roles_survey_and_record_isolation(tmp_path):
    cfg = params(tmp_path)
    with TestClient(create_app(cfg)) as client:
        token = auth(client, "master")
        member = auth(client, "ranger")
        admin = {"Authorization": "Bearer " + token}
        assert (
            client.get("/api/admin", headers={"Authorization": "Bearer " + member}).status_code
            == 403
        )
        assert (
            client.get(
                "/api/admin", headers={"Origin": "https://other.invalid", **admin}
            ).status_code
            == 403
        )
        with settled_websocket(client, "/ws") as a, settled_websocket(client, "/ws") as b:
            ws_login(a, token)
            ws_login(b, member)
            start = dict(type="surveyStart", war=1)
            b.send_json(start)
            assert not wait_message(b, "survey")["ok"]

            def change(role, target="officer"):
                users = client.get("/api/admin", headers=admin).json()["users"]
                key = next(u["id"] for u in users if u["name"] == "ranger" and u["role"] == target)
                r = client.post("/api/admin/role", headers=admin, json=dict(name=key, role=role))
                assert r.is_success
                return r.json().get("code")

            code = change("officer", "member")
            assert (
                client.get("/api/me", headers={"Authorization": "Bearer " + member}).json()["role"]
                == "member"
            )
            for name in ["master", "ranger", "", "☆", "ranger"]:
                assert (
                    client.post("/api/login", json=dict(name=name, code=cfg.code)).json()["role"]
                    == "member"
                )
            assert client.post("/api/login", json=dict(code=cfg.code)).json()["name"] == "길드원"
            assert (
                client.post("/api/login", json=dict(name="ranger", code="wrong")).status_code == 401
            )
            member = auth(client, "any nick", code)
        with settled_websocket(client, "/ws") as a, settled_websocket(client, "/ws") as b:
            ws_login(a, token)
            ws_login(b, member)
            b.send_json(start)
            ticket = wait_message(b, "survey")["ticket"]
            a.send_json(start)
            assert not wait_message(a, "survey")["ok"]
            b.send_json(dict(type="surveyCancel", ticket=ticket))
            assert wait_message(b, "survey")["phase"] == "cancelled"
            a.send_json(start)
            t = wait_message(a, "survey")["ticket"]
            bad = dict(
                type="surveyDone", ticket=t, online=5, total=50, unique=49, completedAt=now()
            )
            a.send_json(bad)
            assert not wait_message(a, "survey")["ok"]
            assert not client.get("/api/admin", headers=admin).json()["onlineHistory"]
            a.send_json(start)
            t = wait_message(a, "survey")["ticket"]
            a.send_json({**bad, "ticket": t, "unique": 50, "names": ["forbidden"]})
            assert not wait_message(a, "survey")["ok"]
            a.send_json(dict(type="command", action="fire", sentAt=now(), seq=1))
            assert wait_message(b, "state", lambda m: m["command"])["command"]["action"] == "fire"
            valid = {**bad, "ticket": t, "unique": 50, "completedAt": now()}
            a.send_json(valid)
            assert wait_message(a, "survey")["ok"]
            assert wait_message(b, "state", lambda m: m["online"])["online"]["online"] == 5
            a.send_json(valid)
            assert not wait_message(a, "survey")["ok"]
            replace_code = change("officer")
            assert replace_code != code
            assert client.post("/api/login", json=dict(name="ranger", code=code)).status_code == 401
            change("member")
            member = auth(client, "ranger")
        with settled_websocket(client, "/ws") as b:
            ws_login(b, member)
            b.send_json(dict(type="command", action="hold", seq=1, sentAt=now()))
            assert not wait_message(b, "ack")["ok"]
            with settled_websocket(client, "/ws") as c:
                assert ws_login(c, member)["onlineHistory"] == [[valid["completedAt"], 5, 50]]
                assert wait_message(c, "state")["command"]["action"] == "fire"
            bad_roi = {**Config().model_dump(), "left": [0.99, 0.1, 0.2, 0.2]}
            assert client.post("/api/admin/config", headers=admin, json=bad_roi).status_code == 422
    with TestClient(create_app(cfg)) as client:
        s = client.get("/api/admin", headers=admin).json()
        assert s["state"]["online"]["total"] == 50 and len(s["onlineHistory"]) == 1
        assert s["state"]["command"]["action"] == "fire"
        assert client.post(
            "/api/admin/war", headers=admin, json={"guilds": ["Blue", "Red"]}
        ).is_success
        s = client.get("/api/admin", headers=admin).json()
        assert s["state"]["online"] is None and not s["onlineHistory"] and not s["state"]["command"]
        assert client.post("/api/logout", headers=admin, json={}).is_success
        assert client.get("/api/admin", headers=admin).status_code == 401


def test_payload_validation():
    for value in (-1, True, "10", 10**10):
        with pytest.raises(ValidationError):
            Score(
                seq=1, left=value, right=0, confidence=0.9, capturedAt=now(), ocrMs=0, captureMs=0
            )
    with pytest.raises(ValidationError):
        Config(unchangedHeartbeatMs=900)
    with pytest.raises(ValidationError):
        Config(markers=[dict(x=2, y=0.5, color="#000000", tolerance=10)])


def test_only_public_board_allows_clan_manager_frame(tmp_path):
    parent = "https://gptjyp-ops.github.io"
    cfg = params(tmp_path)
    with TestClient(create_app(cfg)) as client:
        board = client.get("/", headers={"Sec-Fetch-Dest": "iframe"})
        assert board.status_code == 200
        assert "x-frame-options" not in board.headers
        policy = board.headers["content-security-policy"]
        assert policy.count("frame-ancestors") == 1
        assert f"frame-ancestors {parent};" in policy
        addresses = "ws://testserver wss://forge.nddhub.link"
        assert f"connect-src 'self' {addresses};" in policy
        assert "access-control-allow-origin" not in board.headers
        blocked = [
            client.get("/admin"),
            client.get("/static/admin.html"),
            client.get("/static/index.html"),
            client.get("/static/app.js"),
            client.get("/api/admin"),
            client.get("/missing"),
            client.post("/", json={}),
            client.post("/api/guest", json={}, headers={"Origin": parent}),
        ]
        assert blocked[-1].status_code == 403
        for response in blocked:
            assert response.headers["x-frame-options"] == "DENY"
            assert response.headers["content-security-policy"] == policy.replace(parent, "'none'")
            assert "access-control-allow-origin" not in response.headers
        with pytest.raises(WebSocketDisconnect) as closed:
            with settled_websocket(client, "/ws", headers={"Origin": parent}):
                pytest.fail("Parent site must not connect directly")
        assert closed.value.code == 4403
        guest = client.post("/api/guest", json={}, headers={"Origin": cfg.origin})
        assert guest.headers["x-frame-options"] == "DENY"
        with settled_websocket(client, "/ws", headers={"Origin": cfg.origin}) as ws:
            ws.send_json(dict(type="auth", token=guest.json()["token"], tx=False, rx=True))
            assert ws.receive_json()["role"] == "member"
            state = ws.receive_json()
            assert state["receivers"] == 1 and state["total"] == 0


def test_app_file_downloads_as_an_app(tmp_path):
    import mimetypes

    create_app(params(tmp_path))
    assert mimetypes.guess_type("forge-war.apk")[0] == "application/vnd.android.package-archive"


def test_external_web_origin(tmp_path):
    cfg = params(tmp_path)
    from dataclasses import replace

    url = "https://guild.example:8444"
    with TestClient(create_app(replace(cfg, origin=url)), base_url=url) as client:
        assert client.get("/healthz").status_code == 404
        assert client.get("/openapi.json").status_code == 404
        assert "wss://guild.example:8444" in client.get("/").headers["content-security-policy"]
        reply = client.post("/api/login", json={"code": cfg.code}, headers={"Origin": url})
        assert reply.status_code == 200
        token = reply.json()["token"]
        assert (
            client.post(
                "/api/login",
                json={"code": cfg.code},
                headers={"Origin": "https://guild.example:2001"},
            ).status_code
            == 403
        )
        with settled_websocket(client, "/ws", headers={"Origin": url}) as sock:
            assert ws_login(sock, token)["role"] == "member"


def test_logout_closes_sockets_and_team_count_is_gone(tmp_path):
    app = create_app(params(tmp_path))
    relay = app.state.relay
    with TestClient(app) as c:

        def login():
            return c.post("/api/login", json={"code": params(tmp_path).code}).json()["token"]

        a, b = login(), login()
        with settled_websocket(c, "/ws") as first, settled_websocket(c, "/ws") as other:
            for ws in [first, other]:
                ws.send_json(dict(type="auth", token=a, rx=True))
                assert ws.receive_json()["config"]["markers"] == []
                assert "teamOnline" not in ws.receive_json()
            assert c.post("/api/logout", headers={"Authorization": "Bearer " + b}).is_success
            assert "video" not in relay.state()
        page = c.get("/").text
        assert "teamOnline" not in page and "아군 온라인" not in page
        assert "pipBtn" not in page and "<input" not in page and "authForm" not in page
        assert c.post("/api/video/offer", json={}).status_code == 404
        assert Config(markers=[dict(x=0.1, y=0.2, color="#ffffff", tolerance=25)]).markers == []


def test_guest_access_and_officer_labels(tmp_path):
    cfg = params(tmp_path)
    with TestClient(create_app(cfg)) as c:

        def bearer(session):
            return {"Authorization": "Bearer " + session["token"]}

        a, b = (c.post("/api/guest", json={}).json() for _ in range(2))
        assert a["role"] == b["role"] == "member" and a["token"] != b["token"]
        me = c.get("/api/me", headers=bearer(a)).json()
        assert "teamOnline" not in me and me["name"].startswith("길드원 ")
        assert c.get("/api/admin", headers=bearer(a)).status_code == 403
        assert (
            c.post("/api/admin/officer", headers=bearer(a), json={"label": "x"}).status_code == 403
        )
        root = c.post("/api/login", json={"code": cfg.admin_code}).json()
        assert root["role"] == "admin" and root["name"] == "관리자"
        assert (
            c.post("/api/admin/officer", headers=bearer(root), json={"label": "  "}).status_code
            == 422
        )
        code = c.post("/api/admin/officer", headers=bearer(root), json={"label": "철수"}).json()[
            "code"
        ]
        # Version 0.1.3 still submits its default nickname.
        for body in ({"code": code}, {"code": code, "name": "길드원"}):
            officer = c.post("/api/login", json=body).json()
            assert officer["role"] == "officer" and officer["name"] == "철수"
        with settled_websocket(c, "/ws") as guest, settled_websocket(c, "/ws") as chief:
            ws_login(guest, a["token"])
            ws_login(chief, officer["token"])
            guest.send_json(dict(type="command", action="fire", seq=1, sentAt=now()))
            assert not wait_message(guest, "ack")["ok"]
            chief.send_json(dict(type="command", action="fire", seq=1, sentAt=now()))
            assert wait_message(guest, "state", lambda m: m["command"])["command"]["by"] == "철수"


def test_chosen_officer_code_and_guess_limit(tmp_path):
    cfg = params(tmp_path)
    with TestClient(create_app(cfg)) as c:

        def login(code):
            return c.post("/api/login", json={"code": code})

        root = {"Authorization": "Bearer " + login(cfg.admin_code).json()["token"]}

        def add(code):
            return c.post("/api/admin/officer", headers=root, json=dict(label="간부", code=code))

        easy = "sample-code"
        assert login(easy).status_code == 401
        assert add(easy).json()["code"] == easy
        for bad in ("short", "has space", "한글코드입니다", "officer_sample"):
            assert add(bad).status_code == 422
        for used in (easy, cfg.code, cfg.admin_code):
            assert add(used).status_code == 409
        issued = add(None).json()["code"]
        # Correct logins are never counted as guesses.
        for _ in range(25):
            session = login(easy).json()
            assert session["role"] == "officer" and session["name"] == "간부"
        replies = [login(f"guess-{i}").status_code for i in range(20)]
        assert replies == [401] * 19 + [429]
        # While blocked, a right code looks like a wrong one. Everything else keeps working.
        assert login(easy).status_code == 429
        assert login(issued).json()["role"] == "officer"
        assert login(cfg.admin_code).json()["role"] == "admin"
        head = {"Authorization": "Bearer " + session["token"]}
        assert c.get("/api/me", headers=head).json()["role"] == "officer"
        c.app.state.relay.db.guesses.clear()
        assert login(easy).status_code == 200
        users = c.get("/api/admin", headers=root).json()["users"]
        for user in users:
            if user["role"] == "officer":
                body = dict(name=user["id"], role="member")
                assert c.post("/api/admin/role", headers=root, json=body).status_code == 200
        assert login(easy).status_code == 401
        assert c.get("/api/me", headers=head).status_code == 401


def test_any_sender_reports_the_scrolled_roster(tmp_path):
    with TestClient(create_app(params(tmp_path))) as c:
        token = c.post("/api/guest", json={}).json()["token"]
        with settled_websocket(c, "/ws") as ws:
            ws_login(ws, token)

            def send(**change):
                ws.send_json(
                    {
                        **dict(
                            type="roster", war=1, online=7, total=50, seen=45, completedAt=now()
                        ),
                        **change,
                    }
                )
                return wait_message(ws, "roster")

            assert not send(seen=30)["ok"]
            assert not send(online=46)["ok"]
            assert not send(war=2)["ok"]
            assert not send(names=["forbidden"])["ok"]
            assert not send(completedAt=now() - 20000)["ok"]
            assert send()["ok"]
            online = wait_message(ws, "state", lambda m: m["online"])["online"]
            assert (online["online"], online["seen"], online["total"]) == (7, 45, 50)
            survey = c.app.state.relay.survey
            survey.latest["at"] -= 4000
            assert send(seen=50, online=8)["ok"]
            survey.latest["at"] -= 4000
            assert not send(seen=49)["ok"]
            ws.send_json(dict(type="mode", tx=False, rx=True))
            assert not send(seen=50)["ok"]


@pytest.mark.asyncio
async def test_one_sender_can_follow_a_large_change(tmp_path, monkeypatch):
    from server import relay as module

    db = Store(params(tmp_path))
    await db.start()
    clock = [now()]
    monkeypatch.setattr(module, "now", lambda: clock[0])
    try:
        r = Relay(db)
        await r.restore()
        solo = join(r, "solo")

        def report(peer, left, right):
            clock[0] += 200
            return r.handle(
                peer,
                Score(
                    seq=peer.seq + 1,
                    left=left,
                    right=right,
                    confidence=0.98,
                    capturedAt=clock[0] - 5,
                    ocrMs=1,
                    captureMs=1,
                ),
                False,
            )

        assert not report(solo, 4000000, 2700000)
        results = [report(solo, 9000000 + i * 10, 5000000) for i in range(8)]
        assert results[0] and results[4] and results[-1] is None
        assert r.score["left"] == 9000070
        # An erroneous high value heals after five steady seconds instead of blocking the war.
        results = [report(solo, 4100000, 2800000) for _ in range(27)]
        assert all(results[:25]) and results[-1] is None and r.war == 1
        # With another healthy witness, one sender alone cannot force the jump.
        other = join(r, "other")
        for _ in range(12):
            assert not report(other, 4100000, 2800000)
            assert report(solo, 7000000, 2800000)
        assert r.score["left"] == 4100000
        # Unstable digits never settle.
        other.tx = False
        assert all(report(solo, 7000000 if i % 2 else 900000000, 2800000) for i in range(40))
        # A new war needs the pause and keeps our guild name.
        clock[0] += r.cfg.reset_gap * 1000 + 1000
        results = [report(solo, 100 + i, 90) for i in range(28)]
        assert results[-1] is None and r.war == 2 and r.guilds[0] == "[KRE] ELITE KOR"
    finally:
        await db.close()


@pytest.mark.asyncio
async def test_clear_returns_to_normal_and_survives_restart(tmp_path):
    db = Store(params(tmp_path))
    await db.start()
    try:
        r = Relay(db)
        await r.restore()
        chief, member = join(r, "chief", "officer"), join(r, "member")
        stamp = now()

        def order(p, action, at):
            p.last_cmd = 0
            return r.handle(p, Command(seq=p.seq + 1, sentAt=at, action=action), True)

        assert not order(chief, "fire", stamp)
        assert order(member, "clear", stamp + 1) and r.command["action"] == "fire"
        assert not order(chief, "clear", stamp + 2)
        assert r.state()["command"] is None
        assert order(chief, "fire", stamp + 1)
        await db.q.join()
        again = Relay(db)
        await again.restore()
        assert again.command is None and again.last_order == stamp + 2
        assert [c["action"] for c in (await db.reports())["commands"]] == ["clear", "fire"]
        assert not order(chief, "hold", stamp + 3) and r.command["action"] == "hold"
    finally:
        await db.close()



class Week:
    """A relay on a clock that starts on Friday 2026-12-25 20:00 in Korea, day 4 of a war."""

    MINUTE, HOUR, DAY = 60000, 3600000, 86400000

    def __init__(self, relay, clock):
        self.relay, self.clock = relay, clock

    def wait(self, ms):
        self.clock[0] += ms

    def report(self, peer, left, right):
        self.wait(200)
        at = self.clock[0]
        score = Score(
            seq=peer.seq + 1,
            left=left,
            right=right,
            confidence=0.98,
            capturedAt=at - 5,
            ocrMs=1,
            captureMs=1,
        )
        return self.relay.handle(peer, score, False)

    def steady(self, peer, left, right, count=30):
        return [self.report(peer, left + i, right) for i in range(count)]


@pytest_asyncio.fixture
async def week(tmp_path, monkeypatch):
    from server import relay as module
    from server import survey

    clock = [1798196400000]
    for part in (module, survey):
        monkeypatch.setattr(part, "now", lambda: clock[0])
    db = Store(params(tmp_path))
    await db.start()
    r = Relay(db)
    await r.restore()
    yield Week(r, clock)
    await db.close()


def test_war_starts_on_tuesday_morning():
    from datetime import datetime
    from server.resources import KOREA, war_start

    def at(*parts):
        return int(datetime(*parts, tzinfo=KOREA).timestamp() * 1000)

    this, last = at(2026, 12, 29, 9), at(2026, 12, 22, 9)
    assert war_start(at(2026, 12, 29, 8, 59)) == last
    assert war_start(at(2026, 12, 28, 12)) == war_start(at(2026, 12, 27, 23)) == last
    assert war_start(this) == war_start(at(2027, 1, 4, 23)) == this


@pytest.mark.asyncio
@pytest.mark.parametrize("score", [(6000000, 5000000), (900000, 700000), (4500000, 90000)])
async def test_late_start_opens_the_new_war(week, score):
    r = week.relay
    solo, chief = join(r, "solo"), join(r, "chief", "officer")
    assert not week.report(solo, 4000000, 2700000)
    r.survey.save(7, 50, 50, week.clock[0])
    assert not r.handle(chief, Command(seq=1, sentAt=week.clock[0], action="fire"), True)
    # Monday still shows the finished war. Its last points are not a new war.
    week.wait(3 * week.DAY)
    assert week.steady(solo, 4000100, 2700000)[-1] is None and r.war == 1
    # The old screen left open past the start changes nothing either.
    week.wait(week.DAY)
    assert not week.report(solo, 4000129, 2700000) and r.war == 1
    # Thursday: nobody has sent this week, and the score is already large.
    week.wait(2 * week.DAY)
    assert r.command["action"] == "fire"
    results = week.steady(solo, *score)
    assert results[0] and results[-1] is None
    assert r.war == 2 and r.command is None and r.survey.latest is None
    assert r.guilds == ["[KRE] ELITE KOR", "상대 길드"]
    assert all(row[1] >= score[0] and row[2] == score[1] for row in r.history)
    assert not week.report(solo, score[0] + 100, score[1]) and r.war == 2
    await r.db.q.join()
    first = (await r.db.reports())["wars"][1]
    assert (first["left"], first["right"]) == (4000129, 2700000) and first["end"]
    kept = await r.db.read("SELECT kind FROM events WHERE war=1")
    assert {row["kind"] for row in kept} == {"score", "command", "online"}


@pytest.mark.asyncio
async def test_pauses_and_misreads_keep_the_war(week):
    r = week.relay
    solo = join(r, "solo")
    assert not week.report(solo, 4000000, 2700000)
    for pause in (week.MINUTE, 40 * week.MINUTE, week.DAY):
        week.wait(pause)
        left = r.score["left"] + 1000
        assert not week.report(solo, left, 2700000)
        # A few wrong digits right after a pause.
        assert all(week.steady(solo, 400, 27, 10))
        assert not week.report(solo, left, 2700000)
        assert r.war == 1 and r.score["left"] == left
    # In the next week a short or unstable misread is not enough. Two equal witnesses are.
    week.wait(4 * week.DAY)
    assert all(week.steady(solo, 900000, 700000, 10))
    assert not week.report(solo, left, 2700000)
    assert all(week.report(solo, 7000000 if i % 2 else 900, 800) for i in range(40))
    assert r.war == 1 and r.score["left"] == left
    assert week.report(solo, 900000, 700000)
    assert not week.report(join(r, "other"), 900000, 700000)
    assert r.war == 2 and len(r.history) == 1


@pytest.mark.asyncio
async def test_new_order_survives_the_late_switch_and_restart(week):
    r = week.relay
    solo, chief = join(r, "solo"), join(r, "chief", "officer")
    assert not week.report(solo, 4000000, 2700000)
    week.wait(6 * week.DAY)
    assert not r.handle(chief, Command(seq=1, sentAt=week.clock[0], action="hold"), True)
    await r.db.q.join()
    # The saved time of the last score decides, so a restart in between changes nothing.
    again = Relay(r.db)
    await again.restore()
    week.relay = again
    solo = join(again, "solo")
    assert week.steady(solo, 6000000, 5000000)[-1] is None
    assert again.war == 2 and again.command["action"] == "hold"
    await r.db.q.join()
    last = Relay(r.db)
    await last.restore()
    assert last.war == 2 and last.command["action"] == "hold" and last.score == again.score

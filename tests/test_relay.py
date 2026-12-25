import asyncio
import json
import pytest
from pydantic import ValidationError
from fastapi.testclient import TestClient

from server.models import Settings, Config, Score, Command, now
from server.main import create_app
from server.store import Store
from server.relay import Relay, Peer, HEALTH_MS


def params(path):
    return Settings(str(path/"war.sqlite"),"testing-guildcode","master","test-password-long","http://testserver")


def join(r, name, role="member"):
    p = Peer(name, role, name, now()+60000, tx=True)
    r.peers.add(p)
    return p


def update(r, p, left, right, age=3, confidence=.98):
    stamp = max(p.capture+1, now()-age)
    return r.handle(p, Score(seq=p.seq+1, left=left,right=right,confidence=confidence,
                             capturedAt=stamp,ocrMs=1.4,captureMs=.3),False)


@pytest.mark.asyncio
async def test_selection_dedup_and_restoration(tmp_path):
    db = Store(params(tmp_path))
    await db.start()
    try:
        r = Relay(db)
        await r.restore()
        first, second = join(r,"fast"), join(r,"slow")
        assert not update(r, first, 4000000, 2700000)
        assert not update(r, second,4000000,2700000,90)
        assert len(r.history) == 1 and r.state()["primary"] == "fast"
        assert not update(r, second,4000001,2700001,80)
        assert r.state()["score"]["left"] == 4000001
        assert update(r, first,4000000,2700000)
        assert r.state()["score"]["left"] == 4000001
        assert update(r, second,4000002,2700001,confidence=.1)
        assert not r.state()["live"] and r.state()["lastSeen"]
        assert not update(r, first,4000001,2700001)
        assert update(r, second,9000000,2700001)
        assert r.state()["score"]["left"] == 4000001
        assert not update(r, first,9000000,2700001)
        assert r.state()["score"]["left"] == 9000000
        assert not update(r, second,9000000,2700001)
        first.seen = now()-HEALTH_MS-1
        assert r.state()["primary"]=="slow"
        await db.q.join()
        restored = Relay(db)
        await restored.restore()
        assert restored.score == r.score and list(restored.history)==list(r.history)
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
        a,b = join(r,"officer","officer"), join(r,"other")
        assert not update(r,a,200000,300000)
        assert not r.handle(a, Command(seq=2,sentAt=now(),action="fire"),True)
        assert r.command and r.command["action"]=="fire"
        assert update(r,b,0,0)
        assert r.war==1 and r.command
        r.last_seen -= r.cfg.reset_gap*1000+100
        assert update(r,b,1,3)
        assert r.pending and r.war==1
        assert not update(r,a,1,3)
        assert r.war==2 and not r.command and len(r.history)==1
        assert update(r,b,200000,300000)
        await db.q.join()
        assert len((await db.reports())["wars"])==2
    finally:
        await db.close()


def wait_message(ws, kind, pred=lambda m:True):
    while True:
        m=ws.receive_json()
        if m["type"]==kind and pred(m):
            return m


def auth(client, name, code=None):
    result=client.post("/api/login",
                       json=dict(name=name,code=code or ("test-password-long" if name=="master" else "testing-guildcode")))
    assert result.status_code==200
    return result.json()["token"]


def ws_login(sock, token):
    sock.send_json(dict(type="auth", token=token, tx=True, rx=True))
    return wait_message(sock, "hello")


def test_roles_survey_and_record_isolation(tmp_path):
    cfg = params(tmp_path)
    with TestClient(create_app(cfg)) as client:
        token = auth(client, "master")
        member = auth(client, "ranger")
        admin = {"Authorization":"Bearer "+token}
        assert client.get("/api/admin",headers={"Authorization":"Bearer "+member}).status_code==403
        assert client.get("/api/admin",headers={"Origin":"https://other.invalid",**admin}).status_code==403
        with client.websocket_connect("/ws") as a, client.websocket_connect("/ws") as b:
            ws_login(a,token)
            ws_login(b,member)
            start=dict(type="surveyStart", war=1)
            b.send_json(start)
            assert not wait_message(b,"survey")["ok"]
            def change(role, target="officer"):
                users=client.get("/api/admin", headers=admin).json()["users"]
                key=next(u["id"] for u in users if u["name"]=="ranger" and u["role"]==target)
                r=client.post("/api/admin/role", headers=admin, json=dict(name=key, role=role))
                assert r.is_success
                return r.json().get("code")
            code=change("officer","member")
            assert client.get("/api/me", headers={"Authorization":"Bearer "+member}).json()["role"]=="member"
            for name in ["master","ranger","", "☆", "ranger"]:
                assert client.post("/api/login",json=dict(name=name,code=cfg.code)).json()["role"]=="member"
            assert client.post("/api/login",json=dict(code=cfg.code)).json()["name"]=="길드원"
            assert client.post("/api/login",json=dict(name="ranger",code="wrong")).status_code==401
            member=auth(client,"any nick",code)
        with client.websocket_connect("/ws") as a, client.websocket_connect("/ws") as b:
            ws_login(a,token)
            ws_login(b,member)
            b.send_json(start)
            ticket = wait_message(b,"survey")["ticket"]
            a.send_json(start)
            assert not wait_message(a,"survey")["ok"]
            b.send_json(dict(type="surveyCancel",ticket=ticket))
            assert wait_message(b,"survey")["phase"]=="cancelled"
            a.send_json(start)
            t=wait_message(a,"survey")["ticket"]
            bad=dict(type="surveyDone",ticket=t, online=5,total=50,unique=49,completedAt=now())
            a.send_json(bad)
            assert not wait_message(a,"survey")["ok"]
            assert not client.get("/api/admin", headers=admin).json()["onlineHistory"]
            a.send_json(start)
            t=wait_message(a,"survey")["ticket"]
            a.send_json({**bad, "ticket":t, "unique":50, "names":["forbidden"]})
            assert not wait_message(a,"survey")["ok"]
            a.send_json(dict(type="command", action="fire", sentAt=now(),seq=1))
            assert wait_message(b,"state",lambda m:m["command"])["command"]["action"]=="fire"
            valid={**bad, "ticket":t, "unique":50,"completedAt":now()}
            a.send_json(valid)
            assert wait_message(a,"survey")["ok"]
            assert wait_message(b,"state",lambda m:m["online"])["online"]["online"]==5
            a.send_json(valid)
            assert not wait_message(a,"survey")["ok"]
            replace_code=change("officer")
            assert replace_code!=code
            assert client.post("/api/login",json=dict(name="ranger",code=code)).status_code==401
            change("member")
            member=auth(client,"ranger")
        with client.websocket_connect("/ws") as b:
            ws_login(b,member)
            b.send_json(dict(type="command",action="hold",seq=1,sentAt=now()))
            assert not wait_message(b,"ack")["ok"]
            with client.websocket_connect("/ws") as c:
                assert ws_login(c,member)["onlineHistory"]==[[valid["completedAt"],5,50]]
                assert wait_message(c,"state")["command"]["action"]=="fire"
            bad_roi={**Config().model_dump(),"left":[0.99,.1,.2,.2]}
            assert client.post("/api/admin/config",headers=admin,json=bad_roi).status_code==422
    with TestClient(create_app(cfg)) as client:
        s=client.get("/api/admin",headers=admin).json()
        assert s["state"]["online"]["total"]==50 and len(s["onlineHistory"])==1
        assert s["state"]["command"]["action"]=="fire"
        assert client.post("/api/admin/war",headers=admin,json={"guilds":["Blue","Red"]}).is_success
        s=client.get("/api/admin",headers=admin).json()
        assert s["state"]["online"] is None and not s["onlineHistory"] and not s["state"]["command"]
        assert client.post("/api/logout",headers=admin,json={}).is_success
        assert client.get("/api/admin",headers=admin).status_code==401


def test_payload_validation():
    for value in (-1, True, "10", 10**10):
        with pytest.raises(ValidationError):
            Score(seq=1, left=value,right=0,confidence=.9,capturedAt=now(),ocrMs=0,captureMs=0)
    with pytest.raises(ValidationError):
        Config(unchangedHeartbeatMs=900)
    with pytest.raises(ValidationError):
        Config(markers=[dict(x=2,y=.5,color="#000000",tolerance=10)])

def test_external_web_origin(tmp_path):
    cfg = params(tmp_path)
    from dataclasses import replace
    url = "https://guild.example:8444"
    with TestClient(create_app(replace(cfg,origin=url)),base_url=url) as client:
        assert client.get("/healthz").status_code == 404
        assert client.get("/openapi.json").status_code == 404
        assert "wss://guild.example:8444" in client.get("/").headers["content-security-policy"]
        reply=client.post("/api/login",json={"code":cfg.code},headers={"Origin":url})
        assert reply.status_code==200
        token=reply.json()["token"]
        assert client.post("/api/login",json={"code":cfg.code},headers={"Origin":"https://guild.example:2001"}).status_code==403
        with client.websocket_connect("/ws",headers={"Origin":url}) as sock:
            assert ws_login(sock,token)["role"]=="member"


def test_live_logins_deduplicate_connections_and_remove_pip(tmp_path):
    app = create_app(params(tmp_path))
    relay = app.state.relay
    with TestClient(app) as c:
        def login():
            return c.post("/api/login", json={"code": params(tmp_path).code}).json()["token"]
        a, b = login(), login()
        assert relay.state()["teamOnline"] == 2
        with c.websocket_connect("/ws") as first, c.websocket_connect("/ws") as other:
            for ws in [first, other]:
                ws.send_json(dict(type="auth", token=a, rx=True))
                assert ws.receive_json()["config"]["markers"] == []
                assert ws.receive_json()["teamOnline"] == 2
            assert c.post("/api/logout", headers={"Authorization":"Bearer "+b}).is_success
            assert relay.state()["teamOnline"] == 1
            assert "video" not in relay.state()
        assert relay.state()["teamOnline"] == 0
        relay.touch_login("idle")
        assert relay.state(now()+17000)["teamOnline"] == 0
        assert "pipBtn" not in c.get("/").text
        assert c.post("/api/video/offer",json={}).status_code == 404
        assert Config(markers=[dict(x=0.1, y=0.2, color="#ffffff", tolerance=25)]).markers == []

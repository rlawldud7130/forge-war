import json
import sqlite3
from datetime import datetime

import pytest
from fastapi.testclient import TestClient

from server import resources
from server.main import create_app
from server.resources import KOREA, estimate, summons, war_day, week_start
from tests.test_relay import params, settled_websocket

SCAN = dict(skillTicket=26100, skillCost=160, skillCount=5, mountKey=18600, mountCost=42)
SCAN |= dict(mountCount=1, mountExtra=30, petMerge=123, mountMerge=0, eggShell=7, greenPotion=29)
KEY = "device-key-that-is-long"


def token(client, code=None):
    path, body = ("/api/login", dict(code=code)) if code else ("/api/guest", {})
    return dict(Authorization="Bearer " + client.post(path, json=body).json()["token"])


def test_expected_points():
    result = estimate(SCAN)
    assert result["parts"]["skill"] == dict(count=815, points=101_875)
    assert result["parts"]["mount"] == dict(count=574, points=344_400)
    assert result["parts"]["petMerge"]["points"] == 153_750
    assert result["points"] == 600_025
    assert estimate(SCAN, dict(skill=80, mount=80, petMerge=80, mountMerge=80))["points"] == 1_080_045
    assert estimate({}) == dict(parts={}, days={}, points=0, assumed=15)
    # The normal price is used until the button has been scanned.
    assert estimate(dict(skillTicket=400))["parts"]["skill"]["count"] == 10
    # A known discount replaces a price that was not scanned, and never lowers a scanned one.
    assert estimate(dict(skillTicket=400, skillDiscount=20))["parts"]["skill"]["count"] == 10
    assert estimate(dict(skillTicket=480, skillDiscount=20))["parts"]["skill"]["count"] == 15
    assert estimate(dict(mountKey=420, mountDiscount=15))["parts"]["mount"]["count"] == 10
    assert estimate(SCAN | dict(skillDiscount=20, mountDiscount=15)) == result


def test_points_of_each_war_day():
    result = estimate(SCAN)
    assert result["days"] == {1: 101_875, 2: 344_400, 3: 255_625, 4: 344_400, 5: 153_750}
    # Only what is known counts, and a day without any known action stays empty.
    assert estimate(dict(petMerge=2))["days"] == {3: 2500, 5: 2500}
    # Day and action bonuses add up. The total uses each resource once, on its better day.
    result = estimate(dict(petMerge=2), dict(petMerge=40, day5=40))
    assert result["days"] == {3: 3500, 5: 4500} and result["points"] == 4500
    # Extra eggs change the number of eggs, not the points.
    assert summons(dict(eggShell=1000, eggExtra=30), "egg", "eggShell") == 13


def test_table_ownership_and_officer_rights(tmp_path):
    with TestClient(create_app(params(tmp_path))) as c:
        guest, other = token(c), token(c)
        admin = token(c, "test-password-long")
        code = c.post("/api/admin/officer", json=dict(label="간부"), headers=admin).json()["code"]
        officer = token(c, code)

        def post(path, who, **body):
            return c.post("/api/resources" + path, json=body, headers=who)

        assert c.get("/api/resources").status_code == 401
        assert post("", guest, name=" NDD ", key=KEY, values=SCAN).status_code == 200
        view = c.get("/api/resources", headers=other).json()
        assert view["rows"][0]["name"] == "NDD" and "values" not in view["rows"][0]
        assert view["rows"][0]["cells"]["points"]["value"] == 600_025
        assert view["rows"][0]["cells"]["day3"]["value"] == 255_625
        assert [x["label"] for x in view["columns"]][:3] == ["예상 합계", "1일차", "2일차"]
        assert "deletedRows" not in view and not view["officer"]
        # Another device cannot change the row. The owner updates one value and keeps the rest.
        thief = "another-device-key-long"
        assert post("", other, name="NDD", key=thief, values=dict(petMerge=1)).status_code == 403
        assert not post("/mine", other, name="NDD", key=thief).json()["found"]
        assert post("", guest, name="NDD", key=KEY, values=dict(petMerge=1)).status_code == 200
        mine = post("/mine", guest, name="NDD", key=KEY).json()["values"]
        assert mine["petMerge"] == 1 and mine["skillTicket"] == 26100
        # Bad input
        assert post("", guest, name="", key=KEY, values=SCAN).status_code == 422
        assert post("", guest, name="A", key=KEY, values=dict(petMerge=-1)).status_code == 422
        assert post("", guest, name="A", key=KEY, values={}).status_code == 422
        # Only officers delete columns or rows, and both can be brought back.
        change = dict(key="eggShell", deleted=True)
        assert post("/column", guest, **change).status_code == 403
        assert post("/row", guest, name="NDD", action="delete").status_code == 403
        assert post("/bonus", guest, skill=1, mount=1, petMerge=1, mountMerge=1).status_code == 403
        assert post("/column", officer, **change).status_code == 200
        view = c.get("/api/resources", headers=guest).json()
        assert "eggShell" not in [x["key"] for x in view["columns"]]
        assert "eggShell" not in view["rows"][0]["cells"]
        view = c.get("/api/resources", headers=officer).json()
        assert view["deletedColumns"] == [dict(key="eggShell", label="알껍질")]
        assert post("/column", officer, key="eggShell", deleted=False).status_code == 200
        view = c.get("/api/resources", headers=guest).json()
        assert view["rows"][0]["cells"]["eggShell"]["value"] == 7
        assert post("/column", officer, key="name", deleted=True).status_code == 422
        assert post("/row", officer, name="NDD", action="delete").status_code == 200
        assert c.get("/api/resources", headers=guest).json()["rows"] == []
        assert c.get("/api/resources", headers=officer).json()["deletedRows"] == ["NDD"]
        assert post("/row", officer, name="NDD", action="restore").status_code == 200
        assert post("/row", officer, name="nobody", action="delete").status_code == 404
        # An officer corrects a row without taking it over. Unlocking lets a new phone register.
        assert post("", officer, name="NDD", key=thief, values=dict(petMerge=9)).status_code == 200
        assert post("/mine", guest, name="NDD", key=KEY).json()["values"]["petMerge"] == 9
        assert post("/row", officer, name="NDD", action="unlock").status_code == 200
        assert post("", other, name="NDD", key=thief, values=dict(petMerge=2)).status_code == 200
        assert post("", guest, name="NDD", key=KEY, values=dict(petMerge=3)).status_code == 403
        bonus = dict(skill=0, mount=0, petMerge=40, mountMerge=0)
        assert post("/bonus", officer, **bonus, day5=41).status_code == 422
        assert post("/bonus", officer, **bonus).status_code == 200
        assert post("/estimate", guest, petMerge=2).json()["points"] == 3500


def test_web_device_key_survives_cleared_storage(tmp_path):
    with TestClient(create_app(params(tmp_path))) as c:
        guest = token(c)

        def device(**body):
            return c.post("/api/resources/device", json=body, headers=guest)

        assert c.post("/api/resources/device", json={}).status_code == 401
        assert device(key="short").status_code == 422
        # A key made before this address existed is kept, and comes back once the page forgot it.
        first = device(key=KEY)
        assert first.json()["key"] == KEY and "HttpOnly" in first.headers["set-cookie"]
        assert device().json()["key"] == KEY
        c.cookies.clear()
        fresh = device().json()["key"]
        assert fresh != KEY and len(fresh) == 48 and device().json()["key"] == fresh


def test_short_address_is_allowed(tmp_path):
    with TestClient(create_app(params(tmp_path))) as c:

        def status(origin):
            return c.post("/api/guest", json={}, headers=dict(Origin=origin)).status_code

        assert status("http://testserver") == 200
        assert status("https://forge.nddhub.link") == 200
        # Other sites on the same domain stay separate.
        assert status("https://nddhub.link") == 403
        assert status("https://wiki.nddhub.link") == 403
        assert status("https://forge.nddhub.link.example.com") == 403
        assert "wss://forge.nddhub.link" in c.get("/").headers["content-security-policy"]
        session = c.post("/api/guest", json={}).json()["token"]
        with settled_websocket(c, "/ws", headers=dict(Origin="https://forge.nddhub.link")) as ws:
            ws.send_json(dict(type="auth", token=session, tx=False, rx=True))
            assert ws.receive_json()["type"] == "hello"


def test_missing_bonuses_count_as_fifteen_percent():
    # 200 tickets less 15% is 170 for five skills. 50 keys less 15% is 42 for a mount, and 15% more come out.
    result = estimate(dict(skillTicket=1700, mountKey=4200, petMerge=2))
    assert result["parts"]["skill"]["count"] == 50 and result["parts"]["mount"]["count"] == 115
    assert result["days"] == {1: 6250, 2: 69_000, 3: 8750, 4: 69_000, 5: 2500}
    assert result["assumed"] == 15
    # A scanned price already holds the discount. Only the extra summons are assumed then.
    scanned = dict(mountKey=500, mountCost=50, mountCount=1)
    assert estimate(scanned)["parts"]["mount"]["count"] == 11
    # Whoever entered any bonus, even zero, is calculated with exactly that.
    result = estimate(dict(skillTicket=1700, mountKey=4200, mountExtra=0))
    assert result["parts"]["skill"]["count"] == 40 and result["parts"]["mount"]["count"] == 84
    assert result["assumed"] is None


def korea(*args):
    return int(datetime(*args, tzinfo=KOREA).timestamp() * 1000)


def test_week_starts_on_monday_at_nine_in_korea():
    monday = korea(2027, 1, 4, 9)
    assert week_start(monday) == monday
    assert week_start(monday - 1) == korea(2026, 12, 28, 9)
    assert week_start(korea(2027, 1, 10, 23, 59)) == monday
    assert week_start(korea(2027, 1, 11, 8, 59)) == monday


@pytest.fixture
def clock(monkeypatch):
    """Only the table's clock moves, so sessions stay valid."""
    time = dict(now=korea(2026, 12, 30, 13))
    monkeypatch.setattr(resources, "now", lambda: time["now"])
    return time


def stored(tmp_path, sql):
    db = sqlite3.connect(tmp_path / "war.sqlite")
    try:
        return db.execute(sql).fetchall()
    finally:
        db.close()


def test_monday_clears_amounts_once_and_keeps_the_rest(tmp_path, clock):
    app = params(tmp_path)

    def post(c, name, values, key=KEY):
        body = dict(name=name, key=key, values=values)
        return c.post("/api/resources", json=body, headers=token(c)).status_code

    def rows(c):
        view = c.get("/api/resources", headers=token(c)).json()
        assert view["members"] == 50
        return {row["name"]: row for row in view["rows"]}

    with TestClient(create_app(app)) as c:
        assert post(c, "NDD", SCAN) == 200 and post(c, "둘째", dict(petMerge=5)) == 200
        clock["now"] = korea(2027, 1, 4, 8, 59)
        assert all(row["registered"] for row in rows(c).values())
        # The server keeps running over the reset. A write that comes first must not be cleared after it.
        clock["now"] = korea(2027, 1, 4, 9)
        assert post(c, "둘째", dict(petMerge=7)) == 200
        now = rows(c)
        assert now["둘째"]["registered"] and now["둘째"]["cells"]["petMerge"]["value"] == 7
        assert not now["NDD"]["registered"] and now["NDD"]["cells"]["points"]["value"] is None
        # Total bonus, prices and the lock stay.
        body = dict(name="NDD", key=KEY)
        mine = c.post("/api/resources/mine", json=body, headers=token(c)).json()["values"]
        assert mine == dict(skillCost=160, skillCount=5, mountCost=42, mountCount=1, mountExtra=30)
        assert post(c, "NDD", dict(petMerge=1), "another-device-key-long") == 403
        assert post(c, "NDD", dict(mountKey=420)) == 200
        assert rows(c)["NDD"]["cells"]["mount"]["count"] == 13
    # The values from before the reset are kept.
    old = {n: json.loads(d) for n, d in stored(tmp_path, "SELECT name,data FROM resource_weeks")}
    assert old == {"NDD": SCAN, "둘째": dict(petMerge=5)}
    # A restart in the same week clears nothing.
    with TestClient(create_app(app)) as c:
        assert all(row["registered"] for row in rows(c).values())
    # Switched off over two resets: cleared once at the next start.
    clock["now"] = korea(2027, 1, 20, 12)
    with TestClient(create_app(app)) as c:
        assert not any(row["registered"] for row in rows(c).values())
        assert post(c, "NDD", dict(petMerge=3)) == 200
    with TestClient(create_app(app)) as c:
        assert rows(c)["NDD"]["registered"]
    assert stored(tmp_path, "SELECT count(DISTINCT week),count(*) FROM resource_weeks") == [(2, 4)]


def test_first_start_with_the_reset_keeps_this_weeks_numbers(tmp_path, clock):
    app = params(tmp_path)
    with TestClient(create_app(app)) as c:
        body = dict(name="NDD", key=KEY, values=SCAN)
        assert c.post("/api/resources", json=body, headers=token(c)).status_code == 200
    # A database from the version before: no week noted, no archive.
    db = sqlite3.connect(tmp_path / "war.sqlite")
    db.executescript("DELETE FROM resource_settings; DROP TABLE resource_weeks;")
    db.close()
    with TestClient(create_app(app)) as c:
        view = c.get("/api/resources", headers=token(c)).json()
        assert view["rows"][0]["registered"]
        assert view["rows"][0]["cells"]["skill"]["value"] == 26100
        assert view["nextReset"] == korea(2027, 1, 4, 9)
        order = ["스킬 티켓", "알껍질", "펫 합성", "태엽", "탈것 합성", "녹색 물약"]
        assert [x["label"] for x in view["columns"]][6:12] == order


def test_failed_reset_changes_nothing_and_is_tried_again(tmp_path, clock, monkeypatch):
    with TestClient(create_app(params(tmp_path)), raise_server_exceptions=False) as c:
        guest = token(c)
        body = dict(name="NDD", key=KEY, values=SCAN)
        assert c.post("/api/resources", json=body, headers=guest).status_code == 200
        clock["now"] = korea(2027, 1, 4, 9)
        save = resources.Table.save_setting

        async def broken(*args):
            raise RuntimeError("disk")

        monkeypatch.setattr(resources.Table, "save_setting", broken)
        assert c.get("/api/resources", headers=guest).status_code == 500
        assert json.loads(stored(tmp_path, "SELECT data FROM resources")[0][0]) == SCAN
        assert stored(tmp_path, "SELECT * FROM resource_weeks") == []
        monkeypatch.setattr(resources.Table, "save_setting", save)
        view = c.get("/api/resources", headers=guest).json()
        assert not view["rows"][0]["registered"]


def test_war_day_starts_at_nine_and_tuesday_is_the_first():
    assert war_day(korea(2026, 12, 29, 9)) == (korea(2026, 12, 29, 9), 1)
    assert war_day(korea(2026, 12, 30, 8, 59)) == (korea(2026, 12, 29, 9), 1)
    assert [war_day(korea(2026, 12, d, 12))[1] for d in range(29, 32)] == [1, 2, 3]
    assert [war_day(korea(2027, 1, d, 12))[1] for d in range(1, 6)] == [4, 5, 6, None, 1]


def test_shift_signup(tmp_path, clock):
    with TestClient(create_app(params(tmp_path))) as c:
        guest = token(c)
        admin = token(c, "test-password-long")

        def post(path, who=guest, **body):
            return c.post("/api/resources" + path, json=body, headers=who).status_code

        def shifts():
            view = c.get("/api/resources", headers=guest).json()["shifts"]
            return view["day"], [tuple(p.values()) for p in view["am"]], [tuple(p.values()) for p in view["pm"]]

        other = "another-device-key-long"
        assert post("", name="NDD", key=KEY, values=SCAN) == 200
        assert post("", name="둘째", key=other, values=dict(mountMerge=1000)) == 200
        # Wednesday is day 2, so mounts count.
        assert shifts() == (2, [], [])
        assert post("/shift", name="NDD", key=KEY, shift="am") == 200
        assert post("/shift", name="둘째", key=other, shift="am") == 200
        assert shifts() == (2, [("둘째", 600_000), ("NDD", 344_400)], [])
        # The other half moves the player, the same one again changes nothing, null takes it back.
        assert post("/shift", name="NDD", key=KEY, shift="pm") == 200
        assert post("/shift", name="NDD", key=KEY, shift="pm") == 200
        assert shifts() == (2, [("둘째", 600_000)], [("NDD", 344_400)])
        assert post("/shift", name="둘째", key=other, shift=None) == 200
        assert shifts() == (2, [], [("NDD", 344_400)])
        # Only the owner of a stored nickname.
        assert post("/shift", name="NDD", key=other, shift="am") == 403
        assert post("/shift", name="nobody", key=KEY, shift="am") == 404
        assert post("/shift", name="NDD", key=KEY, shift="night") == 422
        assert post("/shift", name="NDD", key=KEY) == 422
        assert post("/shift", {}, name="NDD", key=KEY, shift="am") == 401
        # A deleted nickname leaves the list and comes back with it.
        assert post("/row", admin, name="NDD", action="delete") == 200
        assert shifts() == (2, [], [])
        assert post("/row", admin, name="NDD", action="restore") == 200
        # The list lasts until nine in the morning.
        clock["now"] = korea(2026, 12, 31, 8, 59)
        assert shifts() == (2, [], [("NDD", 344_400)])
        clock["now"] = korea(2026, 12, 31, 9)
        assert shifts() == (3, [], [])
        # Sunday lists names without points. Monday takes nobody.
        clock["now"] = korea(2027, 1, 3, 12)
        assert post("/shift", name="NDD", key=KEY, shift="am") == 200
        assert shifts() == (6, [("NDD", None)], [])
        clock["now"] = korea(2027, 1, 4, 12)
        assert post("/shift", name="NDD", key=KEY, shift="am") == 409
        assert shifts() == (None, [], [])

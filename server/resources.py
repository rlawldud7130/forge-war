"""Clan resource table and expected war points. Values come from the app's screen scan or by hand."""

import hmac
import json
import unicodedata

from fastapi import HTTPException
from pydantic import Field, field_validator

from .models import Strict, now
from .store import digest

# War points of game 2.13.0, listed by forgemaster.pro. Change them here, not in the app.
POINTS = dict(skill=125, mount=600, petMerge=1250, mountMerge=600)
BASE_COST = dict(skill=(200, 5), mount=(50, 1))

COLUMNS = dict(
    points="예상 점수",
    skill="스킬 티켓",
    mount="태엽",
    petMerge="펫 합성",
    mountMerge="탈것 합성",
    eggShell="알껍질",
    greenPotion="녹색 물약",
    at="갱신",
)
MAX_ROWS = 200

SCHEMA = """
CREATE TABLE IF NOT EXISTS resources(name TEXT PRIMARY KEY, key TEXT, data TEXT, at INTEGER,
                                     deleted INTEGER NOT NULL DEFAULT 0);
CREATE TABLE IF NOT EXISTS resource_settings(key TEXT PRIMARY KEY, value TEXT);
"""


def clean_name(value):
    text = unicodedata.normalize("NFC", value)
    text = " ".join("".join(c for c in text if c.isprintable()).split())
    if not 1 <= len(text) <= 20:
        raise ValueError("닉네임은 1~20자입니다")
    return text


Amount = Field(default=None, ge=0, le=1_000_000_000)
Cost = Field(default=None, ge=1, le=100_000)


class Values(Strict):
    skillTicket: int | None = Amount
    skillCost: int | None = Cost
    skillCount: int | None = Field(default=None, ge=1, le=1000)
    mountKey: int | None = Amount
    mountCost: int | None = Cost
    mountCount: int | None = Field(default=None, ge=1, le=1000)
    mountExtra: int | None = Field(default=None, ge=0, le=100)
    petMerge: int | None = Field(default=None, ge=0, le=100_000)
    mountMerge: int | None = Field(default=None, ge=0, le=100_000)
    eggShell: int | None = Amount
    greenPotion: int | None = Amount


class Entry(Strict):
    name: str = Field(max_length=80)
    key: str = Field(min_length=20, max_length=100)
    values: Values
    _name = field_validator("name")(clean_name)


class Owner(Strict):
    name: str = Field(max_length=80)
    key: str = Field(min_length=20, max_length=100)
    _name = field_validator("name")(clean_name)


class Column(Strict):
    key: str
    deleted: bool

    @field_validator("key")
    @classmethod
    def known(cls, value):
        if value not in COLUMNS:
            raise ValueError("없는 열입니다")
        return value


class RowAction(Strict):
    name: str = Field(max_length=80)
    action: str = Field(pattern="^(delete|restore|unlock)$")
    _name = field_validator("name")(clean_name)


class Bonus(Strict):
    skill: int = Field(ge=0, le=80)
    mount: int = Field(ge=0, le=80)
    petMerge: int = Field(ge=0, le=80)
    mountMerge: int = Field(ge=0, le=80)


NO_BONUS = dict(skill=0, mount=0, petMerge=0, mountMerge=0)


def estimate(values, bonus=NO_BONUS):
    """How many times each action is possible, and its points. Missing values stay out of the sum."""
    counts = {}
    for key, field in (("skill", "skillTicket"), ("mount", "mountKey")):
        have = values.get(field)
        if have is None:
            continue
        cost, count = values.get(key + "Cost"), values.get(key + "Count")
        if not cost or not count:
            cost, count = BASE_COST[key]
        counts[key] = have // cost * count
    if "mount" in counts:
        counts["mount"] = counts["mount"] * (100 + (values.get("mountExtra") or 0)) // 100
    for key in ("petMerge", "mountMerge"):
        if values.get(key) is not None:
            counts[key] = values[key]
    parts = {
        k: dict(count=n, points=n * POINTS[k] * (100 + bonus.get(k, 0)) // 100)
        for k, n in counts.items()
    }
    return dict(parts=parts, points=sum(p["points"] for p in parts.values()))


class Table:
    def __init__(self, store):
        self.store = store

    async def start(self):
        await self.store.db.executescript(SCHEMA)

    async def setting(self, key, default):
        rows = await self.store.read("SELECT value FROM resource_settings WHERE key=?", key)
        return json.loads(rows[0]["value"]) if rows else default

    async def save_setting(self, key, value):
        await self.store.db.execute(
            "INSERT OR REPLACE INTO resource_settings VALUES (?,?)", (key, json.dumps(value))
        )

    async def view(self, officer):
        async with self.store.lock:
            gone = set(await self.setting("deletedColumns", []))
            bonus = {**NO_BONUS, **await self.setting("bonus", {})}
            rows = await self.store.read("SELECT name,key,data,at,deleted FROM resources")
        shown = []
        for row in rows:
            if row["deleted"]:
                continue
            values = json.loads(row["data"])
            result = estimate(values, bonus)
            cells = dict(
                points=dict(value=result["points"] if result["parts"] else None),
                skill=dict(value=values.get("skillTicket"), **result["parts"].get("skill", {})),
                mount=dict(value=values.get("mountKey"), **result["parts"].get("mount", {})),
                petMerge=dict(value=values.get("petMerge"), **result["parts"].get("petMerge", {})),
                mountMerge=dict(
                    value=values.get("mountMerge"), **result["parts"].get("mountMerge", {})
                ),
                eggShell=dict(value=values.get("eggShell")),
                greenPotion=dict(value=values.get("greenPotion")),
                at=dict(value=row["at"]),
            )
            shown.append(
                dict(name=row["name"], cells={k: v for k, v in cells.items() if k not in gone})
                | (dict(values=values) if officer else {})
            )
        out = dict(
            columns=[dict(key=k, label=v) for k, v in COLUMNS.items() if k not in gone],
            rows=shown,
            bonus=bonus,
            officer=officer,
            serverAt=now(),
        )
        if officer:
            out["deletedColumns"] = [dict(key=k, label=v) for k, v in COLUMNS.items() if k in gone]
            out["deletedRows"] = sorted(r["name"] for r in rows if r["deleted"])
        return out

    async def mine(self, name, key):
        """The stored values of one row, only for the device that registered it."""
        async with self.store.lock:
            rows = await self.store.read(
                "SELECT data FROM resources WHERE name=? AND key=? AND deleted=0", name, digest(key)
            )
        return dict(found=bool(rows), values=json.loads(rows[0]["data"]) if rows else {})

    async def estimate(self, values):
        async with self.store.lock:
            bonus = {**NO_BONUS, **await self.setting("bonus", {})}
        return estimate(values.model_dump(exclude_none=True), bonus)

    async def save(self, entry, officer):
        """Unsent values keep their old amount, so one new scan never wipes the rest."""
        key = digest(entry.key)
        async with self.store.lock:
            rows = await self.store.read("SELECT * FROM resources WHERE name=?", entry.name)
            old = rows[0] if rows else None
            owner = old["key"] if old else None
            mine = owner is None or hmac.compare_digest(owner, key)
            if not mine and not officer:
                raise HTTPException(
                    403, "다른 기기에서 등록한 닉네임입니다. 간부에게 잠금 해제를 요청하세요"
                )
            if old is None:
                total = await self.store.read("SELECT count(*) AS n FROM resources")
                if total[0]["n"] >= MAX_ROWS:
                    raise HTTPException(409, "재화표가 가득 찼습니다. 간부에게 정리를 요청하세요")
            values = json.loads(old["data"]) if old else {}
            values.update(entry.values.model_dump(exclude_none=True))
            if not values:
                raise HTTPException(422, "올릴 숫자가 없습니다")
            # An officer who corrects another member's row does not take it over.
            keep = key if mine and not (officer and old and owner is None) else owner
            await self.store.db.execute(
                "INSERT OR REPLACE INTO resources VALUES (?,?,?,?,0)",
                (entry.name, keep, json.dumps(values), now()),
            )

    async def column(self, change):
        async with self.store.lock:
            gone = set(await self.setting("deletedColumns", []))
            (gone.add if change.deleted else gone.discard)(change.key)
            await self.save_setting("deletedColumns", sorted(gone))

    async def row(self, change):
        sql = dict(
            delete="UPDATE resources SET deleted=1 WHERE name=?",
            restore="UPDATE resources SET deleted=0 WHERE name=?",
            unlock="UPDATE resources SET key=NULL WHERE name=?",
        )[change.action]
        async with self.store.lock:
            done = await self.store.db.execute(sql, (change.name,))
            if not done.rowcount:
                raise HTTPException(404, "재화표에 없는 닉네임입니다")

    async def bonus(self, data):
        async with self.store.lock:
            await self.save_setting("bonus", data.model_dump())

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
BASE_COST = dict(skill=(200, 5), mount=(50, 1), egg=(100, 1))
# What scores on each war day. Every action counts on two days, but a resource is spent only once.
WAR_DAYS = {
    1: ("skill",),
    2: ("mount", "mountMerge"),
    3: ("skill", "petMerge"),
    4: ("mount", "mountMerge"),
    5: ("petMerge",),
}

COLUMNS = dict(
    points="예상 합계",
    **{f"day{day}": f"{day}일차" for day in WAR_DAYS},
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
    mountDiscount: int | None = Field(default=None, ge=0, le=90)
    skillDiscount: int | None = Field(default=None, ge=0, le=90)
    eggCost: int | None = Cost
    eggCount: int | None = Field(default=None, ge=1, le=1000)
    eggExtra: int | None = Field(default=None, ge=0, le=100)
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


class Device(Strict):
    key: str | None = Field(default=None, min_length=20, max_length=100)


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


Percent = Field(default=0, ge=0, le=40)


class Bonus(Strict):
    """Clan tech. An action's bonus and the bonus of the war day add up."""

    skill: int = Percent
    mount: int = Percent
    petMerge: int = Percent
    mountMerge: int = Percent
    day1: int = Percent
    day2: int = Percent
    day3: int = Percent
    day4: int = Percent
    day5: int = Percent


NO_BONUS = Bonus().model_dump()


def summons(values, key, field):
    """How many summons the amount pays for, with the extra ones of the tech tree."""
    have = values.get(field)
    if have is None:
        return None
    cost, count = values.get(key + "Cost"), values.get(key + "Count")
    if not cost or not count:
        # The scanned button already shows the lower price. The discount only replaces a missing one.
        cost, count = BASE_COST[key]
        cost = cost * (100 - (values.get(key + "Discount") or 0)) // 100
    return have // cost * count * (100 + (values.get(key + "Extra") or 0)) // 100


def estimate(values, bonus=NO_BONUS):
    """Counts and points of each action, points of each war day if everything it takes is spent that
    day, and the total with every resource spent once on its better day. Missing values stay out."""
    counts = dict(
        skill=summons(values, "skill", "skillTicket"),
        mount=summons(values, "mount", "mountKey"),
        petMerge=values.get("petMerge"),
        mountMerge=values.get("mountMerge"),
    )
    parts, days = {}, {}
    for day, actions in WAR_DAYS.items():
        for key in actions:
            if counts[key] is None:
                continue
            percent = 100 + bonus.get(key, 0) + bonus.get(f"day{day}", 0)
            points = counts[key] * POINTS[key] * percent // 100
            days[day] = days.get(day, 0) + points
            best = max(points, parts[key]["points"] if key in parts else 0)
            parts[key] = dict(count=counts[key], points=best)
    return dict(parts=parts, days=days, points=sum(p["points"] for p in parts.values()))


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
                **{f"day{day}": dict(value=result["days"].get(day)) for day in WAR_DAYS},
                skill=dict(value=values.get("skillTicket"), **result["parts"].get("skill", {})),
                mount=dict(value=values.get("mountKey"), **result["parts"].get("mount", {})),
                petMerge=dict(value=values.get("petMerge"), **result["parts"].get("petMerge", {})),
                mountMerge=dict(
                    value=values.get("mountMerge"), **result["parts"].get("mountMerge", {})
                ),
                eggShell=dict(
                    value=values.get("eggShell"), count=summons(values, "egg", "eggShell")
                ),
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

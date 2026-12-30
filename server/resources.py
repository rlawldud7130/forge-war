"""Clan resource table and expected war points. Values come from the app's screen scan or by hand."""

import hmac
import json
import unicodedata
from datetime import datetime, timedelta, timezone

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
    eggShell="알껍질",
    petMerge="펫 합성",
    mount="태엽",
    mountMerge="탈것 합성",
    greenPotion="녹색 물약",
    at="갱신",
)
MAX_ROWS = 200
MEMBERS = 50

# The table starts over every Monday. The game's day changes at midnight UTC, which is 09:00 in Korea.
KOREA = timezone(timedelta(hours=9))
RESET_WEEKDAY, RESET_HOUR = 0, 9
# Only what players collect starts over. Summon prices follow from the bonuses, so both stay.
AMOUNTS = ("skillTicket", "eggShell", "petMerge", "mountKey", "mountMerge", "greenPotion")
KEEP_WEEKS = 12
# Morning and afternoon sign-ups start over with the game's day. Resources score nothing on day 6, the
# attack day on Sunday. Monday only pays the rewards, so nobody signs up then.
SHIFTS = ("am", "pm")
KEEP_SHIFTS = 14 * 86400000

# Someone who entered none of the total bonuses counts as if each were this many percent.
BONUSES = ("mountExtra", "mountDiscount", "eggExtra", "skillDiscount")
ASSUMED_BONUS = 15

SCHEMA = """
CREATE TABLE IF NOT EXISTS resources(name TEXT PRIMARY KEY, key TEXT, data TEXT, at INTEGER,
                                     deleted INTEGER NOT NULL DEFAULT 0);
CREATE TABLE IF NOT EXISTS resource_weeks(week INTEGER, name TEXT, data TEXT, at INTEGER,
                                          PRIMARY KEY(week, name));
CREATE TABLE IF NOT EXISTS resource_shifts(day INTEGER, name TEXT, shift TEXT, at INTEGER,
                                           PRIMARY KEY(day, name));
CREATE TABLE IF NOT EXISTS resource_settings(key TEXT PRIMARY KEY, value TEXT);
"""


def week_start(at):
    """The last reset time at or before this moment, both in milliseconds."""
    local = datetime.fromtimestamp(at / 1000, KOREA)
    start = local.replace(hour=RESET_HOUR, minute=0, second=0, microsecond=0)
    start -= timedelta(days=(local.weekday() - RESET_WEEKDAY) % 7)
    if start > local:
        start -= timedelta(days=7)
    return int(start.timestamp() * 1000)


def war_day(at):
    """When the game's day began, and its number in the war: 1 on Tuesday to 6 on Sunday, else None."""
    local = datetime.fromtimestamp(at / 1000, KOREA) - timedelta(hours=RESET_HOUR)
    start = local.replace(hour=0, minute=0, second=0, microsecond=0) + timedelta(hours=RESET_HOUR)
    return int(start.timestamp() * 1000), local.weekday() or None


def war_start(at):
    """When day 1 of the current war began. Monday still belongs to the war that just ended."""
    start, day = war_day(at)
    return start - ((day or 7) - 1) * 86400000


def registered(values):
    return any(values.get(key) is not None for key in AMOUNTS)


def with_bonuses(values):
    """The values to calculate with, and whether the total bonuses in them are only assumed."""
    if any(values.get(key) is not None for key in BONUSES):
        return values, False
    return {**values, **dict.fromkeys(BONUSES, ASSUMED_BONUS)}, True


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


class Shift(Owner):
    """The state the player wants, so sending it twice changes nothing. None takes the sign-up back."""

    shift: str | None = Field(pattern="^(am|pm)$")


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
    values, assumed = with_bonuses(values)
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
    return dict(
        parts=parts,
        days=days,
        points=sum(p["points"] for p in parts.values()),
        assumed=ASSUMED_BONUS if assumed else None,
    )


class Table:
    def __init__(self, store):
        self.store = store

    async def start(self):
        await self.store.db.executescript(SCHEMA)
        async with self.store.lock:
            await self.roll()

    async def roll(self):
        """Start a new week if one has begun. The caller holds the lock, so no write slips in between.
        Everything is one transaction: a restart either sees the old week or the finished new one."""
        week = week_start(now())
        last = await self.setting("week", None)
        if last is not None and last >= week:
            return
        db = self.store.db
        await db.execute("BEGIN IMMEDIATE")
        try:
            # The first start only notes the week. What is in the table then belongs to it.
            if last is not None:
                await db.execute(
                    "INSERT OR REPLACE INTO resource_weeks SELECT ?,name,data,at FROM resources",
                    (last,),
                )
                for row in await self.store.read("SELECT name,data FROM resources"):
                    left = {k: v for k, v in json.loads(row["data"]).items() if k not in AMOUNTS}
                    await db.execute(
                        "UPDATE resources SET data=? WHERE name=?", (json.dumps(left), row["name"])
                    )
                await db.execute(
                    "DELETE FROM resource_weeks WHERE week<?", (week - KEEP_WEEKS * 7 * 86400000,)
                )
            await self.save_setting("week", week)
            await db.commit()
        except BaseException:
            await db.rollback()
            raise

    async def setting(self, key, default):
        rows = await self.store.read("SELECT value FROM resource_settings WHERE key=?", key)
        return json.loads(rows[0]["value"]) if rows else default

    async def save_setting(self, key, value):
        await self.store.db.execute(
            "INSERT OR REPLACE INTO resource_settings VALUES (?,?)", (key, json.dumps(value))
        )

    async def view(self, officer):
        async with self.store.lock:
            await self.roll()
            gone = set(await self.setting("deletedColumns", []))
            bonus = {**NO_BONUS, **await self.setting("bonus", {})}
            rows = await self.store.read("SELECT name,key,data,at,deleted FROM resources")
            start, day = war_day(now())
            picked = await self.store.read(
                "SELECT name,shift FROM resource_shifts WHERE day=?", start
            )
        picked = {row["name"]: row["shift"] for row in picked}
        shifts = {key: [] for key in SHIFTS}
        shown = []
        for row in rows:
            if row["deleted"]:
                continue
            values = json.loads(row["data"])
            result = estimate(values, bonus)
            if day and row["name"] in picked:
                shifts[picked[row["name"]]].append(
                    dict(name=row["name"], points=result["days"].get(day))
                )
            extra = with_bonuses(values)[0]
            cells = dict(
                points=dict(
                    value=result["points"] if result["parts"] else None, assumed=result["assumed"]
                ),
                **{f"day{day}": dict(value=result["days"].get(day)) for day in WAR_DAYS},
                skill=dict(value=values.get("skillTicket"), **result["parts"].get("skill", {})),
                mount=dict(value=values.get("mountKey"), **result["parts"].get("mount", {})),
                petMerge=dict(value=values.get("petMerge"), **result["parts"].get("petMerge", {})),
                mountMerge=dict(
                    value=values.get("mountMerge"), **result["parts"].get("mountMerge", {})
                ),
                eggShell=dict(
                    value=values.get("eggShell"), count=summons(extra, "egg", "eggShell")
                ),
                greenPotion=dict(value=values.get("greenPotion")),
                at=dict(value=row["at"]),
            )
            shown.append(
                dict(
                    name=row["name"],
                    registered=registered(values),
                    cells={k: v for k, v in cells.items() if k not in gone},
                )
                | (dict(values=values) if officer else {})
            )
        for people in shifts.values():
            people.sort(key=lambda x: (-(x["points"] or 0), x["name"]))
        out = dict(
            shifts=dict(day=day, **shifts),
            columns=[dict(key=k, label=v) for k, v in COLUMNS.items() if k not in gone],
            rows=shown,
            bonus=bonus,
            officer=officer,
            members=MEMBERS,
            nextReset=week_start(now()) + 7 * 86400000,
            serverAt=now(),
        )
        if officer:
            out["deletedColumns"] = [dict(key=k, label=v) for k, v in COLUMNS.items() if k in gone]
            out["deletedRows"] = sorted(r["name"] for r in rows if r["deleted"])
        return out

    async def mine(self, name, key):
        """The stored values of one row, only for the device that registered it."""
        async with self.store.lock:
            await self.roll()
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
            await self.roll()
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

    async def shift(self, data):
        """Sign up for one half of today. Only the device that owns the nickname can."""
        async with self.store.lock:
            start, day = war_day(now())
            if not day:
                raise HTTPException(409, "월요일은 전쟁이 없습니다. 화요일 오전 9시부터 지원할 수 있습니다")
            rows = await self.store.read(
                "SELECT key FROM resources WHERE name=? AND deleted=0", data.name
            )
            if not rows or rows[0]["key"] is None:
                raise HTTPException(404, "재화표에 없는 닉네임입니다. 내 재화를 먼저 저장하세요")
            if not hmac.compare_digest(rows[0]["key"], digest(data.key)):
                raise HTTPException(
                    403, "다른 기기에서 등록한 닉네임입니다. 간부에게 잠금 해제를 요청하세요"
                )
            db = self.store.db
            await db.execute("DELETE FROM resource_shifts WHERE day<?", (start - KEEP_SHIFTS,))
            if data.shift:
                await db.execute(
                    "INSERT OR REPLACE INTO resource_shifts VALUES (?,?,?,?)",
                    (start, data.name, data.shift, now()),
                )
            else:
                await db.execute(
                    "DELETE FROM resource_shifts WHERE day=? AND name=?", (start, data.name)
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

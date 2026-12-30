"""Only account management waits on SQLite. Game events are persisted in FIFO batches."""

import asyncio
import hashlib
import hmac
import json
import logging
import secrets
from collections import deque

import aiosqlite
from argon2 import PasswordHasher
from argon2.exceptions import VerificationError
from fastapi import HTTPException

from .models import now

SCHEMA = """
PRAGMA journal_mode=WAL;
PRAGMA busy_timeout=5000;
CREATE TABLE IF NOT EXISTS users(name TEXT PRIMARY KEY, hash TEXT, role TEXT);
CREATE TABLE IF NOT EXISTS sessions(digest TEXT PRIMARY KEY, name TEXT, expires INTEGER);
CREATE TABLE IF NOT EXISTS displayed(digest TEXT PRIMARY KEY, alias TEXT);
CREATE TABLE IF NOT EXISTS aliases(id TEXT PRIMARY KEY, alias TEXT);
CREATE TABLE IF NOT EXISTS wars(war INTEGER PRIMARY KEY, guilds TEXT, start INTEGER, end INTEGER,
                                score TEXT, command TEXT, lastSeen INTEGER);
CREATE TABLE IF NOT EXISTS events(id TEXT PRIMARY KEY, war INTEGER, at INTEGER, kind TEXT, payload TEXT);
CREATE INDEX IF NOT EXISTS by_war ON events(war,kind,at);
CREATE TABLE IF NOT EXISTS errors(at INTEGER, message TEXT);
CREATE TABLE IF NOT EXISTS settings(key TEXT PRIMARY KEY, value TEXT);
"""
# A code chosen by the administrator can be guessed, so wrong codes are limited for everyone together.
# The proxy hides the visitor's address. Issued officer_ codes are random and stay outside this limit.
GUESSES, GUESS_WINDOW = 20, 600000
ph = PasswordHasher(time_cost=2, memory_cost=32768, parallelism=1)


def digest(token):
    return hashlib.sha256(token.encode()).hexdigest()


class Store:
    def __init__(self, settings):
        self.cfg = settings
        self.q = asyncio.Queue(8192)
        self.lock = asyncio.Lock()
        self.slots = asyncio.Semaphore(2)
        self.broken = False
        self.errors = deque(maxlen=80)
        self.guesses = deque()

    async def read(self, query, *args):
        async with self.db.execute(query, args) as cur:
            return [dict(r) for r in await cur.fetchall()]

    async def start(self):
        self.db = await aiosqlite.connect(self.cfg.db, isolation_level=None)
        self.db.row_factory = aiosqlite.Row
        await self.db.executescript(SCHEMA)
        cfg = self.cfg
        admin = await self.read("SELECT name,hash FROM users WHERE role='admin'")
        if admin and admin[0]["name"] != cfg.admin:
            raise RuntimeError("기존 관리자 이름과 설정이 다릅니다")
        encoded = cfg.admin_code.startswith("encoded:")
        self.dummy = (
            cfg.admin_code[8:] if encoded else await asyncio.to_thread(ph.hash, cfg.admin_code)
        )
        if not admin:
            await self.db.execute("INSERT INTO users VALUES (?,?,'admin')", (cfg.admin, self.dummy))
        else:
            try:
                if encoded:
                    if self.dummy != admin[0]["hash"]:
                        raise VerificationError("rotated")
                else:
                    await asyncio.to_thread(ph.verify, admin[0]["hash"], cfg.admin_code)
            except VerificationError:
                await self.db.execute(
                    "UPDATE users SET hash=? WHERE name=?", (self.dummy, cfg.admin)
                )
                await self.db.execute("DELETE FROM sessions WHERE name=?", (cfg.admin,))
        await self.cleanup()
        self.errors.extend(
            await self.read("SELECT at,message FROM errors ORDER BY at DESC LIMIT 80")
        )
        self.task = asyncio.create_task(self.writer())

    async def cleanup(self):
        cutoff = now() - self.cfg.retention * 86400000
        async with self.lock:
            await self.db.execute("DELETE FROM sessions WHERE expires<=?", (now(),))
            await self.db.execute(
                "DELETE FROM displayed WHERE digest NOT IN (SELECT digest FROM sessions)"
            )
            await self.db.execute(
                "DELETE FROM events WHERE war IN (SELECT war FROM wars WHERE end<?)", (cutoff,)
            )
            await self.db.execute("DELETE FROM wars WHERE end<?", (cutoff,))
            await self.db.execute(
                "DELETE FROM errors WHERE at<? OR rowid NOT IN (SELECT rowid FROM errors ORDER BY rowid DESC LIMIT 1000)",
                (cutoff,),
            )

    async def authenticate(self, credentials):
        # Older apps still send a nickname. The label issued with an officer code is used instead.
        display, code = credentials.display, credentials.code
        guild = "sha256:" + digest(code) if self.cfg.code.startswith("sha256:") else code
        failure = HTTPException(401, "접속코드를 확인하세요")
        # Nicknames only label events. Authentication never compares a nickname.
        if hmac.compare_digest(guild.encode(), self.cfg.code.encode()):
            role, principal = "member", "m." + digest(display)[:24]
        else:
            issued, rows = code.startswith("officer_"), []
            while self.guesses and self.guesses[0] <= now() - GUESS_WINDOW:
                self.guesses.popleft()
            blocked = not issued and len(self.guesses) >= GUESSES
            if blocked:
                # A right officer code gets the same answer as a wrong one. The administrator still passes.
                failure = HTTPException(429, "틀린 코드가 많아 잠시 막았습니다. 10분 뒤 다시 시도하세요")
            else:
                stamp = now()
                if not issued:
                    # Counted before the check so that parallel guesses cannot slip through.
                    self.guesses.append(stamp)
                rows = await self.read(
                    "SELECT name,alias FROM users LEFT JOIN aliases ON id=name WHERE role='officer' AND hash=?",
                    digest(code),
                )
            if rows:
                role, principal = "officer", rows[0]["name"]
                if display == "길드원":
                    display = rows[0]["alias"] if rows[0]["alias"] not in (None, "길드원") else "간부"
            elif issued or not await self.is_admin(code):
                raise failure
            else:
                role, principal = "admin", self.cfg.admin
                if display == "길드원":
                    display = "관리자"
            if not issued and not blocked and stamp in self.guesses:
                self.guesses.remove(stamp)
        return await self.session(role, principal, display, code)

    async def is_admin(self, code):
        async with self.slots:
            try:
                return await asyncio.to_thread(ph.verify, self.dummy, code)
            except VerificationError:
                return False

    async def guest(self):
        """Open read/send access. A guest never receives command or administration rights."""
        return await self.session("member", "guest", f"길드원 {secrets.randbelow(9000)+1000}")

    async def session(self, role, principal, display, code=""):
        failure = HTTPException(401, "접속코드를 확인하세요")
        token = secrets.token_urlsafe(32)
        expires = now() + 7 * 86400000
        async with self.lock:
            if role == "member":
                await self.db.execute(
                    "INSERT OR IGNORE INTO users VALUES (?,NULL,'member')", (principal,)
                )
                await self.db.execute(
                    "INSERT OR REPLACE INTO aliases VALUES (?,?)",
                    (principal, display if code else "길드원"),
                )
            if role == "officer" and not await self.read(
                "SELECT 1 FROM users WHERE name=? AND hash=? AND role='officer'",
                principal,
                digest(code),
            ):
                raise failure
            await self.db.execute(
                "INSERT INTO sessions VALUES (?,?,?)", (digest(token), principal, expires)
            )
            await self.db.execute("INSERT INTO displayed VALUES (?,?)", (digest(token), display))
        return dict(token=token, name=display, role=role, expires=expires)

    async def add_officer(self, label, code=None):
        taken = HTTPException(409, "이미 쓰는 코드입니다. 다른 코드를 정하세요")
        if code:
            guild = "sha256:" + digest(code) if self.cfg.code.startswith("sha256:") else code
            if hmac.compare_digest(guild.encode(), self.cfg.code.encode()) or await self.is_admin(code):
                raise taken
        code, key = code or "officer_" + secrets.token_urlsafe(20), "o." + secrets.token_urlsafe(14)
        async with self.lock:
            await self.db.execute("BEGIN IMMEDIATE")
            try:
                if await self.read("SELECT 1 FROM users WHERE hash=?", digest(code)):
                    raise taken
                await self.db.execute(
                    "INSERT INTO users VALUES (?,?,'officer')", (key, digest(code))
                )
                await self.db.execute("INSERT INTO aliases VALUES (?,?)", (key, label))
                await self.db.commit()
            except BaseException:
                await self.db.rollback()
                raise
        return code

    async def change_role(self, principal, role):
        code = "officer_" + secrets.token_urlsafe(20) if role == "officer" else None
        async with self.lock:
            await self.db.execute("BEGIN IMMEDIATE")
            try:
                rows = await self.read(
                    "SELECT role,coalesce(alias,name) AS label FROM users LEFT JOIN aliases ON id=name WHERE name=? AND role!='admin'",
                    principal,
                )
                if not rows:
                    raise HTTPException(400, "변경 가능한 길드원을 선택하세요")
                old = rows[0]
                if old["role"] == "member" and code:
                    # Issue a separate capability. An existing shared-code session is never promoted.
                    key = "o." + secrets.token_urlsafe(14)
                    await self.db.execute(
                        "INSERT INTO users VALUES (?,?,'officer')", (key, digest(code))
                    )
                    await self.db.execute("INSERT INTO aliases VALUES (?,?)", (key, old["label"]))
                elif old["role"] == "officer":
                    await self.db.execute("DELETE FROM sessions WHERE name=?", (principal,))
                    if code:
                        await self.db.execute(
                            "UPDATE users SET hash=? WHERE name=?", (digest(code), principal)
                        )
                    else:
                        await self.db.execute("DELETE FROM users WHERE name=?", (principal,))
                        await self.db.execute("DELETE FROM aliases WHERE id=?", (principal,))
                await self.db.commit()
            except BaseException:
                await self.db.rollback()
                raise
        return code

    async def user(self, token):
        async with self.lock:
            rows = await self.read(
                """SELECT coalesce(alias,name) AS name,users.name AS principal,role,expires
                FROM sessions JOIN users USING(name) LEFT JOIN displayed USING(digest)
                WHERE digest=? AND expires>?""",
                digest(token),
                now(),
            )
        return rows[0] if rows else None

    def enqueue(self, sql, *args):
        self.q.put_nowait((sql, args))

    def log(self, message):
        if (
            not self.errors
            or self.errors[0]["message"] != message
            or now() - self.errors[0]["at"] > 5000
        ):
            stamp = now()
            self.errors.appendleft(dict(at=stamp, message=message))
            if not self.broken and self.q.qsize() < 8000:
                self.enqueue("INSERT INTO errors VALUES(?,?)", stamp, message)

    async def writer(self):
        while True:
            batch = [await self.q.get()]
            while not self.q.empty() and len(batch) < 100:
                batch.append(self.q.get_nowait())
            while True:
                async with self.lock:
                    try:
                        await self.db.execute("BEGIN IMMEDIATE")
                        for sql, args in batch:
                            await self.db.execute(sql, args)
                        await self.db.commit()
                        self.broken = False
                        break
                    except aiosqlite.Error:
                        await self.db.rollback()
                        self.broken = True
                        self.log("기록 저장 실패, 자동 재시도 중")
                        logging.exception("SQLite write failed")
                await asyncio.sleep(1)
            for _ in batch:
                self.q.task_done()

    async def close(self):
        try:
            await asyncio.wait_for(self.q.join(), 5)
        finally:
            self.task.cancel()
            await asyncio.gather(self.task, return_exceptions=True)
            await self.db.close()

    async def reports(self):
        wars = await self.read("SELECT * FROM wars ORDER BY war DESC LIMIT 100")
        for w in wars:
            s = json.loads(w.pop("score") or "{}")
            w.update(guilds=json.loads(w["guilds"]), left=s.get("left"), right=s.get("right"))
            w.pop("command")
        cmds = await self.read(
            "SELECT payload,war FROM events WHERE kind='command' ORDER BY rowid DESC LIMIT 100"
        )
        return dict(
            users=await self.read(
                "SELECT users.name AS id,coalesce(alias,name) AS name,role FROM users LEFT JOIN aliases ON id=name ORDER BY role,name"
            ),
            wars=wars,
            commands=[dict(**json.loads(r["payload"]), war=r["war"]) for r in cmds],
            errors=list(self.errors),
        )

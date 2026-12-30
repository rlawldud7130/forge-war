"""One single-threaded authority for the active war. No I/O on the score/command path."""

import asyncio
import json
import time
from collections import deque
from dataclasses import dataclass, field

from .models import Config, Metrics, OWN_GUILD, now, uid
from .resources import war_start
from .survey import Survey

HEALTH_MS = 420
REVIEW_MS = 2500
# One sender can settle a large change by repeating plausible scores for this long.
SOLO_JUMP_MS = 1200
SOLO_DROP_MS = 5000


@dataclass(eq=False)
class Peer:
    name: str
    role: str
    token_hash: str
    expires: int
    socket: object = None
    principal: str = ""
    tx: bool = False
    rx: bool = True
    seq: int = 0
    seen: int = 0
    capture: int = 0
    confidence: float = 0
    rtt: float = 0
    delay: float = 0
    ocr: float = 0
    cost: float = 0
    last_cmd: int = 0
    last_msg: int = field(default_factory=now)
    last_points: tuple = ()
    streak: tuple = ()  # started, last, reports, pair
    queue: deque = field(default_factory=deque)
    urgent: deque = field(default_factory=deque)
    wake: asyncio.Event = field(default_factory=asyncio.Event)
    rendered: deque = field(default_factory=lambda: deque(maxlen=128))
    latest: str = ""
    overloaded: bool = False

    def put(self, payload, urgent=False):
        if len(self.queue) + len(self.urgent) >= 96:
            self.overloaded = True
        else:
            (self.urgent if urgent else self.queue).append(
                json.dumps(payload, separators=(",", ":"))
            )
        self.wake.set()

    async def write(self):
        while True:
            await self.wake.wait()
            if self.overloaded:
                await self.socket.close(4429)
                return
            if self.urgent or self.queue:
                data = (self.urgent or self.queue).popleft()
            elif self.latest:
                data, self.latest = self.latest, ""
            else:
                self.wake.clear()
                continue
            await asyncio.wait_for(self.socket.send_text(data), 2)


class Relay:
    def __init__(self, store):
        self.db = store
        self.cfg = store.cfg
        self.config = Config()
        self.peers = set()
        self.war = 0
        self.history = deque(maxlen=360)
        self.metrics = Metrics()
        self.last_seen = self.saved_seen = self.started = 0
        self.score = self.command = self.pending = self.last_signature = None
        self.votes = {}
        self.events = {}
        self.last_switch = None
        self.last_order = 0
        self.guard = False
        self.survey = Survey(self)

    async def restore(self):
        rows = await self.db.read("SELECT value FROM settings WHERE key='ocr'")
        if rows:
            self.config = Config.model_validate_json(rows[0]["value"])
        rows = await self.db.read("SELECT * FROM wars WHERE end IS NULL ORDER BY war DESC LIMIT 1")
        if not rows:
            self.new_war([OWN_GUILD, "yomp'd [YOMP]"])
            return
        w = rows[0]
        self.war = w["war"]
        self.started = w["start"]
        await self.survey.restore()
        self.guilds = json.loads(w["guilds"])
        self.command = json.loads(w["command"] or "null")
        if self.command:
            self.last_order = self.command["sentAt"]
            if self.command["action"] == "clear":
                self.command = None
        self.score = json.loads(w["score"] or "null")
        self.last_seen = w["lastSeen"] or 0
        rows = await self.db.read(
            "SELECT payload FROM events WHERE war=? AND kind='score' ORDER BY rowid DESC LIMIT 360",
            self.war,
        )
        for row in reversed(rows):
            s = json.loads(row["payload"])
            self.history.append([s["at"], s["left"], s["right"]])

    def new_war(self, guilds, auto=False):
        at = now()
        # An order given since day 1 is meant for the war whose first score arrives only now.
        order, first = None, war_start(at)
        if auto and self.score["at"] < first and self.command and self.command["at"] >= first:
            order = self.command
        if self.war:
            self.db.enqueue("UPDATE wars SET end=? WHERE war=?", at, self.war)
        self.survey.release("전쟁이 변경되어 조사를 중지했습니다")
        self.survey = Survey(self)
        self.war += 1
        self.started = at
        self.guilds = guilds
        self.history.clear()
        self.votes.clear()
        self.events.clear()
        self.score = self.pending = None
        self.command = order
        self.last_seen = self.saved_seen = 0
        self.guard = auto
        for p in self.peers:
            p.seen = 0
            p.last_points = ()
            p.streak = ()
        self.db.enqueue(
            "INSERT INTO wars(war,guilds,start) VALUES(?,?,?)", self.war, json.dumps(guilds), at
        )
        if order:
            self.db.enqueue("UPDATE wars SET command=? WHERE war=?", json.dumps(order), self.war)
        self.publish()

    def change_config(self, config):
        self.config = config
        self.db.enqueue("INSERT OR REPLACE INTO settings VALUES('ocr',?)", config.model_dump_json())
        for p in self.peers:
            p.put(dict(type="config", config=config.model_dump()))
            p.seen = 0
        self.votes.clear()
        self.pending = None
        self.publish()

    def set_mode(self, p, tx, rx):
        if tx:
            for other in self.peers:
                if other is not p and other.tx and other.token_hash == p.token_hash:
                    other.tx = False
                    other.seen = 0
                    other.put(
                        dict(type="error", reason="같은 계정의 다른 기기에서 송신을 시작했습니다.")
                    )
        if p.tx != tx:
            p.seen = 0
        p.tx, p.rx = tx, rx
        self.publish()

    def healthy(self, p, at):
        return p.tx and p.seen > 0 and at - p.seen <= HEALTH_MS

    def status(self, at):
        tx = [p for p in self.peers if p.tx]
        ok = [p for p in tx if self.healthy(p, at)]
        # Observed capture-to-server time includes capture, recognition and network.
        best = min(
            ok,
            key=lambda p: (
                p.delay + 0.08 * (at - p.seen) + (1 - p.confidence) * 60 + 0.04 * p.rtt,
                p.name,
            ),
            default=None,
        )
        return len(tx), len(ok), sum(p.rx for p in self.peers), best.name if best else None

    def state(self, at=None):
        at = at or now()
        total, active, rx, primary = self.status(at)
        return dict(
            type="state",
            serverAt=at,
            war=self.war,
            guilds=self.guilds,
            score=self.score,
            command=self.command,
            active=active,
            total=total,
            receivers=rx,
            primary=primary,
            live=bool(active),
            lastSeen=self.last_seen or None,
            online=self.survey.latest,
            surveying=bool(self.survey.owner),
        )

    def senders(self):
        at = now()
        return [
            dict(
                name=p.name,
                healthy=self.healthy(p, at),
                rtt=p.rtt,
                ocrMs=p.ocr,
                captureMs=p.cost,
                delayMs=round(p.delay, 1),
                ageMs=at - p.seen if p.seen else None,
                confidence=p.confidence,
            )
            for p in self.peers
            if p.tx
        ]

    def publish(self, force=True, urgent=False):
        s = self.state()
        key = (s["total"], s["active"], s["receivers"], s["primary"])
        if not force and self.last_signature == key:
            return
        self.last_signature = key
        wire = json.dumps(s, separators=(",", ":"))
        for p in self.peers:
            if urgent:
                # Invalidate the waiting score snapshot so it cannot overwrite this command.
                p.latest = ""
                p.urgent.append(wire)
                if len(p.urgent) > 96:
                    p.overloaded = True
            else:
                p.latest = wire
            p.wake.set()

    def remember(self, kind, event):
        payload = json.dumps(event, separators=(",", ":"))
        self.db.enqueue(
            "INSERT INTO events VALUES(?,?,?,?,?)",
            event["id"],
            self.war,
            event["at"],
            kind,
            payload,
        )
        self.db.enqueue(
            "UPDATE wars SET " + kind + "=?,lastSeen=? WHERE war=?",
            payload,
            self.last_seen,
            self.war,
        )
        self.events[event["id"]] = (kind, event)
        if len(self.events) > 512:
            self.events.pop(next(iter(self.events)))

    def handle(self, p, event, is_command):
        start = time.perf_counter()
        at = now()
        if event.seq <= p.seq:
            return "중복된 전송"
        p.seq = event.seq
        if not p.tx:
            return "송신이 꺼져 있습니다"
        if self.db.q.qsize() > 8100:
            return "저장소 복구 중"
        kind = "command" if is_command else "score"
        if is_command:
            reason = self.order(p, event, at)
        else:
            reason = self.points(p, event, at)
            if reason:
                p.seen = 0
                self.publish(False)
        if reason:
            self.db.log(p.name + " · " + reason)
        self.metrics.add(kind + "ServerMs", (time.perf_counter() - start) * 1000)
        return reason

    def order(self, p, cmd, at):
        if p.role not in ("admin", "officer"):
            return "지휘 권한이 없습니다"
        if (
            at - p.last_cmd < 120
            or not -150 <= at - cmd.sentAt <= 2000
            or cmd.sentAt < self.started - 150
        ):
            return "만료되었거나 너무 잦은 명령"
        if cmd.sentAt <= self.last_order:
            return "이전 명령"
        p.last_cmd = at
        self.last_order = cmd.sentAt
        event = dict(id=uid(), action=cmd.action, by=p.name, at=at, sentAt=cmd.sentAt)
        # "clear" returns every screen to the normal state. It stays in the log.
        self.command = None if cmd.action == "clear" else event
        self.publish(urgent=True)
        self.remember("command", event)
        self.metrics.add("commandIngressMs", at - cmd.sentAt)
        return None

    def confirm(self, p, pair, at, reset):
        self.votes = {k: v for k, v in self.votes.items() if at - v[1] <= REVIEW_MS}
        # Guests share one principal, so each login is a separate witness.
        self.votes[p.token_hash or p.name] = (pair, at)
        self.pending = dict(left=pair[0], right=pair[1])
        if sum(v[0] == pair for v in self.votes.values()) < 2 and not self.settled(
            p, pair, at, SOLO_DROP_MS if reset else SOLO_JUMP_MS
        ):
            return False
        if reset:
            own = self.guilds[0] if self.guilds[0] != "우리 길드" else OWN_GUILD
            self.new_war([own, "상대 길드"], auto=True)
        return True

    def settled(self, p, pair, at, wait):
        """A lone sender keeps reporting a consistent score and no other sender disagrees."""
        old = p.streak
        steady = (
            old
            and at - old[1] <= 1000
            and all(0 <= b - a <= self.config.maxJump for a, b in zip(old[3], pair))
        )
        p.streak = (old[0], at, old[2] + 1, pair) if steady else (at, at, 1, pair)
        if any(o is not p and self.healthy(o, at) for o in self.peers):
            return False
        return at - p.streak[0] >= wait and p.streak[2] >= 5

    def points(self, p, s, at):
        age = at - s.capturedAt
        if (
            not -120 <= age <= 1000
            or s.capturedAt <= p.capture
            or s.capturedAt < self.started - 150
        ):
            return "오래된 점수 또는 기기 시각 오류"
        p.capture = s.capturedAt
        p.ocr, p.cost, p.confidence = s.ocrMs, s.captureMs, s.confidence
        if s.confidence < self.config.confidence:
            return "낮은 인식 신뢰도"
        pair = (s.left, s.right)
        previous = self.score
        current = (previous["left"], previous["right"]) if previous else None
        changed = pair != current
        if previous and changed and previous["at"] < war_start(at):
            # The saved score last moved before this week's war, so it belongs to the previous one.
            # Someone who starts late may already see a large score, higher or lower than the old one.
            if not self.confirm(p, pair, at, True):
                return "새 전쟁 교차 확인 중"
        elif previous and changed:
            delta = (s.left - current[0], s.right - current[1])
            if min(delta) < 0:
                reset = (
                    s.left < current[0]
                    and s.right < current[1]
                    and max(pair) <= self.config.maxJump
                    and max(pair) < min(current) * 0.1
                    and at - self.last_seen >= self.cfg.reset_gap * 1000
                )
                if not reset:
                    if max(delta) < 0 and at - self.last_seen > HEALTH_MS:
                        self.pending = dict(left=s.left, right=s.right)
                    # A wrong high reading must not block every later score.
                    if not self.settled(p, pair, at, SOLO_DROP_MS):
                        return "점수 감소, 전쟁 전환 확인 필요"
                elif not self.confirm(p, pair, at, True):
                    return "새 전쟁 교차 확인 중"
            elif s.capturedAt < previous["capturedAt"] - 100:
                return "지난 프레임"
            elif max(delta) > self.config.maxJump:
                if self.guard and at - self.started < 30000:
                    return "이전 전쟁 점수 차단"
                if not self.confirm(p, pair, at, False):
                    return "급격한 변화 교차 확인 중"
        delay = max(0, age)
        p.delay = 0.8 * p.delay + 0.2 * delay if p.seen else delay
        p.seen = self.last_seen = at
        p.last_points = pair
        p.streak = ()
        if changed:
            self.pending = None
            self.votes.clear()
            self.score = dict(
                id=uid(), left=s.left, right=s.right, at=at, capturedAt=s.capturedAt, delayMs=delay
            )
            self.history.append([at, s.left, s.right])
            self.publish()
            self.remember("score", self.score)
            self.saved_seen = at
        else:
            if at - self.saved_seen >= 10000:
                self.db.enqueue("UPDATE wars SET lastSeen=? WHERE war=?", at, self.war)
                self.saved_seen = at
            self.publish(False)
        for name, value in (
            ("captureMs", p.cost),
            ("ocrMs", p.ocr),
            ("scoreIngressMs", delay),
            ("scoreUplinkMs", delay - p.ocr - p.cost),
        ):
            self.metrics.add(name, value)
        return None

    def render(self, p, m):
        if m.id in p.rendered or m.id not in self.events or not p.rx:
            return
        kind, event = self.events[m.id]
        if kind != m.kind or m.at > now() + 150 or not 0 <= m.at - event["at"] <= 5000:
            return
        p.rendered.append(m.id)
        self.metrics.add(
            m.client + "." + kind + "DeliveryMs",
            m.at - event.get("capturedAt", event.get("sentAt")),
        )
        self.metrics.add(m.client + "." + kind + "DownlinkRenderMs", m.at - event["at"])

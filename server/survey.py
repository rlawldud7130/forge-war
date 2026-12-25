"""A bounded, connection-scoped survey lease. No names, rows or image fields accepted."""
import json
from collections import deque
from pydantic import Field, ValidationError
from .models import Strict, now, uid


class Start(Strict):
    war: int = Field(gt=0)


class Cancel(Strict):
    ticket: str = Field(max_length=32)


class Finished(Cancel):
    online: int = Field(ge=0, le=5000)
    total: int = Field(gt=0, le=5000)
    unique: int = Field(gt=0, le=5000)
    completedAt: int


class Survey:
    def __init__(self, relay):
        self.relay = relay
        self.history = deque(maxlen=240)
        self.latest = self.owner = None
        self.ticket = ""
        self.started = 0

    async def restore(self):
        rows = await self.relay.db.read("SELECT payload FROM events WHERE war=? AND kind='online' ORDER BY rowid DESC LIMIT 240", self.relay.war)
        for row in reversed(rows):
            self.latest = s = json.loads(row["payload"])
            self.history.append([s["at"], s["online"], s["total"]])

    def release(self, reason=None):
        owner = self.owner
        self.owner = None
        self.ticket = ""
        self.started = 0
        if owner and reason:
            owner.put(dict(type="survey", ok=False, reason=reason))
        if owner:
            self.relay.publish()

    def tick(self):
        p = self.owner
        if p and (p not in self.relay.peers or not p.tx or p.role not in ("admin", "officer")
                  or now()-self.started > 180000 or p.expires <= now()):
            self.release("조사가 만료되었거나 송신 권한이 변경되었습니다")

    def request(self, peer, kind, obj):
        try:
            msg = self._handle(peer, kind, obj)
        except (ValidationError, TypeError):
            msg = "인원과 입력 형식을 확인하세요"
        if msg:
            peer.put(dict(type="survey", ok=False, reason=msg))

    def _handle(self, peer, kind, obj):
        self.tick()
        at = now()
        if not peer.tx or peer.role not in ("admin", "officer"):
            return "송신 중인 간부만 조사할 수 있습니다"
        if kind == "surveyStart":
            req = Start(**obj)
            if req.war != self.relay.war:
                return "현재 전쟁이 아닙니다"
            if self.owner:
                return "이미 진행 중인 조사가 있습니다"
            if self.latest and at-self.latest["at"] < 5000:
                return "방금 완료된 조사가 있습니다"
            self.ticket, self.owner, self.started = uid(), peer, at
            peer.put(dict(type="survey", ok=True, phase="started", ticket=self.ticket))
            self.relay.publish()
            return
        if peer is not self.owner or obj.get("ticket") != self.ticket:
            return "유효한 조사 요청이 없습니다"
        if kind == "surveyCancel":
            Cancel(**obj)
            self.release()
            peer.put(dict(type="survey", ok=True, phase="cancelled"))
            return
        data = Finished(**obj)
        if (data.unique != data.total or data.online > data.total or data.completedAt < self.started-150
                or not -150 <= at-data.completedAt <= 10000 or self.relay.db.q.full()):
            self.release()
            return "미완료 또는 유효하지 않은 조사입니다. 이전 결과를 유지합니다"
        entry = dict(id=uid(), war=self.relay.war, online=data.online, total=data.total, at=data.completedAt)
        self.latest = entry
        self.history.append([entry["at"], entry["online"], entry["total"]])
        self.relay.db.enqueue("INSERT INTO events VALUES(?,?,?,?,?)", entry["id"], entry["war"], entry["at"], "online", json.dumps(entry))
        self.release()
        peer.put(dict(type="survey", ok=True, phase="done"))

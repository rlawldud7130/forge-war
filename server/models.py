import base64
import os
import re
import time
import secrets
import math
from collections import defaultdict, deque
from dataclasses import dataclass, field
from typing import Annotated, Literal

from pydantic import BaseModel, ConfigDict, Field, model_validator


def now():
    return time.time_ns() // 1_000_000


def uid():
    return secrets.token_urlsafe(12)


class Strict(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True, allow_inf_nan=False)


class Login(Strict):
    name: str = ""
    code: str = Field(min_length=1, max_length=128)

    @property
    def display(self):
        return "".join(c for c in self.name if c.isprintable()).strip()[:40] or "길드원"


OWN_GUILD = "[KRE] ELITE KOR"


class Officer(Strict):
    label: str = Field(min_length=1, max_length=40)
    code: str | None = Field(default=None, min_length=6, max_length=64, pattern=r"^[!-~]+$")

    @model_validator(mode="after")
    def clean(self):
        self.label = "".join(c for c in self.label if c.isprintable()).strip()
        if not self.label:
            raise ValueError("간부 이름을 입력하세요")
        if self.code and self.code.startswith("officer_"):
            raise ValueError("발급 코드와 같은 형식은 직접 정할 수 없습니다")
        return self


class Role(Strict):
    name: str
    role: Literal["officer", "member"]


class War(Strict):
    guilds: list[Annotated[str, Field(min_length=1, max_length=32)]] = Field(
        min_length=2, max_length=2
    )

    @model_validator(mode="after")
    def clean(self):
        self.guilds = [s.strip() for s in self.guilds]
        if any(not s or re.search(r"[<>\x00-\x1f]", s) for s in self.guilds):
            raise ValueError("길드 이름을 확인하세요")
        return self


Ratio = Annotated[float, Field(ge=0, le=1)]
Region = Annotated[list[Ratio], Field(min_length=4, max_length=4)]


class Marker(Strict):
    x: Ratio
    y: Ratio
    color: str = Field(pattern=r"^#[a-fA-F\d]{6}$")
    tolerance: int = Field(ge=0, le=442)


class Config(Strict):
    left: Region = [0.194, 0.143, 0.235, 0.022]
    right: Region = [0.583, 0.143, 0.231, 0.022]
    confidence: float = Field(0.8, ge=0.5, le=1)
    maxJump: int = Field(50000, ge=1, le=1000000000)
    fps: int = Field(20, ge=1, le=30)
    unchangedHeartbeatMs: int = Field(200, ge=100, le=300)
    stableFrames: int = Field(2, ge=1, le=8)
    threshold: int = Field(205, ge=0, le=255)
    invert: bool = True
    # Accept stored v1 profiles. Never pass color-based screen checks to clients.
    markers: list[Marker] = Field(default_factory=list, max_length=12)

    @model_validator(mode="after")
    def bounds(self):
        self.markers = []
        for x, y, w, h in [self.left, self.right]:
            if w < 0.005 or h < 0.001 or x + w > 1.000001 or y + h > 1.000001:
                raise ValueError("점수 영역이 화면을 벗어났습니다")
        return self


class Mode(Strict):
    tx: bool = False
    rx: bool = True


class Auth(Mode):
    token: str = Field(min_length=20, max_length=128)


class Ping(Strict):
    at: int
    rtt: float = Field(default=0, ge=0, le=60000)


class Render(Strict):
    kind: Literal["command", "score"]
    id: str
    at: int
    client: Literal["web", "android"]


class Event(Strict):
    seq: int = Field(gt=0, le=2**53 - 1)


Points = Annotated[int, Field(ge=0, le=9999999999)]


class Score(Event):
    left: Points
    right: Points
    confidence: Ratio
    capturedAt: int
    ocrMs: float = Field(ge=0, le=5000)
    captureMs: float = Field(ge=0, le=5000)


class Command(Event):
    action: Literal["hold", "fire", "clear"]
    sentAt: int


class Metrics:
    def __init__(self):
        self.values = defaultdict(lambda: deque(maxlen=4096))

    def add(self, key, value):
        if 0 <= value < 60000 and math.isfinite(value):
            self.values[key].append(value)

    def summary(self):
        result = {}
        for key, samples in self.values.items():
            a = sorted(samples)
            n = len(a)
            result[key] = dict(
                n=n,
                avg=round(sum(a) / n, 2),
                p95=round(a[math.ceil(n * 0.95) - 1], 2),
                p99=round(a[math.ceil(n * 0.99) - 1], 2),
            )
        return result


@dataclass(frozen=True)
class Settings:
    db: str
    code: str
    admin: str
    admin_code: str
    origin: str
    restart: bool = False
    fixture: bool = False
    retention: int = 90
    reset_gap: int = 1800

    @classmethod
    def env(cls):
        conf = cls(
            os.environ.get("DATABASE", "./war.sqlite"),
            os.environ.get("GUILD_CODE") or "sha256:" + os.environ["GUILD_DIGEST"],
            os.environ.get("ADMIN_NAME", "director"),
            os.environ.get("ADMIN_CODE")
            or "encoded:"
            + base64.b64decode(os.environ["ADMIN_VERIFIER_B64"], validate=True).decode(),
            os.environ["PUBLIC_ORIGIN"].rstrip("/"),
            os.getenv("RESTART_ENABLED") == "1",
            os.getenv("LOCAL_FIXTURE") == "1",
            int(os.getenv("RETENTION_DAYS", 90)),
            int(os.getenv("WAR_GAP_SECONDS", 1800)),
        )
        Login(name=conf.admin, code=conf.code)
        local = re.fullmatch(r"http://(localhost|127\.0\.0\.1)(:\d+)?", conf.origin)
        if not local and (not conf.origin.startswith("https://") or conf.fixture):
            raise ValueError("서비스에는 HTTPS 주소가 필요합니다")
        if len(conf.code) < 10 or len(conf.admin_code) < 14:
            raise ValueError("길드 코드와 관리자 코드의 길이를 확인하세요")
        if conf.reset_gap < 60 or not 1 <= conf.retention <= 3650:
            raise ValueError("보관 기간 또는 전쟁 간격 설정 오류")
        return conf

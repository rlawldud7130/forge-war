"""Local-only, ephemeral data. Not part of the NAS build."""

import asyncio
import tempfile
from pathlib import Path
import uvicorn
from fastapi.responses import FileResponse
from server.main import BOARD_PARENT, create_app
from server.models import Settings, Score, Command, now
from server.relay import Peer


async def run():
    with tempfile.TemporaryDirectory() as tmp:
        app = create_app(
            Settings(
                str(Path(tmp) / "preview.sqlite"),
                "example-code",
                "preview",
                "preview-board-2026",
                "http://127.0.0.1:18767",
            )
        )
        relay = app.state.relay

        @app.middleware("http")
        async def allow_local_fixture_frames(request, call_next):
            response = await call_next(request)
            response.headers["X-Frame-Options"] = "SAMEORIGIN"
            response.headers["Content-Security-Policy"] = response.headers.get(
                "Content-Security-Policy", ""
            ).replace(f"frame-ancestors {BOARD_PARENT}", "frame-ancestors 'self'")
            return response

        @app.get("/sizes")
        async def sizes():
            return FileResponse(Path(__file__).with_name("sizes.html"))

        @app.get("/report")
        async def report():
            return FileResponse(Path(__file__).resolve().parents[1] / "docs" / "latency.html")

        async def sample():
            while relay.war == 0:
                await asyncio.sleep(0.05)
            p = Peer("sample", "officer", "", now() + 3600000, tx=True, rx=False)
            n = 0
            while True:
                if not any(v.rx for v in relay.peers):
                    relay.peers.discard(p)
                    await asyncio.sleep(0.2)
                    continue
                p.last_msg = now()
                relay.peers.add(p)
                if n % 30 == 0:
                    survey = relay.survey
                    survey.request(p, "surveyStart", {"war": relay.war})
                    if survey.owner is p:
                        survey.request(
                            p,
                            "surveyDone",
                            dict(
                                ticket=survey.ticket,
                                online=[13, 21, 17, 30, 25][(n // 30) % 5],
                                total=50,
                                unique=50,
                                completedAt=now(),
                            ),
                        )
                    p.queue.clear()
                if n % 100 == 0:
                    relay.handle(
                        p,
                        Command(
                            seq=p.seq + 1, sentAt=now(), action="hold" if n % 200 == 0 else "fire"
                        ),
                        True,
                    )
                    p.urgent.clear()
                relay.handle(
                    p,
                    Score(
                        seq=p.seq + 1,
                        left=46353673 + n // 5 * 23545,
                        right=50165517 + n // 7 * 30125,
                        capturedAt=now() - 18,
                        confidence=0.99,
                        ocrMs=3,
                        captureMs=4,
                    ),
                    False,
                )
                n += 1
                await asyncio.sleep(0.2)

        task = asyncio.create_task(sample())
        try:
            await uvicorn.Server(
                uvicorn.Config(app, host="127.0.0.1", port=18767, access_log=False)
            ).serve()
        finally:
            task.cancel()


if __name__ == "__main__":
    asyncio.run(run())

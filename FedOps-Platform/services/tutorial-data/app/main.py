"""FedOps 튜토리얼 데이터 배포 API.

  GET  /tutorial/                          웹 페이지 (코드 발급 · 내 데이터 받기 버튼, 영어)
  GET  /tutorial/static/...                페이지 정적 파일 (FedOps 아이콘)
  POST /tutorial/api/codes                  코드 발급
  POST /tutorial/api/codes/{code}/dataset   다음 몫을 CSV 로 받기 (첫 요청 때 새로 3분할)
                                            파일 이름 dataset_<코드>_<몇 번째>.csv
  GET  /tutorial/api/codes/{code}           남은 몫 수 · 보관 기한
  GET  /tutorial/healthz

응답에는 **받는 사람 자신의 몫**과 그 행 수만 담는다. 다른 몫의 크기·클래스 비율은
어떤 응답·오류 메시지·로그에도 넣지 않는다.

환경변수
  DATASET_PATH            원본 CSV (기본: 서비스 폴더의 data/dataset.csv)
  LABEL_COLUMN            라벨 열 이름 (기본 target)
  DB_PATH                 SQLite 파일 (기본: 서비스 폴더의 var/codes.db)
  CODE_TTL_HOURS          보관 기한. 첫 데이터 요청 기준 (기본 24)
  PURGE_INTERVAL_SECONDS  만료 코드 정리 주기 (기본 600)
  PORT                    (__main__ 실행 시) 기본 8020
"""

from __future__ import annotations

import asyncio
import csv
import io
import logging
import os
from contextlib import asynccontextmanager, suppress
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path
from typing import Optional

from fastapi import FastAPI, HTTPException, Request
from fastapi.responses import HTMLResponse, RedirectResponse, Response
from fastapi.staticfiles import StaticFiles

from .split import SHARES
from .store import Exhausted, Store, UnknownCode, display, normalize

SERVICE_DIR = Path(__file__).resolve().parents[1]
STATIC_DIR = Path(__file__).resolve().parent / "static"
PAGE = STATIC_DIR / "index.html"
PREFIX = "/tutorial"
log = logging.getLogger("tutorial-data")


@dataclass
class Dataset:
    header: list[str]
    rows: list[list[str]]
    labels: list[str]


def load_dataset(path: Path, label_column: str) -> Dataset:
    with path.open(newline="", encoding="utf-8") as handle:
        reader = csv.reader(handle)
        header = next(reader)
        rows = [row for row in reader if row]
    if label_column not in header:
        raise ValueError(f"'{label_column}' 열이 없다: {path}")
    label_index = header.index(label_column)
    return Dataset(header, rows, [row[label_index] for row in rows])


def _iso(timestamp: float) -> str:
    return datetime.fromtimestamp(timestamp, timezone.utc).isoformat(timespec="seconds")


def create_app(
    dataset: Optional[Dataset] = None,
    store: Optional[Store] = None,
    purge_interval: Optional[float] = None,
) -> FastAPI:
    if dataset is None:
        dataset = load_dataset(
            Path(os.environ.get("DATASET_PATH", SERVICE_DIR / "data" / "dataset.csv")),
            os.environ.get("LABEL_COLUMN", "target"),
        )
    if store is None:
        store = Store(
            Path(os.environ.get("DB_PATH", SERVICE_DIR / "var" / "codes.db")),
            dataset.labels,
            ttl_seconds=float(os.environ.get("CODE_TTL_HOURS", "24")) * 3600,
        )
    if purge_interval is None:
        purge_interval = float(os.environ.get("PURGE_INTERVAL_SECONDS", "600"))
    ttl_hours = f"{store.ttl / 3600:g}"
    page = PAGE.read_text(encoding="utf-8")

    async def purge_forever() -> None:
        while True:
            try:
                deleted = await asyncio.to_thread(store.purge)
                if deleted:
                    log.info("만료 코드 %d개 삭제", deleted)
            except Exception:  # 정리 실패가 서비스를 멈추지 않게 한다
                log.exception("만료 코드 정리 실패")
            await asyncio.sleep(purge_interval)

    @asynccontextmanager
    async def lifespan(_: FastAPI):
        task = asyncio.create_task(purge_forever())
        yield
        task.cancel()
        with suppress(asyncio.CancelledError):
            await task

    app = FastAPI(
        title="FedOps Tutorial Data",
        lifespan=lifespan,
        docs_url=f"{PREFIX}/docs",
        redoc_url=None,
        openapi_url=f"{PREFIX}/openapi.json",
    )

    app.mount(f"{PREFIX}/static", StaticFiles(directory=STATIC_DIR), name="static")

    @app.get(f"{PREFIX}/", response_class=HTMLResponse, include_in_schema=False)
    def index() -> HTMLResponse:
        # 페이지는 몫을 소모하지 않는다. 데이터는 페이지의 버튼이 POST 로 받는다.
        return HTMLResponse(page, headers={"Cache-Control": "no-cache"})

    @app.get(PREFIX, include_in_schema=False)
    def index_redirect(request: Request) -> RedirectResponse:
        # 페이지의 상대 경로(api/...)가 /tutorial/ 기준으로 풀리도록 끝 슬래시를 붙인다.
        query = f"?{request.url.query}" if request.url.query else ""
        return RedirectResponse(f"{PREFIX}/{query}", status_code=302)

    @app.post(f"{PREFIX}/api/codes", status_code=201)
    def issue_code() -> dict:
        issued = store.issue()
        return {"code": display(issued.code), "expires_at": _iso(issued.expires_at)}

    @app.post(f"{PREFIX}/api/codes/{{code}}/dataset")
    def claim_dataset(code: str) -> Response:
        # 오류 메시지(detail)는 웹 페이지에 그대로 표시되므로 페이지와 같은 영어로 쓴다.
        try:
            claimed = store.claim(code)
        except UnknownCode:
            raise HTTPException(404, f"Unknown code, or it expired ({ttl_hours} hours after the first download). Check the code or ask for a new one.")
        except Exhausted:
            raise HTTPException(409, "All three shares for this code have been handed out. Ask your facilitator for a new code.")
        # 파일 이름에 코드와 몇 번째로 받은 몫인지 넣는다(참여자가 서로 헷갈리지 않게). Studio 에 넣을 때는 dataset.csv 로 바꾼다.
        filename = f"dataset_{display(normalize(code))}_{SHARES - claimed.remaining}.csv"
        buffer = io.StringIO()
        writer = csv.writer(buffer, lineterminator="\n")
        writer.writerow(dataset.header)
        writer.writerows(dataset.rows[index] for index in claimed.rows)
        return Response(
            buffer.getvalue(),
            media_type="text/csv; charset=utf-8",
            headers={
                "Content-Disposition": f'attachment; filename="{filename}"',
                "Cache-Control": "no-store",
                "X-Rows": str(len(claimed.rows)),
                "X-Remaining": str(claimed.remaining),
                "X-Expires-At": _iso(claimed.expires_at),
            },
        )

    @app.get(f"{PREFIX}/api/codes/{{code}}")
    def code_status(code: str) -> dict:
        try:
            status = store.status(code)
        except UnknownCode:
            raise HTTPException(404, "Unknown code, or it has expired.")
        return {"remaining": status.remaining, "expires_at": _iso(status.expires_at)}

    @app.get(f"{PREFIX}/healthz")
    def healthz() -> dict:
        return {"ok": True}

    return app


if __name__ == "__main__":
    import uvicorn

    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s")
    uvicorn.run(create_app(), host="0.0.0.0", port=int(os.environ.get("PORT", "8020")))

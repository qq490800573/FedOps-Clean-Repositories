"""코드와 분할 결과를 SQLite 에 보관한다.

분할 결과는 CSV 가 아니라 원본의 **행 번호**로만 저장한다(코드당 수 KB).
보관 기한은 코드의 첫 데이터 요청 시각 + TTL 이다. 발급만 하고 쓰지 않은 코드는
발급 시각 + TTL 이다. 기한이 지난 코드는 요청에 응답하지 않고, purge() 가 지운다.
"""

from __future__ import annotations

import json
import random
import secrets
import sqlite3
import time
from contextlib import closing, contextmanager
from dataclasses import dataclass
from pathlib import Path
from typing import Callable, Iterator, Optional, Sequence

from .split import SHARES, split

# 헷갈리는 글자(0/O, 1/I/L)를 뺀 31자. 8자리면 약 8.5×10¹¹ 가지다.
ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
CODE_LENGTH = 8

SCHEMA = """
CREATE TABLE IF NOT EXISTS codes (
    code             TEXT PRIMARY KEY,
    issued_at        REAL NOT NULL,
    first_request_at REAL,
    next_share       INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS shares (
    code TEXT NOT NULL REFERENCES codes(code) ON DELETE CASCADE,
    idx  INTEGER NOT NULL,
    rows TEXT NOT NULL,
    PRIMARY KEY (code, idx)
);
"""


def normalize(code: str) -> str:
    return code.replace("-", "").replace(" ", "").upper()


def display(code: str) -> str:
    return f"{code[:4]}-{code[4:]}"


class UnknownCode(Exception):
    """없는 코드이거나 보관 기한이 지났다."""


class Exhausted(Exception):
    """세 몫을 모두 나눠 줬다."""


@dataclass
class Issued:
    code: str
    expires_at: float


@dataclass
class Claimed:
    rows: list[int]
    remaining: int
    expires_at: float


@dataclass
class Status:
    remaining: int
    expires_at: float


class Store:
    def __init__(
        self,
        path: Path,
        labels: Sequence[str],
        ttl_seconds: float,
        clock: Callable[[], float] = time.time,
        rng: Optional[random.Random] = None,
    ) -> None:
        self.path = path
        self.labels = labels
        self.ttl = ttl_seconds
        self.clock = clock
        self.rng = rng or random.SystemRandom()
        path.parent.mkdir(parents=True, exist_ok=True)
        with self._connect() as conn:
            conn.executescript(SCHEMA)

    @contextmanager
    def _connect(self) -> Iterator[sqlite3.Connection]:
        # autocommit 모드. 여러 문장을 묶어야 하는 claim() 만 BEGIN IMMEDIATE 로 트랜잭션을 연다.
        with closing(sqlite3.connect(self.path, timeout=10, isolation_level=None)) as conn:
            conn.execute("PRAGMA foreign_keys = ON")
            yield conn

    def _expires_at(self, issued_at: float, first_request_at: Optional[float]) -> float:
        return (first_request_at if first_request_at is not None else issued_at) + self.ttl

    def _live(self, conn: sqlite3.Connection, code: str) -> tuple[float, Optional[float], int]:
        row = conn.execute(
            "SELECT issued_at, first_request_at, next_share FROM codes WHERE code = ?", (code,)
        ).fetchone()
        if row is None or self._expires_at(row[0], row[1]) <= self.clock():
            raise UnknownCode(code)
        return row

    def issue(self) -> Issued:
        now = self.clock()
        with self._connect() as conn:
            while True:
                code = "".join(secrets.choice(ALPHABET) for _ in range(CODE_LENGTH))
                try:
                    conn.execute("INSERT INTO codes (code, issued_at) VALUES (?, ?)", (code, now))
                except sqlite3.IntegrityError:
                    continue  # 드물게 겹치면 다시 뽑는다
                return Issued(code, now + self.ttl)

    def claim(self, code: str) -> Claimed:
        """다음 몫을 하나 내준다. 코드의 첫 요청이면 이때 새로 분할한다."""
        code = normalize(code)
        with self._connect() as conn:
            conn.execute("BEGIN IMMEDIATE")  # 동시 요청이 같은 몫을 받지 않도록 직렬화
            try:
                issued_at, first_request_at, next_share = self._live(conn, code)
                if next_share >= SHARES:
                    raise Exhausted(code)
                if first_request_at is None:
                    first_request_at = self.clock()
                    shares = split(self.labels, self.rng)
                    conn.executemany(
                        "INSERT INTO shares (code, idx, rows) VALUES (?, ?, ?)",
                        [(code, idx, json.dumps(rows)) for idx, rows in enumerate(shares)],
                    )
                    conn.execute(
                        "UPDATE codes SET first_request_at = ? WHERE code = ?",
                        (first_request_at, code),
                    )
                (rows_json,) = conn.execute(
                    "SELECT rows FROM shares WHERE code = ? AND idx = ?", (code, next_share)
                ).fetchone()
                conn.execute("UPDATE codes SET next_share = ? WHERE code = ?", (next_share + 1, code))
            except BaseException:
                conn.execute("ROLLBACK")
                raise
            conn.execute("COMMIT")
        return Claimed(
            rows=json.loads(rows_json),
            remaining=SHARES - next_share - 1,
            expires_at=self._expires_at(issued_at, first_request_at),
        )

    def status(self, code: str) -> Status:
        with self._connect() as conn:
            issued_at, first_request_at, next_share = self._live(conn, normalize(code))
        return Status(SHARES - next_share, self._expires_at(issued_at, first_request_at))

    def purge(self) -> int:
        """보관 기한이 지난 코드와 분할 결과를 지운다. 지운 코드 수를 돌려준다."""
        cutoff = self.clock() - self.ttl
        with self._connect() as conn:
            return conn.execute(
                "DELETE FROM codes WHERE COALESCE(first_request_at, issued_at) <= ?", (cutoff,)
            ).rowcount

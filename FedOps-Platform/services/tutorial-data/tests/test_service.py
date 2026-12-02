"""튜토리얼 데이터 배포 서비스 테스트. 오프라인, 표준 unittest.

  python -m unittest discover -s services/tutorial-data/tests -v
  SPLIT_TRIALS=10000 python -m unittest ...   # 분할 시뮬레이션 횟수 (기본 1000)
"""

from __future__ import annotations

import csv
import io
import os
import random
import sys
import tempfile
import threading
import unittest
from collections import Counter
from pathlib import Path

SERVICE = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SERVICE))

from fastapi.testclient import TestClient  # noqa: E402

from app.main import create_app, load_dataset  # noqa: E402
from app.split import MIN_PER_CLASS, MIN_ROWS, SHARES, acceptable, split  # noqa: E402
from app.store import Exhausted, Store, UnknownCode  # noqa: E402

DATASET = load_dataset(SERVICE / "data" / "dataset.csv", "target")
DAY = 24 * 3600


class Clock:
    def __init__(self) -> None:
        self.now = 1_800_000_000.0

    def __call__(self) -> float:
        return self.now


class Split(unittest.TestCase):
    def test_dataset_is_breast_cancer(self):
        self.assertEqual(len(DATASET.rows), 569)
        self.assertEqual(Counter(DATASET.labels), {"0": 357, "1": 212})

    def test_many_sessions_meet_constraints(self):
        rng = random.Random(0)
        trials = int(os.environ.get("SPLIT_TRIALS", "1000"))
        sizes = []
        for _ in range(trials):
            shares = split(DATASET.labels, rng)
            self.assertEqual(len(shares), SHARES)
            self.assertTrue(acceptable(shares, DATASET.labels))
            flat = [row for share in shares for row in share]
            self.assertEqual(len(flat), len(set(flat)), "몫끼리 행이 겹친다")
            self.assertTrue(all(0 <= row < len(DATASET.rows) for row in flat))
            self.assertLessEqual(len(flat), len(DATASET.rows))
            sizes.append(len(flat))
        # 사용량이 매번 같으면 "전체 ÷ 3" 역산이 가능하다
        self.assertGreater(len(set(sizes)), trials // 10)

    def test_shares_differ_between_sessions(self):
        rng = random.Random(1)
        self.assertNotEqual(split(DATASET.labels, rng), split(DATASET.labels, rng))

    def test_rejects_too_small_data(self):
        with self.assertRaises(ValueError):
            split(["0"] * 100 + ["1"] * (SHARES * MIN_PER_CLASS - 1), random.Random(0))

    def test_constants_leave_rows_after_task_split(self):
        # Federated Task: test 0.2 · validation 0.2 계층 분할 후에도 클래스당 각 2행 이상
        self.assertGreaterEqual(int(round(MIN_PER_CLASS * 0.2)), 2)
        self.assertGreaterEqual(MIN_ROWS, MIN_PER_CLASS * 2)


class StoreTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.clock = Clock()
        self.store = Store(Path(self.tmp.name) / "codes.db", DATASET.labels, DAY, self.clock)

    def tearDown(self):
        self.tmp.cleanup()

    def test_three_disjoint_shares_then_exhausted(self):
        code = self.store.issue().code
        claimed = [self.store.claim(code) for _ in range(SHARES)]
        self.assertEqual([c.remaining for c in claimed], [2, 1, 0])
        rows = [set(c.rows) for c in claimed]
        self.assertFalse(rows[0] & rows[1] or rows[0] & rows[2] or rows[1] & rows[2])
        with self.assertRaises(Exhausted):
            self.store.claim(code)

    def test_new_code_new_split(self):
        first = self.store.claim(self.store.issue().code).rows
        second = self.store.claim(self.store.issue().code).rows
        self.assertNotEqual(first, second)

    def test_unknown_code(self):
        with self.assertRaises(UnknownCode):
            self.store.claim("ABCD-EFGH")

    def test_code_is_case_and_hyphen_insensitive(self):
        code = self.store.issue().code
        self.store.claim(f"{code[:4].lower()}-{code[4:].lower()}")
        self.assertEqual(self.store.status(code).remaining, 2)

    def test_expires_one_day_after_first_request_and_is_purged(self):
        code = self.store.issue().code
        self.clock.now += 3600  # 발급 1시간 뒤 첫 요청
        claimed = self.store.claim(code)
        self.assertEqual(claimed.expires_at, self.clock.now + DAY)
        self.clock.now += DAY - 1
        self.store.claim(code)  # 기한 안
        self.clock.now += 1
        with self.assertRaises(UnknownCode):
            self.store.claim(code)
        self.assertEqual(self.store.purge(), 1)
        with self.store._connect() as conn:
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM codes").fetchone()[0], 0)
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM shares").fetchone()[0], 0)

    def test_unused_code_expires_one_day_after_issue(self):
        code = self.store.issue().code
        self.clock.now += DAY
        with self.assertRaises(UnknownCode):
            self.store.status(code)
        self.assertEqual(self.store.purge(), 1)

    def test_purge_keeps_live_codes(self):
        live = self.store.issue().code
        self.store.claim(live)
        self.clock.now += DAY / 2
        self.assertEqual(self.store.purge(), 0)
        self.assertEqual(self.store.status(live).remaining, 2)

    def test_concurrent_claims_never_share(self):
        code = self.store.issue().code
        results, errors = [], []
        barrier = threading.Barrier(20)

        def worker():
            barrier.wait()
            try:
                results.append(self.store.claim(code).rows)
            except Exhausted:
                errors.append("exhausted")

        threads = [threading.Thread(target=worker) for _ in range(20)]
        for thread in threads:
            thread.start()
        for thread in threads:
            thread.join()
        self.assertEqual((len(results), len(errors)), (SHARES, 20 - SHARES))
        flat = [row for rows in results for row in rows]
        self.assertEqual(len(flat), len(set(flat)))


class Api(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.clock = Clock()
        store = Store(Path(self.tmp.name) / "codes.db", DATASET.labels, DAY, self.clock)
        self.client = TestClient(create_app(DATASET, store, purge_interval=3600))
        self.client.__enter__()

    def tearDown(self):
        self.client.__exit__(None, None, None)
        self.tmp.cleanup()

    def issue(self) -> str:
        response = self.client.post("/tutorial/api/codes")
        self.assertEqual(response.status_code, 201)
        self.assertEqual(set(response.json()), {"code", "expires_at"})
        return response.json()["code"]

    def test_flow(self):
        code = self.issue()
        self.assertRegex(code, r"^[A-Z2-9]{4}-[A-Z2-9]{4}$")
        seen = set()
        for nth, remaining in ((1, 2), (2, 1), (3, 0)):
            response = self.client.post(f"/tutorial/api/codes/{code}/dataset")
            self.assertEqual(response.status_code, 200)
            self.assertTrue(response.headers["content-type"].startswith("text/csv"))
            self.assertEqual(response.headers["content-disposition"],
                             f'attachment; filename="dataset_{code}_{nth}.csv"')
            rows = list(csv.reader(io.StringIO(response.text)))
            self.assertEqual(rows[0], DATASET.header)
            self.assertEqual(int(response.headers["x-rows"]), len(rows) - 1)
            self.assertEqual(int(response.headers["x-remaining"]), remaining)
            for row in rows[1:]:
                self.assertIn(row, DATASET.rows)
                key = tuple(row)
                self.assertNotIn(key, seen)
                seen.add(key)
            status = self.client.get(f"/tutorial/api/codes/{code}").json()
            self.assertEqual(status["remaining"], remaining)
        response = self.client.post(f"/tutorial/api/codes/{code}/dataset")
        self.assertEqual(response.status_code, 409)

    def test_filename_uses_canonical_code(self):
        code = self.issue()
        loose = code.replace("-", "").lower()
        response = self.client.post(f"/tutorial/api/codes/{loose}/dataset")
        self.assertIn(f'filename="dataset_{code}_1.csv"', response.headers["content-disposition"])

    def test_unknown_and_expired(self):
        self.assertEqual(self.client.post("/tutorial/api/codes/ZZZZ-ZZZZ/dataset").status_code, 404)
        self.assertEqual(self.client.get("/tutorial/api/codes/ZZZZ-ZZZZ").status_code, 404)
        code = self.issue()
        self.client.post(f"/tutorial/api/codes/{code}/dataset")
        self.clock.now += DAY
        self.assertEqual(self.client.post(f"/tutorial/api/codes/{code}/dataset").status_code, 404)

    def test_get_does_not_consume_a_share(self):
        code = self.issue()
        self.assertEqual(self.client.get(f"/tutorial/api/codes/{code}/dataset").status_code, 405)
        self.assertEqual(self.client.get(f"/tutorial/api/codes/{code}").json()["remaining"], 3)

    def test_responses_reveal_only_own_share(self):
        code = self.issue()
        response = self.client.post(f"/tutorial/api/codes/{code}/dataset")
        custom = {k for k in response.headers if k.startswith("x-")}
        self.assertEqual(custom, {"x-rows", "x-remaining", "x-expires-at"})
        status = self.client.get(f"/tutorial/api/codes/{code}").json()
        self.assertEqual(set(status), {"remaining", "expires_at"})
        self.client.post(f"/tutorial/api/codes/{code}/dataset")
        self.client.post(f"/tutorial/api/codes/{code}/dataset")
        exhausted = self.client.post(f"/tutorial/api/codes/{code}/dataset").json()
        self.assertEqual(set(exhausted), {"detail"})
        self.assertNotRegex(exhausted["detail"], r"\d{2,}")  # 행 수 같은 숫자를 싣지 않는다

    def test_page(self):
        response = self.client.get("/tutorial/")
        self.assertEqual(response.status_code, 200)
        self.assertTrue(response.headers["content-type"].startswith("text/html"))
        self.assertIn("Get my data", response.text)
        self.assertIn('href="static/fedops_icon.png"', response.text)
        self.assertNotRegex(response.text, r"https?://")  # 외부 CDN·절대 주소 없이 상대 경로만
        redirect = self.client.get("/tutorial?code=ABCD-EFGH", follow_redirects=False)
        self.assertEqual(redirect.status_code, 302)
        self.assertEqual(redirect.headers["location"], "/tutorial/?code=ABCD-EFGH")

    def test_icon(self):
        response = self.client.get("/tutorial/static/fedops_icon.png")
        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.headers["content-type"], "image/png")

    def test_page_does_not_consume_a_share(self):
        code = self.issue()
        self.client.get(f"/tutorial/?code={code}")
        self.assertEqual(self.client.get(f"/tutorial/api/codes/{code}").json()["remaining"], 3)

    def test_healthz_and_prefix(self):
        self.assertEqual(self.client.get("/tutorial/healthz").json(), {"ok": True})
        self.assertEqual(self.client.post("/api/codes").status_code, 404)


if __name__ == "__main__":
    unittest.main(verbosity=2)

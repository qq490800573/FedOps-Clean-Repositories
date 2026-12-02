"""튜토리얼 데이터를 3몫으로 무작위 분할한다.

코드마다 라벨 치우침과 몫 크기가 달라지도록 클래스별 디리클레 분할을 쓴다.
클래스마다 행을 Dir(α·1₃) 비율로 세 몫에 나누므로, α 가 작을수록 몫마다 클래스 비율이
크게 달라진다(non-IID). α 도 코드마다 새로 뽑는다.

전체 행의 일부(최대 30%)는 버린다. "전체 ÷ 3" 같은 역산으로 남의 몫 크기를 추정하지 못하게 한다.

FedOps Participation Readiness 는 클래스마다 3행 이상을 요구하고, Federated Task 는 몫 안에서
test 0.2 · validation 0.2 를 계층 분할한다. 그 뒤에도 클래스마다 각 2행 이상 남도록 몫마다
클래스당 MIN_PER_CLASS 행, 몫 전체 MIN_ROWS 행 이상이 될 때까지 다시 뽑는다.
"""

from __future__ import annotations

import math
import random
from collections import Counter, defaultdict
from typing import Sequence

SHARES = 3
MIN_ROWS = 50
MIN_PER_CLASS = 10
MAX_ATTEMPTS = 200
ALPHA_RANGE = (0.5, 5.0)
FALLBACK_ALPHA = 5.0
USAGE_RANGE = (0.7, 1.0)


def _dirichlet(rng: random.Random, alpha: float, size: int) -> list[float]:
    draws = [rng.gammavariate(alpha, 1.0) for _ in range(size)]
    total = sum(draws)
    return [draw / total for draw in draws]


def _cut(count: int, weights: Sequence[float]) -> list[int]:
    """`count` 를 weights 비율로 나눈 정수 크기들 (합 = count, 최대 잉여 방식)."""
    exact = [count * weight for weight in weights]
    sizes = [int(math.floor(value)) for value in exact]
    order = sorted(range(len(sizes)), key=lambda i: exact[i] - sizes[i], reverse=True)
    for i in order[: count - sum(sizes)]:
        sizes[i] += 1
    return sizes


def _attempt(rng: random.Random, by_class: dict[str, list[int]], alpha: float) -> list[list[int]]:
    usage = rng.uniform(*USAGE_RANGE)
    shares: list[list[int]] = [[] for _ in range(SHARES)]
    for rows in by_class.values():
        pool = rows[:]
        rng.shuffle(pool)
        pool = pool[: int(round(len(pool) * usage))]
        start = 0
        for share, size in zip(shares, _cut(len(pool), _dirichlet(rng, alpha, SHARES))):
            share.extend(pool[start:start + size])
            start += size
    return shares


def acceptable(shares: Sequence[Sequence[int]], labels: Sequence[str]) -> bool:
    """몫마다 MIN_ROWS 행 이상, 클래스마다 MIN_PER_CLASS 행 이상인지."""
    classes = set(labels)
    for share in shares:
        if len(share) < MIN_ROWS:
            return False
        counts = Counter(labels[row] for row in share)
        if any(counts[label] < MIN_PER_CLASS for label in classes):
            return False
    return True


def split(labels: Sequence[str], rng: random.Random) -> list[list[int]]:
    """행 라벨 목록을 받아 세 몫의 행 번호(오름차순)를 돌려준다. 몫끼리 겹치지 않는다."""
    by_class: dict[str, list[int]] = defaultdict(list)
    for row, label in enumerate(labels):
        by_class[label].append(row)
    if len(by_class) < 2 or any(len(rows) < SHARES * MIN_PER_CLASS for rows in by_class.values()):
        raise ValueError("클래스가 2개 이상이고, 클래스마다 몫 3개의 최소 행 수를 채울 만큼 있어야 한다")

    for attempt in range(MAX_ATTEMPTS * 2):
        # 처음 MAX_ATTEMPTS 번은 α 를 넓게 뽑고, 그래도 안 되면 완만한 α 로 다시 시도한다.
        if attempt < MAX_ATTEMPTS:
            alpha = math.exp(rng.uniform(math.log(ALPHA_RANGE[0]), math.log(ALPHA_RANGE[1])))
        else:
            alpha = FALLBACK_ALPHA
        shares = _attempt(rng, by_class, alpha)
        if acceptable(shares, labels):
            rng.shuffle(shares)  # 몇 번째로 나가는 몫인지가 크기·치우침과 무관하도록
            return [sorted(share) for share in shares]
    raise RuntimeError("조건을 만족하는 분할을 찾지 못했다")

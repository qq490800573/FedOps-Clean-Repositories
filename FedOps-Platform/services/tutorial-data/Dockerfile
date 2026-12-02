ARG BASE_IMAGE=docker.io/library/python@sha256:da5aee29682d12a6649f51c8d6f15b87deb3e6c524b923c41d0cb3304d07c913
FROM ${BASE_IMAGE}
ENV PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1 DB_PATH=/data/codes.db PORT=8020
WORKDIR /app
COPY requirements.txt requirements.lock ./
RUN python -m pip install --no-cache-dir -r requirements.lock && python -m pip check && python -m pip freeze > /image-requirements.txt
COPY app ./app
COPY data ./data
# 비루트로 실행한다. 분할 결과(SQLite)는 /data 에 쓴다 — 클러스터에서는 emptyDir 을 여기에 마운트한다.
RUN useradd --system --uid 10001 --no-create-home tutorial && mkdir -p /data && chown tutorial /data
USER 10001
EXPOSE 8020
CMD ["python3", "-m", "app.main"]

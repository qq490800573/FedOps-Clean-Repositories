# ---------- build stage ----------
# Browser assets are architecture-independent; build natively, serve on TARGETPLATFORM.
FROM --platform=$BUILDPLATFORM node:20-alpine AS build
WORKDIR /app

# 패키지 설치
COPY package*.json ./
# 필요 시: COPY yarn.lock ./
RUN npm ci --no-audit --no-fund
# yarn 사용 시: RUN yarn install --frozen-lockfile

# 소스 복사 & 빌드
COPY . .

RUN npm run build

# ---------- runtime (nginx) stage ----------
FROM nginx:1.27-alpine

# 기본 conf 제거(이미지마다 기본 conf 경로가 다를 수 있어 안전하게 처리)
RUN rm -f /etc/nginx/conf.d/default.conf || true

# 커스텀 nginx 설정 복사
COPY nginx.conf /etc/nginx/conf.d/default.conf

# React 정적 파일 복사
COPY --from=build /app/dist /usr/share/nginx/html/fedops

# 기동 시 환경변수(FEDOPS_CONSOLE_URL 등)로 /runtime-config.js 생성
COPY --chmod=755 docker/runtime-config.sh /docker-entrypoint.d/40-fedops-runtime-config.sh

# 권한(선택) - 읽기 전용 루트 파일시스템 고려 시 유용
# RUN chmod -R 755 /usr/share/nginx/html

EXPOSE 8010

# 헬스체크(선택)
HEALTHCHECK --interval=30s --timeout=5s --retries=3 \
  CMD wget -qO- http://127.0.0.1:8010/healthz || exit 1

CMD ["nginx", "-g", "daemon off;"]

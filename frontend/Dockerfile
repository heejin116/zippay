# checkov:skip=CKV_DOCKER_2: K8s는 Dockerfile HEALTHCHECK가 아니라 probe(readiness·liveness, /healthz)로 확인 — 이미지에 도구를 더 넣지 않는다
# --- build stage ---
FROM node:22-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
RUN npm run build

# --- run stage ---
# 비루트(uid 101)로 8080에서 뜨는 nginx 이미지 — K8s runAsNonRoot와 Trivy 지적 대비
# stable-alpine: 1.27-alpine(Alpine 3.21.3)이 오래돼 OS 패키지 HIGH·CRITICAL 75건(Trivy, 11/30) → 최신 stable로.
# 움직이는 태그라 빌드마다 바뀔 수 있지만, 배포 단위는 커밋 SHA로 태그한 우리 이미지라 재현성은 거기서 지킨다
# 이름 주의: Docker Hub 주소가 nginxinc/ → nginx/로 바뀌었다. 옛 주소는 1.30.6에서 업데이트가 멈춰 보안 패치가 오지 않는다 (12/28 확인)
FROM nginx/nginx-unprivileged:stable-alpine
# 베이스 이미지 이후에 나온 Alpine 보안 패치까지 반영 (root로 올린 뒤 다시 비루트로)
USER root
RUN apk upgrade --no-cache
# 포트를 환경변수로 받는다(nginx 이미지의 templates → envsubst). web VM은 host 네트워크라 backend(8080)와 겹치지 않게 8081을 준다
ENV NGINX_PORT=8080
COPY nginx.conf /etc/nginx/templates/default.conf.template
COPY --from=build /app/dist /usr/share/nginx/html
# nginx-unprivileged는 이미 uid 101로 돌지만, 이미지만 보고도 알 수 있게 명시 (Checkov CKV_DOCKER_3)
USER 101
EXPOSE 8080

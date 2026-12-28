# checkov:skip=CKV_DOCKER_2: K8s는 Dockerfile HEALTHCHECK가 아니라 probe(startup·readiness·liveness, /actuator/health)로 확인 — 이미지에 curl을 넣지 않는다
# --- build stage ---
FROM eclipse-temurin:21-jdk AS build
WORKDIR /app
COPY gradlew settings.gradle build.gradle ./
COPY gradle ./gradle
RUN ./gradlew --no-daemon dependencies || true
COPY src ./src
RUN ./gradlew --no-daemon clean bootJar

# --- run stage ---
FROM eclipse-temurin:21-jre
WORKDIR /app
# 베이스 이미지가 나온 뒤에 공개된 Ubuntu 보안 패치까지 반영 (glibc·shadow HIGH 6건, Trivy 12/28)
RUN apt-get update && apt-get upgrade -y && rm -rf /var/lib/apt/lists/*
# pebble: Ubuntu 26.04 베이스에 들어 있는 서비스 관리 프로그램. 우리는 java를 직접 실행하므로 쓰지 않는다.
# apt로 설치된 것이 아니라 위 upgrade로 고쳐지지 않아 삭제한다 (Go 표준 라이브러리 HIGH 5건, Trivy 12/28).
# -f를 쓰지 않는다: 베이스에서 pebble이 빠지면 여기서 빌드가 실패해 이 줄을 지울 때가 됐음을 알 수 있다
RUN rm /usr/bin/pebble
# 컨테이너를 root로 돌리지 않는다 (Trivy/Checkov 지적 항목, K8s runAsNonRoot 대비)
RUN groupadd --system app && useradd --system --gid app --no-create-home app
COPY --from=build --chown=app:app /app/build/libs/*.jar app.jar
USER app
# 힙을 컨테이너 메모리 한도 기준으로 잡는다 (K8s limits 512Mi 대비)
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]

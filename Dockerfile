# syntax=docker/dockerfile:1

# The build runs on the builder's own platform: the install tree is plain JVM files, so a foreign target needs no emulated Gradle run.
FROM --platform=$BUILDPLATFORM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY --chmod=755 gradlew ./
COPY gradlew.bat settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle gradle
COPY src src
RUN --mount=type=cache,target=/root/.gradle ./gradlew installDist --no-daemon

FROM eclipse-temurin:25-jre
RUN useradd --system --uid 10001 --no-create-home bot
WORKDIR /app
COPY --from=build /src/build/install/bot /app
USER bot

ENV JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
EXPOSE 8080

# The runtime image has no curl or wget: bash opens the socket and the status line decides.
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
    CMD bash -c 'exec 3<>/dev/tcp/127.0.0.1/${HTTP_PORT:-8080} && printf "GET /health/ready HTTP/1.0\r\n\r\n" >&3 && head -n 1 <&3 | grep -q " 200 "'

ENTRYPOINT ["/app/bin/bot"]

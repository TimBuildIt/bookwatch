# Builds only the server; the Android app is left out (see settings.gradle.kts).
FROM eclipse-temurin:17-jdk AS build
WORKDIR /src
ENV BOOKWATCH_SERVER_ONLY=1
COPY gradlew build.gradle.kts settings.gradle.kts gradle.properties CHANGELOG.md ./
COPY gradle gradle
COPY shared shared
COPY desk desk
COPY server server
RUN sh gradlew --no-daemon :server:installDist

FROM eclipse-temurin:17-jre
RUN apt-get update \
 && apt-get install -y --no-install-recommends tesseract-ocr tesseract-ocr-eng curl \
 && rm -rf /var/lib/apt/lists/* \
 && mkdir -p /data /inbox
COPY --from=build /src/server/build/install/bookwatch /app
ENV JAVA_OPTS="-XX:MaxRAMPercentage=60 -Djava.awt.headless=true" OMP_THREAD_LIMIT=2
VOLUME ["/data", "/inbox"]
EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=5s --start-period=60s --retries=3 CMD curl -fsS http://localhost:8080/api/v1/health || exit 1
ENTRYPOINT ["/app/bin/bookwatch"]

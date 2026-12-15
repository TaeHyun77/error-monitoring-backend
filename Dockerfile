FROM gradle:8.5-jdk17 AS build
WORKDIR /app
COPY . .
RUN gradle :error-monitor-server:bootJar --no-daemon

FROM eclipse-temurin:17-jre

RUN apt-get update \
    && apt-get install -y --no-install-recommends git curl ca-certificates \
    && rm -rf /var/lib/apt/lists/*

RUN useradd --create-home app
USER app

ARG CLAUDE_CLI_VERSION=2.1.341
RUN curl -fsSL https://claude.ai/install.sh | bash -s ${CLAUDE_CLI_VERSION}
ENV PATH="/home/app/.local/bin:${PATH}" \
    DISABLE_AUTOUPDATER=1

RUN mkdir -p /home/app/.error-monitor/repos

WORKDIR /app
COPY --from=build /app/error-monitor-server/build/libs/*.jar app.jar
EXPOSE 8090
ENTRYPOINT ["java", "-jar", "app.jar"]

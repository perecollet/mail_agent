# syntax=docker/dockerfile:1

# ---- Build stage: compile and package the fat jar ----------------------------
FROM eclipse-temurin:25-jdk AS build
WORKDIR /workspace

# Resolve dependencies in their own layer so source changes do not re-download them.
COPY mvnw pom.xml ./
COPY .mvn .mvn
RUN ./mvnw -B -q dependency:go-offline

COPY src src
# Tests run in CI (./mvnw verify); the image build only packages.
RUN ./mvnw -B -q package -DskipTests \
 && java -Djarmode=tools -jar target/mail-agent-*.jar extract --layers --launcher --destination extracted

# ---- Runtime stage: JRE only, non-root -----------------------------------------
FROM eclipse-temurin:25-jre

RUN groupadd --system --gid 10001 mailagent \
 && useradd --system --uid 10001 --gid mailagent --no-create-home --shell /usr/sbin/nologin mailagent

WORKDIR /app
# Least-changing layers first, so a code change only rebuilds the last one.
COPY --from=build /workspace/extracted/dependencies/ ./
COPY --from=build /workspace/extracted/spring-boot-loader/ ./
COPY --from=build /workspace/extracted/snapshot-dependencies/ ./
COPY --from=build /workspace/extracted/application/ ./

USER mailagent:mailagent

# The HTTP port only serves /actuator/health inside the container network; it is never published.
EXPOSE 8080
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"

# No curl/wget in the image: bash's /dev/tcp is enough to check the status line of the health endpoint.
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
  CMD ["bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/8080 && printf 'GET /actuator/health HTTP/1.0\\r\\nHost: localhost\\r\\n\\r\\n' >&3 && head -n1 <&3 | grep -q ' 200 '"]

# Exec form: the JVM is PID 1 and receives SIGTERM for a graceful shutdown.
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]

# syntax=docker/dockerfile:1

FROM eclipse-temurin:21-jdk-alpine AS builder
WORKDIR /app
COPY pom.xml .
COPY .mvn .mvn
COPY mvnw .
RUN chmod +x mvnw && ./mvnw -B -ntp dependency:go-offline
COPY src ./src
RUN ./mvnw -B -ntp package -DskipTests

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

# Run as an unprivileged user. The application never needs root inside the image.
RUN addgroup -S -g 10001 billforge \
    && adduser -S -D -H -u 10001 -G billforge billforge

COPY --from=builder --chown=billforge:billforge /app/target/*.jar /app/app.jar
# The dev profile writes logs/app.log; give the non-root user ownership of /app.
RUN mkdir -p /app/logs && chown -R billforge:billforge /app

ENV JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+UseG1GC -XX:+ExitOnOutOfMemoryError -Djava.security.egd=file:/dev/./urandom"

USER billforge

EXPOSE 8080

# Uses the actuator health endpoint exposed by the application.
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=5 \
    CMD wget -qO- http://127.0.0.1:8080/actuator/health >/dev/null || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]

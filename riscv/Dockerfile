FROM gradle:8.14-jdk21 AS builder
WORKDIR /workspace
COPY settings.gradle.kts build.gradle.kts ./
COPY src ./src
COPY rars.jar ./
RUN gradle bootJar --no-daemon

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S compiler && adduser -S compiler -G compiler
WORKDIR /app
COPY --from=builder /workspace/build/libs/*.jar app.jar
COPY rars.jar rars.jar
COPY --from=builder /workspace/build/classes/java/main/ru/riscvcourse/compiler/runner/ runner/ru/riscvcourse/compiler/runner/
ENV RARS_RUNNER_PATH=/app/runner
USER compiler
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "app.jar"]

FROM gradle:8.14-jdk21 AS builder
WORKDIR /workspace
COPY settings.gradle.kts build.gradle.kts ./
COPY src ./src
RUN --mount=type=cache,target=/home/gradle/.gradle \
    gradle bootJar copyToolchain --no-daemon --info --max-workers=2 -Pkotlin.compiler.execution.strategy=in-process

FROM eclipse-temurin:21-jdk-jammy
WORKDIR /app
COPY --from=builder /workspace/build/libs/*.jar app.jar
COPY --from=builder /workspace/build/toolchain/ toolchain/
USER 65534:65534
EXPOSE 8080
ENTRYPOINT ["java", "-Xmx160m", "-XX:ActiveProcessorCount=2", "-jar", "app.jar"]

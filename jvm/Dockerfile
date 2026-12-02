FROM gradle:8.14-jdk21 AS builder
WORKDIR /workspace
COPY settings.gradle.kts build.gradle.kts ./
COPY src ./src
RUN gradle bootJar copyToolchain --no-daemon

FROM eclipse-temurin:21-jdk-jammy
WORKDIR /app
COPY --from=builder /workspace/build/libs/*.jar app.jar
COPY --from=builder /workspace/build/toolchain/ toolchain/
USER 65534:65534
EXPOSE 8080
ENTRYPOINT ["java", "-Xmx160m", "-XX:ActiveProcessorCount=2", "-jar", "app.jar"]

import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import com.google.protobuf.gradle.*

plugins {
    kotlin("jvm") version "2.1.20"
    kotlin("plugin.spring") version "2.1.20"
    id("org.springframework.boot") version "3.5.7"
    id("com.google.protobuf") version "0.9.4"
}

group = "ru.riscvcourse"
version = "1.0.0"

springBoot {
    mainClass.set("ru.riscvcourse.compiler.CompilerApplicationKt")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
repositories { mavenCentral() }

dependencies {
    implementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
    implementation("org.springframework.boot:spring-boot-starter")
    implementation("com.linecorp.armeria:armeria-grpc:1.33.4")
    compileOnly("javax.annotation:javax.annotation-api:1.3.2")
    compileOnly(files("rars.jar"))
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
}

protobuf {
    protoc { artifact = "com.google.protobuf:protoc:3.25.5" }
    plugins { id("grpc") { artifact = "io.grpc:protoc-gen-grpc-java:1.69.0" } }
    generateProtoTasks { all().forEach { it.plugins { id("grpc") } } }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.add("-Xjsr305=strict")
    }
}
tasks.withType<Test> { useJUnitPlatform() }

import com.google.protobuf.gradle.*
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm") version "2.1.20"
    kotlin("plugin.spring") version "2.1.20"
    id("org.springframework.boot") version "3.5.7"
    id("com.google.protobuf") version "0.9.4"
}

repositories { mavenCentral() }

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}
kotlin { compilerOptions.jvmTarget.set(JvmTarget.JVM_21) }

val toolchain = configurations.create("kotlinCompiler")
dependencies {
    implementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
    implementation("org.springframework.boot:spring-boot-starter")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("com.linecorp.armeria:armeria-grpc:1.33.4")
    compileOnly("javax.annotation:javax.annotation-api:1.3.2")
    add(toolchain.name, "org.jetbrains.kotlin:kotlin-compiler-embeddable:2.1.20")
    add(toolchain.name, "org.jetbrains.kotlin:kotlin-stdlib:2.1.20")
    add(toolchain.name, "org.jetbrains:annotations:13.0")
}
protobuf {
    protoc { artifact = "com.google.protobuf:protoc:3.25.5" }
    plugins { id("grpc") { artifact = "io.grpc:protoc-gen-grpc-java:1.69.0" } }
    generateProtoTasks { all().forEach { it.plugins { id("grpc") } } }
}
tasks.register<Sync>("copyToolchain") {
    from(toolchain)
    into(layout.buildDirectory.dir("toolchain"))
}

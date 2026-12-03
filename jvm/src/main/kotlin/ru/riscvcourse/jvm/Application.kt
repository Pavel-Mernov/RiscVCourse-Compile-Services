package ru.riscvcourse.jvm

import com.google.protobuf.ByteString
import com.linecorp.armeria.server.Server
import com.linecorp.armeria.server.grpc.GrpcService
import io.grpc.Context
import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.grpc.stub.StreamObserver
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.context.annotation.Bean
import ru.riscvcourse.jvm.rpc.CompileRequest
import ru.riscvcourse.jvm.rpc.CompileResponse
import ru.riscvcourse.jvm.rpc.CompilerGrpc
import ru.riscvcourse.jvm.rpc.Language
import ru.riscvcourse.jvm.rpc.RunRequest
import ru.riscvcourse.jvm.rpc.RunResponse
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

@SpringBootApplication
class Application {
    @Bean(destroyMethod = "stop")
    fun grpcServer(): Server = Server.builder()
        .http(8080)
        .maxRequestLength(1152 * 1024L)
        .requestTimeoutMillis(75_000)
        .service(GrpcService.builder().addService(CompilerService())
            .useBlockingTaskExecutor(true).build())
        .build()
        .also { it.start().join() }
}

fun main(args: Array<String>) {
    runApplication<Application>(*args)
}

private class CompilerService : CompilerGrpc.CompilerImplBase() {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val slot = Semaphore(1)
    private val jdk = Path.of(System.getProperty("java.home"), "bin")
    private val toolchain = Path.of("/app/toolchain")
    private val runner = SandboxRunner()

    override fun run(request: RunRequest, observer: StreamObserver<RunResponse>) {
        try {
            observer.onNext(runner.run(request))
            observer.onCompleted()
        } catch (error: StatusRuntimeException) {
            observer.onError(error)
        } catch (error: Exception) {
            logger.warn("JVM runner connection failed", error)
            observer.onError(Status.UNAVAILABLE.withDescription("JVM runner unavailable").asRuntimeException())
        }
    }

    override fun compile(request: CompileRequest, observer: StreamObserver<CompileResponse>) {
        val extension = when (request.language) {
            Language.LANGUAGE_JAVA -> "java"
            Language.LANGUAGE_KOTLIN -> "kt"
            else -> {
                observer.onError(Status.INVALID_ARGUMENT.withDescription("Select Java or Kotlin").asRuntimeException())
                return
            }
        }
        val filename = request.filename.ifEmpty { "Main.$extension" }
        val timeoutMs = if (request.hasTimeoutMs()) request.timeoutMs else 25_000
        if (timeoutMs !in 1..60_000) {
            observer.onError(Status.INVALID_ARGUMENT.withDescription("timeout_ms must be 1 to 60000").asRuntimeException())
            return
        }
        if (!Regex("[A-Za-z_][A-Za-z0-9_]{0,79}\\.$extension").matches(filename) ||
            request.code.isBlank() || request.code.toByteArray().size > 64 * 1024) {
            observer.onError(Status.INVALID_ARGUMENT.withDescription("Invalid source or filename").asRuntimeException())
            return
        }
        if (!slot.tryAcquire()) {
            observer.onError(Status.RESOURCE_EXHAUSTED.withDescription("Compiler busy").asRuntimeException())
            return
        }
        try {
            val result = compileSource(request.code, filename, extension, timeoutMs)
            observer.onNext(result)
            observer.onCompleted()
        } catch (error: StatusRuntimeException) {
            observer.onError(error)
        } catch (error: Exception) {
            logger.error("Compilation infrastructure failed", error)
            observer.onError(Status.INTERNAL.withDescription("Compilation infrastructure failed").asRuntimeException())
        } finally {
            slot.release()
        }
    }

    private fun compileSource(code: String, filename: String, extension: String, timeoutMs: Int): CompileResponse {
        val directory = Files.createTempDirectory("jvm-compile-")
        try {
            Files.writeString(directory.resolve(filename), code)
            val classes = Files.createDirectory(directory.resolve("classes"))
            val diagnostics = directory.resolve("diagnostics.txt")
            val arguments = if (extension == "java") {
                listOf(jdk.resolve("javac").toString(), "-J-Xmx192m", "-J-XX:ActiveProcessorCount=2",
                    "-proc:none", "-encoding", "UTF-8", "--release", "21", "-d", "classes", filename)
            } else {
                listOf(jdk.resolve("java").toString(), "-Xmx256m", "-XX:ActiveProcessorCount=2", "-cp",
                    "$toolchain/*", "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-jvm-target", "21",
                    "-no-stdlib", "-no-reflect", "-classpath", "$toolchain/kotlin-stdlib-2.1.20.jar",
                    "-d", "classes", filename)
            }
            val context = Context.current()
            if (context.isCancelled) throw Status.CANCELLED.asRuntimeException()
            val process = ProcessBuilder(arguments).directory(directory.toFile())
                .redirectErrorStream(true).redirectOutput(diagnostics.toFile())
                .also { it.environment().clear() }
                .start()
            process.outputStream.close()
            try {
                val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong())
                while (true) {
                    if (context.isCancelled) throw Status.CANCELLED.asRuntimeException()
                    val remaining = deadline - System.nanoTime()
                    if (remaining <= 0)
                        throw Status.DEADLINE_EXCEEDED.withDescription("Compilation time limit exceeded").asRuntimeException()
                    if (process.waitFor(minOf(remaining, TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS)) break
                }
                val raw = Files.newInputStream(diagnostics).use { it.readNBytes(32 * 1024 + 1) }
                val messages = raw.decodeToString(endIndex = minOf(raw.size, 32 * 1024)) +
                    if (raw.size > 32 * 1024) "\nDiagnostics truncated" else ""
                val response = CompileResponse.newBuilder().setDiagnostics(messages)
                if (process.exitValue() != 0)
                    return response.setDiagnostics(messages.ifBlank { "Compilation failed" }).build()

                return response.setSuccess(true).setJar(packageClasses(classes)).build()
            } finally {
                if (process.isAlive) process.destroyForcibly().waitFor()
            }
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    private fun packageClasses(classes: Path): ByteString {
        val output = ByteArrayOutputStream()
        var size = 0L
        JarOutputStream(output).use { jar ->
            Files.walk(classes).use { paths ->
                paths.filter { Files.isRegularFile(it) }.sorted().forEach { file ->
                    size += 128 + Files.size(file) + classes.relativize(file).toString().length * 4L
                    if (size > 1024 * 1024)
                        throw Status.RESOURCE_EXHAUSTED.withDescription("Compiled classes exceed the artifact limit").asRuntimeException()
                    jar.putNextEntry(JarEntry(classes.relativize(file).toString().replace('\\', '/')).apply { time = 0 })
                    Files.copy(file, jar)
                    jar.closeEntry()
                }
            }
        }
        return ByteString.copyFrom(output.toByteArray())
    }
}

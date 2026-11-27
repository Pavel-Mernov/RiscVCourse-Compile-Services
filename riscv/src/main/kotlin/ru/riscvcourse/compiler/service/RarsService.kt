package ru.riscvcourse.compiler.service

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

internal class RarsService(private val launcher: RarsLaunchStrategy) : Compiler {
    override fun compile(command: CompilationCommand): CompilationResult {
        val (code, input, filename, timeoutMs) = command
        val directory = Files.createTempDirectory("rars-")
        var child: Process? = null
        try {
            Files.writeString(directory.resolve("prog.s"), code, StandardCharsets.UTF_8)
            if (filename.isNotBlank()) {
                val inputPath = safeChild(directory, filename)
                inputPath.parent?.let { Files.createDirectories(it) }
                Files.writeString(inputPath, input, StandardCharsets.UTF_8)
            }
            val stdin = Files.createTempFile(directory, "stdin-", ".txt")
            Files.writeString(stdin, input + "\n")
            val snapshot = Files.createTempFile(directory, "registers-", ".tsv")
            val process = launcher.launch(directory, stdin, snapshot)
            child = process
            val stdout = StreamCollector(process.inputStream, MAX_OUTPUT_BYTES)
            val stderr = StreamCollector(process.errorStream, MAX_OUTPUT_BYTES)
            val stdoutThread = Thread(stdout, "rars-stdout").apply { start() }
            val stderrThread = Thread(stderr, "rars-stderr").apply { start() }
            val completed = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!completed) { process.destroyForcibly(); process.waitFor() }
            stdoutThread.join()
            stderrThread.join()
            var error = buildString {
                if (completed && process.exitValue() in 101..102) append(stderr.text().trim())
                if (!completed) append("TIMEOUT")
            }
            val registers = if (completed && process.exitValue() != 101) {
                Files.readAllLines(snapshot).map { line ->
                    val (bank, name, value) = line.split('\t', limit = 3)
                    RegisterSnapshot(bank, name, value)
                }
            } else {
                emptyList()
            }
            if (completed && process.exitValue() != 101 && registers.isEmpty() && error.isEmpty()) {
                error = stderr.text().trim().ifEmpty { "RARS did not return register state" }
            }
            return CompilationResult(stdout.text().trim(), error, registers)
        } finally {
            try {
                child?.takeIf { it.isAlive }?.destroyForcibly()?.waitFor()
            } finally {
                directory.toFile().deleteRecursively()
            }
        }
    }

    private fun safeChild(directory: Path, filename: String): Path {
        val child = directory.resolve(filename).normalize()
        require(child.startsWith(directory) && child != directory && child != directory.resolve("prog.s")) {
            "Недопустимое имя файла"
        }
        return child
    }

    companion object {
        private const val MAX_OUTPUT_BYTES = 1024 * 1024
    }
}

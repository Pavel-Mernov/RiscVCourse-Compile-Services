package ru.riscvcourse.compiler.service

import java.io.File
import java.nio.file.Path

internal fun interface RarsLaunchStrategy {
    fun launch(directory: Path, stdin: Path, snapshot: Path): Process
}

internal class ForkedJvmRarsLaunch(jarPath: String, runnerPath: String) : RarsLaunchStrategy {
    private val classpath = listOf(runnerPath, jarPath)
        .joinToString(File.pathSeparator) { Path.of(it).toAbsolutePath().normalize().toString() }

    override fun launch(directory: Path, stdin: Path, snapshot: Path): Process =
        ProcessBuilder(
            "java", "-Xmx96m", "-Djava.awt.headless=true", "-cp", classpath,
            "ru.riscvcourse.compiler.runner.RarsRunner", snapshot.toString(),
        ).directory(directory.toFile()).redirectInput(stdin.toFile()).start()
}

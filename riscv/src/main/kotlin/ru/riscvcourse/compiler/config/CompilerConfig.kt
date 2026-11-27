package ru.riscvcourse.compiler.config

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import ru.riscvcourse.compiler.service.CompilationCommand
import ru.riscvcourse.compiler.service.CompilationResult
import ru.riscvcourse.compiler.service.Compiler
import ru.riscvcourse.compiler.service.ForkedJvmRarsLaunch
import ru.riscvcourse.compiler.service.RarsService
import java.util.concurrent.TimeUnit

@Configuration
class CompilerConfig {
    @Bean
    fun compiler(
        @Value("\${compiler.rars-path:./rars.jar}") jarPath: String,
        @Value("\${RARS_RUNNER_PATH:build/classes/java/main}") runnerPath: String,
    ): Compiler = TimedCompiler(RarsService(ForkedJvmRarsLaunch(jarPath, runnerPath)))
}

private class TimedCompiler(private val delegate: Compiler) : Compiler {
    private val logger = LoggerFactory.getLogger(javaClass)

    override fun compile(command: CompilationCommand): CompilationResult {
        val started = System.nanoTime()
        try {
            return delegate.compile(command)
        } finally {
            logger.debug("Compilation took {} ms", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started))
        }
    }
}

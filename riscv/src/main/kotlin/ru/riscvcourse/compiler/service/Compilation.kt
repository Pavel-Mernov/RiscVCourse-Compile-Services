package ru.riscvcourse.compiler.service

data class CompilationCommand(
    val code: String,
    val input: String,
    val filename: String,
    val timeoutMs: Long,
) {
    init {
        require(code.isNotEmpty()) { "Нет кода в теле запроса" }
        require(code.toByteArray(Charsets.UTF_8).size <= 10 * 1024) {
            "Превышен максимальный размер кода: 10 Кбайт"
        }
        require(filename.isEmpty() || input.isNotEmpty()) { "Нет входных данных для имени файла" }
        require(timeoutMs in 1..60_000) { "timeout_ms должен быть от 1 до 60000" }
    }
}

data class RegisterSnapshot(val bank: String, val name: String, val hexValue: String)

data class CompilationResult(
    val output: String,
    val error: String,
    val registers: List<RegisterSnapshot>,
)

fun interface Compiler {
    fun compile(command: CompilationCommand): CompilationResult
}

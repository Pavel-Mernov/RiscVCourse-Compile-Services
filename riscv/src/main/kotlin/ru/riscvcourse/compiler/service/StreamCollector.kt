package ru.riscvcourse.compiler.service

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets

internal class StreamCollector(private val source: InputStream, private val limit: Int) : Runnable {
    private val output = ByteArrayOutputStream()
    override fun run() {
        source.use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                val remaining = limit - output.size()
                if (remaining > 0) output.write(buffer, 0, minOf(count, remaining))
            }
        }
    }
    fun text(): String = output.toString(StandardCharsets.UTF_8)
}

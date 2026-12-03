package ru.riscvcourse.jvm

import io.grpc.Context
import io.grpc.Status
import ru.riscvcourse.jvm.rpc.Language
import ru.riscvcourse.jvm.rpc.RunRequest
import ru.riscvcourse.jvm.rpc.RunResponse
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.util.concurrent.Semaphore

internal class SandboxRunner {
    private val socketPath = System.getenv("JVM_RUNNER_SOCKET")
    private val slot = Semaphore(1)

    fun run(request: RunRequest): RunResponse {
        val socket = socketPath?.takeIf { it.isNotBlank() }
            ?: throw Status.UNAVAILABLE.withDescription("JVM runner is not configured").asRuntimeException()
        val language = when (request.language) {
            Language.LANGUAGE_JAVA -> 1
            Language.LANGUAGE_KOTLIN -> 2
            else -> throw Status.INVALID_ARGUMENT.withDescription("Select Java or Kotlin").asRuntimeException()
        }
        val input = request.input.toByteArray()
        val timeout = if (request.hasTimeoutMs()) request.timeoutMs else 25_000
        if (timeout !in 1..60_000 || request.jar.size() !in 1..1024 * 1024 || input.size > 64 * 1024)
            throw Status.INVALID_ARGUMENT.withDescription("Invalid JAR, input or time limit").asRuntimeException()
        if (!slot.tryAcquire())
            throw Status.RESOURCE_EXHAUSTED.withDescription("JVM runner busy").asRuntimeException()
        try {
            return exchange(socket, request, input, language, timeout)
        } finally {
            slot.release()
        }
    }

    private fun exchange(socket: String, request: RunRequest, input: ByteArray, language: Int, timeout: Int): RunResponse =
        SocketChannel.open(StandardProtocolFamily.UNIX).use { channel ->
            val context = Context.current()
            val onCancel = Context.CancellationListener { channel.close() }
            context.addListener(onCancel, Runnable::run)
            try {
                channel.connect(UnixDomainSocketAddress.of(socket))
                val output = DataOutputStream(Channels.newOutputStream(channel))
                output.writeInt(timeout)
                output.writeByte(language)
                output.writeInt(request.jar.size())
                output.writeInt(input.size)
                request.jar.writeTo(output)
                output.write(input)
                channel.shutdownOutput()

                val response = DataInputStream(Channels.newInputStream(channel))
                val status = response.readUnsignedByte()
                val stdout = readBounded(response)
                val stderr = readBounded(response)
                when (status) {
                    0 -> RunResponse.newBuilder().setOutput(stdout).build()
                    1 -> RunResponse.newBuilder().setOutput(stdout).setError(stderr).build()
                    2 -> RunResponse.newBuilder().setTimedOut(true).build()
                    3 -> throw Status.UNAVAILABLE.withDescription("JVM sandbox unavailable").asRuntimeException()
                    4 -> throw Status.RESOURCE_EXHAUSTED.withDescription("JVM runner busy").asRuntimeException()
                    else -> error("Invalid runner status")
                }
            } finally {
                context.removeListener(onCancel)
            }
        }

    private fun readBounded(input: DataInputStream): String {
        val size = input.readInt()
        require(size in 0..64 * 1024) { "Invalid runner response length" }
        val bytes = ByteArray(size)
        input.readFully(bytes)
        return bytes.decodeToString()
    }
}

package ru.riscvcourse.compiler.service

import io.grpc.Status
import io.grpc.stub.ServerCallStreamObserver
import io.grpc.stub.StreamObserver
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import ru.riscvcourse.compiler.rpc.CompileRequest
import ru.riscvcourse.compiler.rpc.CompileResponse
import ru.riscvcourse.compiler.rpc.CompilerGrpc
import ru.riscvcourse.compiler.rpc.RegisterState
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@Service
class CompilerRpc(
    private val compiler: Compiler,
    @Value("\${MAX_CONCURRENT_COMPILATIONS:2}") workers: Int,
    @Value("\${COMPILATION_QUEUE_CAPACITY:32}") capacity: Int,
) : CompilerGrpc.CompilerImplBase() {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val queue = ThreadPoolExecutor(
        workers, workers, 0, TimeUnit.SECONDS, ArrayBlockingQueue(capacity),
    )

    override fun compile(request: CompileRequest, observer: StreamObserver<CompileResponse>) {
        val call = observer as ServerCallStreamObserver<CompileResponse>
        val timeout = if (request.hasTimeoutMs()) {
            Integer.toUnsignedLong(request.timeoutMs).coerceAtMost(60_000)
        } else {
            10_000
        }
        val command = try {
            CompilationCommand(request.code, request.input, request.filename, timeout)
        } catch (exception: IllegalArgumentException) {
            call.onError(Status.INVALID_ARGUMENT.withDescription(exception.message).asRuntimeException())
            return
        }
        val task = FutureTask {
            try {
                val result = compiler.compile(command)
                if (!call.isCancelled) {
                    call.onNext(result.toRpcResponse())
                    call.onCompleted()
                }
            } catch (exception: IllegalArgumentException) {
                if (!call.isCancelled) call.onError(Status.INVALID_ARGUMENT.withDescription(exception.message).asRuntimeException())
            } catch (exception: Exception) {
                if (!call.isCancelled) {
                    logger.error("RARS execution failed", exception)
                    call.onError(Status.INTERNAL.withDescription("Ошибка запуска RARS").asRuntimeException())
                }
            }
        }
        call.setOnCancelHandler {
            task.cancel(true)
            queue.remove(task)
        }
        try {
            queue.execute(task)
            if (call.isCancelled) {
                task.cancel(true)
                queue.remove(task)
            }
        } catch (_: RejectedExecutionException) {
            if (!call.isCancelled) call.onError(Status.RESOURCE_EXHAUSTED.withDescription("Очередь компиляции заполнена").asRuntimeException())
        }
    }

    private fun CompilationResult.toRpcResponse(): CompileResponse =
        CompileResponse.newBuilder()
            .setOutput(output)
            .setError(error)
            .addAllRegisters(registers.map {
                RegisterState.newBuilder().setBank(it.bank).setName(it.name).setHexValue(it.hexValue).build()
            })
            .build()

    @PreDestroy
    fun shutdown() {
        queue.shutdownNow()
    }
}

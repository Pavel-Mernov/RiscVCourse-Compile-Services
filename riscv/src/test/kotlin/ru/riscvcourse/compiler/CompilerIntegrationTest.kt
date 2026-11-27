package ru.riscvcourse.compiler

import com.linecorp.armeria.client.grpc.GrpcClients
import com.linecorp.armeria.server.Server
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import ru.riscvcourse.compiler.rpc.CompileRequest
import ru.riscvcourse.compiler.rpc.CompilerGrpc
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@SpringBootTest(properties = ["server.port=0"])
class CompilerIntegrationTest(@Autowired private val server: Server) {
    private val program = javaClass.getResource("/prog.s")!!.readText()

    @Test
    fun `native gRPC returns output and GUI register banks`() {
        val client = GrpcClients.newClient("gproto+http://localhost:${server.activeLocalPort()}", CompilerGrpc.CompilerBlockingStub::class.java)
        val result = client.compile(CompileRequest.newBuilder().setCode(program).build())
        assertEquals("", result.error)
        assertEquals("5", result.output)
        assertEquals(33, result.registersList.count { it.bank == "integer" })
        assertEquals(32, result.registersList.count { it.bank == "floating" })
        assertTrue(result.registersList.any { it.bank == "csr" && it.name == "fcsr" })
        assertEquals("0x00000005", result.registersList.single { it.name.startsWith("x10 ") }.hexValue)
    }

    @Test
    fun `gRPC-Web JSON returns framed compiler errors`() {
        val payload = """{"code":"invalid_instruction"}""".toByteArray()
        val frame = ByteBuffer.allocate(5 + payload.size).put(0).putInt(payload.size).put(payload).array()
        val request = HttpRequest.newBuilder(URI("http://localhost:${server.activeLocalPort()}/riscvcourse.compiler.v1.Compiler/Compile"))
            .header("Content-Type", "application/grpc-web+json")
            .header("X-Grpc-Web", "1")
            .header("Origin", "http://localhost:5173")
            .POST(HttpRequest.BodyPublishers.ofByteArray(frame))
            .build()
        val response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString())
        assertEquals(200, response.statusCode())
        assertEquals("http://localhost:5173", response.headers().firstValue("access-control-allow-origin").orElse(""))
        assertTrue(response.body().contains("invalid_instruction"), response.body())
        assertTrue(response.body().contains("grpc-status:0") || response.body().contains("grpc-status: 0"))
    }
}

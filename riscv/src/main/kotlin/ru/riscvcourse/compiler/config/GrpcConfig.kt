package ru.riscvcourse.compiler.config

import com.linecorp.armeria.common.HttpMethod
import com.linecorp.armeria.server.Server
import com.linecorp.armeria.server.cors.CorsService
import com.linecorp.armeria.server.grpc.GrpcService
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import ru.riscvcourse.compiler.service.CompilerRpc

@Configuration
class GrpcConfig {
    @Bean(destroyMethod = "stop")
    fun grpcServer(compiler: CompilerRpc, @Value("\${server.port:8080}") port: Int): Server {
        val cors = CorsService.builder("https://riscvcourse.ru", "https://www.riscvcourse.ru", "http://localhost:5173")
            .allowRequestMethods(HttpMethod.POST)
            .allowRequestHeaders("content-type", "x-grpc-web", "grpc-timeout")
            .exposeHeaders("grpc-status", "grpc-message")
            .newDecorator()
        val server = Server.builder()
            .http(port)
            .requestTimeoutMillis(0)
            .maxRequestLength(128 * 1024)
            .service(GrpcService.builder().addService(compiler).build(), cors)
            .build()
        server.start().join()
        return server
    }
}

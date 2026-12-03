# RiscVCourse compile services

Independent compilation services live in their own subdirectories.

- [`riscv/`](riscv/) — Spring Boot/Kotlin RISC-V compiler powered by RARS.
- [`asm/`](asm/) — C++ native gRPC service for NASM x86-64 and register traces.
- [`ccpp/`](ccpp/) — C++ native gRPC service that compiles C17 and C++20 to Linux object files.
- [`csharp/`](csharp/) — ASP.NET Core gRPC service that compiles C# console solutions to .NET assemblies.
- [`jvm/`](jvm/) — Kotlin/Spring Boot gRPC service that compiles Java and Kotlin to JVM 21 class JARs.
- [`python/`](python/) — sandboxed FastAPI Python 3 compiler with the same gRPC-Web contract.
- [`php/`](php/) — Laravel/PHP 8.4 gRPC syntactic validation through RoadRunner. See [deployment and smoke test](php/README.md).
- [`js/`](js/) — Node.js, Express and TypeScript gRPC compiler for JavaScript, TypeScript and JunoScript.
- [`go/`](go/) — Go gRPC compiler and sandboxed test execution for Go submissions.
- [`rust/`](rust/) — Rust gRPC compiler and sandboxed test execution for Rust submissions.

The root `docker-compose.yml` deploys the services and points each build at its subdirectory.

All Compile RPCs accept an optional `timeout_ms` (`timeoutMs` in protobuf JSON).
The default is 25,000 ms. Explicit limits must be between 1 and 60,000 ms.
RISC-V, Python, and x86-64 ASM apply it to program execution. The C/C++,
C#, Java/Kotlin, PHP, and JS/TS/JunoScript services apply it to compilation and return
`DEADLINE_EXCEEDED` when that limit is reached.

## Dedicated compiler VM

Point the DNS records of the compiler domains you are moving to the VM.
Allow inbound TCP 80 and 443. Set `ACME_EMAIL` in the repository's `.env`,
then start the stack:

```sh
docker compose up -d --build
docker compose ps
curl -fsS https://python.riscvcourse.ru/health
```

Compose creates its own bridge network and Traefik stores Let's Encrypt
certificates in the `letsencrypt` volume. Only Traefik publishes host ports.
RISC-V retains its public Compile RPC. The Python domain exposes only
`GET /health` until the execution worker has a trusted isolation boundary.

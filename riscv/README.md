# RISC-V compile service

Spring Boot/Kotlin service that runs RISC-V assembly with the bundled `rars.jar`.

The unary gRPC method `riscvcourse.compiler.v1.Compiler/Compile` is defined in [compiler.proto](src/main/proto/compiler.proto). The browser uses gRPC-Web over the same route via [Armeria](https://armeria.dev/docs/server/grpc/).

The response contains program output, RARS errors and a final hexadecimal snapshot of integer registers, PC, floating-point registers and CSRs. Assembly errors and process timeouts have no snapshot.

The in-memory FIFO queue holds 32 waiting jobs by default and runs up to two jobs at once. Set `COMPILATION_QUEUE_CAPACITY` and `MAX_CONCURRENT_COMPILATIONS` to adjust these limits. A full queue returns `RESOURCE_EXHAUSTED`. Execution timeout starts when the job runs.

The Compose file expects the Traefik network created by the main RiscVCourse stack (`riscvcourse_default` by default):

From the repository root, run `docker compose up --build -d`.

Override its name with `TRAEFIK_NETWORK`. Traefik exposes gRPC and gRPC-Web at `riscv.riscvcourse.ru:443`.

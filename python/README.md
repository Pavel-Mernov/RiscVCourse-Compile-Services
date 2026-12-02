# Python compiler

FastAPI service implementing the same gRPC-Web JSON `Compiler/Compile` contract as the RISC-V compiler. Programs run in isolated child processes with bounded source/input/output sizes, execution time, memory, CPU, file descriptors and process count.

```powershell
docker compose up --build python-compiler
```

The public endpoint is `https://python.riscvcourse.ru/riscvcourse.compiler.v1.Compiler/Compile`; `/health` is available for container checks.

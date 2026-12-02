# C and C++ compiler

The service accepts one C17 or C++20 source file over native gRPC. GCC
returns diagnostics and, on success, a relocatable Linux object file for the
container's architecture. The service does not link or execute programs.
Source is limited to 64 KiB and object files to 1 MiB.

On the compiler VM, point `ccpp.riscvcourse.ru` at the VM and run from the
repository root:

```sh
docker compose up -d --build ccpp-compiler
docker compose up -d --force-recreate traefik
```

Test with the explicit protobuf definition:

```sh
grpcurl -import-path ccpp -proto compiler.proto \
  -d '{"language":"LANGUAGE_C","code":"int main(void) { return 0; }"}' \
  ccpp.riscvcourse.ru:443 riscvcourse.ccpp.v1.Compiler/Compile
```

Expect `success: true` and a base64 `objectFile` in the grpcurl JSON output.
Set `language` to `LANGUAGE_CPP` for C++. Invalid source returns
`success: false` with diagnostics. The existing playground protocol,
which expects program execution and stdout, is separate.

# C# compiler

ASP.NET Core accepts one C# 13 source file over native gRPC. Roslyn compiles
against the .NET 10 reference assemblies and returns diagnostics and, on
success, a DLL for a console application. It neither loads nor runs the
generated assembly. The request supports up to 64 KiB of UTF-8 source and uses
the standard .NET reference pack without user-supplied NuGet dependencies.

Point `cs.riscvcourse.ru` at the compiler VM and run from the repository root:

```sh
docker compose up -d --build csharp-compiler
docker compose up -d --force-recreate traefik
```

Verify compilation with:

```sh
grpcurl -import-path csharp -proto compiler.proto \
  -d '{"code":"System.Console.WriteLine(2 + 3);"}' \
  cs.riscvcourse.ru:443 riscvcourse.csharp.v1.Compiler/Compile
```

Expect `success: true` and a base64 `assembly`. Invalid source returns
compiler diagnostics with `success: false`.

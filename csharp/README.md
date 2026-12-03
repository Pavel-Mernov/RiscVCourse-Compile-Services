# C# compiler

ASP.NET Core accepts one C# 13 source file over native gRPC. Roslyn compiles
against the .NET 10 reference assemblies and returns diagnostics and, on
success, a DLL for a console application. The compile request supports up to 64 KiB of UTF-8 source and uses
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

## Running submissions on tests

The `Run` RPC accepts the assembly returned by `Compile`, test input and the per-test timeout. Traefik restricts `Run` to the main checker VM's source IP. The shared broker launches a fresh `runsc` container without a network or host mounts for each test.

On the compiler VM with `runsc` and `riscvcourse-jvm-runner.service` already installed, run from the repository root:

```sh
dc() {
  docker compose --env-file .env --env-file python/.env.compose \
    -f docker-compose.yml -f jvm/runner/compose.yml "$@"
}

docker build --target runner -t riscvcourse-csharp-runner:local csharp &&
install -D -m 644 jvm/runner/broker.py /usr/local/lib/riscvcourse-jvm/broker.py &&
install -m 644 jvm/runner/riscvcourse-jvm-runner.service /etc/systemd/system/ &&
systemctl daemon-reload &&
systemctl restart riscvcourse-jvm-runner &&
dc up -d --build --no-deps csharp-compiler &&
dc exec -T csharp-compiler test -S /runner/runner.sock &&
dc up -d --force-recreate --no-deps traefik
```

On the main VM, set `CSHARP_RUNNER_URL=https://cs.riscvcourse.ru` in the root `.env`, rebuild `check-service` and submit a C# solution to verify the complete path.

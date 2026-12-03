# C and C++ compiler

The service accepts one C17 or C++20 source file over native gRPC. GCC
returns diagnostics and, by default, a relocatable Linux object file for the
container's architecture. Source is limited to 64 KiB and artifacts to 1 MiB.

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

## Running submissions on tests

`Compile` returns an object file by default. Set `executable: true` to link an executable. `Run` accepts that executable, stdin and an optional per-test timeout. Traefik restricts `Run` to the checker VM's source IP. Each test runs in a fresh gVisor container, with no network or host mounts. The executable is written to a separate container-local tmpfs.

On the compiler VM, with the [shared broker service](../jvm/runner/README.md) and `runsc` already installed, run from the repository root:

```sh
dc() {
  docker compose --env-file .env --env-file python/.env.compose \
    -f docker-compose.yml -f jvm/runner/compose.yml "$@"
}

docker build --target runner -t riscvcourse-ccpp-runner:local ccpp &&
install -D -m 644 jvm/runner/broker.py /usr/local/lib/riscvcourse-jvm/broker.py &&
install -m 644 jvm/runner/riscvcourse-jvm-runner.service /etc/systemd/system/ &&
systemctl daemon-reload &&
systemctl restart riscvcourse-jvm-runner &&
dc up -d --build --no-deps ccpp-compiler &&
dc exec -T ccpp-compiler test -S /runner/runner.sock &&
dc up -d --force-recreate --no-deps traefik
```

If an already running `jvm-compiler` or `php-compiler` cannot see `/runner/runner.sock` after the update, recreate that service with the same Compose override and `--no-build --no-deps --force-recreate` to refresh its mount. The updated systemd unit preserves the directory across service restarts.

On the main VM, set `CCPP_RUNNER_URL=https://ccpp.riscvcourse.ru` in the root `.env` and rebuild `check-service`. Submit a C or C++ solution to verify the complete path.

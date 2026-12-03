# Go compiler

`go.riscvcourse.ru:443` serves `riscvcourse.go.v1.Compiler/Compile` and `Run` over gRPC. Submit one `package main` source file of up to 64 KiB. The compiler uses Go 1.27 with the standard library, disables cgo and module downloads, and returns a stripped executable of up to 8 MiB. `timeoutMs` defaults to 25,000 ms.

`Run` is restricted by Traefik to the main checker VM. The shared host broker launches a fresh gVisor container for each test. The test receives its own stdin and timeout. The container has no network or host mounts.

## Deployment

On the compiler VM with Docker `runsc` and the shared broker already installed:

```sh
cd ~/RiscVCourse-Compile-Services
dc() {
  docker compose --env-file .env --env-file python/.env.compose \
    -f docker-compose.yml -f jvm/runner/compose.yml "$@"
}

git pull --ff-only origin main &&
docker build -f go/Dockerfile --target runner -t riscvcourse-go-runner:local . &&
install -D -m 644 jvm/runner/broker.py /usr/local/lib/riscvcourse-jvm/broker.py &&
systemctl restart riscvcourse-jvm-runner &&
dc up -d --build --no-deps go-compiler &&
dc exec -T go-compiler sh -c 'test -S /runner/runner.sock && test -w /runner/runner.sock' &&
dc up -d --force-recreate --no-deps traefik &&
dc ps go-compiler traefik
```

On the main VM set `GO_RUNNER_URL=https://go.riscvcourse.ru` in `~/RiscVCourse/.env`, pull `main`, then run `docker compose up -d --build --no-deps check-service`. Submit a Go solution to verify both RPCs and the resulting verdict. With an empty `GO_RUNNER_URL`, the checker reports compilation diagnostics only.

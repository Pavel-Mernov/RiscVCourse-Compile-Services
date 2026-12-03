# Rust compiler

`rust.riscvcourse.ru:443` serves `riscvcourse.rust.v1.Compiler/Compile` and `Run`. Submit one Rust 2024 source file, up to 64 KiB, using the standard library. Rust 1.100.1 compiles the source into a stripped Linux executable of up to 8 MiB. `timeoutMs` defaults to 25,000 ms.

`Run` is restricted by Traefik to the main checker VM. The shared host broker runs each test in a fresh gVisor container without a network or host mounts. The checker sends the test's stdin and time limit.

## Deployment

On the compiler VM with Docker `runsc` and the shared broker service installed:

```sh
cd ~/RiscVCourse-Compile-Services
dc() {
  docker compose --env-file .env --env-file python/.env.compose \
    -f docker-compose.yml -f jvm/runner/compose.yml "$@"
}

git pull --ff-only origin main &&
docker build -f rust/Dockerfile --target runner -t riscvcourse-rust-runner:local . &&
install -D -m 644 jvm/runner/broker.py /usr/local/lib/riscvcourse-jvm/broker.py &&
systemctl restart riscvcourse-jvm-runner &&
dc up -d --build --no-deps rust-compiler &&
dc exec -T rust-compiler sh -c 'test -S /runner/runner.sock && test -w /runner/runner.sock' &&
dc up -d --force-recreate --no-deps traefik &&
dc ps rust-compiler traefik
```

On the main VM, set `RUST_RUNNER_URL=https://rust.riscvcourse.ru` in `~/RiscVCourse/.env`, pull `main`, and run `docker compose up -d --build --no-deps check-service`. With an empty `RUST_RUNNER_URL`, the checker reports compilation diagnostics only.

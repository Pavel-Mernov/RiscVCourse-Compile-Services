# Private JVM execution

The `java.riscvcourse.ru` host serves Compile and Run over TLS. Traefik
permits Run only from the checker VM's source IP, currently `31.31.201.43/32`.
Update the allowlist in `traefik-routes.yml` if the checker's outbound IP changes.
Run is enabled through a Compose override on the compiler VM. It connects the API to a host broker
through a Unix socket. The Docker socket is available to the trusted host
broker only. Each test starts a fresh container with gVisor, no network,
no host file mounts, resource limits and a bounded stdout/stderr buffer.
There is no fallback to the default OCI runtime.

Install gVisor and register the `runsc` Docker runtime on the compiler VM
using the [official instructions](https://gvisor.dev/docs/user_guide/quick_start/docker/).
Verify it is registered:

```sh
docker info --format '{{json .Runtimes}}'
```

From the root of this repository as root:

```sh
docker build --target runner -t riscvcourse-jvm-runner:local jvm
install -D -m 644 jvm/runner/broker.py /usr/local/lib/riscvcourse-jvm/broker.py
install -m 644 jvm/runner/riscvcourse-jvm-runner.service /etc/systemd/system/
systemctl daemon-reload
systemctl enable --now riscvcourse-jvm-runner
systemctl restart riscvcourse-jvm-runner
```

Build and start the JVM service, then reload the Traefik routes:

```sh
docker compose --env-file .env --env-file python/.env.compose \
  -f docker-compose.yml -f jvm/runner/compose.yml up -d --build --no-deps jvm-compiler
docker compose --env-file .env --env-file python/.env.compose \
  -f docker-compose.yml -f jvm/runner/compose.yml up -d --force-recreate --no-deps traefik
```

Keep both Compose files in later JVM service updates. On the main VM set
`JVM_RUNNER_URL=https://java.riscvcourse.ru` in the main project's root `.env`
and rebuild check-service. The URL is the gRPC origin, without an
RPC path. Java solutions use class `Main` without a package; Kotlin
solutions use a top-level `main` in the default package (`MainKt`).
The checker compiles once and sends a fresh stdin stream for each test.
Without `JVM_RUNNER_URL`, Java and Kotlin stay in compile-only mode.

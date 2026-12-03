# PHP compiler

`php.riscvcourse.ru:443` exposes `riscvcourse.php.v1.Compiler/Compile` via TLS. Laravel calls the PHP 8.4 syntax checker. Source must start with `<?php`. The response contains `success` and, on syntax failure, `diagnostics`.

`Run` accepts the source, stdin and a per-test timeout. Traefik limits this RPC to the checker VM's source IP using the same allowlist as Java/Kotlin. The trusted host broker starts a new `runsc` container for each test, with a read-only root filesystem, no network and no host mounts. The PHP API receives access to the broker's Unix socket through the shared Compose override.

On the compiler VM, verify `runsc` is registered in Docker and the [JVM broker systemd unit](../jvm/runner/README.md) is installed. From the repository root as root:

```sh
dc() {
  docker compose --env-file .env --env-file python/.env.compose \
    -f docker-compose.yml -f jvm/runner/compose.yml "$@"
}
docker build --target runner -t riscvcourse-php-runner:local php &&
install -D -m 644 jvm/runner/broker.py /usr/local/lib/riscvcourse-jvm/broker.py &&
install -m 644 jvm/runner/riscvcourse-jvm-runner.service /etc/systemd/system/ &&
systemctl daemon-reload &&
systemctl restart riscvcourse-jvm-runner &&
dc up -d --build --no-deps php-compiler &&
dc up -d --force-recreate --no-deps traefik &&
dc ps php-compiler traefik
```

Smoke test the published endpoint:

```sh
docker run --rm --user 0:0 -v "$PWD/php:/proto:ro" fullstorydev/grpcurl:v1.9.3 \
  -max-time 15 -import-path /proto -proto compiler.proto \
  -d '{"code":"<?php echo 42;","timeoutMs":3000}' \
  php.riscvcourse.ru:443 riscvcourse.php.v1.Compiler/Compile
```

Expect `"success": true`. Try `<?php echo ;` to check syntax diagnostics.

On the main VM, set `PHP_RUNNER_URL=https://php.riscvcourse.ru` in the root `.env` and rebuild `check-service`. Submit a PHP solution with the `<?php` opening tag to exercise compile and execution together.

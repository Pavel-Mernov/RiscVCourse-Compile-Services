# PHP compiler

`php.riscvcourse.ru:443` exposes `riscvcourse.php.v1.Compiler/Compile` via TLS. Laravel uses the PHP 8.4 CLI to parse the submitted source in lint mode. Source must start with `<?php`. The response contains `success` and, on syntax failure, `diagnostics`. This API checks syntax and produces no executable artifact or test output.

From the repository root on the compiler VM:

```sh
dc() {
  docker compose --env-file .env --env-file python/.env.compose \
    -f docker-compose.yml -f jvm/runner/compose.yml "$@"
}
dc up -d --build --no-deps php-compiler &&
dc up -d --no-deps traefik &&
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

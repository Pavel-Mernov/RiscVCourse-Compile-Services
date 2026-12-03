# JavaScript, TypeScript and JunoScript compiler

Node.js 26 LTS hosts the compiler service. Express serves `GET /health`, and `@grpc/grpc-js` serves `riscvcourse.js.v1.Compiler/Compile`. Both are routed over HTTPS by Traefik. TypeScript 7 builds the service, and the official `@typescript/typescript6` package provides the `transpileModule` API for submitted source.

| Language | Compile operation | Artifact |
| --- | --- | --- |
| `LANGUAGE_JS` | Node.js syntax validation | Original CommonJS or ES module source |
| `LANGUAGE_TS` | Single-file transpilation with syntax diagnostics | CommonJS JavaScript |
| `LANGUAGE_JUNO` | JunoScript parser and diagnostics for a single file with built-in imports | CommonJS launcher requiring `@junoscript/juno@0.1.3` |

The service accepts up to 64 KiB of source. `timeoutMs` defaults to 25,000. Compilation runs in a bounded subprocess and returns diagnostics and the JavaScript artifact. TypeScript transpilation provides single-file syntax diagnostics.

`Run` accepts the compiled JavaScript, its module format, test stdin and the per-test timeout. Traefik restricts `Run` to the checker VM's source IP. The shared broker starts a new gVisor container without a network or host mounts for each test. The runtime image includes JunoScript for generated CommonJS launchers.

JunoScript 0.1.3 can parse decimal integers with `BigInt` from `juno:types`. Annotate the operands explicitly for the current analyzer:

```junoscript
import { console } from 'juno:node'
import { BigInt } from 'juno:types'

const lines = console.readLines()
const a: BigInt = BigInt(lines[0].trim())
const b: BigInt = BigInt(lines[1].trim())
console.log((a + b).toString())
```

On the compiler VM with `runsc` and the shared systemd broker already installed, run from the repository root:

```sh
dc() {
  docker compose --env-file .env --env-file python/.env.compose \
    -f docker-compose.yml -f jvm/runner/compose.yml "$@"
}
docker build --target runner -t riscvcourse-js-runner:local js &&
install -D -m 644 jvm/runner/broker.py /usr/local/lib/riscvcourse-jvm/broker.py &&
install -m 644 jvm/runner/riscvcourse-jvm-runner.service /etc/systemd/system/ &&
systemctl daemon-reload &&
systemctl restart riscvcourse-jvm-runner &&
dc up -d --build --no-deps js-compiler &&
dc exec -T js-compiler test -S /runner/runner.sock &&
dc up -d --force-recreate --no-deps traefik &&
curl -fsS https://js.riscvcourse.ru/health
```

```sh
docker run --rm --user 0:0 -v "$PWD/js:/proto:ro" fullstorydev/grpcurl:v1.9.3 \
  -max-time 15 -import-path /proto -proto compiler.proto \
  -d '{"language":"LANGUAGE_TS","code":"const x: number = 42; console.log(x);"}' \
  js.riscvcourse.ru:443 riscvcourse.js.v1.Compiler/Compile
```

Set `JS_RUNNER_URL=https://js.riscvcourse.ru` in the main VM's project `.env` and rebuild `check-service` to enable test verdicts. Set `JS_COMPILER_URL` only when overriding the default compile-only endpoint.

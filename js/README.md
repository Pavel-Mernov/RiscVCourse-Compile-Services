# JavaScript, TypeScript and JunoScript compiler

Node.js 26 LTS hosts the compiler service. Express serves `GET /health`, and `@grpc/grpc-js` serves `riscvcourse.js.v1.Compiler/Compile`. Both are routed over HTTPS by Traefik. TypeScript 7 builds the service, and the official `@typescript/typescript6` package provides the `transpileModule` API for submitted source.

| Language | Compile operation | Artifact |
| --- | --- | --- |
| `LANGUAGE_JS` | Node.js syntax validation | Original CommonJS or ES module source |
| `LANGUAGE_TS` | Single-file transpilation with syntax diagnostics | CommonJS JavaScript |
| `LANGUAGE_JUNO` | JunoScript parser and diagnostics for a single file with built-in imports | CommonJS launcher requiring `@junoscript/juno@0.1.3` |

The service accepts up to 64 KiB of source. `timeoutMs` defaults to 25,000. Compilation runs in a bounded subprocess. The service returns diagnostics and the JavaScript artifact. Transpilation does not perform TypeScript project-wide type checking or run the submitted program.

JunoScript 0.1.3 can parse decimal integers with `BigInt` from `juno:types`. Annotate the operands explicitly for the current analyzer:

```junoscript
import { console } from 'juno:node'
import { BigInt } from 'juno:types'

const lines = console.readLines()
const a: BigInt = BigInt(lines[0].trim())
const b: BigInt = BigInt(lines[1].trim())
console.log((a + b).toString())
```

On the compiler VM, from the repository root:

```sh
dc() {
  docker compose --env-file .env --env-file python/.env.compose \
    -f docker-compose.yml -f jvm/runner/compose.yml "$@"
}
dc up -d --build --no-deps js-compiler &&
dc up -d --force-recreate --no-deps traefik &&
curl -fsS https://js.riscvcourse.ru/health
```

```sh
docker run --rm --user 0:0 -v "$PWD/js:/proto:ro" fullstorydev/grpcurl:v1.9.3 \
  -max-time 15 -import-path /proto -proto compiler.proto \
  -d '{"language":"LANGUAGE_TS","code":"const x: number = 42; console.log(x);"}' \
  js.riscvcourse.ru:443 riscvcourse.js.v1.Compiler/Compile
```

Rebuild `check-service` on the main VM to enable compile-only submissions for JS, TS and JunoScript. Set `JS_COMPILER_URL` in its project `.env` only when overriding the default `https://js.riscvcourse.ru/riscvcourse.js.v1.Compiler/Compile`.

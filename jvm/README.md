# Java and Kotlin compiler

Spring Boot hosts a native gRPC API using generated Java stubs and a Kotlin
service. The service compiles one source file with JDK 21 javac or Kotlin 2.1.20
and returns diagnostics and a JAR of classes on success. The JAR has no
entry-point manifest or bundled dependencies. Running solutions and testing
their output are separate operations.

Point `java.riscvcourse.ru` at the compiler VM. From the repository root:

```sh
docker compose up -d --build jvm-compiler
docker compose up -d --force-recreate traefik
```

Check both languages:

```sh
grpcurl -import-path jvm/src/main/proto -proto compiler.proto \
  -d '{"language":"LANGUAGE_JAVA","code":"public class Main { public static void main(String[] args) { System.out.println(5); } }"}' \
  java.riscvcourse.ru:443 riscvcourse.jvm.v1.Compiler/Compile

grpcurl -import-path jvm/src/main/proto -proto compiler.proto \
  -d '{"language":"LANGUAGE_KOTLIN","code":"fun main() { println(5) }"}' \
  java.riscvcourse.ru:443 riscvcourse.jvm.v1.Compiler/Compile
```

Both calls should return `success: true` and a base64 `jar`. The default
filename is `Main.java` or `Main.kt`. For a different public Java class,
set `filename` to its matching Java filename. Requests are limited to
64 KiB of source. Compiler time defaults to 25 seconds.

For private per-test execution, see [the gVisor runner setup](runner/README.md).

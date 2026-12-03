FROM rust:1.100.1-slim-bookworm AS toolchain

FROM toolchain AS build
RUN apt-get update && apt-get install -y --no-install-recommends protobuf-compiler \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /src
COPY rust/Cargo.toml rust/Cargo.lock rust/build.rs rust/compiler.proto ./
COPY rust/src ./src
RUN cargo build --locked --release -j 2

FROM debian:bookworm-slim AS runner
COPY ccpp/runner.sh /usr/local/bin/run-solution
USER 65534:65534
ENTRYPOINT ["/usr/bin/timeout", "--signal=TERM", "--kill-after=1s"]

FROM toolchain AS compiler
WORKDIR /app
COPY --from=build /src/target/release/rust-compiler /usr/local/bin/rust-compiler
USER 65534:65534
EXPOSE 8080
ENTRYPOINT ["/usr/local/bin/rust-compiler"]

FROM debian:bookworm-slim AS build
RUN apt-get update && apt-get install -y --no-install-recommends \
    cmake g++ make libgrpc++-dev protobuf-compiler protobuf-compiler-grpc libprotobuf-dev libunicorn-dev
WORKDIR /src
COPY riscv/src/main/proto/compiler.proto riscv/src/main/proto/
COPY asm/CMakeLists.txt asm/debugger.proto asm/main.cpp asm/
RUN cmake -S asm -B build -DCMAKE_BUILD_TYPE=Release && cmake --build build -j2

FROM debian:bookworm-slim
RUN apt-get update && apt-get install -y --no-install-recommends \
    libgrpc++1.51 libunicorn2 nasm util-linux && rm -rf /var/lib/apt/lists/*
COPY --from=build /src/build/asm-compiler /usr/local/bin/
USER 65534:65534
EXPOSE 8080
ENTRYPOINT ["/usr/local/bin/asm-compiler"]

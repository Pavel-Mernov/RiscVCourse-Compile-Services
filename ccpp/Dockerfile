FROM debian:bookworm-slim AS build
RUN apt-get update && apt-get install -y --no-install-recommends \
    cmake g++ make libgrpc++-dev libprotobuf-dev protobuf-compiler protobuf-compiler-grpc
WORKDIR /src
COPY CMakeLists.txt compiler.proto main.cpp sandbox_runner.h ./
RUN cmake -S . -B build -DCMAKE_BUILD_TYPE=Release && cmake --build build -j2

FROM debian:bookworm-slim AS runner
RUN apt-get update && apt-get install -y --no-install-recommends libstdc++6 \
    && rm -rf /var/lib/apt/lists/*
COPY runner.sh /usr/local/bin/run-solution
USER 65534:65534
ENTRYPOINT ["/usr/bin/timeout", "--signal=TERM", "--kill-after=1s"]

FROM debian:bookworm-slim AS compiler
RUN apt-get update && apt-get install -y --no-install-recommends \
    g++ libgrpc++1.51 util-linux && rm -rf /var/lib/apt/lists/*
COPY --from=build /src/build/ccpp-compiler /usr/local/bin/
USER 65534:65534
EXPOSE 8080
ENTRYPOINT ["/usr/local/bin/ccpp-compiler"]

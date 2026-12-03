FROM golang:1.27.4-alpine AS toolchain

FROM toolchain AS build
RUN apk add --no-cache protoc \
    && go install google.golang.org/protobuf/cmd/protoc-gen-go@v1.36.12 \
    && go install google.golang.org/grpc/cmd/protoc-gen-go-grpc@v1.6.2
WORKDIR /src
COPY go/go.mod go/go.sum ./
RUN go mod download
COPY go/*.go go/compiler.proto ./
RUN mkdir rpc \
    && protoc --go_out=rpc --go_opt=paths=source_relative \
      --go-grpc_out=rpc --go-grpc_opt=paths=source_relative compiler.proto \
    && CGO_ENABLED=0 go build -mod=readonly -trimpath -o /out/go-compiler .

FROM debian:bookworm-slim AS runner
COPY ccpp/runner.sh /usr/local/bin/run-solution
USER 65534:65534
ENTRYPOINT ["/usr/bin/timeout", "--signal=TERM", "--kill-after=1s"]

FROM toolchain AS compiler
WORKDIR /app
COPY --from=build /out/go-compiler /usr/local/bin/go-compiler
USER 65534:65534
EXPOSE 8080
ENTRYPOINT ["/usr/local/bin/go-compiler"]

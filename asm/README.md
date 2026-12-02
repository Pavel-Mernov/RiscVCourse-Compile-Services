# x86-64 assembly service

NASM assembles a flat binary and Unicorn emulates it. The service accepts
native gRPC over TLS and uses the repository's existing Compiler protobuf.
Set the DNS record for `asm.riscvcourse.ru` to the compiler VM, then run
`docker compose up -d --build traefik asm-compiler` from the repository root.
On an existing deployment, recreate Traefik to load the updated routes:
`docker compose up -d --force-recreate traefik`.

From the repository root, with grpcurl installed:

```sh
grpcurl -import-path asm -import-path riscv/src/main/proto -proto debugger.proto \
  -d '{"program":{"code":"mov rax, 2\nadd rax, 3\nhlt"},"maxSteps":3}' \
  asm.riscvcourse.ru:443 riscvcourse.x86.v1.Debugger/Trace
```

`Trace` returns an initial snapshot followed by one snapshot per completed
step, including RIP, general-purpose registers, and arithmetic flags. The
example ends with RAX equal to 5. Trace defaults to 64 steps and caps at 256.
Each call starts a fresh emulation. `Compiler/Compile` runs up to 100,000 steps
and returns the final registers. This endpoint uses native gRPC; the existing
browser gRPC-Web JSON client requires an adapter.

Execution begins at the first byte of a 64-bit flat binary at address
`0x100000`. Use `hlt` or the emulated Linux exit syscall to end execution.
The emulator handles stdin reads to stack memory, stdout/stderr writes and
exit in-process, and does not forward syscalls to the host. It does not load
ELF files or provide a Linux userspace. NASM preprocessing and external
includes are disabled. Programs are limited to 10 KiB of source, 64 KiB of
binary and 64 KiB per I/O stream. The emulation timeout defaults to 25 seconds.

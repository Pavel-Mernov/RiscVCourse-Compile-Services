"""Trusted host broker. It accepts fixed-format jobs on a local Unix socket."""
import asyncio
import os
from pathlib import Path
import struct
import uuid


SOCKET = Path("/run/riscvcourse-jvm/runner.sock")
JVM_IMAGE = "riscvcourse-jvm-runner:local"
PHP_IMAGE = "riscvcourse-php-runner:local"
CCPP_IMAGE = "riscvcourse-ccpp-runner:local"
JS_IMAGE = "riscvcourse-js-runner:local"
SINGLE_ARTIFACT_IMAGES = {3: PHP_IMAGE, 4: CCPP_IMAGE, 5: "riscvcourse-csharp-runner:local", 6: JS_IMAGE, 7: JS_IMAGE,
                          8: "riscvcourse-go-runner:local", 9: "riscvcourse-rust-runner:local"}
ARTIFACT_LIMITS = {1: 1024 * 1024, 2: 1024 * 1024, 3: 64 * 1024, 4: 1024 * 1024, 5: 1024 * 1024,
                   6: 512 * 1024, 7: 512 * 1024, 8: 8 * 1024 * 1024, 9: 8 * 1024 * 1024}
OUTPUT_LIMIT = 64 * 1024
busy = False


class OutputLimit(Exception):
    pass


async def read_output(stream):
    result = bytearray()
    while chunk := await stream.read(8192):
        if len(result) + len(chunk) > OUTPUT_LIMIT:
            raise OutputLimit
        result.extend(chunk)
    return bytes(result)


async def send_input(process, artifact, stdin):
    try:
        process.stdin.write(artifact)
        process.stdin.write(stdin)
        await process.stdin.drain()
    except (BrokenPipeError, ConnectionResetError):
        pass
    finally:
        process.stdin.close()


async def remove_container(name):
    cleanup = await asyncio.create_subprocess_exec(
        "/usr/bin/docker", "rm", "-f", name,
        stdout=asyncio.subprocess.DEVNULL, stderr=asyncio.subprocess.DEVNULL,
    )
    try:
        await asyncio.wait_for(cleanup.wait(), 3)
    except TimeoutError:
        cleanup.kill()
        await cleanup.wait()


async def run(artifact, stdin, language, timeout):
    name = f"riscvcourse-runner-job-{uuid.uuid4().hex}"
    duration = f"{timeout / 1000:.3f}s"
    options = ()
    if language in SINGLE_ARTIFACT_IMAGES:
        image = SINGLE_ARTIFACT_IMAGES[language]
        command = (image, duration, "/bin/sh", "/usr/local/bin/run-solution", str(len(artifact)))
        if language == 4:
            options = ("--tmpfs", "/work:rw,exec,nosuid,nodev,size=4m,mode=1777")
        if language in (8, 9):
            options = ("--tmpfs", "/work:rw,exec,nosuid,nodev,size=12m,mode=1777")
        if language in (6, 7):
            command += ("cjs" if language == 6 else "mjs",)
    else:
        command = (JVM_IMAGE, duration, "/bin/sh", "/usr/local/bin/run-solution",
                   str(len(artifact)), "Main" if language == 1 else "MainKt")
    process = await asyncio.create_subprocess_exec(
        "/usr/bin/docker", "run", "--rm", "-i", "--pull=never",
        "--name", name, "--runtime=runsc", "--network=none", "--read-only",
        "--cap-drop=ALL", "--security-opt=no-new-privileges", "--pids-limit=64",
        "--memory=192m", "--memory-swap=192m", "--cpus=1", "--log-driver=none",
        "--tmpfs", "/tmp:rw,noexec,nosuid,nodev,size=4m,mode=1777",
        *options, *command,
        stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE,
    )
    tasks = (
        asyncio.create_task(send_input(process, artifact, stdin)),
        asyncio.create_task(read_output(process.stdout)),
        asyncio.create_task(read_output(process.stderr)),
    )
    try:
        async with asyncio.timeout(timeout / 1000 + 3):
            _, stdout, stderr = await asyncio.gather(*tasks)
            status = await process.wait()
        if status in (125, 126, 127):
            return 3, b"", b""
        if status == 124:
            return 2, b"", b""
        if status:
            return 1, stdout, stderr or f"Program exited with code {status}".encode()
        return 0, stdout, b""
    except TimeoutError:
        return 2, b"", b""
    except OutputLimit:
        return 1, b"", b"Program output exceeded the size limit"
    finally:
        if process.returncode is None:
            await remove_container(name)
            if process.returncode is None:
                try:
                    process.kill()
                except ProcessLookupError:
                    pass
        for task in tasks:
            task.cancel()
        await asyncio.gather(*tasks, return_exceptions=True)
        if process.returncode is None:
            await process.communicate()


async def handle(reader, writer):
    global busy
    if busy:
        try:
            writer.write(struct.pack(">BII", 4, 0, 0))
            await writer.drain()
        finally:
            writer.close()
        return
    busy = True
    try:
        async with asyncio.timeout(3):
            timeout, language, artifact_size, input_size = struct.unpack(">IBII", await reader.readexactly(13))
            if not (1 <= timeout <= 60_000 and 1 <= artifact_size <= ARTIFACT_LIMITS.get(language, 0)
                    and input_size <= 64 * 1024):
                raise ValueError("Invalid job")
            artifact = await reader.readexactly(artifact_size)
            stdin = await reader.readexactly(input_size)
        result = await run(artifact, stdin, language, timeout)
    except (OSError, TimeoutError, ValueError, asyncio.IncompleteReadError):
        result = (3, b"", b"")
    finally:
        busy = False
    status, stdout, stderr = result
    try:
        writer.write(struct.pack(">BI", status, len(stdout)) + stdout + struct.pack(">I", len(stderr)) + stderr)
        await writer.drain()
    except (BrokenPipeError, ConnectionResetError):
        pass
    finally:
        writer.close()


async def main():
    os.umask(0o077)
    SOCKET.unlink(missing_ok=True)
    server = await asyncio.start_unix_server(handle, path=SOCKET, backlog=4)
    os.chown(SOCKET, 65534, 65534)
    async with server:
        await server.serve_forever()


if __name__ == "__main__":
    asyncio.run(main())

import asyncio
import json
import os
import resource
import struct
import tempfile
from pathlib import Path

from fastapi import FastAPI, Request, Response


MAX_CODE_BYTES = 10 * 1024
MAX_INPUT_BYTES = 64 * 1024
MAX_OUTPUT_BYTES = 64 * 1024
MAX_TIMEOUT_MS = 60_000
WORKERS = max(1, int(os.getenv("MAX_CONCURRENT_COMPILATIONS", "2")))
CAPACITY = max(0, int(os.getenv("COMPILATION_QUEUE_CAPACITY", "32")))
SERVICE_PATH = "/riscvcourse.compiler.v1.Compiler/Compile"

app = FastAPI(title="RiscVCourse Python compiler", docs_url=None, redoc_url=None)
RUNNER = Path(__file__).with_name("runner.py")
slots = asyncio.Semaphore(WORKERS)
admission_lock = asyncio.Lock()
admitted = 0


class RpcError(Exception):
    def __init__(self, status: int, message: str):
        self.status = status
        self.message = message


def grpc_frame(payload: dict) -> bytes:
    body = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode()
    return b"\x00" + struct.pack(">I", len(body)) + body


def grpc_trailer(status: int = 0, message: str = "") -> bytes:
    value = f"grpc-status: {status}\r\ngrpc-message: {message}\r\n".encode()
    return b"\x80" + struct.pack(">I", len(value)) + value


def parse_request(body: bytes) -> dict:
    if len(body) < 5 or body[0] != 0:
        raise RpcError(3, "Некорректный кадр gRPC-Web")
    size = struct.unpack(">I", body[1:5])[0]
    if size != len(body) - 5:
        raise RpcError(3, "Некорректная длина кадра gRPC-Web")
    try:
        payload = json.loads(body[5:].decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError):
        raise RpcError(3, "Некорректное JSON-сообщение")
    if not isinstance(payload, dict):
        raise RpcError(3, "Ожидался объект запроса")
    return payload


def validate(payload: dict) -> tuple[str, str, str, int]:
    code = payload.get("code", "")
    stdin = payload.get("input", "")
    filename = payload.get("filename", "")
    timeout = payload.get("timeoutMs", 25_000)
    if not isinstance(code, str) or not code:
        raise RpcError(3, "Нет кода в теле запроса")
    if len(code.encode()) > MAX_CODE_BYTES:
        raise RpcError(3, "Превышен максимальный размер кода: 10 Кбайт")
    if not isinstance(stdin, str) or len(stdin.encode()) > MAX_INPUT_BYTES:
        raise RpcError(3, "Превышен максимальный размер входных данных: 64 Кбайт")
    if (
        not isinstance(filename, str)
        or filename in {".", ".."}
        or "\x00" in filename
        or len(filename.encode()) > 255
        or (filename and Path(filename).name != filename)
    ):
        raise RpcError(3, "Недопустимое имя входного файла")
    if filename and not stdin:
        raise RpcError(3, "Нет входных данных для имени файла")
    if not isinstance(timeout, int) or isinstance(timeout, bool) or not 0 < timeout <= MAX_TIMEOUT_MS:
        raise RpcError(3, "Таймаут должен быть от 1 до 60000 мс")
    return code, stdin, filename, timeout


def restrict_process() -> None:
    resource.setrlimit(resource.RLIMIT_CPU, (61, 61))
    resource.setrlimit(resource.RLIMIT_AS, (256 * 1024 * 1024,) * 2)
    resource.setrlimit(resource.RLIMIT_FSIZE, (MAX_OUTPUT_BYTES,) * 2)
    resource.setrlimit(resource.RLIMIT_NOFILE, (32, 32))
    resource.setrlimit(resource.RLIMIT_NPROC, (16, 16))
    if os.getuid() == 0:
        os.setgroups([])
        os.setgid(65534)
        os.setuid(65534)


async def read_limited(stream: asyncio.StreamReader) -> bytes:
    result = bytearray()
    while chunk := await stream.read(4096):
        result.extend(chunk)
        if len(result) > MAX_OUTPUT_BYTES:
            raise RpcError(8, "Превышен максимальный размер вывода: 64 Кбайт")
    return bytes(result)


async def send_input(writer: asyncio.StreamWriter, stdin: str) -> None:
    try:
        writer.write(stdin.encode())
        await writer.drain()
    except (BrokenPipeError, ConnectionResetError):
        pass
    finally:
        writer.close()


async def execute(code: str, stdin: str, filename: str, timeout_ms: int) -> dict:
    with tempfile.TemporaryDirectory(prefix="python-compile-") as directory:
        workdir = Path(directory)
        workdir.chmod(0o755)
        source = workdir / "main.py"
        source.write_text(code, encoding="utf-8")
        source.chmod(0o644)
        if filename:
            input_file = workdir / filename
            input_file.write_text(stdin, encoding="utf-8")
            input_file.chmod(0o644)
        process = await asyncio.create_subprocess_exec(
            "/usr/local/bin/python", "-I", "-B", str(RUNNER), str(source),
            cwd=workdir,
            stdin=asyncio.subprocess.PIPE,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
            env={"PATH": "/usr/local/bin:/usr/bin:/bin", "PYTHONIOENCODING": "utf-8"},
            preexec_fn=restrict_process,
        )
        input_task = asyncio.create_task(send_input(process.stdin, stdin))
        stdout_task = asyncio.create_task(read_limited(process.stdout))
        stderr_task = asyncio.create_task(read_limited(process.stderr))
        tasks = (input_task, stdout_task, stderr_task)
        try:
            async with asyncio.timeout(timeout_ms / 1000):
                _, stdout, stderr = await asyncio.gather(*tasks)
                await process.wait()
        except (TimeoutError, RpcError, asyncio.CancelledError) as error:
            if process.returncode is None:
                try:
                    process.kill()
                except ProcessLookupError:
                    pass
            for task in tasks:
                task.cancel()
            await asyncio.gather(*tasks, return_exceptions=True)
            await process.communicate()
            if isinstance(error, TimeoutError):
                return {"output": "", "error": f"Превышен лимит времени: {timeout_ms} мс", "registers": []}
            raise
        error = stderr.decode("utf-8", errors="replace")
        if process.returncode and not error:
            error = f"Процесс завершился с кодом {process.returncode}"
        return {
            "output": stdout.decode("utf-8", errors="replace"),
            "error": error,
            "registers": [],
        }


@app.get("/health")
async def health() -> dict:
    return {"status": "ok", "language": "python3"}


@app.post(SERVICE_PATH)
async def compile_code(request: Request) -> Response:
    global admitted
    media_type = "application/grpc-web+json"
    try:
        payload = parse_request(await request.body())
        arguments = validate(payload)
        async with admission_lock:
            if admitted >= WORKERS + CAPACITY:
                raise RpcError(8, "Очередь компиляции заполнена")
            admitted += 1
        try:
            async with slots:
                result = await execute(*arguments)
        finally:
            async with admission_lock:
                admitted -= 1
        body = grpc_frame(result) + grpc_trailer()
    except RpcError as error:
        body = grpc_trailer(error.status, error.message)
    except Exception:
        body = grpc_trailer(13, "Внутренняя ошибка сервиса компиляции")
    return Response(body, media_type=media_type, headers={"grpc-status": "0"})

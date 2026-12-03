use std::{
    env,
    fs::{self, File},
    io::{self, Read},
    process::{Command, Stdio},
    sync::Arc,
    time::Duration,
};

use tokio::{
    io::{AsyncReadExt, AsyncWriteExt},
    net::UnixStream,
    sync::Semaphore,
    task, time,
};
use tonic::{Request, Response, Status, transport::Server};

mod rpc {
    tonic::include_proto!("riscvcourse.rust.v1");
}

use rpc::{
    CompileRequest, CompileResponse, RunRequest, RunResponse,
    compiler_server::{Compiler, CompilerServer},
};

const SOURCE_LIMIT: usize = 64 * 1024;
const ARTIFACT_LIMIT: usize = 8 * 1024 * 1024;
const STREAM_LIMIT: usize = 64 * 1024;
const DIAGNOSTIC_LIMIT: usize = 8192;

struct Service {
    compilation_slot: Arc<Semaphore>,
}

fn timeout_ms(requested: Option<u32>) -> Result<u32, Status> {
    match requested.unwrap_or(25_000) {
        value @ 1..=60_000 => Ok(value),
        _ => Err(Status::invalid_argument("timeout_ms must be 1 to 60000")),
    }
}

#[tonic::async_trait]
impl Compiler for Service {
    async fn compile(
        &self,
        request: Request<CompileRequest>,
    ) -> Result<Response<CompileResponse>, Status> {
        let request = request.into_inner();
        if request.code.trim().is_empty() || request.code.len() > SOURCE_LIMIT {
            return Err(Status::invalid_argument(
                "Rust source must contain 1 to 65536 bytes",
            ));
        }
        let limit = timeout_ms(request.timeout_ms)?;
        let permit = self
            .compilation_slot
            .clone()
            .try_acquire_owned()
            .map_err(|_| Status::resource_exhausted("Compiler busy"))?;
        let result = task::spawn_blocking(move || {
            let _permit = permit;
            build(&request.code, limit)
        })
        .await
        .map_err(compiler_failure)??;
        Ok(Response::new(result))
    }

    async fn run(&self, request: Request<RunRequest>) -> Result<Response<RunResponse>, Status> {
        let request = request.into_inner();
        if request.executable.is_empty()
            || request.executable.len() > ARTIFACT_LIMIT
            || request.input.len() > STREAM_LIMIT
        {
            return Err(Status::invalid_argument(
                "Invalid Rust executable or test input size",
            ));
        }
        let limit = timeout_ms(request.timeout_ms)?;
        let path = env::var_os("RUST_RUNNER_SOCKET")
            .filter(|path| !path.is_empty())
            .ok_or_else(|| Status::unavailable("Rust runner is not configured"))?;
        let budget = Duration::from_millis(u64::from(limit) + 4000);
        let (code, output, stderr) = time::timeout(budget, execute(path, request, limit))
            .await
            .map_err(|_| Status::deadline_exceeded("Rust runner did not respond in time"))?
            .map_err(|err| {
                eprintln!("Rust runner connection: {err}");
                Status::unavailable("Rust runner connection failed")
            })?;
        let result = match code {
            0 => RunResponse {
                output,
                ..RunResponse::default()
            },
            1 => RunResponse {
                output,
                error: if stderr.is_empty() {
                    b"Rust program failed".to_vec()
                } else {
                    stderr
                },
                ..RunResponse::default()
            },
            2 => RunResponse {
                timed_out: true,
                ..RunResponse::default()
            },
            4 => return Err(Status::resource_exhausted("Sandbox runner busy")),
            _ => return Err(Status::unavailable("Rust sandbox unavailable")),
        };
        Ok(Response::new(result))
    }
}

fn compiler_failure(error: impl std::fmt::Display) -> Status {
    eprintln!("Rust compiler infrastructure: {error}");
    Status::internal("Rust compiler infrastructure failed")
}

fn build(code: &str, limit: u32) -> Result<CompileResponse, Status> {
    let work = tempfile::tempdir().map_err(compiler_failure)?;
    let dir = work.path();
    fs::write(dir.join("main.rs"), code).map_err(compiler_failure)?;
    let diagnostics = dir.join("diagnostics");
    let stderr = File::create(&diagnostics).map_err(compiler_failure)?;

    let result = Command::new("/usr/bin/timeout")
        .args([
            "--kill-after=1s",
            &format!("{}.{:03}s", limit / 1000, limit % 1000),
        ])
        .args([
            "/usr/bin/prlimit",
            "--fsize=8388608",
            "--core=0",
            "--",
            "/usr/local/cargo/bin/rustc",
        ])
        .args([
            "--edition=2024",
            "--crate-name",
            "solution",
            "--color=never",
            "-C",
            "opt-level=1",
            "-C",
            "strip=symbols",
            "-o",
            "solution",
            "main.rs",
        ])
        .current_dir(dir)
        .env_clear()
        .env("PATH", "/usr/local/cargo/bin:/usr/bin:/bin")
        .env("RUSTUP_HOME", "/usr/local/rustup")
        .env("TMPDIR", dir)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(stderr)
        .status()
        .map_err(compiler_failure)?;

    match result.code() {
        Some(0) => {}
        Some(124 | 137) => {
            return Err(Status::deadline_exceeded(
                "Rust compilation time limit exceeded",
            ));
        }
        Some(125..=127) | None => return Err(compiler_failure(result)),
        _ => {
            let mut log = Vec::new();
            File::open(diagnostics)
                .and_then(|file| file.take(DIAGNOSTIC_LIMIT as u64).read_to_end(&mut log))
                .map_err(compiler_failure)?;
            let output = String::from_utf8_lossy(&log);
            let message = output.trim();
            return Ok(CompileResponse {
                diagnostics: if message.is_empty() {
                    "Rust compilation failed".into()
                } else {
                    message.into()
                },
                ..CompileResponse::default()
            });
        }
    }

    let mut executable = Vec::new();
    File::open(dir.join("solution"))
        .and_then(|file| {
            file.take(ARTIFACT_LIMIT as u64 + 1)
                .read_to_end(&mut executable)
        })
        .map_err(compiler_failure)?;
    if executable.is_empty() || executable.len() > ARTIFACT_LIMIT {
        return Ok(CompileResponse {
            diagnostics: "Rust executable must fit within 8 MiB".into(),
            ..CompileResponse::default()
        });
    }
    Ok(CompileResponse {
        success: true,
        executable,
        ..CompileResponse::default()
    })
}

async fn execute(
    path: std::ffi::OsString,
    request: RunRequest,
    limit: u32,
) -> io::Result<(u8, Vec<u8>, Vec<u8>)> {
    let mut socket = UnixStream::connect(path).await?;
    let mut header = [0; 13];
    header[..4].copy_from_slice(&limit.to_be_bytes());
    header[4] = 9;
    header[5..9].copy_from_slice(&(request.executable.len() as u32).to_be_bytes());
    header[9..].copy_from_slice(&(request.input.len() as u32).to_be_bytes());
    socket.write_all(&header).await?;
    socket.write_all(&request.executable).await?;
    socket.write_all(request.input.as_bytes()).await?;
    socket.shutdown().await?;

    let status = socket.read_u8().await?;
    let output = read_stream(&mut socket).await?;
    let stderr = read_stream(&mut socket).await?;
    Ok((status, output, stderr))
}

async fn read_stream(socket: &mut UnixStream) -> io::Result<Vec<u8>> {
    let length = socket.read_u32().await? as usize;
    if length > STREAM_LIMIT {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            "Runner stream exceeds limit",
        ));
    }
    let mut output = vec![0; length];
    socket.read_exact(&mut output).await?;
    Ok(output)
}

#[tokio::main(flavor = "multi_thread", worker_threads = 2)]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    let compiler = CompilerServer::new(Service {
        compilation_slot: Arc::new(Semaphore::new(1)),
    })
    .max_decoding_message_size(ARTIFACT_LIMIT + STREAM_LIMIT + 1024)
    .max_encoding_message_size(ARTIFACT_LIMIT + 1024);
    eprintln!("Rust compiler listening on :8080");
    Server::builder()
        .add_service(compiler)
        .serve("0.0.0.0:8080".parse()?)
        .await?;
    Ok(())
}

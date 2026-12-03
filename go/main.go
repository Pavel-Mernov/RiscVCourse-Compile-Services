package main

import (
	"bytes"
	"context"
	"errors"
	"go/parser"
	"go/token"
	"io"
	"log"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"syscall"
	"time"

	"google.golang.org/grpc"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/status"
	"riscvcourse/go-compiler/rpc"
)

const (
	sourceLimit     = 64 * 1024
	artifactLimit   = 8 * 1024 * 1024
	streamLimit     = 64 * 1024
	diagnosticLimit = 8192
)

type compiler struct {
	rpc.UnimplementedCompilerServer
	slot chan struct{}
}

func timeLimit(value *uint32) (time.Duration, error) {
	if value == nil {
		return 25 * time.Second, nil
	}
	if *value == 0 || *value > 60000 {
		return 0, status.Error(codes.InvalidArgument, "timeout_ms must be 1 to 60000")
	}
	return time.Duration(*value) * time.Millisecond, nil
}

type diagnosticLog struct{ buffer bytes.Buffer }

func (log *diagnosticLog) Write(data []byte) (int, error) {
	log.buffer.Write(data[:min(len(data), diagnosticLimit-log.buffer.Len())])
	return len(data), nil
}

func (service *compiler) Compile(ctx context.Context, request *rpc.CompileRequest) (*rpc.CompileResponse, error) {
	code := request.GetCode()
	if strings.TrimSpace(code) == "" || len(code) > sourceLimit {
		return nil, status.Error(codes.InvalidArgument, "Go source must contain 1 to 65536 bytes")
	}
	limit, err := timeLimit(request.TimeoutMs)
	if err != nil {
		return nil, err
	}
	file, err := parser.ParseFile(token.NewFileSet(), "main.go", code, parser.PackageClauseOnly)
	if err != nil {
		return &rpc.CompileResponse{Diagnostics: err.Error()}, nil
	}
	if file.Name.Name != "main" {
		return &rpc.CompileResponse{Diagnostics: "Go solution must use package main"}, nil
	}

	select {
	case service.slot <- struct{}{}:
		defer func() { <-service.slot }()
	default:
		return nil, status.Error(codes.ResourceExhausted, "Compiler busy")
	}
	ctx, cancel := context.WithTimeout(ctx, limit)
	defer cancel()
	return build(ctx, code)
}

func build(ctx context.Context, code string) (*rpc.CompileResponse, error) {
	dir, err := os.MkdirTemp("", "go-compile-")
	if err != nil {
		return nil, compilerFailure(err)
	}
	defer os.RemoveAll(dir)
	if err := os.WriteFile(filepath.Join(dir, "main.go"), []byte(code), 0600); err != nil {
		return nil, compilerFailure(err)
	}

	var diagnostics diagnosticLog
	command := exec.CommandContext(ctx, "/usr/local/go/bin/go", "build", "-p=2", "-trimpath", "-buildvcs=false", "-ldflags=-s -w", "-o", "solution", "main.go")
	command.Dir = dir
	command.Env = []string{
		"PATH=/usr/local/go/bin:/usr/bin:/bin", "GOENV=off", "GOTOOLCHAIN=local", "GO111MODULE=off",
		"GOPROXY=off", "GOSUMDB=off", "CGO_ENABLED=0", "GOMAXPROCS=2", "GOCACHE=/cache",
		"GOTMPDIR=" + dir, "GOPATH=" + filepath.Join(dir, "gopath"),
	}
	command.Stdout, command.Stderr = &diagnostics, &diagnostics
	command.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
	command.Cancel = func() error {
		err := syscall.Kill(-command.Process.Pid, syscall.SIGKILL)
		if errors.Is(err, syscall.ESRCH) {
			return os.ErrProcessDone
		}
		return err
	}
	command.WaitDelay = 2 * time.Second
	err = command.Run()
	if ctx.Err() != nil {
		return nil, status.FromContextError(ctx.Err()).Err()
	}
	if err != nil {
		var exit *exec.ExitError
		if !errors.As(err, &exit) || exit.ExitCode() < 0 || strings.Contains(diagnostics.buffer.String(), "no space left on device") {
			return nil, compilerFailure(err)
		}
		message := strings.TrimSpace(strings.ToValidUTF8(diagnostics.buffer.String(), "�"))
		if message == "" {
			message = "Go compilation failed"
		}
		return &rpc.CompileResponse{Diagnostics: message}, nil
	}
	artifact, err := os.Open(filepath.Join(dir, "solution"))
	if err != nil {
		return nil, compilerFailure(err)
	}
	defer artifact.Close()
	executable, err := io.ReadAll(io.LimitReader(artifact, artifactLimit+1))
	if err != nil {
		return nil, compilerFailure(err)
	}
	if len(executable) == 0 || len(executable) > artifactLimit {
		return &rpc.CompileResponse{Diagnostics: "Go executable must fit within 8 MiB"}, nil
	}
	return &rpc.CompileResponse{Success: true, Executable: executable}, nil
}

func compilerFailure(err error) error {
	log.Printf("Go compiler infrastructure: %v", err)
	return status.Error(codes.Internal, "Go compiler infrastructure failed")
}

func main() {
	listener, err := net.Listen("tcp", ":8080")
	if err != nil {
		log.Fatal(err)
	}
	server := grpc.NewServer(grpc.MaxRecvMsgSize(artifactLimit+streamLimit+1024), grpc.MaxSendMsgSize(artifactLimit+1024))
	rpc.RegisterCompilerServer(server, &compiler{slot: make(chan struct{}, 1)})
	log.Print("Go compiler listening on :8080")
	log.Fatal(server.Serve(listener))
}

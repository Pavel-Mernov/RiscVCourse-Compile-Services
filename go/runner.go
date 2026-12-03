package main

import (
	"context"
	"encoding/binary"
	"fmt"
	"io"
	"net"
	"os"
	"time"

	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/status"
	"riscvcourse/go-compiler/rpc"
)

func (service *compiler) Run(ctx context.Context, request *rpc.RunRequest) (*rpc.RunResponse, error) {
	executable, input := request.GetExecutable(), request.GetInput()
	if len(executable) == 0 || len(executable) > artifactLimit || len(input) > streamLimit {
		return nil, status.Error(codes.InvalidArgument, "Invalid Go executable or test input size")
	}
	limit, err := timeLimit(request.TimeoutMs)
	if err != nil {
		return nil, err
	}
	path := os.Getenv("GO_RUNNER_SOCKET")
	if path == "" {
		return nil, status.Error(codes.Unavailable, "Go runner is not configured")
	}

	ctx, cancel := context.WithTimeout(ctx, limit+4*time.Second)
	defer cancel()
	result, err := exchange(ctx, path, executable, []byte(input), limit)
	if ctx.Err() != nil {
		return nil, status.FromContextError(ctx.Err()).Err()
	}
	return result, err
}

func exchange(ctx context.Context, path string, executable, input []byte, limit time.Duration) (*rpc.RunResponse, error) {
	conn, err := (&net.Dialer{}).DialContext(ctx, "unix", path)
	if err != nil {
		return nil, runnerFailure(err)
	}
	defer conn.Close()
	stop := context.AfterFunc(ctx, func() { conn.Close() })
	defer stop()
	deadline, _ := ctx.Deadline()
	if err := conn.SetDeadline(deadline); err != nil {
		return nil, runnerFailure(err)
	}
	var header [13]byte
	binary.BigEndian.PutUint32(header[:4], uint32(limit/time.Millisecond))
	header[4] = 8
	binary.BigEndian.PutUint32(header[5:9], uint32(len(executable)))
	binary.BigEndian.PutUint32(header[9:], uint32(len(input)))
	request := net.Buffers{header[:], executable, input}
	if _, err := request.WriteTo(conn); err != nil {
		return nil, runnerFailure(err)
	}
	if err := conn.(*net.UnixConn).CloseWrite(); err != nil {
		return nil, runnerFailure(err)
	}
	var code [1]byte
	if _, err := io.ReadFull(conn, code[:]); err != nil {
		return nil, runnerFailure(err)
	}
	output, err := readStream(conn)
	if err != nil {
		return nil, runnerFailure(err)
	}
	stderr, err := readStream(conn)
	if err != nil {
		return nil, runnerFailure(err)
	}
	switch code[0] {
	case 0:
		return &rpc.RunResponse{Output: output}, nil
	case 1:
		if len(stderr) == 0 {
			stderr = []byte("Go program failed")
		}
		return &rpc.RunResponse{Output: output, Error: stderr}, nil
	case 2:
		return &rpc.RunResponse{TimedOut: true}, nil
	case 4:
		return nil, status.Error(codes.ResourceExhausted, "Sandbox runner busy")
	default:
		return nil, status.Error(codes.Unavailable, "Go sandbox unavailable")
	}
}

func readStream(reader io.Reader) ([]byte, error) {
	var header [4]byte
	if _, err := io.ReadFull(reader, header[:]); err != nil {
		return nil, err
	}
	size := binary.BigEndian.Uint32(header[:])
	if size > streamLimit {
		return nil, fmt.Errorf("runner stream exceeds limit: %d", size)
	}
	stream := make([]byte, size)
	_, err := io.ReadFull(reader, stream)
	return stream, err
}

func runnerFailure(err error) error {
	if netErr, ok := err.(net.Error); ok && netErr.Timeout() {
		return status.Error(codes.DeadlineExceeded, "Go runner did not respond in time")
	}
	return status.Error(codes.Unavailable, "Go runner connection failed")
}

using System.Buffers.Binary;
using System.Net.Sockets;
using System.Text;
using Google.Protobuf;
using Grpc.Core;
using RiscVCourse.CSharp.Rpc;

internal static class SandboxRunner
{
    private const int MaxAssemblyBytes = 1024 * 1024;
    private const int MaxStreamBytes = 64 * 1024;

    public static async Task<RunResponse> RunAsync(RunRequest request, CancellationToken cancellationToken)
    {
        var timeoutMs = request.HasTimeoutMs ? request.TimeoutMs : 25_000u;
        var inputSize = Encoding.UTF8.GetByteCount(request.Input);
        if (request.Assembly.Length is < 1 or > MaxAssemblyBytes || inputSize > MaxStreamBytes ||
            timeoutMs is < 1 or > 60_000)
            throw Failure(StatusCode.InvalidArgument, "Invalid assembly, input or time limit");

        var path = Environment.GetEnvironmentVariable("CSHARP_RUNNER_SOCKET");
        if (string.IsNullOrWhiteSpace(path))
            throw Failure(StatusCode.Unavailable, "C# runner is not configured");

        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        timeout.CancelAfter(TimeSpan.FromMilliseconds(timeoutMs + 4000));
        using var socket = new Socket(AddressFamily.Unix, SocketType.Stream, ProtocolType.Unspecified);
        try
        {
            await socket.ConnectAsync(new UnixDomainSocketEndPoint(path), timeout.Token);
            using var stream = new NetworkStream(socket);
            var header = new byte[13];
            BinaryPrimitives.WriteUInt32BigEndian(header, timeoutMs);
            header[4] = 5;
            BinaryPrimitives.WriteInt32BigEndian(header.AsSpan(5), request.Assembly.Length);
            BinaryPrimitives.WriteInt32BigEndian(header.AsSpan(9), inputSize);
            await stream.WriteAsync(header, timeout.Token);
            await stream.WriteAsync(request.Assembly.Memory, timeout.Token);
            await stream.WriteAsync(Encoding.UTF8.GetBytes(request.Input), timeout.Token);
            socket.Shutdown(SocketShutdown.Send);

            var status = new byte[1];
            await stream.ReadExactlyAsync(status, timeout.Token);
            var output = await ReadOutputAsync(stream, timeout.Token);
            var error = await ReadOutputAsync(stream, timeout.Token);
            return status[0] switch
            {
                0 => new RunResponse { Output = output },
                1 => new RunResponse { Output = output, Error = error.IsEmpty ? ByteString.CopyFromUtf8("Program failed") : error },
                2 => new RunResponse { TimedOut = true },
                4 => throw Failure(StatusCode.ResourceExhausted, "Sandbox runner busy"),
                _ => throw Failure(StatusCode.Unavailable, "C# sandbox unavailable"),
            };
        }
        catch (Exception error) when (error is IOException or SocketException)
        {
            throw Failure(StatusCode.Unavailable, "C# runner disconnected");
        }
        catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
        {
            throw Failure(StatusCode.DeadlineExceeded, "C# runner did not respond in time");
        }
    }

    private static async Task<ByteString> ReadOutputAsync(Stream stream, CancellationToken token)
    {
        var length = new byte[4];
        await stream.ReadExactlyAsync(length, token);
        var size = BinaryPrimitives.ReadUInt32BigEndian(length);
        if (size > MaxStreamBytes)
            throw Failure(StatusCode.Internal, "Invalid runner output length");
        var bytes = new byte[size];
        await stream.ReadExactlyAsync(bytes, token);
        return ByteString.CopyFrom(bytes);
    }

    private static RpcException Failure(StatusCode status, string message) => new(new Status(status, message));
}

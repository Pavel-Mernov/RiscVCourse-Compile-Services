using System.Globalization;
using System.Text;
using Google.Protobuf;
using Grpc.Core;
using Microsoft.AspNetCore.Server.Kestrel.Core;
using Microsoft.CodeAnalysis;
using Microsoft.CodeAnalysis.CSharp;
using RiscVCourse.CSharp.Rpc;

var builder = WebApplication.CreateBuilder(args);
builder.WebHost.ConfigureKestrel(options =>
    options.ListenAnyIP(8080, endpoint => endpoint.Protocols = HttpProtocols.Http2));
builder.Services.AddGrpc(options =>
{
    options.MaxReceiveMessageSize = 1152 * 1024;
    options.MaxSendMessageSize = 2 * 1024 * 1024;
});
builder.Services.AddSingleton<CompilerService>();
var app = builder.Build();
// Fail before listening if the reference pack is missing.
_ = app.Services.GetRequiredService<CompilerService>();
app.MapGrpcService<CompilerService>();
app.Run();

public sealed class CompilerService : Compiler.CompilerBase
{
    private const int MaxSourceBytes = 64 * 1024;
    private const int MaxAssemblyBytes = 1024 * 1024;
    private const int MaxDiagnostics = 50;

    private readonly SemaphoreSlim slot = new(1);
    private readonly MetadataReference[] references = Directory
        .GetFiles(Path.Combine(AppContext.BaseDirectory, "references"), "*.dll")
        .Select(path => (MetadataReference)MetadataReference.CreateFromFile(path))
        .ToArray();

    public CompilerService()
    {
        if (references.Length == 0)
            throw new InvalidOperationException("No .NET reference assemblies found");
    }

    public override Task<RunResponse> Run(RunRequest request, ServerCallContext context) =>
        SandboxRunner.RunAsync(request, context.CancellationToken);

    public override async Task<CompileResponse> Compile(CompileRequest request, ServerCallContext context)
    {
        if (string.IsNullOrWhiteSpace(request.Code) || Encoding.UTF8.GetByteCount(request.Code) > MaxSourceBytes)
            throw new RpcException(new Status(StatusCode.InvalidArgument, "Source must contain 1 to 65536 UTF-8 bytes"));
        var timeoutMs = request.HasTimeoutMs ? request.TimeoutMs : 25_000u;
        if (timeoutMs is < 1 or > 60_000)
            throw new RpcException(new Status(StatusCode.InvalidArgument, "timeout_ms must be 1 to 60000"));

        if (!await slot.WaitAsync(0, context.CancellationToken))
            throw new RpcException(new Status(StatusCode.ResourceExhausted, "Compiler busy"));

        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(context.CancellationToken);
        timeout.CancelAfter(TimeSpan.FromMilliseconds(timeoutMs));
        try
        {
            var source = CSharpSyntaxTree.ParseText(request.Code, new CSharpParseOptions(LanguageVersion.CSharp13),
                path: "Solution.cs", encoding: Encoding.UTF8, cancellationToken: timeout.Token);
            var compilation = CSharpCompilation.Create("Solution", [source], references,
                new CSharpCompilationOptions(OutputKind.ConsoleApplication,
                    optimizationLevel: OptimizationLevel.Release, deterministic: true, concurrentBuild: false));
            using var assembly = new MemoryStream();
            var result = compilation.Emit(assembly, cancellationToken: timeout.Token);
            var response = new CompileResponse { Success = result.Success };
            foreach (var diagnostic in result.Diagnostics.Take(MaxDiagnostics))
            {
                var message = $"{diagnostic.Severity} {diagnostic.Id}: {diagnostic.GetMessage(CultureInfo.InvariantCulture)}";
                if (diagnostic.Location.IsInSource)
                {
                    var position = diagnostic.Location.GetLineSpan().StartLinePosition;
                    message = $"Solution.cs({position.Line + 1},{position.Character + 1}): {message}";
                }
                response.Diagnostics.Add(message.Length <= 2048 ? message : message[..2048]);
            }
            if (result.Diagnostics.Length > MaxDiagnostics)
                response.Diagnostics.Add("Diagnostics truncated");

            if (result.Success)
            {
                if (assembly.Length > MaxAssemblyBytes)
                    throw new RpcException(new Status(StatusCode.ResourceExhausted, "Assembly exceeds 1 MiB"));
                response.Assembly = ByteString.CopyFrom(assembly.GetBuffer(), 0, (int)assembly.Length);
            }
            return response;
        }
        catch (OperationCanceledException) when (timeout.IsCancellationRequested && !context.CancellationToken.IsCancellationRequested)
        {
            throw new RpcException(new Status(StatusCode.DeadlineExceeded, "Compilation time limit exceeded"));
        }
        finally
        {
            slot.Release();
        }
    }
}

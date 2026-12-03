FROM mcr.microsoft.com/dotnet/sdk:10.0 AS build
WORKDIR /src
COPY Compiler.csproj .
RUN dotnet restore
COPY Program.cs SandboxRunner.cs compiler.proto ./
RUN dotnet publish -c Release --no-restore -o /out \
    && mkdir /out/references \
    && cp /usr/share/dotnet/packs/Microsoft.NETCore.App.Ref/*/ref/net10.0/*.dll /out/references/

FROM mcr.microsoft.com/dotnet/runtime:10.0 AS runner
COPY runner.sh /usr/local/bin/run-solution
COPY runner.runtimeconfig.json /opt/runner/Solution.runtimeconfig.json
ENV DOTNET_EnableDiagnostics=0 DOTNET_PROCESSOR_COUNT=1
USER 1654:1654
ENTRYPOINT ["/usr/bin/timeout", "--signal=TERM", "--kill-after=1s"]

FROM mcr.microsoft.com/dotnet/aspnet:10.0 AS compiler
WORKDIR /app
COPY --from=build /out/ ./
ENV DOTNET_EnableDiagnostics=0
# Match the owner of the shared runner's Unix socket.
USER 65534:65534
EXPOSE 8080
ENTRYPOINT ["dotnet", "Compiler.dll"]

FROM mcr.microsoft.com/dotnet/sdk:10.0 AS build
WORKDIR /src
COPY Compiler.csproj .
RUN dotnet restore
COPY Program.cs compiler.proto ./
RUN dotnet publish -c Release --no-restore -o /out \
    && mkdir /out/references \
    && cp /usr/share/dotnet/packs/Microsoft.NETCore.App.Ref/*/ref/net10.0/*.dll /out/references/

FROM mcr.microsoft.com/dotnet/aspnet:10.0
WORKDIR /app
COPY --from=build /out/ ./
ENV DOTNET_EnableDiagnostics=0
USER 1654:1654
EXPOSE 8080
ENTRYPOINT ["dotnet", "Compiler.dll"]

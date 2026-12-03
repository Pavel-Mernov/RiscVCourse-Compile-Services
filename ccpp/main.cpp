#include "compiler.grpc.pb.h"
#include "sandbox_runner.h"

#include <grpcpp/grpcpp.h>

#include <cerrno>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <mutex>
#include <stdexcept>
#include <string>
#include <utility>
#include <vector>
#include <fcntl.h>
#include <spawn.h>
#include <sys/wait.h>

namespace rpc = riscvcourse::ccpp::v1;

namespace {
constexpr size_t source_limit = 64 * 1024;
constexpr size_t artifact_limit = 1024 * 1024;
constexpr size_t diagnostic_limit = 32 * 1024;

class Workspace {
public:
    Workspace() {
        if (!mkdtemp(directory_)) throw std::runtime_error("mkdtemp failed");
    }
    ~Workspace() {
        std::error_code ignored;
        std::filesystem::remove_all(directory_, ignored);
    }
    std::string path(const char* name) const { return std::string(directory_) + "/" + name; }
private:
    char directory_[24] = "/tmp/ccpp-XXXXXX";
};

std::string read_file(const std::string& path, size_t limit) {
    std::ifstream file(path, std::ios::binary);
    if (!file) throw std::runtime_error("cannot open compiler output");
    std::string result(limit, '\0');
    file.read(result.data(), result.size());
    if (file.bad()) throw std::runtime_error("cannot read compiler output");
    result.resize(file.gcount());
    return result;
}

int run_compiler(bool cpp, bool executable, const std::string& source, const std::string& artifact,
                 const std::string& diagnostics, unsigned timeout_ms) {
    std::vector<std::string> arguments{
        "/usr/bin/timeout", "--kill-after=1s", std::to_string(timeout_ms / 1000.0) + "s",
        "/usr/bin/prlimit", "--as=268435456", "--fsize=1048576", "--core=0", "--",
        cpp ? "/usr/bin/g++" : "/usr/bin/gcc",
        cpp ? "-std=c++20" : "-std=c17",
        "-fdiagnostics-color=never", "-fmax-errors=20", "-Wall", "-Wextra",
    };
    if (!executable) arguments.push_back("-c");
    arguments.insert(arguments.end(), {source, "-o", artifact});
    std::vector<char*> argv;
    for (auto& arg : arguments) argv.push_back(arg.data());
    argv.push_back(nullptr);
    char locale[] = "LC_ALL=C";
    char temp[] = "TMPDIR=/tmp";
    char path[] = "PATH=/usr/bin:/bin";
    char* env[]{locale, temp, path, nullptr};

    posix_spawn_file_actions_t actions;
    if (posix_spawn_file_actions_init(&actions))
        throw std::runtime_error("cannot initialize compiler process");
    const int redirect = posix_spawn_file_actions_addopen(
        &actions, STDERR_FILENO, diagnostics.c_str(), O_WRONLY | O_CREAT | O_TRUNC, 0600);
    pid_t pid{};
    const int started = redirect ? redirect :
        posix_spawn(&pid, argv.front(), &actions, nullptr, argv.data(), env);
    posix_spawn_file_actions_destroy(&actions);
    if (started) throw std::runtime_error("cannot start compiler");

    int status{};
    pid_t waited;
    do { waited = waitpid(pid, &status, 0); } while (waited < 0 && errno == EINTR);
    if (waited < 0) throw std::runtime_error("waitpid failed");
    return WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
}

class Compiler final : public rpc::Compiler::Service {
    grpc::Status Run(grpc::ServerContext* context, const rpc::RunRequest* request,
                     rpc::RunResponse* response) override {
        return sandbox::run(*context, *request, *response);
    }

    grpc::Status Compile(grpc::ServerContext* context, const rpc::CompileRequest* request,
                         rpc::CompileResponse* response) override {
        const auto language = request->language();
        if (language != rpc::LANGUAGE_C && language != rpc::LANGUAGE_CPP)
            return {grpc::StatusCode::INVALID_ARGUMENT, "Select LANGUAGE_C or LANGUAGE_CPP"};
        if (request->code().empty() || request->code().size() > source_limit)
            return {grpc::StatusCode::INVALID_ARGUMENT, "Source must be 1 to 65536 bytes"};
        const auto timeout_ms = request->has_timeout_ms() ? request->timeout_ms() : 25000;
        if (timeout_ms == 0 || timeout_ms > 60000)
            return {grpc::StatusCode::INVALID_ARGUMENT, "timeout_ms must be 1 to 60000"};

        std::unique_lock lock(slot_, std::try_to_lock);
        if (!lock) return {grpc::StatusCode::RESOURCE_EXHAUSTED, "Compiler busy"};
        if (context->IsCancelled()) return {grpc::StatusCode::CANCELLED, "Request cancelled"};
        try {
            Workspace workspace;
            const bool cpp = language == rpc::LANGUAGE_CPP;
            const char* filename = cpp ? "main.cpp" : "main.c";
            const auto source = workspace.path(filename);
            const auto artifact_path = workspace.path(request->executable() ? "main" : "main.o");
            const auto diagnostics = workspace.path("diagnostics");
            if (!(std::ofstream(source, std::ios::binary) << request->code()))
                throw std::runtime_error("cannot write source");

            const auto exit_code = run_compiler(cpp, request->executable(), source, artifact_path, diagnostics, timeout_ms);
            if (context->IsCancelled()) return {grpc::StatusCode::CANCELLED, "Request cancelled"};
            if (exit_code == 124 || exit_code == 137)
                return {grpc::StatusCode::DEADLINE_EXCEEDED, "Compilation time limit exceeded"};
            auto messages = read_file(diagnostics, diagnostic_limit + 1);
            if (messages.size() > diagnostic_limit) {
                messages.resize(diagnostic_limit);
                messages += "\nDiagnostics truncated\n";
            }
            for (size_t offset = 0; (offset = messages.find(source, offset)) != std::string::npos;) {
                messages.replace(offset, source.size(), filename);
                offset += std::char_traits<char>::length(filename);
            }
            // The C locale is used for diagnostics. Source excerpts may still contain arbitrary bytes.
            for (auto& character : messages)
                if (static_cast<unsigned char>(character) >= 128) character = '?';

            if (exit_code != 0) {
                if (messages.empty()) messages = "Compilation failed or exceeded a resource limit";
            } else {
                auto artifact = read_file(artifact_path, artifact_limit + 1);
                if (artifact.empty() || artifact.size() > artifact_limit)
                    return {grpc::StatusCode::RESOURCE_EXHAUSTED, "Invalid compiler artifact size"};
                if (request->executable()) response->set_executable(std::move(artifact));
                else response->set_object_file(std::move(artifact));
                response->set_success(true);
            }
            response->set_diagnostics(std::move(messages));
            return grpc::Status::OK;
        } catch (const std::exception&) {
            return {grpc::StatusCode::INTERNAL, "Compiler infrastructure error"};
        }
    }

    std::mutex slot_;
};
}

int main() {
    Compiler compiler;
    grpc::ServerBuilder builder;
    builder.AddListeningPort("0.0.0.0:8080", grpc::InsecureServerCredentials());
    builder.SetMaxReceiveMessageSize(1152 * 1024);
    builder.RegisterService(&compiler);
    auto server = builder.BuildAndStart();
    if (!server) return 1;
    server->Wait();
}

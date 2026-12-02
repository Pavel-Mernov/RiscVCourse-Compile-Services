#include "compiler.grpc.pb.h"
#include "debugger.grpc.pb.h"

#include <grpcpp/grpcpp.h>
#include <unicorn/unicorn.h>

#include <algorithm>
#include <cerrno>
#include <chrono>
#include <cctype>
#include <cstdint>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <iomanip>
#include <iterator>
#include <memory>
#include <semaphore>
#include <sstream>
#include <stdexcept>
#include <string_view>
#include <cstdlib>
#include <fcntl.h>
#include <spawn.h>
#include <sys/wait.h>

namespace compiler = riscvcourse::compiler::v1;
namespace debugger = riscvcourse::x86::v1;
using Clock = std::chrono::steady_clock;
using grpc::Status;
using grpc::StatusCode;

namespace {
constexpr uint64_t code_base = 0x100000;
constexpr uint64_t stack_base = 0x200000;
constexpr size_t stack_size = 65536;
constexpr size_t byte_limit = 65536;
constexpr unsigned instruction_limit = 100000;
constexpr unsigned trace_limit = 256;
std::counting_semaphore<2> slots{2};

struct TemporaryDirectory {
    char path[24] = "/tmp/asm-XXXXXX";
    TemporaryDirectory() {
        if (!mkdtemp(path)) throw std::runtime_error("cannot create workspace");
    }
    ~TemporaryDirectory() {
        std::error_code ignored;
        std::filesystem::remove_all(path, ignored);
    }
};

std::string read_file(const std::string& path) {
    std::ifstream stream(path, std::ios::binary);
    return {std::istreambuf_iterator<char>(stream), {}};
}

std::string assemble(const std::string& source, std::string& error) {
    std::string lower = source;
    std::transform(lower.begin(), lower.end(), lower.begin(), [](unsigned char c) {
        return std::tolower(c);
    });
    if (lower.find("incbin") != std::string::npos ||
        source.find_first_of("%\\") != std::string::npos ||
        source.find('\0') != std::string::npos) {
        error = "NASM preprocessing and external files are disabled";
        return {};
    }
    TemporaryDirectory directory;
    const std::string base = directory.path;
    std::string input = base + "/program.asm", output = base + "/program.bin";
    const std::string diagnostics = base + "/diagnostics";
    if (!(std::ofstream(input) << "[bits 64]\n[org 0x100000]\n" << source << '\n'))
        throw std::runtime_error("cannot write source");

    const char* args[] = {"timeout", "--signal=KILL", "1s", "/usr/bin/prlimit",
        "--fsize=65536", "--as=134217728", "--", "/usr/bin/nasm",
        "-a", "-f", "bin", "-o", output.c_str(), input.c_str(), nullptr};
    char* env[] = {nullptr};
    posix_spawn_file_actions_t actions;
    if (posix_spawn_file_actions_init(&actions))
        throw std::runtime_error("cannot initialize assembler process");
    const int redirect = posix_spawn_file_actions_addopen(
        &actions, STDERR_FILENO, diagnostics.c_str(), O_WRONLY | O_CREAT | O_TRUNC, 0600);
    pid_t pid{};
    const int started = redirect ? redirect :
        posix_spawn(&pid, "/usr/bin/timeout", &actions, nullptr, const_cast<char**>(args), env);
    posix_spawn_file_actions_destroy(&actions);
    if (started) throw std::runtime_error("cannot start NASM");
    int status{};
    pid_t waited;
    do { waited = waitpid(pid, &status, 0); } while (waited < 0 && errno == EINTR);
    if (waited < 0) throw std::runtime_error("cannot wait for NASM");
    if (!WIFEXITED(status) || WEXITSTATUS(status) != 0) {
        error = read_file(diagnostics);
        // NASM may quote arbitrary bytes from input. Keep protobuf strings valid UTF-8.
        for (char& c : error) if (static_cast<unsigned char>(c) >= 128) c = '?';
        if (error.empty()) error = "NASM assembly failed or exceeded a resource limit";
        return {};
    }
    auto bytes = read_file(output);
    if (bytes.empty()) error = "No machine code produced";
    return bytes;
}

void check(uc_err error) {
    if (error != UC_ERR_OK) throw std::runtime_error(uc_strerror(error));
}

uint64_t reg(uc_engine* engine, int id) {
    uint64_t value = 0;
    check(uc_reg_read(engine, id, &value));
    return value;
}

void set_reg(uc_engine* engine, int id, uint64_t value) {
    check(uc_reg_write(engine, id, &value));
}

template<class Message>
void snapshot(uc_engine* engine, Message& message) {
    const std::pair<const char*, int> registers[] = {
        {"rax", UC_X86_REG_RAX}, {"rbx", UC_X86_REG_RBX}, {"rcx", UC_X86_REG_RCX},
        {"rdx", UC_X86_REG_RDX}, {"rsi", UC_X86_REG_RSI}, {"rdi", UC_X86_REG_RDI},
        {"rbp", UC_X86_REG_RBP}, {"rsp", UC_X86_REG_RSP}, {"r8", UC_X86_REG_R8},
        {"r9", UC_X86_REG_R9}, {"r10", UC_X86_REG_R10}, {"r11", UC_X86_REG_R11},
        {"r12", UC_X86_REG_R12}, {"r13", UC_X86_REG_R13}, {"r14", UC_X86_REG_R14},
        {"r15", UC_X86_REG_R15}, {"rip", UC_X86_REG_RIP}, {"rflags", UC_X86_REG_EFLAGS},
    };
    auto add = [&](const char* bank, const char* name, uint64_t value) {
        auto* entry = message.add_registers();
        entry->set_bank(bank);
        entry->set_name(name);
        std::ostringstream hex;
        hex << "0x" << std::hex << value;
        entry->set_hex_value(hex.str());
    };
    for (auto [name, id] : registers) add("integer", name, reg(engine, id));
    const auto flags = reg(engine, UC_X86_REG_EFLAGS);
    for (auto [name, bit] : {std::pair{"CF", 0}, {"PF", 2}, {"AF", 4},
                            {"ZF", 6}, {"SF", 7}, {"DF", 10}, {"OF", 11}})
        add("flags", name, (flags >> bit) & 1);
}

struct Io {
    std::string_view input;
    std::string output;
    std::string error;
    bool exited{};
};

void syscall(uc_engine* engine, void* opaque) noexcept {
    auto& io = *static_cast<Io*>(opaque);
    try {
        const auto number = reg(engine, UC_X86_REG_RAX);
        const auto fd = reg(engine, UC_X86_REG_RDI);
        const auto address = reg(engine, UC_X86_REG_RSI);
        const auto count = reg(engine, UC_X86_REG_RDX);
        if (number == 60 || number == 231) {
            io.exited = true;
            if (fd & 255) io.error = "Program exited with code " + std::to_string(fd & 255);
            uc_emu_stop(engine);
        } else if (number == 0 && fd == 0) {
            const auto length = std::min<uint64_t>(count, io.input.size());
            if (length && (address < stack_base || address >= stack_base + stack_size ||
                           length > stack_base + stack_size - address)) {
                set_reg(engine, UC_X86_REG_RAX, static_cast<uint64_t>(-EFAULT));
                return;
            }
            if (length) check(uc_mem_write(engine, address, io.input.data(), length));
            io.input.remove_prefix(length);
            set_reg(engine, UC_X86_REG_RAX, length);
        } else if (number == 1 && (fd == 1 || fd == 2)) {
            auto& target = fd == 1 ? io.output : io.error;
            if (count > byte_limit - target.size()) throw std::runtime_error("Output limit exceeded");
            std::string bytes(count, '\0');
            if (count) check(uc_mem_read(engine, address, bytes.data(), count));
            target += bytes;
            set_reg(engine, UC_X86_REG_RAX, count);
        } else {
            set_reg(engine, UC_X86_REG_RAX, static_cast<uint64_t>(-ENOSYS));
        }
    } catch (const std::exception& error) {
        io.error = error.what();
        io.exited = true;
        uc_emu_stop(engine);
    }
}

// Protobuf string fields must contain UTF-8. Replace invalid bytes, preserving valid text.
std::string utf8(std::string_view bytes) {
    std::string text;
    for (size_t i = 0; i < bytes.size();) {
        const auto c = static_cast<unsigned char>(bytes[i]);
        size_t n = c < 0x80 ? 1 : c >= 0xc2 && c < 0xe0 ? 2 :
            c >= 0xe0 && c < 0xf0 ? 3 : c >= 0xf0 && c < 0xf5 ? 4 : 0;
        bool valid = n && n <= bytes.size() - i;
        for (size_t j = 1; valid && j < n; ++j) {
            const auto next = static_cast<unsigned char>(bytes[i + j]);
            valid = next >= 0x80 && next <= 0xbf && (j != 1 ||
                ((c != 0xe0 || next >= 0xa0) && (c != 0xed || next < 0xa0) &&
                 (c != 0xf0 || next >= 0x90) && (c != 0xf4 || next < 0x90)));
        }
        if (valid) { text.append(bytes.substr(i, n)); i += n; }
        else { text += "\xef\xbf\xbd"; ++i; }
    }
    return text;
}

Status run(grpc::ServerContext& context, const compiler::CompileRequest& request,
           compiler::CompileResponse& result, debugger::TraceResponse* trace, unsigned steps) {
    if (request.code().empty() || request.code().size() > 10240 ||
        request.input().size() > byte_limit || !request.filename().empty() ||
        (request.has_timeout_ms() && (request.timeout_ms() == 0 || request.timeout_ms() > 60000)))
        return {StatusCode::INVALID_ARGUMENT, "Invalid source, input, filename or timeout (1-60000 ms)"};
    if (!slots.try_acquire()) return {StatusCode::RESOURCE_EXHAUSTED, "Compiler busy"};
    struct Release { ~Release() { slots.release(); } } release;
    try {
        std::string diagnostic;
        const auto bytes = assemble(request.code(), diagnostic);
        if (!diagnostic.empty()) { result.set_error(diagnostic); return Status::OK; }

        uc_engine* raw{};
        check(uc_open(UC_ARCH_X86, UC_MODE_64, &raw));
        std::unique_ptr<uc_engine, decltype(&uc_close)> engine(raw, uc_close);
        check(uc_mem_map(raw, code_base, byte_limit, UC_PROT_READ | UC_PROT_EXEC));
        check(uc_mem_write(raw, code_base, bytes.data(), bytes.size()));
        check(uc_mem_map(raw, stack_base, stack_size, UC_PROT_READ | UC_PROT_WRITE));
        set_reg(raw, UC_X86_REG_RIP, code_base);
        set_reg(raw, UC_X86_REG_RSP, stack_base + stack_size);
        Io io{request.input()};
        uc_hook hook{};
        check(uc_hook_add(raw, &hook, UC_HOOK_INSN, reinterpret_cast<void*>(syscall),
                          &io, 1, 0, UC_X86_INS_SYSCALL));
        const auto end = code_base + bytes.size();
        const auto limit = trace ? steps : instruction_limit;
        auto capture = [&](unsigned step) {
            if (!trace) return;
            auto* state = trace->add_snapshots();
            state->set_step(step);
            snapshot(raw, *state);
        };
        capture(0);
        bool finished = false;
        const auto deadline = Clock::now() + std::chrono::milliseconds(
            request.has_timeout_ms() ? request.timeout_ms() : 25000);
        for (unsigned step = 0; step < limit; ++step) {
            if (context.IsCancelled()) return {StatusCode::CANCELLED, "Request cancelled"};
            const auto remaining = std::chrono::duration_cast<std::chrono::microseconds>(
                deadline - Clock::now()).count();
            if (remaining <= 0) { result.set_error("Time limit exceeded"); break; }
            const auto pc = reg(raw, UC_X86_REG_RIP);
            if (pc < code_base || pc >= end) { result.set_error("RIP is outside the program"); break; }
            uint8_t opcode{};
            check(uc_mem_read(raw, pc, &opcode, 1));
            if (opcode == 0xf4) {
                set_reg(raw, UC_X86_REG_RIP, pc + 1);
                capture(step + 1);
                finished = true;
                break;
            }
            const auto status = uc_emu_start(raw, pc, end, remaining, 1);
            if (status != UC_ERR_OK) { result.set_error(uc_strerror(status)); break; }
            size_t timed_out{};
            check(uc_query(raw, UC_QUERY_TIMEOUT, &timed_out));
            if (timed_out) { result.set_error("Time limit exceeded"); break; }
            capture(step + 1);
            if (io.exited || reg(raw, UC_X86_REG_RIP) == end) { finished = true; break; }
        }
        if (trace) trace->set_finished(finished);
        if (!trace && !finished && result.error().empty()) result.set_error("Instruction limit exceeded");
        if (result.error().empty()) result.set_error(utf8(io.error));
        result.set_output(utf8(io.output));
        snapshot(raw, result);
        return Status::OK;
    } catch (const std::exception&) {
        return {StatusCode::INTERNAL, "Compiler infrastructure error"};
    }
}

class Compiler final : public compiler::Compiler::Service {
    Status Compile(grpc::ServerContext* ctx, const compiler::CompileRequest* request,
                   compiler::CompileResponse* response) override {
        return run(*ctx, *request, *response, nullptr, 0);
    }
};

class Debugger final : public debugger::Debugger::Service {
    Status Trace(grpc::ServerContext* ctx, const debugger::TraceRequest* request,
                 debugger::TraceResponse* response) override {
        if (!request->has_program() || request->max_steps() > trace_limit)
            return {StatusCode::INVALID_ARGUMENT, "Program required; max_steps must be at most 256"};
        const auto steps = request->max_steps() ? request->max_steps() : 64;
        return run(*ctx, request->program(), *response->mutable_result(), response, steps);
    }
};
}

int main() {
    Compiler compiler_service;
    Debugger debugger_service;
    grpc::ServerBuilder builder;
    builder.AddListeningPort("0.0.0.0:8080", grpc::InsecureServerCredentials());
    builder.SetMaxReceiveMessageSize(96 * 1024);
    builder.RegisterService(&compiler_service);
    builder.RegisterService(&debugger_service);
    auto server = builder.BuildAndStart();
    if (!server) return 1;
    server->Wait();
}

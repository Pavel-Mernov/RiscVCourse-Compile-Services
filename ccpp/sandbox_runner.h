#pragma once

#include "compiler.grpc.pb.h"
#include <grpcpp/grpcpp.h>

#include <arpa/inet.h>
#include <cerrno>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <stdexcept>
#include <string>
#include <string_view>
#include <utility>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

namespace sandbox {
namespace rpc = riscvcourse::ccpp::v1;

class Socket {
public:
    Socket() : fd(socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0)) {
        if (fd < 0) throw std::runtime_error("Cannot create runner socket");
    }
    ~Socket() { close(fd); }
    Socket(const Socket&) = delete;
    Socket& operator=(const Socket&) = delete;

    const int fd;
};

inline void write_all(int fd, std::string_view data) {
    while (!data.empty()) {
        const auto count = send(fd, data.data(), data.size(), MSG_NOSIGNAL);
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) throw std::runtime_error("Cannot send runner request");
        data.remove_prefix(count);
    }
}

inline void write_size(int fd, uint32_t size) {
    const auto network_size = htonl(size);
    write_all(fd, {reinterpret_cast<const char*>(&network_size), sizeof(network_size)});
}

inline void read_exact(int fd, char* data, size_t size) {
    while (size) {
        const auto count = recv(fd, data, size, 0);
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) throw std::runtime_error("Incomplete runner response");
        data += count;
        size -= count;
    }
}

inline std::string read_output(int fd) {
    uint32_t network_size{};
    read_exact(fd, reinterpret_cast<char*>(&network_size), sizeof(network_size));
    const auto size = ntohl(network_size);
    if (size > 64 * 1024) throw std::runtime_error("Invalid runner output length");
    std::string output(size, '\0');
    read_exact(fd, output.data(), output.size());
    return output;
}

inline grpc::Status run(grpc::ServerContext& context, const rpc::RunRequest& request,
                        rpc::RunResponse& response) {
    const auto timeout_ms = request.has_timeout_ms() ? request.timeout_ms() : 25000;
    if (request.executable().empty() || request.executable().size() > 1024 * 1024 ||
        request.input().size() > 64 * 1024 || timeout_ms == 0 || timeout_ms > 60000)
        return {grpc::StatusCode::INVALID_ARGUMENT, "Invalid executable, input or time limit"};

    const auto path = std::getenv("CCPP_RUNNER_SOCKET");
    sockaddr_un address{};
    address.sun_family = AF_UNIX;
    if (!path || !*path || std::strlen(path) >= sizeof(address.sun_path))
        return {grpc::StatusCode::UNAVAILABLE, "C/C++ runner is not configured"};
    std::strcpy(address.sun_path, path);
    if (context.IsCancelled()) return {grpc::StatusCode::CANCELLED, "Request cancelled"};

    try {
        const Socket socket;
        const timeval timeout{static_cast<long>(timeout_ms / 1000 + 4),
                              static_cast<long>((timeout_ms % 1000) * 1000)};
        if (setsockopt(socket.fd, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout)) ||
            setsockopt(socket.fd, SOL_SOCKET, SO_SNDTIMEO, &timeout, sizeof(timeout)) ||
            connect(socket.fd, reinterpret_cast<const sockaddr*>(&address), sizeof(address)))
            return {grpc::StatusCode::UNAVAILABLE, "Cannot connect to C/C++ runner"};

        write_size(socket.fd, timeout_ms);
        write_all(socket.fd, "\x04");
        write_size(socket.fd, request.executable().size());
        write_size(socket.fd, request.input().size());
        write_all(socket.fd, request.executable());
        write_all(socket.fd, request.input());
        shutdown(socket.fd, SHUT_WR);

        char status{};
        read_exact(socket.fd, &status, 1);
        auto output = read_output(socket.fd);
        auto error = read_output(socket.fd);
        switch (status) {
            case 0:
                response.set_output(std::move(output));
                break;
            case 1:
                response.set_output(std::move(output));
                response.set_error(error.empty() ? "Program failed" : std::move(error));
                break;
            case 2:
                response.set_timed_out(true);
                break;
            case 4:
                return {grpc::StatusCode::RESOURCE_EXHAUSTED, "Sandbox runner busy"};
            default:
                return {grpc::StatusCode::UNAVAILABLE, "C/C++ sandbox unavailable"};
        }
        return grpc::Status::OK;
    } catch (const std::exception&) {
        return {grpc::StatusCode::UNAVAILABLE, "C/C++ runner disconnected"};
    }
}
}

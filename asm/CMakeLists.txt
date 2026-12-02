cmake_minimum_required(VERSION 3.20)
project(asm_compiler LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
find_package(Protobuf REQUIRED)
find_package(gRPC CONFIG REQUIRED)
find_library(UNICORN unicorn REQUIRED)
set(PROTO_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../riscv/src/main/proto")
set(generated)
foreach(proto compiler debugger)
  list(APPEND generated ${proto}.pb.cc ${proto}.pb.h ${proto}.grpc.pb.cc ${proto}.grpc.pb.h)
endforeach()
add_custom_command(
  OUTPUT ${generated}
  COMMAND protobuf::protoc -I "${PROTO_DIR}" -I "${CMAKE_CURRENT_SOURCE_DIR}"
    --cpp_out=${CMAKE_CURRENT_BINARY_DIR} --grpc_out=${CMAKE_CURRENT_BINARY_DIR}
    --plugin=protoc-gen-grpc=$<TARGET_FILE:gRPC::grpc_cpp_plugin>
    "${PROTO_DIR}/compiler.proto" "${CMAKE_CURRENT_SOURCE_DIR}/debugger.proto"
  DEPENDS "${PROTO_DIR}/compiler.proto" debugger.proto
  VERBATIM)
add_executable(asm-compiler main.cpp ${generated})
target_include_directories(asm-compiler PRIVATE ${CMAKE_CURRENT_BINARY_DIR})
target_link_libraries(asm-compiler PRIVATE gRPC::grpc++ protobuf::libprotobuf ${UNICORN})

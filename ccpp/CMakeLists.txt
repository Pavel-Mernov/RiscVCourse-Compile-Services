cmake_minimum_required(VERSION 3.20)
project(ccpp_compiler LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
find_package(Protobuf REQUIRED)
find_package(gRPC CONFIG REQUIRED)
set(generated compiler.pb.cc compiler.pb.h compiler.grpc.pb.cc compiler.grpc.pb.h)
add_custom_command(
  OUTPUT ${generated}
  COMMAND protobuf::protoc -I ${CMAKE_CURRENT_SOURCE_DIR}
    --cpp_out=${CMAKE_CURRENT_BINARY_DIR}
    --grpc_out=${CMAKE_CURRENT_BINARY_DIR}
    --plugin=protoc-gen-grpc=$<TARGET_FILE:gRPC::grpc_cpp_plugin>
    ${CMAKE_CURRENT_SOURCE_DIR}/compiler.proto
  DEPENDS compiler.proto
  VERBATIM)
add_executable(ccpp-compiler main.cpp ${generated})
target_include_directories(ccpp-compiler PRIVATE ${CMAKE_CURRENT_BINARY_DIR})
target_link_libraries(ccpp-compiler PRIVATE gRPC::grpc++ protobuf::libprotobuf)

cmake_minimum_required(VERSION 3.22.1)

project(libreluoka_server LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

if(NOT CORE_INCLUDE_DIR)
    message(FATAL_ERROR "CORE_INCLUDE_DIR must point to src/core/include")
endif()

add_executable(libreluoka_process_launcher process_launcher.cpp)
target_compile_features(libreluoka_process_launcher PRIVATE cxx_std_20)
target_compile_options(libreluoka_process_launcher PRIVATE -Wall -Wextra -Werror)

# JNI shared library for the hybrid server (app_process loads this).
add_library(libreluoka_server_jni SHARED jni_bridge.cpp)
target_include_directories(libreluoka_server_jni PRIVATE "${CORE_INCLUDE_DIR}")
target_compile_features(libreluoka_server_jni PRIVATE cxx_std_20)
target_compile_options(libreluoka_server_jni PRIVATE -Wall -Wextra -Werror)
target_link_libraries(libreluoka_server_jni PRIVATE log)

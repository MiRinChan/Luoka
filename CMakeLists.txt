cmake_minimum_required(VERSION 3.22)

project(LibreLuoka LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

add_library(libreluoka_core INTERFACE)
target_include_directories(libreluoka_core INTERFACE
    ${CMAKE_CURRENT_SOURCE_DIR}/src/core/include
)

enable_testing()

add_executable(libreluoka_process_launcher_host src/server/process_launcher.cpp)
target_compile_features(libreluoka_process_launcher_host PRIVATE cxx_std_20)
target_compile_options(libreluoka_process_launcher_host PRIVATE -Wall -Wextra -Werror)
add_test(NAME libreluoka_test_process_launcher
    COMMAND bash ${CMAKE_CURRENT_SOURCE_DIR}/scripts/test-process-launcher.sh
        $<TARGET_FILE:libreluoka_process_launcher_host>)

function(add_libreluoka_host_test name source)
    add_executable(${name} ${source})
    target_link_libraries(${name} PRIVATE libreluoka_core)
    add_test(NAME ${name} COMMAND ${name})
endfunction()

add_libreluoka_host_test(libreluoka_test_pty tests/host/test_pty.cpp)
add_libreluoka_host_test(libreluoka_test_protocol tests/host/test_protocol.cpp)
add_libreluoka_host_test(libreluoka_test_attach_application tests/host/test_attach_application.cpp)
add_libreluoka_host_test(libreluoka_test_permission_gate tests/host/test_permission_gate.cpp)
add_libreluoka_host_test(libreluoka_test_hidden_api tests/host/test_hidden_api.cpp)

include(src/scripting/pocketpy.cmake)
add_library(libreluoka_scripting STATIC src/scripting/pocketpy_engine.cpp)
target_include_directories(libreluoka_scripting PUBLIC src/scripting)
target_compile_options(libreluoka_scripting PRIVATE -Wall -Wextra -Werror)
target_link_libraries(libreluoka_scripting PRIVATE pocketpy m)
add_libreluoka_host_test(libreluoka_test_pocketpy_engine tests/host/test_pocketpy_engine.cpp)
target_link_libraries(libreluoka_test_pocketpy_engine PRIVATE libreluoka_scripting pocketpy)

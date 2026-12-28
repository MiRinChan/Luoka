cmake_minimum_required(VERSION 3.22)

project(libreluoka_rish LANGUAGES CXX)

add_library(libreluoka_rish SHARED terminal.cpp)
target_compile_features(libreluoka_rish PRIVATE cxx_std_20)
target_compile_options(libreluoka_rish PRIVATE -Wall -Wextra -Werror)
target_compile_options(libreluoka_rish PRIVATE
    "-ffile-prefix-map=${CMAKE_SOURCE_DIR}=src/rish/native"
    "-ffile-prefix-map=${CMAKE_BINARY_DIR}=build/rish"
    "-fdebug-prefix-map=${CMAKE_SOURCE_DIR}=src/rish/native"
    "-fdebug-prefix-map=${CMAKE_BINARY_DIR}=build/rish"
    "-fmacro-prefix-map=${CMAKE_SOURCE_DIR}=src/rish/native"
)
target_link_options(libreluoka_rish PRIVATE -Wl,--build-id=none)

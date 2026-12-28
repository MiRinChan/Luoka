cmake_minimum_required(VERSION 3.22)

project(luoka_studio_runner LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

set(LIBRELUOKA_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../..")
include("${LIBRELUOKA_ROOT}/src/scripting/pocketpy.cmake")

add_library(luoka_studio_scripting STATIC
    "${LIBRELUOKA_ROOT}/src/scripting/pocketpy_engine.cpp"
)
target_include_directories(luoka_studio_scripting PUBLIC
    "${LIBRELUOKA_ROOT}/src/scripting"
)
target_compile_features(luoka_studio_scripting PUBLIC cxx_std_20)
target_compile_options(luoka_studio_scripting PRIVATE -Wall -Wextra -Werror)
target_link_libraries(luoka_studio_scripting PUBLIC pocketpy m)

add_executable(luoka_studio_runner luoka_studio_runner.cpp)
target_compile_features(luoka_studio_runner PRIVATE cxx_std_20)
target_compile_options(luoka_studio_runner PRIVATE -Wall -Wextra -Werror)
target_link_libraries(luoka_studio_runner PRIVATE luoka_studio_scripting pthread)

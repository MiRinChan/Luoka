cmake_minimum_required(VERSION 3.22.1)
project(naruru LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

include(cmake/boringssl.cmake)

add_library(naruru SHARED
    wireless_adb_pairing.cpp
    system_props_jni.cpp
)

target_include_directories(naruru PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
    ${luoka_boringssl_SOURCE_DIR}/include
)

target_compile_options(naruru PRIVATE -Wall -Wextra -Werror)
target_link_libraries(naruru PRIVATE ssl crypto)
target_link_options(naruru PRIVATE -Wl,--exclude-libs,ALL)

set(server_dir ${CMAKE_CURRENT_SOURCE_DIR}/../../../../src/server)
add_executable(luoka_starter ${server_dir}/starter.cpp)
set_target_properties(luoka_starter PROPERTIES
    PREFIX "lib"
    OUTPUT_NAME "luoka_starter"
    SUFFIX ".so"
)
target_compile_definitions(luoka_starter PRIVATE LIBRELUOKA_ABI="${ANDROID_ABI}")
target_compile_options(luoka_starter PRIVATE -Wall -Wextra -Werror)
target_link_libraries(luoka_starter PRIVATE z)

set(scripting ${CMAKE_CURRENT_SOURCE_DIR}/../../../../src/scripting)
include(${scripting}/pocketpy.cmake)
add_library(luoka_py SHARED pocketpy_jni.cpp ${scripting}/pocketpy_engine.cpp)
target_include_directories(luoka_py PRIVATE ${scripting})
target_compile_options(luoka_py PRIVATE -Wall -Wextra -Werror)
target_link_libraries(luoka_py PRIVATE pocketpy log m)
target_link_options(luoka_py PRIVATE -Wl,--exclude-libs,ALL)

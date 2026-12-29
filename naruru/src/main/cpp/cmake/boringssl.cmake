include(FetchContent)

# Official BoringSSL snapshot release 0.20261208.0.
# Share the verified archive across ABIs, build types and host tests.
# Keep extraction and compiler output private to each CMake build tree.
get_filename_component(archive_dir "${CMAKE_CURRENT_LIST_DIR}/../../../../../build/downloads/boringssl" ABSOLUTE)
FetchContent_Declare(luoka_boringssl
    DOWNLOAD_DIR "${archive_dir}"
    URL https://codeload.github.com/google/boringssl/tar.gz/c6bdf51baf028eeb2d5ee395de929215f18cd83e
    URL_HASH SHA256=0a2294fc70661569b20537b925254ba5483695cedcfbdc707c347cb2f6ca6f66
    TIMEOUT 300
    TLS_VERIFY TRUE
)
FetchContent_GetProperties(luoka_boringssl)
if(NOT luoka_boringssl_POPULATED)
    file(MAKE_DIRECTORY "${archive_dir}")
    file(LOCK "${archive_dir}/download.lock" TIMEOUT 600)
    FetchContent_Populate(luoka_boringssl)
    file(LOCK "${archive_dir}/download.lock" RELEASE)
endif()

# Keep private crypto symbols inside the application library.
set(OPENSSL_NO_ASM ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
add_subdirectory(${luoka_boringssl_SOURCE_DIR} ${luoka_boringssl_BINARY_DIR} EXCLUDE_FROM_ALL)
set_target_properties(crypto ssl PROPERTIES
    C_VISIBILITY_PRESET hidden
    CXX_VISIBILITY_PRESET hidden
    VISIBILITY_INLINES_HIDDEN ON)

# Pinned AOSP BoringSSL enables -Werror in its own CMakeLists.txt, which breaks on
# newer host GCC/glibc toolchains (e.g. GCC 15 + glibc 2.43 const-preserving memchr).
# Relax -Werror only on BoringSSL's third-party targets while keeping -Werror on our code.
if(CMAKE_C_COMPILER_ID STREQUAL "GNU")
    foreach(_bssl_target crypto ssl fipsmodule)
        if(TARGET ${_bssl_target})
            target_compile_options(${_bssl_target} PRIVATE -Wno-error)
        endif()
    endforeach()
endif()

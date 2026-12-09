cmake_minimum_required(VERSION 3.18)
project(parakeet4-ffm C CXX)
include(ExternalProject)

set(PARAKEET_SUBMODULE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/parakeet")

if(NOT EXISTS "${PARAKEET_SUBMODULE_DIR}/CMakeLists.txt")
    message(FATAL_ERROR "parakeet.cpp submodule not initialized. Run: git submodule update --init --recursive")
endif()

# Apply patches to parakeet.cpp submodule
set(PARAKEET_SRC_DIR "${CMAKE_CURRENT_BINARY_DIR}/parakeet_patched/parakeet")

# Copy parakeet.cpp source to build directory to apply patches without modifying source tree
file(REMOVE_RECURSE "${PARAKEET_SRC_DIR}")
file(COPY "${PARAKEET_SUBMODULE_DIR}" DESTINATION "${CMAKE_CURRENT_BINARY_DIR}/parakeet_patched" PATTERN ".git" EXCLUDE)

# Apply patch
execute_process(
    COMMAND patch -p1 -i "${CMAKE_CURRENT_SOURCE_DIR}/parakeet.patch"
    WORKING_DIRECTORY "${PARAKEET_SRC_DIR}"
    RESULT_VARIABLE patch_result
)
if(NOT patch_result EQUAL 0)
    message(FATAL_ERROR "Failed to apply patch to parakeet source")
endif()

# Apply parakeet.cpp's in-tree ggml patches. parakeet.cpp applies them with
# scripts/apply_ggml_patches.sh, which requires third_party/ggml to be a git repository
# and only warns on failure. As the copy above excludes .git, make the copied ggml a
# git repository and apply the patches here, failing the build if one does not apply.
# The upstream script then skips them as already applied.
find_package(Git REQUIRED)
set(GGML_SRC_DIR "${PARAKEET_SRC_DIR}/third_party/ggml")
execute_process(
    COMMAND "${GIT_EXECUTABLE}" init -q
    WORKING_DIRECTORY "${GGML_SRC_DIR}"
    RESULT_VARIABLE git_init_result
)
if(NOT git_init_result EQUAL 0)
    message(FATAL_ERROR "Failed to initialize git repository in ${GGML_SRC_DIR}")
endif()

file(GLOB GGML_PATCHES "${PARAKEET_SRC_DIR}/third_party/ggml-patches/*.patch")
list(SORT GGML_PATCHES)
foreach(ggml_patch IN LISTS GGML_PATCHES)
    get_filename_component(ggml_patch_name "${ggml_patch}" NAME)
    execute_process(
        COMMAND "${GIT_EXECUTABLE}" apply --ignore-whitespace "${ggml_patch}"
        WORKING_DIRECTORY "${GGML_SRC_DIR}"
        RESULT_VARIABLE ggml_patch_result
        ERROR_VARIABLE ggml_patch_error
    )
    if(NOT ggml_patch_result EQUAL 0)
        message(FATAL_ERROR "Failed to apply ggml patch ${ggml_patch_name}: ${ggml_patch_error}")
    endif()
    message(STATUS "Applied ggml patch ${ggml_patch_name}")
endforeach()

option(PARAKEET_GGML_CUDA   "Forward GGML_CUDA" OFF)
option(PARAKEET_GGML_VULKAN "Forward GGML_VULKAN" OFF)
option(PARAKEET_GGML_HIP    "Forward GGML_HIP (ROCm)" OFF)
option(GGML_NATIVE          "Optimize build for host processor (-march=native GCC/Clang flag)" OFF)

set(PARAKEET_CMAKE_ARGS
    -DCMAKE_BUILD_TYPE=Release
    -DPARAKEET_VERSION=0.6.1
    -DPARAKEET_SHARED=ON
    -DBUILD_SHARED_LIBS=OFF
    -DCMAKE_POSITION_INDEPENDENT_CODE=ON
    -DPARAKEET_BUILD_CLI=OFF
    -DPARAKEET_BUILD_SERVER=OFF
    -DPARAKEET_BUILD_TESTS=OFF
    -DGGML_NATIVE=${GGML_NATIVE}
    -DGGML_OPENMP=OFF
    -DCMAKE_OSX_DEPLOYMENT_TARGET=${CMAKE_OSX_DEPLOYMENT_TARGET}
    -DCMAKE_OSX_ARCHITECTURES=${CMAKE_OSX_ARCHITECTURES})

if(APPLE AND CMAKE_OSX_ARCHITECTURES STREQUAL "arm64")
    list(APPEND PARAKEET_CMAKE_ARGS -DPARAKEET_GGML_METAL=ON -DGGML_METAL_EMBED_LIBRARY=ON)
endif()

if(PARAKEET_GGML_CUDA)
    list(APPEND PARAKEET_CMAKE_ARGS -DPARAKEET_GGML_CUDA=ON)
endif()

if(PARAKEET_GGML_VULKAN)
    list(APPEND PARAKEET_CMAKE_ARGS -DPARAKEET_GGML_VULKAN=ON)
endif()

if(PARAKEET_GGML_HIP)
    list(APPEND PARAKEET_CMAKE_ARGS -DPARAKEET_GGML_HIP=ON)
endif()

if(MSVC)
    # Static compile time linkage for MSVC Redistributable
    list(APPEND PARAKEET_CMAKE_ARGS -DCMAKE_MSVC_RUNTIME_LIBRARY=MultiThreaded)
endif()

# Linux symbol isolation and static compile time linkage for libgcc & libstdc++
if(NOT WIN32 AND NOT APPLE)
    if(NOT EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/parakeet.version")
        message(FATAL_ERROR "Missing parakeet linker version script")
    endif()

    set(PARAKEET_LINKER_FLAGS "-static-libgcc -static-libstdc++ -Wl,--exclude-libs,ALL -Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/parakeet.version")

    list(APPEND PARAKEET_CMAKE_ARGS
        "-DCMAKE_SHARED_LINKER_FLAGS=${PARAKEET_LINKER_FLAGS}"
    )
endif()

# macOS symbol isolation: only export the parakeet_* C API
if(APPLE)
    list(APPEND PARAKEET_CMAKE_ARGS
        "-DCMAKE_SHARED_LINKER_FLAGS=-Wl,-exported_symbols_list,${CMAKE_CURRENT_SOURCE_DIR}/parakeet.exports"
    )
endif()

# Windows symbol isolation: only export the parakeet_* C API, which parakeet.cpp's headers
# declare without __declspec(dllexport). Generate a module-definition file from the headers;
# parakeet.patch disables parakeet.cpp's WINDOWS_EXPORT_ALL_SYMBOLS.
if(WIN32)
    set(PARAKEET_EXPORTS "")
    foreach(header parakeet.h parakeet_capi.h)
        file(READ "${PARAKEET_SRC_DIR}/include/${header}" header_content)
        string(REGEX MATCHALL "parakeet_[A-Za-z0-9_]+[ ]*\\(" header_functions "${header_content}")
        list(APPEND PARAKEET_EXPORTS ${header_functions})
    endforeach()
    list(TRANSFORM PARAKEET_EXPORTS REPLACE "[ ]*\\($" "")
    list(REMOVE_DUPLICATES PARAKEET_EXPORTS)
    list(SORT PARAKEET_EXPORTS)
    list(LENGTH PARAKEET_EXPORTS PARAKEET_EXPORTS_COUNT)
    list(JOIN PARAKEET_EXPORTS "\n    " PARAKEET_EXPORTS_LINES)
    set(PARAKEET_DEF_FILE "${CMAKE_CURRENT_BINARY_DIR}/parakeet.def")
    file(WRITE "${PARAKEET_DEF_FILE}" "EXPORTS\n    ${PARAKEET_EXPORTS_LINES}\n")
    message(STATUS "Exporting ${PARAKEET_EXPORTS_COUNT} parakeet_* functions via ${PARAKEET_DEF_FILE}")

    list(APPEND PARAKEET_CMAKE_ARGS
        "-DCMAKE_SHARED_LINKER_FLAGS=/DEF:${PARAKEET_DEF_FILE}"
    )
endif()

ExternalProject_Add(parakeet_cpp
    SOURCE_DIR     "${PARAKEET_SRC_DIR}"
    CMAKE_ARGS     ${PARAKEET_CMAKE_ARGS}
    BUILD_ALWAYS   1
    INSTALL_COMMAND ""
)

ExternalProject_Get_Property(parakeet_cpp BINARY_DIR)

if(WIN32)
    install(FILES
        "${BINARY_DIR}/parakeet.dll"
        "${BINARY_DIR}/$<CONFIG>/parakeet.dll"
        DESTINATION ${CMAKE_INSTALL_PREFIX}
        OPTIONAL)
else()
    install(FILES
        "${BINARY_DIR}/${CMAKE_SHARED_LIBRARY_PREFIX}parakeet${CMAKE_SHARED_LIBRARY_SUFFIX}"
        DESTINATION ${CMAKE_INSTALL_PREFIX})
endif()

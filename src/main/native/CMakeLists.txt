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

# x86-64 instruction set level of ggml-cpu. Set explicitly instead of relying on ggml's implicit
# default, which turns these off when cross-compiling or when SOURCE_DATE_EPOCH is set.
# ON (default): AVX2, FMA, F16C and BMI2 (Intel Haswell / AMD Zen or newer).
# OFF: SSE4.2 baseline for older CPUs.
# Ignored on non-x86 targets and with GGML_NATIVE=ON.
option(PARAKEET_X86_64_V3 "Build ggml-cpu for x86-64 with AVX2, FMA, F16C and BMI2" ON)
if(NOT GGML_NATIVE)
    if(PARAKEET_X86_64_V3)
        set(PARAKEET_X86_64_V3_ISA ON)
    else()
        set(PARAKEET_X86_64_V3_ISA OFF)
    endif()
    list(APPEND PARAKEET_CMAKE_ARGS
        -DGGML_SSE42=ON
        -DGGML_AVX=${PARAKEET_X86_64_V3_ISA}
        -DGGML_AVX2=${PARAKEET_X86_64_V3_ISA}
        -DGGML_FMA=${PARAKEET_X86_64_V3_ISA}
        -DGGML_F16C=${PARAKEET_X86_64_V3_ISA}
        -DGGML_BMI2=${PARAKEET_X86_64_V3_ISA}
        -DGGML_AVX_VNNI=OFF
        -DGGML_AVX512=OFF)
endif()

# parakeet.properties, installed next to the library, declares the CPU features the library
# requires. parakeet-ffm checks them before linking the library, as an unsupported instruction
# terminates the JVM (SIGILL). Feature names are the /proc/cpuinfo flags of CpuFeature.
if(APPLE AND CMAKE_OSX_ARCHITECTURES)
    set(PARAKEET_TARGET_ARCH "${CMAKE_OSX_ARCHITECTURES}")
else()
    set(PARAKEET_TARGET_ARCH "${CMAKE_SYSTEM_PROCESSOR}")
endif()
string(TOLOWER "${PARAKEET_TARGET_ARCH}" PARAKEET_TARGET_ARCH)
set(PARAKEET_REQUIRED_CPU_FEATURES "")
if(GGML_NATIVE)
    # Built for the build host: the requirements are unknown, so nothing is checked.
    set(PARAKEET_PROPERTIES_COMMENT "GGML_NATIVE=ON: built for the build host, CPU features are not checked")
elseif(PARAKEET_TARGET_ARCH MATCHES "^(x86_64|amd64|x64)$" AND PARAKEET_X86_64_V3)
    set(PARAKEET_REQUIRED_CPU_FEATURES "avx2,fma,f16c,bmi2")
    set(PARAKEET_PROPERTIES_COMMENT "x86-64 with AVX2, FMA, F16C and BMI2 (PARAKEET_X86_64_V3=ON)")
elseif(PARAKEET_TARGET_ARCH MATCHES "^(x86_64|amd64|x64)$")
    set(PARAKEET_PROPERTIES_COMMENT "x86-64 SSE4.2 baseline (PARAKEET_X86_64_V3=OFF)")
else()
    set(PARAKEET_PROPERTIES_COMMENT "${PARAKEET_TARGET_ARCH}: no CPU features checked")
endif()
set(PARAKEET_PROPERTIES_FILE "${CMAKE_CURRENT_BINARY_DIR}/parakeet.properties")
file(WRITE "${PARAKEET_PROPERTIES_FILE}"
    "# Generated by src/main/native/CMakeLists.txt: ${PARAKEET_PROPERTIES_COMMENT}\n"
    "required-cpu-features=${PARAKEET_REQUIRED_CPU_FEATURES}\n")
message(STATUS "Required CPU features: '${PARAKEET_REQUIRED_CPU_FEATURES}' (${PARAKEET_PROPERTIES_COMMENT})")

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

# Symbol isolation: only export parakeet.cpp's C API, the parakeet_* functions

# Linux: linker version script; also static compile time linkage for libgcc & libstdc++
if(NOT WIN32 AND NOT APPLE)
    list(APPEND PARAKEET_CMAKE_ARGS
        "-DCMAKE_SHARED_LINKER_FLAGS=-static-libgcc -static-libstdc++ -Wl,--exclude-libs,ALL -Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/parakeet.version"
    )
endif()

# macOS: exported symbols list
if(APPLE)
    list(APPEND PARAKEET_CMAKE_ARGS
        "-DCMAKE_SHARED_LINKER_FLAGS=-Wl,-exported_symbols_list,${CMAKE_CURRENT_SOURCE_DIR}/parakeet.exported_symbols"
    )
endif()

# Windows: module-definition files take no wildcards, so list the parakeet_* functions parakeet.cpp's
# headers declare (without __declspec(dllexport)). parakeet.patch disables parakeet.cpp's
# WINDOWS_EXPORT_ALL_SYMBOLS.
if(WIN32)
    set(PARAKEET_EXPORTS "")
    foreach(header parakeet.h parakeet_capi.h)
        file(READ "${PARAKEET_SRC_DIR}/include/${header}" header_content)
        string(REGEX MATCHALL "[A-Za-z_][A-Za-z0-9_]*[ ]*\\(" header_functions "${header_content}")
        list(APPEND PARAKEET_EXPORTS ${header_functions})
    endforeach()
    list(TRANSFORM PARAKEET_EXPORTS REPLACE "[ ]*\\($" "")
    list(FILTER PARAKEET_EXPORTS INCLUDE REGEX "^parakeet_")
    list(REMOVE_DUPLICATES PARAKEET_EXPORTS)
    list(SORT PARAKEET_EXPORTS)
    list(LENGTH PARAKEET_EXPORTS PARAKEET_EXPORTS_COUNT)
    list(JOIN PARAKEET_EXPORTS "\n    " PARAKEET_EXPORTS_LINES)
    set(PARAKEET_DEF_FILE "${CMAKE_CURRENT_BINARY_DIR}/parakeet.def")
    file(WRITE "${PARAKEET_DEF_FILE}" "EXPORTS\n    ${PARAKEET_EXPORTS_LINES}\n")
    message(STATUS "Exporting ${PARAKEET_EXPORTS_COUNT} functions via ${PARAKEET_DEF_FILE}")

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

install(FILES "${PARAKEET_PROPERTIES_FILE}" DESTINATION ${CMAKE_INSTALL_PREFIX})

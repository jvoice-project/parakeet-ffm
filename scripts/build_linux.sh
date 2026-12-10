#!/bin/bash
set -xe

# Use TARGETARCH if provided (e.g. from Docker)
# Otherwise, try to detect it using uname -m
AARCH=${1:-${TARGETARCH:-$(uname -m)}}

case $AARCH in
    x86_64|amd64|x86-64)
        FFM_ARCH="x86-64" ;;
    aarch64|arm64)
        FFM_ARCH="aarch64" ;;
    *)
        echo "Unsupported architecture: ${AARCH}"
        exit 1 ;;
esac

# Optional build variant (env VARIANT): empty for the CPU library bundled with parakeet-ffm,
# or "vulkan" for the library bundled with the parakeet-ffm-vulkan add-on.
VARIANT=${VARIANT:-}
case $VARIANT in
    "")
        TARGET_DIR="parakeet-ffm/src/main/resources/io/github/jvoiceproject/parakeet/native/linux-$FFM_ARCH"
        VARIANT_ARGS=() ;;
    vulkan)
        TARGET_DIR="parakeet-ffm-vulkan/src/main/resources/io/github/jvoiceproject/parakeet/vulkan/native/linux-$FFM_ARCH"
        VARIANT_ARGS=(-DPARAKEET_GGML_VULKAN=ON) ;;
    *)
        echo "Unsupported variant: ${VARIANT}"
        exit 1 ;;
esac

SOURCE_DIR="src/main/native"
BUILD_DIR="target/native-build${VARIANT:+-$VARIANT}"

if [ ! -f "src/main/native/parakeet/CMakeLists.txt" ]; then
    echo "Initializing submodules..."
    git submodule update --init --recursive
fi

cmake -S "$SOURCE_DIR" \
      -B "$BUILD_DIR" \
      -DCMAKE_INSTALL_PREFIX="$TARGET_DIR" \
      "${VARIANT_ARGS[@]}" \
      "${@:2}"

cmake --build "$BUILD_DIR" --config Release -j$(nproc)
cmake --install "$BUILD_DIR"

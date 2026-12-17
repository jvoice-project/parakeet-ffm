#!/bin/bash
set -e

# Ensure we are in the project root
cd "$(dirname "$0")/.."

# Optional build variant (env VARIANT): empty for the CPU library, or "vulkan" for the
# library bundled with the parakeet-ffm-vulkan add-on.
VARIANT=${VARIANT:-}
case $VARIANT in
    "")
        DOCKERFILE=scripts/Dockerfile
        NATIVE_DIR=parakeet-ffm/src/main/resources/io/github/jvoiceproject/parakeet/native ;;
    vulkan)
        DOCKERFILE=scripts/Dockerfile.vulkan
        NATIVE_DIR=parakeet-ffm-vulkan/src/main/resources/io/github/jvoiceproject/parakeet/vulkan/native ;;
    *)
        echo "Unsupported variant: ${VARIANT}"
        exit 1 ;;
esac

echo "Building ${VARIANT:-cpu} native libraries for all supported Linux platforms using Docker..."

# Initialize submodules if not already done
if [ ! -f "src/main/native/parakeet/CMakeLists.txt" ]; then
    echo "Initializing submodules..."
    git submodule update --init --recursive
fi

# Build for Linux amd64 and arm64
# The --output flag extracts the built libraries from the 'export' stage
# and places them into target/native-export
docker buildx build \
    --platform linux/amd64,linux/arm64 \
    --target export \
    --output "type=local,dest=target/native-export" \
    --file "$DOCKERFILE" \
    .

# Ensure resource directories exist
mkdir -p $NATIVE_DIR/linux-x86-64 $NATIVE_DIR/linux-aarch64

# Binaries
if [ -f "target/native-export/linux_amd64/libparakeet.so" ]; then
    mv target/native-export/linux_amd64/libparakeet.so target/native-export/linux_amd64/parakeet.properties $NATIVE_DIR/linux-x86-64/
fi
if [ -f "target/native-export/linux_arm64/libparakeet.so" ]; then
    mv target/native-export/linux_arm64/libparakeet.so target/native-export/linux_arm64/parakeet.properties $NATIVE_DIR/linux-aarch64/
fi

rm -rf target/native-export

echo "Build complete. Binaries are located in $NATIVE_DIR/"
ls -R $NATIVE_DIR/linux-*

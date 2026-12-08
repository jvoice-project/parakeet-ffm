#!/bin/bash
set -e

# Ensure we are in the project root
cd "$(dirname "$0")/.."

echo "Building native libraries for all supported platforms using Docker..."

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
    --file scripts/Dockerfile \
    .

# Ensure resource directories exist
NATIVE_DIR=parakeet-ffm/src/main/resources/io/github/jvoiceproject/parakeet/native
mkdir -p $NATIVE_DIR/linux-x86-64 $NATIVE_DIR/linux-aarch64

# Binaries
if [ -f "target/native-export/linux_amd64/libparakeet.so" ]; then
    mv target/native-export/linux_amd64/libparakeet.so $NATIVE_DIR/linux-x86-64/
fi
if [ -f "target/native-export/linux_arm64/libparakeet.so" ]; then
    mv target/native-export/linux_arm64/libparakeet.so $NATIVE_DIR/linux-aarch64/
fi

rm -rf target/native-export

echo "Build complete. Binaries are located in $NATIVE_DIR/"
ls -R $NATIVE_DIR/linux-*

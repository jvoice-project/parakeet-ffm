# Building `parakeet-ffm` Native Libraries

`parakeet-ffm` connects Java 25+ via the Foreign Function & Memory (FFM) API to [parakeet.cpp](https://github.com/mudler/parakeet.cpp), an inference engine for NVIDIA Parakeet and Nemotron ASR/VAD models based on [ggml](https://github.com/ggml-org/ggml).

This guide explains:

1. Prerequisites for building each backend (CPU, CUDA, Vulkan, Metal).
1. How to compile the native library for your platform.
1. How to configure `parakeet-ffm` to load and use your custom-built library.
1. Runtime device selection and troubleshooting.

---

## Supported Backends by Platform

| Platform    | Architecture            | Supported Backends                         |
|:------------|:------------------------|:-------------------------------------------|
| **Linux**   | `x86_64`                | **CPU**, **CUDA**, **Vulkan**              |
| **Linux**   | `arm64` (`aarch64`)     | **CPU**, **Vulkan**                        |
| **Windows** | `x86_64`                | **CPU**, **CUDA**, **Vulkan**              |
| **macOS**   | `arm64` (Apple Silicon) | **Metal** (Hardware acceleration), **CPU** |
| **macOS**   | `x86_64` (Intel)        | **CPU**                                    |

---

## Prerequisites

### General Requirements

* **Git** (with submodules checked out)
* **CMake >= 3.18**
* **C++17 Compiler**: GCC 10+, Clang 12+, or MSVC 2019+
* **Java >= 25**

Make sure git submodules are initialized before building:

```bash
git submodule update --init --recursive
```

### Backend-Specific Dependencies

#### CPU (Universal Fallback)

* No additional dependencies beyond standard C++ build tools (`build-essential` on Debian/Ubuntu, Xcode Command Line Tools on macOS, MSVC on Windows).
* To build with host-specific optimizations (such as AVX2 / AVX-512 / ARM Neon with `-march=native`), pass `-DGGML_NATIVE=ON`.
* The portable x86_64 build targets AVX2, FMA, F16C and BMI2 (Intel Haswell / AMD Zen or newer).
  For older CPUs, pass `-DPARAKEET_X86_64_V3=OFF`, see [Building for Older x86_64 CPUs](#building-for-older-x86_64-cpus).

#### CUDA (NVIDIA GPUs on Linux & Windows)

* **NVIDIA CUDA Toolkit** (11.8+ or 12.x+, including `nvcc` and cuBLAS).
* Compatible **NVIDIA GPU Display Driver**.
* Ensure `nvcc` is available on your `PATH`.

#### Vulkan (AMD, Intel & NVIDIA GPUs on Linux & Windows)

* **Linux**: Install Vulkan headers, loader, and shader compiler:

  ```bash
  # Debian / Ubuntu:
  apt-get install -y libvulkan-dev glslc vulkan-tools spirv-headers spirv-tools
  
  # Fedora / RHEL:
  dnf install -y vulkan-headers vulkan-loader-devel glslc spirv-headers-devel
  
  # Arch Linux:
  pacman -S vulkan-headers vulkan-icd-loader shaderc spirv-headers
  ```

* **Windows**: Install the [LunarG Vulkan SDK](https://vulkan.lunarg.com/sdk/home).
  Ensure the `VULKAN_SDK` environment variable is set.

#### Metal (Apple Silicon on macOS)

* macOS 15+ (Sequoia) with **Xcode** or **Xcode Command Line Tools** (`xcode-select --install`).
* Metal frameworks and shader compilers are built into macOS.

---

## Building the Native Library

You can build the native library using the provided build scripts or directly via CMake.

### Linux

The helper script `./scripts/build_linux.sh` automatically detects the architecture, initializes submodules, and installs the output into `parakeet-ffm/src/main/resources/io/github/jvoiceproject/parakeet/native/linux-<arch>/`.
With `VARIANT=vulkan`, it builds with the Vulkan backend and installs into the `parakeet-ffm-vulkan` add-on at `parakeet-ffm-vulkan/src/main/resources/io/github/jvoiceproject/parakeet/vulkan/native/linux-<arch>/`:

```bash
# CPU build (portable):
./scripts/build_linux.sh

# CPU build optimized for current host CPU:
./scripts/build_linux.sh x86_64 -DGGML_NATIVE=ON

# Vulkan build for the parakeet-ffm-vulkan add-on:
VARIANT=vulkan ./scripts/build_linux.sh x86_64

# Vulkan build replacing the bundled CPU library:
./scripts/build_linux.sh x86_64 -DPARAKEET_GGML_VULKAN=ON

# CUDA build:
./scripts/build_linux.sh x86_64 -DPARAKEET_GGML_CUDA=ON
```

---

### Windows

The helper script `scripts\build_win.cmd` automatically detects initializes submodules and installs the output into `parakeet-ffm/src/main/resources/io/github/jvoiceproject/parakeet/native/windows-<arch>/`.
Open a **Developer Command Prompt for Visual Studio** (or Developer PowerShell):

```cmd
:: CPU build (portable)
scripts\build_win.cmd x86-64

:: Vulkan build
scripts\build_win.cmd x86-64 -DPARAKEET_GGML_VULKAN=ON

:: CUDA build
scripts\build_win.cmd x86-64 -DPARAKEET_GGML_CUDA=ON
```

---

### macOS

> [!NOTE]
> parakeet-ffm already bundles Metal support by default, so you do not need to build it separately.

No backend flags are required for macOS.
The build system automatically enables Metal acceleration when building for Apple Silicon (`arm64`), and targets the CPU backend for Intel (`x86_64`):

```bash
# macOS Apple Silicon (arm64): Metal acceleration is enabled automatically
./scripts/build_macos.sh arm64

# macOS Intel (x86_64): Builds with CPU backend automatically
./scripts/build_macos.sh x86_64
```

The resulting library is installed into:

* Apple Silicon: `parakeet-ffm/src/main/resources/io/github/jvoiceproject/parakeet/native/macos-aarch64/libparakeet.dylib`
* Intel: `parakeet-ffm/src/main/resources/io/github/jvoiceproject/parakeet/native/macos-x86-64/libparakeet.dylib`

---

### Building for Older x86_64 CPUs

The portable x86_64 build (`-DPARAKEET_X86_64_V3=ON`, the default) compiles ggml's CPU backend with AVX2, FMA, F16C and BMI2.
Before linking a bundled x86_64 library, `parakeet-ffm` checks that the CPU supports these extensions, since executing an unsupported instruction would crash the JVM with `SIGILL`.
The build declares the required extensions in a generated `parakeet.properties` installed next to the library (e.g. `required-cpu-features=avx2,fma,f16c,bmi2`), which must be bundled together with it; without it, the library is not loaded.

To run on older CPUs (pre-Haswell Intel, pre-Zen AMD, Atom, Celeron and Pentium J/N), build a baseline library with only SSE4.2 and load it with [`-Dparakeet.library.path`](#making-parakeet-ffm-use-your-custom-build), which is not subject to the check:

```bash
# Linux
./scripts/build_linux.sh x86_64 -DPARAKEET_X86_64_V3=OFF
```

```cmd
:: Windows
scripts\build_win.cmd x86-64 -DPARAKEET_X86_64_V3=OFF
```

Alternatively, build for exactly the host CPU with `-DGGML_NATIVE=ON`.

---

## Making `parakeet-ffm` Use Your Custom Build

Use the `-Dparakeet.library.path` System Property to point `parakeet-ffm` to your custom build.
Pass `-Dparakeet.library.path` to the JVM when launching your application:

### Pointing Directly to the Library File

```bash
# Linux
java --enable-native-access=ALL-UNNAMED \
     -Dparakeet.library.path="/path/to/build/libparakeet.so" \
     -jar your-app.jar

# Windows
java --enable-native-access=ALL-UNNAMED ^
     -Dparakeet.library.path="C:\path\to\build\parakeet.dll" ^
     -jar your-app.jar

# macOS
java --enable-native-access=ALL-UNNAMED \
     -Dparakeet.library.path="/path/to/build/libparakeet.dylib" \
     -jar your-app.jar
```

### Pointing to a Directory

If you point to a directory, `NativeLibraryLoader` looks for `libparakeet.so` (Linux), `parakeet.dll` (Windows), or `libparakeet.dylib` (macOS) in that directory:

```bash
java --enable-native-access=ALL-UNNAMED \
     -Dparakeet.library.path="/path/to/build" \
     -jar your-app.jar
```

### Using with Maven

Add the argument to your Surefire / Failsafe configuration or pass it via command-line:

```bash
./mvnw test -Dparakeet.library.path="/path/to/build"
```

### Using with Gradle

```groovy
tasks.withType(JavaExec).configureEach {
    jvmArgs([
        '--enable-native-access=ALL-UNNAMED',
        '-Dparakeet.library.path=/path/to/build'
    ])
}
```

---

## Runtime Library Selection & Fallback

`parakeet-ffm` loads the first native library that links successfully, in this order:

1. The library given by `-Dparakeet.library.path` (no fallback if it fails to load).
1. The libraries bundled by add-ons on the class or module path, e.g. `parakeet-ffm-vulkan`.
1. The CPU (and on Apple Silicon Metal) library bundled with `parakeet-ffm`.

A library fails to link e.g. if a system dependency such as `libvulkan.so.1` is missing or the GLIBC version is too old; a warning is logged and the next library is tried.
Use `-Dparakeet.backend=cpu` or `-Dparakeet.backend=vulkan` to force a specific library without fallback.
Bundled libraries that require CPU features the CPU lacks (on x86_64: AVX2, FMA, F16C and BMI2) are skipped before linking; this check does not apply to `-Dparakeet.library.path`.
`Parakeet.nativeBackend()` returns the backend of the loaded library.

## Runtime Device Selection & Fallback

When `parakeet.cpp` initializes, it probes the device registry and automatically picks the fastest available accelerator:

1. If a GPU (CUDA, Vulkan, or Metal) is available, it initializes and runs inference on that device.
1. If initialization fails or no GPU is present, it falls back to the CPU backend automatically.

### Overriding the Device

You can force a specific device at runtime using the `PARAKEET_DEVICE` environment variable:

* **Force CPU (even if a GPU backend is compiled in):**

  ```bash
  export PARAKEET_DEVICE=cpu
  ```

* **Select a specific CUDA device:**

  ```bash
  export PARAKEET_DEVICE=CUDA0
  ```

* **Select a specific Vulkan device:**

  ```bash
  export PARAKEET_DEVICE=Vulkan0
  ```

* **Select Metal:**

  ```bash
  export PARAKEET_DEVICE=Metal
  ```

---

## Troubleshooting

### `parakeet.cpp submodule not initialized`

Run the following from the repository root:
```bash
git submodule update --init --recursive
```

### `UnsupportedOperationException: parakeet-ffm's bundled native libraries for ... require a CPU with AVX2, FMA, F16C and BMI2`

The CPU lacks instruction set extensions the bundled x86_64 libraries are compiled for, so `parakeet-ffm` refuses to load them instead of crashing the JVM with `SIGILL` (illegal instruction).
The message lists the detected features.
[Build a library for older CPUs](#building-for-older-x86_64-cpus) and pass it with `-Dparakeet.library.path=...`.

If the JVM crashes with `SIGILL` while loading the library anyway, CPU feature detection was not possible on your JVM; use a custom build as well.
Enable DEBUG logging for `io.github.jvoiceproject.parakeet.internal` (`System.Logger`) to see the detection result.

### `UnsatisfiedLinkError: libcuda.so.1: cannot open shared object file`

This error occurs when running a CUDA-compiled binary on a machine where NVIDIA drivers are missing or not in the dynamic linker path:

* Ensure NVIDIA GPU drivers are installed.
* On Linux, ensure CUDA library paths are exported:
  ```bash
  export LD_LIBRARY_PATH="/usr/local/cuda/lib64:$LD_LIBRARY_PATH"
  ```
* If you do not have an NVIDIA GPU, use the CPU or Vulkan build instead.

### `UnsatisfiedLinkError: libvulkan.so.1: cannot open shared object file` (Linux)

On minimal Linux installations or Docker containers, the Vulkan loader package is not installed by default. Install it with:

```bash
sudo apt-get install -y libvulkan1
```

### Native Access Warning / Error

`parakeet-ffm` requires Java 25 or newer. Older Java versions fail with an `UnsupportedClassVersionError`.

The JVM prints a warning about restricted methods, or refuses to call them, unless native access is enabled:

```bash
java --enable-native-access=ALL-UNNAMED -jar app.jar
```

If using named modules, replace `ALL-UNNAMED` with your module name or `io.github.jvoiceproject.parakeet`.

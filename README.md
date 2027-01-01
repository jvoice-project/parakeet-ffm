# parakeet-ffm

A modern Java wrapper for [parakeet.cpp](https://github.com/mudler/parakeet.cpp), powered by the Java Foreign Function & Memory (FFM) API (`java.lang.foreign`).
parakeet.cpp is a fast, portable C++ implementation of NVIDIA Parakeet and Nemotron speech-to-text (ASR) and Voice Activity Detection (VAD) models powered by [ggml](https://github.com/ggml-org/ggml).

## Features

- **High-Performance ASR**: Offline and streaming speech recognition using TDT, RNN-T, and CTC decoder architectures.
- **Cache-Aware Streaming**: Incremental streaming with End-of-Utterance (`<EOU>`) and End-of-Backchannel (`<EOB>`) event detection.
- **Word & Token Timestamps**: Detailed word boundaries, token IDs, and confidence scores.
- **Language Recognition**: Reports the recognized language for models that support it, such as Nemotron 3.5 ASR.
- **Voice Activity Detection**: Standalone VAD support using Silero VAD GGUF models or ASR models with integrated VAD heads.
- **Pure Java FFM API**: Direct native downcalls via Java's Foreign Function & Memory API and off-heap memory management with zero JNI glue code and zero third-party bridge dependencies.

## Platform Support

Java >= 25 is required.
Make sure to add the native access flag `--enable-native-access=ALL-UNNAMED` (or your module name) at run time.

The library aims to support the following platforms:

* Windows x86_64
* Linux x86_64 / arm64 (GLIBC >= 2.31)
* macOS x86_64 / arm64 (macOS 15 Sequioa and newer, with Metal acceleration)

On x86_64, the bundled libraries (CPU and Vulkan) require a CPU with AVX2, FMA, F16C and BMI2, i.e. Intel Haswell / AMD Zen or newer.
On older CPUs (including Atom, Celeron and Pentium J/N), `parakeet-ffm` throws an `UnsupportedOperationException` instead of loading them and crashing the JVM.
Add the optional [`parakeet-ffm-cpu-baseline`](#older-x86_64-cpus-without-avx2) add-on to support them on Linux and Windows.

The bundled JAR includes the self-contained `libparakeet` shared library.
`parakeet-ffm` automatically extracts and links the library for the current platform.

GPU acceleration with Vulkan (AMD, Intel & NVIDIA GPUs) is available for Linux x86_64 / arm64 (GLIBC >= 2.38) through the optional [`parakeet-ffm-vulkan`](#vulkan-gpu-acceleration-linux) add-on.

## Usage

The package is distributed through [Maven Central](https://central.sonatype.com/artifact/io.github.jvoice-project/parakeet-ffm):

### Maven

```xml
<dependency>
    <groupId>io.github.jvoice-project</groupId>
    <artifactId>parakeet-ffm</artifactId>
    <!-- replace $version with a specific version -->
    <version>$version</version>
</dependency>
```

Compile your project for Java 25 or newer:

```xml
<properties>
    <maven.compiler.release>25</maven.compiler.release>
</properties>
```

Run your application with native access enabled:

```shell
java --enable-native-access=ALL-UNNAMED -jar your-app.jar
```

On the module path, use `--enable-native-access=io.github.jvoiceproject.parakeet` instead.

### Gradle

```gradle
repositories {
    mavenCentral()
}

dependencies {
    implementation 'io.github.jvoice-project:parakeet-ffm:+' // gets latest version
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

tasks.withType(JavaExec).configureEach {
    jvmArgs('--enable-native-access=ALL-UNNAMED')
}
```

All releases are signed with the PGP key `047A5F7D27B9F2408F31EB6D577886B2F4A44CB7`,
which you can find on [keys.openpgp.org](https://keys.openpgp.org/search?q=047A5F7D27B9F2408F31EB6D577886B2F4A44CB7).

To import the public key:

```shell
gpg --keyserver keys.openpgp.org --recv-keys 047A5F7D27B9F2408F31EB6D577886B2F4A44CB7
```

### Vulkan GPU Acceleration (Linux)

To run inference on AMD, Intel or NVIDIA GPUs through Vulkan, add the `parakeet-ffm-vulkan` add-on next to `parakeet-ffm`:

```xml
<dependency>
    <groupId>io.github.jvoice-project</groupId>
    <artifactId>parakeet-ffm-vulkan</artifactId>
    <!-- use the same version as parakeet-ffm -->
    <version>$version</version>
</dependency>
```

The add-on bundles a `libparakeet` built with the ggml Vulkan backend for Linux x86_64 / arm64.
It requires GLIBC >= 2.38 (e.g. Ubuntu 24.04, Debian 13, Fedora 39) and the Vulkan loader `libvulkan.so.1` (`libvulkan1` on Debian / Ubuntu, `vulkan-loader` on Fedora) with a Vulkan driver for your GPU.

`parakeet-ffm` prefers the Vulkan library when the add-on is on the class or module path, and falls back to its bundled CPU library if the Vulkan library cannot be loaded.
If no Vulkan GPU is found at runtime, the Vulkan library runs on the CPU.
`Parakeet.nativeBackend()` returns the loaded library variant (`vulkan` or `cpu`).

Use the `parakeet.backend` system property to force a library variant without fallback, e.g. `-Dparakeet.backend=cpu`.
parakeet.cpp uses the first Vulkan device by default; set the `PARAKEET_DEVICE` environment variable (e.g. `PARAKEET_DEVICE=Vulkan1`) to select another GPU, e.g. a discrete GPU next to an integrated one.

### Older x86_64 CPUs (without AVX2)

To support x86_64 CPUs without AVX2, FMA, F16C or BMI2 (older than Intel Haswell / AMD Zen, and many Atom, Celeron and Pentium J/N models) on Linux and Windows, add the `parakeet-ffm-cpu-baseline` add-on next to `parakeet-ffm`:

```xml
<dependency>
    <groupId>io.github.jvoice-project</groupId>
    <artifactId>parakeet-ffm-cpu-baseline</artifactId>
    <!-- use the same version as parakeet-ffm -->
    <version>$version</version>
</dependency>
```

The add-on bundles a `libparakeet` built for the x86_64 SSE4.2 baseline, which is considerably slower than the bundled library.
`parakeet-ffm` only loads it if the CPU lacks a feature the bundled library requires, so it is safe to always include it.
It is a CPU library like the bundled one: `Parakeet.nativeBackend()` returns `cpu`, and `-Dparakeet.backend=cpu` selects it on older CPUs.
A message naming `parakeet-ffm-cpu-baseline` is logged at level `INFO` when its library is loaded.

### Logging

The log output of the native library (parakeet.cpp and ggml) is forwarded to the `System.Logger` `io.github.jvoiceproject.parakeet.native` instead of stderr.
Without further configuration, `System.Logger` uses `java.util.logging`, which prints messages of level `INFO` and above to stderr.
Configure that logger to see ggml's debug output or to silence the native log output, e.g. with `io.github.jvoiceproject.parakeet.native.level = WARNING` in a `java.util.logging` configuration file.

When a model fails to load, the exception message includes the reason logged by the native library.

## Examples

GGUF models can be downloaded from [mudler/parakeet-cpp-gguf](https://huggingface.co/mudler/parakeet-cpp-gguf).

Call `Parakeet.loadLibrary()` once before using any other API: it extracts and links the native library for the current platform.
Calling it again has no effect.
Loading a model before the library is loaded throws an `IllegalStateException`.

### Simple Offline Transcription

```java
import io.github.jvoiceproject.parakeet.Parakeet;
import io.github.jvoiceproject.parakeet.ParakeetModel;
import java.nio.file.Path;

Parakeet.loadLibrary();

try (ParakeetModel model = Parakeet.loadModel(Path.of("tdt_ctc-110m-q8_0.gguf"))) {
    String transcript = model.transcribe(Path.of("audio.wav")).text();
    System.out.println("Transcript: " + transcript);
}
```

### Transcription with Word and Token Timestamps

```java
import io.github.jvoiceproject.parakeet.Parakeet;
import io.github.jvoiceproject.parakeet.ParakeetModel;
import io.github.jvoiceproject.parakeet.transcribe.Transcription;
import io.github.jvoiceproject.parakeet.transcribe.Word;
import java.nio.file.Path;

Parakeet.loadLibrary();

try (ParakeetModel model = Parakeet.loadModel(Path.of("tdt_ctc-110m-q8_0.gguf"))) {
    Transcription result = model.transcribe(Path.of("audio.wav"));
    System.out.println("Full text: " + result.text());

    for (Word word : result.words()) {
        System.out.printf("[%.2fs - %.2fs] %s (confidence: %.2f)%n",
            word.start(), word.end(), word.text(), word.confidence());
    }
}
```

### Real-Time Streaming Transcription

For cache-aware streaming models (such as `realtime_eou_120m-v1-q8_0.gguf` or `nemotron-3.5-asr-streaming-0.6b`):

```java
import io.github.jvoiceproject.parakeet.Parakeet;
import io.github.jvoiceproject.parakeet.ParakeetModel;
import io.github.jvoiceproject.parakeet.transcribe.TranscribeStreamResult;
import io.github.jvoiceproject.parakeet.transcribe.TranscribeStream;
import java.nio.file.Path;

Parakeet.loadLibrary();

try (ParakeetModel model = Parakeet.loadModel(Path.of("realtime_eou_120m-v1-q8_0.gguf"));
     TranscribeStream stream = model.startTranscribeStream()) {
    // Feed 16 kHz mono PCM chunks as they arrive (supports float[] or short[] signed 16-bit)
    float[] pcmChunk = ...; // or short[]
    TranscribeStreamResult result = stream.feed(pcmChunk);
    if (!result.text().isEmpty()) {
        System.out.print(result.text());
    }
    if (result.eou()) {
        System.out.println(" [End of Utterance]");
    }

    // Finalize at end of audio
    TranscribeStreamResult finalResult = stream.finish();
    System.out.println(finalResult.text());
}
```

### Recognized Language

Multilingual models that report the language they recognize, such as `nemotron-3.5-asr-streaming-0.6b`, return it as a language tag, e.g. `en-US`:

```java
Transcription result = model.transcribe(Path.of("audio.wav"));
System.out.println("Language: " + result.language()); // null if the model did not report one
```

The model reports the language at the end of each sentence:

- `Transcription.language()` is the language of the last sentence.
- `TranscribeStreamResult.language()` is `null` unless a sentence ended since the last call. It applies to that sentence, whose text earlier calls may already have returned.

Do not set a language in `TranscribeOptions` or `startTranscribeStream`, or set it to `auto`: otherwise, the model mostly reports the language you set.

### Voice Activity Detection (VAD)

Using a Silero VAD model (such as `silero-vad-f16.gguf`):

```java
import io.github.jvoiceproject.parakeet.Parakeet;
import io.github.jvoiceproject.parakeet.ParakeetModel;
import io.github.jvoiceproject.parakeet.vad.VadOptions;
import io.github.jvoiceproject.parakeet.vad.VadResult;
import io.github.jvoiceproject.parakeet.vad.VadSegment;
import java.nio.file.Path;

Parakeet.loadLibrary();

try (ParakeetModel vad = Parakeet.loadModel(Path.of("silero-vad-f16.gguf"))) {
    VadOptions options = VadOptions.builder()
            .threshold(0.5)
            .minPause(0.2)
            .build();

    VadResult result = vad.detectSpeech(Path.of("audio.wav"), options);
    for (VadSegment segment : result.segments()) {
        System.out.printf("Speech detected: %.2fs - %.2fs%n", segment.start(), segment.end());
    }
}
```

## Development

You need Java >= 25, CMake >= 3.18, and a C++17 compiler.

### Initializing Submodules

Ensure all git submodules are checked out recursively:

```shell
git submodule update --init --recursive
```

### Building the Native Library Locally

Compile `libparakeet` and install it into `parakeet-ffm/src/main/resources/io/github/jvoiceproject/parakeet/native/`:

- **Linux:** Run `./scripts/build_linux.sh`
- **macOS:** Run `./scripts/build_macos.sh`
- **Windows:** Run `.\scripts\build_win.cmd`

Compile the Vulkan variant and install it into the `parakeet-ffm-vulkan` add-on:

- **Linux:** Run `VARIANT=vulkan ./scripts/build_linux.sh`

Compile the x86_64 SSE4.2 baseline variant and install it into the `parakeet-ffm-cpu-baseline` add-on:

- **Linux:** Run `VARIANT=baseline ./scripts/build_linux.sh`
- **Windows:** Run `set VARIANT=baseline` and `.\scripts\build_win.cmd`

For building with specific hardware acceleration backends (CUDA, Vulkan, Metal) and detailed configuration options, see [BUILD.md](BUILD.md).

### Building with Docker (Multi-Architecture)

To build portable Linux libraries (`amd64`, `arm64`) with GLIBC 2.31 compatibility using Docker Buildx:

```shell
./scripts/build_linux-all.sh
```

To build the Vulkan variant (`amd64`, `arm64`) on Ubuntu 24.04 with GLIBC 2.38 compatibility:

```shell
VARIANT=vulkan ./scripts/build_linux-all.sh
```

To build the x86_64 SSE4.2 baseline variant (`amd64` only) with GLIBC 2.31 compatibility:

```shell
VARIANT=baseline ./scripts/build_linux-all.sh
```

### Using a Custom Native Library

By default, `parakeet-ffm` checks `parakeet.library.path` before falling back to the bundled libraries.
To test or benchmark against a custom build (e.g., compiled with `-march=native` or CUDA):

```shell
java --enable-native-access=ALL-UNNAMED -Dparakeet.library.path="/path/to/custom/parakeet/build" -jar ...
```

### Java Build & Tests

Run the test suite and package the JAR:

```shell
./mvnw clean verify
```

Maven will automatically download the test models and test audio during `generate-test-resources` and execute the unit and integration tests.

The tests for models that report the recognized language are skipped by default, as they need a large model.
To run them, download [`nemotron-3.5-asr-streaming-0.6b-q4_k.gguf`](https://huggingface.co/mudler/parakeet-cpp-gguf) and point `PARAKEET_NEMOTRON_MODEL` to it:

```shell
PARAKEET_NEMOTRON_MODEL=/path/to/nemotron-3.5-asr-streaming-0.6b-q4_k.gguf ./mvnw clean verify
```

### Benchmarks

The `parakeet-ffm-benchmark` module benchmarks the native backends against each other.
It is not published to Maven Central, and a normal build only compiles it.
Run it with the `benchmark` profile:

```shell
./mvnw -pl parakeet-ffm-benchmark -am -DskipTests -Pbenchmark verify
```

Each target runs in its own JVM; the first one is the baseline for the speed-ups.
Results are printed as tables and written to `parakeet-ffm-benchmark/target/benchmark/results.md`, the native logs of each target next to it.
Missing models and audio are downloaded to `~/.cache/parakeet-ffm-test-resources`.
Configure the benchmark with these properties:

| Property               | Default                                    | Description                                                                                                                                                 |
|:-----------------------|:-------------------------------------------|:------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `benchmark.targets`    | `cpu,vulkan`                               | Comma-separated `backend[:device]`, setting `parakeet.backend` and `PARAKEET_DEVICE`, e.g. `cpu,vulkan:Vulkan1` for a discrete GPU next to an integrated one |
| `benchmark.models`     | `tdt_ctc-110m-q8_0.gguf,tdt-0.6b-v3-q8_0.gguf` | Offline models from [mudler/parakeet-cpp-gguf](https://huggingface.co/mudler/parakeet-cpp-gguf)                                                       |
| `benchmark.stream.model` | `realtime_eou_120m-v1-q8_0.gguf`         | Streaming model, fed in 160 ms chunks; empty to skip                                                                                                        |
| `benchmark.vad.model`  | `silero-vad-f16.gguf`                      | VAD model cutting offline audio longer than 30 s at pauses before transcription, as parakeet.cpp recommends; empty to transcribe it whole                   |
| `benchmark.audio`      | parakeet.cpp's `two_speakers.wav` (23.6 s) | 16 kHz mono 16-bit WAV file                                                                                                                                 |
| `benchmark.durations`  | `60,300`                                   | Longer durations in seconds, tiled from the audio with short noise gaps                                                                                     |
| `benchmark.iterations` | `5`                                        | Runs per measurement; the median is reported                                                                                                                |

The default audio is a [LibriSpeech](https://www.openslr.org/12) excerpt (CC BY 4.0) from parakeet.cpp's test fixtures.

## License

This project is licensed under the [Apache License, Version 2.0](LICENSE).
Third-party notices and licenses are listed in the [NOTICE](parakeet-ffm/NOTICE) file.

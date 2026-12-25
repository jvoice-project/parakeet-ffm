/*
 * #%L
 * parakeet-ffm
 * %%
 * Copyright (C) 2026 Contributors to parakeet-ffm
 * %%
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 * #L%
 */
package io.github.jvoiceproject.parakeet;

import io.github.jvoiceproject.parakeet.internal.Json;
import io.github.jvoiceproject.parakeet.internal.NativeLibraryLoader;
import io.github.jvoiceproject.parakeet.internal.ParakeetBinding;
import io.github.jvoiceproject.parakeet.util.GgufMetadata;
import io.github.jvoiceproject.parakeet.util.GgufMetadataReader;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

import com.google.gson.reflect.TypeToken;

/**
 * Main entry point for the parakeet.cpp Speech-to-Text and Voice Activity Detection library.
 *
 * @author Florian Hotze - Initial contribution
 */
public final class Parakeet {

    private static volatile ParakeetBinding instance;
    private static volatile String backend;
    private static volatile boolean libraryLoaded;

    private Parakeet() {}

    /**
     * Loads the native parakeet library.
     *
     * <p>If an add-on artifact such as {@code parakeet-ffm-vulkan} is on the class or module path,
     * its library is preferred over the CPU library bundled with parakeet-ffm. If it cannot be
     * loaded, e.g. because the Vulkan loader {@code libvulkan.so.1} is not installed, the CPU
     * library is loaded instead. Set the {@code parakeet.backend} system property (e.g. {@code
     * -Dparakeet.backend=cpu}) to force a specific backend without fallback, or {@code
     * parakeet.library.path} to load a custom-built library. Use {@link #nativeBackend()} to check
     * which library has been loaded.
     *
     * @throws IOException if the native library cannot be located or extracted
     * @throws UnsupportedOperationException if the operating system or architecture is not
     *     supported
     * @throws LinkageError if the native library cannot be dynamically linked or ABI version
     *     mismatch occurs
     */
    public static void loadLibrary() throws IOException {
        if (!libraryLoaded) {
            synchronized (Parakeet.class) {
                if (!libraryLoaded) {
                    NativeLibraryLoader.LoadedLibrary library = NativeLibraryLoader.load();
                    // parakeet.cpp defaults to 8 compute threads regardless of the number of
                    // cores; its spinning threads slow everything down when that oversubscribes
                    // the CPU.
                    library.binding().parakeet_capi_set_threads(defaultThreads());
                    instance = library.binding();
                    backend = library.backend();
                    libraryLoaded = true;
                }
            }
        }
    }

    /**
     * Returns whether the native library is currently loaded.
     *
     * @return {@code true} if the native library is loaded, {@code false} otherwise.
     */
    public static boolean isLibraryLoaded() {
        return libraryLoaded;
    }

    /**
     * Returns the backend the loaded native library has been built for.
     *
     * <p>This is {@code cpu} for the library bundled with parakeet-ffm (which uses Metal on Apple
     * Silicon), the backend name of an add-on artifact such as {@code vulkan}, or {@code custom}
     * for a library loaded from the {@code parakeet.library.path} system property. Note that a GPU
     * library still runs on the CPU if no supported GPU is found at runtime.
     *
     * @return the backend name
     * @throws IllegalStateException if the native library is not loaded.
     */
    public static String nativeBackend() {
        assertLibraryLoaded();
        return backend;
    }

    /**
     * Returns the native parakeet.cpp library version string.
     *
     * @return Version string (e.g. "0.6.1").
     * @throws IllegalStateException if the native library is not loaded.
     */
    public static String version() {
        return getBinding().parakeet_version();
    }

    /**
     * Sets the number of compute threads of the shared compute backend.
     *
     * <p>All models without a concurrency pool (see {@link ParakeetModel#setConcurrency(int, int)})
     * as well as voice activity detection run on one process-wide compute backend. Its thread count
     * defaults to the number of processors available to the JVM, at most 8. The compute threads
     * spin while waiting for work, so the thread count should not exceed the number of physical
     * cores. The new count applies to the next computation.
     *
     * @param threads Number of compute threads, or {@code <= 0} to restore the default.
     * @return The effective number of compute threads.
     * @throws IllegalStateException if the native library is not loaded.
     */
    public static int setThreads(int threads) {
        return getBinding().parakeet_capi_set_threads(threads > 0 ? threads : defaultThreads());
    }

    /** Maximum default compute thread count; parakeet.cpp found more threads to be slower. */
    private static final int MAX_DEFAULT_THREADS = 8;

    static int defaultThreads() {
        // Unlike the native library, the JVM takes CPU affinity and container CPU limits into
        // account.
        return Math.clamp(Runtime.getRuntime().availableProcessors(), 1, MAX_DEFAULT_THREADS);
    }

    /** Expected C-API ABI version of the native parakeet library. */
    public static final int EXPECTED_ABI_VERSION = ParakeetBinding.EXPECTED_ABI_VERSION;

    /**
     * Returns the C-API ABI version number.
     *
     * @return ABI version integer.
     * @throws IllegalStateException if the native library is not loaded.
     */
    public static int abiVersion() {
        return getBinding().parakeet_capi_abi_version();
    }

    private static final GgufMetadataReader METADATA_READER = new GgufMetadataReader();

    /**
     * Loads a GGUF model file into a new {@link ParakeetModel} context.
     *
     * @param gguf Path to .gguf model file.
     * @return Loaded {@link ParakeetModel}.
     * @throws ParakeetException if loading fails, file does not exist, or GGUF metadata is invalid.
     * @throws IllegalStateException if the native library is not loaded.
     */
    public static ParakeetModel loadModel(Path gguf) {
        ParakeetBinding lib = getBinding();
        GgufMetadata metadata = validateAndReadMetadata(gguf);
        if (!metadata.isAsr() && !metadata.isVadOnly() && !metadata.isBundle()) {
            throw new ParakeetException(
                    "Unsupported GGUF model architecture '"
                            + metadata.architecture()
                            + "' in "
                            + gguf);
        }
        MemorySegment ctx = lib.parakeet_capi_load(gguf.toAbsolutePath().toString());
        if (ctx == null || ctx.equals(MemorySegment.NULL) || ctx.address() == 0) {
            throw new ParakeetException(
                    "Failed to load model from " + gguf + ": " + lib.parakeet_capi_load_error());
        }
        return new ParakeetModel(lib, ctx);
    }

    /**
     * Loads a specific component from a bundle GGUF file.
     *
     * @param bundle Path to bundle .gguf file.
     * @param component Component name (e.g., <code>asr</code>, <code>vad</code>).
     * @return Loaded {@link ParakeetModel}.
     * @throws ParakeetException if loading fails, file does not exist, or file is not a GGUF
     *     bundle.
     * @throws IllegalStateException if the native library is not loaded.
     */
    public static ParakeetModel loadModel(Path bundle, String component) {
        ParakeetBinding lib = getBinding();
        Objects.requireNonNull(component, "component cannot be null");
        GgufMetadata metadata = validateAndReadMetadata(bundle);
        if (!metadata.isBundle()) {
            throw new ParakeetException(
                    "Model file is not a GGUF bundle: "
                            + bundle
                            + " (architecture: "
                            + metadata.architecture()
                            + ")");
        }
        MemorySegment ctx =
                lib.parakeet_capi_load_component(bundle.toAbsolutePath().toString(), component);
        if (ctx == null || ctx.equals(MemorySegment.NULL) || ctx.address() == 0) {
            throw new ParakeetException(
                    "Failed to load component '"
                            + component
                            + "' from bundle "
                            + bundle
                            + ": "
                            + lib.parakeet_capi_load_error());
        }
        return new ParakeetModel(lib, ctx);
    }

    /**
     * Inspects the components of a bundle GGUF file.
     *
     * @param bundle Path to bundle .gguf file.
     * @return List of {@link BundleComponent} metadata descriptors.
     * @throws ParakeetException if inspection fails, file does not exist, or file is not a bundle.
     * @throws IllegalStateException if the native library is not loaded.
     */
    public static List<BundleComponent> bundleComponents(Path bundle) {
        ParakeetBinding lib = getBinding();
        GgufMetadata metadata = validateAndReadMetadata(bundle);
        if (!metadata.isBundle()) {
            throw new ParakeetException(
                    "Model file is not a GGUF bundle: "
                            + bundle
                            + " (architecture: "
                            + metadata.architecture()
                            + ")");
        }
        String json = lib.parakeet_capi_bundle_components_json(bundle.toAbsolutePath().toString());
        if (json == null) {
            throw new ParakeetException(
                    "Failed to inspect bundle components for "
                            + bundle
                            + ": "
                            + lib.parakeet_capi_load_error());
        }
        List<BundleComponent> list =
                Json.GSON.fromJson(json, new TypeToken<List<BundleComponent>>() {}.getType());
        return list != null ? list : List.of();
    }

    /**
     * Sets or resets the {@link ParakeetBinding} instance.
     *
     * @param binding the binding instance to set, or {@code null} to reset
     * @throws LinkageError if the native library cannot be dynamically linked or ABI version
     *     mismatch occurs
     */
    static void setInstance(ParakeetBinding binding) {
        if (binding != null) {
            NativeLibraryLoader.validateAbiVersion(binding, "custom binding");
            synchronized (Parakeet.class) {
                instance = binding;
                backend = NativeLibraryLoader.CUSTOM_BACKEND;
                libraryLoaded = true;
            }
        } else {
            synchronized (Parakeet.class) {
                instance = null;
                backend = null;
                libraryLoaded = false;
            }
        }
    }

    private static void assertLibraryLoaded() throws IllegalStateException {
        if (!libraryLoaded) {
            throw new IllegalStateException(
                    "Native library is not loaded. Call Parakeet.loadLibrary() first.");
        }
    }

    private static ParakeetBinding getBinding() {
        assertLibraryLoaded();
        return instance;
    }

    private static void validateModelPath(Path path) {
        Objects.requireNonNull(path, "model path cannot be null");
        if (!Files.exists(path) || Files.isDirectory(path)) {
            throw new ParakeetException(
                    "Model file does not exist: " + path,
                    new FileNotFoundException("Model file does not exist: " + path));
        }
    }

    private static GgufMetadata validateAndReadMetadata(Path path) {
        validateModelPath(path);
        try {
            return METADATA_READER.read(path);
        } catch (IOException e) {
            throw new ParakeetException(
                    "Failed to read GGUF metadata from " + path + ": " + e.getMessage(), e);
        }
    }
}

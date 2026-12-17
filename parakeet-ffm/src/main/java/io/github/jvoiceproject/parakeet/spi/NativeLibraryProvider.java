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
package io.github.jvoiceproject.parakeet.spi;

import java.io.IOException;
import java.io.InputStream;
import java.util.Set;

/**
 * Service provider interface for add-on artifacts that bundle a variant of the native parakeet
 * library, e.g. one built with a GPU backend.
 *
 * <p>Providers are discovered with {@link java.util.ServiceLoader}. On the module path, declare the
 * implementation with {@code provides io.github.jvoiceproject.parakeet.spi.NativeLibraryProvider
 * with ...}; on the class path, list it in {@code
 * META-INF/services/io.github.jvoiceproject.parakeet.spi.NativeLibraryProvider}.
 *
 * <p>Unless a backend is forced with {@code -Dparakeet.backend=<name>}, the loader tries all
 * providers that bundle a library for the current platform in descending {@link #priority()} order,
 * and falls back to the next one (finally the CPU library bundled with parakeet-ffm) if a library
 * cannot be linked, e.g. because a system dependency such as the Vulkan loader is missing.
 *
 * @author Florian Hotze - Initial contribution
 */
public interface NativeLibraryProvider {

    /**
     * Returns the name of the backend the bundled library is built for, e.g. {@code vulkan}.
     *
     * <p>The name is matched case-insensitively against the {@code parakeet.backend} system
     * property.
     *
     * @return the backend name, never {@code null}
     */
    String backend();

    /**
     * Returns the priority of this provider. Providers with a higher priority are tried first. The
     * CPU library bundled with parakeet-ffm has priority {@code 0}.
     *
     * @return the priority
     */
    int priority();

    /**
     * Opens the native library bundled for the given platform.
     *
     * @param platform the platform identifier, {@code <os>-<arch>} such as {@code linux-x86-64},
     *     {@code linux-aarch64}, {@code macos-aarch64} or {@code windows-x86-64}
     * @param libraryFileName the platform-specific library file name, e.g. {@code libparakeet.so}
     * @return a stream of the library file, or {@code null} if this provider bundles no library for
     *     the given platform
     * @throws IOException if the library cannot be opened
     */
    InputStream openLibrary(String platform, String libraryFileName) throws IOException;

    /**
     * Returns the CPU features the library bundled for the given platform requires.
     *
     * <p>Only called if {@link #openLibrary(String, String)} returned a library for the platform.
     *
     * <p>The loader checks them before linking the library and skips this provider if the CPU lacks
     * one of them, as executing an unsupported instruction would terminate the JVM. Features that
     * cannot be detected are assumed to be present. The check does not apply to a library given
     * with {@code -Dparakeet.library.path}.
     *
     * <p>Libraries built with parakeet-ffm's native build come with a {@link
     * NativeLibraryManifest#FILE_NAME} file declaring their requirements; implementations should
     * read it with {@link NativeLibraryManifest#requiredCpuFeatures(InputStream)}.
     *
     * @param platform the platform identifier, see {@link #openLibrary(String, String)}
     * @return the required CPU features, never {@code null}; empty by default
     * @throws java.io.UncheckedIOException if the requirements cannot be read
     * @throws IllegalArgumentException if the requirements are invalid
     */
    default Set<CpuFeature> requiredCpuFeatures(String platform) {
        return Set.of();
    }
}

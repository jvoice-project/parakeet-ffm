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
package io.github.jvoiceproject.parakeet.vulkan;

import io.github.jvoiceproject.parakeet.spi.CpuFeature;
import io.github.jvoiceproject.parakeet.spi.NativeLibraryManifest;
import io.github.jvoiceproject.parakeet.spi.NativeLibraryProvider;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Set;

/**
 * Provides the native parakeet library built with the ggml Vulkan backend.
 *
 * <p>The library requires the Vulkan loader ({@code libvulkan.so.1}) at runtime; if it is missing,
 * parakeet-ffm falls back to its bundled CPU library.
 *
 * @author Florian Hotze - Initial contribution
 */
public final class VulkanLibraryProvider implements NativeLibraryProvider {

    /** The backend name, usable with {@code -Dparakeet.backend=vulkan}. */
    public static final String BACKEND = "vulkan";

    /** Creates a new provider; called by {@link java.util.ServiceLoader}. */
    public VulkanLibraryProvider() {}

    @Override
    public String backend() {
        return BACKEND;
    }

    @Override
    public int priority() {
        return 100;
    }

    @Override
    public InputStream openLibrary(String platform, String libraryFileName) {
        return openResource(platform, libraryFileName);
    }

    private static InputStream openResource(String platform, String fileName) {
        return VulkanLibraryProvider.class.getResourceAsStream(
                "native/" + platform + "/" + fileName);
    }

    /**
     * {@inheritDoc}
     *
     * <p>Read from the {@value NativeLibraryManifest#FILE_NAME} file next to the library.
     */
    @Override
    public Set<CpuFeature> requiredCpuFeatures(String platform) {
        try (InputStream manifest = openResource(platform, NativeLibraryManifest.FILE_NAME)) {
            return NativeLibraryManifest.requiredCpuFeatures(manifest, platform);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public String toString() {
        return "parakeet-ffm-vulkan";
    }
}

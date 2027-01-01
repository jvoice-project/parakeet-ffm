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

import io.github.jvoiceproject.parakeet.Parakeet;
import io.github.jvoiceproject.parakeet.ParakeetModel;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration tests verifying that parakeet-ffm loads and uses the Vulkan library bundled by this
 * add-on.
 *
 * <p>Skipped on platforms this add-on bundles no library for. Requires the Vulkan loader ({@code
 * libvulkan.so.1}); a GPU is not required, as ggml falls back to its CPU backend.
 *
 * @author Florian Hotze - Initial contribution
 */
@Tag("integration")
class VulkanLibraryProviderTest {

    @BeforeAll
    static void requireBundledLibrary() throws IOException {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        assumeTrue(os.contains("linux"), "parakeet-ffm-vulkan only bundles Linux libraries");
        assumeTrue(
                System.getProperty("parakeet.library.path") == null,
                "A custom native library is used instead of the bundled ones");
        String platform =
                "linux-" + (arch.equals("aarch64") || arch.equals("arm64") ? "aarch64" : "x86-64");
        try (InputStream is = new VulkanLibraryProvider().openLibrary(platform, "libparakeet.so")) {
            assumeTrue(is != null, "No Vulkan library bundled for " + platform);
        }
        Parakeet.loadLibrary();
    }

    @Test
    void loadsVulkanLibrary() {
        assertEquals(VulkanLibraryProvider.BACKEND, Parakeet.nativeBackend());
    }

    @Test
    void transcribes() {
        String model = System.getenv("PARAKEET_MODEL");
        String audio = System.getenv("TEST_AUDIO");
        String expectedText = System.getenv("EXPECTED_TEXT");
        assertNotNull(model, "PARAKEET_MODEL environment variable must be set");
        assertNotNull(audio, "TEST_AUDIO environment variable must be set");
        assertNotNull(expectedText, "EXPECTED_TEXT environment variable must be set");
        assertTrue(Files.exists(Path.of(model)), "Model file must exist at " + model);

        try (ParakeetModel asr = Parakeet.loadModel(Path.of(model))) {
            assertEquals(expectedText, asr.transcribe(Path.of(audio)).text());
        }
    }
}

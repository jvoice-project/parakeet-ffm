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
package io.github.jvoiceproject.parakeet.cpu.baseline;

import io.github.jvoiceproject.parakeet.Parakeet;
import io.github.jvoiceproject.parakeet.ParakeetModel;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration tests verifying that the baseline library bundled by this add-on works.
 *
 * <p>On CPUs with AVX2, parakeet-ffm prefers its own bundled library, so by default the baseline
 * library is extracted and loaded through {@code -Dparakeet.library.path}. With {@code -D}{@value
 * #AUTO_PROPERTY}{@code =true}, the library is loaded automatically instead; use this on a CPU
 * without AVX2 (e.g. emulated with {@code qemu-x86_64 -cpu Nehalem}) to test that parakeet-ffm
 * falls back to this add-on.
 *
 * <p>Skipped on platforms this add-on bundles no library for.
 *
 * @author Florian Hotze - Initial contribution
 */
@Tag("integration")
class BaselineCpuLibraryIntegrationTest {

    /** System property to load the library automatically, see the class description. */
    static final String AUTO_PROPERTY = "parakeet.test.baseline.auto";

    private static final String LIBRARY_PATH_PROPERTY = "parakeet.library.path";

    private static boolean auto;

    @BeforeAll
    static void loadBaselineLibrary() throws IOException {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        boolean windows = os.contains("win");
        assumeTrue(
                (os.contains("linux") || windows)
                        && (arch.equals("amd64") || arch.equals("x86_64")),
                "parakeet-ffm-cpu-baseline only bundles Linux and Windows x86-64 libraries");
        assumeTrue(
                System.getProperty(LIBRARY_PATH_PROPERTY) == null,
                "A custom native library is used instead of the bundled ones");
        String platform = (windows ? "windows" : "linux") + "-x86-64";
        String libraryFileName = windows ? "parakeet.dll" : "libparakeet.so";
        auto = Boolean.getBoolean(AUTO_PROPERTY);
        assertFalse(Parakeet.isLibraryLoaded(), "The native library must not be loaded yet");

        try (InputStream library =
                new BaselineCpuLibraryProvider().openLibrary(platform, libraryFileName)) {
            assumeTrue(library != null, "No baseline library bundled for " + platform);
            if (!auto) {
                Path extracted =
                        Files.createTempFile("parakeet-baseline-", windows ? ".dll" : ".so");
                extracted.toFile().deleteOnExit();
                Files.copy(library, extracted, StandardCopyOption.REPLACE_EXISTING);
                System.setProperty(LIBRARY_PATH_PROPERTY, extracted.toString());
            }
        }
        try {
            Parakeet.loadLibrary();
        } finally {
            if (!auto) {
                System.clearProperty(LIBRARY_PATH_PROPERTY);
            }
        }
    }

    @Test
    void loadsBaselineLibrary() {
        assertEquals(
                auto ? BaselineCpuLibraryProvider.BACKEND : "custom", Parakeet.nativeBackend());
        assertEquals(Parakeet.EXPECTED_ABI_VERSION, Parakeet.abiVersion());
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

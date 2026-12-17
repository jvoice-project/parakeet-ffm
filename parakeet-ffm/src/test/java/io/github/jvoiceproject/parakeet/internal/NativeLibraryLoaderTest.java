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
package io.github.jvoiceproject.parakeet.internal;

import io.github.jvoiceproject.parakeet.FakeParakeetBinding;
import io.github.jvoiceproject.parakeet.spi.CpuFeature;
import io.github.jvoiceproject.parakeet.spi.NativeLibraryProvider;

import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link NativeLibraryLoader} ABI version validation, loading, and configuration.
 *
 * @author Florian Hotze - Initial contribution
 */
public class NativeLibraryLoaderTest {

    private FakeParakeetBinding fake;

    @BeforeEach
    void setUp() {
        fake = new FakeParakeetBinding();
    }

    @Test
    void validateAbiVersionSucceedsWithExpectedVersion() {
        fake.abiVersion = 10;
        assertDoesNotThrow(() -> NativeLibraryLoader.validateAbiVersion(fake, "test-lib"));
    }

    @Test
    void validateAbiVersionFailsWithOutdatedVersion() {
        fake.abiVersion = 9;
        LinkageError ex =
                assertThrows(
                        LinkageError.class,
                        () ->
                                NativeLibraryLoader.validateAbiVersion(
                                        fake, "/path/to/libparakeet.so"));
        assertTrue(
                ex.getMessage().contains("Incompatible parakeet native library ABI version"),
                "Message should state incompatibility: " + ex.getMessage());
        assertTrue(
                ex.getMessage().contains("expected 10, got 9"),
                "Message should specify expected and actual version: " + ex.getMessage());
        assertTrue(
                ex.getMessage().contains("/path/to/libparakeet.so"),
                "Message should specify the library source: " + ex.getMessage());
    }

    @Test
    void validateAbiVersionFailsWithNewerVersion() {
        fake.abiVersion = 11;
        LinkageError ex =
                assertThrows(
                        LinkageError.class,
                        () -> NativeLibraryLoader.validateAbiVersion(fake, "custom.so"));
        assertTrue(ex.getMessage().contains("expected 10, got 11"));
    }

    @Test
    void validateAbiVersionFailsWhenQueryThrows() {
        ParakeetBinding failingBinding =
                new FakeParakeetBinding() {
                    @Override
                    public int parakeet_capi_abi_version() {
                        throw new RuntimeException("Crash reading symbol");
                    }
                };

        LinkageError ex =
                assertThrows(
                        LinkageError.class,
                        () -> NativeLibraryLoader.validateAbiVersion(failingBinding, "corrupt.so"));
        assertTrue(ex.getMessage().contains("Failed to query parakeet ABI version"));
    }

    @Test
    void loadSucceedsWithBundledLibrary() throws IOException {
        NativeLibraryLoader.LoadedLibrary library = NativeLibraryLoader.load();
        assertNotNull(library.binding());
        assertEquals(
                ParakeetBinding.EXPECTED_ABI_VERSION,
                library.binding().parakeet_capi_abi_version());
        String expectedBackend =
                System.getProperty(NativeLibraryLoader.LIBRARY_PATH_PROPERTY) != null
                        ? NativeLibraryLoader.CUSTOM_BACKEND
                        : "cpu";
        assertEquals(expectedBackend, library.backend());
    }

    @Test
    void loadFallsBackToBundledLibraryWhenPreferredLibraryFailsToLink() throws IOException {
        NativeLibraryLoader.LoadedLibrary library =
                NativeLibraryLoader.load(
                        List.of(new BundledLibraryProvider(), new CorruptLibraryProvider()),
                        NativeLibraryLoader.AUTO_BACKEND,
                        () -> UNKNOWN_CPU);
        assertEquals("cpu", library.backend());
    }

    @Test
    void loadPrefersProviderWithHigherPriority() throws IOException {
        EmptyProvider preferred = new EmptyProvider();
        NativeLibraryLoader.load(
                List.of(new BundledLibraryProvider(), preferred),
                NativeLibraryLoader.AUTO_BACKEND,
                () -> UNKNOWN_CPU);
        assertTrue(preferred.opened, "Provider with higher priority should be tried first");
    }

    @Test
    void loadRethrowsLinkFailureWhenNoFallbackIsAvailable() {
        LinkageError ex =
                assertThrows(
                        LinkageError.class,
                        () ->
                                NativeLibraryLoader.load(
                                        List.of(new CorruptLibraryProvider()),
                                        NativeLibraryLoader.AUTO_BACKEND,
                                        () -> UNKNOWN_CPU));
        assertTrue(ex.getMessage().contains("Failed to link native parakeet library"));
    }

    @Test
    void loadSkipsProviderWithoutLibraryForPlatform() throws IOException {
        NativeLibraryLoader.LoadedLibrary library =
                NativeLibraryLoader.load(
                        List.of(new EmptyProvider(), new BundledLibraryProvider()),
                        NativeLibraryLoader.AUTO_BACKEND,
                        () -> UNKNOWN_CPU);
        assertEquals("cpu", library.backend());
    }

    @Test
    void loadDoesNotFallBackWhenBackendIsForced() {
        LinkageError ex =
                assertThrows(
                        LinkageError.class,
                        () ->
                                NativeLibraryLoader.load(
                                        List.of(
                                                new BundledLibraryProvider(),
                                                new CorruptLibraryProvider()),
                                        "corrupt",
                                        () -> UNKNOWN_CPU));
        assertTrue(ex.getMessage().contains("Failed to link native parakeet library"));
    }

    @Test
    void loadLoadsForcedBackend() throws IOException {
        NativeLibraryLoader.LoadedLibrary library =
                NativeLibraryLoader.load(
                        List.of(new BundledLibraryProvider(), new CorruptLibraryProvider()),
                        "cpu",
                        () -> UNKNOWN_CPU);
        assertEquals("cpu", library.backend());
    }

    @Test
    void loadFailsWhenForcedBackendIsNotAvailable() {
        IOException ex =
                assertThrows(
                        IOException.class,
                        () ->
                                NativeLibraryLoader.load(
                                        List.of(new BundledLibraryProvider()),
                                        "vulkan",
                                        () -> UNKNOWN_CPU));
        assertTrue(ex.getMessage().contains("no provider for it is available"));
        assertTrue(ex.getMessage().contains("parakeet-ffm-vulkan"));
    }

    @Test
    void loadFailsWhenForcedBackendHasNoLibraryForPlatform() {
        FileNotFoundException ex =
                assertThrows(
                        FileNotFoundException.class,
                        () ->
                                NativeLibraryLoader.load(
                                        List.of(new BundledLibraryProvider(), new EmptyProvider()),
                                        "empty",
                                        () -> UNKNOWN_CPU));
        assertTrue(ex.getMessage().contains("bundles no native library for"));
    }

    @Test
    void loadFailsWithUnsupportedOperationExceptionOnUnsupportedOs() {
        String originalOs = System.getProperty("os.name");
        try {
            System.setProperty("os.name", "Solaris");
            UnsupportedOperationException ex =
                    assertThrows(UnsupportedOperationException.class, NativeLibraryLoader::load);
            assertTrue(ex.getMessage().contains("Unsupported operating system: solaris"));
        } finally {
            System.setProperty("os.name", originalOs);
        }
    }

    @Test
    void loadFailsWithUnsupportedOperationExceptionOnUnsupportedArch() {
        String originalArch = System.getProperty("os.arch");
        try {
            System.setProperty("os.arch", "mips");
            UnsupportedOperationException ex =
                    assertThrows(UnsupportedOperationException.class, NativeLibraryLoader::load);
            assertTrue(ex.getMessage().contains("Unsupported architecture: mips"));
        } finally {
            System.setProperty("os.arch", originalArch);
        }
    }

    @Test
    void loadFailsWithFileNotFoundExceptionWhenNoLibraryIsBundled() {
        FileNotFoundException ex =
                assertThrows(
                        FileNotFoundException.class,
                        () ->
                                NativeLibraryLoader.load(
                                        List.of(new EmptyProvider()),
                                        NativeLibraryLoader.AUTO_BACKEND,
                                        () -> UNKNOWN_CPU));
        assertTrue(ex.getMessage().contains("Bundled native library not found on classpath"));
        assertTrue(
                ex.getMessage()
                        .contains(
                                "/io/github/jvoiceproject/parakeet/native/"
                                        + NativeLibraryLoader.getPlatform()
                                        + "/"
                                        + NativeLibraryLoader.getLibraryFileName()));
    }

    @Test
    void loadFailsWithUnsatisfiedLinkErrorOnCorruptLibrary() throws IOException {
        Path tempFile = Files.createTempFile("corrupt-lib", ".so");
        Files.writeString(tempFile, "not a valid shared library");
        String originalProp = System.getProperty("parakeet.library.path");
        try {
            System.setProperty("parakeet.library.path", tempFile.toAbsolutePath().toString());
            LinkageError ex = assertThrows(LinkageError.class, NativeLibraryLoader::load);
            assertTrue(ex.getMessage().contains("Failed to link native parakeet library"));
        } finally {
            if (originalProp != null) {
                System.setProperty("parakeet.library.path", originalProp);
            } else {
                System.clearProperty("parakeet.library.path");
            }
            Files.deleteIfExists(tempFile);
        }
    }

    @Test
    void loadSkipsProviderRequiringMissingCpuFeatures() throws IOException {
        RequiringCorruptProvider unsupported = new RequiringCorruptProvider();
        NativeLibraryLoader.LoadedLibrary library =
                NativeLibraryLoader.load(
                        List.of(unsupported, new UnrestrictedBundledProvider()),
                        NativeLibraryLoader.AUTO_BACKEND,
                        () -> NO_AVX2);
        assertEquals("cpu", library.backend());
        assertFalse(unsupported.read, "Library for an unsupported CPU must not be extracted");
    }

    @Test
    void loadDoesNotSkipProviderIfCpuFeaturesAreUnknown() {
        RequiringCorruptProvider provider = new RequiringCorruptProvider();
        assertThrows(
                LinkageError.class,
                () ->
                        NativeLibraryLoader.load(
                                List.of(provider),
                                NativeLibraryLoader.AUTO_BACKEND,
                                () -> UNKNOWN_CPU));
        assertTrue(provider.read);
    }

    @Test
    void loadDoesNotAskProviderWithoutLibraryForCpuRequirements() throws IOException {
        NativeLibraryLoader.LoadedLibrary library =
                NativeLibraryLoader.load(
                        List.of(new NoLibraryProvider(), new UnrestrictedBundledProvider()),
                        NativeLibraryLoader.AUTO_BACKEND,
                        () -> NO_AVX2);
        assertEquals("cpu", library.backend());
    }

    @Test
    void loadDoesNotDetectCpuFeaturesIfNotRequired() throws IOException {
        NativeLibraryLoader.load(
                List.of(new UnrestrictedBundledProvider()),
                NativeLibraryLoader.AUTO_BACKEND,
                () -> {
                    throw new AssertionError("CPU features must not be detected");
                });
    }

    @Test
    void loadFailsWithClearMessageWhenNoProviderSupportsCpu() {
        UnsupportedOperationException ex =
                assertThrows(
                        UnsupportedOperationException.class,
                        () ->
                                NativeLibraryLoader.load(
                                        List.of(
                                                new RequiringCorruptProvider(),
                                                new NoLibraryProvider()),
                                        NativeLibraryLoader.AUTO_BACKEND,
                                        () -> NO_AVX2));
        String platform = NativeLibraryLoader.getPlatform();
        assertTrue(ex.getMessage().contains(platform), ex.getMessage());
        assertTrue(ex.getMessage().contains("AVX2, FMA, F16C and BMI2"), ex.getMessage());
        assertTrue(ex.getMessage().contains("Detected: AVX2=no"), ex.getMessage());
        assertTrue(ex.getMessage().contains("-Dparakeet.library.path"), ex.getMessage());
        if (platform.endsWith("-x86-64")) {
            assertTrue(ex.getMessage().contains("Haswell"), ex.getMessage());
        }
    }

    @Test
    void loadFailsWhenForcedBackendDoesNotSupportCpu() {
        assertThrows(
                UnsupportedOperationException.class,
                () ->
                        NativeLibraryLoader.load(
                                List.of(
                                        new UnrestrictedBundledProvider(),
                                        new RequiringCorruptProvider()),
                                "corrupt",
                                () -> NO_AVX2));
    }

    @Test
    void loadLoadsLibraryFromCustomPath() throws IOException {
        Path tempFile = Files.createTempFile("custom-lib", ".so");
        try (InputStream is =
                new BundledLibraryProvider()
                        .openLibrary(
                                NativeLibraryLoader.getPlatform(),
                                NativeLibraryLoader.getLibraryFileName())) {
            assumeTrue(is != null, "No bundled library to use as custom library");
            Files.copy(is, tempFile, StandardCopyOption.REPLACE_EXISTING);
        }
        String originalProp = System.getProperty(NativeLibraryLoader.LIBRARY_PATH_PROPERTY);
        try {
            System.setProperty(
                    NativeLibraryLoader.LIBRARY_PATH_PROPERTY,
                    tempFile.toAbsolutePath().toString());
            NativeLibraryLoader.LoadedLibrary library = NativeLibraryLoader.load();
            assertEquals(NativeLibraryLoader.CUSTOM_BACKEND, library.backend());
        } finally {
            if (originalProp != null) {
                System.setProperty(NativeLibraryLoader.LIBRARY_PATH_PROPERTY, originalProp);
            } else {
                System.clearProperty(NativeLibraryLoader.LIBRARY_PATH_PROPERTY);
            }
            tempFile.toFile().deleteOnExit();
        }
    }

    @Test
    void loadSkipsProviderWithInvalidCpuRequirements() throws IOException {
        NativeLibraryLoader.LoadedLibrary library =
                NativeLibraryLoader.load(
                        List.of(new InvalidManifestProvider(), new UnrestrictedBundledProvider()),
                        NativeLibraryLoader.AUTO_BACKEND,
                        () -> NO_AVX2);
        assertEquals("cpu", library.backend());
    }

    @Test
    void loadFailsWhenForcedBackendHasInvalidCpuRequirements() {
        IOException ex =
                assertThrows(
                        IOException.class,
                        () ->
                                NativeLibraryLoader.load(
                                        List.of(new InvalidManifestProvider()),
                                        "invalid",
                                        () -> NO_AVX2));
        assertTrue(ex.getMessage().contains("Cannot read the CPU feature requirements"));
    }

    @Test
    void bundledLibraryDeclaresValidCpuRequirements() throws IOException {
        String platform = NativeLibraryLoader.getPlatform();
        BundledLibraryProvider provider = new BundledLibraryProvider();
        try (InputStream is =
                provider.openLibrary(platform, NativeLibraryLoader.getLibraryFileName())) {
            assumeTrue(is != null, "No library bundled for " + platform);
        }
        // Throws if parakeet.properties is missing or CMake declared a feature unknown to Java
        Set<CpuFeature> required = provider.requiredCpuFeatures(platform);
        if (platform.endsWith("-x86-64")) {
            assertEquals(EnumSet.allOf(CpuFeature.class), required);
        } else {
            assertTrue(required.isEmpty(), required.toString());
        }
    }

    /** Provides a library that cannot be linked, preferred over the bundled library. */
    private static final class CorruptLibraryProvider implements NativeLibraryProvider {
        @Override
        public String backend() {
            return "corrupt";
        }

        @Override
        public int priority() {
            return 100;
        }

        @Override
        public InputStream openLibrary(String platform, String libraryFileName) {
            return new ByteArrayInputStream(
                    "not a valid shared library".getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Provides no library for any platform, preferred over the bundled library. */
    private static final class EmptyProvider implements NativeLibraryProvider {
        boolean opened;

        @Override
        public String backend() {
            return "empty";
        }

        @Override
        public int priority() {
            return 100;
        }

        @Override
        public InputStream openLibrary(String platform, String libraryFileName) {
            opened = true;
            return null;
        }
    }

    /** Detection result without any known CPU features; no provider is skipped. */
    private static final CpuFeatures.Detection UNKNOWN_CPU =
            new CpuFeatures.Detection(Map.of(), "test");

    /** Detection result of a CPU without AVX2, FMA and BMI2. */
    private static final CpuFeatures.Detection NO_AVX2 =
            new CpuFeatures.Detection(
                    Map.of(
                            CpuFeature.AVX2, false,
                            CpuFeature.FMA, false,
                            CpuFeature.F16C, true,
                            CpuFeature.BMI2, false),
                    "test");

    /**
     * Provides a library that cannot be linked and requires AVX2 on every platform, preferred over
     * the bundled library.
     */
    private static final class RequiringCorruptProvider implements NativeLibraryProvider {
        /** Whether the library stream was read, i.e. the library was extracted. */
        boolean read;

        @Override
        public String backend() {
            return "corrupt";
        }

        @Override
        public int priority() {
            return 100;
        }

        @Override
        public InputStream openLibrary(String platform, String libraryFileName) {
            InputStream bytes =
                    new ByteArrayInputStream(
                            "not a valid shared library".getBytes(StandardCharsets.UTF_8));
            return new InputStream() {
                @Override
                public int read() throws IOException {
                    read = true;
                    return bytes.read();
                }
            };
        }

        @Override
        public Set<CpuFeature> requiredCpuFeatures(String platform) {
            return EnumSet.allOf(CpuFeature.class);
        }
    }

    /** Provides no library; must not be asked for CPU requirements. */
    private static final class NoLibraryProvider implements NativeLibraryProvider {
        @Override
        public String backend() {
            return "none";
        }

        @Override
        public int priority() {
            return 50;
        }

        @Override
        public InputStream openLibrary(String platform, String libraryFileName) {
            return null;
        }

        @Override
        public Set<CpuFeature> requiredCpuFeatures(String platform) {
            throw new AssertionError("CPU requirements of a provider without library requested");
        }
    }

    /** Provides the bundled library without requiring any CPU features. */
    private static final class UnrestrictedBundledProvider implements NativeLibraryProvider {
        private final BundledLibraryProvider delegate = new BundledLibraryProvider();

        @Override
        public String backend() {
            return delegate.backend();
        }

        @Override
        public int priority() {
            return delegate.priority();
        }

        @Override
        public InputStream openLibrary(String platform, String libraryFileName) {
            return delegate.openLibrary(platform, libraryFileName);
        }
    }

    /** Provides a library whose CPU requirements cannot be read. */
    private static final class InvalidManifestProvider implements NativeLibraryProvider {
        @Override
        public String backend() {
            return "invalid";
        }

        @Override
        public int priority() {
            return 100;
        }

        @Override
        public InputStream openLibrary(String platform, String libraryFileName) {
            return new ByteArrayInputStream(
                    "not a valid shared library".getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public Set<CpuFeature> requiredCpuFeatures(String platform) {
            throw new IllegalArgumentException(
                    "Unknown CPU feature 'avx512f' in parakeet.properties");
        }
    }
}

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

import io.github.jvoiceproject.parakeet.spi.CpuFeature;
import io.github.jvoiceproject.parakeet.spi.NativeLibraryProvider;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.SymbolLookup;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Loads and provides the native {@link ParakeetBinding} instance using Java FFM.
 *
 * <p>The library is resolved in the following order:
 *
 * <ol>
 *   <li>The file or directory given by the {@value #LIBRARY_PATH_PROPERTY} system property.
 *   <li>The libraries bundled by {@link NativeLibraryProvider}s (add-on artifacts such as
 *       parakeet-ffm-vulkan) and the CPU library bundled with parakeet-ffm, in descending priority.
 *       If a library fails to link, the next one is tried, unless a backend has been forced with
 *       the {@value #BACKEND_PROPERTY} system property. Providers whose library requires CPU
 *       features the CPU is known to lack (see {@link NativeLibraryProvider#requiredCpuFeatures})
 *       are skipped before linking, as executing an unsupported instruction would crash the JVM.
 * </ol>
 *
 * @author Florian Hotze - Initial contribution
 */
public final class NativeLibraryLoader {
    /** System property pointing to a custom native library file or its directory. */
    public static final String LIBRARY_PATH_PROPERTY = "parakeet.library.path";

    /** System property forcing a specific backend, e.g. {@code cpu} or {@code vulkan}. */
    public static final String BACKEND_PROPERTY = "parakeet.backend";

    /** Value of {@value #BACKEND_PROPERTY} selecting the best available backend (default). */
    public static final String AUTO_BACKEND = "auto";

    /** Backend name reported for a library loaded from {@value #LIBRARY_PATH_PROPERTY}. */
    public static final String CUSTOM_BACKEND = "custom";

    private static final System.Logger LOGGER =
            System.getLogger(NativeLibraryLoader.class.getName());

    /**
     * A loaded native library.
     *
     * @param binding the binding to the loaded library
     * @param backend the backend name of the loaded library, e.g. {@code cpu} or {@code vulkan}
     * @param path the path the library was loaded from
     */
    public record LoadedLibrary(ParakeetBinding binding, String backend, Path path) {}

    private NativeLibraryLoader() {}

    /**
     * Load the native library.
     *
     * @return the loaded native library
     * @throws IOException if the library cannot be located or extracted
     * @throws UnsupportedOperationException if the operating system, architecture or CPU is not
     *     supported
     * @throws LinkageError if the library cannot be loaded (linked) correctly
     */
    public static LoadedLibrary load()
            throws IOException, UnsupportedOperationException, LinkageError {
        return load(CpuFeatures::detected);
    }

    /**
     * Load the native library.
     *
     * @param cpuFeatures supplies the detected CPU features
     * @return the loaded native library
     * @throws IOException if the library cannot be located or extracted
     * @throws UnsupportedOperationException if the operating system, architecture or CPU is not
     *     supported
     * @throws LinkageError if the library cannot be loaded (linked) correctly
     */
    static LoadedLibrary load(Supplier<CpuFeatures.Detection> cpuFeatures)
            throws IOException, UnsupportedOperationException, LinkageError {
        // A custom library may be a build for older CPUs, so the CPU features are not checked.
        Path customPath = locateCustomLibrary();
        if (customPath != null) {
            return new LoadedLibrary(link(customPath), CUSTOM_BACKEND, customPath);
        }
        String backend =
                System.getProperty(BACKEND_PROPERTY, AUTO_BACKEND).trim().toLowerCase(Locale.ROOT);
        return load(discoverProviders(), backend.isEmpty() ? AUTO_BACKEND : backend, cpuFeatures);
    }

    /**
     * Loads the native library from the given providers.
     *
     * @param providers the available providers
     * @param backend the requested backend name (lower case), or {@value #AUTO_BACKEND}
     * @return the loaded native library
     * @throws IOException if no library can be located or extracted
     * @throws UnsupportedOperationException if the operating system, architecture or CPU is not
     *     supported
     * @throws LinkageError if no library can be loaded (linked) correctly
     */
    static LoadedLibrary load(List<NativeLibraryProvider> providers, String backend)
            throws IOException, UnsupportedOperationException, LinkageError {
        return load(providers, backend, CpuFeatures::detected);
    }

    /**
     * Loads the native library from the given providers.
     *
     * @param providers the available providers
     * @param backend the requested backend name (lower case), or {@value #AUTO_BACKEND}
     * @param cpuFeatures supplies the detected CPU features; only called if a provider requires CPU
     *     features
     * @return the loaded native library
     * @throws IOException if no library can be located or extracted
     * @throws UnsupportedOperationException if the operating system, architecture or CPU is not
     *     supported
     * @throws LinkageError if no library can be loaded (linked) correctly
     */
    static LoadedLibrary load(
            List<NativeLibraryProvider> providers,
            String backend,
            Supplier<CpuFeatures.Detection> cpuFeatures)
            throws IOException, UnsupportedOperationException, LinkageError {
        String platform = getPlatform();
        String libraryFileName = getLibraryFileName();
        boolean auto = AUTO_BACKEND.equals(backend);

        List<NativeLibraryProvider> matching =
                providers.stream()
                        .filter(p -> auto || p.backend().equalsIgnoreCase(backend))
                        .sorted(Comparator.comparingInt(NativeLibraryProvider::priority).reversed())
                        .toList();
        if (matching.isEmpty()) {
            throw new IOException(
                    "Native backend '"
                            + backend
                            + "' was requested with -D"
                            + BACKEND_PROPERTY
                            + ", but no provider for it is available (available: "
                            + backendNames(providers)
                            + "). Add the parakeet-ffm-"
                            + backend
                            + " artifact to the class or module path.");
        }

        // Check the CPU features before linking: an unsupported instruction kills the JVM (SIGILL).
        List<NativeLibraryProvider> candidates = new ArrayList<>();
        Set<CpuFeature> unsupportedRequirements = EnumSet.noneOf(CpuFeature.class);
        CpuFeatures.Detection detection = null;
        Throwable failure = null;
        for (NativeLibraryProvider provider : matching) {
            Set<CpuFeature> required;
            try {
                required = provider.requiredCpuFeatures(platform);
            } catch (RuntimeException e) {
                IOException ioe =
                        new IOException(
                                "Cannot read the CPU feature requirements of "
                                        + provider
                                        + ": "
                                        + e.getMessage(),
                                e);
                if (!auto) {
                    throw ioe;
                }
                LOGGER.log(
                        System.Logger.Level.WARNING,
                        "Skipping the {0} parakeet native library, trying the next backend: {1}",
                        provider.backend(),
                        ioe.getMessage());
                if (failure != null) {
                    ioe.addSuppressed(failure);
                }
                failure = ioe;
                continue;
            }
            if (required != null && !required.isEmpty()) {
                if (detection == null) {
                    detection = cpuFeatures.get();
                }
                Set<CpuFeature> missing = detection.missing(required);
                if (!missing.isEmpty()) {
                    LOGGER.log(
                            System.Logger.Level.DEBUG,
                            "Skipping {0}: the CPU lacks {1} (detected: {2})",
                            provider,
                            missing,
                            detection.describe());
                    unsupportedRequirements.addAll(required);
                    continue;
                }
            }
            candidates.add(provider);
        }

        for (NativeLibraryProvider provider : candidates) {
            try {
                LoadedLibrary library = tryLoad(provider, platform, libraryFileName);
                if (library != null) {
                    LOGGER.log(
                            System.Logger.Level.DEBUG,
                            "Loaded {0} parakeet native library from {1}",
                            library.backend(),
                            library.path());
                    return library;
                }
                LOGGER.log(
                        System.Logger.Level.DEBUG,
                        "{0} bundles no parakeet native library for {1}",
                        provider,
                        platform);
            } catch (IOException | LinkageError e) {
                if (!auto) {
                    throw e;
                }
                LOGGER.log(
                        System.Logger.Level.WARNING,
                        "Failed to load the {0} parakeet native library, trying the next"
                                + " backend: {1}",
                        provider.backend(),
                        e.getMessage());
                if (failure != null) {
                    e.addSuppressed(failure);
                }
                failure = e;
            }
        }

        if (failure instanceof IOException ioe) {
            throw ioe;
        } else if (failure instanceof LinkageError le) {
            throw le;
        }
        if (!unsupportedRequirements.isEmpty()) {
            throw new UnsupportedOperationException(
                    unsupportedCpuMessage(platform, unsupportedRequirements, detection));
        }
        if (auto) {
            throw new FileNotFoundException(
                    "Bundled native library not found on classpath: "
                            + BundledLibraryProvider.resourcePath(platform, libraryFileName)
                            + "\n"
                            + "Build the native library first or specify -D"
                            + LIBRARY_PATH_PROPERTY
                            + "=...");
        }
        throw new FileNotFoundException(
                "The "
                        + backend
                        + " backend requested with -D"
                        + BACKEND_PROPERTY
                        + " bundles no native library for "
                        + platform);
    }

    /**
     * Extracts and links the library bundled by the given provider.
     *
     * @return the loaded library, or {@code null} if the provider bundles no library for the
     *     platform
     */
    private static LoadedLibrary tryLoad(
            NativeLibraryProvider provider, String platform, String libraryFileName)
            throws IOException, LinkageError {
        Path extracted;
        try (InputStream is = provider.openLibrary(platform, libraryFileName)) {
            if (is == null) {
                return null;
            }
            extracted = extract(is, getLibraryExtension());
        }
        try {
            return new LoadedLibrary(
                    link(extracted), provider.backend().toLowerCase(Locale.ROOT), extracted);
        } catch (IOException | LinkageError e) {
            try {
                Files.deleteIfExists(extracted);
            } catch (IOException ignored) {
                // still deleted on exit; on Windows a loaded library cannot be deleted
            }
            throw e;
        }
    }

    /**
     * Links the native library at the given path and validates its ABI version.
     *
     * @param libraryPath the path to the native library
     * @return the binding to the linked library
     * @throws IOException if the library cannot be loaded
     * @throws LinkageError if the library cannot be linked or its ABI version does not match
     */
    static ParakeetBinding link(Path libraryPath) throws IOException, LinkageError {
        try {
            SymbolLookup lookup = SymbolLookup.libraryLookup(libraryPath, Arena.global());
            ParakeetBinding binding = new FfmParakeetBinding(lookup);
            validateAbiVersion(binding, libraryPath.toString());
            NativeLogBridge.install(binding);
            return binding;
        } catch (IllegalArgumentException iae) {
            throw new LinkageError("Failed to link native parakeet library: " + libraryPath, iae);
        } catch (RuntimeException e) {
            throw new IOException(
                    "Failed to load native parakeet library from '"
                            + libraryPath
                            + "': "
                            + e.getMessage(),
                    e);
        }
    }

    /**
     * Validates the ABI version of the loaded native library against the expected ABI version.
     *
     * @param binding the native library binding
     * @param source the source of the native library (e.g., path, class name)
     * @throws LinkageError if the ABI version cannot be read or ABI version mismatch occurs
     */
    public static void validateAbiVersion(ParakeetBinding binding, String source)
            throws LinkageError {
        int actualAbi;
        try {
            actualAbi = binding.parakeet_capi_abi_version();
        } catch (Throwable t) {
            throw new LinkageError(
                    "Failed to query parakeet ABI version from '" + source + "': " + t.getMessage(),
                    t);
        }
        if (actualAbi != ParakeetBinding.EXPECTED_ABI_VERSION) {
            throw new LinkageError(
                    String.format(
                            "Incompatible parakeet native library ABI version from '%s': expected"
                                    + " %d, got %d",
                            source, ParakeetBinding.EXPECTED_ABI_VERSION, actualAbi));
        }
    }

    /**
     * Locates the native library given by the {@value #LIBRARY_PATH_PROPERTY} system property.
     *
     * @return the path to the native library, or {@code null} if not set or not found
     */
    private static Path locateCustomLibrary() {
        String customPath = System.getProperty(LIBRARY_PATH_PROPERTY);
        if (customPath == null) {
            return null;
        }
        Path p = Path.of(customPath);
        if (Files.isRegularFile(p)) {
            return p.toAbsolutePath();
        }
        if (Files.isDirectory(p)) {
            Path direct = p.resolve(getLibraryFileName());
            if (Files.isRegularFile(direct)) {
                return direct.toAbsolutePath();
            }
        }
        LOGGER.log(
                System.Logger.Level.WARNING,
                "No parakeet native library found at -D{0}={1}, using the bundled libraries",
                LIBRARY_PATH_PROPERTY,
                customPath);
        return null;
    }

    /**
     * Discovers the available native library providers: the bundled CPU library and all {@link
     * NativeLibraryProvider} services.
     *
     * @return the providers
     */
    private static List<NativeLibraryProvider> discoverProviders() {
        List<NativeLibraryProvider> providers = new ArrayList<>();
        providers.add(new BundledLibraryProvider());
        Iterator<NativeLibraryProvider> it =
                ServiceLoader.load(
                                NativeLibraryProvider.class,
                                NativeLibraryLoader.class.getClassLoader())
                        .iterator();
        while (true) {
            try {
                if (!it.hasNext()) {
                    break;
                }
                providers.add(it.next());
            } catch (ServiceConfigurationError e) {
                LOGGER.log(
                        System.Logger.Level.WARNING,
                        "Ignoring invalid parakeet native library provider: " + e.getMessage(),
                        e);
            }
        }
        return providers;
    }

    static String unsupportedCpuMessage(
            String platform, Set<CpuFeature> required, CpuFeatures.Detection detection) {
        List<String> names = required.stream().map(CpuFeature::name).toList();
        String features =
                names.size() == 1
                        ? names.getFirst()
                        : String.join(", ", names.subList(0, names.size() - 1))
                                + " and "
                                + names.getLast();
        String generation =
                platform.endsWith("-x86-64") ? " (Intel Haswell / AMD Zen or newer)" : "";
        return "parakeet-ffm's bundled native libraries for "
                + platform
                + " require a CPU with "
                + features
                + generation
                + ". Detected: "
                + detection.describe()
                + ". Provide a compatible build via -D"
                + LIBRARY_PATH_PROPERTY
                + "=...";
    }

    private static String backendNames(List<NativeLibraryProvider> providers) {
        return providers.stream()
                .map(p -> p.backend().toLowerCase(Locale.ROOT))
                .distinct()
                .collect(Collectors.joining(", "));
    }

    /**
     * Extracts a library stream to a temporary file.
     *
     * @param is the library stream
     * @param extension the file extension for the temporary file
     * @return the path to the extracted file
     * @throws IOException if the library cannot be extracted
     */
    private static Path extract(InputStream is, String extension) throws IOException {
        Path target = Files.createTempFile("parakeet-", extension);
        try (OutputStream os = Files.newOutputStream(target)) {
            is.transferTo(os);
        }
        target.toFile().deleteOnExit();
        return target.toAbsolutePath();
    }

    /**
     * Gets the platform identifier for the current operating system and architecture.
     *
     * @return the platform identifier, e.g. {@code linux-x86-64}
     * @throws UnsupportedOperationException if the operating system or architecture is not
     *     supported
     */
    static String getPlatform() throws UnsupportedOperationException {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);

        String osPrefix;
        if (os.contains("nux") || os.contains("nix") || os.contains("aix")) {
            osPrefix = "linux";
        } else if (os.contains("mac") || os.contains("darwin")) {
            osPrefix = "macos";
        } else if (os.contains("win")) {
            osPrefix = "windows";
        } else {
            throw new UnsupportedOperationException("Unsupported operating system: " + os);
        }

        String archSuffix;
        if (arch.equals("x86_64") || arch.equals("amd64") || arch.equals("x86-64")) {
            archSuffix = "x86-64";
        } else if (arch.equals("aarch64") || arch.equals("arm64")) {
            archSuffix = "aarch64";
        } else {
            throw new UnsupportedOperationException("Unsupported architecture: " + arch);
        }

        return osPrefix + "-" + archSuffix;
    }

    static String getLibraryFileName() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String prefix = os.contains("win") ? "" : "lib";
        return prefix + "parakeet" + getLibraryExtension();
    }

    private static String getLibraryExtension() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            return ".dll";
        } else if (os.contains("mac") || os.contains("darwin")) {
            return ".dylib";
        } else {
            return ".so";
        }
    }
}

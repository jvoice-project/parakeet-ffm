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

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import com.sun.management.HotSpotDiagnosticMXBean;
import com.sun.management.VMOption;

/**
 * Detects the x86-64 {@link CpuFeature}s of the current CPU without loading any native library.
 *
 * <p>The detection must run before the parakeet library is linked: once it is loaded, any
 * unsupported instruction, even in a static initializer, terminates the JVM with {@code SIGILL}.
 *
 * <p>Sources, in order of precedence:
 *
 * <ol>
 *   <li>The HotSpot VM options {@code UseAVX}, {@code UseFMA} and {@code UseBMI2Instructions}, if
 *       they have their default value. HotSpot derives them from {@code CPUID} and also checks that
 *       the operating system saves the AVX register state ({@code XGETBV}).
 *   <li>Linux: the {@code flags} line of {@code /proc/cpuinfo}.
 *   <li>Windows: {@code kernel32!IsProcessorFeaturePresent} (AVX2 only).
 * </ol>
 *
 * <p>Features no source can decide are reported as unknown and treated as present, so behaviour on
 * unusual JVMs stays as without this check.
 *
 * @author Florian Hotze - Initial contribution
 */
final class CpuFeatures {

    private static final System.Logger LOGGER = System.getLogger(CpuFeatures.class.getName());

    /**
     * {@code PF_AVX_INSTRUCTIONS_AVAILABLE} for {@code IsProcessorFeaturePresent}; supported since
     * Windows 10, version 2004 (SDK 19041).
     */
    static final int PF_AVX_INSTRUCTIONS_AVAILABLE = 39;

    /**
     * {@code PF_AVX2_INSTRUCTIONS_AVAILABLE} for {@code IsProcessorFeaturePresent}; supported since
     * Windows 10, version 2004 (SDK 19041).
     */
    static final int PF_AVX2_INSTRUCTIONS_AVAILABLE = 40;

    private CpuFeatures() {}

    /**
     * The detected CPU features.
     *
     * @param features the detection result per feature; features without an entry are unknown
     * @param source a human-readable description of the sources the result is based on
     */
    record Detection(Map<CpuFeature, Boolean> features, String source) {

        Detection {
            features = Collections.unmodifiableMap(withType(features));
        }

        private static Map<CpuFeature, Boolean> withType(Map<CpuFeature, Boolean> features) {
            Map<CpuFeature, Boolean> copy = new EnumMap<>(CpuFeature.class);
            copy.putAll(features);
            return copy;
        }

        /**
         * Returns the required features the CPU is known to lack. Unknown features are assumed to
         * be present.
         *
         * @param required the required features
         * @return the missing features, empty if all are present or unknown
         */
        Set<CpuFeature> missing(Set<CpuFeature> required) {
            Set<CpuFeature> missing = EnumSet.noneOf(CpuFeature.class);
            for (CpuFeature feature : required) {
                if (Boolean.FALSE.equals(features.get(feature))) {
                    missing.add(feature);
                }
            }
            return missing;
        }

        /**
         * Describes the detection result, e.g. {@code AVX2=no, FMA=yes, F16C=unknown, BMI2=yes
         * (HotSpot VM options)}.
         *
         * @return the description
         */
        String describe() {
            return Arrays.stream(CpuFeature.values())
                            .map(f -> f + "=" + describe(features.get(f)))
                            .collect(Collectors.joining(", "))
                    + " ("
                    + source
                    + ")";
        }

        private static String describe(Boolean present) {
            if (present == null) {
                return "unknown";
            }
            return present ? "yes" : "no";
        }
    }

    /** The environment the detection reads from; replaced in tests. */
    interface Probe {
        /**
         * @return the {@code os.name} system property
         */
        String osName();

        /**
         * @return the {@code os.arch} system property
         */
        String osArch();

        /**
         * Reads a HotSpot VM option.
         *
         * @param name the option name
         * @return the option value, or empty if it is unknown, cannot be read, or was not left at
         *     its default value (e.g. set on the command line)
         */
        Optional<String> defaultVmOption(String name);

        /**
         * @return the contents of {@code /proc/cpuinfo}, or empty if not available
         */
        Optional<String> procCpuInfo();

        /**
         * Calls {@code kernel32!IsProcessorFeaturePresent}.
         *
         * @param feature the {@code PF_*} constant
         * @return the result, or empty if the function is not available
         */
        Optional<Boolean> isProcessorFeaturePresent(int feature);
    }

    /**
     * Returns whether the CPU supports the x86-64 features the bundled libraries require ({@link
     * CpuFeature#ggmlX86_64Default()}), or support cannot be determined.
     *
     * @return {@code false} only if a required feature is known to be missing
     */
    static boolean supportsX86_64v3Subset() {
        return detected().missing(CpuFeature.ggmlX86_64Default()).isEmpty();
    }

    /**
     * Returns the features of the current CPU, detected once and cached.
     *
     * @return the detection result
     */
    static Detection detected() {
        return Holder.DETECTED;
    }

    private static final class Holder {
        static final Detection DETECTED = detectAndLog();

        private static Detection detectAndLog() {
            Detection detection = detect(new SystemProbe());
            LOGGER.log(
                    System.Logger.Level.DEBUG, "Detected CPU features: {0}", detection.describe());
            return detection;
        }
    }

    /**
     * Detects the CPU features from the given environment.
     *
     * @param probe the environment
     * @return the detection result
     */
    static Detection detect(Probe probe) {
        String os = probe.osName().toLowerCase(Locale.ROOT);
        String arch = probe.osArch().toLowerCase(Locale.ROOT);
        if (!(arch.equals("x86_64") || arch.equals("amd64") || arch.equals("x86-64"))) {
            return new Detection(Map.of(), "not x86-64");
        }
        if (os.contains("mac") || os.contains("darwin")) {
            // macOS 15, the minimum deployment target of the bundled libraries, only runs on Intel
            // Macs with Skylake or newer CPUs, which all support AVX2, FMA, F16C and BMI2.
            // Rosetta 2 on Apple Silicon executes AVX2 code as of macOS 15, but does not advertise
            // it via CPUID (unless ROSETTA_ADVERTISE_AVX=1), so HotSpot reports UseAVX < 2 there.
            // Therefore, the features are assumed and not detected on macOS.
            Map<CpuFeature, Boolean> all = new EnumMap<>(CpuFeature.class);
            for (CpuFeature feature : CpuFeature.values()) {
                all.put(feature, true);
            }
            return new Detection(all, "assumed for macOS 15+");
        }

        Map<CpuFeature, Boolean> fallback = new EnumMap<>(CpuFeature.class);
        String fallbackSource = null;
        if (os.contains("nux")) {
            Optional<String> cpuInfo = probe.procCpuInfo();
            if (cpuInfo.isPresent()) {
                Set<String> flags = parseCpuInfoFlags(cpuInfo.get());
                if (!flags.isEmpty()) {
                    for (CpuFeature feature : CpuFeature.values()) {
                        fallback.put(feature, flags.contains(feature.cpuInfoFlag()));
                    }
                    fallbackSource = "/proc/cpuinfo";
                }
            }
        } else if (os.contains("win")) {
            Optional<Boolean> avx2 =
                    probe.isProcessorFeaturePresent(PF_AVX2_INSTRUCTIONS_AVAILABLE);
            if (avx2.isPresent()) {
                if (avx2.get()) {
                    fallback.put(CpuFeature.AVX2, true);
                    fallbackSource = "IsProcessorFeaturePresent";
                } else if (probe.isProcessorFeaturePresent(PF_AVX_INSTRUCTIONS_AVAILABLE)
                        .orElse(false)) {
                    // IsProcessorFeaturePresent also returns FALSE if the OS cannot detect the
                    // feature, e.g. Windows before 10 version 2004. PF_AVX and PF_AVX2 were added
                    // in the same version, so a reported AVX proves the OS can detect AVX2 and
                    // the negative AVX2 result is reliable.
                    fallback.put(CpuFeature.AVX2, false);
                    fallbackSource = "IsProcessorFeaturePresent";
                }
            }
        }

        Map<CpuFeature, Boolean> hotSpot = detectFromHotSpot(probe);
        Map<CpuFeature, Boolean> result = new EnumMap<>(CpuFeature.class);
        result.putAll(fallback);
        result.putAll(hotSpot);
        if (!result.containsKey(CpuFeature.F16C)
                && Boolean.TRUE.equals(result.get(CpuFeature.AVX2))
                && Boolean.TRUE.equals(result.get(CpuFeature.FMA))) {
            // HotSpot has no F16C flag, but every CPU with AVX2 and FMA also supports F16C.
            result.put(CpuFeature.F16C, true);
        }

        String source;
        if (!hotSpot.isEmpty() && fallbackSource != null) {
            source = "HotSpot VM options, " + fallbackSource;
        } else if (!hotSpot.isEmpty()) {
            source = "HotSpot VM options";
        } else if (fallbackSource != null) {
            source = fallbackSource;
        } else {
            source = "no detection method available";
        }
        return new Detection(result, source);
    }

    /**
     * Reads the AVX2, FMA and BMI2 support from the HotSpot VM options.
     *
     * @return the detected features; empty if any of the options is unknown or not at its default
     *     value
     */
    private static Map<CpuFeature, Boolean> detectFromHotSpot(Probe probe) {
        Optional<String> useAvx = probe.defaultVmOption("UseAVX");
        Optional<String> useFma = probe.defaultVmOption("UseFMA");
        Optional<String> useBmi2 = probe.defaultVmOption("UseBMI2Instructions");
        if (useAvx.isEmpty() || useFma.isEmpty() || useBmi2.isEmpty()) {
            return Map.of();
        }
        int avxLevel;
        try {
            avxLevel = Integer.parseInt(useAvx.get().trim());
        } catch (NumberFormatException e) {
            return Map.of();
        }
        Map<CpuFeature, Boolean> features = new EnumMap<>(CpuFeature.class);
        features.put(CpuFeature.AVX2, avxLevel >= 2);
        features.put(CpuFeature.FMA, Boolean.parseBoolean(useFma.get().trim()));
        features.put(CpuFeature.BMI2, Boolean.parseBoolean(useBmi2.get().trim()));
        return features;
    }

    /**
     * Parses the CPU flags from the contents of {@code /proc/cpuinfo}.
     *
     * @param cpuInfo the contents of {@code /proc/cpuinfo}
     * @return the flags of the first processor, empty if no {@code flags} line is found
     */
    static Set<String> parseCpuInfoFlags(String cpuInfo) {
        for (String line : cpuInfo.split("\\R")) {
            int colon = line.indexOf(':');
            if (colon < 0 || !line.substring(0, colon).trim().equals("flags")) {
                continue;
            }
            return Arrays.stream(line.substring(colon + 1).trim().split("\\s+"))
                    .filter(s -> !s.isEmpty())
                    .map(s -> s.toLowerCase(Locale.ROOT))
                    .collect(Collectors.toUnmodifiableSet());
        }
        return Set.of();
    }

    /** Reads from the running JVM and operating system. */
    static final class SystemProbe implements Probe {
        @Override
        public String osName() {
            return System.getProperty("os.name", "");
        }

        @Override
        public String osArch() {
            return System.getProperty("os.arch", "");
        }

        @Override
        public Optional<String> defaultVmOption(String name) {
            try {
                HotSpotDiagnosticMXBean bean =
                        ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
                if (bean == null) {
                    return Optional.empty();
                }
                VMOption option = bean.getVMOption(name);
                if (option.getOrigin() != VMOption.Origin.DEFAULT) {
                    LOGGER.log(
                            System.Logger.Level.DEBUG,
                            "Ignoring VM option {0}={1} set by {2} for CPU feature detection",
                            name,
                            option.getValue(),
                            option.getOrigin());
                    return Optional.empty();
                }
                return Optional.of(option.getValue());
            } catch (RuntimeException | LinkageError e) {
                // IllegalArgumentException: unknown option, e.g. on OpenJ9 or non-x86 HotSpot
                LOGGER.log(
                        System.Logger.Level.DEBUG,
                        "Cannot read VM option {0} for CPU feature detection: {1}",
                        name,
                        e.toString());
                return Optional.empty();
            }
        }

        @Override
        public Optional<String> procCpuInfo() {
            try {
                return Optional.of(Files.readString(Path.of("/proc/cpuinfo")));
            } catch (IOException | RuntimeException e) {
                LOGGER.log(
                        System.Logger.Level.DEBUG,
                        "Cannot read /proc/cpuinfo for CPU feature detection: {0}",
                        e.toString());
                return Optional.empty();
            }
        }

        @Override
        public Optional<Boolean> isProcessorFeaturePresent(int feature) {
            try (Arena arena = Arena.ofConfined()) {
                Linker linker = Linker.nativeLinker();
                MethodHandle handle =
                        linker.downcallHandle(
                                SymbolLookup.libraryLookup("kernel32", arena)
                                        .findOrThrow("IsProcessorFeaturePresent"),
                                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
                return Optional.of((int) handle.invokeExact(feature) != 0);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError vme) {
                    throw vme;
                }
                LOGGER.log(
                        System.Logger.Level.DEBUG,
                        "Cannot call IsProcessorFeaturePresent for CPU feature detection: {0}",
                        t.toString());
                return Optional.empty();
            }
        }
    }
}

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

import static io.github.jvoiceproject.parakeet.spi.CpuFeature.AVX2;
import static io.github.jvoiceproject.parakeet.spi.CpuFeature.BMI2;
import static io.github.jvoiceproject.parakeet.spi.CpuFeature.F16C;
import static io.github.jvoiceproject.parakeet.spi.CpuFeature.FMA;

import io.github.jvoiceproject.parakeet.spi.CpuFeature;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link CpuFeatures}.
 *
 * @author Florian Hotze - Initial contribution
 */
public class CpuFeaturesTest {

    private static final Set<CpuFeature> ALL = EnumSet.allOf(CpuFeature.class);

    /** Haswell: AVX2, FMA, F16C and BMI2. */
    private static final String CPUINFO_HASWELL =
            """
            processor\t: 0
            vendor_id\t: GenuineIntel
            model name\t: Intel(R) Core(TM) i7-4770 CPU @ 3.40GHz
            flags\t\t: fpu vme de pse tsc msr pae mce cx8 apic sep sse sse2 ssse3 fma cx16 \
            sse4_1 sse4_2 movbe popcnt aes xsave avx f16c rdrand lahf_lm abm bmi1 avx2 smep bmi2
            bugs\t\t: cpu_meltdown spectre_v1

            processor\t: 1
            flags\t\t: fpu
            """;

    /** Ivy Bridge: AVX and F16C, but neither AVX2, FMA nor BMI2. */
    private static final String CPUINFO_IVY_BRIDGE =
            """
            processor\t: 0
            model name\t: Intel(R) Core(TM) i5-3470 CPU @ 3.20GHz
            flags\t\t: fpu sse sse2 ssse3 cx16 sse4_1 sse4_2 popcnt aes xsave avx f16c rdrand
            """;

    @Test
    void parsesCpuInfoFlagsOfFirstProcessor() {
        Set<String> flags = CpuFeatures.parseCpuInfoFlags(CPUINFO_HASWELL);
        assertTrue(flags.containsAll(Set.of("avx2", "fma", "f16c", "bmi2", "sse4_2")));
        assertFalse(flags.contains("cpu_meltdown"), "bugs line must not be parsed as flags");
        assertTrue(CpuFeatures.parseCpuInfoFlags("processor\t: 0\n").isEmpty());
    }

    @Test
    void linuxCpuInfoWithAvx2IsSupported() {
        FakeProbe probe = FakeProbe.linux(CPUINFO_HASWELL);
        CpuFeatures.Detection detection = CpuFeatures.detect(probe);
        assertTrue(detection.missing(ALL).isEmpty(), detection.describe());
        assertEquals("/proc/cpuinfo", detection.source());
    }

    @Test
    void linuxCpuInfoWithoutAvx2IsUnsupported() {
        CpuFeatures.Detection detection = CpuFeatures.detect(FakeProbe.linux(CPUINFO_IVY_BRIDGE));
        assertEquals(Set.of(AVX2, FMA, BMI2), detection.missing(ALL), detection.describe());
        assertTrue(detection.describe().contains("AVX2=no"), detection.describe());
        assertTrue(detection.describe().contains("F16C=yes"), detection.describe());
    }

    @Test
    void hotSpotOptionsTakePrecedence() {
        FakeProbe probe = FakeProbe.linux(CPUINFO_HASWELL);
        probe.vmOptions.put("UseAVX", "1");
        probe.vmOptions.put("UseFMA", "false");
        probe.vmOptions.put("UseBMI2Instructions", "false");
        CpuFeatures.Detection detection = CpuFeatures.detect(probe);
        assertEquals(Set.of(AVX2, FMA, BMI2), detection.missing(ALL), detection.describe());
        assertTrue(detection.source().startsWith("HotSpot VM options"), detection.source());
    }

    @Test
    void hotSpotOptionsAloneImplyF16c() {
        FakeProbe probe = new FakeProbe("Linux", "amd64");
        probe.vmOptions.putAll(
                Map.of("UseAVX", "3", "UseFMA", "true", "UseBMI2Instructions", "true"));
        CpuFeatures.Detection detection = CpuFeatures.detect(probe);
        assertEquals(Boolean.TRUE, detection.features().get(F16C), detection.describe());
        assertTrue(detection.missing(ALL).isEmpty());
        assertEquals("HotSpot VM options", detection.source());
    }

    @Test
    void hotSpotReportsMissingAvx2() {
        FakeProbe probe = new FakeProbe("Linux", "amd64");
        probe.vmOptions.putAll(
                Map.of("UseAVX", "1", "UseFMA", "false", "UseBMI2Instructions", "false"));
        CpuFeatures.Detection detection = CpuFeatures.detect(probe);
        assertEquals(Set.of(AVX2, FMA, BMI2), detection.missing(ALL), detection.describe());
        assertEquals(null, detection.features().get(F16C), "F16C cannot be detected");
    }

    @Test
    void nonDefaultHotSpotOptionFallsBackToCpuInfo() {
        // The probe reports options not at their default value (e.g. -XX:UseAVX=0) as empty.
        FakeProbe probe = FakeProbe.linux(CPUINFO_HASWELL);
        probe.vmOptions.put("UseFMA", "true");
        probe.vmOptions.put("UseBMI2Instructions", "true");
        CpuFeatures.Detection detection = CpuFeatures.detect(probe);
        assertTrue(detection.missing(ALL).isEmpty(), detection.describe());
        assertEquals("/proc/cpuinfo", detection.source());
    }

    @Test
    void unknownWhenNoMethodIsAvailable() {
        CpuFeatures.Detection detection = CpuFeatures.detect(new FakeProbe("Linux", "amd64"));
        assertTrue(detection.features().isEmpty());
        assertTrue(detection.missing(ALL).isEmpty(), "Unknown features are assumed present");
        assertTrue(detection.describe().contains("AVX2=unknown"), detection.describe());
    }

    @Test
    void windowsReportsAvx2() {
        FakeProbe probe = new FakeProbe("Windows 11", "amd64");
        probe.processorFeatures.put(CpuFeatures.PF_AVX2_INSTRUCTIONS_AVAILABLE, true);
        CpuFeatures.Detection detection = CpuFeatures.detect(probe);
        assertEquals(Boolean.TRUE, detection.features().get(AVX2));
        assertTrue(detection.missing(ALL).isEmpty());
    }

    @Test
    void windowsReportsMissingAvx2OnlyIfAvxIsKnown() {
        FakeProbe probe = new FakeProbe("Windows 11", "amd64");
        probe.processorFeatures.put(CpuFeatures.PF_AVX2_INSTRUCTIONS_AVAILABLE, false);
        probe.processorFeatures.put(CpuFeatures.PF_AVX_INSTRUCTIONS_AVAILABLE, true);
        assertEquals(Set.of(AVX2), CpuFeatures.detect(probe).missing(ALL));

        // Older Windows versions return FALSE for unknown PF_* constants.
        probe.processorFeatures.put(CpuFeatures.PF_AVX_INSTRUCTIONS_AVAILABLE, false);
        assertTrue(CpuFeatures.detect(probe).missing(ALL).isEmpty());
    }

    @Test
    void macOsIsAssumedSupported() {
        FakeProbe probe = new FakeProbe("Mac OS X", "x86_64");
        // Rosetta 2 does not advertise AVX2 via CPUID by default
        probe.vmOptions.putAll(
                Map.of("UseAVX", "0", "UseFMA", "false", "UseBMI2Instructions", "false"));
        assertTrue(CpuFeatures.detect(probe).missing(ALL).isEmpty());
    }

    @Test
    void aarch64IsNotDetected() {
        FakeProbe probe = FakeProbe.linux(CPUINFO_IVY_BRIDGE);
        probe.arch = "aarch64";
        CpuFeatures.Detection detection = CpuFeatures.detect(probe);
        assertTrue(detection.features().isEmpty());
        assertTrue(detection.missing(ALL).isEmpty());
    }

    @Test
    void detectsCurrentCpuWithoutFailing() {
        CpuFeatures.Detection detection = CpuFeatures.detected();
        assertFalse(detection.describe().isEmpty());
    }

    @Test
    void systemProbeReadsHotSpotOptionsOnX86_64() {
        String arch = System.getProperty("os.arch", "");
        String vm = System.getProperty("java.vm.name", "");
        assumeTrue(arch.equals("amd64") || arch.equals("x86_64"), "Not x86-64");
        assumeTrue(vm.contains("HotSpot") || vm.contains("OpenJDK"), "Not HotSpot");
        CpuFeatures.SystemProbe probe = new CpuFeatures.SystemProbe();
        assertTrue(probe.defaultVmOption("UseAVX").isPresent());
        assertTrue(probe.defaultVmOption("UseBMI2Instructions").isPresent());
    }

    @Test
    void systemProbeIgnoresUnknownVmOption() {
        assertTrue(new CpuFeatures.SystemProbe().defaultVmOption("NoSuchVmOption").isEmpty());
    }

    private static final class FakeProbe implements CpuFeatures.Probe {
        final String os;
        String arch;
        final Map<String, String> vmOptions = new HashMap<>();
        final Map<Integer, Boolean> processorFeatures = new HashMap<>();
        String cpuInfo;

        FakeProbe(String os, String arch) {
            this.os = os;
            this.arch = arch;
        }

        static FakeProbe linux(String cpuInfo) {
            FakeProbe probe = new FakeProbe("Linux", "amd64");
            probe.cpuInfo = cpuInfo;
            return probe;
        }

        @Override
        public String osName() {
            return os;
        }

        @Override
        public String osArch() {
            return arch;
        }

        @Override
        public Optional<String> defaultVmOption(String name) {
            return Optional.ofNullable(vmOptions.get(name));
        }

        @Override
        public Optional<String> procCpuInfo() {
            return Optional.ofNullable(cpuInfo);
        }

        @Override
        public Optional<Boolean> isProcessorFeaturePresent(int feature) {
            return Optional.ofNullable(processorFeatures.get(feature));
        }
    }
}

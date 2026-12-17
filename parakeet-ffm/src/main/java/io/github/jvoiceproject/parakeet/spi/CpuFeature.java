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

import java.util.Collections;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/**
 * x86-64 instruction set extensions a native library may be compiled for.
 *
 * <p>Executing an instruction the CPU does not support terminates the whole JVM with {@code
 * SIGILL}, which cannot be caught. The loader therefore checks these features <em>before</em>
 * linking a library, see {@link NativeLibraryProvider#requiredCpuFeatures(String)}.
 *
 * @author Florian Hotze - Initial contribution
 */
public enum CpuFeature {
    /** Advanced Vector Extensions 2. */
    AVX2("avx2"),
    /** Fused multiply-add (FMA3). */
    FMA("fma"),
    /** Half-precision floating point conversion. */
    F16C("f16c"),
    /** Bit manipulation instruction set 2. */
    BMI2("bmi2");

    private static final Set<CpuFeature> GGML_X86_64_DEFAULT =
            Collections.unmodifiableSet(EnumSet.of(AVX2, FMA, F16C, BMI2));

    private final String cpuInfoFlag;

    CpuFeature(String cpuInfoFlag) {
        this.cpuInfoFlag = cpuInfoFlag;
    }

    /**
     * Returns the name of this feature in the {@code flags} line of Linux' {@code /proc/cpuinfo}.
     *
     * @return the flag name, e.g. {@code avx2}
     */
    public String cpuInfoFlag() {
        return cpuInfoFlag;
    }

    /**
     * Returns the feature with the given {@link #cpuInfoFlag() /proc/cpuinfo flag name}.
     *
     * @param flag the flag name, e.g. {@code avx2} (case-insensitive)
     * @return the feature, or empty if the name is unknown
     */
    public static Optional<CpuFeature> fromCpuInfoFlag(String flag) {
        for (CpuFeature feature : values()) {
            if (feature.cpuInfoFlag.equalsIgnoreCase(flag)) {
                return Optional.of(feature);
            }
        }
        return Optional.empty();
    }

    /**
     * Returns the features ggml's x86-64 CPU backend is compiled for by default (a subset of the
     * x86-64-v3 microarchitecture level, available on Intel Haswell / AMD Zen and newer).
     *
     * <p>Assumed for x86-64 libraries without a {@link NativeLibraryManifest}.
     *
     * @return an unmodifiable set of {@link #AVX2}, {@link #FMA}, {@link #F16C} and {@link #BMI2}
     */
    public static Set<CpuFeature> ggmlX86_64Default() {
        return GGML_X86_64_DEFAULT;
    }
}

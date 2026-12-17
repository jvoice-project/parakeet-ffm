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

import java.util.Optional;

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
}

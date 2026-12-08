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

import io.github.jvoiceproject.parakeet.spi.NativeLibraryProvider;

import java.io.InputStream;

/**
 * Provides the CPU (and, on Apple Silicon, Metal) native library bundled with parakeet-ffm.
 *
 * @author Florian Hotze - Initial contribution
 */
final class BundledLibraryProvider implements NativeLibraryProvider {

    static final String BACKEND = "cpu";

    private static final String RESOURCE_PATH_PATTERN =
            "/io/github/jvoiceproject/parakeet/native/%s/%s";

    static String resourcePath(String platform, String libraryFileName) {
        return RESOURCE_PATH_PATTERN.formatted(platform, libraryFileName);
    }

    @Override
    public String backend() {
        return BACKEND;
    }

    @Override
    public int priority() {
        return 0;
    }

    @Override
    public InputStream openLibrary(String platform, String libraryFileName) {
        return BundledLibraryProvider.class.getResourceAsStream(
                resourcePath(platform, libraryFileName));
    }

    @Override
    public String toString() {
        return "bundled " + BACKEND + " library";
    }
}

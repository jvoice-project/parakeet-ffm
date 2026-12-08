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
/**
 * Vulkan GPU backend add-on for parakeet-ffm.
 *
 * <p>Put this module on the class or module path next to parakeet-ffm to use the Vulkan backend.
 */
module io.github.jvoiceproject.parakeet.vulkan {
    requires io.github.jvoiceproject.parakeet;

    provides io.github.jvoiceproject.parakeet.spi.NativeLibraryProvider with
            io.github.jvoiceproject.parakeet.vulkan.VulkanLibraryProvider;
}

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
package io.github.jvoiceproject.parakeet;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Integration tests for the log output of the native library: the reason of a failed model load is
 * reported in the exception and forwarded to the {@link System.Logger}.
 *
 * @author Florian Hotze - Initial contribution
 */
@Tag("integration")
class NativeLoggingIntegrationTest {

    private static final String NATIVE_LOGGER = "io.github.jvoiceproject.parakeet.native";
    private static final String REASON = "missing parakeet.encoder.d_model";

    private @TempDir Path tempDir;
    private final List<String> nativeMessages = new CopyOnWriteArrayList<>();
    private final Logger nativeLogger = Logger.getLogger(NATIVE_LOGGER);
    private final Handler handler =
            new Handler() {
                @Override
                public void publish(LogRecord logRecord) {
                    nativeMessages.add(logRecord.getMessage());
                }

                @Override
                public void flush() {}

                @Override
                public void close() {}
            };
    private Level previousLevel;

    @BeforeAll
    static void loadLibrary() throws IOException {
        Parakeet.loadLibrary();
    }

    @BeforeEach
    void setUp() {
        previousLevel = nativeLogger.getLevel();
        nativeLogger.setLevel(Level.ALL);
        nativeLogger.addHandler(handler);
    }

    @AfterEach
    void tearDown() {
        nativeLogger.removeHandler(handler);
        nativeLogger.setLevel(previousLevel);
    }

    /**
     * Writes a valid GGUF holding only {@code general.architecture}, without the {@code parakeet.*}
     * metadata parakeet.cpp's converter writes, like a GGUF from another converter.
     */
    private Path createForeignGguf() throws IOException {
        byte[] key = "general.architecture".getBytes(StandardCharsets.UTF_8);
        byte[] value = "parakeet".getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(0x46554747); // magic "GGUF"
        buf.putInt(3); // version
        buf.putLong(0L); // tensor count
        buf.putLong(1L); // metadata count
        buf.putLong(key.length).put(key);
        buf.putInt(8); // string type
        buf.putLong(value.length).put(value);
        Path path = tempDir.resolve("foreign.gguf");
        Files.write(path, Arrays.copyOf(buf.array(), buf.position()));
        return path;
    }

    @Test
    void failedLoadReportsLoggedReason() throws IOException {
        Path model = createForeignGguf();

        ParakeetException e =
                assertThrows(ParakeetException.class, () -> Parakeet.loadModel(model));

        assertTrue(e.getMessage().contains(REASON), e.getMessage());
        assertFalse(e.getMessage().contains("see the log"), e.getMessage());
    }

    @Test
    void nativeLogOutputIsForwardedToSystemLogger() throws IOException {
        Path model = createForeignGguf();

        assertThrows(ParakeetException.class, () -> Parakeet.loadModel(model));

        assertTrue(
                nativeMessages.stream().anyMatch(message -> message.contains(REASON)),
                nativeMessages.toString());
    }
}

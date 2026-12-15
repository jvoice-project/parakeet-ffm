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

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;

/**
 * Forwards the log output of the native library to the {@link System.Logger} {@value #LOGGER_NAME},
 * so it reaches the application's log instead of the process's stderr.
 *
 * @author Florian Hotze - Initial contribution
 */
final class NativeLogBridge {

    /** Name of the logger receiving the native log output. */
    static final String LOGGER_NAME = "io.github.jvoiceproject.parakeet.native";

    private static final System.Logger LOGGER = System.getLogger(LOGGER_NAME);

    // ggml_log_level values
    private static final int LEVEL_DEBUG = 1;
    private static final int LEVEL_INFO = 2;
    private static final int LEVEL_WARN = 3;
    private static final int LEVEL_ERROR = 4;

    /** Upcall stub for the native callback; lives as long as the JVM, as the library does. */
    private static final MemorySegment CALLBACK = createCallback();

    private NativeLogBridge() {}

    /**
     * Routes the native log output of the given binding to {@value #LOGGER_NAME}.
     *
     * @param binding the binding of the loaded native library
     */
    static void install(ParakeetBinding binding) {
        if (!binding.parakeet_capi_set_log_callback(CALLBACK, MemorySegment.NULL)) {
            // Otherwise the missing native log output would go unnoticed
            LOGGER.log(
                    System.Logger.Level.DEBUG,
                    "The native library does not support a log callback; it logs to stderr");
            return;
        }
        // Native code still logs while the process exits, e.g. ggml's Metal and Vulkan backends
        // in their static destructors, which run after the JVM has shut down: an upcall then
        // aborts the JVM. Shutdown hooks run before, so restore stderr in one.
        Runnable reset =
                () ->
                        binding.parakeet_capi_set_log_callback(
                                MemorySegment.NULL, MemorySegment.NULL);
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(reset, "parakeet-native-log-reset"));
        } catch (IllegalStateException e) {
            // The JVM is already shutting down
            reset.run();
        }
    }

    private static MemorySegment createCallback() {
        try {
            var handle =
                    MethodHandles.lookup()
                            .findStatic(
                                    NativeLogBridge.class,
                                    "log",
                                    MethodType.methodType(
                                            void.class,
                                            int.class,
                                            MemorySegment.class,
                                            MemorySegment.class));
            return Linker.nativeLinker()
                    .upcallStub(
                            handle,
                            FunctionDescriptor.ofVoid(
                                    ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS),
                            Arena.global());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Unable to create native log callback", e);
        }
    }

    /**
     * Receives a native log message. Called from any thread, including native worker threads; must
     * not throw, as an exception escaping an upcall terminates the JVM.
     */
    @SuppressWarnings("unused") // called from native code
    private static void log(int level, MemorySegment text, MemorySegment userData) {
        try {
            if (text.equals(MemorySegment.NULL)) {
                return;
            }
            String message = text.reinterpret(Long.MAX_VALUE).getString(0, StandardCharsets.UTF_8);
            message = message.strip();
            if (message.isEmpty()) {
                return;
            }
            System.Logger.Level loggerLevel = toLoggerLevel(level);
            if (LOGGER.isLoggable(loggerLevel)) {
                LOGGER.log(loggerLevel, message);
            }
        } catch (Throwable t) {
            // Nothing sensible can be done with a failure to log a native message
        }
    }

    private static System.Logger.Level toLoggerLevel(int level) {
        return switch (level) {
            case LEVEL_ERROR -> System.Logger.Level.ERROR;
            case LEVEL_WARN -> System.Logger.Level.WARNING;
            case LEVEL_INFO -> System.Logger.Level.INFO;
            case LEVEL_DEBUG -> System.Logger.Level.DEBUG;
            // Continuations of the previous message, mostly progress output
            default -> System.Logger.Level.TRACE;
        };
    }
}

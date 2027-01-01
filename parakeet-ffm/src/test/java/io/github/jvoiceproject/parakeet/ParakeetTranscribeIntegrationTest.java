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

import io.github.jvoiceproject.parakeet.transcribe.TranscribeOptions;
import io.github.jvoiceproject.parakeet.transcribe.TranscribeStream;
import io.github.jvoiceproject.parakeet.transcribe.TranscribeStreamResult;
import io.github.jvoiceproject.parakeet.transcribe.Transcription;
import io.github.jvoiceproject.parakeet.transcribe.Word;
import io.github.jvoiceproject.parakeet.vad.VadOptions;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Integration tests for Speech-to-Text transcription (offline, streaming, VAD-segmented).
 *
 * @author Florian Hotze - Initial contribution
 */
@Tag("transcribe")
public class ParakeetTranscribeIntegrationTest extends ParakeetIntegrationTest {

    /**
     * The CPUs of the CI runners are slow, so CI only runs the basic offline transcription. These
     * tests still run locally.
     */
    private static final String SLOW_ON_CI = "slow on the CPUs of CI runners";

    /**
     * Path to a GGUF of nemotron-3.5-asr-streaming-0.6b, which emits language tags such as {@code
     * <en-US>}. It is too large to download by default, so its tests only run if this is set.
     */
    private static final String NEMOTRON_MODEL_ENV = "PARAKEET_NEMOTRON_MODEL";

    private static final String NEMOTRON_MISSING = "no Nemotron model provided";

    private static Path modelPath;
    private static Path streamModelPath;
    private static String expectedText;

    @BeforeAll
    static void setUpTranscribe() {
        String modelEnv = System.getenv("PARAKEET_MODEL");
        String streamEnv = System.getenv("PARAKEET_STREAM_MODEL");
        expectedText = System.getenv("EXPECTED_TEXT");

        assertNotNull(modelEnv, "PARAKEET_MODEL environment variable must be set");
        assertNotNull(streamEnv, "PARAKEET_STREAM_MODEL environment variable must be set");
        assertNotNull(expectedText, "EXPECTED_TEXT environment variable must be set");

        modelPath = Path.of(modelEnv);
        streamModelPath = Path.of(streamEnv);

        assertTrue(Files.exists(modelPath), "Model file must exist at " + modelPath);
        assertTrue(
                Files.exists(streamModelPath),
                "Stream model file must exist at " + streamModelPath);
    }

    @Test
    void offlineTranscription() throws Exception {
        try (ParakeetModel model = Parakeet.loadModel(modelPath)) {
            assertEquals(ModelKind.ASR, model.kind());

            Transcription t = model.transcribe(audioPath);
            assertEquals(expectedText, t.text());
            assertNull(t.language(), "The model does not report languages");

            float[] pcm = readWavMono16k(audioPath);
            Transcription pcmResult = model.transcribe(pcm, 16000, TranscribeOptions.DEFAULT);
            assertEquals(t, pcmResult);
        }
    }

    @Test
    @DisabledIfEnvironmentVariable(named = "CI", matches = "true", disabledReason = SLOW_ON_CI)
    void offlineTranscriptionWithTimestamps() {
        try (ParakeetModel model = Parakeet.loadModel(modelPath)) {
            assertEquals(ModelKind.ASR, model.kind());

            Transcription t = model.transcribe(audioPath, TranscribeOptions.DEFAULT);
            assertNotNull(t);
            assertEquals(expectedText, t.text());
            assertTrue(t.frameSec() > 0.0);
            assertFalse(t.words().isEmpty());

            double lastStart = -1.0;
            for (Word w : t.words()) {
                assertNotNull(w.text());
                assertTrue(w.start() <= w.end());
                assertTrue(w.start() >= lastStart);
                assertTrue(w.confidence() > 0.0 && w.confidence() <= 1.0);
                lastStart = w.start();
            }
        }
    }

    @Test
    void offlineModelRejectsStreaming() {
        try (ParakeetModel model = Parakeet.loadModel(modelPath)) {
            assertThrows(ParakeetException.class, model::startTranscribeStream);
        }
    }

    @Test
    @DisabledIfEnvironmentVariable(named = "CI", matches = "true", disabledReason = SLOW_ON_CI)
    void streamingTranscription() throws Exception {
        try (ParakeetModel model = Parakeet.loadModel(streamModelPath)) {
            assertEquals(ModelKind.ASR, model.kind());

            float[] pcm = readWavMono16k(audioPath);
            StringBuilder sb = new StringBuilder();

            try (TranscribeStream stream = model.startTranscribeStream()) {
                int chunkSize = 2560; // 160 ms at 16 kHz
                for (int offset = 0; offset < pcm.length; offset += chunkSize) {
                    int len = Math.min(chunkSize, pcm.length - offset);
                    float[] chunk = new float[len];
                    System.arraycopy(pcm, offset, chunk, 0, len);
                    TranscribeStreamResult res = stream.feed(chunk);
                    if (!res.text().isEmpty()) {
                        sb.append(res.text());
                    }
                }
                TranscribeStreamResult fin = stream.finish();
                if (!fin.text().isEmpty()) {
                    sb.append(fin.text());
                }
            }

            String fullText = sb.toString();
            assertFalse(fullText.isBlank(), "Streaming transcription should produce text");
            System.out.println("Streaming result: " + fullText);
        }
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"en-US", "de"})
    @EnabledIfEnvironmentVariable(
            named = NEMOTRON_MODEL_ENV,
            matches = ".+",
            disabledReason = NEMOTRON_MISSING)
    void streamingTranscriptionReportsLanguage(String language) throws Exception {
        try (ParakeetModel model = Parakeet.loadModel(nemotronModelPath())) {
            float[] pcm = readWavMono16k(audioPath);
            StringBuilder text = new StringBuilder();
            List<Word> words = new ArrayList<>();
            Set<String> languages = new HashSet<>();

            try (TranscribeStream stream = model.startTranscribeStream(language)) {
                int chunkSize = 1600; // 100 ms at 16 kHz
                for (int offset = 0; offset < pcm.length; offset += chunkSize) {
                    int end = Math.min(offset + chunkSize, pcm.length);
                    TranscribeStreamResult res = stream.feed(Arrays.copyOfRange(pcm, offset, end));
                    if (res.language() != null) {
                        languages.add(res.language());
                    }
                    text.append(res.text());
                    words.addAll(res.words());
                }
                TranscribeStreamResult fin = stream.finish();
                if (fin.language() != null) {
                    languages.add(fin.language());
                }
                text.append(fin.text());
                words.addAll(fin.words());
            }

            assertNoLanguageTags(text.toString(), words);
            assertEquals(Set.of("de".equals(language) ? "de-DE" : "en-US"), languages);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(
            named = NEMOTRON_MODEL_ENV,
            matches = ".+",
            disabledReason = NEMOTRON_MISSING)
    void offlineTranscriptionReportsLanguage() throws Exception {
        try (ParakeetModel model = Parakeet.loadModel(nemotronModelPath());
                ParakeetModel vad = Parakeet.loadModel(vadModelPath)) {
            Transcription recognized = model.transcribe(audioPath);
            assertNoLanguageTags(recognized.text(), recognized.words());
            assertEquals("en-US", recognized.language());

            // With a language hint, the model reports that language
            TranscribeOptions german = TranscribeOptions.builder().language("de").build();
            Transcription hinted = model.transcribe(audioPath, german);
            assertNoLanguageTags(hinted.text(), hinted.words());
            assertEquals("de-DE", hinted.language());
            assertEquals(hinted, model.transcribe(readWavMono16k(audioPath), 16000, german));

            assertEquals(
                    "en-US",
                    model.transcribeWithVad(vad, audioPath, VadOptions.DEFAULT).language());
        }
    }

    private static Path nemotronModelPath() {
        Path path = Path.of(System.getenv(NEMOTRON_MODEL_ENV));
        assertTrue(Files.exists(path), "Nemotron model file must exist at " + path);
        return path;
    }

    private static void assertNoLanguageTags(String text, List<Word> words) {
        assertTrue(text.contains("portrait"), "Unexpected transcript: " + text);
        assertFalse(text.matches("(?s).*<[^>]*>.*"), "Language tag in: " + text);
        assertFalse(text.contains("  "), "Double space in: " + text);

        // The words must be exactly those of the text: no tags, no empty and no missing words
        assertEquals(List.of(text.strip().split(" ")), words.stream().map(Word::text).toList());
    }

    @Test
    @DisabledIfEnvironmentVariable(named = "CI", matches = "true", disabledReason = SLOW_ON_CI)
    void transcribeWithVad() {
        try (ParakeetModel asr = Parakeet.loadModel(modelPath);
                ParakeetModel vad = Parakeet.loadModel(vadModelPath)) {
            Transcription t =
                    asr.transcribeWithVad(
                            vad, audioPath, TranscribeOptions.DEFAULT, VadOptions.DEFAULT);
            assertNotNull(t);
            assertEquals(expectedText, t.text());
        }
    }

    @Test
    @DisabledIfEnvironmentVariable(named = "CI", matches = "true", disabledReason = SLOW_ON_CI)
    void concurrency() throws Exception {
        try (ParakeetModel model = Parakeet.loadModel(modelPath)) {
            int backends = model.setConcurrency(2, 1);
            assertTrue(backends >= 1);

            ExecutorService executor = Executors.newFixedThreadPool(2);
            try {
                Callable<String> task = () -> model.transcribe(audioPath).text();
                List<Future<String>> futures = executor.invokeAll(List.of(task, task));
                for (Future<String> f : futures) {
                    assertEquals(expectedText, f.get());
                }
            } finally {
                executor.shutdown();
            }
        }
    }
}

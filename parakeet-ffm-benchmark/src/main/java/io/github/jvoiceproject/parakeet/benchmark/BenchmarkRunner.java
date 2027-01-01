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
package io.github.jvoiceproject.parakeet.benchmark;

import io.github.jvoiceproject.parakeet.Parakeet;
import io.github.jvoiceproject.parakeet.ParakeetModel;
import io.github.jvoiceproject.parakeet.transcribe.TranscribeOptions;
import io.github.jvoiceproject.parakeet.transcribe.TranscribeStream;
import io.github.jvoiceproject.parakeet.vad.VadOptions;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * Runs the benchmark for one target in its own JVM, as the native library and {@code
 * PARAKEET_DEVICE} are fixed per process. Prints tab-separated result lines for {@link Benchmark}.
 *
 * <p>Arguments: {@code <audio> <durations> <iterations> <work dir> <VAD model or -> <stream model
 * or -> <offline models...>}.
 *
 * @author Florian Hotze - Initial contribution
 */
public final class BenchmarkRunner {

    static final String RESULT_PREFIX = "RESULT\t";
    static final int SAMPLE_RATE = 16000;

    /**
     * Audio longer than this is cut at pauses with the VAD model before transcription, as
     * parakeet.cpp recommends: transcribing it whole degrades some models, e.g. tdt-0.6b-v3.
     */
    static final double MAX_WHOLE_SECONDS = 30;

    /** Gap of low-level noise (about -55 dBFS) between tiled clips, as in parakeet.cpp. */
    private static final double GAP_SECONDS = 0.45;

    private static final int STREAM_CHUNK = SAMPLE_RATE * 160 / 1000;

    private BenchmarkRunner() {}

    /** Audio to transcribe: samples and the same audio as WAV file. */
    private record Audio(String source, float[] pcm, Path wav) {
        double seconds() {
            return pcm.length / (double) SAMPLE_RATE;
        }
    }

    public static void main(String[] args) throws IOException {
        Path audioPath = Path.of(args[0]);
        float[] clip = readWav(audioPath);
        int[] durations =
                Arrays.stream(args[1].split(","))
                        .map(String::trim)
                        .filter(s -> !s.isEmpty())
                        .mapToInt(Integer::parseInt)
                        .toArray();
        int iterations = Integer.parseInt(args[2]);
        Path workDir = Path.of(args[3]);
        String vadModel = args[4];
        String streamModel = args[5];

        Parakeet.loadLibrary();
        result("library", Parakeet.nativeBackend(), Parakeet.version());

        List<Audio> audios = new ArrayList<>();
        audios.add(new Audio("clip", clip, audioPath));
        Files.createDirectories(workDir);
        for (int duration : durations) {
            Path wav = workDir.resolve("tiled-" + duration + "s.wav");
            float[] pcm = tile(clip, duration);
            writeWav(wav, pcm);
            audios.add(new Audio("tiled", pcm, wav));
        }

        ParakeetModel vad = "-".equals(vadModel) ? null : Parakeet.loadModel(Path.of(vadModel));
        try {
            if (vad != null) {
                segment(Path.of(vadModel), vad, audios, iterations);
            }
            for (int i = 6; i < args.length; i++) {
                offline(Path.of(args[i]), vad, audios, iterations);
            }
        } finally {
            if (vad != null) {
                vad.close();
            }
        }
        if (!"-".equals(streamModel)) {
            stream(Path.of(streamModel), clip, iterations);
        }
    }

    private static void offline(
            Path modelPath, ParakeetModel vad, List<Audio> audios, int iterations) {
        String model = modelPath.getFileName().toString();
        long start = System.nanoTime();
        try (ParakeetModel m = Parakeet.loadModel(modelPath)) {
            result("load", model, format(seconds(start)));
            for (Audio audio : audios) {
                boolean useVad = vad != null && audio.seconds() > MAX_WHOLE_SECONDS;
                double[] times = new double[iterations];
                String text = "";
                for (int k = -1; k < iterations; k++) { // k = -1 is the warm-up
                    long s = System.nanoTime();
                    text =
                            useVad
                                    ? m.transcribeWithVad(vad, audio.wav(), VadOptions.DEFAULT)
                                            .text()
                                    : m.transcribe(
                                                    audio.pcm(),
                                                    SAMPLE_RATE,
                                                    TranscribeOptions.DEFAULT)
                                            .text();
                    if (k >= 0) {
                        times[k] = seconds(s);
                    }
                }
                result(
                        "offline",
                        model,
                        audio.source() + (useVad ? ", VAD" : ""),
                        format(audio.seconds()),
                        format(median(times)),
                        Integer.toString(wordCount(text)));
            }
        }
    }

    /** Measures the VAD segmentation alone, as it runs on the same device as the ASR model. */
    private static void segment(
            Path modelPath, ParakeetModel vad, List<Audio> audios, int iterations) {
        for (Audio audio : audios) {
            if (audio.seconds() <= MAX_WHOLE_SECONDS) {
                continue;
            }
            double[] times = new double[iterations];
            int segments = 0;
            for (int k = -1; k < iterations; k++) { // k = -1 is the warm-up
                long s = System.nanoTime();
                segments = vad.segmentSpeech(audio.wav(), VadOptions.DEFAULT).segments().size();
                if (k >= 0) {
                    times[k] = seconds(s);
                }
            }
            result(
                    "vad",
                    modelPath.getFileName().toString(),
                    audio.source(),
                    format(audio.seconds()),
                    format(median(times)),
                    Integer.toString(segments));
        }
    }

    private static void stream(Path modelPath, float[] pcm, int iterations) {
        String model = modelPath.getFileName().toString();
        try (ParakeetModel m = Parakeet.loadModel(modelPath)) {
            double[] times = new double[iterations];
            String text = "";
            for (int k = -1; k < iterations; k++) { // k = -1 is the warm-up
                long s = System.nanoTime();
                StringBuilder sb = new StringBuilder();
                try (TranscribeStream stream = m.startTranscribeStream()) {
                    for (int off = 0; off < pcm.length; off += STREAM_CHUNK) {
                        sb.append(' ')
                                .append(
                                        stream.feed(
                                                        Arrays.copyOfRange(
                                                                pcm,
                                                                off,
                                                                Math.min(
                                                                        pcm.length,
                                                                        off + STREAM_CHUNK)))
                                                .text());
                    }
                    sb.append(' ').append(stream.finish().text());
                }
                if (k >= 0) {
                    times[k] = seconds(s);
                    text = sb.toString();
                }
            }
            int chunks = (pcm.length + STREAM_CHUNK - 1) / STREAM_CHUNK;
            result(
                    "stream",
                    model,
                    "clip",
                    format(pcm.length / (double) SAMPLE_RATE),
                    format(median(times)),
                    Integer.toString(wordCount(text)),
                    format(median(times) * 1000 / chunks));
        }
    }

    /** Repeats the clip, separated by gaps of low-level noise, and cuts it to the duration. */
    static float[] tile(float[] clip, int durationSeconds) {
        float[] out = new float[durationSeconds * SAMPLE_RATE];
        int gap = (int) (GAP_SECONDS * SAMPLE_RATE);
        Random random = new Random(1234);
        int pos = 0;
        while (pos < out.length) {
            int n = Math.min(clip.length, out.length - pos);
            System.arraycopy(clip, 0, out, pos, n);
            pos += n;
            for (int i = 0; i < gap && pos < out.length; i++) {
                out[pos++] = (float) (random.nextGaussian() * 58.0 / 32768.0);
            }
        }
        return out;
    }

    /** Writes a 16 kHz mono 16-bit PCM WAV file. */
    static void writeWav(Path path, float[] pcm) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(44 + pcm.length * 2).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(0x46464952).putInt(36 + pcm.length * 2).putInt(0x45564157); // RIFF, WAVE
        b.putInt(0x20746d66).putInt(16).putShort((short) 1).putShort((short) 1); // fmt, PCM, mono
        b.putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort((short) 2).putShort((short) 16);
        b.putInt(0x61746164).putInt(pcm.length * 2); // data
        for (float sample : pcm) {
            b.putShort((short) Math.round(Math.max(-1f, Math.min(1f, sample)) * 32767));
        }
        Files.write(path, b.array());
    }

    /** Reads a 16 kHz mono 16-bit PCM WAV file. */
    static float[] readWav(Path path) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(Files.readAllBytes(path)).order(ByteOrder.LITTLE_ENDIAN);
        if (b.remaining() < 12 || b.getInt(0) != 0x46464952 || b.getInt(8) != 0x45564157) {
            throw new IOException(path + " is not a WAV file");
        }
        b.position(12);
        boolean formatOk = false;
        while (b.remaining() >= 8) {
            int id = b.getInt();
            int size = b.getInt();
            if (id == 0x20746d66) { // "fmt "
                formatOk =
                        b.getShort(b.position()) == 1 // PCM
                                && b.getShort(b.position() + 2) == 1 // mono
                                && b.getInt(b.position() + 4) == SAMPLE_RATE
                                && b.getShort(b.position() + 14) == 16; // bits per sample
            } else if (id == 0x61746164) { // "data"
                if (!formatOk) {
                    throw new IOException(path + " is not 16 kHz mono 16-bit PCM");
                }
                float[] out = new float[Math.min(size, b.remaining()) / 2];
                for (int i = 0; i < out.length; i++) {
                    out[i] = b.getShort() / 32768f;
                }
                return out;
            }
            b.position(Math.min(b.limit(), b.position() + size + (size & 1)));
        }
        throw new IOException(path + " has no audio data");
    }

    private static int wordCount(String text) {
        String trimmed = text.trim();
        return trimmed.isEmpty() ? 0 : trimmed.split("\\s+").length;
    }

    private static double median(double[] values) {
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        int n = sorted.length;
        return n % 2 == 1 ? sorted[n / 2] : (sorted[n / 2 - 1] + sorted[n / 2]) / 2;
    }

    private static double seconds(long startNanos) {
        return (System.nanoTime() - startNanos) / 1e9;
    }

    private static String format(double value) {
        return String.format(java.util.Locale.ROOT, "%.4f", value);
    }

    private static void result(String kind, String... fields) {
        PrintStream out = System.out;
        out.println(RESULT_PREFIX + kind + "\t" + String.join("\t", fields));
        out.flush();
    }
}

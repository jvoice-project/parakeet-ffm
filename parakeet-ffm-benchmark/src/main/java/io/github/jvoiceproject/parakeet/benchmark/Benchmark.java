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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Benchmarks parakeet-ffm's native backends against each other and prints the results as tables.
 *
 * <p>Each target, {@code backend[:device]}, runs {@link BenchmarkRunner} in its own JVM with the
 * {@code parakeet.backend} system property and the {@code PARAKEET_DEVICE} environment variable
 * set. The first target is the baseline for the speed-up columns.
 *
 * @author Florian Hotze - Initial contribution
 */
public final class Benchmark {

    private static final Pattern USED_DEVICE = Pattern.compile("using device: (\\S+)");
    private static final Pattern DEVICE_NOT_FOUND =
            Pattern.compile("PARAKEET_DEVICE=\\S+ not found");
    private static final Pattern VULKAN_DEVICE =
            Pattern.compile("ggml_vulkan: (\\d+) = (.+?) \\((?:[^()]*)\\)");

    private Benchmark() {}

    /** Result of running all benchmarks for one target. */
    private record TargetResult(
            String target,
            String device,
            String failure,
            String library,
            Map<String, String> loads,
            Map<String, Map<String, Measurement>> offline,
            Map<String, Measurement> stream,
            Map<String, Map<String, Measurement>> vad) {}

    /** One measurement: audio duration, median time, words recognized. */
    private record Measurement(
            String source, double audioSeconds, double seconds, int words, double chunkMs) {
        double rtfx() {
            return audioSeconds / seconds;
        }
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> options = new LinkedHashMap<>();
        for (String arg : args) {
            int eq = arg.indexOf('=');
            options.put(arg.substring(2, eq), arg.substring(eq + 1));
        }
        Path modelDir = Path.of(options.get("model-dir"));
        List<String> models = split(options.get("models"));
        String streamModel = options.getOrDefault("stream-model", "").trim();
        String vadModel = options.getOrDefault("vad-model", "").trim();
        Path audio = Path.of(options.get("audio"));
        Path outputDir = Path.of(options.get("output-dir"));
        Files.createDirectories(outputDir);

        String modelUrl = options.get("model-url");
        List<String> allModels = new ArrayList<>(models);
        for (String model : List.of(streamModel, vadModel)) {
            if (!model.isEmpty()) {
                allModels.add(model);
            }
        }
        for (String model : allModels) {
            download(modelDir.resolve(model), modelUrl == null ? null : modelUrl + "/" + model);
        }
        download(audio, options.get("audio-url"));

        List<TargetResult> results = new ArrayList<>();
        for (String target : split(options.get("targets"))) {
            System.out.println("Benchmarking " + target + " ...");
            List<String> command = new ArrayList<>();
            command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
            command.add("--enable-native-access=ALL-UNNAMED");
            command.add("-cp");
            command.add(System.getProperty("java.class.path"));
            String[] parts = target.split(":", 2);
            command.add("-Dparakeet.backend=" + parts[0]);
            command.add(BenchmarkRunner.class.getName());
            command.add(audio.toString());
            command.add(options.getOrDefault("durations", ""));
            command.add(options.getOrDefault("iterations", "5"));
            command.add(outputDir.resolve("audio").toString());
            command.add(vadModel.isEmpty() ? "-" : modelDir.resolve(vadModel).toString());
            command.add(streamModel.isEmpty() ? "-" : modelDir.resolve(streamModel).toString());
            models.forEach(m -> command.add(modelDir.resolve(m).toString()));

            ProcessBuilder pb = new ProcessBuilder(command);
            if (parts.length > 1) {
                pb.environment().put("PARAKEET_DEVICE", parts[1]);
            } else {
                pb.environment().remove("PARAKEET_DEVICE");
            }
            Path log = outputDir.resolve(target.replace(':', '-') + ".log");
            pb.redirectError(log.toFile());
            Process process = pb.start();
            List<String> lines = readLines(process.getInputStream());
            int exit = process.waitFor();
            results.add(parse(target, lines, exit, Files.readAllLines(log)));
        }

        String report = report(results, audio, vadModel, options.getOrDefault("iterations", "5"));
        System.out.println();
        System.out.println(report);
        Path markdown = outputDir.resolve("results.md");
        Files.writeString(markdown, report);
        System.out.println("Results written to " + markdown);
    }

    private static TargetResult parse(
            String target, List<String> lines, int exit, List<String> stderr) {
        String library = "";
        Map<String, String> loads = new LinkedHashMap<>();
        Map<String, Map<String, Measurement>> offline = new LinkedHashMap<>();
        Map<String, Measurement> stream = new LinkedHashMap<>();
        Map<String, Map<String, Measurement>> vad = new LinkedHashMap<>();
        for (String line : lines) {
            if (!line.startsWith(BenchmarkRunner.RESULT_PREFIX)) {
                continue;
            }
            String[] f = line.split("\t");
            switch (f[1]) {
                case "library" -> library = f[2] + " " + f[3];
                case "load" -> loads.put(f[2], f[3]);
                case "offline" ->
                        offline.computeIfAbsent(f[2], k -> new LinkedHashMap<>())
                                .put(key(f[3], f[4]), measurement(f, 0));
                case "stream" -> stream.put(f[2], measurement(f, Double.parseDouble(f[7])));
                case "vad" ->
                        vad.computeIfAbsent(f[2], k -> new LinkedHashMap<>())
                                .put(key(f[3], f[4]), measurement(f, 0));
                default -> {}
            }
        }

        Map<String, String> vulkanNames = new LinkedHashMap<>();
        String device = "CPU";
        boolean notFound = false;
        String lastError = "";
        for (String line : stderr) {
            Matcher m = VULKAN_DEVICE.matcher(line);
            if (m.find()) {
                vulkanNames.putIfAbsent("Vulkan" + m.group(1), m.group(2).trim());
            }
            m = USED_DEVICE.matcher(line);
            if (m.find()) {
                device = m.group(1);
            }
            notFound |= DEVICE_NOT_FOUND.matcher(line).find();
            if (line.contains("Exception") || line.contains("Error")) {
                lastError = lastError.isEmpty() ? line.trim() : lastError;
            }
        }
        if (vulkanNames.containsKey(device)) {
            device = device + " (" + vulkanNames.get(device) + ")";
        }
        if (notFound) {
            device = device + " - requested device not found!";
        }
        String failure = null;
        if (exit != 0) {
            failure = lastError.isEmpty() ? "exit code " + exit : lastError;
        }
        return new TargetResult(target, device, failure, library, loads, offline, stream, vad);
    }

    private static Measurement measurement(String[] f, double chunkMs) {
        return new Measurement(
                f[3],
                Double.parseDouble(f[4]),
                Double.parseDouble(f[5]),
                Integer.parseInt(f[6]),
                chunkMs);
    }

    private static String key(String source, String audioSeconds) {
        return source + "\t" + audioSeconds;
    }

    private static String report(
            List<TargetResult> results, Path audio, String vadModel, String iterations) {
        StringBuilder sb = new StringBuilder();
        sb.append("# parakeet-ffm benchmark\n\n");
        sb.append("- System: ")
                .append(System.getProperty("os.name"))
                .append(' ')
                .append(System.getProperty("os.version"))
                .append(", ")
                .append(System.getProperty("os.arch"))
                .append(", ")
                .append(cpuName())
                .append(" (")
                .append(Runtime.getRuntime().availableProcessors())
                .append(" threads)\n");
        sb.append("- Java: ").append(System.getProperty("java.vm.name")).append(' ');
        sb.append(System.getProperty("java.version")).append('\n');
        sb.append("- Audio: ")
                .append(audio.getFileName())
                .append(", longer durations tiled from it with 0.45 s noise gaps\n");
        if (!vadModel.isEmpty()) {
            sb.append("- Offline audio longer than ")
                    .append((int) BenchmarkRunner.MAX_WHOLE_SECONDS)
                    .append(" s is cut at pauses with ")
                    .append(vadModel)
                    .append(" (VAD), as parakeet.cpp recommends\n");
        }
        sb.append("- Time: median of ")
                .append(iterations)
                .append(" runs after a warm-up; RTFx: seconds of audio per second\n\n");

        sb.append("## Targets\n\n");
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("Target", "Library", "Device", "Status"));
        for (TargetResult r : results) {
            rows.add(
                    List.of(
                            r.target(),
                            r.library(),
                            r.failure() == null ? r.device() : "",
                            r.failure() == null ? "ok" : "failed: " + r.failure()));
        }
        table(sb, rows, false);
        List<TargetResult> ok = results.stream().filter(r -> r.failure() == null).toList();
        if (ok.isEmpty()) {
            return sb.toString();
        }

        Set<String> models = new LinkedHashSet<>();
        ok.forEach(r -> models.addAll(r.offline().keySet()));
        for (String model : models) {
            sb.append("\n## Offline: ").append(model).append("\n\n");
            Set<String> keys = new LinkedHashSet<>();
            ok.forEach(r -> keys.addAll(r.offline().getOrDefault(model, Map.of()).keySet()));
            rows = new ArrayList<>();
            List<String> header = new ArrayList<>(List.of("Audio"));
            ok.forEach(r -> header.add(r.target()));
            for (int i = 1; i < ok.size(); i++) {
                header.add(ok.get(i).target() + " vs " + ok.get(0).target());
            }
            header.add("Words");
            rows.add(header);
            List<String> load = new ArrayList<>(List.of("model load"));
            ok.forEach(r -> load.add(seconds(r.loads().get(model))));
            for (int i = 1; i < ok.size(); i++) {
                load.add("");
            }
            load.add("");
            rows.add(load);
            for (String key : keys) {
                List<Measurement> ms =
                        ok.stream()
                                .map(r -> r.offline().getOrDefault(model, Map.of()).get(key))
                                .toList();
                rows.add(measurementRow(ms));
            }
            table(sb, rows, true);
        }

        Set<String> vadModels = new LinkedHashSet<>();
        ok.forEach(r -> vadModels.addAll(r.vad().keySet()));
        for (String model : vadModels) {
            sb.append("\n## VAD segmentation, included in the VAD rows above: ")
                    .append(model)
                    .append("\n\n");
            Set<String> keys = new LinkedHashSet<>();
            ok.forEach(r -> keys.addAll(r.vad().getOrDefault(model, Map.of()).keySet()));
            rows = new ArrayList<>();
            List<String> header = new ArrayList<>(List.of("Audio"));
            ok.forEach(r -> header.add(r.target()));
            for (int i = 1; i < ok.size(); i++) {
                header.add(ok.get(i).target() + " vs " + ok.get(0).target());
            }
            header.add("Segments");
            rows.add(header);
            for (String key : keys) {
                rows.add(
                        measurementRow(
                                ok.stream()
                                        .map(r -> r.vad().getOrDefault(model, Map.of()).get(key))
                                        .toList()));
            }
            table(sb, rows, true);
        }

        Set<String> streamModels = new LinkedHashSet<>();
        ok.forEach(r -> streamModels.addAll(r.stream().keySet()));
        for (String model : streamModels) {
            sb.append("\n## Streaming (160 ms chunks): ").append(model).append("\n\n");
            rows = new ArrayList<>();
            List<String> header = new ArrayList<>(List.of("Audio"));
            ok.forEach(r -> header.add(r.target()));
            for (int i = 1; i < ok.size(); i++) {
                header.add(ok.get(i).target() + " vs " + ok.get(0).target());
            }
            header.add("Words");
            rows.add(header);
            List<Measurement> ms = ok.stream().map(r -> r.stream().get(model)).toList();
            rows.add(measurementRow(ms));
            List<String> perChunk = new ArrayList<>(List.of("per chunk"));
            ms.forEach(
                    m ->
                            perChunk.add(
                                    m == null
                                            ? "-"
                                            : String.format(Locale.ROOT, "%.1f ms", m.chunkMs())));
            for (int i = 1; i < ok.size(); i++) {
                perChunk.add("");
            }
            perChunk.add("");
            rows.add(perChunk);
            table(sb, rows, true);
        }
        return sb.toString();
    }

    private static List<String> measurementRow(List<Measurement> ms) {
        Measurement any = ms.stream().filter(m -> m != null).findFirst().orElseThrow();
        List<String> row = new ArrayList<>();
        row.add(
                String.format(Locale.ROOT, "%.1f s", any.audioSeconds())
                        + ("clip".equals(any.source())
                                ? ""
                                : " (" + any.source().replace("clip, ", "") + ")"));
        for (Measurement m : ms) {
            row.add(
                    m == null
                            ? "-"
                            : String.format(Locale.ROOT, "%.3f s (%.1fx)", m.seconds(), m.rtfx()));
        }
        Measurement base = ms.get(0);
        for (int i = 1; i < ms.size(); i++) {
            Measurement m = ms.get(i);
            row.add(
                    base == null || m == null
                            ? "-"
                            : String.format(Locale.ROOT, "%.1fx", base.seconds() / m.seconds()));
        }
        Set<Integer> words = new LinkedHashSet<>();
        ms.stream().filter(m -> m != null).forEach(m -> words.add(m.words()));
        row.add(
                words.size() == 1
                        ? words.iterator().next().toString()
                        : String.join(" / ", words.stream().map(String::valueOf).toList())
                                + " (differ!)");
        return row;
    }

    /**
     * Appends a Markdown table, padded so it also reads well as plain text. Numeric tables align
     * all but the first column to the right.
     */
    private static void table(StringBuilder sb, List<List<String>> rows, boolean numeric) {
        int columns = rows.get(0).size();
        int[] widths = new int[columns];
        for (List<String> row : rows) {
            for (int c = 0; c < columns; c++) {
                widths[c] = Math.max(widths[c], row.get(c).length());
            }
        }
        for (int r = 0; r < rows.size(); r++) {
            sb.append('|');
            for (int c = 0; c < columns; c++) {
                String cell = rows.get(r).get(c);
                boolean right = numeric && r > 0 && c > 0;
                sb.append(' ')
                        .append(right ? pad(cell, widths[c], true) : pad(cell, widths[c], false))
                        .append(" |");
            }
            sb.append('\n');
            if (r == 0) {
                sb.append('|');
                for (int c = 0; c < columns; c++) {
                    boolean rightAligned = numeric && c > 0;
                    sb.append(rightAligned ? "-" : ":")
                            .append("-".repeat(widths[c]))
                            .append(rightAligned ? ":" : "-")
                            .append('|');
                }
                sb.append('\n');
            }
        }
    }

    private static String pad(String s, int width, boolean left) {
        String fill = " ".repeat(width - s.length());
        return left ? fill + s : s + fill;
    }

    private static String seconds(String value) {
        return value == null
                ? "-"
                : String.format(Locale.ROOT, "%.3f s", Double.parseDouble(value));
    }

    private static String cpuName() {
        try {
            Path cpuinfo = Path.of("/proc/cpuinfo");
            if (Files.isReadable(cpuinfo)) {
                for (String line : Files.readAllLines(cpuinfo)) {
                    if (line.startsWith("model name")) {
                        return line.substring(line.indexOf(':') + 1).trim();
                    }
                }
            }
            if (System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("mac")) {
                Process p = new ProcessBuilder("sysctl", "-n", "machdep.cpu.brand_string").start();
                List<String> out = readLines(p.getInputStream());
                if (p.waitFor() == 0 && !out.isEmpty()) {
                    return out.get(0).trim();
                }
            }
        } catch (IOException | InterruptedException e) {
            // fall through
        }
        String env = System.getenv("PROCESSOR_IDENTIFIER"); // Windows
        return env != null ? env : "unknown CPU";
    }

    private static List<String> readLines(InputStream in) throws IOException {
        List<String> lines = new ArrayList<>();
        try (BufferedReader reader =
                new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                lines.add(line);
            }
        }
        return lines;
    }

    /** Downloads the file from the URL unless it exists already. */
    private static void download(Path file, String url) throws IOException, InterruptedException {
        if (Files.exists(file)) {
            return;
        }
        if (url == null || url.isBlank()) {
            throw new IOException(file + " does not exist and no download URL is given");
        }
        System.out.println("Downloading " + url + " to " + file + " ...");
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path part = file.resolveSibling(file.getFileName() + ".part");
        HttpClient client =
                HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
        HttpResponse<Path> response =
                client.send(
                        HttpRequest.newBuilder(URI.create(url)).build(),
                        HttpResponse.BodyHandlers.ofFile(part));
        if (response.statusCode() != 200) {
            Files.deleteIfExists(part);
            throw new IOException("Downloading " + url + " failed: HTTP " + response.statusCode());
        }
        Files.move(part, file, StandardCopyOption.REPLACE_EXISTING);
    }

    private static List<String> split(String value) {
        List<String> out = new ArrayList<>();
        if (value != null) {
            for (String s : value.split(",")) {
                if (!s.isBlank()) {
                    out.add(s.trim());
                }
            }
        }
        return out;
    }
}

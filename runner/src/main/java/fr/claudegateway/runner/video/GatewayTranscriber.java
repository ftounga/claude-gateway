package fr.claudegateway.runner.video;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.runner.teams.LocalTool;
import fr.claudegateway.runner.teams.LocalToolchain;
import fr.claudegateway.runner.teams.ProcessRunner;
import fr.claudegateway.runner.teams.ToolchainUnavailableException;

/**
 * <b>Transcrire par la gateway</b> (F-309 / SF-309-01) : le service qui transcrit déjà les dictées de
 * l'utilisateur, pour un poste sans moteur local — rien à installer.
 *
 * <p>{@code ffmpeg} (rapatrié tout seul) réencode le son en mp3 mono 16 kHz, par tranches de
 * {@value #PART_SECONDS} secondes ; chaque tranche est transcrite, puis ses instants sont recalés sur le
 * fichier entier. <b>Une tranche manquante fait échouer le tout</b> : une transcription trouée sans le dire
 * serait pire qu'un échec.</p>
 */
public final class GatewayTranscriber implements VideoTranscriber {

    static final int PART_SECONDS = 600;
    static final long EXTRACTION_TIMEOUT_MS = 1_800_000L;
    static final int ATTEMPTS = 2;

    private static final ObjectMapper JSON = new ObjectMapper();

    /** Une réplique d'une tranche, en secondes depuis le début de cette tranche. */
    record Segment(double start, String text) {
    }

    /** Envoie une tranche et rend ses répliques. */
    @FunctionalInterface
    interface Uplink {
        List<Segment> send(byte[] mp3) throws IOException;
    }

    /** Un refus que réessayer ne changera pas. */
    static final class Refused extends IOException {
        private static final long serialVersionUID = 1L;

        Refused(String message) {
            super(message);
        }
    }

    private final LocalToolchain toolchain;
    private final ProcessRunner processes;
    private final Uplink uplink;

    GatewayTranscriber(LocalToolchain toolchain, ProcessRunner processes, Uplink uplink) {
        this.toolchain = toolchain;
        this.processes = processes;
        this.uplink = uplink;
    }

    public static GatewayTranscriber over(LocalToolchain toolchain, ProcessRunner processes,
            Supplier<HttpClient> http, String gatewayBaseUrl, Supplier<String> token) {
        return new GatewayTranscriber(toolchain, processes, http(http, gatewayBaseUrl, token));
    }

    @Override
    public Transcribed transcribe(Path source, Path dir) {
        Path parts = dir.resolve(".son");
        try {
            Path ffmpeg = toolchain.require(LocalTool.ffmpeg());
            clean(parts);
            Files.createDirectories(parts);
            ProcessRunner.ProcessResult result =
                    processes.run(command(ffmpeg, source, parts), parts, EXTRACTION_TIMEOUT_MS);
            if (!result.succeeded()) {
                throw new Unavailable(result.timedOut()
                        ? "l'extraction du son a dépassé le délai et a été arrêtée"
                        : "ffmpeg n'a pas pu tirer de son de ce fichier", result.tail());
            }
            List<Path> files = list(parts);
            if (files.isEmpty()) {
                throw new Unavailable("ce fichier ne porte aucun son exploitable", "");
            }
            List<TimedTranscript.Line> lines = new ArrayList<>();
            for (int index = 0; index < files.size(); index++) {
                double offset = (double) index * PART_SECONDS;
                for (Segment segment : send(files.get(index), index + 1, files.size())) {
                    lines.add(new TimedTranscript.Line(offset + segment.start(), "", segment.text()));
                }
            }
            return new Transcribed(List.copyOf(lines), write(dir.resolve("transcript.txt"), lines));
        } catch (ToolchainUnavailableException e) {
            throw new Unavailable(e.getMessage(), e.remedy());
        } catch (IOException e) {
            throw new Unavailable("le son n'a pas pu être préparé ou écrit sur ce poste", String.valueOf(e.getMessage()));
        } finally {
            clean(parts);
        }
    }

    private List<Segment> send(Path part, int number, int total) throws IOException {
        byte[] mp3 = Files.readAllBytes(part);
        IOException last = null;
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            try {
                return uplink.send(mp3);
            } catch (Refused e) {
                last = e;
                break;
            } catch (IOException e) {
                last = e;
            }
        }
        throw new Unavailable("la transcription de la partie " + number + " sur " + total + " a échoué : "
                + last.getMessage(), "relance video_images avec restart à true dans un moment ; rien n'est à installer");
    }

    /** Argument par argument, jamais par un shell. */
    static List<String> command(Path ffmpeg, Path source, Path parts) {
        return List.of(ffmpeg.toAbsolutePath().toString(), "-hide_banner", "-nostdin", "-y",
                "-i", source.toAbsolutePath().toString(),
                "-map", "0:a:0", "-ac", "1", "-ar", "16000", "-c:a", "libmp3lame", "-b:a", "48k",
                "-f", "segment", "-segment_time", Integer.toString(PART_SECONDS), "-reset_timestamps", "1",
                parts.toAbsolutePath().resolve("part-%04d.mp3").toString());
    }

    private static List<Path> list(Path parts) throws IOException {
        try (Stream<Path> stream = Files.list(parts)) {
            return stream.filter(path -> path.getFileName().toString().endsWith(".mp3")).sorted().toList();
        }
    }

    private static Path write(Path file, List<TimedTranscript.Line> lines) throws IOException {
        StringBuilder text = new StringBuilder("Transcription automatique (service des dictées de l'application) — "
                + "sans locuteurs, à relire.\n\n");
        for (TimedTranscript.Line line : lines) {
            text.append('[').append(VideoJob.clock(line.offsetSeconds())).append("] ").append(line.text()).append('\n');
        }
        return Files.writeString(file, text.toString(), StandardCharsets.UTF_8);
    }

    private static void clean(Path parts) {
        if (!Files.isDirectory(parts)) {
            return;
        }
        try (Stream<Path> stream = Files.list(parts)) {
            for (Path path : stream.toList()) {
                Files.deleteIfExists(path);
            }
            Files.deleteIfExists(parts);
        } catch (IOException ignored) {
            // Une tranche qui résiste reste sur le poste ; elle est réécrite à la prochaine demande.
        }
    }

    // ------------------------------------------------------------------ le réseau

    private static Uplink http(Supplier<HttpClient> http, String gatewayBaseUrl, Supplier<String> token) {
        String base = gatewayBaseUrl.endsWith("/")
                ? gatewayBaseUrl.substring(0, gatewayBaseUrl.length() - 1) : gatewayBaseUrl;
        return mp3 -> {
            String current = token.get();
            if (current == null || current.isBlank()) {
                throw new Refused("ce poste n'est pas apparié à l'application");
            }
            HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/runner/transcription"))
                    .timeout(Duration.ofMinutes(5))
                    .header("X-Runner-Token", current)
                    .header("Content-Type", "audio/mpeg")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(mp3)).build();
            HttpResponse<String> response;
            try {
                response = http.get().send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Refused("envoi interrompu");
            }
            if (response.statusCode() == 200) {
                return parse(response.body());
            }
            String message = "l'application a répondu HTTP " + response.statusCode() + error(response.body());
            throw response.statusCode() == 502 || response.statusCode() == 504
                    ? new IOException(message) : new Refused(message);
        };
    }

    static List<Segment> parse(String body) throws IOException {
        JsonNode segments = JSON.readTree(body).get("segments");
        if (segments == null || !segments.isArray()) {
            throw new Refused("réponse de transcription illisible");
        }
        List<Segment> read = new ArrayList<>();
        for (JsonNode node : segments) {
            String text = node.path("text").asText("").strip();
            if (!text.isEmpty()) {
                read.add(new Segment(Math.max(0d, node.path("start").asDouble()), text));
            }
        }
        return read;
    }

    private static String error(String body) {
        try {
            String text = JSON.readTree(body).path("error").asText("");
            return text.isBlank() ? "" : " (" + text + ")";
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }
}

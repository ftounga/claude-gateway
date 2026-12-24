package fr.claudegateway.runner.video;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sun.net.httpserver.HttpServer;

import fr.claudegateway.runner.teams.LocalToolchain;
import fr.claudegateway.runner.teams.ProcessRunner;
import fr.claudegateway.runner.teams.TeamsWorkFolder;
import fr.claudegateway.runner.teams.VideoFixtures;

/** F-309 / SF-309-01 : le son d'un poste sans moteur local, transcrit par la gateway. */
class GatewayTranscriberTest {

    @TempDir
    Path home;

    /** ffmpeg simulé : écrit {@code count} tranches à la place du motif de sortie. */
    private static ProcessRunner parts(int count) {
        return (command, dir, timeout) -> {
            Path pattern = Path.of(command.get(command.size() - 1));
            for (int index = 0; index < count; index++) {
                Files.writeString(pattern.resolveSibling(String.format("part-%04d.mp3", index)), "p" + index);
            }
            return new ProcessRunner.ProcessResult(0, List.of(), List.of(), false);
        };
    }

    private GatewayTranscriber transcriber(ProcessRunner processes, GatewayTranscriber.Uplink uplink)
            throws IOException {
        return new GatewayTranscriber(VideoFixtures.ffmpegOnly(home), processes, uplink);
    }

    @Test
    void les_instants_de_chaque_tranche_sont_recales_sur_le_fichier() throws IOException {
        Path out = home.resolve("out");
        VideoTranscriber.Transcribed result = transcriber(parts(2),
                mp3 -> List.of(new GatewayTranscriber.Segment(5.0, new String(mp3, StandardCharsets.UTF_8))))
                .transcribe(home.resolve("memo.m4a"), out);

        assertEquals(List.of(5.0, 605.0), result.lines().stream().map(TimedTranscript.Line::offsetSeconds).toList());
        String text = Files.readString(result.readable());
        assertTrue(text.contains("[00:00:05] p0"), text);
        assertTrue(text.contains("[00:10:05] p1"), text);
        assertFalse(Files.exists(out.resolve(".son")), "les tranches sont effacées");
    }

    @Test
    void une_tranche_perdue_fait_echouer_le_tout_apres_une_seconde_tentative() throws IOException {
        AtomicInteger calls = new AtomicInteger();
        GatewayTranscriber transcriber = transcriber(parts(2), mp3 -> {
            calls.incrementAndGet();
            if (new String(mp3, StandardCharsets.UTF_8).equals("p1")) {
                throw new IOException("HTTP 502");
            }
            return List.of(new GatewayTranscriber.Segment(0, "bonjour"));
        });

        VideoTranscriber.Unavailable error = assertThrows(VideoTranscriber.Unavailable.class,
                () -> transcriber.transcribe(home.resolve("memo.m4a"), home.resolve("out")));

        assertTrue(error.getMessage().contains("partie 2 sur 2"), error.getMessage());
        assertEquals(3, calls.get());
        assertFalse(Files.exists(home.resolve("out/transcript.txt")), "rien de tronqué");
    }

    @Test
    void sans_moteur_local_on_passe_par_lautre_et_sinon_rien_ne_part() {
        VideoTranscriber.Transcribed done = new VideoTranscriber.Transcribed(List.of(), home);
        assertSame(done, VideoTranscriber.none().orElse((video, dir) -> done).transcribe(home, home));
        assertSame(done, ((VideoTranscriber) (video, dir) -> done).orElse((video, dir) -> {
            throw new AssertionError("le moteur local a répondu : rien ne doit partir");
        }).transcribe(home, home));
    }

    /** La preuve réelle : un vrai ffmpeg, un vrai m4a, un vrai HTTP. Sautée là où ffmpeg manque (CI). */
    @Test
    void un_vrai_m4a_part_en_mp3_avec_le_jeton() throws Exception {
        Path m4a = home.resolve("memo avec espace.m4a");
        ProcessRunner real = ProcessRunner.real();
        boolean made;
        try {
            made = real.run(List.of("ffmpeg", "-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=605",
                    "-c:a", "aac", m4a.toString()), home, TimeUnit.MINUTES.toMillis(1)).succeeded();
        } catch (IOException e) {
            made = false;
        }
        Assumptions.assumeTrue(made, "ffmpeg absent de cette machine");
        AtomicReference<String> token = new AtomicReference<>();
        AtomicReference<byte[]> first = new AtomicReference<>();
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/runner/transcription", exchange -> {
            token.set(exchange.getRequestHeaders().getFirst("X-Runner-Token"));
            first.compareAndSet(null, exchange.getRequestBody().readAllBytes());
            calls.incrementAndGet();
            byte[] body = "{\"segments\":[{\"start\":1.5,\"end\":2,\"text\":\" été \"}],\"language\":\"fr\"}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            VideoTranscriber.Transcribed result = GatewayTranscriber.over(
                    new LocalToolchain(new TeamsWorkFolder(home), real, message -> { }), real,
                    HttpClient::newHttpClient, "http://127.0.0.1:" + server.getAddress().getPort() + "/api/",
                    () -> "jeton").transcribe(m4a, home.resolve("out"));
            assertEquals(2, calls.get(), "605 s = deux tranches");
            assertEquals("jeton", token.get());
            assertTrue(first.get().length > 1_000_000 && first.get().length < 5_000_000, "" + first.get().length);
            assertEquals(601.5, result.lines().get(1).offsetSeconds());
            assertEquals("été", result.lines().get(0).text());
        } finally {
            server.stop(0);
        }
    }
}

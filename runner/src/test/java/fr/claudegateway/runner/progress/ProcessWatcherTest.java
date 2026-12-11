package fr.claudegateway.runner.progress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** La remontée runner → gateway (F-293 / SF-293-02) : seulement si ça change, battement, repli d'une vieille gateway. */
class ProcessWatcherTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path root;

    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-09T10:00:00Z"));
    private final List<String> sent = new ArrayList<>();
    private final AtomicInteger status = new AtomicInteger(200);

    private ProcessWatcher watcher(List<TrackedProcess> background) {
        ProgressFiles files = new ProgressFiles(root, now::get, pid -> true);
        return new ProcessWatcher(files, () -> background, json -> {
            sent.add(json);
            return status.get();
        }, now::get, s -> { });
    }

    @Test
    void poussePuisSeTaitTantQueRienNeChange() throws Exception {
        Files.createDirectories(root.resolve("toolu_1"));
        Files.writeString(root.resolve("toolu_1/audit.jsonl"), "{\"total\":4}\n{\"done\":1}\n");
        ProcessWatcher w = watcher(List.of());

        assertTrue(w.tick());
        JsonNode body = MAPPER.readTree(sent.get(0));
        assertEquals("file:toolu_1/audit", body.path("processes").get(0).path("key").asText());
        assertEquals("toolu_1", body.path("processes").get(0).path("callId").asText());
        assertEquals(1.0, body.path("processes").get(0).path("done").asDouble());

        now.set(now.get().plusSeconds(5));
        assertFalse(w.tick(), "rien n'a changé");

        Files.writeString(root.resolve("toolu_1/audit.jsonl"), "{\"done\":2}\n", java.nio.file.StandardOpenOption.APPEND);
        now.set(now.get().plusSeconds(5));
        assertTrue(w.tick(), "une ligne de plus : on pousse");
    }

    @Test
    void battementToutesLesMinutesTantQuUnProcessEstMontre() throws Exception {
        Files.writeString(root.resolve("x.jsonl"), "{\"done\":1}\n");
        ProcessWatcher w = watcher(List.of());
        assertTrue(w.tick());
        now.set(now.get().plusSeconds(30));
        assertFalse(w.tick());
        now.set(now.get().plusSeconds(31));
        assertTrue(w.tick(), "battement à 60 s");
    }

    @Test
    void rienASuivreUnSeulInstantaneVide() {
        ProcessWatcher w = watcher(List.of());
        assertTrue(w.tick());
        assertEquals("{\"processes\":[]}", sent.get(0));
        now.set(now.get().plusSeconds(120));
        assertFalse(w.tick(), "pas de battement à vide");
    }

    @Test
    void vieilleGatewaySansLaRouteOnAttendDixMinutes() {
        status.set(404);
        ProcessWatcher w = watcher(List.of());
        assertFalse(w.tick());
        now.set(now.get().plusSeconds(60));
        assertFalse(w.tick());
        assertEquals(1, sent.size(), "on ne martèle pas une gateway qui ne connaît pas la route");
        status.set(200);
        now.set(now.get().plusSeconds(600));
        assertTrue(w.tick());
    }

    @Test
    void echecReseauReessaiAuReleveSuivant() {
        status.set(503);
        ProcessWatcher w = watcher(List.of());
        assertFalse(w.tick());
        status.set(200);
        now.set(now.get().plusSeconds(5));
        assertTrue(w.tick());
    }

    @Test
    void commandesDeFondEnCoursDAbordEtBornees() {
        List<TrackedProcess> many = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            many.add(new TrackedProcess("bg:bash_" + i + "@1", "BACKGROUND", "c" + i, null,
                    i == 39 ? "RUNNING" : "DONE", ProgressState.EMPTY, 0, now.get(), now.get().minusSeconds(i), null,
                    List.of()));
        }
        List<TrackedProcess> snapshot = watcher(many).snapshot();
        assertEquals(ProcessWatcher.MAX_ENTRIES, snapshot.size());
        assertEquals("bg:bash_39@1", snapshot.get(0).key(), "en cours d'abord");
    }
}

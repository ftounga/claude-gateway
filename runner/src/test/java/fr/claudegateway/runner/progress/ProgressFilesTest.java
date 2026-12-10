package fr.claudegateway.runner.progress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Les fichiers de progression du poste (F-293 / SF-293-02) : sujet par dossier d'appel, état, ménage. */
class ProgressFilesTest {

    @TempDir
    Path root;

    private Instant now = Instant.parse("2026-12-09T10:00:00Z");

    private ProgressFiles files(boolean pidAlive) {
        return new ProgressFiles(root, () -> now, pid -> pidAlive);
    }

    private Path write(String relative, String content, Instant modified) throws Exception {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        Files.setLastModifiedTime(file, FileTime.from(modified));
        return file;
    }

    @Test
    void fichierDUnAppelPorteSonIdentifiant() throws Exception {
        write("toolu_abc/audit-aws.jsonl", "{\"name\":\"Audit AWS\",\"total\":43}\n{\"done\":12,\"step\":\"IAM\"}\n",
                now.minusSeconds(10));
        List<TrackedProcess> scanned = files(true).scan();
        assertEquals(1, scanned.size());
        TrackedProcess p = scanned.get(0);
        assertEquals("file:toolu_abc/audit-aws", p.key());
        assertEquals("toolu_abc", p.callId());
        assertEquals("Audit AWS", p.name());
        assertEquals("RUNNING", p.state());
        assertEquals(12.0, p.progress().done());
        assertEquals("FILE", p.source());
    }

    @Test
    void fichierLanceALaMainNAPasDAppel() throws Exception {
        write("collecte.jsonl", "{\"done\":1}\n", now.minusSeconds(5));
        TrackedProcess p = files(true).scan().get(0);
        assertEquals("file:-/collecte", p.key());
        assertNull(p.callId());
        assertEquals("collecte", p.name(), "sans name, le nom du fichier");
    }

    @Test
    void etatsDeclaresEtPerdu() throws Exception {
        write("a/fini.jsonl", "{\"state\":\"done\",\"exit\":0}\n", now.minusSeconds(30));
        write("a/echec.jsonl", "{\"state\":\"failed\",\"exit\":3}\n", now.minusSeconds(30));
        write("a/mort.jsonl", "{\"pid\":999999}\n", now.minus(Duration.ofMinutes(5)));
        write("a/vivant-muet.jsonl", "{\"pid\":999999}\n", now.minusSeconds(30));
        List<TrackedProcess> scanned = files(false).scan();
        assertEquals("DONE", find(scanned, "fini").state());
        assertEquals("FAILED", find(scanned, "echec").state());
        TrackedProcess dead = find(scanned, "mort");
        assertEquals("LOST", dead.state());
        assertTrue(dead.progress().msg().contains("999999"));
        assertEquals("RUNNING", find(scanned, "vivant-muet").state(), "pid mort depuis peu : on attend 2 min");
    }

    @Test
    void sansPidJamaisPerduSeulementSilencieux() throws Exception {
        write("a/muet.jsonl", "{\"done\":1}\n", now.minus(Duration.ofHours(3)));
        assertEquals("RUNNING", files(false).scan().get(0).state());
    }

    @Test
    void vieuxFichiersNonMontres() throws Exception {
        write("a/vieux.jsonl", "{\"done\":1}\n", now.minus(Duration.ofDays(2)));
        assertTrue(files(true).scan().isEmpty());
    }

    @Test
    void journalDeclareDonneLesDernieresLignes() throws Exception {
        Path log = root.resolve("audit.log");
        Files.writeString(log, "l1\nl2\n\u001B[32mvert\u001B[0m\nl4\nl5\nl6\nl7\nl8\nl9\nl10\n");
        write("a/x.jsonl", "{\"log\":\"" + log.toString().replace("\\", "\\\\") + "\"}\n", now.minusSeconds(5));
        List<String> tail = files(true).scan().get(0).tail();
        assertEquals(8, tail.size());
        assertEquals("vert", tail.get(0), "séquences de couleur retirées");
        assertEquals("l10", tail.get(7));
    }

    @Test
    void nomsEtDossiersHorsFormeNeCassentRien() throws Exception {
        write("pas un appel!/x.jsonl", "{\"done\":1}\n", now);
        write("a/fichier avec espace.jsonl", "{\"done\":1}\n", now);
        write("a/autre.txt", "{\"done\":1}\n", now);
        List<TrackedProcess> scanned = files(true).scan();
        assertEquals(1, scanned.size());
        assertEquals("file:a/fichier_avec_espace", scanned.get(0).key());
    }

    @Test
    void lectureParLaFinDUnGrosFichier() throws Exception {
        StringBuilder big = new StringBuilder("{\"name\":\"Gros\",\"total\":100000}\n");
        for (int i = 0; i < 20_000; i++) {
            big.append("{\"done\":").append(i).append("}\n");
        }
        write("a/gros.jsonl", big.toString(), now);
        TrackedProcess p = files(true).scan().get(0);
        assertEquals(19_999.0, p.progress().done());
        assertNull(p.progress().total(), "au-delà de 64 Ko, la tête n'est plus lue — le script répète son total");
    }

    @Test
    void menage() throws Exception {
        write("a/fini-vieux.jsonl", "{\"state\":\"done\"}\n", now.minus(Duration.ofDays(8)));
        write("a/encours-vieux.jsonl", "{\"done\":1}\n", now.minus(Duration.ofDays(8)));
        write("a/tres-vieux.jsonl", "{\"done\":1}\n", now.minus(Duration.ofDays(31)));
        Path empty = root.resolve("vide");
        Files.createDirectories(empty);
        Files.setLastModifiedTime(empty, FileTime.from(now.minus(Duration.ofDays(2))));
        files(true).clean();
        assertFalse(Files.exists(root.resolve("a/fini-vieux.jsonl")));
        assertTrue(Files.exists(root.resolve("a/encours-vieux.jsonl")));
        assertFalse(Files.exists(root.resolve("a/tres-vieux.jsonl")));
        assertFalse(Files.exists(empty));
    }

    @Test
    void racineAbsenteRendRien() {
        assertTrue(new ProgressFiles(root.resolve("absente"), () -> now, pid -> true).scan().isEmpty());
    }

    private static TrackedProcess find(List<TrackedProcess> list, String name) {
        return list.stream().filter(p -> p.key().endsWith("/" + name)).findFirst().orElseThrow();
    }
}

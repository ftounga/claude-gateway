package fr.claudegateway.runner.process;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

/** F-308 / SF-308-02 — note de fin de tour : les tâches de fond encore en cours, pour ne pas finir en silence. */
class ProcessDigestTurnNoteTest {

    private static final OffsetDateTime NOW = OffsetDateTime.of(2026, 12, 23, 16, 0, 0, 0, ZoneOffset.UTC);

    private static BackgroundProcessView view(String name, String state, Duration age, Duration silent) {
        return new BackgroundProcessView(UUID.randomUUID(), UUID.randomUUID(), "EDENRED", UUID.randomUUID(), "Audit",
                name, "BACKGROUND", state, null, null, null, null, null, null, List.of(),
                NOW.minus(age), NOW.minus(silent), "RUNNING".equals(state) ? null : NOW);
    }

    @Test
    void listeLesTachesEnCoursAvecDuree() {
        String note = ProcessDigest.turnNote(List.of(
                view("Relevé WAF", "RUNNING", Duration.ofMinutes(12), Duration.ofSeconds(20))), NOW);
        assertThat(note).contains("1 tâche de fond encore en cours :")
                .contains("- Relevé WAF — en cours — depuis 12 min");
    }

    @Test
    void marqueSilencieuxAuDelaDeCinqMinutes() {
        String note = ProcessDigest.turnNote(List.of(
                view("aws sso login", "RUNNING", Duration.ofMinutes(8), Duration.ofMinutes(8))), NOW);
        assertThat(note).contains("aws sso login — en cours, silencieux depuis 8 min");
    }

    @Test
    void ignoreLesTachesTerminees() {
        String note = ProcessDigest.turnNote(List.of(
                view("Build", "DONE", Duration.ofMinutes(3), Duration.ZERO),
                view("Scan", "FAILED", Duration.ofMinutes(3), Duration.ZERO),
                view("Vieux", "KILLED", Duration.ofMinutes(3), Duration.ZERO)), NOW);
        assertThat(note).isEmpty();
    }

    @Test
    void videQuandAucuneTache() {
        assertThat(ProcessDigest.turnNote(List.of(), NOW)).isEmpty();
    }

    @Test
    void plafonneACinqPuisResumeLeReste() {
        List<BackgroundProcessView> running = IntStream.rangeClosed(1, 7)
                .mapToObj(i -> view("tâche " + i, "RUNNING", Duration.ofMinutes(i), Duration.ofSeconds(5)))
                .toList();
        String note = ProcessDigest.turnNote(running, NOW);
        assertThat(note).contains("7 tâches de fond encore en cours :")
                .contains("- tâche 1 —").contains("- tâche 5 —")
                .contains("… (2 de plus)")
                .doesNotContain("- tâche 6 —");
    }
}

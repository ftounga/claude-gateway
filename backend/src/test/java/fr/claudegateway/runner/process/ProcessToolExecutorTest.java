package fr.claudegateway.runner.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.atelier.Workspace;

/** {@code process_status} (F-293 / SF-293-03) : périmètre du terminal possédé, filtre, texte calculé. */
class ProcessToolExecutorTest {

    private static final OffsetDateTime NOW = OffsetDateTime.of(2026, 12, 9, 10, 0, 0, 0, ZoneOffset.UTC);
    private final UUID userId = UUID.randomUUID();
    private final UUID hostId = UUID.randomUUID();
    private final UUID workspaceId = UUID.randomUUID();
    private final BackgroundProcessService service = mock(BackgroundProcessService.class);
    private final ProcessToolExecutor executor =
            new ProcessToolExecutor(service, Clock.fixed(Instant.from(NOW), ZoneOffset.UTC));

    private Workspace workspace(UUID owner) {
        Workspace w = new Workspace();
        w.setId(workspaceId);
        w.setUserId(owner);
        w.setHostId(hostId);
        return w;
    }

    private BackgroundProcessView view(String name, String state, Double done, Double total, Duration age,
            Duration silent, UUID ws) {
        return new BackgroundProcessView(UUID.randomUUID(), hostId, "EDENRED", ws, ws == null ? null : "Audit",
                name, "FILE", state, "Collecte IAM", done, total, "comptes", null, null, List.of("ok compte 12"),
                NOW.minus(age), NOW.minus(silent), "RUNNING".equals(state) ? null : NOW);
    }

    @Test
    void decritAvancementPourcentageFinEstimeeEtSujet() {
        when(service.list(userId, hostId, null)).thenReturn(List.of(
                view("Audit AWS", "RUNNING", 12.0, 48.0, Duration.ofMinutes(12), Duration.ofSeconds(10), workspaceId)));
        ProcessToolExecutor.Outcome out = executor.execute(userId, workspace(userId),
                new ObjectMapper().createObjectNode());
        assertThat(out.error()).isFalse();
        assertThat(out.content()).contains("Audit AWS — en cours — 12/48 comptes (25 %)")
                .contains("étape : Collecte IAM").contains("depuis 12 min")
                .contains("fin estimée dans 36 min").contains("[ce sujet]").contains("ok compte 12");
    }

    @Test
    void silencieuxEtFiltreParNom() {
        when(service.list(userId, hostId, null)).thenReturn(List.of(
                view("Audit AWS", "RUNNING", null, null, Duration.ofHours(2), Duration.ofMinutes(40), null),
                view("Build", "FAILED", null, null, Duration.ofMinutes(3), Duration.ZERO, null)));
        String all = executor.execute(userId, workspace(userId), null).content();
        assertThat(all).contains("silencieux depuis 40 min").contains("Build — échec");
        String filtered = executor.execute(userId, workspace(userId),
                new ObjectMapper().createObjectNode().put("nom", "AUDIT")).content();
        assertThat(filtered).contains("Audit AWS").doesNotContain("Build");
    }

    @Test
    void rienASuivre() {
        when(service.list(userId, hostId, null)).thenReturn(List.of());
        assertThat(executor.execute(userId, workspace(userId), null).content()).contains("Aucun travail de fond");
    }

    @Test
    void isolationTerminalDUnAutreCompte() {
        ProcessToolExecutor.Outcome out = executor.execute(userId, workspace(UUID.randomUUID()), null);
        assertThat(out.error()).isTrue();
        verify(service, never()).list(any(), any(), any());
    }

    // ---------------------------------------------------------------- F-308 / SF-308-02 : note de fin de tour

    @Test
    void noteDeTourListeLesTachesEnCoursDuSujet() {
        when(service.list(userId, hostId, workspaceId)).thenReturn(List.of(
                view("Audit AWS", "RUNNING", null, null, Duration.ofMinutes(12), Duration.ofSeconds(10), workspaceId),
                view("Build", "FAILED", null, null, Duration.ofMinutes(3), Duration.ZERO, workspaceId)));
        String note = executor.runningTurnNote(userId, workspace(userId));
        assertThat(note).contains("1 tâche de fond encore en cours").contains("Audit AWS")
                .contains("depuis 12 min").doesNotContain("Build");
    }

    @Test
    void noteDeTourVideSansTacheEnCours() {
        when(service.list(userId, hostId, workspaceId)).thenReturn(List.of(
                view("Build", "DONE", null, null, Duration.ofMinutes(3), Duration.ZERO, workspaceId)));
        assertThat(executor.runningTurnNote(userId, workspace(userId))).isEmpty();
    }

    @Test
    void noteDeTourVideSiAutreCompte_sansLireLaBase() {
        assertThat(executor.runningTurnNote(userId, workspace(UUID.randomUUID()))).isEmpty();
        verify(service, never()).list(any(), any(), any());
    }

    @Test
    void noteDeTourVideSiLaLectureEchoue() {
        when(service.list(userId, hostId, workspaceId)).thenThrow(new RuntimeException("base indisponible"));
        assertThat(executor.runningTurnNote(userId, workspace(userId))).isEmpty();
    }
}

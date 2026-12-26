package fr.claudegateway.atelier.releve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.runner.channel.RunnerCallResult;

/** F-314 / SF-314-01 — enregistrer, comparer, refuser, isoler. Données fictives. */
class DatedCountServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-23T10:00:00Z"), ZoneOffset.UTC);
    private static final String SUBJECT = "sites de prod joignables en direct";

    private final DatedCountRepository counts = mock(DatedCountRepository.class);
    private final AtelierMessageRepository messages = mock(AtelierMessageRepository.class);
    private final UUID userId = UUID.randomUUID();
    private final Workspace workspace = mock(Workspace.class);
    private final UUID workspaceId = UUID.randomUUID();
    private final UUID hostId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        when(workspace.getId()).thenReturn(workspaceId);
        when(workspace.getHostId()).thenReturn(hostId);
        when(workspace.isRunnerTarget()).thenReturn(true);
        when(counts.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    private DatedCountService service(boolean enabled) {
        return new DatedCountService(counts, messages, new fr.claudegateway.mcp.McpSecretFilter(), CLOCK, enabled, 60, 5);
    }

    private static JsonNode input(String command, String subject, String criteria) {
        return new ObjectMapper().createObjectNode().put("command", command)
                .set("releve", new ObjectMapper().createObjectNode().put("objet", subject).put("criteres", criteria));
    }

    private static RunnerCallResult output(String text, int exit, boolean truncated) {
        return new RunnerCallResult(true, "", false, exit, 1L, null, null, null, text, truncated);
    }

    private void previous(DatedCount... rows) {
        when(counts.findTop200ByUserIdAndHostIdAndTakenAtAfterOrderByTakenAtDesc(eq(userId), eq(hostId), any()))
                .thenReturn(List.of(rows));
    }

    private DatedCount saved() {
        ArgumentCaptor<DatedCount> captor = ArgumentCaptor.forClass(DatedCount.class);
        verify(counts).save(captor.capture());
        return captor.getValue();
    }

    @Test
    void theGatewayCountsTheLines() {
        String note = service(true).record(userId, workspace, input("./liste.sh", SUBJECT, "code autre que 000"),
                output("a.fr\nb.fr\nc.fr\nc.fr\n", 0, false));

        assertThat(note).startsWith("[Relevé enregistré] « " + SUBJECT + " » : 3, relevé le 23/12/2026 à 11:00")
                .contains("\nTotal : 3 (calculé").contains("1 ligne(s) en double");
        DatedCount count = saved();
        assertThat(count.getTotal()).isEqualTo(3);
        assertThat(count.getUserId()).isEqualTo(userId);
        assertThat(count.getHostId()).isEqualTo(hostId);
        assertThat(count.getCommand()).isEqualTo("./liste.sh");
        assertThat(count.getChangeKind()).isEqualTo(CountDelta.Kind.FIRST);
    }

    @Test
    void groupTotalsAreSaidAndSecretsAreMasked() {
        String token = "ghp_" + "a".repeat(24);
        String note = service(true).record(userId, workspace, input("curl -u " + token, SUBJECT, "c"),
                output("a.fr\touvert\nb.fr\tfermé\nc.fr\touvert\n", 0, false));

        assertThat(note).contains("Total : 2 — ouvert").contains("Total : 1 — fermé");
        assertThat(saved().getCommand()).doesNotContain(token);
    }

    @Test
    void theDifferenceIsExplained() {
        previous(CountCheckTest.count(SUBJECT, "2026-12-21T05:40:00Z", "a.fr", "b.fr", "itf.fr"));

        String note = service(true).record(userId, workspace, input("./liste.sh", SUBJECT, "code HTTP autre que 000"),
                output("a.fr\nb.fr\n", 0, false));

        assertThat(note).contains("Relevé précédent : 3, le 21/12/2026 à 06:40").contains("− 1 retiré (itf.fr)")
                .contains("mêmes critères").contains("même commande");
        assertThat(saved().getChangeKind()).isEqualTo(CountDelta.Kind.EVOLUTION);
    }

    @Test
    void aChangedCriterionIsSaid() {
        previous(CountCheckTest.count(SUBJECT, "2026-12-21T05:40:00Z", "a.fr"));

        String note = service(true).record(userId, workspace, input("./autre.sh", SUBJECT, "hors redirections"),
                output("a.fr\nd.fr\n", 0, false));

        assertThat(saved().getChangeNote()).startsWith("relevé du 21/12/2026 à 06:40 (1) : + ").contains("critères changés");
        assertThat(note).contains("+ 1 ajouté (d.fr)").contains("critères changés").contains("commande changée")
                .contains("Commande précédente : ./liste.sh");
        assertThat(saved().getChangeKind()).isEqualTo(CountDelta.Kind.METHOD);
    }

    @Test
    void aNeighbourIsNamedNeverMerged() {
        previous(CountCheckTest.count("sites de recette", "2026-12-21T05:40:00Z", "r.fr"));

        String note = service(true).record(userId, workspace, input("./liste.sh", SUBJECT, "c"), output("a.fr\n", 0, false));

        assertThat(note).contains("Objets voisins").contains("sites de recette").doesNotContain("Écart");
        assertThat(saved().getChangeKind()).isEqualTo(CountDelta.Kind.FIRST);
    }

    @Test
    void aDoubtfulOutputIsNeverRecorded() {
        DatedCountService service = service(true);
        JsonNode ok = input("./liste.sh", SUBJECT, "c");
        JsonNode background = ((com.fasterxml.jackson.databind.node.ObjectNode) input("x", SUBJECT, "c")).put("run_in_background", true);

        assertThat(service.record(userId, workspace, ok, output("a\n", 1, false))).contains("REFUSÉ");
        assertThat(service.record(userId, workspace, ok, output("a\n", 0, true))).contains("tronquée");
        assertThat(service.record(userId, workspace, ok, output("a\ncurl: (28) x\n", 0, false))).contains("erreur");
        assertThat(service.record(userId, workspace, input("x", " ", "c"), output("a\n", 0, false))).contains("requis");
        assertThat(service.record(userId, workspace, background, output("a\n", 0, false))).contains("arrière-plan");
        assertThat(service.record(userId, workspace, ok, RunnerCallResult.backendError("runner_timeout"))).contains("REFUSÉ");
        verify(counts, never()).save(any());
    }

    @Test
    void aDatabaseFailureNeverBreaksTheTurn() {
        when(counts.save(any())).thenThrow(new IllegalStateException("base"));
        when(counts.findTop200ByUserIdAndHostIdAndTakenAtAfterOrderByTakenAtDesc(any(), any(), any()))
                .thenReturn(List.of()).thenThrow(new IllegalStateException("base"));

        assertThat(service(true).record(userId, workspace, input("x", SUBJECT, "c"), output("a\n", 0, false)))
                .contains("NON enregistré");
        assertThat(service(true).check(userId, workspace, "```message\n75 candidats\n```", List.of()))
                .isEqualTo(CountCheck.Verdict.EMPTY);
    }

    @Test
    void readsAreScopedToTheUserAndHost() {
        AtelierMessage said = AtelierMessage.builder().role("USER").content("les 75 candidats").build();
        when(messages.findTop200ByWorkspaceIdAndUserIdAndCreatedAtGreaterThanEqualOrderByCreatedAtDesc(eq(workspaceId),
                eq(userId), any())).thenReturn(List.of(said));

        assertThat(service(true).check(userId, workspace, "```message\n75 candidats\n```", List.of()).hasIssues()).isFalse();
        assertThat(service(true).check(UUID.randomUUID(), workspace, "```message\n75 candidats\n```", List.of()).hasIssues())
                .isTrue();
        verify(counts).findTop200ByUserIdAndHostIdAndTakenAtAfterOrderByTakenAtDesc(eq(userId), eq(hostId), any());
        verify(counts, never()).findTop200ByUserIdAndWorkspaceIdAndTakenAtAfterOrderByTakenAtDesc(any(), any(), any());
    }

    @Test
    void theSwitchTurnsEverythingOff() {
        assertThat(service(false).isActiveFor(workspace)).isFalse();
        assertThat(service(false).check(userId, workspace, "```message\n75 candidats\n```", List.of()))
                .isEqualTo(CountCheck.Verdict.EMPTY);
        when(workspace.isTeamsTerminal()).thenReturn(true);
        assertThat(service(true).isActiveFor(workspace)).isFalse();
        verifyNoInteractions(counts);
    }
}

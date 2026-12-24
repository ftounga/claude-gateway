package fr.claudegateway.atelier.factcheck;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.Workspace;

/** F-304 / SF-304-01 — la porte : sources du tour, fenêtre d'une heure, isolation, coupe-circuit, pannes. */
class MessageFactGateTest {

    private static final Instant NOW = Instant.parse("2026-12-18T10:00:00Z");
    private static final String REPLY = "```message\nÀ : Paul\nLa bascule est à 14:00.\n```";

    private final UUID userId = UUID.randomUUID();
    private final Workspace workspace = new Workspace();
    private AtelierMessageRepository repo;
    private fr.claudegateway.atelier.sends.MessageBlockSendRepository sends;

    @BeforeEach
    void setUp() {
        workspace.setId(UUID.randomUUID());
        workspace.setUserId(userId);
        repo = mock(AtelierMessageRepository.class);
        sends = mock(fr.claudegateway.atelier.sends.MessageBlockSendRepository.class);
    }

    private MessageFactGate gate(boolean enabled) {
        return new MessageFactGate(repo, sends, Clock.fixed(NOW, ZoneOffset.UTC), enabled, 60);
    }

    private static AtelierMessage assistantWithResult(String result, Instant at) {
        AtelierMessage m = new AtelierMessage();
        m.setRole("ASSISTANT");
        m.setCreatedAt(OffsetDateTime.ofInstant(at, ZoneOffset.UTC));
        m.setToolTrace("{\"steps\":[{\"text\":\"\",\"calls\":[{\"id\":\"t1\",\"name\":\"jira_get\",\"input\":{},"
                + "\"result\":\"" + result + "\",\"error\":false}]}]}");
        return m;
    }

    @Test
    @DisplayName("résultat d'outil du tour : relu ; résultat en erreur : ignoré")
    void turnCalls() {
        when(repo.findTop200ByWorkspaceIdAndUserIdAndCreatedAtGreaterThanEqualOrderByCreatedAtDesc(any(), any(), any()))
                .thenReturn(List.of());
        assertThat(gate(true).check(userId, workspace, REPLY,
                List.of(new MessageFactGate.TurnCall("bash", "start 14:00", false)), List.of("vas-y")).hasIssues())
                .isFalse();
        assertThat(gate(true).check(userId, workspace, REPLY,
                List.of(new MessageFactGate.TurnCall("bash", "erreur 14:00", true)), List.of("vas-y")).hasIssues())
                .isTrue();
    }

    @Test
    @DisplayName("historique de la fenêtre relu sous (workspace_id, user_id), borne à une heure")
    void historyWindow() {
        when(repo.findTop200ByWorkspaceIdAndUserIdAndCreatedAtGreaterThanEqualOrderByCreatedAtDesc(any(), any(), any()))
                .thenReturn(List.of(assistantWithResult("start 14:00", NOW.minusSeconds(1800))));
        MessageFacts.Verdict v = gate(true).check(userId, workspace, REPLY, List.of(), List.of());
        assertThat(v.hasIssues()).isFalse();
        assertThat(v.blocks().get(0).verified().get(0).source()).isEqualTo("lu par jira_get");

        ArgumentCaptor<OffsetDateTime> since = ArgumentCaptor.forClass(OffsetDateTime.class);
        verify(repo).findTop200ByWorkspaceIdAndUserIdAndCreatedAtGreaterThanEqualOrderByCreatedAtDesc(
                eq(workspace.getId()), eq(userId), since.capture());
        assertThat(since.getValue().toInstant()).isEqualTo(NOW.minusSeconds(3600));
    }

    @Test
    @DisplayName("parole de l'utilisateur du tour : « dit par vous »")
    void userText() {
        when(repo.findTop200ByWorkspaceIdAndUserIdAndCreatedAtGreaterThanEqualOrderByCreatedAtDesc(any(), any(), any()))
                .thenReturn(List.of());
        MessageFacts.Verdict v = gate(true).check(userId, workspace, REPLY, List.of(),
                List.of("préviens Paul, la bascule est à 14h"));
        assertThat(v.blocks().get(0).verified().get(0).source()).isEqualTo("dit par vous");
    }

    @Test
    @DisplayName("panne de base : sources du tour seules, jamais d'exception")
    void repositoryFailure() {
        when(repo.findTop200ByWorkspaceIdAndUserIdAndCreatedAtGreaterThanEqualOrderByCreatedAtDesc(any(), any(), any()))
                .thenThrow(new IllegalStateException("panne"));
        assertThat(gate(true).check(userId, workspace, REPLY, List.of(), List.of()).hasIssues()).isTrue();
    }

    @Test
    @DisplayName("coupe-circuit et terminal Teams : porte muette")
    void disabled() {
        assertThat(gate(false).check(userId, workspace, REPLY, List.of(), List.of()))
                .isEqualTo(MessageFacts.Verdict.EMPTY);
        verifyNoInteractions(repo);
        assertThat(gate(false).isActiveFor(workspace)).isFalse();
        assertThat(gate(true).isActiveFor(null)).isFalse();
    }

    private static final String SEVEN = "```message\nÀ : Paul\nIl reste 7 sites à migrer.\n```";

    private void history(List<AtelierMessage> recent) {
        when(repo.findTop200ByWorkspaceIdAndUserIdAndCreatedAtGreaterThanEqualOrderByCreatedAtDesc(any(), any(), any()))
                .thenReturn(recent);
    }

    @Test
    @DisplayName("signalement 6eeda6c9 : « 7 sites » absent de tout résultat d'outil de l'heure ⇒ relance")
    void sevenSitesNeverRead() {
        history(List.of(assistantWithResult("port 7 up, 12 lignes", NOW.minusSeconds(600))));
        MessageFacts.Verdict v = gate(true).check(userId, workspace, SEVEN,
                List.of(new MessageFactGate.TurnCall("bash", "Paris\nLyon\nid=7", false)), List.of("préviens Paul"));
        assertThat(v.hasIssues()).isTrue();
        assertThat(MessageFacts.relaunchMessage(v)).contains("nombre « 7 sites »");
    }

    @Test
    @DisplayName("signalement 6eeda6c9 : « 7 sites » seulement dans un résumé ou la parole de l'agent ⇒ relance")
    void sevenSitesOnlyInASummary() {
        workspace.setChatThreadSummary("Résumé : il reste 7 sites à migrer.");
        AtelierMessage said = new AtelierMessage();
        said.setRole("ASSISTANT");
        said.setContent("Il reste 7 sites.");
        said.setCreatedAt(OffsetDateTime.ofInstant(NOW.minusSeconds(600), ZoneOffset.UTC));
        AtelierMessage recalled = assistantWithResult("[tour 3 · assistant] il reste 7 sites", NOW.minusSeconds(300));
        recalled.setToolTrace(recalled.getToolTrace().replace("jira_get", "recall"));
        history(List.of(recalled, said));
        for (String tool : List.of("recall", "set_plan", "write_file", "edit_file", "multi_edit")) {
            assertThat(gate(true).check(userId, workspace, SEVEN,
                    List.of(new MessageFactGate.TurnCall(tool, "il reste 7 sites", false)), List.of("préviens Paul"))
                    .hasIssues()).as(tool).isTrue();
        }
    }

    @Test
    @DisplayName("« 7 sites » compté par un outil du tour : pas de relance")
    void sevenSitesCounted() {
        history(List.of());
        assertThat(gate(true).check(userId, workspace, SEVEN,
                List.of(new MessageFactGate.TurnCall("bash", "7\n", false)), List.of("préviens Paul")).hasIssues())
                .isFalse();
    }

    @Test
    @DisplayName("SF-304-02 : un bloc qui repropose un message ENVOYÉ (14 j, sous user_id + workspace_id) est signalé")
    void duplicateOfASentMessage() {
        String body = "Bonjour Paul, la bascule de la passerelle est reportée, je te tiens au courant.";
        UUID origin = UUID.randomUUID();
        AtelierMessage previous = new AtelierMessage();
        previous.setId(origin);
        previous.setRole("ASSISTANT");
        previous.setContent("Voici :\n```message\nÀ : Paul\n" + body + "\n```\n");
        fr.claudegateway.atelier.sends.MessageBlockSend send = fr.claudegateway.atelier.sends.MessageBlockSend.builder()
                .userId(userId).workspaceId(workspace.getId()).messageId(origin).blockIndex(0)
                .kind(fr.claudegateway.atelier.sends.MessageBlockSend.Kind.MESSAGE).recipient("Paul")
                .sentAt(OffsetDateTime.ofInstant(NOW.minusSeconds(86_400), ZoneOffset.UTC)).build();
        when(repo.findTop200ByWorkspaceIdAndUserIdAndCreatedAtGreaterThanEqualOrderByCreatedAtDesc(any(), any(), any()))
                .thenReturn(List.of());
        when(sends.findByUserIdAndWorkspaceIdAndCancelledAtIsNullAndSentAtAfterOrderBySentAtAsc(any(), any(), any()))
                .thenReturn(List.of(send));
        when(repo.findByWorkspaceIdAndUserIdAndIdIn(any(), any(), any())).thenReturn(List.of(previous));

        MessageFacts.Verdict v = gate(true).check(userId, workspace,
                "```message\nÀ : Paul\nBonjour Paul, la bascule de la passerelle est reportée, je te tiens au courant !\n```",
                List.of(), List.of());

        assertThat(v.hasIssues()).isTrue();
        assertThat(v.blocks().get(0).alreadySent().title()).isEqualTo("à Paul");
        assertThat(MessageFacts.relaunchMessage(v)).contains("déjà ENVOYÉ le 17/12 à 11:00 (à Paul)");
        ArgumentCaptor<OffsetDateTime> since = ArgumentCaptor.forClass(OffsetDateTime.class);
        verify(sends).findByUserIdAndWorkspaceIdAndCancelledAtIsNullAndSentAtAfterOrderBySentAtAsc(eq(userId),
                eq(workspace.getId()), since.capture());
        assertThat(since.getValue().toInstant()).isEqualTo(NOW.minusSeconds(14L * 86_400));
        verify(repo).findByWorkspaceIdAndUserIdAndIdIn(eq(workspace.getId()), eq(userId), eq(List.of(origin)));
    }

    @Test
    @DisplayName("SF-304-02 : un message différent n'est pas un doublon ; panne des envois sans effet")
    void notADuplicate() {
        when(repo.findTop200ByWorkspaceIdAndUserIdAndCreatedAtGreaterThanEqualOrderByCreatedAtDesc(any(), any(), any()))
                .thenReturn(List.of());
        when(sends.findByUserIdAndWorkspaceIdAndCancelledAtIsNullAndSentAtAfterOrderBySentAtAsc(any(), any(), any()))
                .thenThrow(new IllegalStateException("panne"));
        MessageFacts.Verdict v = gate(true).check(userId, workspace, "```message\nÀ : Paul\nMerci pour ton aide.\n```",
                List.of(), List.of());
        assertThat(v.hasIssues()).isFalse();
    }

    @Test
    @DisplayName("réponse sans bloc : aucune lecture de base")
    void noFence() {
        assertThat(gate(true).check(userId, workspace, "à 14:00", List.of(), List.of()))
                .isEqualTo(MessageFacts.Verdict.EMPTY);
        verifyNoInteractions(repo);
    }
}

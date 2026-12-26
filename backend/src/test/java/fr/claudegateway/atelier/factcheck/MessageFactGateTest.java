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
    private HostExchanges exchanges;

    @BeforeEach
    void setUp() {
        workspace.setId(UUID.randomUUID());
        workspace.setUserId(userId);
        repo = mock(AtelierMessageRepository.class);
        exchanges = mock(HostExchanges.class);
        when(exchanges.of(any(), any(), any())).thenReturn(HostExchanges.Exchanges.EMPTY);
    }

    private MessageFactGate gate(boolean enabled) {
        return new MessageFactGate(repo, exchanges, Clock.fixed(NOW, ZoneOffset.UTC), enabled, 60, true, true);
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
                List.of(new MessageFactGate.TurnCall("bash", "start 14:00", false, null)), List.of("vas-y")).hasIssues())
                .isFalse();
        assertThat(gate(true).check(userId, workspace, REPLY,
                List.of(new MessageFactGate.TurnCall("bash", "erreur 14:00", true, null)), List.of("vas-y")).hasIssues())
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
                List.of(new MessageFactGate.TurnCall("bash", "Paris\nLyon\nid=7", false, null)), List.of("préviens Paul"));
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
                    List.of(new MessageFactGate.TurnCall(tool, "il reste 7 sites", false, null)), List.of("préviens Paul"))
                    .hasIssues()).as(tool).isTrue();
        }
    }

    @Test
    @DisplayName("« 7 sites » compté par un outil du tour : pas de relance")
    void sevenSitesCounted() {
        history(List.of());
        assertThat(gate(true).check(userId, workspace, SEVEN,
                List.of(new MessageFactGate.TurnCall("bash", "7\n", false, null)), List.of("préviens Paul")).hasIssues())
                .isFalse();
    }

    private void known(MessageFacts.Sent... sent) {
        when(exchanges.of(any(), any(), any())).thenReturn(new HostExchanges.Exchanges(List.of(sent), List.of()));
    }

    @Test
    @DisplayName("SF-312-01 : un message parti d'un AUTRE terminal du poste est signalé, terminal nommé")
    void duplicateOfAMessageSentFromAnotherTerminal() {
        history(List.of());
        known(new MessageFacts.Sent("à Paul", NOW.minusSeconds(86_400),
                "Bonjour Paul, la bascule de la passerelle est reportée, je te tiens au courant.", "Paul", "réseau"));

        MessageFacts.Verdict v = gate(true).check(userId, workspace,
                "```message\nÀ : Paul\nBonjour Paul, la bascule de la passerelle est reportée, je te tiens au courant !\n```",
                List.of(), List.of());

        assertThat(MessageFacts.relaunchMessage(v))
                .contains("déjà ENVOYÉ le 17/12 à 11:00 (à Paul), depuis le terminal « réseau »");
        assertThat(MessageFacts.toJson(v).at("/blocks/0/alreadySent/terminal").asText()).isEqualTo("réseau");
        verify(exchanges).of(userId, workspace, NOW);
    }

    @Test
    @DisplayName("SF-312-01 : le même texte adressé à quelqu'un d'autre n'est pas un doublon")
    void sameTextToSomeoneElse() {
        history(List.of());
        String body = "Peux-tu me confirmer que tes connexions passent en fédération avant la fin du mois ?";
        String reply = "```message\nÀ : Zoé Martin\n" + body + "\n```";
        known(new MessageFacts.Sent("à Paul", NOW, body, "Paul Durand", null));
        assertThat(gate(true).check(userId, workspace, reply, List.of(), List.of()).hasIssues()).isFalse();
        known(new MessageFacts.Sent("vu dans Teams", NOW, body, null, null)); // destinataire inconnu : comparé
        assertThat(gate(true).check(userId, workspace, reply, List.of(), List.of()).hasIssues()).isTrue();
    }

    private static final String FOLLOW_UP = "```message\nÀ : Paul Durand\nBonjour Paul, je reviens vers toi sur mes "
            + "questions d'accès, tu as pu regarder ?\n```";

    private fr.claudegateway.teamsuia.TeamsUiaService teams(fr.claudegateway.teamsuia.TeamsUiaService.State state) {
        workspace.setHostId(UUID.randomUUID());
        workspace.setExecutionTarget(fr.claudegateway.atelier.WorkspaceExecutionTarget.RUNNER);
        fr.claudegateway.teamsuia.TeamsUiaService teams = mock(fr.claudegateway.teamsuia.TeamsUiaService.class);
        when(teams.availability(userId, workspace.getHostId()))
                .thenReturn(new fr.claudegateway.teamsuia.TeamsUiaService.Availability(state, ""));
        return teams;
    }

    @Test
    @DisplayName("SF-312-02 : relance non lue, Teams lisible ⇒ l'agent est invité à lire, sans bandeau en plus")
    void followUpUnreadOnAReadableHost() {
        history(List.of());
        MessageFactGate gate = gate(true);
        gate.setTeams(teams(fr.claudegateway.teamsuia.TeamsUiaService.State.READY));
        MessageFacts.Verdict v = gate.check(userId, workspace, FOLLOW_UP, List.of(), List.of("prépare la relance"));
        assertThat(v.hasIssues()).isTrue();
        assertThat(MessageFacts.relaunchMessage(v)).contains("relance à Paul Durand", "teams_conversation_ouverte")
                .doesNotContain("Relis la source de chaque fait");
        assertThat(MessageFacts.banner(v)).isEmpty();
        assertThat(MessageFacts.toJson(v).at("/blocks/0/followUp/state").asText()).isEqualTo("NON_LU");

        // La conversation lue pendant le tour : plus rien à signaler.
        MessageFacts.Verdict read = gate.check(userId, workspace, FOLLOW_UP,
                List.of(new MessageFactGate.TurnCall("teams_conversation_ouverte",
                        "Conversation Teams « DURAND Paul » — 1 message\n— Moi, 17/12 10:00 :\nBonjour", false, null)), List.of());
        assertThat(read.hasIssues()).isFalse();
        assertThat(MessageFacts.toJson(read).at("/blocks/0/followUp").isMissingNode()).isTrue();
    }

    @Test
    @DisplayName("SF-312-02 : Teams non lisible (ou en panne) ⇒ mention à l'écran, jamais de relance de l'agent")
    void followUpUnreadOnAnUnreadableHost() {
        history(List.of());
        MessageFactGate gate = gate(true);
        for (var state : List.of(fr.claudegateway.teamsuia.TeamsUiaService.State.NOT_WINDOWS,
                fr.claudegateway.teamsuia.TeamsUiaService.State.OFFLINE)) {
            gate.setTeams(teams(state));
            MessageFacts.Verdict v = gate.check(userId, workspace, FOLLOW_UP, List.of(), List.of());
            assertThat(v.hasIssues()).as(state.name()).isFalse();
            assertThat(MessageFacts.toJson(v).at("/blocks/0/followUp/state").asText()).isEqualTo("NON_LU");
        }
        fr.claudegateway.teamsuia.TeamsUiaService broken = mock(fr.claudegateway.teamsuia.TeamsUiaService.class);
        when(broken.availability(any(), any())).thenThrow(new IllegalStateException("panne"));
        gate.setTeams(broken);
        assertThat(gate.check(userId, workspace, FOLLOW_UP, List.of(), List.of()).hasIssues()).isFalse();
    }

    @Test
    @DisplayName("SF-312-02 : coupe-circuit follow-up=false ⇒ aucun contrôle de relance")
    void followUpOff() {
        history(List.of());
        MessageFactGate gate = new MessageFactGate(repo, exchanges, Clock.fixed(NOW, ZoneOffset.UTC), true, 60, false, true);
        assertThat(MessageFacts.toJson(gate.check(userId, workspace, FOLLOW_UP, List.of(), List.of()))
                .at("/blocks/0/followUp").isMissingNode()).isTrue();
    }

    @Test
    @DisplayName("SF-312-02 : l'origine d'une relance n'est pas un doublon ; la même relance envoyée deux fois, si")
    void followUpIsNotADuplicateOfItsOrigin() {
        history(List.of());
        known(new MessageFacts.Sent("à Paul", NOW.minusSeconds(86_400),
                "Bonjour Paul, sur mes questions d'accès, tu as pu regarder ?", "Paul Durand", null));
        assertThat(gate(true).check(userId, workspace, FOLLOW_UP, List.of(), List.of()).duplicateCount()).isZero();
        known(new MessageFacts.Sent("à Paul", NOW.minusSeconds(86_400),
                "Bonjour Paul, je reviens vers toi sur mes questions d'accès, tu as pu regarder ?", "Paul Durand", null));
        assertThat(gate(true).check(userId, workspace, FOLLOW_UP, List.of(), List.of()).duplicateCount()).isOne();
    }

    private static final String FINDING = "```message\nÀ : Paul Durand\nLe site est fermé.\n```";

    private static MessageFactGate.TurnCall ran(String command) {
        return new MessageFactGate.TurnCall("bash", "503, site fermé", false, "{\"command\":\"" + command + "\"}");
    }

    @Test
    @DisplayName("SF-312-03 : un seul curl ⇒ constat à confirmer, sans relance de l'agent ; deux voies et un témoin ⇒ rien")
    void singleFinding() {
        history(List.of());
        MessageFactGate.TurnCall curl = ran("curl -I https://app.example.org");
        MessageFacts.Verdict v = gate(true).check(userId, workspace, FINDING, List.of(curl), List.of());
        assertThat(v.hasIssues()).isFalse();
        assertThat(MessageFacts.banner(v)).isEmpty();
        assertThat(MessageFacts.toJson(v).at("/blocks/0/singleFinding").asText()).isEqualTo("Le site est fermé.");

        assertThat(gate(true).check(userId, workspace, FINDING, List.of(curl, ran("aws elbv2 describe-rules"),
                ran("curl -I https://temoin.example.org # témoin")), List.of()).findingCount()).isZero();
        MessageFactGate off = new MessageFactGate(repo, exchanges, Clock.fixed(NOW, ZoneOffset.UTC), true, 60, true,
                false);
        assertThat(off.check(userId, workspace, FINDING, List.of(curl), List.of()).findingCount()).isZero();
    }

    @Test
    @DisplayName("SF-312-03 : tour déjà relancé pour un fait ⇒ le constat est joint à la relance")
    void singleFindingJoinsAnExistingRelaunch() {
        history(List.of());
        MessageFacts.Verdict v = gate(true).check(userId, workspace,
                "```message\nÀ : Paul\nLe site est fermé depuis 14:37.\n```", List.of(), List.of());
        assertThat(v.hasIssues()).isTrue();
        assertThat(MessageFacts.relaunchMessage(v)).contains("constat sans seconde voie ni témoin", "14:37",
                "deux voies de lecture et un témoin");
    }

    @Test
    @DisplayName("réponse sans bloc : aucune lecture de base")
    void noFence() {
        assertThat(gate(true).check(userId, workspace, "à 14:00", List.of(), List.of()))
                .isEqualTo(MessageFacts.Verdict.EMPTY);
        verifyNoInteractions(repo);
    }
}

package fr.claudegateway.teamsuia;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Base64;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.runner.RunnerStatusService;
import fr.claudegateway.runner.audit.RunnerAuditService;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.channel.RunnerTarget;
import fr.claudegateway.runner.host.RunnerHost;
import fr.claudegateway.runner.host.RunnerHostNotFoundException;
import fr.claudegateway.runner.host.RunnerHostService;
import fr.claudegateway.runner.relay.RunnerCallRouter;

/** F-283 / SF-283-02 — états, lecture, capture, erreurs, sans base. */
class TeamsUiaServiceTest {

    private static final String CONVERSATION = "{\"title\":\"David Martin\",\"windowTitle\":\"Conversation | David "
            + "Martin | Microsoft Teams\",\"nodes\":1016,\"durationMs\":1900,\"messages\":[{\"id\":\"17\","
            + "\"author\":\"David Martin\",\"mine\":false,\"timestamp\":\"mercredi 2 décembre 2026 10:39\","
            + "\"timestampIso\":\"2026-12-02T10:39\",\"text\":\"Le ticket ER1J-588480 bloque.\","
            + "\"links\":[\"https://x/ER1J-588483\"],\"hasImage\":true}]}";

    private final UUID userId = UUID.randomUUID();
    private final UUID hostId = UUID.randomUUID();
    private RunnerHostService hosts;
    private RunnerStatusService status;
    private RunnerCallRouter router;
    private RunnerAuditService audit;
    private TeamsUiaService service;
    private RunnerHost host;

    @BeforeEach
    void setUp() {
        hosts = mock(RunnerHostService.class);
        status = mock(RunnerStatusService.class);
        router = mock(RunnerCallRouter.class);
        audit = mock(RunnerAuditService.class);
        service = new TeamsUiaService(hosts, status, router, audit, new ObjectMapper());
        host = RunnerHost.builder().id(hostId).userId(userId).name("EDENRED").build();
        when(hosts.requireOwned(userId, hostId)).thenReturn(host);
    }

    private void declare(boolean connected, String... caps) {
        when(hosts.declaredCapabilities(hostId)).thenReturn(Set.of(caps));
        when(status.statusOf(userId, host)).thenReturn(new RunnerStatusService.RunnerStatus(connected, true, null,
                "posix", hostId, "EDENRED", "dev", false));
    }

    private void runnerAnswers(RunnerCallResult result) {
        when(router.call(any(RunnerTarget.class), anyString(), anyString(), any(), anyLong())).thenReturn(result);
    }

    private static RunnerCallResult ok(String content) {
        return new RunnerCallResult(true, content, false, null, 2100L, null, null, null, "", false);
    }

    private static RunnerCallResult error(String code, String message) {
        return new RunnerCallResult(false, "", false, null, 10L, null, code, message, "", false);
    }

    @Test
    void etatsSansAppelerLePoste() {
        declare(true, "files", "teams-uia");
        assertThat(service.availability(userId, hostId).state()).isEqualTo(TeamsUiaService.State.READY);
        declare(false, "files", "teams-uia");
        assertThat(service.availability(userId, hostId).state()).isEqualTo(TeamsUiaService.State.OFFLINE);
        declare(true, "files", "bash");
        assertThat(service.availability(userId, hostId).message()).contains("Mettez à jour le runner");
        declare(true, "files", "teams-uia-off");
        assertThat(service.availability(userId, hostId).state()).isEqualTo(TeamsUiaService.State.NOT_WINDOWS);
        verify(router, never()).call(any(), anyString(), anyString(), any(), anyLong());
    }

    @Test
    void lectureStructureeEtJournalisee() {
        declare(true, "teams-uia");
        runnerAnswers(ok(CONVERSATION));
        TeamsUiaConversation conversation = service.read(userId, hostId, "sujet");

        assertThat(conversation.title()).isEqualTo("David Martin");
        TeamsUiaConversation.Message message = conversation.messages().get(0);
        assertThat(message.id()).isEqualTo("17");
        assertThat(message.mine()).isFalse();
        assertThat(message.timestampIso()).isEqualTo("2026-12-02T10:39");
        assertThat(message.links()).containsExactly("https://x/ER1J-588483");
        assertThat(message.hasImage()).isTrue();
        verify(router).call(any(RunnerTarget.class), anyString(), eq(TeamsUiaService.READ_TOOL), any(),
                eq(TeamsUiaService.CALL_TIMEOUT_MS));
        verify(audit).recordCall(eq(userId), any(), anyString(), eq(TeamsUiaService.READ_TOOL),
                eq("Teams (sujet)"), any());
    }

    @Test
    void refusDuRunnerTraduits() {
        declare(true, "teams-uia");
        runnerAnswers(error("teams_closed", "Teams n'est pas ouvert sur ce poste."));
        assertThatThrownBy(() -> service.read(userId, hostId, "test"))
                .isInstanceOf(TeamsUiaException.class)
                .hasMessage("Teams n'est pas ouvert sur ce poste.");

        runnerAnswers(error("runner_timeout", null));
        assertThatThrownBy(() -> service.read(userId, hostId, "test")).hasMessage("Teams n'a pas répondu à temps.");

        runnerAnswers(ok("pas du json"));
        assertThatThrownBy(() -> service.read(userId, hostId, "test")).hasMessageContaining("illisible");
    }

    @Test
    void lePosteNonPretRefuseSansAppeler() {
        declare(true, "bash");
        assertThatThrownBy(() -> service.read(userId, hostId, "test"))
                .isInstanceOf(TeamsUiaException.class)
                .satisfies(e -> assertThat(((TeamsUiaException) e).code()).isEqualTo("update_runner"));
        verify(router, never()).call(any(), anyString(), anyString(), any(), anyLong());
    }

    @Test
    void leTestNeRendQueLeVerdict() {
        declare(true, "teams-uia");
        runnerAnswers(ok(CONVERSATION));
        TeamsUiaService.TestResult result = service.test(userId, hostId);
        assertThat(result.readable()).isTrue();
        assertThat(result.messageCount()).isEqualTo(1);
        assertThat(result.message()).contains("David Martin").doesNotContain("ER1J");

        runnerAnswers(error("no_conversation", "Aucune conversation ouverte dans Teams."));
        TeamsUiaService.TestResult ko = service.test(userId, hostId);
        assertThat(ko.readable()).isFalse();
        assertThat(ko.code()).isEqualTo("no_conversation");
    }

    @Test
    void capture() {
        declare(true, "teams-uia");
        String jpeg = Base64.getEncoder().encodeToString(new byte[] { (byte) 0xFF, (byte) 0xD8, 7 });
        runnerAnswers(ok("{\"mime\":\"image/jpeg\",\"width\":1600,\"height\":900,\"base64\":\"" + jpeg + "\"}"));
        TeamsUiaService.Capture capture = service.capture(userId, hostId, "sujet");
        assertThat(capture.bytes()).hasSize(3);
        assertThat(capture.width()).isEqualTo(1600);
    }

    @Test
    void posteDAutrui() {
        UUID other = UUID.randomUUID();
        when(hosts.requireOwned(userId, other)).thenThrow(new RunnerHostNotFoundException("Poste introuvable"));
        assertThatThrownBy(() -> service.availability(userId, other)).isInstanceOf(RunnerHostNotFoundException.class);
        assertThatThrownBy(() -> service.test(userId, other)).isInstanceOf(RunnerHostNotFoundException.class);
    }

    // ------------------------------------------------------------------ F-298 / SF-298-01

    private static final String WITH_HISTORY = CONVERSATION.substring(0, CONVERSATION.length() - 1)
            + ",\"history\":{\"scope\":\"last50\",\"steps\":4,\"stop\":\"max\",\"scrolled\":true,"
            + "\"restored\":true}}";

    @Test
    void historiquePasseLaPorteeEtLesIdentifiantsConnusAvecUnDelaiLong() {
        declare(true, "teams-uia", "teams-uia-history");
        org.mockito.ArgumentCaptor<com.fasterxml.jackson.databind.JsonNode> input =
                org.mockito.ArgumentCaptor.forClass(com.fasterxml.jackson.databind.JsonNode.class);
        when(router.call(any(RunnerTarget.class), anyString(), eq(TeamsUiaService.READ_TOOL), input.capture(),
                eq(TeamsUiaService.HISTORY_CALL_TIMEOUT_MS))).thenReturn(ok(WITH_HISTORY));

        TeamsUiaConversation conversation = service.read(userId, hostId, "sujet", "last50",
                java.util.List.of("1797201489024"));

        assertThat(input.getValue().path("history").path("scope").asText()).isEqualTo("last50");
        assertThat(input.getValue().path("history").path("knownIds").get(0).asText()).isEqualTo("1797201489024");
        assertThat(conversation.history().steps()).isEqualTo(4);
        assertThat(conversation.history().scrolled()).isTrue();
        assertThat(conversation.history().notice()).isNull();
        verify(audit).recordCall(eq(userId), any(), anyString(), eq(TeamsUiaService.READ_TOOL),
                eq("Teams (sujet, historique)"), any());
    }

    @Test
    void runnerSansHistoriqueLitLEcranEtLeDit() {
        declare(true, "teams-uia");
        org.mockito.ArgumentCaptor<com.fasterxml.jackson.databind.JsonNode> input =
                org.mockito.ArgumentCaptor.forClass(com.fasterxml.jackson.databind.JsonNode.class);
        when(router.call(any(RunnerTarget.class), anyString(), eq(TeamsUiaService.READ_TOOL), input.capture(),
                eq(TeamsUiaService.CALL_TIMEOUT_MS))).thenReturn(ok(CONVERSATION));

        TeamsUiaConversation conversation = service.read(userId, hostId, "sujet", "last_read", java.util.List.of());

        assertThat(input.getValue().has("history")).isFalse();
        assertThat(conversation.messages()).hasSize(1);
        assertThat(conversation.history().notice()).contains("Mettez à jour le runner");
        assertThat(conversation.history().scrolled()).isFalse();
    }

    @Test
    void porteeEcranNeDemandeJamaisLHistorique() {
        declare(true, "teams-uia", "teams-uia-history");
        org.mockito.ArgumentCaptor<com.fasterxml.jackson.databind.JsonNode> input =
                org.mockito.ArgumentCaptor.forClass(com.fasterxml.jackson.databind.JsonNode.class);
        when(router.call(any(RunnerTarget.class), anyString(), eq(TeamsUiaService.READ_TOOL), input.capture(),
                eq(TeamsUiaService.CALL_TIMEOUT_MS))).thenReturn(ok(CONVERSATION));

        TeamsUiaConversation conversation = service.read(userId, hostId, "agent");

        assertThat(input.getValue().has("history")).isFalse();
        assertThat(conversation.history()).isNull();
    }

    // ------------------------------------------------------------------ F-299 : non lues

    static final String SWEEP = "{\"origin\":{\"title\":\"Emma\",\"restored\":true},\"conversations\":["
            + "{\"label\":\"Projet X\",\"type\":\"group\",\"mention\":true,\"ok\":true,\"title\":\"Projet X\","
            + "\"windowTitle\":\"Conversation | Projet X | Microsoft Teams\",\"messages\":[{\"id\":\"1797000000000\","
            + "\"author\":\"Bob\",\"text\":\"salut\",\"timestampIso\":\"2026-12-14T09:00\",\"links\":[]}],"
            + "\"history\":{\"scope\":\"last_read\",\"steps\":0,\"stop\":\"max\"}},"
            + "{\"label\":\"Roster\",\"type\":\"meeting\",\"ok\":false,\"error\":\"introuvable\"}],"
            + "\"overCap\":0,\"hidden\":1,\"channels\":13,\"budgetSkipped\":[\"Bi-Monthly\"],\"durationMs\":42000}";

    @Test
    void nonLuesSansLaCapaciteDemandeDeMettreAJour() {
        declare(true, "teams-uia", "teams-uia-history");

        assertThatThrownBy(() -> service.listUnread(userId, hostId, "sujet"))
                .isInstanceOf(TeamsUiaException.class).hasMessageContaining("Mettez à jour le runner");
        assertThatThrownBy(() -> service.sweepUnread(userId, hostId, "sujet", java.util.List.of()))
                .isInstanceOf(TeamsUiaException.class).hasMessageContaining("Mettez à jour le runner");
        verify(router, never()).call(any(RunnerTarget.class), anyString(), anyString(), any(), anyLong());
    }

    @Test
    void listeDesNonLuesSansRienOuvrir() {
        declare(true, "teams-uia", "teams-uia-unread");
        org.mockito.ArgumentCaptor<com.fasterxml.jackson.databind.JsonNode> input =
                org.mockito.ArgumentCaptor.forClass(com.fasterxml.jackson.databind.JsonNode.class);
        when(router.call(any(RunnerTarget.class), anyString(), eq(TeamsUiaService.READ_TOOL), input.capture(),
                eq(TeamsUiaService.CALL_TIMEOUT_MS))).thenReturn(ok("{\"originTitle\":\"Emma\",\"originFound\":true,"
                        + "\"conversations\":[{\"label\":\"Projet X\",\"type\":\"group\",\"mention\":true}],"
                        + "\"overCap\":0,\"hidden\":1,\"channels\":13,\"estimateSeconds\":15}"));

        TeamsUiaUnread.Listing listing = service.listUnread(userId, hostId, "sujet");

        assertThat(input.getValue().path("unread").path("mode").asText()).isEqualTo("list");
        assertThat(listing.conversations()).extracting(TeamsUiaUnread.Entry::label).containsExactly("Projet X");
        assertThat(listing.channels()).isEqualTo(13);
        assertThat(listing.estimateSeconds()).isEqualTo(15);
    }

    @Test
    void releveAvecLesIdentifiantsConnusEtUnDelaiLong() {
        declare(true, "teams-uia", "teams-uia-unread");
        org.mockito.ArgumentCaptor<com.fasterxml.jackson.databind.JsonNode> input =
                org.mockito.ArgumentCaptor.forClass(com.fasterxml.jackson.databind.JsonNode.class);
        when(router.call(any(RunnerTarget.class), anyString(), eq(TeamsUiaService.READ_TOOL), input.capture(),
                eq(TeamsUiaService.UNREAD_CALL_TIMEOUT_MS))).thenReturn(ok(SWEEP));

        TeamsUiaUnread.Sweep sweep = service.sweepUnread(userId, hostId, "sujet", java.util.List.of("17"));

        assertThat(input.getValue().path("unread").path("mode").asText()).isEqualTo("sweep");
        assertThat(input.getValue().path("unread").path("knownIds").get(0).asText()).isEqualTo("17");
        assertThat(sweep.groups()).hasSize(2);
        assertThat(sweep.groups().get(0).conversation().messages()).hasSize(1);
        assertThat(sweep.groups().get(1).ok()).isFalse();
        assertThat(sweep.groups().get(1).error()).isEqualTo("introuvable");
        assertThat(sweep.restored()).isTrue();
        assertThat(sweep.budgetSkipped()).containsExactly("Bi-Monthly");
        verify(audit).recordCall(eq(userId), any(), anyString(), eq(TeamsUiaService.READ_TOOL),
                eq("Teams (sujet, relevé des non lues)"), any());
    }

    @Test
    void unSeulReleveALaFoisParPoste() throws Exception {
        declare(true, "teams-uia", "teams-uia-unread");
        java.util.concurrent.CountDownLatch inCall = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        when(router.call(any(RunnerTarget.class), anyString(), anyString(), any(), anyLong())).thenAnswer(a -> {
            inCall.countDown();
            release.await(5, java.util.concurrent.TimeUnit.SECONDS);
            return ok(SWEEP);
        });
        Thread first = new Thread(() -> service.sweepUnread(userId, hostId, "sujet", java.util.List.of()));
        first.start();
        try {
            assertThat(inCall.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> service.sweepUnread(userId, hostId, "sujet", java.util.List.of()))
                    .isInstanceOf(TeamsUiaException.class).hasMessageContaining("déjà en cours");
        } finally {
            release.countDown();
            first.join(5_000);
        }
        assertThat(service.sweepUnread(userId, hostId, "sujet", java.util.List.of()).groups()).hasSize(2);
    }
}

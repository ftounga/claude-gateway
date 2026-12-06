package fr.claudegateway.teamsuia;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.atelier.deposit.DepositResponse;
import fr.claudegateway.atelier.deposit.WorkspaceDepositService;

/** F-283 / SF-283-03 — messages nouveaux, mémoire, capture, bloc. */
class TeamsUiaCollectServiceTest {

    private final UUID userId = UUID.randomUUID();
    private final UUID workspaceId = UUID.randomUUID();
    private final UUID hostId = UUID.randomUUID();
    private WorkspaceService workspaces;
    private TeamsUiaService teamsUia;
    private TeamsUiaSentMessageRepository sent;
    private WorkspaceDepositService deposits;
    private TeamsUiaCollectService service;

    @BeforeEach
    void setUp() {
        workspaces = mock(WorkspaceService.class);
        teamsUia = mock(TeamsUiaService.class);
        sent = mock(TeamsUiaSentMessageRepository.class);
        deposits = mock(WorkspaceDepositService.class);
        service = new TeamsUiaCollectService(workspaces, teamsUia, sent, deposits);
        when(workspaces.requireOwned(userId, workspaceId)).thenReturn(Workspace.builder().id(workspaceId)
                .userId(userId).hostId(hostId).executionTarget(WorkspaceExecutionTarget.RUNNER).build());
    }

    private static TeamsUiaConversation.Message message(String id, String author, boolean mine, String text,
            boolean image) {
        return new TeamsUiaConversation.Message(id, author, mine, "mercredi 2 décembre 2026 10:39",
                "2026-12-02T10:39", text, List.of("https://x/ER1J-588483"), image);
    }

    private void conversation(TeamsUiaConversation.Message... messages) {
        when(teamsUia.read(userId, hostId, "sujet")).thenReturn(
                new TeamsUiaConversation("David Martin", "Conversation | David Martin | Microsoft Teams", 1016, 1900,
                        List.of(messages)));
    }

    @Test
    void neRendQueLesMessagesNouveauxEtLesRetient() {
        conversation(message("1", "David Martin", false, "Ancien", false),
                message("2", "David Martin", false, "Le ticket bloque.", false),
                message("3", null, true, "Je regarde.", false));
        when(sent.findMessageIds(userId, workspaceId, "david martin")).thenReturn(List.of("1"));

        TeamsUiaCollectService.CollectResult result = service.collect(userId, workspaceId, false, "sujet");

        assertThat(result.newCount()).isEqualTo(2);
        assertThat(result.totalCount()).isEqualTo(3);
        assertThat(result.block()).startsWith("Conversation Teams « David Martin » — 2 nouveaux messages")
                .contains("— David Martin, 02/12 10:39 :\nLe ticket bloque.")
                .contains("— Moi, 02/12 10:39 :\nJe regarde.")
                .contains("Liens : https://x/ER1J-588483")
                .doesNotContain("Ancien");
        ArgumentCaptor<TeamsUiaSentMessage> saved = ArgumentCaptor.forClass(TeamsUiaSentMessage.class);
        verify(sent, times(2)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(TeamsUiaSentMessage::getMessageId).containsExactly("2", "3");
        assertThat(saved.getAllValues()).allSatisfy(s -> {
            assertThat(s.getUserId()).isEqualTo(userId);
            assertThat(s.getWorkspaceId()).isEqualTo(workspaceId);
        });
        verify(teamsUia, never()).capture(any(), any(), any());
    }

    @Test
    void rienDeNouveau() {
        conversation(message("1", "David Martin", false, "Ancien", false));
        when(sent.findMessageIds(userId, workspaceId, "david martin")).thenReturn(List.of("1"));
        TeamsUiaCollectService.CollectResult result = service.collect(userId, workspaceId, false, "sujet");
        assertThat(result.newCount()).isZero();
        assertThat(result.block()).isNull();
        verify(sent, never()).save(any());
    }

    @Test
    void toutInsererPasseOutreLaMemoire() {
        conversation(message("1", "David Martin", false, "Ancien", false));
        when(sent.findMessageIds(userId, workspaceId, "david martin")).thenReturn(List.of("1"));
        TeamsUiaCollectService.CollectResult result = service.collect(userId, workspaceId, true, "sujet");
        assertThat(result.newCount()).isEqualTo(1);
        assertThat(result.block()).contains("— 1 message").contains("Ancien");
    }

    @Test
    void uneImageEstJointeParUneCaptureDeposee() {
        conversation(message("9", "David Martin", false, "Regarde ça", true));
        when(teamsUia.capture(userId, hostId, "sujet"))
                .thenReturn(new TeamsUiaService.Capture("image/jpeg", 1600, 900, new byte[] { 1, 2 }));
        DepositResponse.DepositedFile file = new DepositResponse.DepositedFile(UUID.randomUUID(),
                ".atelier/entrees/teams-capture.jpg", 2, "RUNNER");
        when(deposits.deposit(eq(userId), eq(workspaceId), anyList())).thenReturn(new DepositResponse(List.of(file)));

        TeamsUiaCollectService.CollectResult result = service.collect(userId, workspaceId, false, "sujet");
        assertThat(result.deposits()).containsExactly(file);
        assertThat(result.imageNotice()).isNull();
        assertThat(result.block()).contains("[image dans le message]");
    }

    @Test
    void captureImpossibleLeBlocPartQuandMeme() {
        conversation(message("9", "David Martin", false, "Regarde ça", true));
        when(teamsUia.capture(userId, hostId, "sujet"))
                .thenThrow(new TeamsUiaException("teams_minimized", "Teams est réduit : affichez sa fenêtre pour la capture."));
        TeamsUiaCollectService.CollectResult result = service.collect(userId, workspaceId, false, "sujet");
        assertThat(result.deposits()).isEmpty();
        assertThat(result.block()).contains("Regarde ça").contains("Image non jointe : Teams est réduit");
    }

    @Test
    void sujetSansPoste() {
        UUID hosted = UUID.randomUUID();
        when(workspaces.requireOwned(userId, hosted)).thenReturn(Workspace.builder().id(hosted).userId(userId)
                .executionTarget(WorkspaceExecutionTarget.SANDBOX).build());
        assertThatThrownBy(() -> service.collect(userId, hosted, false, "sujet"))
                .isInstanceOf(TeamsUiaException.class).hasMessage(TeamsUiaCollectService.NO_HOST);
        assertThat(service.availability(userId, hosted)).isNull();
    }

    @Test
    void cleDeConversationEtBlocBorne() {
        assertThat(TeamsUiaCollectService.conversationKey("  Projet  X | Général ")).isEqualTo("projet x | général");
        TeamsUiaConversation.Message big = message("1", "A", false, "x".repeat(40_000), false);
        TeamsUiaConversation.Message big2 = message("2", "A", false, "y".repeat(40_000), false);
        String block = TeamsUiaBlockFormatter.format("T", List.of(big, big2), true);
        assertThat(block).contains("1 plus ancien(s) omis").doesNotContain("xxxx");
    }
}

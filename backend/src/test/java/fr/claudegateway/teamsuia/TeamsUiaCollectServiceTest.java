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

import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.atelier.deposit.DepositConsumptionService;
import fr.claudegateway.atelier.deposit.DepositResponse;
import fr.claudegateway.atelier.deposit.WorkspaceDepositService;
import fr.claudegateway.runner.host.RunnerHostService;

/**
 * F-283 / SF-283-03 puis F-285 / SF-285-01 — aperçu sans consommation, sélection, capture, sujet habituel, envoi qui
 * consomme, annulation, carte.
 */
class TeamsUiaCollectServiceTest {

    private final UUID userId = UUID.randomUUID();
    private final UUID workspaceId = UUID.randomUUID();
    private final UUID hostId = UUID.randomUUID();
    private WorkspaceService workspaces;
    private WorkspaceRepository workspaceRepository;
    private TeamsUiaService teamsUia;
    private TeamsUiaSentMessageRepository sent;
    private TeamsUiaCollectionRepository collections;
    private WorkspaceDepositService deposits;
    private DepositConsumptionService consumption;
    private TeamsUiaCollectService service;
    private final Map<UUID, TeamsUiaCollection> stored = new HashMap<>();

    @BeforeEach
    void setUp() {
        workspaces = mock(WorkspaceService.class);
        workspaceRepository = mock(WorkspaceRepository.class);
        teamsUia = mock(TeamsUiaService.class);
        sent = mock(TeamsUiaSentMessageRepository.class);
        collections = mock(TeamsUiaCollectionRepository.class);
        deposits = mock(WorkspaceDepositService.class);
        consumption = mock(DepositConsumptionService.class);
        service = new TeamsUiaCollectService(workspaces, workspaceRepository, teamsUia, sent, collections, deposits,
                consumption, mock(RunnerHostService.class), new ObjectMapper());
        when(workspaces.requireOwned(userId, workspaceId)).thenReturn(Workspace.builder().id(workspaceId)
                .userId(userId).hostId(hostId).executionTarget(WorkspaceExecutionTarget.RUNNER).build());
        when(collections.save(any(TeamsUiaCollection.class))).thenAnswer(inv -> {
            TeamsUiaCollection row = inv.getArgument(0);
            stored.put(row.getId(), row);
            return row;
        });
        when(collections.findByIdAndUserIdAndWorkspaceId(any(), any(), any())).thenAnswer(inv -> Optional
                .ofNullable(stored.get((UUID) inv.getArgument(0)))
                .filter(r -> r.getUserId().equals(inv.getArgument(1)) && r.getWorkspaceId().equals(inv.getArgument(2))));
        when(collections.markSent(any(), any(), any(), any())).thenAnswer(inv -> {
            TeamsUiaCollection row = stored.get((UUID) inv.getArgument(0));
            if (row == null || !row.isOpen() || !row.getUserId().equals(inv.getArgument(1))) {
                return 0;
            }
            row.setStatus(TeamsUiaCollection.STATUS_SENT);
            return 1;
        });
        when(sent.findFirstByUserIdAndConversationKeyOrderBySentAtDesc(any(), any())).thenReturn(Optional.empty());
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
    void lApercuNeRendQueLesNouveauxEtNeConsommeRien() {
        conversation(message("1", "David Martin", false, "Ancien", false),
                message("2", "David Martin", false, "Le ticket bloque.", false),
                message("3", null, true, "Je regarde.", false));
        when(sent.findMessageIds(userId, workspaceId, "david martin")).thenReturn(List.of("1"));

        TeamsUiaCollectService.CollectResult result = service.collect(userId, workspaceId, false, "sujet");

        assertThat(result.id()).isNotNull();
        assertThat(result.status()).isEqualTo(TeamsUiaCollection.STATUS_PREVIEW);
        assertThat(result.newCount()).isEqualTo(2);
        assertThat(result.totalCount()).isEqualTo(3);
        // D4 : le bloc reste celui de F-283, au caractère près.
        assertThat(result.block()).isEqualTo("Conversation Teams « David Martin » — 2 nouveaux messages\n"
                + "— David Martin, 02/12 10:39 :\nLe ticket bloque.\nLiens : https://x/ER1J-588483\n"
                + "— Moi, 02/12 10:39 :\nJe regarde.\nLiens : https://x/ER1J-588483");
        assertThat(result.messages()).extracting(TeamsUiaCollectService.PreviewMessage::id).containsExactly("2", "3");
        assertThat(result.messages().get(1).mine()).isTrue();
        assertThat(result.messages().get(0).time()).isEqualTo("02/12 10:39");
        // D2 : rien n'est retenu à la lecture.
        verify(sent, never()).save(any());
        verify(teamsUia, never()).capture(any(), any(), any());
    }

    @Test
    void lEnvoiConsommeLesMessagesSelectionnes() {
        conversation(message("1", "David Martin", false, "Ancien", false),
                message("2", "David Martin", false, "Le ticket bloque.", false));
        when(sent.findMessageIds(userId, workspaceId, "david martin")).thenReturn(List.of("1"));
        UUID id = service.collect(userId, workspaceId, false, "sujet").id();

        assertThat(service.commit(userId, workspaceId, id)).isTrue();

        ArgumentCaptor<TeamsUiaSentMessage> saved = ArgumentCaptor.forClass(TeamsUiaSentMessage.class);
        verify(sent, times(1)).save(saved.capture());
        assertThat(saved.getValue().getMessageId()).isEqualTo("2");
        assertThat(saved.getValue().getUserId()).isEqualTo(userId);
        assertThat(saved.getValue().getWorkspaceId()).isEqualTo(workspaceId);
        assertThat(stored.get(id).getStatus()).isEqualTo(TeamsUiaCollection.STATUS_SENT);

        // Renvoyé (précision refusée puis message) : la carte suit, rien n'est consommé deux fois.
        assertThat(service.commit(userId, workspaceId, id)).isTrue();
        verify(sent, times(1)).save(any());
    }

    @Test
    void uneReferenceDAutruiOuAnnuleeEstIgnoree() {
        conversation(message("2", "David Martin", false, "Le ticket bloque.", false));
        UUID id = service.collect(userId, workspaceId, false, "sujet").id();

        assertThat(service.commit(UUID.randomUUID(), workspaceId, id)).isFalse();
        assertThat(service.commit(userId, UUID.randomUUID(), id)).isFalse();
        assertThat(service.commit(userId, workspaceId, UUID.randomUUID())).isFalse();
        assertThat(service.commit(userId, workspaceId, null)).isFalse();

        service.cancel(userId, workspaceId, id);
        assertThat(service.commit(userId, workspaceId, id)).isFalse();
        verify(sent, never()).save(any());
    }

    @Test
    void annulerNeConsommeRienEtEcarteLaCapture() {
        conversation(message("9", "David Martin", false, "Regarde ça", true));
        when(teamsUia.capture(userId, hostId, "sujet"))
                .thenReturn(new TeamsUiaService.Capture("image/jpeg", 1600, 900, new byte[] { 1, 2 }));
        DepositResponse.DepositedFile file = new DepositResponse.DepositedFile(UUID.randomUUID(),
                ".atelier/entrees/teams-capture.jpg", 2, "RUNNER");
        when(deposits.deposit(eq(userId), eq(workspaceId), anyList())).thenReturn(new DepositResponse(List.of(file)));
        UUID id = service.collect(userId, workspaceId, false, "sujet").id();

        service.cancel(userId, workspaceId, id);

        assertThat(stored.get(id).getStatus()).isEqualTo(TeamsUiaCollection.STATUS_CANCELLED);
        verify(consumption).consumeForMessage(userId, workspaceId, List.of(file.id()));
        verify(sent, never()).save(any());
        assertThatThrownBy(() -> service.cancel(userId, workspaceId, id)).isInstanceOf(TeamsUiaException.class)
                .hasMessage(TeamsUiaCollectService.CLOSED);
        assertThatThrownBy(() -> service.cancel(userId, workspaceId, UUID.randomUUID()))
                .isInstanceOf(TeamsUiaCollectionNotFoundException.class);
    }

    @Test
    void rienDeNouveauPuisToutInclure() {
        conversation(message("1", "David Martin", false, "Ancien", false));
        when(sent.findMessageIds(userId, workspaceId, "david martin")).thenReturn(List.of("1"));
        TeamsUiaCollectService.CollectResult result = service.collect(userId, workspaceId, false, "sujet");
        assertThat(result.newCount()).isZero();
        assertThat(result.block()).isNull();
        assertThat(result.messages()).isEmpty();

        TeamsUiaCollectService.CollectResult all = service.includeAll(userId, workspaceId, result.id());
        assertThat(all.includeAll()).isTrue();
        assertThat(all.newCount()).isEqualTo(1);
        assertThat(all.block()).contains("— 1 message").contains("Ancien");
        // Tout inclure ne relit pas Teams.
        verify(teamsUia, times(1)).read(any(), any(), any());

        // Le message était déjà retenu pour ce sujet : l'envoi ne le duplique pas.
        assertThat(service.commit(userId, workspaceId, result.id())).isTrue();
        verify(sent, never()).save(any());
    }

    @Test
    void toutInsererDEmbleePasseOutreLaMemoire() {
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
        assertThat(service.card(stored.get(result.id())).deposits()).containsExactly(file.path());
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
    void leSujetHabituelEstDitQuandCEstUnAutre() {
        UUID other = UUID.randomUUID();
        when(sent.findFirstByUserIdAndConversationKeyOrderBySentAtDesc(userId, "david martin")).thenReturn(Optional.of(
                TeamsUiaSentMessage.builder().userId(userId).workspaceId(other).conversationKey("david martin")
                        .messageId("1").sentAt(OffsetDateTime.now()).build()));
        when(workspaceRepository.findByIdAndUserId(other, userId))
                .thenReturn(Optional.of(Workspace.builder().id(other).userId(userId).name("Facturation").build()));
        conversation(message("2", "David Martin", false, "Le ticket bloque.", false));

        TeamsUiaCollectService.CollectResult result = service.collect(userId, workspaceId, false, "sujet");

        assertThat(result.usualSubject()).isEqualTo(new TeamsUiaCollectService.UsualSubject(other, "Facturation"));
        // Même sujet : pas d'avertissement.
        assertThat(service.usualSubject(userId, "david martin", other)).isNull();
    }

    @Test
    void sujetHabituelSupprimeOuDUnAutreCompteNEstJamaisDit() {
        UUID other = UUID.randomUUID();
        when(sent.findFirstByUserIdAndConversationKeyOrderBySentAtDesc(userId, "david martin")).thenReturn(Optional.of(
                TeamsUiaSentMessage.builder().userId(userId).workspaceId(other).conversationKey("david martin")
                        .messageId("1").sentAt(OffsetDateTime.now()).build()));
        when(workspaceRepository.findByIdAndUserId(other, userId)).thenReturn(Optional.empty());
        assertThat(service.usualSubject(userId, "david martin", workspaceId)).isNull();
    }

    @Test
    void sujetSansPoste() {
        UUID hosted = UUID.randomUUID();
        when(workspaces.requireOwned(userId, hosted)).thenReturn(Workspace.builder().id(hosted).userId(userId)
                .executionTarget(WorkspaceExecutionTarget.SANDBOX).build());
        assertThatThrownBy(() -> service.collect(userId, hosted, false, "sujet"))
                .isInstanceOf(TeamsUiaException.class).hasMessage(TeamsUiaCollectService.NO_HOST);
        assertThat(service.availability(userId, hosted)).isNull();
        assertThat(service.hostName(userId, hosted)).isNull();
    }

    @Test
    void laCarteNeMontreQueLesMessagesEnvoyes() {
        conversation(message("1", "David Martin", false, "Ancien", false),
                message("2", "David Martin", false, "Le ticket bloque.", false));
        when(sent.findMessageIds(userId, workspaceId, "david martin")).thenReturn(List.of("1"));
        UUID id = service.collect(userId, workspaceId, false, "sujet").id();
        when(collections.findByUserIdAndWorkspaceIdAndIdIn(userId, workspaceId, List.of(id)))
                .thenReturn(List.of(stored.get(id)));

        TeamsUiaCard card = service.cards(userId, workspaceId, List.of(id)).get(id);

        assertThat(card.title()).isEqualTo("David Martin");
        assertThat(card.origin()).isEqualTo(TeamsUiaCollection.ORIGIN_SUBJECT);
        assertThat(card.messages()).extracting(TeamsUiaCollectService.PreviewMessage::text)
                .containsExactly("Le ticket bloque.");
        assertThat(card.block()).startsWith("Conversation Teams « David Martin » — 1 nouveau message");
        assertThat(service.cards(userId, workspaceId, List.of())).isEmpty();
    }

    @Test
    void cleDeConversationEtBlocBorne() {
        assertThat(TeamsUiaCollectService.conversationKey("  Projet  X | Général ")).isEqualTo("projet x | général");
        TeamsUiaConversation.Message big = message("1", "A", false, "x".repeat(40_000), false);
        TeamsUiaConversation.Message big2 = message("2", "A", false, "y".repeat(40_000), false);
        String block = TeamsUiaBlockFormatter.format("T", List.of(big, big2), true);
        assertThat(block).contains("1 plus ancien(s) omis").doesNotContain("xxxx");
    }

    // ------------------------------------------------------------------ F-298 / SF-298-01

    private void history(String scope, TeamsUiaConversation.History history, TeamsUiaConversation.Message... messages) {
        when(teamsUia.read(eq(userId), eq(hostId), eq("sujet"), eq(scope), anyList())).thenReturn(
                new TeamsUiaConversation("David Martin", "Conversation | David Martin | Microsoft Teams", 400, 9000,
                        List.of(messages), history));
    }

    @Test
    void derniereLecturePasseLesIdentifiantsDuSujetEtNeSelectionneQueLesNouveaux() {
        TeamsUiaSentMessage old = TeamsUiaSentMessage.builder().id(UUID.randomUUID()).userId(userId)
                .workspaceId(workspaceId).conversationKey("david martin").messageId("1").sentAt(OffsetDateTime.now())
                .build();
        when(sent.findTop200ByUserIdAndWorkspaceIdOrderBySentAtDesc(userId, workspaceId)).thenReturn(List.of(old));
        when(sent.findMessageIds(userId, workspaceId, "david martin")).thenReturn(List.of("1"));
        history("last_read", new TeamsUiaConversation.History("last_read", 3, "known", true, true, null),
                message("1", "David Martin", false, "Ancien", false),
                message("2", "David Martin", false, "Nouveau", false));

        TeamsUiaCollectService.CollectResult result = service.collect(userId, workspaceId, false, "sujet",
                TeamsUiaCollection.STATUS_PREVIEW, "last_read");

        verify(teamsUia).read(userId, hostId, "sujet", "last_read", List.of("1"));
        assertThat(result.newCount()).isEqualTo(1);
        assertThat(result.totalCount()).isEqualTo(2);
        assertThat(result.includeAll()).isFalse();
        assertThat(result.history().count()).isEqualTo(2);
        assertThat(result.history().stopLabel()).contains("dernier message déjà envoyé");
        assertThat(result.history().trace()).contains("défilé").contains("remise en bas");
        assertThat(result.history().fromIso()).isEqualTo("2026-12-02T10:39");
    }

    @Test
    void porteesExplicitesSelectionnentToutSansIdentifiantsConnus() {
        history("last50", new TeamsUiaConversation.History("last50", 4, "max", true, false, null),
                message("1", "David Martin", false, "Ancien", false),
                message("2", "David Martin", false, "Nouveau", false));
        when(sent.findMessageIds(userId, workspaceId, "david martin")).thenReturn(List.of("1"));

        TeamsUiaCollectService.CollectResult result = service.collect(userId, workspaceId, false, "sujet",
                TeamsUiaCollection.STATUS_PREVIEW, "LAST50");

        verify(teamsUia).read(userId, hostId, "sujet", "last50", List.of());
        verify(sent, never()).findTop200ByUserIdAndWorkspaceIdOrderBySentAtDesc(any(), any());
        assertThat(result.includeAll()).isTrue();
        assertThat(result.newCount()).isEqualTo(2);
        assertThat(result.history().trace()).contains("n'a pas pu être remise en bas");
    }

    @Test
    void porteeInconnueRefusee() {
        assertThatThrownBy(() -> service.collect(userId, workspaceId, false, "sujet",
                TeamsUiaCollection.STATUS_PREVIEW, "tout")).isInstanceOf(IllegalArgumentException.class);
        verify(teamsUia, never()).read(any(), any(), any());
    }

    @Test
    void ecranSansHistoriqueGardeLaReponseF283() {
        conversation(message("1", "David Martin", false, "Bonjour", false));
        TeamsUiaCollectService.CollectResult result = service.collect(userId, workspaceId, false, "sujet");
        assertThat(result.history()).isNull();
    }
}

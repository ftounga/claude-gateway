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

    /** F-302 / SF-302-01 — la capture passe ses messages au détecteur ; une erreur de détection ne la casse pas. */
    @Test
    void laCaptureRapprocheLesMessagesMoiSansJamaisEchouer() {
        conversation(message("1", "David Martin", false, "Le ticket bloque.", false),
                message("2", null, true, "Je regarde le ticket ER1J ce matin et je reviens vers toi.", false));
        fr.claudegateway.atelier.sends.SentDetectionService detection =
                mock(fr.claudegateway.atelier.sends.SentDetectionService.class);
        service.setSentDetection(detection);
        fr.claudegateway.atelier.sends.SentDetectionService.Detection found =
                new fr.claudegateway.atelier.sends.SentDetectionService.Detection(List.of(
                        new fr.claudegateway.atelier.sends.SentDetectionService.Item(UUID.randomUUID(), 0, "Je regarde…",
                                null, 92, "David Martin", "02/12 10:39")), List.of());
        when(detection.detect(eq(userId), any(), any(), eq("David Martin"))).thenReturn(found);

        TeamsUiaCollectService.CollectResult result = service.collect(userId, workspaceId, false, "sujet");

        assertThat(result.detection()).isSameAs(found);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<fr.claudegateway.atelier.sends.SentDetectionService.Seen>> seen =
                ArgumentCaptor.forClass(List.class);
        verify(detection).detect(eq(userId), any(), seen.capture(), eq("David Martin"));
        assertThat(seen.getValue()).extracting(fr.claudegateway.atelier.sends.SentDetectionService.Seen::mine)
                .containsExactly(false, true);

        // Rien de reconnu : pas de champ ; une erreur : la capture est rendue quand même.
        when(detection.detect(eq(userId), any(), any(), any())).thenReturn(
                new fr.claudegateway.atelier.sends.SentDetectionService.Detection(List.of(), List.of()));
        assertThat(service.collect(userId, workspaceId, false, "sujet").detection()).isNull();
        when(detection.detect(eq(userId), any(), any(), any())).thenThrow(new IllegalStateException("boom"));
        TeamsUiaCollectService.CollectResult failed = service.collect(userId, workspaceId, false, "sujet");
        assertThat(failed.detection()).isNull();
        assertThat(failed.id()).isNotNull();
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

    // ------------------------------------------------------------------ F-299 : non lues

    private static TeamsUiaUnread.Group group(String title, TeamsUiaConversation.Message... messages) {
        return new TeamsUiaUnread.Group(title, "group", false, true, null,
                new TeamsUiaConversation(title, "Conversation | " + title + " | Microsoft Teams", 100, 3000,
                        List.of(messages), new TeamsUiaConversation.History("last_read", 1, "known", true, true, null)));
    }

    private void sweep(TeamsUiaUnread.Group... groups) {
        when(teamsUia.sweepUnread(eq(userId), eq(hostId), eq("sujet"), anyList())).thenReturn(
                new TeamsUiaUnread.Sweep("Emma", true, List.of(groups), 0, 1, 13, List.of("Bi-Monthly"), 42_000L));
    }

    /** F-299 / SF-299-03 — le terminal du poste (vue globale), seul lieu du relevé des non lues. */
    private void central() {
        when(workspaces.requireOwned(userId, workspaceId)).thenReturn(Workspace.builder().id(workspaceId)
                .userId(userId).hostId(hostId).hostTerminal(true).executionTarget(WorkspaceExecutionTarget.RUNNER)
                .build());
    }

    @Test
    void horsDuTerminalDuPosteLaListeEtLeReleveDesNonLuesSontRefuses() {
        assertThatThrownBy(() -> service.unreadList(userId, workspaceId))
                .isInstanceOfSatisfying(TeamsUiaException.class,
                        e -> assertThat(e.code()).isEqualTo("unread_central_only"))
                .hasMessageContaining("terminal du poste");
        assertThatThrownBy(() -> service.collect(userId, workspaceId, false, "sujet",
                TeamsUiaCollection.STATUS_PREVIEW, "unread"))
                .isInstanceOfSatisfying(TeamsUiaException.class,
                        e -> assertThat(e.code()).isEqualTo("unread_central_only"));
        verify(teamsUia, never()).listUnread(any(), any(), any());
        verify(teamsUia, never()).sweepUnread(any(), any(), any(), anyList());
        verify(collections, never()).save(any());
    }

    @Test
    void laListeAnnonceLePremierPlanEtCeQuiNeSeraPasReleve() {
        central();
        when(teamsUia.listUnread(userId, hostId, "sujet")).thenReturn(new TeamsUiaUnread.Listing("Emma", true,
                List.of(new TeamsUiaUnread.Entry("Projet X", "group", true)), 2, 1, 13, 15));

        TeamsUiaCollectService.UnreadListView view = service.unreadList(userId, workspaceId);

        assertThat(view.announce()).contains("premier plan pendant ~15 s").contains("« Emma »")
                .contains("marquées lues");
        assertThat(view.notice()).contains("2 autres conversations").contains("Voir plus").contains("13 canaux");
        verify(teamsUia, never()).sweepUnread(any(), any(), any(), anyList());
    }

    @Test
    void sansOrigineLaListeLeDitSansAnnonce() {
        central();
        when(teamsUia.listUnread(userId, hostId, "sujet")).thenReturn(new TeamsUiaUnread.Listing("Calendrier", false,
                List.of(new TeamsUiaUnread.Entry("Projet X", "group", false)), 0, 0, 0, 15));

        TeamsUiaCollectService.UnreadListView view = service.unreadList(userId, workspaceId);

        assertThat(view.announce()).isNull();
        assertThat(view.notice()).contains("Ouvrez une conversation");
    }

    @Test
    void releveRegroupeParConversationNouveauxParConversationSansCapture() {
        central();
        TeamsUiaSentMessage old = TeamsUiaSentMessage.builder().id(UUID.randomUUID()).userId(userId)
                .workspaceId(workspaceId).conversationKey("projet x").messageId("10").sentAt(OffsetDateTime.now())
                .build();
        when(sent.findTop200ByUserIdAndWorkspaceIdOrderBySentAtDesc(userId, workspaceId)).thenReturn(List.of(old));
        when(sent.findMessageIds(userId, workspaceId, "projet x")).thenReturn(List.of("10"));
        when(sent.findMessageIds(userId, workspaceId, "roster")).thenReturn(List.of());
        sweep(group("Projet X", message("10", "Bob", false, "déjà vu", false), message("11", "Bob", false, "neuf", true)),
                new TeamsUiaUnread.Group("Réunion", "meeting", true, false, "la conversation ne s'est pas ouverte", null),
                group("Roster", message("20", "Léa", false, "coucou", false)));

        TeamsUiaCollectService.CollectResult result = service.collect(userId, workspaceId, false, "sujet",
                TeamsUiaCollection.STATUS_PREVIEW, "unread");

        verify(teamsUia).sweepUnread(userId, hostId, "sujet", List.of("10"));
        assertThat(result.title()).isEqualTo("Conversations non lues (2)");
        assertThat(result.newCount()).isEqualTo(2);
        assertThat(result.totalCount()).isEqualTo(3);
        assertThat(result.messages()).extracting(TeamsUiaCollectService.PreviewMessage::conversation)
                .containsExactly("Projet X", "Roster");
        assertThat(result.block()).startsWith("Conversations Teams non lues relevées (2) :")
                .contains("Conversation Teams « Projet X » — 1 nouveau message")
                .contains("Conversation Teams « Roster » — 1 nouveau message")
                .doesNotContain("déjà vu");
        // Pas de capture : elle montrerait la conversation d'origine.
        verify(teamsUia, never()).capture(any(), any(), any());
        assertThat(result.imageNotice()).contains("Images non jointes");
        TeamsUiaCollectService.UnreadView unread = result.unread();
        assertThat(unread.groups()).extracting(TeamsUiaCollectService.UnreadGroupView::title)
                .containsExactly("Projet X", "Réunion", "Roster");
        assertThat(unread.groups().get(0).count()).isEqualTo(2);
        assertThat(unread.groups().get(0).newCount()).isEqualTo(1);
        assertThat(unread.groups().get(1).ok()).isFalse();
        assertThat(unread.groups().get(1).error()).contains("ne s'est pas ouverte");
        assertThat(unread.trace()).contains("premier plan pendant 42 s").contains("revenu sur « Emma »");
        assertThat(unread.notice()).contains("Voir plus").contains("13 canaux").contains("Bi-Monthly");
        verify(sent, never()).save(any());
    }

    @Test
    void lEnvoiDuReleveRetientChaqueMessageSousSaConversation() {
        central();
        when(sent.findMessageIds(any(), any(), any())).thenReturn(List.of());
        sweep(group("Projet X", message("11", "Bob", false, "neuf", false)),
                group("Roster", message("20", "Léa", false, "coucou", false)));
        UUID id = service.collect(userId, workspaceId, false, "sujet", TeamsUiaCollection.STATUS_PREVIEW, "unread").id();

        assertThat(service.commit(userId, workspaceId, id)).isTrue();

        ArgumentCaptor<TeamsUiaSentMessage> saved = ArgumentCaptor.forClass(TeamsUiaSentMessage.class);
        verify(sent, times(2)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(TeamsUiaSentMessage::getConversationKey)
                .containsExactly("projet x", "roster");
        assertThat(saved.getAllValues()).allMatch(m -> m.getUserId().equals(userId)
                && m.getWorkspaceId().equals(workspaceId));
    }

    @Test
    void retourNonVerifieEstDitEnAvertissement() {
        central();
        when(sent.findMessageIds(any(), any(), any())).thenReturn(List.of());
        when(teamsUia.sweepUnread(eq(userId), eq(hostId), eq("sujet"), anyList())).thenReturn(
                new TeamsUiaUnread.Sweep("Emma", false, List.of(group("Projet X", message("11", "Bob", false, "x",
                        false))), 0, 0, 0, List.of(), 9_000L));

        TeamsUiaCollectService.CollectResult result = service.collect(userId, workspaceId, false, "sujet",
                TeamsUiaCollection.STATUS_PREVIEW, "unread");

        assertThat(result.unread().restored()).isFalse();
        assertThat(result.unread().trace()).contains("n'a pas pu revenir sur « Emma »");
        assertThat(result.unread().notice()).isNull();
    }

    /**
     * F-300 / SF-300-02 — la carte déposée par la ventilation est celle d'une capture 💬 du sujet : en attente, origine
     * SUJET, clé et titre de la conversation, « nouveau » contre la mémoire du sujet, sans capture d'écran.
     */
    @Test
    void laVentilationDeposeUneCarteEnAttenteCommeUneCaptureDuSujet() {
        Workspace subject = Workspace.builder().id(workspaceId).userId(userId).hostId(hostId)
                .executionTarget(WorkspaceExecutionTarget.RUNNER).build();
        when(sent.findMessageIds(userId, workspaceId, "projet x")).thenReturn(List.of("10"));
        TeamsUiaCollection older = TeamsUiaCollection.builder().id(UUID.randomUUID()).userId(userId)
                .workspaceId(workspaceId).conversationKey("projet x").status(TeamsUiaCollection.STATUS_PENDING)
                .messagesJson("[]").build();
        when(collections.findByUserIdAndWorkspaceIdAndStatusOrderByCreatedAtAsc(userId, workspaceId,
                TeamsUiaCollection.STATUS_PENDING)).thenReturn(List.of(older));

        TeamsUiaCollection card = service.depositRouted(userId, subject, "Projet X", List.of(
                TeamsUiaCollectService.toPreview(message("10", "Bob", false, "déjà vu", false), true, "Projet X"),
                TeamsUiaCollectService.toPreview(message("11", "Bob", false, "neuf", true), true, "Projet X")));

        assertThat(card.getStatus()).isEqualTo(TeamsUiaCollection.STATUS_PENDING);
        assertThat(card.getOrigin()).isEqualTo(TeamsUiaCollection.ORIGIN_SUBJECT);
        assertThat(card.getWorkspaceId()).isEqualTo(workspaceId);
        assertThat(card.getConversationKey()).isEqualTo("projet x");
        assertThat(card.getTitle()).isEqualTo("Projet X");
        assertThat(card.getNewCount()).isEqualTo(1);
        assertThat(card.getBlock()).contains("neuf").doesNotContain("déjà vu");
        assertThat(card.getImageNotice()).contains("ne capture pas l'écran");
        assertThat(older.getStatus()).isEqualTo(TeamsUiaCollection.STATUS_CANCELLED);
        verify(teamsUia, never()).capture(any(), any(), any());

        // Tout déjà envoyé à ce sujet : aucune carte.
        assertThat(service.depositRouted(userId, subject, "Projet X", List.of(
                TeamsUiaCollectService.toPreview(message("10", "Bob", false, "déjà vu", false), true, "Projet X"))))
                .isNull();
    }
}

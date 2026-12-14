package fr.claudegateway.teamsuia;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.WorkspaceService;

/** F-300 / SF-300-01 — proposer la ventilation : mémoire, tickets exclusifs, désaccord, à ranger, idempotence. */
class TeamsRoutingServiceTest {

    private final UUID userId = UUID.randomUUID();
    private final UUID hostId = UUID.randomUUID();
    private final UUID centralId = UUID.randomUUID();
    private final UUID collectionId = UUID.randomUUID();
    private final ObjectMapper json = new ObjectMapper();

    private WorkspaceService workspaceService;
    private WorkspaceRepository workspaces;
    private TeamsUiaCollectionRepository collections;
    private TeamsUiaSentMessageRepository sent;
    private TeamsRoutingProposalRepository proposals;
    private AtelierMessageRepository messages;
    private TeamsRoutingService service;
    private final List<TeamsRoutingProposal> saved = new ArrayList<>();

    private Workspace central;
    private final Workspace waf = subject("waf");
    private final Workspace vulnman = subject("vulnman");

    private Workspace subject(String name) {
        return Workspace.builder().id(UUID.randomUUID()).userId(userId).hostId(hostId).name(name)
                .executionTarget(WorkspaceExecutionTarget.RUNNER).build();
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        workspaceService = mock(WorkspaceService.class);
        workspaces = mock(WorkspaceRepository.class);
        collections = mock(TeamsUiaCollectionRepository.class);
        sent = mock(TeamsUiaSentMessageRepository.class);
        proposals = mock(TeamsRoutingProposalRepository.class);
        messages = mock(AtelierMessageRepository.class);
        service = new TeamsRoutingService(workspaceService, workspaces, collections, sent, proposals, messages, json);
        central = Workspace.builder().id(centralId).userId(userId).hostId(hostId).name("Terminal du poste")
                .hostTerminal(true).executionTarget(WorkspaceExecutionTarget.RUNNER).build();
        Workspace teams = Workspace.builder().id(UUID.randomUUID()).userId(userId).hostId(hostId).name("Teams")
                .teamsTerminal(true).build();
        Workspace merged = subject("ancien");
        merged.setMergedIntoId(waf.getId());
        when(workspaceService.requireOwned(userId, centralId)).thenReturn(central);
        when(workspaces.findByUserIdAndHostId(userId, hostId)).thenReturn(List.of(central, teams, merged, waf, vulnman));
        when(proposals.findByUserIdAndCollectionIdOrderByPositionAsc(userId, collectionId))
                .thenAnswer(inv -> List.copyOf(saved));
        when(proposals.saveAll(any())).thenAnswer(inv -> {
            ((Iterable<TeamsRoutingProposal>) inv.getArgument(0)).forEach(saved::add);
            return inv.getArgument(0);
        });
        when(proposals.findFirstByUserIdAndHostIdAndConversationKeyAndDecidedAtIsNotNullAndFinalWorkspaceIdInOrderByDecidedAtDesc(
                any(), any(), any(), anyCollection())).thenReturn(Optional.empty());
        when(sent.findFirstByUserIdAndConversationKeyAndWorkspaceIdInOrderBySentAtDesc(any(), any(), anyCollection()))
                .thenReturn(Optional.empty());
        when(messages.findCiting(any(), anyCollection(), any(), anyString(), any())).thenReturn(List.of());
    }

    private static TeamsUiaCollectService.PreviewMessage msg(String conversation, String text) {
        return new TeamsUiaCollectService.PreviewMessage(UUID.randomUUID().toString(), "Bob", false, "", "", "", text,
                List.of(), false, true, conversation);
    }

    private void relevé(TeamsUiaCollectService.PreviewMessage... msgs) throws Exception {
        when(collections.findByIdAndUserIdAndWorkspaceId(collectionId, userId, centralId)).thenReturn(Optional.of(
                TeamsUiaCollection.builder().id(collectionId).userId(userId).workspaceId(centralId)
                        .conversationKey(TeamsUiaCollectService.UNREAD_KEY).title("Conversations non lues (2)")
                        .messagesJson(json.writeValueAsString(List.of(msgs))).build()));
    }

    private void cited(String ticket, Workspace... in) {
        List<Object[]> hits = new ArrayList<>();
        for (Workspace w : in) {
            hits.add(new Object[] {w.getId(), "Suivi du ticket " + ticket + " en cours."});
        }
        when(messages.findCiting(eq(userId), anyCollection(), any(), eq("%" + ticket + "%"), any())).thenReturn(hits);
    }

    @Test
    void laMemoireDesEnvoisProposeLeSujetHabituel() throws Exception {
        relevé(msg("Projet WAF", "On en parle demain"));
        when(sent.findFirstByUserIdAndConversationKeyAndWorkspaceIdInOrderBySentAtDesc(eq(userId), eq("projet waf"),
                anyCollection())).thenReturn(Optional.of(TeamsUiaSentMessage.builder().workspaceId(waf.getId())
                        .conversationKey("projet waf").sentAt(OffsetDateTime.parse("2026-12-08T10:00:00Z")).build()));

        TeamsRoutingService.RoutingView view = service.proposals(userId, centralId, collectionId);

        assertThat(view.proposals()).hasSize(1);
        TeamsRoutingService.ProposalView p = view.proposals().get(0);
        assertThat(p.proposed().name()).isEqualTo("waf");
        assertThat(p.source()).isEqualTo(TeamsRoutingProposal.SOURCE_MEMORY);
        assertThat(p.evidence()).contains("envoyée à « waf » le 08/12");
        // Le terminal du poste, le terminal Teams et un sujet fusionné ne sont jamais proposés.
        assertThat(view.subjects()).extracting(TeamsRoutingService.SubjectRef::name).containsExactly("vulnman", "waf");
    }

    @Test
    void uneDecisionPlusRecenteLEmporteSurLEnvoi() throws Exception {
        relevé(msg("Projet WAF", "x"));
        when(proposals.findFirstByUserIdAndHostIdAndConversationKeyAndDecidedAtIsNotNullAndFinalWorkspaceIdInOrderByDecidedAtDesc(
                eq(userId), eq(hostId), eq("projet waf"), anyCollection())).thenReturn(Optional.of(
                        TeamsRoutingProposal.builder().finalWorkspaceId(vulnman.getId())
                                .decidedAt(OffsetDateTime.parse("2026-12-12T10:00:00Z")).build()));

        TeamsRoutingService.ProposalView p = service.proposals(userId, centralId, collectionId).proposals().get(0);

        assertThat(p.proposed().name()).isEqualTo("vulnman");
        assertThat(p.evidence()).contains("rangée dans « vulnman »");
        verify(sent, never()).findFirstByUserIdAndConversationKeyAndWorkspaceIdInOrderBySentAtDesc(any(), any(),
                anyCollection());
    }

    @Test
    void unTicketExclusifRangeUnTicketPartageNeComptePas() throws Exception {
        relevé(msg("Alerte", "Voir SECU-1597 et ECS-12"), msg("Comité", "Point sur ER1J-588483"));
        cited("SECU-1597", waf);
        cited("ECS-12", waf, vulnman);
        cited("ER1J-588483", waf, vulnman);

        List<TeamsRoutingService.ProposalView> ps = service.proposals(userId, centralId, collectionId).proposals();

        assertThat(ps.get(0).proposed().name()).isEqualTo("waf");
        assertThat(ps.get(0).source()).isEqualTo(TeamsRoutingProposal.SOURCE_TICKETS);
        assertThat(ps.get(0).evidence()).contains("SECU-1597").doesNotContain("ECS-12");
        assertThat(ps.get(1).proposed()).isNull();
        assertThat(ps.get(1).source()).isEqualTo(TeamsRoutingProposal.SOURCE_NONE);
        assertThat(ps.get(1).evidence()).contains("aucun sujet ne les cite seul");
    }

    @Test
    void uneCitationPlusLongueNeCompteePasPourLeTicket() throws Exception {
        relevé(msg("Alerte", "SECU-15"));
        when(messages.findCiting(eq(userId), anyCollection(), any(), eq("%SECU-15%"), any()))
                .thenReturn(List.<Object[]>of(new Object[] {waf.getId(), "voir SECU-1597"}));

        assertThat(service.proposals(userId, centralId, collectionId).proposals().get(0).proposed()).isNull();
    }

    @Test
    void enDesaccordLaMemoireLEmporteEtLIndiceLeDit() throws Exception {
        relevé(msg("Projet WAF", "SECU-1597"));
        when(sent.findFirstByUserIdAndConversationKeyAndWorkspaceIdInOrderBySentAtDesc(eq(userId), eq("projet waf"),
                anyCollection())).thenReturn(Optional.of(TeamsUiaSentMessage.builder().workspaceId(waf.getId())
                        .sentAt(OffsetDateTime.parse("2026-12-08T10:00:00Z")).build()));
        cited("SECU-1597", vulnman);

        TeamsRoutingService.ProposalView p = service.proposals(userId, centralId, collectionId).proposals().get(0);

        assertThat(p.proposed().name()).isEqualTo("waf");
        assertThat(p.evidence()).contains("mais cite SECU-1597, vu dans « vulnman »");
    }

    @Test
    void ticketsVersPlusieursSujetsOuRienARanger() throws Exception {
        relevé(msg("Mélange", "SECU-11 SECU-22"), msg("Inconnue", "bonjour"));
        cited("SECU-11", waf);
        cited("SECU-22", vulnman);

        List<TeamsRoutingService.ProposalView> ps = service.proposals(userId, centralId, collectionId).proposals();

        assertThat(ps.get(0).proposed()).isNull();
        assertThat(ps.get(0).evidence()).contains("plusieurs sujets (vulnman, waf)");
        assertThat(ps.get(1).evidence()).isEqualTo("conversation inconnue, aucun ticket cité");
    }

    @Test
    void idempotentDeuxAppelsMemesPropositions() throws Exception {
        relevé(msg("A", "x"), msg("B", "y"));

        List<UUID> first = service.proposals(userId, centralId, collectionId).proposals().stream()
                .map(TeamsRoutingService.ProposalView::id).toList();
        List<UUID> second = service.proposals(userId, centralId, collectionId).proposals().stream()
                .map(TeamsRoutingService.ProposalView::id).toList();

        assertThat(first).hasSize(2).isEqualTo(second);
        verify(proposals, org.mockito.Mockito.times(1)).saveAll(any());
    }

    @Test
    void refusHorsTerminalDuPosteEtHorsReleveDesNonLues() throws Exception {
        when(workspaceService.requireOwned(userId, waf.getId())).thenReturn(waf);
        assertThatThrownBy(() -> service.proposals(userId, waf.getId(), collectionId))
                .isInstanceOfSatisfying(TeamsUiaException.class,
                        e -> assertThat(e.code()).isEqualTo("unread_central_only"));

        when(collections.findByIdAndUserIdAndWorkspaceId(collectionId, userId, centralId)).thenReturn(Optional.of(
                TeamsUiaCollection.builder().id(collectionId).userId(userId).workspaceId(centralId)
                        .conversationKey("david martin").title("David Martin").messagesJson("[]").build()));
        assertThatThrownBy(() -> service.proposals(userId, centralId, collectionId))
                .isInstanceOfSatisfying(TeamsUiaException.class, e -> assertThat(e.code()).isEqualTo("not_unread"));

        assertThatThrownBy(() -> service.proposals(userId, centralId, UUID.randomUUID()))
                .isInstanceOf(TeamsUiaCollectionNotFoundException.class);
        verify(proposals, never()).saveAll(any());
    }
}

package fr.claudegateway.teamsuia;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.TeamsCardRef;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.quota.ProviderPricingProperties;

/** F-300 / SF-300-04 — traiter en parallèle, borné ; message du 💬 ; sujet occupé ; plafond ; compte rendu. */
class TeamsRoutingProcessorTest {

    private final UUID userId = UUID.randomUUID();
    private final UUID hostId = UUID.randomUUID();
    private final UUID centralId = UUID.randomUUID();
    private final UUID collectionId = UUID.randomUUID();

    private WorkspaceService workspaceService;
    private TeamsRoutingService routing;
    private TeamsRoutingProposalRepository proposals;
    private TeamsUiaCollectService collectService;
    private TeamsUiaCollectionRepository collections;
    private TeamsCardTurn cardTurn;
    private AtelierMessageRepository messages;
    private ProviderPricingProperties pricing;
    private TeamsRoutingProcessor processor;
    private final List<TeamsRoutingProposal> rows = new ArrayList<>();
    private final List<Workspace> subjects = new ArrayList<>();

    @BeforeEach
    void setUp() {
        workspaceService = mock(WorkspaceService.class);
        routing = mock(TeamsRoutingService.class);
        proposals = mock(TeamsRoutingProposalRepository.class);
        collectService = mock(TeamsUiaCollectService.class);
        collections = mock(TeamsUiaCollectionRepository.class);
        cardTurn = mock(TeamsCardTurn.class);
        messages = mock(AtelierMessageRepository.class);
        pricing = mock(ProviderPricingProperties.class);
        when(pricing.usdOf(any())).thenAnswer(inv -> inv.getArgument(0));
        when(pricing.eur(any())).thenAnswer(inv -> inv.getArgument(0));
        Workspace central = Workspace.builder().id(centralId).userId(userId).hostId(hostId).hostTerminal(true)
                .name("Terminal du poste").executionTarget(WorkspaceExecutionTarget.RUNNER).build();
        when(workspaceService.requireOwned(userId, centralId)).thenReturn(central);
        when(routing.candidates(userId, hostId)).thenReturn(subjects);
        when(proposals.findByUserIdAndCollectionIdOrderByPositionAsc(userId, collectionId)).thenReturn(rows);
        when(collections.findByIdAndUserIdAndWorkspaceId(collectionId, userId, centralId)).thenReturn(Optional.of(
                TeamsUiaCollection.builder().id(collectionId).build()));
    }

    @AfterEach
    void tearDown() {
        if (processor != null) {
            processor.shutdown();
        }
    }

    private TeamsRoutingProcessor processor(int max, String capEur) {
        processor = new TeamsRoutingProcessor(workspaceService, routing, proposals, collectService, collections,
                cardTurn, messages, pricing, max, capEur == null ? null : new BigDecimal(capEur));
        return processor;
    }

    private Workspace subject(String name) {
        Workspace w = Workspace.builder().id(UUID.randomUUID()).userId(userId).hostId(hostId).name(name)
                .executionTarget(WorkspaceExecutionTarget.RUNNER).build();
        subjects.add(w);
        return w;
    }

    /** Une conversation ventilée vers {@code to}, sa carte en attente. */
    private UUID routed(Workspace to, String label) {
        UUID cardId = UUID.randomUUID();
        rows.add(TeamsRoutingProposal.builder().id(UUID.randomUUID()).userId(userId).collectionId(collectionId)
                .conversationLabel(label).messageCount(2).decision("VALIDE").finalWorkspaceId(to.getId())
                .depositedCollectionId(cardId).decidedAt(OffsetDateTime.now()).build());
        when(collections.findByIdAndUserIdAndWorkspaceId(cardId, userId, to.getId())).thenReturn(Optional.of(
                TeamsUiaCollection.builder().id(cardId).status(TeamsUiaCollection.STATUS_PENDING).build()));
        when(collectService.requirePending(userId, to.getId(), cardId)).thenReturn(
                new TeamsUiaCollectService.CollectResult(cardId, label, 2, 2, "Conversation Teams « " + label + " »",
                        List.of(), null, List.of(), null, false, TeamsUiaCollection.STATUS_PENDING, "SUJET",
                        OffsetDateTime.now()));
        return cardId;
    }

    private TeamsRoutingProcessor.ProcessView await(TeamsRoutingProcessor p) throws InterruptedException {
        for (int i = 0; i < 200; i++) {
            TeamsRoutingProcessor.ProcessView v = p.status(userId, centralId, collectionId);
            if (!v.running()) {
                return v;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("traitement non terminé");
    }

    @Test
    void auPlusNSujetsALaFoisEtLeMessageDuBoutonTeams() throws Exception {
        for (int i = 0; i < 5; i++) {
            routed(subject("s" + i), "Conv " + i);
        }
        AtomicInteger now = new AtomicInteger();
        AtomicInteger max = new AtomicInteger();
        when(cardTurn.run(eq(userId), any(), any(), any())).thenAnswer(inv -> {
            max.accumulateAndGet(now.incrementAndGet(), Math::max);
            Thread.sleep(60);
            now.decrementAndGet();
            return new TeamsCardTurn.Outcome(true, null, "<<essentiel>>Ticket relancé.<</essentiel>>",
                    new BigDecimal("0.40"));
        });

        TeamsRoutingProcessor p = processor(2, null);
        p.start(userId, centralId, collectionId);
        TeamsRoutingProcessor.ProcessView view = await(p);

        assertThat(max.get()).isEqualTo(2);
        assertThat(view.subjects()).hasSize(5).allMatch(s -> "FAIT".equals(s.status()));
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(cardTurn, org.mockito.Mockito.times(5)).run(eq(userId), any(), message.capture(), any());
        assertThat(message.getAllValues()).allMatch(m -> TeamsCardRef.idIn(m) != null
                && m.contains("Conversation Teams « Conv "));
        verify(collectService, org.mockito.Mockito.times(5)).commit(eq(userId), any(), any());
        assertThat(view.costEur()).isEqualByComparingTo("2.00");
        assertThat(view.report()).contains("5 sujets, 2,00 €").contains("Ticket relancé")
                .contains("(/atelier/" + subjects.get(0).getId() + ")");
        verify(messages).save(org.mockito.ArgumentMatchers.<AtelierMessage>argThat(
                m -> m.getWorkspaceId().equals(centralId) && "ASSISTANT".equals(m.getRole())));
    }

    @Test
    void unSujetOccupeNEstJamaisInterrompuEtGardeSesCartes() throws Exception {
        Workspace waf = subject("waf");
        Workspace vuln = subject("vulnman");
        routed(waf, "Projet WAF");
        routed(vuln, "Alertes");
        when(cardTurn.run(eq(userId), eq(waf.getId()), any(), any())).thenReturn(
                new TeamsCardTurn.Outcome(false, "sujet occupé, un tour y tourne déjà", null, BigDecimal.ZERO));
        when(cardTurn.run(eq(userId), eq(vuln.getId()), any(), any())).thenReturn(
                new TeamsCardTurn.Outcome(true, null, "Fait. Faut-il fermer le ticket ?", new BigDecimal("0.5")));

        TeamsRoutingProcessor p = processor(3, null);
        p.start(userId, centralId, collectionId);
        TeamsRoutingProcessor.ProcessView view = await(p);

        verify(collectService, never()).commit(userId, waf.getId(), rows.get(0).getDepositedCollectionId());
        verify(collectService).commit(userId, vuln.getId(), rows.get(1).getDepositedCollectionId());
        assertThat(view.subjects()).extracting(TeamsRoutingProcessor.SubjectStatus::status)
                .containsExactly("INCOMPLET", "FAIT");
        assertThat(view.report()).contains("INCOMPLET (sujet occupé, un tour y tourne déjà)")
                .contains("1 carte attend dans le sujet").contains("une question de l'agent");
    }

    @Test
    void lePlafondEstRepartiEntreSujetsPuisCartes() throws Exception {
        Workspace waf = subject("waf");
        Workspace vuln = subject("vulnman");
        routed(waf, "A");
        routed(waf, "B");
        routed(vuln, "C");
        when(cardTurn.run(eq(userId), any(), any(), any())).thenReturn(
                new TeamsCardTurn.Outcome(true, null, "ok", BigDecimal.ZERO));

        TeamsRoutingProcessor p = processor(3, "6");
        p.start(userId, centralId, collectionId);
        await(p);

        verify(cardTurn, org.mockito.Mockito.times(2)).run(eq(userId), eq(waf.getId()), any(),
                eq(new BigDecimal("1.5000")));
        verify(cardTurn).run(eq(userId), eq(vuln.getId()), any(), eq(new BigDecimal("3.0000")));
    }

    @Test
    void unEchecNArretePasLesAutresSujets() throws Exception {
        Workspace waf = subject("waf");
        Workspace vuln = subject("vulnman");
        routed(waf, "A");
        routed(vuln, "B");
        when(cardTurn.run(eq(userId), eq(waf.getId()), any(), any())).thenThrow(new IllegalStateException("x"));
        when(cardTurn.run(eq(userId), eq(vuln.getId()), any(), any())).thenReturn(
                new TeamsCardTurn.Outcome(true, null, "ok", BigDecimal.ZERO));

        TeamsRoutingProcessor p = processor(3, null);
        p.start(userId, centralId, collectionId);
        TeamsRoutingProcessor.ProcessView view = await(p);

        assertThat(view.report()).contains("échec inattendu (ExecutionException)");
        verify(collectService).commit(userId, vuln.getId(), rows.get(1).getDepositedCollectionId());
    }

    @Test
    void rienATraiterEnCoursEtTraitementEnchaineDesactive() throws Exception {
        TeamsRoutingProcessor p = processor(3, null);
        assertThatThrownBy(() -> p.start(userId, centralId, collectionId))
                .isInstanceOfSatisfying(TeamsUiaException.class,
                        e -> assertThat(e.code()).isEqualTo("nothing_to_process"));

        routed(subject("waf"), "A");
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        when(cardTurn.run(eq(userId), any(), any(), any())).thenAnswer(inv -> {
            release.await();
            return new TeamsCardTurn.Outcome(true, null, "ok", BigDecimal.ZERO);
        });
        p.start(userId, centralId, collectionId);
        assertThatThrownBy(() -> p.start(userId, centralId, collectionId))
                .isInstanceOfSatisfying(TeamsUiaException.class, e -> assertThat(e.code()).isEqualTo("busy"));
        release.countDown();
        await(p);

        when(routing.settings(userId, centralId)).thenReturn(new TeamsRoutingService.SettingsView(false, false));
        p.afterDeposit(userId, centralId, collectionId);
        verify(cardTurn, org.mockito.Mockito.times(1)).run(any(), any(), any(), any());
    }

    @Test
    void horsDuTerminalDuPosteRefuse() {
        Workspace waf = subject("waf");
        when(workspaceService.requireOwned(userId, waf.getId())).thenReturn(waf);
        assertThatThrownBy(() -> processor(3, null).start(userId, waf.getId(), collectionId))
                .isInstanceOfSatisfying(TeamsUiaException.class,
                        e -> assertThat(e.code()).isEqualTo("unread_central_only"));
    }

    @Test
    void ceQueLAgentAFaitSonEssentielSinonLeDebut() {
        assertThat(TeamsRoutingProcessor.done("Avant <<essentiel>> Relance faite. <</essentiel>> après"))
                .isEqualTo("Relance faite");
        assertThat(TeamsRoutingProcessor.done("x".repeat(400))).hasSize(301).endsWith("…");
        assertThat(TeamsRoutingProcessor.done(null)).isNull();
    }
}

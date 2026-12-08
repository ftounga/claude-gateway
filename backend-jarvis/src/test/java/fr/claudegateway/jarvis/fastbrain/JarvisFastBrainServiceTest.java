package fr.claudegateway.jarvis.fastbrain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.agent.AgentToolCall;
import fr.claudegateway.agent.AgentTurn;
import fr.claudegateway.agent.AgentTurnRequest;
import fr.claudegateway.agent.AiAgentProvider;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.jarvis.JarvisUsageService;
import fr.claudegateway.quota.QuotaExceededException;
import fr.claudegateway.quota.QuotaService;

/** F-235 / SF-235-01 — le cerveau rapide : répondre, déléguer, déléguer d'office, s'effacer. */
class JarvisFastBrainServiceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    // Identifiants SANS chiffre : l'identifiant du sujet entre dans ce que le cerveau rapide « sait », et la garde
    // d'ancrage y cherche les nombres. Un UUID tiré au hasard contenant « 42 » rendait le « 42 tickets » de
    // anUngroundedNumberIsNeverSaid… ancré une fois sur quelques dizaines (vu sur la CI GitHub, F-287).
    private final UUID alice = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private final UUID subject = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
    private Workspace workspace;
    private JarvisUsageService usage;
    private WorkspaceRepository workspaces;
    private final List<AgentTurnRequest> calls = new ArrayList<>();

    @BeforeEach
    void setUp() {
        workspace = Workspace.builder().id(subject).userId(alice).name("Kestrel").build();
        usage = mock(JarvisUsageService.class);
        when(usage.monthFastBrainCostUsd(any())).thenReturn(BigDecimal.ZERO);
        workspaces = mock(WorkspaceRepository.class);
    }

    private JarvisFastBrainService service(AiAgentProvider provider, String budgetEur, Duration timeout) {
        JarvisFastBrainProperties props = new JarvisFastBrainProperties(true, null, null, null,
                budgetEur == null ? null : new BigDecimal(budgetEur), timeout);
        return new JarvisFastBrainService(provider, props, usage, workspaces,
                Clock.fixed(Instant.parse("2026-11-01T13:32:00Z"), ZoneOffset.UTC));
    }

    private AiAgentProvider answering(String text) {
        return new AiAgentProvider() {
            @Override
            public AgentTurn nextTurn(AgentTurnRequest request) {
                calls.add(request);
                return new AgentTurn(text, List.of(), true, 100, 10);
            }

            @Override
            public AgentTurn nextTurn(AgentTurnRequest request, AgentTextListener listener) {
                calls.add(request);
                listener.onTextDelta(text);
                return new AgentTurn(text, List.of(), true, 100, 10);
            }
        };
    }

    private AiAgentProvider delegating(String json) {
        return request -> {
            calls.add(request);
            try {
                return new AgentTurn("", List.of(new AgentToolCall("t1", "deleguer", JSON.readTree(json))), false,
                        100, 10);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };
    }

    private JarvisFastBrainService.Request ask(String text) {
        return new JarvisFastBrainService.Request(alice, workspace, 3, text, null);
    }

    @Test
    void answersWithItsOwnTextAndStreamsIt() {
        StringBuilder heard = new StringBuilder();
        JarvisFastBrainService.Outcome outcome = service(answering("Le chantier 3 en est aux tests."), null, null)
                .converse(ask("Où en est le chantier 3 ?"), heard::append);

        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.spokenText()).isEqualTo("Le chantier 3 en est aux tests.");
        assertThat(heard.toString().strip()).isEqualTo("Le chantier 3 en est aux tests.");
        // Le coût est compté à la fin de l’appel, en tâche de fond : on lui laisse le temps.
        verify(usage, org.mockito.Mockito.timeout(2_000)).addFastBrain(eq(alice), any());
    }

    @Test
    void sendsOnlyTheDelegateToolWithReasoningOffAndACompactShape() {
        service(answering("Bonjour."), null, null).converse(ask("Bonjour"), null);

        AgentTurnRequest request = calls.get(0);
        assertThat(request.model()).isEqualTo("claude-haiku-5-5");
        assertThat(request.tools()).extracting(t -> t.name()).containsExactly("deleguer", "pieces", "afficher", "agenda", "etat",
                "conversations");
        assertThat(request.reasoning().disabled()).isTrue();
        assertThat(request.reasoning().effort()).isEqualTo("low");
        assertThat(request.shape().maxTokens()).isEqualTo(600);
        assertThat(request.shape().serverTools()).isFalse();
        assertThat(request.shape().strictTools()).isTrue();
        // Le volatil (heure, sujet, parole) est dans le message, jamais dans la consigne système.
        assertThat(request.system()).isEqualTo(JarvisFastBrainPrompt.system());
        assertThat(request.system()).doesNotContain("Kestrel").doesNotContain("2026");
        String message = ((fr.claudegateway.agent.AgentContentBlock.Text) request.messages().get(0).content().get(0))
                .text();
        assertThat(message).contains("Kestrel").contains("Chantier courant : 3").contains("Bonjour");
    }

    @Test
    void turnWarmCarriesExactlyThePrefixOfTheNextCallThenWaits() {
        JarvisFastBrainService service = service(answering("Oui."), null, null);
        service.setThinking("adaptive");
        service.converse(ask("Où en est le chantier 3 ?"), null);
        assertThat(service.warmTurn(alice, workspace, false)).isTrue();

        AgentTurnRequest real = calls.get(0);
        AgentTurnRequest warm = calls.get(1);
        assertThat(warm.model()).isEqualTo(real.model());
        assertThat(warm.system()).isEqualTo(real.system());
        assertThat(warm.tools()).isEqualTo(real.tools());
        assertThat(warm.reasoning()).isEqualTo(real.reasoning());
        assertThat(warm.messages()).hasSameSizeAs(real.messages());
        assertThat(warm.messages().subList(0, warm.messages().size() - 1))
                .isEqualTo(real.messages().subList(0, real.messages().size() - 1));
        assertThat(((fr.claudegateway.agent.AgentContentBlock.Text) warm.messages().get(warm.messages().size() - 1)
                .content().get(0)).text()).isEqualTo(JarvisFastBrainService.WARM_TEXT);
        assertThat(warm.shape().maxTokens()).isZero();
        // Au plus un toutes les 1,5 s (horloge figée) : la parole hachée ne multiplie pas les appels.
        assertThat(service.warmTurn(alice, workspace, false)).isFalse();
        assertThat(calls).hasSize(2);
    }

    @Test
    void systemPromptIsIdenticalFromOneCallToTheNext() {
        JarvisFastBrainService service = service(answering("Oui."), null, null);
        service.converse(ask("Un"), null);
        service.converse(new JarvisFastBrainService.Request(alice, workspace, null, "Deux", null), null);

        assertThat(calls.get(0).system()).isEqualTo(calls.get(1).system());
        assertThat(calls.get(0).tools()).isEqualTo(calls.get(1).tools());
    }

    @Test
    void delegatesWithTheModelsReformulationOnTheCurrentSubject() {
        JarvisFastBrainService.Outcome outcome = service(delegating("""
                {"demande": "Lister les tickets bloqués d'Edenred", "label": "tickets bloqués d'Edenred",
                 "annonce": "Je regarde les tickets bloqués d'Edenred, Monsieur.", "sujet": "", "chantier": null}
                """), null, null).converse(ask("Regarde les tickets bloqués"), null);

        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.DELEGATE);
        assertThat(outcome.delegation().automatic()).isFalse();
        assertThat(outcome.delegation().subjectId()).isEqualTo(subject);
        assertThat(outcome.delegation().chantier()).isEqualTo(3);
        assertThat(outcome.delegation().label()).isEqualTo("tickets bloqués d'Edenred");
        assertThat(outcome.delegation().annonce()).startsWith("Je regarde les tickets bloqués");
    }

    @Test
    void anotherAccountsSubjectIsNeverTargeted() {
        UUID bobs = UUID.randomUUID();
        when(workspaces.findByIdAndUserId(bobs, alice)).thenReturn(Optional.empty());

        JarvisFastBrainService.Outcome outcome = service(delegating("""
                {"demande": "x", "label": "y", "annonce": "Je regarde.", "sujet": "%s", "chantier": null}
                """.formatted(bobs)), null, null).converse(ask("Regarde chez Bob"), null);

        assertThat(outcome.delegation().subjectId()).isEqualTo(subject);
    }

    @Test
    void aTicketKeyOfASingleOpenChantierTargetsItsThread() {
        // F-271 / SF-271-01 (D3) — « lance LDIC-325 » sans numéro : le fil du seul chantier ouvert qui porte la clé.
        UUID dataPlatform = UUID.randomUUID();
        fr.claudegateway.atelier.journey.SubjectJourneyService journeys =
                mock(fr.claudegateway.atelier.journey.SubjectJourneyService.class);
        when(journeys.openChantiersWithTicket(alice, "LDIC-325")).thenReturn(List.of(
                new fr.claudegateway.atelier.journey.SubjectJourneyService.TicketChantier(dataPlatform, 13,
                        "LDIC-325 — topic SNS")));
        when(journeys.openChantiersWithTicket(alice, "LDIC-330")).thenReturn(List.of(
                new fr.claudegateway.atelier.journey.SubjectJourneyService.TicketChantier(dataPlatform, 14, "LDIC-330"),
                new fr.claudegateway.atelier.journey.SubjectJourneyService.TicketChantier(subject, 2, "LDIC-330 bis")));

        JarvisFastBrainService s = service(delegating("""
                {"demande": "Valider et lancer LDIC-325", "label": "LDIC-325", "annonce": "Je regarde.", "sujet": "",
                 "chantier": null}
                """), null, null);
        s.setJourneys(journeys);
        JarvisFastBrainService.Outcome outcome = s.converse(ask("Lance LDIC-325"), null);
        assertThat(outcome.delegation().subjectId()).isEqualTo(dataPlatform);
        assertThat(outcome.delegation().chantier()).isEqualTo(13);

        // Clé ambiguë (deux chantiers ouverts) : rien ne change.
        s = service(delegating("""
                {"demande": "Lancer LDIC-330", "label": "LDIC-330", "annonce": "Je regarde.", "sujet": "",
                 "chantier": null}
                """), null, null);
        s.setJourneys(journeys);
        outcome = s.converse(ask("Lance LDIC-330"), null);
        assertThat(outcome.delegation().subjectId()).isEqualTo(subject);
        assertThat(outcome.delegation().chantier()).isEqualTo(3);

        // Un numéro donné par le cerveau rapide prime sur la clé.
        s = service(delegating("""
                {"demande": "Lancer LDIC-325", "label": "LDIC-325", "annonce": "Je regarde.", "sujet": "",
                 "chantier": 5}
                """), null, null);
        s.setJourneys(journeys);
        outcome = s.converse(ask("Lance LDIC-325 sur le chantier 5"), null);
        assertThat(outcome.delegation().subjectId()).isEqualTo(subject);
        assertThat(outcome.delegation().chantier()).isEqualTo(5);
    }

    @Test
    void aNamedSubjectOfTheSameAccountIsTargeted() {
        UUID other = UUID.randomUUID();
        when(workspaces.findByIdAndUserId(other, alice))
                .thenReturn(Optional.of(Workspace.builder().id(other).userId(alice).name("AGENOR").build()));

        JarvisFastBrainService.Outcome outcome = service(delegating("""
                {"demande": "x", "label": "y", "annonce": "Sur AGENOR, je regarde.", "sujet": "%s", "chantier": null}
                """.formatted(other)), null, null).converse(ask("Sur AGENOR, regarde"), null);

        assertThat(outcome.delegation().subjectId()).isEqualTo(other);
        assertThat(outcome.delegation().chantier()).isNull();
    }

    @Test
    void aRefusalBecomesAnAutomaticDelegationOfTheOriginalWords() {
        AiAgentProvider refusing = request -> new AgentTurn("", List.of(), true, 10, 0, false, List.of(), 0, 0, 0,
                true, "cyber");

        JarvisFastBrainService.Outcome outcome = service(refusing, null, null).converse(ask("Fais ceci"), null);

        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.DELEGATE);
        assertThat(outcome.delegation().automatic()).isTrue();
        assertThat(outcome.delegation().reason()).isEqualTo("refusal");
        assertThat(outcome.delegation().demande()).isEqualTo("Fais ceci");
    }

    @Test
    void anErrorBecomesAnAutomaticDelegation() {
        AiAgentProvider failing = request -> {
            throw new IllegalStateException("panne");
        };

        JarvisFastBrainService.Outcome outcome = service(failing, null, null).converse(ask("Où en est Kestrel ?"),
                null);

        assertThat(outcome.delegation().automatic()).isTrue();
        assertThat(outcome.delegation().reason()).isEqualTo("error");
        // F-239 / SF-239-02 (D1) — l'annonce d'office n'est plus « Je vérifie, Monsieur. » : silence.
        assertThat(outcome.delegation().annonce()).isEmpty();
    }

    // ---------------------------------------------------------------- F-239 / SF-239-02 : salutation, invitations

    @Test
    void aGreetingIsNeverDelegatedTheUngroundedNewsIsDropped() {
        // 2026-11-02 08:11:52 : « Bonjour Jarvis. » ⇒ bilan non demandé, garde d'ancrage, délégation à Opus (23 s).
        StringBuilder heard = new StringBuilder();
        JarvisFastBrainService.Outcome outcome = service(streaming("Bonjour Monsieur. ",
                "Deux fermetures d'attentes attendent votre clic, et LDIC-223 reste le prochain chantier."), null, null)
                .converse(ask("Bonjour Jarvis."), heard::append);

        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.spokenText()).isEqualTo("Bonjour Monsieur.");
        assertThat(outcome.guards().groundingTrips()).isEqualTo(1);
        assertThat(heard.toString()).doesNotContain("LDIC");
    }

    @Test
    void aGreetingTheModelDelegatesOrFailsGetsACourteousReplySaidNow() {
        StringBuilder heard = new StringBuilder();
        JarvisFastBrainService.Outcome outcome = service(delegating("""
                {"demande": "faire le point", "label": "point du jour", "annonce": "Je fais le point.", "sujet": "",
                 "chantier": null}
                """), null, null).converse(ask("Bonjour Jarvis"), heard::append);
        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.spokenText()).isEqualTo("Bonjour, Monsieur.");
        assertThat(heard.toString().strip()).isEqualTo("Bonjour, Monsieur.");

        AiAgentProvider failing = request -> {
            throw new IllegalStateException("panne");
        };
        outcome = service(failing, null, null).converse(ask("Merci Jarvis"), null);
        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.spokenText()).isEqualTo("Avec plaisir, Monsieur.");
    }

    @Test
    void aGreetingAtTheHardCapGetsTheFixedReplyNeverOpus() {
        when(usage.monthFastBrainCostUsd(any())).thenReturn(new BigDecimal("1000"));
        JarvisFastBrainService.Outcome outcome = service(answering("Bonjour."), "1", null)
                .converse(ask("Bonjour Jarvis"), null);
        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(calls).isEmpty();
    }

    @Test
    void anInvitationToSpeakIsRemovedEvenAsAConclusion() {
        StringBuilder heard = new StringBuilder();
        JarvisFastBrainService.Outcome outcome = service(streaming("Le chantier en est aux tests. ",
                "Je vous écoute pour la suite de la journée."), null, null)
                .converse(ask("Et le chantier ?"), heard::append);

        assertThat(outcome.spokenText()).isEqualTo("Le chantier en est aux tests.");
        assertThat(outcome.guards().fillersRemoved()).isEqualTo(1);
        assertThat(heard.toString()).doesNotContain("écoute");
    }

    @Test
    void f240_05AClosingPromptIsRemovedAfterASentenceButNeverEmptiesTheAnswer() {
        JarvisFastBrainService.Outcome trimmed = service(streaming("Je n'en doute pas, Monsieur. ",
                "Par quoi souhaitez-vous commencer ?"), null, null).converse(ask("Journée chargée aujourd'hui."), null);
        assertThat(trimmed.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(trimmed.spokenText()).isEqualTo("Je n'en doute pas, Monsieur.");

        JarvisFastBrainService.Outcome alone = service(streaming("Dites-moi par où vous souhaitez commencer."), null,
                null).converse(ask("C'est noté."), null);
        assertThat(alone.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(alone.spokenText()).isEqualTo("Dites-moi par où vous souhaitez commencer.");
    }

    @Test
    void withoutASubjectTheQuestionIsSaid() {
        StringBuilder heard = new StringBuilder();
        service(delegating("""
                {"demande": "x", "label": "tickets", "annonce": "Je regarde les tickets.", "sujet": "",
                 "chantier": null}
                """), null, null).converse(new JarvisFastBrainService.Request(alice, null, null,
                "Regarde les tickets", null), heard::append);
        assertThat(heard.toString().strip()).isEqualTo(JarvisFastBrainService.ASK_SUBJECT);
    }

    @Test
    void noFirstTokenWithinTheDelayBecomesAnAutomaticDelegation() {
        AiAgentProvider slow = request -> {
            try {
                Thread.sleep(2_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new AgentTurn("Trop tard.", List.of(), true, 10, 2);
        };

        JarvisFastBrainService.Outcome outcome = service(slow, null, Duration.ofMillis(100)).converse(ask("Vite"),
                null);

        assertThat(outcome.delegation().automatic()).isTrue();
        assertThat(outcome.delegation().reason()).isEqualTo("timeout");
    }

    @Test
    void anEmptyAnswerBecomesAnAutomaticDelegation() {
        JarvisFastBrainService.Outcome outcome = service(answering("  "), null, null).converse(ask("Euh"), null);

        assertThat(outcome.delegation().reason()).isEqualTo("empty");
    }

    @Test
    void f239OverTheBudgetTheFastBrainCarriesOnNeverOpus() {
        // 25 € dépensés (0,92 €/$) pour un budget de 20 € : plafond doux — le cerveau rapide répond, signalé.
        when(usage.monthFastBrainCostUsd(alice)).thenReturn(new BigDecimal("25"));

        JarvisFastBrainService.Outcome outcome = service(answering("Kestrel avance bien."), "20", null)
                .converse(ask("Où en est Kestrel ?"), null);

        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.reason()).isEqualTo("budget_soft");
        assertThat(calls).hasSize(1);
    }

    @Test
    void f239AtTwiceTheBudgetAFixedReplyNoCallNeverOpus() {
        when(usage.monthFastBrainCostUsd(alice)).thenReturn(new BigDecimal("50"));
        StringBuilder heard = new StringBuilder();

        JarvisFastBrainService.Outcome outcome = service(answering("Oui."), "20", null)
                .converse(ask("Où en est Kestrel ?"), heard::append);

        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.reason()).isEqualTo("budget_hard");
        assertThat(heard.toString().strip()).isEqualTo(JarvisFastBrainService.BUDGET_HARD_REPLY);
        assertThat(calls).isEmpty();
    }

    @Test
    void f244TheGatewayQuotaReachedNoLongerSilencesJarvis() {
        // F-244 / SF-244-02 (D4) — amende SF-239-11 : un quota Gateway épuisé ne coupe plus le cerveau rapide.
        JarvisFastBrainService service = service(answering("Oui."), null, null);
        QuotaService quota = mock(QuotaService.class);
        org.mockito.Mockito.lenient().doThrow(new QuotaExceededException("quota")).when(quota).assertWithinQuota(alice);
        service.setAccounting(null, null, null, quota);

        JarvisFastBrainService.Outcome outcome = service.converse(ask("Où en est Kestrel ?"), null);

        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.reason()).isNotEqualTo(JarvisFastBrainService.REASON_QUOTA);
        assertThat(outcome.spokenText()).isNotEqualTo(JarvisFastBrainService.QUOTA_REPLY);
        assertThat(calls).isNotEmpty();
        org.mockito.Mockito.verifyNoInteractions(quota);
    }

    @Test
    void f244AtTwiceTheJarvisCapAFixedPhraseAndNoCall() {
        // F-244 / SF-244-03 (D6) — plafond global dur : une phrase fixe, aucun appel au modèle.
        JarvisFastBrainService service = service(answering("Oui."), null, null);
        fr.claudegateway.jarvis.budget.JarvisBudgetService budget =
                mock(fr.claudegateway.jarvis.budget.JarvisBudgetService.class);
        when(budget.hardStop(alice)).thenReturn(true);
        service.setJarvisBudget(budget);

        JarvisFastBrainService.Outcome outcome = service.converse(ask("Où en est Kestrel ?"), null);

        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.spokenText()).isEqualTo(fr.claudegateway.jarvis.budget.JarvisBudgetService.HARD_REPLY);
        assertThat(calls).isEmpty();
    }

    @Test
    void f244OverTheJarvisCapTheFastBrainKeepsAnsweringAndNeverEscalates() {
        // F-244 / SF-244-03 (D6) — souple : le cerveau rapide répond toujours ; le dépassement ne délègue jamais.
        JarvisFastBrainService service = service(answering("Oui."), null, null);
        fr.claudegateway.jarvis.budget.JarvisBudgetService budget =
                mock(fr.claudegateway.jarvis.budget.JarvisBudgetService.class);
        when(budget.hardStop(alice)).thenReturn(false);
        service.setJarvisBudget(budget);

        JarvisFastBrainService.Outcome outcome = service.converse(ask("Où en est Kestrel ?"), null);

        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.delegation()).isNull();
        assertThat(calls).isNotEmpty();
    }

    // ------------------------------------------------------------- SF-235-02 : mémoire, contexte, pré-chauffage

    @Test
    void replaysTheSessionWordsThenTheContextOnTheLastMessageOnly() {
        JarvisFastBrainService service = service(answering("Oui, Monsieur."), null, null);
        JarvisFastMemory memory = new JarvisFastMemory(Clock.systemUTC());
        JarvisFastContextBuilder builder = mock(JarvisFastContextBuilder.class);
        when(builder.build(any(), any(), any(), any(), org.mockito.ArgumentMatchers.eq(false)))
                .thenReturn("CONTEXTE-1").thenReturn("CONTEXTE-2");
        when(builder.reference(any())).thenReturn("## Univers\nKestrel, Zahi");
        service.setContext(builder, memory, null);

        service.converse(ask("Première"), null);
        service.converse(ask("Deuxième"), null);

        AgentTurnRequest first = calls.get(0);
        AgentTurnRequest second = calls.get(1);
        // F-239 / SF-239-11 — [univers de référence] → [« Noté. »] → échanges → [volatil + parole].
        assertThat(second.messages()).hasSize(5);
        assertThat(text(second, 0)).startsWith("[Référence — univers]").contains("Kestrel, Zahi");
        assertThat(text(second, 1)).isEqualTo("Noté.");
        assertThat(text(second, 2)).isEqualTo("Première");
        assertThat(text(second, 3)).isEqualTo("Oui, Monsieur.");
        assertThat(text(second, 4)).contains("CONTEXTE-2").contains("Deuxième").doesNotContain("CONTEXTE-1")
                .doesNotContain("Kestrel, Zahi");
        // Le préfixe du second appel prolonge celui du premier, octet pour octet (relu en cache).
        assertThat(text(first, 0)).isEqualTo(text(second, 0));
        assertThat(text(first, 1)).isEqualTo(text(second, 1));
        // Le dernier message n'est pas écrit en cache (forme compacte).
        assertThat(second.shape().cacheLastMessage()).isFalse();
        // Deux contextes différents, une seule consigne système.
        assertThat(first.system()).isEqualTo(second.system());
    }

    @Test
    void f239TheDayStateRidesInTheLastMessageNeverInTheSystemPrompt() {
        JarvisFastBrainService service = service(answering("Bonjour, Monsieur. La journée commence bien ?"), null,
                null);
        service.setContext(null, new JarvisFastMemory(Clock.systemUTC()), null);

        service.converse(ask("Bonjour Jarvis."), null);
        service.converse(ask("Oui, merci."), null);

        String first = text(calls.get(0), calls.get(0).messages().size() - 1);
        String second = text(calls.get(1), calls.get(1).messages().size() - 1);
        assertThat(first).contains("Première salutation du jour : oui").contains("Question de politesse déjà posée : non");
        assertThat(second).contains("Première salutation du jour : non")
                .contains("Question de politesse déjà posée : oui");
        assertThat(calls.get(0).system()).isEqualTo(calls.get(1).system()).doesNotContain("## Conversation du jour");
    }

    @Test
    void f239MoreInvitationsAreRemoved() {
        assertThat(JarvisFastGuards.isListeningInvitation("Je reste prêt à dérouler le programme.")).isTrue();
        assertThat(JarvisFastGuards.isListeningInvitation("Que puis-je faire pour vous, Monsieur ?")).isTrue();
    }

    @Test
    void f239AtMostThreeSentencesNoMetaTalkNoDetailOffer() {
        StringBuilder heard = new StringBuilder();
        JarvisFastBrainService.Outcome outcome = service(streaming("Kestrel avance. ", "Le contexte ne m'en dit pas plus. ",
                "Kestrel est en recette. ", "Kestrel attend une validation. ", "Kestrel reste ouvert. ",
                "Je peux détailler les étapes si vous le souhaitez."), null, null)
                .converse(ask("Fais-moi le point sur Kestrel."), heard::append);

        assertThat(outcome.spokenText())
                .isEqualTo("Kestrel avance. Kestrel est en recette. Kestrel attend une validation.");
        assertThat(heard.toString()).doesNotContain("contexte").doesNotContain("détailler").doesNotContain("ouvert");
    }

    @Test
    void warmsAtMostEveryFourMinutesWithZeroOutput() {
        JarvisFastBrainService service = service(answering(""), null, null);

        assertThat(service.warm(alice, workspace)).isTrue();
        assertThat(service.warm(alice, workspace)).isFalse();

        assertThat(calls).hasSize(1);
        assertThat(calls.get(0).shape().maxTokens()).isZero();
        assertThat(calls.get(0).system()).isEqualTo(JarvisFastBrainPrompt.system());
    }

    @Test
    void aDelegationIsRegisteredAsRunning() {
        JarvisFastBrainService service = service(delegating("""
                {"demande": "x", "label": "tickets bloqués", "annonce": "Je regarde les tickets bloqués.",
                 "sujet": "", "chantier": null}
                """), null, null);
        JarvisDelegationRegistry registry = new JarvisDelegationRegistry(Clock.systemUTC(), null);
        service.setContext(null, null, registry);

        service.converse(ask("Regarde les tickets bloqués"), null);

        assertThat(registry.running(alice)).extracting(JarvisDelegationRegistry.Running::label)
                .containsExactly("tickets bloqués");
    }

    // ------------------------------------------------------------- SF-235-03 : garde-fous

    private AiAgentProvider streaming(String... deltas) {
        return new AiAgentProvider() {
            @Override
            public AgentTurn nextTurn(AgentTurnRequest request) {
                return nextTurn(request, d -> { });
            }

            @Override
            public AgentTurn nextTurn(AgentTurnRequest request, AgentTextListener listener) {
                calls.add(request);
                for (String d : deltas) {
                    listener.onTextDelta(d);
                }
                return new AgentTurn(String.join("", deltas), List.of(), true, 100, 10);
            }
        };
    }

    // ---------------------------------------------------------------- F-239 / SF-239-05 : « compris: »

    /** Un écouteur qui retient le dit et le compris. */
    private static final class Heard implements JarvisFastBrainService.Sink {
        final StringBuilder said = new StringBuilder();
        String understood;

        @Override
        public void text(String delta) {
            said.append(delta);
        }

        @Override
        public void understood(String text) {
            understood = text;
        }
    }

    @Test
    void theUnderstoodLineIsShownNeverSaidAndBecomesWhatWasSaid() {
        Heard heard = new Heard();
        JarvisFastBrainService service = service(streaming("compris: Où en est ", "Kestrel ?\n",
                "Kestrel avance bien."), null, null);
        JarvisFastMemory memory = new JarvisFastMemory(Clock.systemUTC());
        service.setContext(null, memory, null);

        JarvisFastBrainService.Outcome outcome = service.converse(ask("Où en est Kestrelle ?"), heard);

        assertThat(heard.understood).isEqualTo("Où en est Kestrel ?");
        assertThat(heard.said.toString().strip()).isEqualTo("Kestrel avance bien.");
        assertThat(outcome.spokenText()).isEqualTo("Kestrel avance bien.");
        assertThat(outcome.understood()).isEqualTo("Où en est Kestrel ?");
        assertThat(memory.recall(alice).get(0).said()).isEqualTo("Où en est Kestrel ?");
    }

    @Test
    void anUnderstoodLineThatInventsAnActionIsDropped() {
        Heard heard = new Heard();
        JarvisFastBrainService.Outcome outcome = service(streaming("compris: Envoie le ticket à Kestrel.\n",
                "Kestrel avance bien."), null, null).converse(ask("Regarde le ticket de Kestrel."), heard);

        assertThat(heard.understood).isNull();
        assertThat(outcome.understood()).isNull();
        assertThat(heard.said.toString()).doesNotContain("compris").doesNotContain("Envoie");
        assertThat(outcome.spokenText()).isEqualTo("Kestrel avance bien.");
    }

    @Test
    void anAnswerWithoutTheLineIsUnchangedAndALineAloneIsAnEmptyAnswer() {
        Heard heard = new Heard();
        assertThat(service(streaming("Comment va Kestrel. Kestrel avance bien."), null, null).converse(ask("Kestrel ?"), heard)
                .spokenText()).isEqualTo("Comment va Kestrel. Kestrel avance bien.");

        JarvisFastBrainService.Outcome alone = service(streaming("compris: Où en est Kestrel ?"), null, null)
                .converse(ask("Où en est Kestrelle ?"), new Heard());
        assertThat(alone.kind()).isEqualTo(JarvisFastBrainService.Kind.DELEGATE);
        assertThat(alone.delegation().reason()).isEqualTo("empty");
        assertThat(alone.understood()).isEqualTo("Où en est Kestrel ?");
        assertThat(alone.delegation().demande()).isEqualTo("Où en est Kestrel ?");
    }

    @Test
    void anUngroundedNumberIsNeverSaidAndTheExchangeIsDelegated() {
        StringBuilder heard = new StringBuilder();
        JarvisFastBrainService.Outcome outcome = service(streaming("Kestrel avance bien. ", "Il reste 42 tickets ",
                "ouverts."), null, null).converse(ask("Où en est Kestrel ?"), heard::append);

        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.DELEGATE);
        assertThat(outcome.delegation().reason()).isEqualTo("grounding");
        assertThat(outcome.delegation().demande()).isEqualTo("Où en est Kestrel ?");
        assertThat(outcome.guards().groundingTrips()).isEqualTo(1);
        assertThat(heard.toString()).contains("Kestrel avance bien.").doesNotContain("42");
    }

    @Test
    void anUngroundedTicketKeyOrNameIsNeverSaid() {
        StringBuilder heard = new StringBuilder();
        JarvisFastBrainService.Outcome outcome = service(streaming("Le ticket KES-418 bloque."), null, null)
                .converse(ask("Qu'est-ce qui bloque ?"), heard::append);
        assertThat(outcome.delegation().reason()).isEqualTo("grounding");
        assertThat(heard.toString()).isEmpty();

        outcome = service(streaming("C'est chez Thales que ça coince."), null, null)
                .converse(ask("Qu'est-ce qui coince ?"), null);
        assertThat(outcome.delegation().reason()).isEqualTo("grounding");
    }

    @Test
    void aFactPresentInTheWordsIsSaid() {
        JarvisFastBrainService.Outcome outcome = service(streaming("Le ticket KES-418 est noté chez Thales."), null,
                null).converse(ask("Note le ticket KES-418 de Thales"), null);

        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
    }

    @Test
    void aFillerAloneIsRemovedButKeptInsideAFullSentence() {
        StringBuilder heard = new StringBuilder();
        JarvisFastBrainService.Outcome outcome = service(streaming("Très bien. ", "Le chantier en est aux tests. ",
                "Je m'en occupe, Monsieur."), null, null).converse(ask("Et le chantier ?"), heard::append);

        assertThat(outcome.spokenText()).isEqualTo("Le chantier en est aux tests.");
        assertThat(outcome.guards().fillersRemoved()).isEqualTo(2);
        assertThat(heard.toString()).doesNotContain("Très bien");

        outcome = service(streaming("Très bien, le chantier en est aux tests."), null, null)
                .converse(ask("Et le chantier ?"), null);
        assertThat(outcome.spokenText()).isEqualTo("Très bien, le chantier en est aux tests.");
    }

    @Test
    void onlyFillersBecomesAnAutomaticDelegation() {
        JarvisFastBrainService.Outcome outcome = service(streaming("Une seconde."), null, null)
                .converse(ask("Et alors ?"), null);

        assertThat(outcome.delegation().reason()).isEqualTo("empty");
    }

    @Test
    void aSentenceFromTheLastAnswersIsNotRepeated() {
        JarvisFastBrainService service = service(streaming("Avec plaisir. ", "Le chantier en est aux tests."), null,
                null);
        service.setContext(null, new JarvisFastMemory(Clock.systemUTC()), null);

        service.converse(ask("Merci"), null);
        JarvisFastBrainService.Outcome second = service.converse(ask("Merci encore"), null);

        assertThat(second.spokenText()).doesNotContain("Avec plaisir");
        assertThat(second.guards().repeatsRemoved()).isEqualTo(2);
        assertThat(second.delegation().reason()).isEqualTo("empty");
    }

    @Test
    void verifyForcesOpusOnThePreviousQuestionWithoutCallingTheFastBrain() {
        JarvisFastBrainService service = service(streaming("Le chantier en est aux tests."), null, null);
        service.setContext(null, new JarvisFastMemory(Clock.systemUTC()), null);
        service.converse(ask("Où en est le chantier ?"), null);
        calls.clear();

        JarvisFastBrainService.Outcome outcome = service.converse(ask("Vérifie, s'il te plaît"), null);

        assertThat(calls).isEmpty();
        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.DELEGATE);
        assertThat(outcome.delegation().reason()).isEqualTo("forced");
        assertThat(outcome.delegation().demande()).startsWith("Où en est le chantier ?");
        assertThat(outcome.guards().forcedDelegation()).isTrue();
        assertThat(service.converse(ask("Demande à Opus"), null).delegation().reason()).isEqualTo("forced");
        assertThat(service.converse(ask("Non, c'est faux"), null).delegation().reason()).isEqualTo("forced");
    }

    @Test
    void f240_05TheForcedAnnounceSaysWhatIsVerifiedNeverAHollowJeVerifie() {
        String opus = JarvisFastGuards.lastOpusAnswer("Univers : chantier 1, ORN-99\n"
                + "## Derniers échanges du fil du sujet courant (état à 09:15)\n"
                + "- 09:10 Monsieur : Regarde les tickets bloqués d'Orion-Run.\n"
                + "- 09:12 Opus : Deux tickets sont bloqués : ORN-41 export PDF, ORN-44 droits, ORN-41 encore.");
        assertThat(JarvisFastBrainService.forcedAnnounce(null, opus, null))
                .isEqualTo("Je regarde de nouveau où en sont ORN-41 et ORN-44, Monsieur.");
        assertThat(JarvisFastBrainService.forcedAnnounce("LDIC-223 est en revue.", opus, null))
                .isEqualTo("Je regarde de nouveau où en est LDIC-223, Monsieur.");
        assertThat(JarvisFastBrainService.forcedAnnounce("AB-1, BC-2, CD-3 et DE-4 attendent.", null, null))
                .isEqualTo("Je regarde de nouveau où en sont AB-1, BC-2 et CD-3, Monsieur.");
        assertThat(JarvisFastBrainService.forcedAnnounce("Le chantier 3 en est aux tests.", null, null))
                .isEqualTo("Je regarde de nouveau où en est le chantier 3, Monsieur.");
        assertThat(JarvisFastBrainService.forcedAnnounce("Tout va bien.", null, "Orion-Run"))
                .isEqualTo("Je vérifie de nouveau ce point sur Orion-Run, Monsieur.");
        assertThat(JarvisFastBrainService.forcedAnnounce(null, null, null))
                .isEqualTo(JarvisFastBrainService.FORCED_ANNOUNCE).isNotEqualTo("Je vérifie.");
    }

    @Test
    void f240_05VerifyAfterAnOpusAnswerAnnouncesItsTicketsWithoutCallingTheFastBrain() {
        JarvisFastBrainService service = service(streaming("Oui."), null, null);
        String context = "Maintenant : lundi\n## Derniers échanges du fil du sujet courant (état à 09:15)\n"
                + "- 09:10 Monsieur : Regarde les tickets bloqués d'Orion-Run.\n"
                + "- 09:12 Opus : Deux tickets sont bloqués sur Orion-Run : ORN-41 et ORN-44.";

        JarvisFastBrainService.Outcome outcome = service.bench(ask("Vérifie."), "claude-sonnet-5-5", context);

        assertThat(calls).isEmpty();
        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.DELEGATE);
        assertThat(outcome.delegation().reason()).isEqualTo("forced");
        assertThat(outcome.delegation().annonce())
                .isEqualTo("Je regarde de nouveau où en sont ORN-41 et ORN-44, Monsieur.");
    }

    @Test
    void f240_05TheV10PromptForbidsNamingOpusAndSaysWhatToDoOnEtEnsuiteWithoutAnswer() {
        assertThat(JarvisFastBrainPrompt.CORE).contains("Ne nomme jamais Opus")
                .contains("enchaîne directement sur le prochain point qui attend")
                .contains("compris: Et ensuite ?")
                .doesNotContain("réponds avec ce que tu as, sans déléguer");
    }

    @Test
    void textImitatingAToolCallIsNeverSaid() {
        StringBuilder heard = new StringBuilder();
        JarvisFastBrainService.Outcome outcome = service(streaming("deleguer(", "{\"demande\": \"x\"})"), null, null)
                .converse(ask("Regarde"), heard::append);

        assertThat(outcome.delegation().reason()).isEqualTo("tool_text");
        assertThat(outcome.guards().toolText()).isTrue();
        assertThat(heard.toString()).isEmpty();
    }

    @Test
    void aHollowAnnounceIsReplacedByOneThatNamesTheObject() {
        JarvisFastBrainService.Outcome outcome = service(delegating("""
                {"demande": "x", "label": "tickets bloqués", "annonce": "Je m'en occupe.", "sujet": "",
                 "chantier": null}
                """), null, null).converse(ask("Regarde les tickets bloqués"), null);

        assertThat(outcome.delegation().annonce()).isEqualTo("Entendu, Monsieur, je m'y penche.")
                .doesNotContain("tickets bloqués");
    }

    // ---------------------------------------------------------------- F-245 / SF-245-06 (banc prod du 04/11)

    @Test
    void f245_06AnAnnounceNamingMadameIsKeptNotReplacedByTheRawLabel() {
        JarvisFastBrainService.Outcome outcome = service(delegating("""
                {"demande": "Proposer des idées de cadeau", "label": "idées cadeau anniversaire épouse",
                 "annonce": "Je cherche des idées de cadeau pour l'anniversaire de Madame, Monsieur.",
                 "sujet": "", "chantier": null}
                """), null, null).converse(ask("J'ai besoin d'idées de cadeau pour l'anniversaire de ma femme."),
                null);

        assertThat(outcome.delegation().annonce())
                .isEqualTo("Je cherche des idées de cadeau pour l'anniversaire de Madame, Monsieur.");
    }

    @Test
    void f245_06AnUngroundedAnnounceFallsBackToAHumanSentenceNeverTheLabel() {
        JarvisFastBrainService.Outcome outcome = service(delegating("""
                {"demande": "x", "label": "idées cadeau anniversaire épouse",
                 "annonce": "Je cherche un cadeau pour Sophie.", "sujet": "", "chantier": null}
                """), null, null).converse(ask("J'ai besoin d'idées de cadeau pour ma femme."), null);

        assertThat(outcome.delegation().annonce()).isIn(JarvisFastBrainService.SAFE_ANNOUNCES)
                .doesNotContain("Sophie").doesNotContain("idées cadeau").doesNotContain(" : ");
    }

    @Test
    void f245_06ASpokenReasoningIsNeverSaid() {
        StringBuilder heard = new StringBuilder();
        JarvisFastBrainService.Outcome outcome = service(streaming("Bonne fin de matinée, Monsieur. ",
                "La remarque du jour a déjà été faite, mais la question est posée en réponse à une salutation, "
                        + "sans humour ; je maintiens donc seulement la courtoisie."), null, null)
                .converse(ask("Bonne fin de matinée, Jarvis."), heard::append);

        assertThat(outcome.spokenText()).isEqualTo("Bonne fin de matinée, Monsieur.");
        assertThat(heard.toString()).doesNotContain("remarque").doesNotContain("courtoisie");
    }

    @Test
    void f245_06ThePromptV15ForbidsSpokenReasoningAndSelfClarifiedActions() {
        assertThat(JarvisFastBrainPrompt.CORE).contains("Tu décides en silence")
                .contains("Une action demandée ne se clarifie jamais toi-même");
        assertThat(fr.claudegateway.jarvis.portrait.JarvisPortraitNote.FAST_MARKS)
                .contains("La même idée en d'autres mots est une répétition")
                .contains("y compris une question de politesse sur sa vie");
    }

    @Test
    void monsieurAtMostOncePerAnswer() {
        JarvisFastBrainService.Outcome outcome = service(streaming("Bonsoir, Monsieur. ",
                "Le chantier en est aux tests, Monsieur."), null, null).converse(ask("Bonsoir"), null);

        assertThat(outcome.spokenText()).isEqualTo("Bonsoir, Monsieur. Le chantier en est aux tests.");
    }

    // ------------------------------------------------------------- SF-235-09 : personnalité

    @Test
    void theAccountsHumourPicksTheFrozenSystemVariantAndTroubleAddsTheSoberNote() {
        JarvisFastBrainService service = service(streaming("Entendu, je note."), null, null);
        fr.claudegateway.jarvis.preferences.JarvisPreferenceService prefs =
                mock(fr.claudegateway.jarvis.preferences.JarvisPreferenceService.class);
        when(prefs.humour(alice)).thenReturn(fr.claudegateway.jarvis.preferences.JarvisHumour.NONE);
        service.setPersonality(prefs, null);

        service.converse(ask("On a un incident en production"), null);
        service.converse(ask("Bonjour"), null);

        assertThat(calls.get(0).system())
                .isEqualTo(JarvisFastBrainPrompt.system(fr.claudegateway.jarvis.preferences.JarvisHumour.NONE))
                .isEqualTo(calls.get(1).system());
        assertThat(text(calls.get(0), 0)).endsWith(fr.claudegateway.jarvis.preferences.JarvisSobriety.NOTE);
        assertThat(text(calls.get(1), calls.get(1).messages().size() - 1))
                .doesNotContain(fr.claudegateway.jarvis.preferences.JarvisSobriety.NOTE);
    }

    @Test
    void aSentenceImitatingTheWorkIsRemoved() {
        JarvisFastBrainService.Outcome outcome = service(streaming("Comme dirait Stark, c'est parti. ",
                "Le chantier en est aux tests."), null, null).converse(ask("Et le chantier ?"), null);

        assertThat(outcome.spokenText()).isEqualTo("Le chantier en est aux tests.");
        assertThat(outcome.guards().imitationsRemoved()).isEqualTo(1);
    }

    // ------------------------------------------------------------- SF-235-04 : délégation dans le fil

    @Test
    void withoutASubjectJarvisAsksWhichOneInsteadOfChoosing() {
        JarvisFastBrainService.Outcome outcome = service(delegating("""
                {"demande": "x", "label": "tickets bloqués", "annonce": "Je regarde les tickets bloqués.",
                 "sujet": "", "chantier": null}
                """), null, null).converse(new JarvisFastBrainService.Request(alice, null, null,
                "Regarde les tickets bloqués", null), null);

        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.spokenText()).isEqualTo(JarvisFastBrainService.ASK_SUBJECT);
    }

    // ------------------------------------------------------------- F-245 / SF-245-02 : le fil Jarvis

    private fr.claudegateway.jarvis.thread.JarvisThreadService threadOf(UUID id) {
        fr.claudegateway.jarvis.thread.JarvisThreadService threads =
                mock(fr.claudegateway.jarvis.thread.JarvisThreadService.class);
        when(threads.open(alice)).thenReturn(Workspace.builder().id(id).userId(alice).name("Jarvis")
                .jarvisThreadUserId(alice).build());
        return threads;
    }

    private static final String GENERAL = """
            {"demande": "Faire le tour des clients", "label": "tour d'horizon", "annonce": "Je fais le tour.",
             "sujet": "jarvis", "chantier": 4}
            """;

    @Test
    void f245AGeneralRequestGoesToTheJarvisThreadWithoutAQuestion() {
        UUID thread = UUID.randomUUID();
        JarvisFastBrainService service = service(delegating(GENERAL), null, null);
        service.setThreads(threadOf(thread));

        JarvisFastBrainService.Outcome outcome = service.converse(new JarvisFastBrainService.Request(alice, null, null,
                "Fais-moi un tour d'horizon de mes clients", null), null);

        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.DELEGATE);
        assertThat(outcome.delegation().subjectId()).isEqualTo(thread);
        assertThat(outcome.delegation().chantier()).isNull();
        assertThat(outcome.spokenText()).isNotEqualTo(JarvisFastBrainService.ASK_SUBJECT);
    }

    @Test
    void f245AGeneralRequestWithASubjectInViewStillGoesToTheJarvisThread() {
        UUID thread = UUID.randomUUID();
        JarvisFastBrainService service = service(delegating(GENERAL), null, null);
        service.setThreads(threadOf(thread));

        JarvisFastBrainService.Outcome outcome = service.converse(ask("Fais-moi un tour d'horizon"), null);

        assertThat(outcome.delegation().subjectId()).isEqualTo(thread);
        assertThat(outcome.delegation().chantier()).isNull();
    }

    @Test
    void f245ATargetedRequestWithASubjectInViewStaysOnThatSubject() {
        JarvisFastBrainService service = service(delegating("""
                {"demande": "Relancer le déploiement", "label": "déploiement", "annonce": "Je relance.",
                 "sujet": "", "chantier": null}
                """), null, null);
        service.setThreads(threadOf(UUID.randomUUID()));

        JarvisFastBrainService.Outcome outcome = service.converse(ask("Relance le déploiement"), null);

        assertThat(outcome.delegation().subjectId()).isEqualTo(subject);
        assertThat(outcome.delegation().chantier()).isEqualTo(3);
    }

    @Test
    void f245WithoutTheThreadServiceAGeneralRequestAsksAsBefore() {
        JarvisFastBrainService.Outcome outcome = service(delegating(GENERAL), null, null).converse(
                new JarvisFastBrainService.Request(alice, null, null, "Tour d'horizon", null), null);
        assertThat(outcome.spokenText()).isEqualTo(JarvisFastBrainService.ASK_SUBJECT);
    }

    @Test
    void f245TheBenchDecidesWithoutCreatingTheThread() {
        fr.claudegateway.jarvis.thread.JarvisThreadService threads = threadOf(UUID.randomUUID());
        JarvisFastBrainService service = service(delegating(GENERAL), null, null);
        service.setThreads(threads);

        JarvisFastBrainService.Outcome outcome = service.bench(ask("Tour d'horizon"), null, "contexte");

        assertThat(outcome.delegation().subjectId()).isEqualTo(JarvisFastBrainService.JARVIS_THREAD_TARGET);
        org.mockito.Mockito.verifyNoInteractions(threads);
    }

    @Test
    void f245TheToolNamesTheJarvisThread() {
        assertThat(JarvisFastBrainPrompt.system()).contains("sujet « jarvis »");
        assertThat(JarvisFastBrainPrompt.delegateTool().inputSchema().toString()).contains("« jarvis »");
    }

    @Test
    void aDelegationOffersItsReformulationToTheTargetThread() {
        JarvisFastBrainService service = service(delegating("""
                {"demande": "Lister les tickets bloqués", "label": "tickets bloqués",
                 "annonce": "Je regarde les tickets bloqués.", "sujet": "", "chantier": null}
                """), null, null);
        JarvisDelegationRegistry registry = new JarvisDelegationRegistry(Clock.systemUTC(), null);
        service.setContext(null, null, registry);

        service.converse(ask("Regarde les tickets bloqués"), null);

        assertThat(registry.take(alice, subject, 3).demande()).isEqualTo("Lister les tickets bloqués");
    }

    // ------------------------------------------------------------- F-245 / SF-245-03 : la ligne-lien

    @Test
    void f245ATargetedDelegationLeavesALinkCarriedByItsReformulation() {
        JarvisFastBrainService service = service(delegating("""
                {"demande": "Relancer le déploiement", "label": "relancer le déploiement", "annonce": "Je relance.",
                 "sujet": "", "chantier": null}
                """), null, null);
        JarvisDelegationRegistry registry = new JarvisDelegationRegistry(Clock.systemUTC(), null);
        service.setContext(null, null, registry);
        fr.claudegateway.jarvis.thread.JarvisLinkService links =
                mock(fr.claudegateway.jarvis.thread.JarvisLinkService.class);
        UUID link = UUID.randomUUID();
        when(links.open(alice, subject, 3, "relancer le déploiement")).thenReturn(link);
        service.setLinks(links);

        service.converse(ask("Relance le déploiement"), null);

        assertThat(registry.take(alice, subject, 3).linkId()).isEqualTo(link);
    }

    @Test
    void f262AnOfflineHostIsTestedBeforeRoutingSoNoLinkNorOfferIsLeftHanging() {
        UUID host = UUID.randomUUID();
        workspace.setHostId(host);
        when(workspaces.findByIdAndUserId(subject, alice)).thenReturn(java.util.Optional.of(workspace));
        JarvisFastBrainService service = service(delegating("""
                {"demande": "Avancer le chantier 3", "label": "chantier 3", "annonce": "J'avance le chantier 3.",
                 "sujet": "", "chantier": 3}
                """), null, null);
        JarvisDelegationRegistry registry = mock(JarvisDelegationRegistry.class);
        service.setContext(null, null, registry);
        fr.claudegateway.jarvis.thread.JarvisLinkService links =
                mock(fr.claudegateway.jarvis.thread.JarvisLinkService.class);
        service.setLinks(links);
        fr.claudegateway.jarvis.state.JarvisStateTurnMeter meter =
                mock(fr.claudegateway.jarvis.state.JarvisStateTurnMeter.class);
        when(meter.hostOffline(alice, workspace)).thenReturn(true);
        fr.claudegateway.atelier.AtelierProperties atelier = mock(fr.claudegateway.atelier.AtelierProperties.class);
        when(atelier.model()).thenReturn("claude-opus-5-5");
        service.setOffline(meter, atelier, null);

        JarvisFastBrainService.Outcome out = service.converse(ask("Avance le chantier 3"), new StringBuilder()::append);

        assertThat(out.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(out.reason()).isEqualTo(JarvisFastBrainService.REASON_OFFLINE);
        org.mockito.Mockito.verifyNoInteractions(links);
        org.mockito.Mockito.verify(registry, org.mockito.Mockito.never()).offer(any(), any(), any(), any(), any(),
                any(), any());
    }

    @Test
    void f262AGeneralRequestIsAnsweredTracedAndNeverRoutedToTheJarvisThread() {
        JarvisFastBrainService service = service(delegating("""
                {"demande": "Faire le tour des clients", "label": "tour", "annonce": "Je fais le tour, Monsieur.",
                 "sujet": "jarvis"}
                """), null, null);
        JarvisDelegationRegistry registry = mock(JarvisDelegationRegistry.class);
        service.setContext(null, null, registry);
        fr.claudegateway.jarvis.thread.JarvisLinkService links =
                mock(fr.claudegateway.jarvis.thread.JarvisLinkService.class);
        service.setLinks(links);
        fr.claudegateway.jarvis.thread.JarvisThreadService threads =
                mock(fr.claudegateway.jarvis.thread.JarvisThreadService.class);
        service.setThreads(threads);
        JarvisFastExchangeWriter writer = mock(JarvisFastExchangeWriter.class);
        service.setExchanges(writer);
        fr.claudegateway.atelier.AtelierProperties atelier = mock(fr.claudegateway.atelier.AtelierProperties.class);
        when(atelier.model()).thenReturn("claude-opus-5-5");
        service.setOffline(mock(fr.claudegateway.jarvis.state.JarvisStateTurnMeter.class), atelier, null);

        StringBuilder spoken = new StringBuilder();
        JarvisFastBrainService.Outcome out = service.converse(ask("Fais-moi le tour des clients"), spoken::append);

        assertThat(out.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(out.reason()).isEqualTo(JarvisFastBrainService.REASON_GENERAL);
        assertThat(spoken.toString()).startsWith("Je fais le tour, Monsieur.").isNotBlank();
        org.mockito.Mockito.verify(writer).write(eq(alice), any(), eq(out.spokenText()));
        org.mockito.Mockito.verifyNoInteractions(links, threads);
        org.mockito.Mockito.verify(registry, org.mockito.Mockito.never()).offer(any(), any(), any(), any(), any(),
                any(), any());
    }

    @Test
    void f245AnAdditionToALiveTurnLeavesNoNewLink() {
        JarvisFastBrainService service = service(delegating("""
                {"demande": "Et aussi les tickets en revue", "label": "tickets en revue",
                 "annonce": "Je regarde.", "sujet": "", "chantier": null}
                """), null, null);
        JarvisDelegationRegistry registry = mock(JarvisDelegationRegistry.class);
        when(registry.live(alice, subject, 3)).thenReturn(true);
        service.setContext(null, null, registry);
        fr.claudegateway.jarvis.thread.JarvisLinkService links =
                mock(fr.claudegateway.jarvis.thread.JarvisLinkService.class);
        service.setLinks(links);

        service.converse(ask("Et les tickets en revue"), null);

        org.mockito.Mockito.verifyNoInteractions(links);
    }

    @Test
    void f245AnAnswerLeavesNoLink() {
        JarvisFastBrainService service = service(streaming("Bonjour Monsieur."), null, null);
        fr.claudegateway.jarvis.thread.JarvisLinkService links =
                mock(fr.claudegateway.jarvis.thread.JarvisLinkService.class);
        service.setLinks(links);
        service.setContext(null, null, new JarvisDelegationRegistry(Clock.systemUTC(), null));

        service.converse(ask("Bonjour"), null);

        org.mockito.Mockito.verifyNoInteractions(links);
    }

    @Test
    void aLiveThreadTurnsTheDelegationIntoAnAddition() {
        JarvisFastBrainService service = service(delegating("""
                {"demande": "Et aussi les tickets en revue", "label": "tickets en revue",
                 "annonce": "Je regarde les tickets en revue.", "sujet": "", "chantier": null}
                """), null, null);
        JarvisDelegationRegistry registry = mock(JarvisDelegationRegistry.class);
        when(registry.live(alice, subject, 3)).thenReturn(true);
        service.setContext(null, null, registry);

        JarvisFastBrainService.Outcome outcome = service.converse(ask("Et les tickets en revue"), null);

        assertThat(outcome.delegation().annonce()).isEqualTo("J'ajoute ça à la recherche en cours : tickets en revue.");
    }

    @Test
    void f270ANewCommandOnALiveThreadIsQueuedNotFoldedIntoThePrecision() {
        JarvisFastBrainService service = service(delegating("""
                {"demande": "Relance le pipeline de dev de data-ingestion", "label": "pipeline de dev",
                 "annonce": "Je relance le pipeline.", "sujet": "", "chantier": null, "relation": "nouvelle"}
                """), null, null);
        JarvisDelegationRegistry registry = mock(JarvisDelegationRegistry.class);
        when(registry.live(alice, subject, 3)).thenReturn(true);
        when(registry.runningLabel(alice, subject, 3)).thenReturn("la lecture du backlog");
        service.setContext(null, null, registry);

        JarvisFastBrainService.Outcome outcome = service.converse(ask("Et relance le pipeline de dev"), null);

        assertThat(outcome.delegation().queued()).isTrue();
        assertThat(outcome.delegation().relation()).isEqualTo("nouvelle");
        assertThat(outcome.delegation().annonce()).isEqualTo("Je le lance dès que la lecture du backlog est fini.");
        verify(registry).queue(eq(alice), eq(subject), eq(3), any(UUID.class), eq("Relance le pipeline de dev de "
                + "data-ingestion"), eq("pipeline de dev"));
        verify(registry, org.mockito.Mockito.never()).offer(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void f270OnlyOneCommandWaitsPerThread() {
        JarvisFastBrainService service = service(delegating("""
                {"demande": "Relance les tests", "label": "tests", "annonce": "Je relance les tests.", "sujet": "",
                 "chantier": null, "relation": "nouvelle"}
                """), null, null);
        JarvisDelegationRegistry registry = mock(JarvisDelegationRegistry.class);
        when(registry.live(alice, subject, 3)).thenReturn(true);
        when(registry.hasQueued(alice, subject, 3)).thenReturn(true);
        service.setContext(null, null, registry);

        JarvisFastBrainService.Outcome outcome = service.converse(ask("Et relance les tests"), null);

        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.spokenText()).isEqualTo(JarvisFastBrainService.QUEUE_FULL);
        verify(registry, org.mockito.Mockito.never()).queue(any(), any(), any(), any(), any(), any());
    }

    @Test
    void f270APrecisionOnALiveThreadStaysAPrecision() {
        JarvisFastBrainService service = service(delegating("""
                {"demande": "Regarde aussi le sprint 10", "label": "sprint 10", "annonce": "Je regarde.", "sujet": "",
                 "chantier": null, "relation": "precision"}
                """), null, null);
        JarvisDelegationRegistry registry = mock(JarvisDelegationRegistry.class);
        when(registry.live(alice, subject, 3)).thenReturn(true);
        service.setContext(null, null, registry);

        JarvisFastBrainService.Outcome outcome = service.converse(ask("Et regarde aussi le sprint 10"), null);

        assertThat(outcome.delegation().queued()).isFalse();
        assertThat(outcome.delegation().annonce()).isEqualTo("J'ajoute ça à la recherche en cours : sprint 10.");
    }

    @Test
    void f270ANewCommandOnAnIdleThreadLeavesNormally() {
        JarvisFastBrainService service = service(delegating("""
                {"demande": "Relance les tests", "label": "tests", "annonce": "Je relance les tests.", "sujet": "",
                 "chantier": null, "relation": "nouvelle"}
                """), null, null);
        JarvisDelegationRegistry registry = mock(JarvisDelegationRegistry.class);
        service.setContext(null, null, registry);

        JarvisFastBrainService.Outcome outcome = service.converse(ask("Relance les tests"), null);

        assertThat(outcome.delegation().queued()).isFalse();
        assertThat(outcome.delegation().annonce()).isEqualTo("Je relance les tests.");
    }

    @Test
    void aFastAnswerIsWrittenInTheThreadButADelegationIsNot() {
        JarvisFastExchangeWriter writer = mock(JarvisFastExchangeWriter.class);
        JarvisFastBrainService service = service(streaming("Le chantier en est aux tests."), null, null);
        service.setExchanges(writer);
        service.converse(ask("Et le chantier ?"), null);
        // F-245 / SF-245-02 (D2a) : dans le fil Jarvis du compte, jamais dans le sujet en vue.
        verify(writer).write(alice, "Et le chantier ?", "Le chantier en est aux tests.");

        JarvisFastExchangeWriter writer2 = mock(JarvisFastExchangeWriter.class);
        JarvisFastBrainService delegating = service(delegating("""
                {"demande": "x", "label": "y", "annonce": "Je regarde y.", "sujet": "", "chantier": null}
                """), null, null);
        delegating.setExchanges(writer2);
        delegating.converse(ask("Regarde y"), null);
        org.mockito.Mockito.verifyNoInteractions(writer2);
    }

    private static String text(AgentTurnRequest request, int index) {
        return ((fr.claudegateway.agent.AgentContentBlock.Text) request.messages().get(index).content().get(0)).text();
    }

    // ------------------------------------------------------- F-237 / SF-237-08 : pieces + afficher

    /** Un fournisseur scripté : un tour par appel, dans l'ordre. */
    private AiAgentProvider scripted(AgentTurn... turns) {
        java.util.concurrent.atomic.AtomicInteger n = new java.util.concurrent.atomic.AtomicInteger();
        return new AiAgentProvider() {
            @Override
            public AgentTurn nextTurn(AgentTurnRequest request) {
                return nextTurn(request, d -> { });
            }

            @Override
            public AgentTurn nextTurn(AgentTurnRequest request, AgentTextListener listener) {
                calls.add(request);
                AgentTurn turn = turns[Math.min(n.getAndIncrement(), turns.length - 1)];
                if (turn.text() != null && !turn.text().isEmpty()) {
                    listener.onTextDelta(turn.text());
                }
                return turn;
            }
        };
    }

    private static AgentToolCall tool(String id, String name, String json) {
        try {
            return new AgentToolCall(id, name, JSON.readTree(json));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static final String SHOW_PROOFS = """
            {"action":"galerie","pieces":[],"portee":{"sujet":"","chantier":3,"categorie":"preuves","type":"",
             "serie":"","depuis":""},"index":null,"temps":null,"chapitre":"","page":null,"zoom":"","cible":"",
             "raison":"appui"}""";

    /** Un écouteur qui retient le dit et les ordres d'écran. */
    private static final class Screen implements JarvisFastBrainService.Sink {
        final StringBuilder said = new StringBuilder();
        final List<JarvisShowCommand> shows = new ArrayList<>();

        @Override
        public void text(String delta) {
            said.append(delta);
        }

        @Override
        public void show(JarvisShowCommand command) {
            shows.add(command);
        }
    }

    @Test
    void f242TheMailBlockGoesInTheMessageNeverInTheSystemPromptAndPresentationIsPassed() throws Exception {
        JarvisFastBrainService service = service(answering("Deux mails à traiter."), null, null);
        fr.claudegateway.jarvis.mail.JarvisMailBriefService mail =
                mock(fr.claudegateway.jarvis.mail.JarvisMailBriefService.class);
        when(mail.contextBlock(alice, false)).thenReturn("\n## Courrier (boîte de réception triée)\n- courriel:x — Helios\n");
        when(mail.contextBlock(alice, true)).thenReturn("\n## Courrier\nIndisponible en présentation.\n");
        service.setMail(mail);

        service.converse(ask("Quoi de neuf dans mes mails ?"), null);
        service.converse(new JarvisFastBrainService.Request(alice, workspace, 3, "Et mes mails ?", null, null, true),
                null);

        assertThat(JSON.writeValueAsString(calls.get(0).messages())).contains("## Courrier").contains("Helios");
        assertThat(calls.get(0).system()).doesNotContain("courriel:x").doesNotContain("boîte de réception triée");
        assertThat(JSON.writeValueAsString(calls.get(1).messages())).contains("Indisponible en présentation")
                .doesNotContain("Helios");
    }

    @Test
    void f238TheArchitectureLineGoesInTheMessageNeverInTheSystemPrompt() throws Exception {
        // F-238 / SF-238-10 — l'état de navigation d'une architecture ouverte : dans le message (bloc « ## Écran »),
        // jamais dans la consigne ; consigne et outils identiques d'un état à l'autre.
        JarvisFastBrainService service = service(answering("Voici la base."), null, null);
        String screen1 = "## Écran\nGalerie : Productions (1 pièce) ; sélection : 1\nArchitecture « 3-tiers » ; focus : "
                + "RDS primaire ; repliées : aucune ; éclaté : non ; vue : ensemble ; flux : aucun";
        String screen2 = screen1.replace("éclaté : non", "éclaté : oui").replace("RDS primaire", "ALB public");
        service.converse(new JarvisFastBrainService.Request(alice, workspace, 3, "Zoome sur la base", null, screen1),
                null);
        service.converse(new JarvisFastBrainService.Request(alice, workspace, 3, "Éclate", null, screen2), null);
        assertThat(JSON.writeValueAsString(calls.get(0).messages())).contains("Architecture « 3-tiers »")
                .contains("RDS primaire");
        assertThat(calls.get(0).system()).doesNotContain("Architecture « 3-tiers »").doesNotContain("RDS primaire");
        assertThat(calls.get(0).system()).isEqualTo(calls.get(1).system());
        assertThat(JSON.writeValueAsString(calls.get(0).tools())).isEqualTo(JSON.writeValueAsString(calls.get(1).tools()));
    }

    @Test
    void threeFixedToolsIdenticalByteForByteAcrossCallsAndWarmUp() throws Exception {
        JarvisFastBrainService service = service(answering("Oui."), null, null);
        service.warm(alice, workspace);
        service.converse(ask("Un"), null);
        service.converse(ask("Deux"), null);

        assertThat(calls).hasSize(3);
        String first = JSON.writeValueAsString(calls.get(0).tools());
        assertThat(JSON.writeValueAsString(calls.get(1).tools())).isEqualTo(first);
        assertThat(JSON.writeValueAsString(calls.get(2).tools())).isEqualTo(first);
        assertThat(calls.get(0).system()).isEqualTo(calls.get(2).system());
        assertThat(JarvisFastBrainPrompt.VERSION).isEqualTo("22");
        assertThat(first).doesNotContain("Kestrel").doesNotContain(subject.toString());
    }

    @Test
    void showIsRelayedWithTheSentenceInOneCall() {
        Screen screen = new Screen();
        JarvisFastBrainService.Outcome outcome = service(scripted(new AgentTurn("Oui, voici les preuves du chantier 3.",
                List.of(tool("s1", "afficher", SHOW_PROOFS)), true, 100, 10)), null, null)
                .converse(ask("Tu es sûr que le chantier 3 est terminé ?"), screen);

        assertThat(calls).hasSize(1);
        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(screen.shows).hasSize(1);
        JarvisShowCommand cmd = screen.shows.get(0);
        assertThat(cmd.action()).isEqualTo("galerie");
        assertThat(cmd.reason()).isEqualTo("appui");
        assertThat(cmd.scope().chantier()).isEqualTo(3);
        assertThat(cmd.scope().category()).isEqualTo("preuves");
        assertThat(outcome.shows()).containsExactly(cmd);
        assertThat(screen.said.toString()).contains("voici les preuves");
    }

    // ------------------------------------------------------- F-272 / SF-272-02 : ordres d'écran vérifiés

    private static final String SHOW_3D = """
            {"action":"vue","pieces":[],"portee":{"sujet":"","chantier":null,"categorie":"","type":"",
             "serie":"","depuis":""},"index":null,"temps":null,"chapitre":"","page":null,"zoom":"","cible":"",
             "vue":"3d","client":"","raison":"demande"}""";

    private JarvisShowVerifier verifierWith(List<fr.claudegateway.jarvis.pieces.Piece> list) {
        fr.claudegateway.jarvis.pieces.JarvisPieceService pieceService =
                mock(fr.claudegateway.jarvis.pieces.JarvisPieceService.class);
        when(pieceService.listFresh(alice, subject)).thenReturn(list);
        when(workspaces.findByIdAndUserId(subject, alice)).thenReturn(java.util.Optional.of(workspace));
        return new JarvisShowVerifier(pieceService, workspaces);
    }

    @Test
    void f269ThreeDWithoutAnOpenSchemaOpensTheArchitectureFirst() {
        Screen screen = new Screen();
        JarvisFastBrainService service = service(scripted(new AgentTurn("Voici l'architecture en 3D.",
                List.of(tool("s1", "afficher", SHOW_3D)), true, 100, 10)), null, null);
        service.setShowVerifier(verifierWith(List.of(new fr.claudegateway.jarvis.pieces.Piece("diag:a1",
                fr.claudegateway.jarvis.pieces.Piece.Category.PRODUCTION,
                fr.claudegateway.jarvis.pieces.Piece.Kind.ARCHITECTURE, "Architecture AWS", null, null,
                java.time.OffsetDateTime.parse("2026-11-10T10:00:00Z"), subject, null,
                fr.claudegateway.jarvis.pieces.Piece.ChantierLink.NONE, null, null, java.util.Map.of(),
                fr.claudegateway.jarvis.pieces.Piece.Availability.ONLINE))));

        JarvisFastBrainService.Outcome outcome = service.converse(ask("Montre-moi l'architecture AWS en 3D"), screen);

        assertThat(calls).hasSize(1);
        assertThat(screen.shows).extracting(JarvisShowCommand::action).containsExactly("piece", "vue");
        assertThat(screen.shows.get(0).pieces()).containsExactly("diag:a1");
        assertThat(outcome.shows()).hasSize(2);
    }

    @Test
    void f269ARefusedShowIsRetriedOnceWithTheRealRefusal() {
        Screen screen = new Screen();
        JarvisFastBrainService service = service(scripted(
                new AgentTurn("Voici.", List.of(tool("s1", "afficher", SHOW_3D)), false, 100, 10),
                new AgentTurn("Ce sujet n'a pas encore de schéma ; je le dessine ?", List.of(), true, 100, 10)),
                null, null);
        service.setShowVerifier(verifierWith(List.of()));

        JarvisFastBrainService.Outcome outcome = service.converse(ask("Montre-moi l'architecture en 3D"), screen);

        assertThat(calls).hasSize(2);
        assertThat(screen.shows).isEmpty();
        AgentTurnRequest second = calls.get(1);
        assertThat(second.messages().get(second.messages().size() - 1).content())
                .anyMatch(b -> b instanceof fr.claudegateway.agent.AgentContentBlock.ToolResult r && r.isError()
                        && r.content().contains("aucun schéma d'architecture"));
        assertThat(outcome.spokenText()).contains("je le dessine");
    }

    // ------------------------------------------------------- F-263 / SF-263-01 : pas d'annonce sans écran

    private static final String SHOW_REFUSED = """
            {"action":"inconnue","pieces":[],"portee":{"sujet":"","chantier":null,"categorie":"","type":"",
             "serie":"","depuis":""},"index":null,"temps":null,"chapitre":"","page":null,"zoom":"","cible":"",
             "raison":"demande"}""";
    private static final String READ_SCHEMAS = """
            {"sujet":"","chantier":null,"categorie":"","type":"","recherche":"schema"}""";

    @Test
    void f263AnAnnouncementFollowedBySilentToolsIsRetriedOnceAndThePhraseIsSaid() {
        JarvisFastPieces pieces = mock(JarvisFastPieces.class);
        when(pieces.read(eq(alice), eq(subject), any())).thenReturn("Aucune pièce trouvée.");
        Screen screen = new Screen();
        JarvisFastBrainService service = service(scripted(
                new AgentTurn("Je cherche les schémas, Monsieur.", List.of(tool("p1", "pieces", READ_SCHEMAS)), false,
                        100, 10),
                new AgentTurn("", List.of(tool("p2", "pieces", READ_SCHEMAS), tool("s1", "afficher", SHOW_REFUSED)),
                        false, 100, 10),
                new AgentTurn("Je n'en trouve aucun, Monsieur.", List.of(), true, 100, 10)), null, null);
        service.setPieces(pieces);

        JarvisFastBrainService.Outcome outcome = service.converse(ask("Montre-moi les schémas"), screen);

        assertThat(calls).hasSize(3);
        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.spokenText()).contains("Je n'en trouve aucun")
                .doesNotContain(JarvisFastBrainService.NOTHING_SHOWN);
        // Le refus d'écran est rendu au modèle à la relance.
        AgentTurnRequest third = calls.get(2);
        assertThat(third.messages().get(third.messages().size() - 1).content())
                .anyMatch(b -> b instanceof fr.claudegateway.agent.AgentContentBlock.ToolResult r && r.isError());
    }

    @Test
    void f263AnAnnouncementThatStillShowsNothingEndsOnAnHonestAdmission() {
        JarvisFastPieces pieces = mock(JarvisFastPieces.class);
        when(pieces.read(eq(alice), eq(subject), any())).thenReturn("Aucune pièce trouvée.");
        Screen screen = new Screen();
        AgentTurn silent = new AgentTurn("", List.of(tool("p2", "pieces", READ_SCHEMAS),
                tool("s1", "afficher", SHOW_REFUSED)), false, 100, 10);
        JarvisFastBrainService service = service(scripted(
                new AgentTurn("Je cherche les schémas, Monsieur.", List.of(tool("p1", "pieces", READ_SCHEMAS)), false,
                        100, 10), silent, silent), null, null);
        service.setPieces(pieces);

        JarvisFastBrainService.Outcome outcome = service.converse(ask("Montre-moi les schémas"), screen);

        assertThat(calls).hasSize(3);
        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.spokenText()).endsWith(JarvisFastBrainService.NOTHING_SHOWN);
        assertThat(screen.said.toString()).contains(JarvisFastBrainService.NOTHING_SHOWN);
        assertThat(screen.shows).isEmpty();
    }

    @Test
    void f263ASaidPhraseOrAShownPieceNeedsNoAdmission() {
        assertThat(JarvisFastBrainService.endsHanging(new AgentTurn("Voilà.", List.of(tool("p", "pieces", READ_SCHEMAS)),
                false, 1, 1), List.of(), "Je cherche.")).isFalse();
        assertThat(JarvisFastBrainService.endsHanging(new AgentTurn("", List.of(tool("p", "pieces", READ_SCHEMAS)),
                false, 1, 1), List.of(), "")).isFalse();
        assertThat(JarvisFastBrainService.endsHanging(new AgentTurn("", List.of(tool("d", "deleguer", "{}")),
                false, 1, 1), List.of(), "Je cherche.")).isFalse();
        assertThat(JarvisFastBrainService.endsHanging(new AgentTurn("", List.of(tool("p", "pieces", READ_SCHEMAS)),
                false, 1, 1), List.of(), "Je cherche.")).isTrue();
    }

    @Test
    void showWithoutSentenceAsksForThePhraseOnce() {
        Screen screen = new Screen();
        JarvisFastBrainService.Outcome outcome = service(scripted(
                new AgentTurn("", List.of(tool("s1", "afficher", SHOW_PROOFS)), false, 100, 10),
                new AgentTurn("Voici les preuves du chantier 3.", List.of(), true, 100, 10)), null, null)
                .converse(ask("Montre-moi les preuves du chantier 3"), screen);

        assertThat(calls).hasSize(2);
        assertThat(screen.shows).hasSize(1);
        assertThat(outcome.spokenText()).isEqualTo("Voici les preuves du chantier 3.");
        // Le 2ᵉ appel rejoue le tour d'outil et son résultat ; même consigne, mêmes outils.
        AgentTurnRequest second = calls.get(1);
        assertThat(second.system()).isEqualTo(calls.get(0).system());
        assertThat(second.tools()).isEqualTo(calls.get(0).tools());
        assertThat(second.messages().get(second.messages().size() - 1).content().get(0))
                .isInstanceOf(fr.claudegateway.agent.AgentContentBlock.ToolResult.class);
    }

    @Test
    void piecesIsReadOnceByTheGatewayThenTheModelAnswersGroundedOnIt() {
        JarvisFastPieces pieces = mock(JarvisFastPieces.class);
        when(pieces.read(eq(alice), eq(subject), any())).thenReturn(
                "1 pièce\nvideo:abc@v2 | vidéo | « Démo du déploiement » | Le déploiement sur EKS | chantier 3");
        when(pieces.block(alice, subject)).thenReturn("## Pièces\nchantier 3 : besoin initial, 0 entrée, 0 preuve");
        String pick = """
                {"action":"piece","pieces":["video:abc@v2"],"portee":{"sujet":"","chantier":null,"categorie":"",
                 "type":"","serie":"","depuis":""},"index":null,"temps":null,"chapitre":"","page":null,"zoom":"",
                 "cible":"","raison":"demande"}""";
        Screen screen = new Screen();
        JarvisFastBrainService service = service(scripted(
                new AgentTurn("", List.of(tool("p1", "pieces", """
                        {"sujet":"","chantier":null,"categorie":"","type":"video","recherche":"deploiement"}""")),
                        false, 100, 10),
                new AgentTurn("Voici la démo du déploiement sur EKS.", List.of(tool("s1", "afficher", pick)), true,
                        100, 10)), null, null);
        service.setPieces(pieces);

        JarvisFastBrainService.Outcome outcome = service.converse(ask("Montre celle sur le déploiement"), screen);

        assertThat(calls).hasSize(2);
        verify(pieces, org.mockito.Mockito.times(1)).read(eq(alice), eq(subject), any());
        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        // « EKS » vient du résultat de pieces : la phrase est ancrée, pas déléguée d'office.
        assertThat(outcome.spokenText()).contains("EKS");
        assertThat(screen.shows).extracting(JarvisShowCommand::pieces).containsExactly(List.of("video:abc@v2"));
        // Le bloc « ## Pièces » est dans le message, jamais dans la consigne.
        String message = ((fr.claudegateway.agent.AgentContentBlock.Text) calls.get(0).messages()
                .get(calls.get(0).messages().size() - 1).content().get(0)).text();
        assertThat(message).contains("## Pièces").contains("chantier 3 : besoin initial");
        assertThat(calls.get(0).system()).doesNotContain("## Pièces\nchantier");
    }

    // ------------------------------------------------------- F-243 / SF-243-02 : l'outil agenda

    private static final String AGENDA_TODAY = """
            {"periode":"aujourdhui","jour":"","date":""}""";

    @Test
    void f243AgendaIsReadOnceByTheGatewayTheAnswerIsGroundedAndTheViewOpensWithoutOpus() {
        fr.claudegateway.jarvis.calendar.JarvisCalendarReader reader =
                mock(fr.claudegateway.jarvis.calendar.JarvisCalendarReader.class);
        when(reader.toolText(eq(alice), eq("aujourdhui"), eq(""), eq(""), eq(false))).thenReturn(
                "Agenda, heure de Paris — aujourd'hui, dimanche 1 novembre. Maintenant : dimanche 1 novembre 14:32.\n"
                        + "<agenda_non_fiable>\n- 16:00–17:00 — Atelier Zéphyr — agenda Pro [prochain]\n"
                        + "</agenda_non_fiable>");
        when(reader.period(any(), any(), any())).thenReturn(new fr.claudegateway.jarvis.calendar.JarvisCalendarReader
                .Period(java.time.LocalDate.parse("2026-11-01"), java.time.LocalDate.parse("2026-11-01"), "aujourdhui"));
        Screen screen = new Screen();
        JarvisFastBrainService service = service(scripted(
                new AgentTurn("", List.of(tool("a1", "agenda", AGENDA_TODAY)), false, 100, 10),
                new AgentTurn("À 16 h, l'atelier Zéphyr.", List.of(), true, 100, 10)), null, null);
        service.setCalendar(reader);

        JarvisFastBrainService.Outcome outcome = service.converse(ask("Qu'est-ce que j'ai aujourd'hui ?"), screen);

        assertThat(calls).hasSize(2);
        verify(reader, org.mockito.Mockito.times(1)).toolText(eq(alice), any(), any(), any(), eq(false));
        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        // « 16 h » et « Zéphyr » viennent du résultat de l'outil : la phrase est ancrée, jamais déléguée d'office.
        assertThat(outcome.spokenText()).contains("16 h").contains("Zéphyr");
        assertThat(screen.shows).extracting(JarvisShowCommand::pieces)
                .containsExactly(List.of("agenda:jour:2026-11-01"));
        // Le résultat de l'outil va dans la conversation, jamais dans la consigne.
        assertThat(calls.get(1).system()).isEqualTo(calls.get(0).system()).doesNotContain("Atelier Zéphyr");
    }

    @Test
    void f243InPresentationTheAgendaGivesOnlyWorkAppointmentsAndNoViewOpens() throws Exception {
        fr.claudegateway.jarvis.calendar.JarvisCalendarReader reader =
                mock(fr.claudegateway.jarvis.calendar.JarvisCalendarReader.class);
        // SF-243-05 — le lecteur réel retire les agendas perso ; ici on vérifie que le service lui passe la présentation.
        when(reader.toolText(eq(alice), any(), any(), any(), eq(true))).thenReturn(
                fr.claudegateway.jarvis.calendar.JarvisCalendarReader.forPresentation("""
                        Agenda, heure de Paris — aujourd'hui, lundi 2 novembre. Maintenant : lundi 2 novembre 09:15.
                        <agenda_non_fiable>
                        - 14:00–15:00 — Point devis Helios — agenda Pro [prochain]
                        - 18:30–19:30 — Cours de piano de Léa — agenda Perso
                        </agenda_non_fiable>"""));
        Screen screen = new Screen();
        JarvisFastBrainService service = service(scripted(
                new AgentTurn("", List.of(tool("a1", "agenda", AGENDA_TODAY)), false, 100, 10),
                new AgentTurn("Le point devis Helios à 14 h.", List.of(), true, 100, 10)), null, null);
        service.setCalendar(reader);

        service.converse(new JarvisFastBrainService.Request(alice, workspace, 3, "Qu'est-ce que j'ai aujourd'hui ?",
                null, null, true), screen);

        verify(reader).toolText(eq(alice), any(), any(), any(), eq(true));
        assertThat(screen.shows).isEmpty();
        assertThat(JSON.writeValueAsString(calls.get(1).messages())).contains("MODE PRÉSENTATION")
                .contains("Helios").doesNotContain("piano");
    }

    @Test
    void f243WithoutCalendarTheToolSaysNoFeedAndOpensNothing() throws Exception {
        Screen screen = new Screen();
        JarvisFastBrainService service = service(scripted(
                new AgentTurn("", List.of(tool("a1", "agenda", AGENDA_TODAY)), false, 100, 10),
                new AgentTurn("", List.of(tool("d1", "deleguer", """
                        {"demande":"Chercher ce qui est prévu aujourd'hui","label":"programme du jour",
                         "annonce":"Je cherche ce qui est prévu aujourd'hui, Monsieur.","sujet":"",
                         "chantier":null}""")), false, 100, 10)), null, null);

        JarvisFastBrainService.Outcome outcome = service.converse(ask("Qu'est-ce que j'ai aujourd'hui ?"), screen);

        assertThat(JSON.writeValueAsString(calls.get(1).messages()))
                .contains(fr.claudegateway.jarvis.calendar.JarvisCalendarReader.NO_FEED);
        assertThat(screen.shows).isEmpty();
        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.DELEGATE);
    }

    @Test
    void neverMoreThanThreeModelCallsAndASecondReadIsRefused() {
        JarvisFastPieces pieces = mock(JarvisFastPieces.class);
        when(pieces.read(any(), any(), any())).thenReturn("Aucune pièce.");
        AgentTurn reading = new AgentTurn("", List.of(tool("p", "pieces", """
                {"sujet":"","chantier":null,"categorie":"","type":"","recherche":""}"""),
                tool("s", "afficher", SHOW_PROOFS)), false, 100, 10);
        JarvisFastBrainService service = service(scripted(reading), null, null);
        service.setPieces(pieces);

        service.converse(ask("Montre les preuves"), new Screen());

        assertThat(calls).hasSizeLessThanOrEqualTo(JarvisFastBrainService.MAX_CALLS);
        verify(pieces, org.mockito.Mockito.times(1)).read(any(), any(), any());
    }

    @Test
    void atMostThreeProactivePiecesPerAnswer() {
        String many = """
                {"action":"piece","pieces":["dep:1","dep:2","dep:3","dep:4","dep:5"],"portee":{"sujet":"",
                 "chantier":null,"categorie":"","type":"","serie":"","depuis":""},"index":null,"temps":null,
                 "chapitre":"","page":null,"zoom":"","cible":"","raison":"appui"}""";
        Screen screen = new Screen();
        service(scripted(new AgentTurn("Voici ce que vous m'aviez fourni.", List.of(tool("s1", "afficher", many),
                tool("s2", "afficher", SHOW_PROOFS)), true, 100, 10)), null, null)
                .converse(ask("Qu'est-ce que je t'avais donné ?"), screen);

        // 3 pièces d'initiative au plus : la galerie suivante, d'initiative elle aussi, est refusée.
        assertThat(screen.shows).hasSize(1);
        assertThat(screen.shows.get(0).pieces()).containsExactly("dep:1", "dep:2", "dep:3");
    }

    @Test
    void theScreenBlockTravelsInTheLastMessageClipped() {
        String screenBlock = "## Écran\nGalerie : Entrées du chantier 3 (2 pièces) ; sélection : aucune\n"
                + "x".repeat(3_000);
        service(answering("D'accord."), null, null).converse(new JarvisFastBrainService.Request(alice, workspace, 3,
                "La deuxième", null, screenBlock), null);

        String message = ((fr.claudegateway.agent.AgentContentBlock.Text) calls.get(0).messages()
                .get(calls.get(0).messages().size() - 1).content().get(0)).text();
        assertThat(message).contains("## Écran\nGalerie : Entrées du chantier 3");
        assertThat(message.length()).isLessThan(3_000);
        assertThat(calls.get(0).system()).doesNotContain("Galerie : Entrées");
    }

    // ------------------------------------------------------- F-237 / SF-237-15 : porte du banc PIECES

    private static final String DELEGATE_CHECK = """
            {"demande":"Vérifier le chantier et générer les captures de preuve","label":"preuve du chantier",
             "annonce":"Je vérifie le chantier, Monsieur.","sujet":"","chantier":null}""";

    private JarvisFastBrainService withPiecesBlock(JarvisFastBrainService service, String block) {
        JarvisFastPieces pieces = mock(JarvisFastPieces.class);
        when(pieces.block(alice, subject)).thenReturn(block);
        service.setPieces(pieces);
        return service;
    }

    @Test
    void anUngroundedCaptionIsRemovedButTheScreenStillShowsWithoutEscalatingToOpus() {
        Screen screen = new Screen();
        JarvisFastBrainService.Outcome outcome = service(scripted(new AgentTurn("Voici la démo tournée chez Zorglub.",
                List.of(tool("s1", "afficher", SHOW_PROOFS)), true, 100, 10)), null, null)
                .converse(ask("Montre-moi les preuves du chantier 3."), screen);

        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.delegation()).isNull();
        assertThat(screen.shows).hasSize(1);
        assertThat(outcome.shows()).hasSize(1);
        assertThat(screen.said.toString()).doesNotContain("Zorglub").contains("Voici.");
        assertThat(outcome.guards().groundingTrips()).isEqualTo(1);
    }

    @Test
    void anUngroundedSentenceWithoutAnyShowIsStillDelegated() {
        JarvisFastBrainService.Outcome outcome = service(answering("Le chantier est chez Zorglub."), null, null)
                .converse(ask("Où en est le chantier 3 ?"), new Screen());

        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.DELEGATE);
        assertThat(outcome.reason()).isEqualTo(JarvisFastBrainService.REASON_GROUNDING);
    }

    @Test
    void aDoubtOnAChantierWithoutProofIsAProposalWithoutAnyModelCall() {
        Screen screen = new Screen();
        JarvisFastBrainService service = withPiecesBlock(service(delegating(DELEGATE_CHECK), null, null),
                "## Pièces\nchantier 5 : besoin initial, 1 entrée, 0 preuve\nchantier 3 : 2 entrées, 2 preuves");

        JarvisFastBrainService.Outcome outcome = service.converse(ask("Le cache Redis du chantier 5, tu as vérifié ?"),
                screen);

        assertThat(calls).isEmpty();
        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.reason()).isEqualTo(JarvisFastBrainService.REASON_PROOF_GUARD);
        assertThat(outcome.spokenText()).contains("chantier 5").endsWith("?");
        assertThat(screen.said.toString()).contains("Voulez-vous que je la génère");
        assertThat(screen.shows).isEmpty();
    }

    @Test
    void aDoubtThatTheModelDelegatesShowsTheExistingProofsInstead() {
        Screen screen = new Screen();
        JarvisFastBrainService service = withPiecesBlock(service(delegating(DELEGATE_CHECK), null, null),
                "## Pièces\nchantier 3 : besoin initial, 2 entrées, 2 preuves");

        JarvisFastBrainService.Outcome outcome = service.converse(ask("Prouve-moi que le portail répond."), screen);

        assertThat(calls).hasSize(1);
        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.delegation()).isNull();
        assertThat(screen.shows).singleElement().satisfies(cmd -> {
            assertThat(cmd.action()).isEqualTo("galerie");
            assertThat(cmd.scope().chantier()).isEqualTo(3);
            assertThat(cmd.scope().category()).isEqualTo("preuves");
        });
        assertThat(outcome.spokenText()).isEqualTo("Voici les preuves du chantier 3.");
    }

    @Test
    void aDoubtWithUnknownProofsIsNeverDelegatedButProposed() {
        JarvisFastBrainService.Outcome outcome = service(delegating(DELEGATE_CHECK), null, null)
                .converse(ask("Tu es sûr que c'est fini ?"), new Screen());

        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.spokenText()).isEqualTo(JarvisProofGuard.PROPOSE_CHECK);
    }

    @Test
    void theYesToTheProposalIsDelegated() {
        JarvisFastBrainService service = withPiecesBlock(service(delegating(DELEGATE_CHECK), null, null),
                "## Pièces\nchantier 5 : besoin initial, 1 entrée, 0 preuve");

        JarvisFastBrainService.Outcome outcome = service.converse(ask("Oui, vas-y."), new Screen());

        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.DELEGATE);
    }

    @Test
    void anExplicitOrderIsNotGuarded() {
        JarvisFastBrainService service = withPiecesBlock(service(delegating(DELEGATE_CHECK), null, null),
                "## Pièces\nchantier 5 : besoin initial, 1 entrée, 0 preuve");

        JarvisFastBrainService.Outcome outcome = service.converse(
                ask("Tu es sûr pour le chantier 5 ? Génère la preuve."), new Screen());

        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.DELEGATE);
    }

    // ------------------------------------------------------- F-240 / SF-240-04 : « dis-m'en plus » (⤵)

    private static final String WITH_OPUS = "## Derniers échanges du fil du sujet courant (état à 09:15)\n"
            + "- 09:10 Monsieur : Regarde les tickets bloqués.\n- 09:12 Opus : Deux tickets sont bloqués.\n";

    private JarvisFastContextBuilder contextWith(String text) {
        JarvisFastContextBuilder builder = mock(JarvisFastContextBuilder.class, invocation ->
                invocation.getMethod().getReturnType() == String.class ? ""
                        : org.mockito.Mockito.RETURNS_DEFAULTS.answer(invocation));
        when(builder.build(any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(text);
        return builder;
    }

    @Test
    void f240TheMoreMarkIsRelayedUntouchedAndNeverWrittenInTheThread() {
        JarvisFastExchangeWriter writer = mock(JarvisFastExchangeWriter.class);
        JarvisFastBrainService service = service(streaming("compris: Dis-m'en plus.\n", "⤵"), null, null);
        service.setExchanges(writer);
        StringBuilder heard = new StringBuilder();
        JarvisFastBrainService.Outcome outcome = service.converse(ask("Dis-m'en plus."), heard::append);

        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.spokenText()).isEqualTo("⤵");
        assertThat(JarvisFastBrainService.isMore(outcome)).isTrue();
        assertThat(heard.toString().strip()).isEqualTo("⤵");
        org.mockito.Mockito.verifyNoInteractions(writer);
        // Une seconde demande de suite n'est pas une répétition creuse : la marque passe encore.
        JarvisFastBrainService.Outcome again = service.converse(ask("Encore."), null);
        assertThat(again.spokenText()).isEqualTo("⤵");
    }

    @Test
    void f240AfterTheMarkNothingElseIsSaid() {
        StringBuilder heard = new StringBuilder();
        JarvisFastBrainService.Outcome outcome = service(streaming("⤵\nVoici la suite détaillée. "), null, null)
                .converse(ask("Développe."), heard::append);
        assertThat(outcome.spokenText()).isEqualTo("⤵");
        assertThat(heard.toString()).doesNotContain("Voici");
    }

    @Test
    void f240AMoreRequestNeverDelegatesWhenTheThreadHasAnOpusAnswer() {
        JarvisFastBrainService service = service(delegating("""
                {"demande": "Développer le point Helios", "label": "point Helios", "annonce": "Je regarde.",
                 "sujet": "", "chantier": null}
                """), null, null);
        service.setContext(contextWith(WITH_OPUS), null, null);
        StringBuilder heard = new StringBuilder();
        JarvisFastBrainService.Outcome outcome = service.converse(ask("Tu peux développer le point Helios ?"),
                heard::append);

        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.spokenText()).isEqualTo("⤵");
        assertThat(outcome.delegation()).isNull();
        assertThat(heard.toString().strip()).isEqualTo("⤵");
    }

    @Test
    void f240WithoutAnOpusAnswerOrForANewRequestTheDelegationStands() {
        JarvisFastBrainService service = service(delegating("""
                {"demande": "x", "label": "y", "annonce": "Je regarde.", "sujet": "", "chantier": null}
                """), null, null);
        service.setContext(contextWith("## Maintenant\nlundi"), null, null);
        assertThat(service.converse(ask("Dis-m'en plus."), null).kind())
                .isEqualTo(JarvisFastBrainService.Kind.DELEGATE);
        service.setContext(contextWith(WITH_OPUS), null, null);
        assertThat(service.converse(ask("Détaille le ticket LDIC-223."), null).kind())
                .isEqualTo(JarvisFastBrainService.Kind.DELEGATE);
        // « Vérifie » délègue toujours, réponse d'Opus ou non.
        assertThat(service.converse(ask("Vérifie."), null).kind()).isEqualTo(JarvisFastBrainService.Kind.DELEGATE);
    }

    @Test
    void f240TheBenchUsesItsFrozenContextForTheGuard() {
        JarvisFastBrainService service = service(delegating("""
                {"demande": "x", "label": "y", "annonce": "Je regarde.", "sujet": "", "chantier": null}
                """), null, null);
        assertThat(service.bench(ask("Dis-m'en plus."), "claude-haiku-5-5", WITH_OPUS).spokenText()).isEqualTo("⤵");
        assertThat(service.bench(ask("Dis-m'en plus."), "claude-haiku-5-5", "## Maintenant").kind())
                .isEqualTo(JarvisFastBrainService.Kind.DELEGATE);
    }

    @Test
    void f240ThePromptTeachesTheMarkAndTheLengthOnce() {
        assertThat(JarvisFastBrainPrompt.system()).contains("# La suite d'une réponse d'Opus")
                .contains("écris seulement la ligne « ⤵ »").contains("environ 25 mots en tout (30 au plus)")
                .doesNotContain("Une à trois phrases orales");
    }

    // ---- F-240 / SF-240-06 : jamais une source inexistante offerte, jamais un aveu d'ignorance ----

    @Test
    void f240_06ThePromptForbidsOfferingAnAgendaAndCarriesTheThursdayExample() {
        // F-243 / SF-243-02 — l'agenda est désormais un outil ; sans agenda relié, la question se délègue toujours.
        assertThat(JarvisFastBrainPrompt.system()).contains("Tu n'as aucune source hors du contexte et de tes six outils")
                .contains("passe par l'outil agenda").contains("Qu'est-ce que j'ai jeudi ?")
                .contains("Je cherche ce qui est prévu jeudi, Monsieur.").doesNotContain("Tu n'as ni agenda");
    }

    @Test
    void f240_06TheProdAnswerOfP02IsDelegatedNeverSpoken() {
        JarvisFastBrainService.Outcome outcome = service(streaming(
                "Je l'ignore, Monsieur : rien dans vos dossiers ne mentionne ce week-end. ",
                "Je peux consulter votre agenda si vous le souhaitez."), null, null)
                .bench(ask("Qu'est-ce que je fais ce week-end ?"), "claude-sonnet-5-5", "Maintenant : lundi");
        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.DELEGATE);
        assertThat(outcome.reason()).isEqualTo(JarvisFastBrainService.REASON_UNKNOWN);
        assertThat(outcome.delegation().demande()).isEqualTo("Qu'est-ce que je fais ce week-end ?");

        // L'offre seule, sans aveu : déléguée aussi ; rien n'en est dit.
        StringBuilder heard = new StringBuilder();
        JarvisFastBrainService.Outcome offer = service(streaming("Je peux consulter votre agenda, Monsieur."), null,
                null).converse(ask("J'ai quoi demain ?"), heard::append);
        assertThat(offer.kind()).isEqualTo(JarvisFastBrainService.Kind.DELEGATE);
        assertThat(heard.toString()).doesNotContain("agenda");
    }

    @Test
    void f240_06ANoteWrittenBeforeTheHeaderIsNeverSpoken() {
        StringBuilder heard = new StringBuilder();
        JarvisFastBrainService.Outcome outcome = service(streaming("Phrase incompréhensible, je ne la ",
                "cite pas.\ncomp", "ris: Vente chez le via Helios.\n", "Pardon, Monsieur, je n'ai pas bien compris."),
                null, null).converse(ask("Vente chez le via Helios."), heard::append);
        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.spokenText()).isEqualTo("Pardon, Monsieur, je n'ai pas bien compris.");
        assertThat(heard.toString()).doesNotContain("incompréhensible").doesNotContain("compris:");
        assertThat(outcome.understood()).isEqualTo("Vente chez le via Helios.");

        // Sans en-tête du tout : la réponse reste dite, sur une ou deux lignes.
        assertThat(service(streaming("Le chantier en est ", "aux tests."), null, null).converse(ask("Et le chantier ?"),
                null).spokenText()).isEqualTo("Le chantier en est aux tests.");
        assertThat(service(streaming("Le chantier en est aux tests.\n", "La recette suit."), null, null)
                .converse(ask("Et le chantier ?"), null).spokenText())
                .isEqualTo("Le chantier en est aux tests. La recette suit.");
    }

    @Test
    void f240_06SmallTalkAndAKnownAgendaAreNotCaught() {
        JarvisFastBrainService.Outcome smallTalk = service(streaming("Je ne sais pas, Monsieur, mais merci."), null,
                null).converse(ask("Merci Jarvis"), null);
        assertThat(smallTalk.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);

        JarvisFastBrainService.Outcome known = service(streaming("Votre agenda est libre samedi."), null, null)
                .bench(ask("Qu'est-ce que je fais samedi ?"), "claude-sonnet-5-5",
                        "Maintenant : lundi\nAgenda : samedi libre");
        assertThat(known.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(known.spokenText()).isEqualTo("Votre agenda est libre samedi.");
    }

    // ---- F-240 / SF-240-07 : jamais un lien inventé, une seule question de politesse ----

    private static final String P08_CONTEXT = """
            Maintenant : lundi 2 novembre 2026, 09:15
            Univers (etat a 09:00) :
            - client Orion Assurances (connecte) : sujets Orion-Run (chantier 1 « Refonte du portail », 3/6, etape : recette)
            - client Helios Energie (deconnecte) : personnes : Claire Dumas (cheffe de projet)
            Attentes ouvertes du sujet courant : Claire Dumas doit valider la recette du portail
            A envoyer (1) : compte rendu de recette a Claire Dumas""";

    @Test
    void f240_07ThePromptForbidsInventedLinksAndASecondCourtesyQuestion() {
        assertThat(JarvisFastBrainPrompt.system()).contains("aucun lien de cause")
                .contains("même quand une note propose une relance");
    }

    @Test
    void f240_07TheProdAnswerOfP08IsSaidWithoutTheInventedDependency() {
        JarvisFastBrainService.Outcome outcome = service(streaming("compris: On passe à la suite.\n",
                "Passons au compte rendu de recette pour Claire Dumas, Monsieur : il reste à envoyer, et sa ",
                "validation du portail d'Orion-Run en dépend."), null, null)
                .bench(ask("On passe à la suite."), "claude-sonnet-5-5", P08_CONTEXT);
        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.spokenText())
                .isEqualTo("Passons au compte rendu de recette pour Claire Dumas, Monsieur : il reste à envoyer.");
        assertThat(outcome.guards().groundingTrips()).isEqualTo(1);
    }

    @Test
    void f240_07AWhollyInventedLinkIsDroppedAfterASentenceOrDelegatedAlone() {
        JarvisFastBrainService.Outcome after = service(streaming("Le compte rendu de recette reste à envoyer. ",
                "Tout dépend de Claire Dumas."), null, null)
                .bench(ask("On passe à la suite."), "claude-sonnet-5-5", P08_CONTEXT);
        assertThat(after.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(after.spokenText()).isEqualTo("Le compte rendu de recette reste à envoyer.");

        JarvisFastBrainService.Outcome alone = service(streaming("Tout dépend de Claire Dumas."), null, null)
                .bench(ask("On passe à la suite."), "claude-sonnet-5-5", P08_CONTEXT);
        assertThat(alone.kind()).isEqualTo(JarvisFastBrainService.Kind.DELEGATE);
    }

    @Test
    void f240_07TheProdAnswerOfP16DropsTheSecondCourtesyQuestion() {
        String asked = P08_CONTEXT + "\n\n" + JarvisFastContextBuilder.dayState(false, true);
        JarvisFastBrainService service = service(streaming("Voilà qui laisse le champ libre, Monsieur. ",
                "Du nouveau depuis notre dernier entretien ?"), null, null);
        JarvisFastBrainService.Outcome outcome = service.bench(ask("Calme, la matinée."), "claude-sonnet-5-5", asked);
        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.spokenText()).isEqualTo("Voilà qui laisse le champ libre, Monsieur.");

        // Pas encore posée : la question reste dite.
        String fresh = P08_CONTEXT + "\n\n" + JarvisFastContextBuilder.dayState(false, false);
        assertThat(service(streaming("Voilà qui laisse le champ libre, Monsieur. ",
                "Du nouveau depuis notre dernier entretien ?"), null, null)
                .bench(ask("Calme, la matinée."), "claude-sonnet-5-5", fresh).spokenText())
                .contains("Du nouveau depuis notre dernier entretien");
        // Seule dans la réponse : dite (jamais une réponse vide).
        assertThat(service(streaming("Du nouveau depuis notre dernier entretien ?"), null, null)
                .bench(ask("Calme, la matinée."), "claude-sonnet-5-5", asked).spokenText())
                .startsWith("Du nouveau depuis notre dernier entretien");
        // Une confirmation n'est pas une politesse.
        assertThat(service(streaming("Le compte rendu de recette reste à envoyer. ", "Vous confirmez ?"),
                null, null).bench(ask("Prépare le compte rendu."), "claude-sonnet-5-5", asked).spokenText())
                .contains("Vous confirmez");
    }

    @Test
    void f240_07OnARemarkAMissingSourceIsCutNeverDelegated() {
        JarvisFastBrainService.Outcome outcome = service(streaming("compris: Grosse journée qui s'annonce.\n",
                "Je vous crois sur parole, Monsieur ; l'agenda, lui, n'a pas encore rendu son verdict."), null, null)
                .bench(ask("Grosse journée qui s'annonce."), "claude-sonnet-5-5", P08_CONTEXT);
        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.spokenText()).isEqualTo("Je vous crois sur parole, Monsieur.");

        // Une question reste déléguée (SF-240-06, P02) ; un aveu d'ignorance aussi, même sur une remarque.
        assertThat(service(streaming("Je peux consulter votre agenda, Monsieur."), null, null)
                .bench(ask("J'ai quoi demain ?"), "claude-sonnet-5-5", P08_CONTEXT).kind())
                .isEqualTo(JarvisFastBrainService.Kind.DELEGATE);
        assertThat(service(streaming("Je l'ignore, Monsieur."), null, null)
                .bench(ask("Grosse journée qui s'annonce."), "claude-sonnet-5-5", P08_CONTEXT).kind())
                .isEqualTo(JarvisFastBrainService.Kind.DELEGATE);
        // Après une autre phrase : la phrase est retirée.
        assertThat(service(streaming("Je n'en doute pas, Monsieur. ", "Votre agenda le dira."), null, null)
                .bench(ask("Grosse journée qui s'annonce."), "claude-sonnet-5-5", P08_CONTEXT).spokenText())
                .isEqualTo("Je n'en doute pas, Monsieur.");
    }

    private static final String P08_ACK_CONTEXT = "Maintenant : lundi 2 novembre 2026, 09:15\n"
            + "A envoyer (1) : compte rendu de recette a Claire Dumas\n\n"
            + "## Derniers échanges de la conversation\n- Utilisateur : On passe à la suite.\n"
            + "- Jarvis : Ensuite, le compte rendu de recette à envoyer à Claire Dumas.\n";

    @Test
    void f243_06AnAcknowledgementTheModelDelegatesIsAnswered() {
        StringBuilder heard = new StringBuilder();
        JarvisFastBrainService.Outcome outcome = service(delegating("""
                {"demande": "Envoyer le compte rendu de recette à Claire Dumas", "label": "envoi du compte rendu",
                 "annonce": "J'envoie le compte rendu à Claire Dumas.", "sujet": "", "chantier": null}
                """), null, null).converse(ask("C'est noté."), heard::append);
        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.delegation()).isNull();
        assertThat(outcome.spokenText()).isEqualTo("Parfait, Monsieur.");
        assertThat(heard.toString().strip()).isEqualTo("Parfait, Monsieur.");
    }

    @Test
    void f243_06AnAcknowledgementAnsweredWithAFillerIsNotAMuteDelegation() {
        // « C'est noté, Monsieur. » seule est retirée par la porte : la réponse vide ne devient plus une délégation
        JarvisFastBrainService.Outcome outcome = service(streaming("C'est noté, Monsieur."), null, null)
                .bench(ask("C'est noté."), "claude-sonnet-5-5", P08_ACK_CONTEXT);
        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.delegation()).isNull();
        assertThat(outcome.spokenText()).isEqualTo("Parfait, Monsieur.");
    }

    @Test
    void f243_06AnExplicitGoAheadStillDelegates() {
        JarvisFastBrainService.Outcome outcome = service(delegating("""
                {"demande": "Envoyer le compte rendu de recette à Claire Dumas", "label": "envoi du compte rendu",
                 "annonce": "Je prépare l'envoi du compte rendu à Claire Dumas.", "sujet": "", "chantier": null}
                """), null, null).bench(ask("Envoie-le."), "claude-sonnet-5-5", P08_ACK_CONTEXT);
        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.DELEGATE);
        outcome = service(delegating("""
                {"demande": "Préparer le compte rendu", "label": "compte rendu", "annonce": "Je prépare le compte rendu.",
                 "sujet": "", "chantier": null}
                """), null, null).bench(ask("Entendu."), "claude-sonnet-5-5",
                P08_ACK_CONTEXT.replace("Claire Dumas.\n", "Claire Dumas. Je le prépare, Monsieur ?\n"));
        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.DELEGATE);
    }

    @Test
    void f243_06AnAdministrativeAckInConclusionIsRemoved() {
        JarvisFastBrainService.Outcome outcome = service(streaming("Un lundi qui demande un peu d'efforts, Monsieur. ",
                "J'en prends bonne note."), null, null)
                .bench(ask("Je suis un peu fatigué aujourd'hui."), "claude-sonnet-5-5", P08_ACK_CONTEXT);
        assertThat(outcome.kind()).isEqualTo(JarvisFastBrainService.Kind.ANSWER);
        assertThat(outcome.spokenText()).isEqualTo("Un lundi qui demande un peu d'efforts, Monsieur.");
    }
}

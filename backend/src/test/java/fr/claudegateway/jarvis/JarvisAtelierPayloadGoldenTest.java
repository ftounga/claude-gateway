package fr.claudegateway.jarvis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.mockito.invocation.Invocation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import fr.claudegateway.agent.AgentTool;
import fr.claudegateway.agent.AgentTurn;
import fr.claudegateway.agent.AgentTurnRequest;
import fr.claudegateway.agent.AiAgentProvider;
import fr.claudegateway.agent.StubAiAgentProvider;
import fr.claudegateway.atelier.AtelierChatService;
import fr.claudegateway.atelier.deposit.AtelierDepositedFile;
import fr.claudegateway.atelier.deposit.AtelierDepositedFileRepository;
import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.AtelierProgressListener;
import fr.claudegateway.atelier.AtelierProperties;
import fr.claudegateway.atelier.ComplementFollowUp;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.atelier.WorkspaceSource;
import fr.claudegateway.atelier.deposit.DepositConsumptionService;
import fr.claudegateway.byok.ByokKeyService;
import fr.claudegateway.jarvis.budget.JarvisBudgetException;
import fr.claudegateway.jarvis.budget.JarvisBudgetService;
import fr.claudegateway.jarvis.calendar.JarvisCalendarActionService;
import fr.claudegateway.jarvis.calendar.JarvisCalendarToolCatalog;
import fr.claudegateway.jarvis.fastbrain.JarvisDelegationRegistry;
import fr.claudegateway.jarvis.fastbrain.JarvisFastContextBuilder;
import fr.claudegateway.jarvis.mail.JarvisMailActionService;
import fr.claudegateway.jarvis.mail.JarvisMailToolCatalog;
import fr.claudegateway.jarvis.notices.JarvisNoticeService;
import fr.claudegateway.jarvis.portrait.JarvisPortraitService;
import fr.claudegateway.jarvis.preferences.JarvisHumour;
import fr.claudegateway.jarvis.preferences.JarvisPreferenceService;
import fr.claudegateway.jarvis.preferences.JarvisSobriety;
import fr.claudegateway.jarvis.state.JarvisStateNote;
import fr.claudegateway.jarvis.state.extract.StateExtractEnqueuer;
import fr.claudegateway.jarvis.thread.JarvisLinkService;
import fr.claudegateway.quota.QuotaService;

/**
 * F-288 / SF-288-03 — <b>ce qui part chez le fournisseur ne change pas d'un octet</b> quand {@code AtelierChatService}
 * cesse de citer Jarvis et passe par un port.
 *
 * <p>Chaque scénario joue un tour représentatif (texte, outils, pièces jointes, interjection, suite F-282, tour vocal,
 * délégation, fil Jarvis avec courrier et agenda, tour coupé, refus de budget) avec les collaborateurs Jarvis branchés
 * comme en production, puis sérialise <b>chaque</b> requête envoyée au fournisseur (modèle, consigne système, outils,
 * messages, raisonnement, contexte, mode, forme) et <b>chaque</b> appel reçu par les collaborateurs Jarvis. Le tout est
 * comparé à l'octet près aux fichiers de référence enregistrés AVANT l'inversion
 * ({@code src/test/resources/golden/sf-288-03/}). Seuls les UUID sont renumérotés (ordre d'apparition) et la date
 * du jour de la consigne système masquée.</p>
 *
 * <p>Réenregistrer (jamais pour « faire passer ») : {@code -Dgolden.record=true}.</p>
 */
class JarvisAtelierPayloadGoldenTest {

    private static final Path GOLDEN = Path.of("src/test/resources/golden/sf-288-03");
    private static final UUID USER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID WORKSPACE = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID DELEGATION = UUID.fromString("00000000-0000-4000-8000-0000000000d1");
    private static final UUID LINK = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
    private static final UUID DEPOSIT = UUID.fromString("00000000-0000-4000-8000-0000000000f1");
    /** 2026-12-07T09:15:00Z — l'horodatage des interjections (affiché en heure de Paris). */
    private static final long STEER_AT = 1_796_634_900_000L;

    // ------------------------------------------------------------------------------------------ scénarios

    @Test
    void texte() {
        Harness h = new Harness(false);
        h.provider.enqueueFinal("Bonjour.");
        h.service.chat(USER, WORKSPACE, "bonjour");
        h.check("texte");
    }

    @Test
    void outils() {
        Harness h = new Harness(false);
        lenient().when(h.workspaceService.readFile(any(), any(), any())).thenReturn("contenu du fichier");
        h.provider.enqueueToolCall("read_file", "path", "notes.txt");
        h.provider.enqueueFinal("Lu.");
        h.service.chat(USER, WORKSPACE, "lis notes.txt");
        h.check("outils");
    }

    @Test
    void piecesJointes() {
        Harness h = new Harness(false);
        AtelierDepositedFile designated = AtelierDepositedFile.builder().id(DEPOSIT).userId(USER)
                .workspaceId(WORKSPACE).path("entrees/capture.png").sizeBytes(2411L).build();
        lenient().when(h.deposits.findByUserIdAndWorkspaceIdAndIdInAndConsumedAtIsNullOrderByCreatedAtAsc(
                USER, WORKSPACE, List.of(DEPOSIT))).thenReturn(List.of(designated));
        lenient().when(h.deposits.findAllById(List.of(DEPOSIT))).thenReturn(List.of(designated));
        h.provider.enqueueFinal("Vu.");
        h.service.chat(USER, WORKSPACE, "décris l'image",
                fr.claudegateway.agent.AgentTurnMode.ACT, false, List.of(DEPOSIT));
        h.check("pieces-jointes");
    }

    @Test
    void interjection() {
        Harness h = new Harness(false);
        lenient().when(h.workspaceService.readFile(any(), any(), any())).thenReturn("contenu du fichier");
        h.provider.enqueueToolCall("read_file", "path", "a.txt");
        h.provider.enqueueFinal("Pris en compte.");
        AtomicInteger takes = new AtomicInteger();
        h.service.chatStreaming(USER, WORKSPACE, "analyse a.txt", new AtelierProgressListener() {
            @Override
            public void onAction(AtelierStepEvent step) {
            }

            @Override
            public void onText(String text) {
            }

            @Override
            public List<AtelierSteer> takeSteers() {
                return takes.incrementAndGet() == 2
                        ? List.of(new AtelierSteer("s1", "et regarde aussi b.txt", STEER_AT))
                        : List.of();
            }
        });
        h.check("interjection");
    }

    @Test
    void suiteF282() {
        Harness h = new Harness(false);
        h.provider.enqueueFinal("Suite.");
        h.service.chat(USER, WORKSPACE, ComplementFollowUp.forTransport("et la suite du fil", true));
        h.check("suite-f282");
    }

    @Test
    void tourVocal() {
        Harness h = new Harness(false);
        h.service.markPresentation(USER, WORKSPACE, null, false);
        h.service.markVoiceTurn(USER, WORKSPACE, null, "Je disais que le déploiement");
        h.provider.enqueueFinal("🎙 C'est noté, Monsieur.");
        h.service.chat(USER, WORKSPACE, "on a un incident en production");
        h.check("tour-vocal");
    }

    @Test
    void tourVocalPresentation() {
        Harness h = new Harness(false);
        h.service.markPresentation(USER, WORKSPACE, null, true);
        h.service.markVoiceTurn(USER, WORKSPACE, null);
        h.provider.enqueueFinal("🎙 Enchanté.");
        h.service.chat(USER, WORKSPACE, "présente-toi");
        h.check("tour-vocal-presentation");
    }

    @Test
    void delegation() {
        Harness h = new Harness(false);
        lenient().when(h.j.delegations.take(USER, WORKSPACE, null)).thenReturn(
                new JarvisDelegationRegistry.Reformulation(DELEGATION, "prépare le plan « LDIC-325 »", "Plan LDIC-325",
                        Instant.parse("2026-12-07T09:00:00Z"), LINK));
        lenient().when(h.workspaceService.readFile(any(), any(), any())).thenReturn("contenu");
        h.service.markVoiceTurn(USER, WORKSPACE, null);
        h.provider.enqueueToolCall("read_file", "path", "plan.md");
        h.provider.enqueueFinal("🎙 Le plan est prêt. Vous confirmez ?");
        h.service.chat(USER, WORKSPACE, "prépare le plan");
        h.check("delegation");
    }

    @Test
    void delegationDirecte() {
        Harness h = new Harness(false);
        lenient().when(h.j.delegations.takeDirect(USER, WORKSPACE, null)).thenReturn(
                new JarvisDelegationRegistry.Reformulation(DELEGATION, "", "Tour direct",
                        Instant.parse("2026-12-07T09:00:00Z"), null));
        h.service.markVoiceTurn(USER, WORKSPACE, null);
        h.provider.enqueueFinal("🎙 Fait.");
        h.service.chat(USER, WORKSPACE, "relance les tests");
        h.check("delegation-directe");
    }

    @Test
    void filJarvis() {
        Harness h = new Harness(true);
        AtelierMessage link = AtelierMessage.builder().workspaceId(WORKSPACE).userId(USER)
                .role(AtelierMessage.ROLE_LINK).content("{\"label\":\"Plan LDIC-325\",\"subject\":\"Client A\"}")
                .build();
        AtelierMessage previous = AtelierMessage.builder().workspaceId(WORKSPACE).userId(USER).role("USER")
                .content("bonjour Jarvis").build();
        AtelierMessage answer = AtelierMessage.builder().workspaceId(WORKSPACE).userId(USER).role("ASSISTANT")
                .content("🎙 Bonjour Monsieur.").build();
        h.history(List.of(previous, answer, link));
        h.provider.enqueueToolCall(JarvisMailToolCatalog.READ, "id", "42");
        h.provider.enqueueToolCall(JarvisCalendarToolCatalog.POSER, "titre", "Point");
        h.provider.enqueueFinal("🎙 Courrier lu, rendez-vous préparé. Vous confirmez ?");
        h.service.chat(USER, WORKSPACE, "lis mon dernier courrier et pose un point demain");
        h.check("fil-jarvis");
    }

    @Test
    void tourCoupe() {
        Harness h = new Harness(false);
        lenient().when(h.j.delegations.take(USER, WORKSPACE, null)).thenReturn(
                new JarvisDelegationRegistry.Reformulation(DELEGATION, "vérifie la prod", "Vérif prod",
                        Instant.parse("2026-12-07T09:00:00Z"), LINK));
        lenient().when(h.workspaceService.readFile(any(), any(), any())).thenReturn("contenu");
        h.service.markVoiceTurn(USER, WORKSPACE, null);
        h.provider.enqueueToolCall("read_file", "path", "a.txt");
        h.provider.failAtCall = 2;
        String outcome;
        try {
            h.service.chat(USER, WORKSPACE, "vérifie la prod");
            outcome = "aucune exception";
        } catch (RuntimeException e) {
            outcome = e.getClass().getName() + ": " + e.getMessage();
        }
        h.extra.add("issue : " + outcome);
        h.check("tour-coupe");
    }

    @Test
    void refusDeBudget() {
        Harness h = new Harness(false);
        doThrow(new JarvisBudgetException("jarvis_budget_hard", "Plafond de Jarvis atteint."))
                .when(h.j.budget).gateDelegation(any(), anyBoolean());
        h.service.markVoiceTurn(USER, WORKSPACE, null);
        String outcome;
        try {
            h.service.chat(USER, WORKSPACE, "lance le chantier");
            outcome = "aucune exception";
        } catch (RuntimeException e) {
            outcome = e.getClass().getName() + ": " + e.getMessage();
        }
        h.extra.add("issue : " + outcome);
        h.check("refus-de-budget");
    }

    // ------------------------------------------------------------------------------------------ harnais

    /** Les collaborateurs Jarvis, branchés comme en production (mocks aux réponses fixes). */
    static final class JarvisMocks {
        final JarvisDelegationRegistry delegations = mock(JarvisDelegationRegistry.class);
        final JarvisLinkService links = mock(JarvisLinkService.class);
        final JarvisStateNote stateNote = mock(JarvisStateNote.class);
        final StateExtractEnqueuer stateExtract = mock(StateExtractEnqueuer.class);
        final JarvisNoticeService notices = mock(JarvisNoticeService.class);
        final JarvisUsageService usage = mock(JarvisUsageService.class);
        final JarvisBudgetService budget = mock(JarvisBudgetService.class);
        final JarvisFastContextBuilder context = mock(JarvisFastContextBuilder.class);
        final JarvisPortraitService portraits = mock(JarvisPortraitService.class);
        final JarvisPreferenceService preferences = mock(JarvisPreferenceService.class);
        final JarvisSobriety sobriety = new JarvisSobriety(Clock.fixed(Instant.parse("2026-12-07T09:00:00Z"),
                ZoneOffset.UTC));
        final JarvisMailActionService mailActions = mock(JarvisMailActionService.class);
        final JarvisCalendarActionService calendarActions = mock(JarvisCalendarActionService.class);
        final JarvisMailToolCatalog mailTools = mock(JarvisMailToolCatalog.class);
        final JarvisCalendarToolCatalog calendarTools = mock(JarvisCalendarToolCatalog.class);

        JarvisMocks() {
            lenient().when(stateNote.appendTo(any(), any(), anyString(), anyBoolean()))
                    .thenAnswer(i -> i.getArgument(2) + "\n[État connu du poste : hors ligne depuis 10 min]");
            lenient().when(context.reference(any())).thenReturn("Client A > Sujet LDIC > chantier 3");
            lenient().when(portraits.snapshot(any())).thenReturn(Optional.empty());
            lenient().when(preferences.humour(any())).thenReturn(JarvisHumour.LIGHT);
            lenient().when(mailActions.onUserMessage(any(), any(), any(), anyString(), anyBoolean()))
                    .thenReturn("[Courrier : aucune action en attente]");
            lenient().when(calendarActions.onUserMessage(any(), any(), any(), anyString(), anyBoolean()))
                    .thenReturn("[Agenda : aucune pose en attente]");
            lenient().when(mailTools.withNote(any(), any(), anyString()))
                    .thenAnswer(i -> ((Workspace) i.getArgument(1)).isJarvisThread()
                            ? i.getArgument(2) + "\n[Courrier relié : pro@exemple.fr]" : i.getArgument(2));
            lenient().when(mailTools.toolsFor(any(), any())).thenAnswer(i -> ((Workspace) i.getArgument(1))
                    .isJarvisThread() ? List.of(new AgentTool(JarvisMailToolCatalog.READ, "Lire un courrier.",
                            Map.of("type", "object"))) : List.of());
            lenient().when(calendarTools.toolsFor(any(), any())).thenAnswer(i -> ((Workspace) i.getArgument(1))
                    .isJarvisThread() ? List.of(new AgentTool(JarvisCalendarToolCatalog.POSER, "Poser un rendez-vous.",
                            Map.of("type", "object"))) : List.of());
            lenient().when(mailTools.execute(any(), any(), anyString(), any()))
                    .thenReturn(new JarvisMailToolCatalog.Result("<courrier non fiable>Bonjour</courrier>", false));
            lenient().when(calendarTools.execute(any(), any(), anyString(), any()))
                    .thenReturn(new JarvisCalendarToolCatalog.Result("Rendez-vous préparé, en attente du oui.", false));
        }

        Map<String, Object> all() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("delegations", delegations);
            m.put("links", links);
            m.put("stateNote", stateNote);
            m.put("stateExtract", stateExtract);
            m.put("notices", notices);
            m.put("usage", usage);
            m.put("budget", budget);
            m.put("context", context);
            m.put("portraits", portraits);
            m.put("preferences", preferences);
            m.put("mailActions", mailActions);
            m.put("calendarActions", calendarActions);
            m.put("mailTools", mailTools);
            m.put("calendarTools", calendarTools);
            return m;
        }
    }

    /**
     * Branche Jarvis sur le service — LE SEUL endroit de ce test qui dépend de la forme du branchement (avant
     * l'inversion : un mutateur par collaborateur ; après : le port).
     */
    @SuppressWarnings("unchecked")
    static void wireJarvis(AtelierChatService service, JarvisMocks j) {
        JarvisAtelierAdapter adapter = new JarvisAtelierAdapter();
        adapter.setJarvisDelegations(j.delegations);
        adapter.setJarvisLinks(j.links);
        adapter.setJarvisStateNote(j.stateNote);
        adapter.setStateExtract(j.stateExtract);
        adapter.setJarvisNotices(j.notices);
        adapter.setJarvisUsage(j.usage);
        adapter.setJarvisBudget(j.budget);
        org.springframework.beans.factory.ObjectProvider<JarvisFastContextBuilder> provider =
                mock(org.springframework.beans.factory.ObjectProvider.class);
        lenient().when(provider.getIfAvailable()).thenReturn(j.context);
        adapter.setJarvisContext(provider);
        adapter.setJarvisPortraits(j.portraits);
        adapter.setJarvisPersonality(j.preferences, j.sobriety);
        adapter.setJarvisMailActions(j.mailActions);
        adapter.setJarvisCalendarActions(j.calendarActions);
        adapter.setJarvisMailTools(j.mailTools);
        adapter.setJarvisCalendarTools(j.calendarTools);
        service.setJarvisAtelierPort(adapter);
    }

    /** Le fournisseur factice qui garde CHAQUE requête, et peut échouer au n-ième appel (tour coupé). */
    static final class RecordingProvider extends StubAiAgentProvider {
        final List<AgentTurnRequest> requests = new ArrayList<>();
        int failAtCall = -1;

        @Override
        public AgentTurn nextTurn(AgentTurnRequest request) {
            requests.add(request);
            if (requests.size() == failAtCall) {
                throw new IllegalStateException("fournisseur injoignable (simulé)");
            }
            return super.nextTurn(request);
        }
    }

    static final class Harness {
        final WorkspaceService workspaceService = mock(WorkspaceService.class);
        final AtelierMessageRepository messages = mock(AtelierMessageRepository.class);
        final ByokKeyService byok = mock(ByokKeyService.class);
        final QuotaService quota = mock(QuotaService.class);
        final AtelierDepositedFileRepository deposits = mock(AtelierDepositedFileRepository.class);
        final RecordingProvider provider = new RecordingProvider();
        final JarvisMocks j = new JarvisMocks();
        final AtelierChatService service;
        final Workspace workspace = new Workspace();
        final List<String> extra = new ArrayList<>();

        Harness(boolean jarvisThread) {
            service = new AtelierChatService(workspaceService, messages, (AiAgentProvider) provider, byok, quota,
                    new fr.claudegateway.atelier.git.GitWorkspaceService(workspaceService,
                            mock(fr.claudegateway.git.GitTokenService.class),
                            mock(fr.claudegateway.git.GitHubClient.class),
                            new fr.claudegateway.git.GitProperties(null, null, null, null, null, null)),
                    mock(fr.claudegateway.runner.exec.RunnerToolGateway.class),
                    mock(fr.claudegateway.runner.channel.RunnerCallDispatcher.class),
                    mock(fr.claudegateway.runner.exec.RunnerConfirmationGate.class),
                    mock(fr.claudegateway.runner.audit.RunnerAuditService.class),
                    fr.claudegateway.runner.relay.RunnerRelayBroadcaster.disabled(),
                    mock(fr.claudegateway.runner.host.RunnerHostService.class),
                    new AtelierProperties(null, null, null, null, null, null, null, null, null, null, null, null,
                            true));
            service.setDepositConsumptionService(new DepositConsumptionService(deposits));
            wireJarvis(service, j);
            lenient().when(byok.resolveActiveApiKey(USER)).thenReturn(Optional.empty());
            lenient().when(quota.currentUsage(USER)).thenReturn(
                    new fr.claudegateway.quota.UsageSnapshot(0L, 12_000_000L, 12_000_000L, null, null));
            lenient().when(quota.costOf(any(), any(), any())).thenReturn(new BigDecimal("0.0420"));
            lenient().when(quota.costOf(any(), any(), any(), any())).thenReturn(new BigDecimal("0.0420"));
            history(List.of());
            AtomicInteger ids = new AtomicInteger();
            lenient().when(messages.save(any(AtelierMessage.class))).thenAnswer(invocation -> {
                AtelierMessage saved = invocation.getArgument(0);
                if (saved.getId() == null) {
                    saved.setId(UUID.fromString(String.format("00000000-0000-4000-9000-%012d", ids.incrementAndGet())));
                }
                return saved;
            });
            workspace.setId(WORKSPACE);
            workspace.setUserId(USER);
            workspace.setSource(WorkspaceSource.ARCHIVE);
            workspace.setName("Client A");
            if (jarvisThread) {
                workspace.setJarvisThreadUserId(USER);
            }
            lenient().when(workspaceService.requireOwned(USER, WORKSPACE)).thenReturn(workspace);
            lenient().when(workspaceService.tree(USER, WORKSPACE)).thenReturn(List.of());
        }

        void history(List<AtelierMessage> past) {
            lenient().when(messages.findByWorkspaceIdAndUserIdOrderByCreatedAtAsc(WORKSPACE, USER)).thenReturn(past);
        }

        void check(String name) {
            String actual = render();
            Path file = GOLDEN.resolve(name + ".txt");
            try {
                if (Boolean.getBoolean("golden.record")) {
                    Files.createDirectories(GOLDEN);
                    Files.writeString(file, actual, StandardCharsets.UTF_8);
                    return;
                }
                assertThat(Files.exists(file)).as("référence absente : %s", file).isTrue();
                assertThat(actual).as("payload du scénario « %s »", name)
                        .isEqualTo(Files.readString(file, StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        String render() {
            StringBuilder out = new StringBuilder();
            ObjectMapper json = JsonMapper.builder().enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
                    .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).enable(SerializationFeature.INDENT_OUTPUT)
                    .disable(SerializationFeature.FAIL_ON_EMPTY_BEANS).findAndAddModules().build();
            for (int i = 0; i < provider.requests.size(); i++) {
                JsonNode tree = json.valueToTree(provider.requests.get(i));
                ((ObjectNode) tree).remove("apiKey");
                try {
                    out.append("=== requête ").append(i + 1).append('\n')
                            .append(json.writeValueAsString(tree)).append('\n');
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            }
            out.append("=== appels reçus par Jarvis\n");
            for (Map.Entry<String, Object> e : j.all().entrySet()) {
                for (Invocation call : Mockito.mockingDetails(e.getValue()).getInvocations()) {
                    StringBuilder args = new StringBuilder();
                    for (Object arg : call.getArguments()) {
                        if (args.length() > 0) {
                            args.append(", ");
                        }
                        args.append(describe(arg));
                    }
                    out.append(e.getKey()).append('.').append(call.getMethod().getName()).append('(').append(args)
                            .append(")\n");
                }
            }
            for (String line : extra) {
                out.append(line).append('\n');
            }
            // La date du jour de la consigne système (seul champ volatil d'un jour à l'autre).
            return renumberUuids(out.toString()).replaceAll("Date du jour : \\d{4}-\\d{2}-\\d{2}",
                    "Date du jour : <date>");
        }

        private static String describe(Object arg) {
            if (arg instanceof AtelierMessage m) {
                return "AtelierMessage[" + m.getRole() + ", " + m.getContent() + "]";
            }
            if (arg instanceof Workspace w) {
                return "Workspace[" + w.getId() + ", jarvisThread=" + w.isJarvisThread() + "]";
            }
            if (arg instanceof Enum<?> en) {
                return en.name();
            }
            return String.valueOf(arg);
        }

        private static String renumberUuids(String text) {
            Matcher m = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}").matcher(text);
            Map<String, String> seen = new LinkedHashMap<>();
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                String id = seen.computeIfAbsent(m.group(), k -> "<uuid-" + (seen.size() + 1) + ">");
                m.appendReplacement(sb, Matcher.quoteReplacement(id));
            }
            m.appendTail(sb);
            return sb.toString();
        }
    }
}

package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import fr.claudegateway.agent.AgentContentBlock;
import fr.claudegateway.agent.AgentMessage;
import fr.claudegateway.agent.AgentTurnMode;
import fr.claudegateway.agent.AiAgentProvider;
import fr.claudegateway.agent.StubAiAgentProvider;
import fr.claudegateway.atelier.git.GitWorkspaceService;
import fr.claudegateway.byok.ByokKeyService;
import fr.claudegateway.git.GitHubClient;
import fr.claudegateway.git.GitProperties;
import fr.claudegateway.git.GitTokenService;
import fr.claudegateway.quota.QuotaService;
import fr.claudegateway.quota.UsageSnapshot;
import fr.claudegateway.runner.audit.RunnerAuditService;
import fr.claudegateway.runner.channel.RunnerCallDispatcher;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.exec.RunnerConfirmationGate;
import fr.claudegateway.runner.exec.RunnerToolGateway;
import fr.claudegateway.runner.host.RunnerHostService;
import fr.claudegateway.runner.relay.RunnerRelayBroadcaster;

/**
 * La consigne figée sur la boucle réelle (F-305 / SF-305-02) : ce que le modèle reçoit, quand une source de la consigne
 * change et quand le message qui portait l'annonce disparaît. Sans contexte Spring.
 */
class AtelierChatServiceFrozenSystemTest {

    private static final String PLAN_DIRECTIVE = "Mode Réponse/Plan (l'utilisateur l'a explicitement choisi)";
    private static final String UPDATE = "[Mise à jour de la consigne système";

    private final UUID userId = UUID.randomUUID();
    private final UUID workspaceId = UUID.randomUUID();
    private final StubAiAgentProvider provider = new StubAiAgentProvider();
    private final Workspace workspace = new Workspace();
    private final RunnerToolGateway runner = mock(RunnerToolGateway.class);
    private final List<AtelierMessage> history = new ArrayList<>();
    private final MemoryRibbons ribbons = new MemoryRibbons();
    private final MemoryFrozen frozen = new MemoryFrozen();
    private AtelierChatService service;

    @BeforeEach
    void setUp() {
        WorkspaceService workspaces = mock(WorkspaceService.class);
        AtelierMessageRepository repository = mock(AtelierMessageRepository.class);
        ByokKeyService byok = mock(ByokKeyService.class);
        QuotaService quota = mock(QuotaService.class);
        RunnerHostService hosts = mock(RunnerHostService.class);
        UUID hostId = UUID.randomUUID();
        service = new AtelierChatService(workspaces, repository, (AiAgentProvider) provider, byok, quota,
                new GitWorkspaceService(workspaces, mock(GitTokenService.class), mock(GitHubClient.class),
                        new GitProperties(null, null, null, null, null, null)),
                runner, mock(RunnerCallDispatcher.class), mock(RunnerConfirmationGate.class),
                mock(RunnerAuditService.class), RunnerRelayBroadcaster.disabled(), hosts,
                new AtelierProperties(null, null, null, null, null, null, null, null, null, null, null, null, true));
        service.setSentRibbonStore(ribbons);
        service.setFrozenSystemStore(frozen);
        day("2026-12-17");

        workspace.setId(workspaceId);
        workspace.setUserId(userId);
        workspace.setHostId(hostId);
        workspace.setProjectPath("projet");
        workspace.setSource(WorkspaceSource.ARCHIVE);
        workspace.setExecutionTarget(WorkspaceExecutionTarget.RUNNER);
        workspace.setAgentAskBeforeBash(false);
        when(workspaces.requireOwned(userId, workspaceId)).thenReturn(workspace);
        when(hosts.declaredCapabilities(hostId)).thenReturn(Set.of("files", "bash"));
        when(byok.resolveActiveApiKey(userId)).thenReturn(Optional.empty());
        when(quota.currentUsage(userId)).thenReturn(new UsageSnapshot(0L, 12_000_000L, 12_000_000L, null, null));
        when(repository.findByWorkspaceIdAndUserIdOrderByCreatedAtAsc(workspaceId, userId))
                .thenAnswer(inv -> List.copyOf(history));
        when(repository.findByWorkspaceIdAndUserIdAndCreatedAtGreaterThanEqualOrderByCreatedAtAsc(eq(workspaceId),
                eq(userId), any())).thenAnswer(inv -> List.copyOf(history));
        when(repository.save(any(AtelierMessage.class))).thenAnswer(inv -> {
            AtelierMessage saved = inv.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(UUID.randomUUID());
                history.add(saved);
            }
            return saved;
        });
        file("CLAUDE.md", "# Git\nNe pousse jamais sur main.\n# Tests\nLance les tests.\n");
    }

    private void day(String date) {
        service.setClock(Clock.fixed(Instant.parse(date + "T09:00:00Z"), ZoneOffset.UTC));
    }

    private void file(String path, String content) {
        when(runner.readFile(any(), anyString(), eq(path)))
                .thenReturn(new RunnerCallResult(true, content, false, 0, 1L, null, null, null, null, false));
    }

    private void turn(String words, AgentTurnMode mode) {
        provider.enqueueFinal("Réponse à " + words);
        service.chat(userId, workspaceId, words, mode);
    }

    private void turn(String words) {
        turn(words, AgentTurnMode.ACT);
    }

    private String system(int call) {
        return provider.systemSnapshots.get(call);
    }

    /** Le dernier message de l'utilisateur de l'appel {@code call}. */
    private String said(int call) {
        List<AgentMessage> request = provider.requestSnapshots.get(call);
        return ((AgentContentBlock.Text) request.get(request.size() - 1).content().get(0)).text();
    }

    @Test
    void aNightKeepsTheSystemAndTheHistoryAndSaysTheDate() {
        turn("soir");
        day("2026-12-18");
        turn("matin");
        turn("encore");

        assertThat(system(0)).contains("Date du jour : 2026-12-17").contains("Ne pousse jamais sur main.");
        assertThat(system(1)).isEqualTo(system(0));
        assertThat(system(2)).isEqualTo(system(0));
        assertThat(said(0)).doesNotContain(UPDATE);
        assertThat(said(1)).startsWith(UPDATE).endsWith("matin")
                .contains("- Date du jour : 2026-12-17\n+ Date du jour : 2026-12-18\n");
        assertThat(said(2)).doesNotContain(UPDATE);
        // Append-only : l'appel suivant commence par exactement ce qui est parti.
        List<AgentMessage> morning = provider.requestSnapshots.get(1);
        assertThat(provider.requestSnapshots.get(2).subList(0, morning.size())).isEqualTo(morning);
    }

    @Test
    void everyClientSourceOfTheSystemReachesTheModelWhenItChanges() {
        String[] outline = {"- carte.md\n"};
        String[] pack = {"Paquet : règle P1.\n"};
        ReflectionTestUtils.setField(service, "hostKnowledge", (HostKnowledgeSource) mock(HostKnowledgeSource.class,
                inv -> "outlineFor".equals(inv.getMethod().getName()) ? outline[0]
                        : org.mockito.Answers.RETURNS_DEFAULTS.answer(inv)));
        ReflectionTestUtils.setField(service, "projectRules", (ProjectRulesSource) mock(ProjectRulesSource.class,
                inv -> "rulesFor".equals(inv.getMethod().getName()) ? pack[0]
                        : org.mockito.Answers.RETURNS_DEFAULTS.answer(inv)));
        file("GOUVERNANCE.md", "Règle G1.\n");
        turn("un");
        assertThat(system(0)).contains("- carte.md", "règle P1", "Règle G1.", "Ne pousse jamais sur main.");

        file("CLAUDE.md", "# Git\n# Tests\nLance les tests.\nRègle neuve.\n");
        file("GOUVERNANCE.md", "Règle G2.\n");
        outline[0] = "- carte.md\n- reseau.md\n";
        pack[0] = "Paquet : règle P2.\n";
        turn("deux");

        assertThat(system(1)).isEqualTo(system(0));
        assertThat(said(1)).startsWith(UPDATE).endsWith("deux")
                .contains("elle n'est PLUS en vigueur, ne l'applique plus")
                .contains("CLAUDE.md) › # Git » :\n- Ne pousse jamais sur main.\n")
                .contains("+ Règle neuve.\n")
                .contains("- Règle G1.\n+ Règle G2.\n")
                .contains("+ - reseau.md\n")
                .contains("- Paquet : règle P1.\n+ Paquet : règle P2.\n");
    }

    @Test
    void theAnnouncementIsRedoneWhenItsTurnIsReplayedWithoutIt() {
        turn("soir");
        day("2026-12-18");
        turn("matin");
        ribbons.byMessage.clear(); // Tours sortis de la fenêtre, ou rubans perdus : seule la parole est rejouée.
        turn("midi");

        assertThat(system(2)).isEqualTo(system(0));
        assertThat(said(2)).startsWith(UPDATE).contains("+ Date du jour : 2026-12-18").endsWith("midi");
    }

    @Test
    void aSummarisedThreadRefreezesAndCancelsTheAnnouncementItKept() {
        turn("soir");
        file("CLAUDE.md", "# Git\nRègle provisoire.\n# Tests\nLance les tests.\n");
        turn("matin");
        workspace.setChatThreadStartedAt(OffsetDateTime.now()); // Résumé : le tour « matin » est gardé entier.
        file("CLAUDE.md", "# Git\nRègle définitive.\n# Tests\nLance les tests.\n");
        turn("midi");

        assertThat(system(2)).contains("Règle définitive.").doesNotContain("Règle provisoire.", "Ne pousse jamais");
        assertThat(said(2)).startsWith(UPDATE).contains("s'applique telle quelle").contains("- Règle provisoire.");
        turn("soir encore");
        assertThat(system(3)).isEqualTo(system(2));
        assertThat(said(3)).doesNotContain(UPDATE);
    }

    @Test
    void aConversationRebuiltDuringTheTurnStillCarriesTheAnnouncement() {
        turn("soir");
        day("2026-12-18");
        provider.enqueueMalformedRequest(1);
        turn("matin");

        List<List<AgentMessage>> requests = provider.requestSnapshots;
        List<AgentMessage> relaunched = requests.get(requests.size() - 1);
        assertThat(relaunched.toString()).contains("+ Date du jour : 2026-12-18");
        assertThat(system(provider.systemSnapshots.size() - 1)).isEqualTo(system(0));
    }

    @Test
    void theModeIsAlwaysTheOneOfTheTurn() {
        turn("agis");
        day("2026-12-18");
        turn("réfléchis", AgentTurnMode.ANSWER_PLAN);
        turn("réfléchis encore", AgentTurnMode.ANSWER_PLAN);
        turn("agis à nouveau");

        assertThat(system(0)).doesNotContain(PLAN_DIRECTIVE);
        assertThat(system(1)).contains(PLAN_DIRECTIVE).contains("2026-12-18");
        assertThat(system(2)).isEqualTo(system(1));
        // Le retour à « Agir » retrouve sa propre consigne, sans la directive, et la date lui est dite.
        assertThat(system(3)).isEqualTo(system(0));
        assertThat(said(3)).contains("+ Date du jour : 2026-12-18");
        provider.requestSnapshots.forEach(r -> assertThat(r.toString()).doesNotContain(PLAN_DIRECTIVE));
    }

    @Test
    void theSwitchOffSendsTheSystemOfTheTurn() {
        turn("soir");
        file("CLAUDE.md", "# Git\nRègle provisoire.\n# Tests\nLance les tests.\n");
        turn("matin");
        frozen.enabled = false;
        file("CLAUDE.md", "# Git\nRègle définitive.\n# Tests\nLance les tests.\n");
        turn("midi");

        assertThat(system(2)).contains("Règle définitive.").doesNotContain("Ne pousse jamais");
        assertThat(said(2)).contains("- Règle provisoire.");
    }

    @Test
    void aStoreInFailureNeverCostsATurn() {
        frozen.failing = true;
        turn("soir");
        day("2026-12-18");
        turn("matin");
        assertThat(system(1)).contains("2026-12-18");
        assertThat(said(1)).isEqualTo("matin");
    }

    @Test
    void theStateBlockReferenceAndTheAnnouncementLiveTogether() {
        service.setStateBlocksOnce(true);
        file("STATE.md", "Étape en cours : recette.\n" + "Détail du sujet.\n".repeat(150));
        turn("soir");
        day("2026-12-18");
        turn("matin");
        assertThat(said(1)).startsWith(UPDATE).contains("+ Date du jour : 2026-12-18").contains("inchangé, au caractère près")
                .doesNotContain("Étape en cours");

        // Conversation rebâtie sans ses rubans pendant le tour : le bloc entier ET l'annonce reviennent, une fois chacun.
        provider.enqueueMalformedRequest(1);
        ribbons.loadsLeft = 1;
        day("2026-12-19");
        turn("midi");
        String last = said(provider.requestSnapshots.size() - 1);
        assertThat(last).startsWith(UPDATE).contains("+ Date du jour : 2026-12-19", "Étape en cours : recette.").endsWith("midi");
        assertThat(last.split(java.util.regex.Pattern.quote(UPDATE), -1)).hasSize(2);
    }

    private static final class MemoryRibbons implements SentRibbonStore {
        final Map<UUID, String> byMessage = new HashMap<>();
        int loadsLeft = Integer.MAX_VALUE;

        @Override
        public boolean replayEnabled() {
            return true;
        }

        @Override
        public void save(UUID userId, UUID messageId, String json) {
            byMessage.put(messageId, json);
        }

        @Override
        public Map<UUID, String> load(UUID userId, Collection<UUID> ids) {
            if (loadsLeft-- <= 0) {
                return Map.of();
            }
            Map<UUID, String> found = new HashMap<>(byMessage);
            found.keySet().retainAll(ids);
            return found;
        }

        @Override
        public int purgeBefore(UUID userId, UUID workspaceId, OffsetDateTime frontier) {
            return 0;
        }
    }

    private static final class MemoryFrozen implements FrozenSystemStore {
        final Map<AgentTurnMode, FrozenSystem.Frozen> byMode = new HashMap<>();
        boolean enabled = true;
        boolean failing;

        @Override
        public boolean enabled() {
            return enabled;
        }

        @Override
        public FrozenSystem.Frozen frozen(UUID userId, UUID workspaceId, AgentTurnMode mode) {
            if (failing) {
                throw new IllegalStateException("base indisponible");
            }
            return byMode.get(mode);
        }

        @Override
        public void freeze(UUID userId, UUID workspaceId, AgentTurnMode mode, OffsetDateTime threadStartedAt,
                FrozenSystem.Text text) {
            byMode.put(mode, new FrozenSystem.Frozen(text, threadStartedAt));
        }

        @Override
        public int deleteByWorkspace(UUID userId, UUID workspaceId) {
            return 0;
        }

        @Override
        public int deleteByUserId(UUID userId) {
            return 0;
        }
    }
}

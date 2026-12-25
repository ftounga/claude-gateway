package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import fr.claudegateway.agent.AiAgentProvider;
import fr.claudegateway.agent.StubAiAgentProvider;
import fr.claudegateway.byok.ByokKeyService;
import fr.claudegateway.quota.QuotaService;

/**
 * Repli sur débordement de fenêtre (F-117 / SF-117-02) : un 400 « prompt too long » simulé ne tue
 * plus le tour — la boucle compacte puis relance une fois ; si ça dépasse encore, message clair.
 */
@ExtendWith(MockitoExtension.class)
class AtelierChatServicePromptOverflowTest {

    @Mock private WorkspaceService workspaceService;
    @Mock private AtelierMessageRepository messageRepository;
    @Mock private WorkspaceRepository workspaceRepository;
    @Mock private ByokKeyService byokKeyService;
    @Mock private QuotaService quotaService;
    @Mock private fr.claudegateway.git.GitTokenService gitTokenService;
    @Mock private fr.claudegateway.git.GitHubClient gitHubClient;
    @Mock private fr.claudegateway.runner.exec.RunnerToolGateway runnerToolGateway;
    @Mock private fr.claudegateway.runner.channel.RunnerCallDispatcher runnerCallDispatcher;
    @Mock private fr.claudegateway.runner.exec.RunnerConfirmationGate confirmationGate;
    @Mock private fr.claudegateway.runner.audit.RunnerAuditService runnerAuditService;
    @Mock private fr.claudegateway.runner.host.RunnerHostService runnerHostService;

    private StubAiAgentProvider agentProvider;

    private final UUID userId = UUID.randomUUID();
    private final UUID workspaceId = UUID.randomUUID();
    private Workspace workspace;
    private final List<AtelierMessage> history = new ArrayList<>();
    private final List<AtelierMessage> saved = new ArrayList<>();

    @BeforeEach
    void setUp() {
        agentProvider = new StubAiAgentProvider();
        workspace = new Workspace();
        workspace.setId(workspaceId);
        workspace.setUserId(userId);
        workspace.setSource(WorkspaceSource.ARCHIVE);
        when(workspaceService.requireOwned(userId, workspaceId)).thenReturn(workspace);
        when(byokKeyService.resolveActiveApiKey(userId)).thenReturn(Optional.empty());
        lenient().when(quotaService.currentUsage(userId)).thenReturn(
                new fr.claudegateway.quota.UsageSnapshot(0L, 12_000_000L, 12_000_000L, null, null));
        when(messageRepository.save(any(AtelierMessage.class))).thenAnswer(invocation -> {
            AtelierMessage message = invocation.getArgument(0);
            if (message.getId() == null) {
                message.setId(UUID.randomUUID());
            }
            saved.add(message);
            return message;
        });
        lenient().when(workspaceService.tree(any(), any())).thenReturn(List.of());
    }

    private AtelierChatService service() {
        return new AtelierChatService(workspaceService, messageRepository,
                (AiAgentProvider) agentProvider, byokKeyService, quotaService,
                new fr.claudegateway.atelier.git.GitWorkspaceService(workspaceService, gitTokenService,
                        gitHubClient, new fr.claudegateway.git.GitProperties(null, null, null, null, null, null)),
                runnerToolGateway, runnerCallDispatcher, confirmationGate, runnerAuditService,
                fr.claudegateway.runner.relay.RunnerRelayBroadcaster.disabled(), runnerHostService,
                new AtelierProperties(null, null, null, null, null, null, null, null, null, null, null, null, true));
    }

    /** Compaction avec un seuil très haut (jamais proactive) et 2 messages récents gardés. */
    private AtelierCompactionService compaction() {
        return new AtelierCompactionService(messageRepository, workspaceRepository,
                (AiAgentProvider) agentProvider, new AtelierCompactionProperties(true, 1_000_000, 2),
                new AtelierProperties(null, null, null, null, null, null, null, null, null, null, null, null, true));
    }

    private AtelierMessage msg(String role, String content, OffsetDateTime at) {
        return AtelierMessage.builder().id(UUID.randomUUID()).workspaceId(workspaceId).userId(userId)
                .role(role).content(content).createdAt(at).build();
    }

    @Test
    void aPromptTooLongIsAbsorbedByCompactionThenRelaunch() {
        OffsetDateTime t0 = OffsetDateTime.now().minusHours(2);
        for (int i = 0; i < 2; i++) {
            history.add(msg("USER", "demande " + i, t0.plusMinutes(i * 2L)));
            history.add(msg("ASSISTANT", "réponse " + i, t0.plusMinutes(i * 2L + 1)));
        }
        OffsetDateTime boundary = history.get(2).getCreatedAt();
        when(messageRepository.findByWorkspaceIdAndUserIdOrderByCreatedAtAsc(workspaceId, userId))
                .thenReturn(history);
        when(messageRepository.findByWorkspaceIdAndUserIdAndCreatedAtGreaterThanEqualOrderByCreatedAtAsc(
                workspaceId, userId, boundary)).thenReturn(history.subList(2, 4));

        AtelierChatService service = service();
        service.setCompactionService(compaction());

        // Le 1er appel déborde ; puis la compaction (résumé) et la relance aboutissent.
        agentProvider.enqueuePromptTooLong(1);
        agentProvider.enqueueFinal("Résumé compact.");
        agentProvider.enqueueFinal("Voilà la réponse.");

        AtelierChatService.AtelierChatResult result = service.chat(userId, workspaceId, "continue");

        // Pas d'échec dur : l'utilisateur reçoit sa réponse.
        assertThat(result.reply()).isEqualTo("Voilà la réponse.");
        assertThat(workspace.getChatThreadSummary()).isEqualTo("Résumé compact.");
        assertThat(workspace.getChatThreadStartedAt()).isEqualTo(boundary);
        // Trois appels fournisseur : le débordement, le résumé, la relance.
        assertThat(agentProvider.messageSnapshots).hasSize(3);
    }

    @Test
    void aPersistentOverflowRendersAClearMessageWithoutFailing() {
        OffsetDateTime t0 = OffsetDateTime.now().minusMinutes(10);
        // Deux messages seulement : rien d'ancien à résumer (on garde les 2 derniers) → irréductible.
        history.add(msg("USER", "demande", t0));
        history.add(msg("ASSISTANT", "réponse", t0.plusMinutes(1)));
        when(messageRepository.findByWorkspaceIdAndUserIdOrderByCreatedAtAsc(workspaceId, userId))
                .thenReturn(history);

        AtelierChatService service = service();
        service.setCompactionService(compaction());
        agentProvider.enqueuePromptTooLong(1);

        AtelierChatService.AtelierChatResult result = service.chat(userId, workspaceId, "continue");

        assertThat(result.reply()).isEqualTo(AtelierChatService.PROMPT_TOO_LONG_REPLY);
        // Un seul appel : la compaction n'a pas pu réduire, aucune relance.
        assertThat(agentProvider.messageSnapshots).hasSize(1);
    }

    @Test
    void withoutCompactionAnOverflowStillRendersAClearMessage() {
        when(messageRepository.findByWorkspaceIdAndUserIdOrderByCreatedAtAsc(workspaceId, userId))
                .thenReturn(history);

        AtelierChatService service = service(); // compaction NON branchée
        agentProvider.enqueuePromptTooLong(1);

        AtelierChatService.AtelierChatResult result = service.chat(userId, workspaceId, "continue");

        assertThat(result.reply()).isEqualTo(AtelierChatService.PROMPT_TOO_LONG_REPLY);
        assertThat(agentProvider.messageSnapshots).hasSize(1);
    }

    // ---- F-310 / SF-310-02 : taille réelle du rejeu, rubans envoyés compris ----

    /** Rubans en mémoire : un tour de {@code chars} caractères par message assistant de l'historique. */
    private SentRibbonStore ribbonsOf(int chars) {
        java.util.Map<UUID, String> ribbons = new java.util.HashMap<>();
        for (int i = 1; i < history.size(); i += 2) {
            ribbons.put(history.get(i).getId(), new AtelierSentRibbon(history.get(i - 1).getId(), List.of(), List.of(
                    fr.claudegateway.agent.AgentMessage.userText("RUBAN " + "x".repeat(chars)),
                    new fr.claudegateway.agent.AgentMessage("assistant", List.of(
                            new fr.claudegateway.agent.AgentContentBlock.Text("réponse du ruban"))))).toJson());
        }
        return new SentRibbonStore() {
            @Override public boolean replayEnabled() {
                return true;
            }
            @Override public void save(UUID user, UUID messageId, String json) { }
            @Override public java.util.Map<UUID, String> load(UUID user, java.util.Collection<UUID> ids) {
                assertThat(user).isEqualTo(userId);
                java.util.Map<UUID, String> found = new java.util.HashMap<>(ribbons);
                found.keySet().retainAll(ids);
                return found;
            }
            @Override public int purgeBefore(UUID user, UUID workspace, OffsetDateTime frontier) {
                return 0;
            }
        };
    }

    private OffsetDateTime twoTurns() {
        OffsetDateTime t0 = OffsetDateTime.now().minusHours(2);
        for (int i = 0; i < 2; i++) {
            history.add(msg("USER", "demande " + i, t0.plusMinutes(i * 2L)));
            history.add(msg("ASSISTANT", "réponse " + i, t0.plusMinutes(i * 2L + 1)));
        }
        OffsetDateTime boundary = history.get(2).getCreatedAt();
        when(messageRepository.findByWorkspaceIdAndUserIdOrderByCreatedAtAsc(workspaceId, userId))
                .thenReturn(history);
        lenient().when(messageRepository.findByWorkspaceIdAndUserIdAndCreatedAtGreaterThanEqualOrderByCreatedAtAsc(
                workspaceId, userId, boundary)).thenReturn(history.subList(2, 4));
        return boundary;
    }

    private AtelierChatService service(int ribbonChars, AtelierContextProperties limits) {
        AtelierChatService service = service();
        service.setCompactionService(compaction());
        service.setSentRibbonStore(ribbonsOf(ribbonChars));
        if (limits != null) {
            service.setContextProperties(limits);
        }
        return service;
    }

    private static AtelierContextProperties realTrigger(int tokens) {
        return new AtelierContextProperties(700_000, 20, 100_000, tokens);
    }

    @Test
    void withTheDefaultsTheRibbonNeverTriggersTheSummaryAndTheRequestIsUnchanged() {
        twoTurns();
        // ~1,2 million de jetons de rubans : la règle d'avant ne les voit pas, et cela ne change pas.
        for (AtelierContextProperties limits : java.util.Arrays.asList(null,
                new AtelierContextProperties(null, null, null, null))) {
            agentProvider.enqueueFinal("Réponse.");
            assertThat(service(1_500_000, limits).chat(userId, workspaceId, "continue").reply())
                    .isEqualTo("Réponse.");
        }

        assertThat(workspace.getChatThreadSummary()).isNull();
        assertThat(agentProvider.messageSnapshots).hasSize(2);
        assertThat(agentProvider.messageSnapshots.get(1)).isEqualTo(agentProvider.messageSnapshots.get(0));
        assertThat(agentProvider.lastRequest.contextPolicy())
                .isEqualTo(new fr.claudegateway.agent.AgentContextPolicy(true, 200_000, 3, 20_000));
    }

    @Test
    void withTheDefaultsAnIrreducibleOverflowWithRibbonsStillRendersTheClearMessage() {
        history.add(msg("USER", "demande", OffsetDateTime.now().minusMinutes(10)));
        history.add(msg("ASSISTANT", "réponse", OffsetDateTime.now().minusMinutes(9)));
        when(messageRepository.findByWorkspaceIdAndUserIdOrderByCreatedAtAsc(workspaceId, userId))
                .thenReturn(history);
        AtelierChatService service = service(2_000_000, new AtelierContextProperties(null, null, null, null));
        agentProvider.enqueuePromptTooLong(1);

        assertThat(service.chat(userId, workspaceId, "continue").reply())
                .isEqualTo(AtelierChatService.PROMPT_TOO_LONG_REPLY);
        assertThat(agentProvider.messageSnapshots).hasSize(1);
    }

    @Test
    void theRealSizeTriggersTheSummaryOnlyAboveItsOwnThreshold() {
        OffsetDateTime boundary = twoTurns();

        agentProvider.enqueueFinal("Réponse.");
        // 2 × 245 000 caractères ≈ 200 000 jetons : sous 300 000, aucun résumé.
        service(245_000, realTrigger(300_000)).chat(userId, workspaceId, "continue");
        assertThat(workspace.getChatThreadSummary()).isNull();

        agentProvider.enqueueFinal("Résumé compact.");
        agentProvider.enqueueFinal("Réponse.");
        AtelierChatService.AtelierChatResult result =
                service(245_000, realTrigger(150_000)).chat(userId, workspaceId, "continue");
        assertThat(result.reply()).isEqualTo("Réponse.");
        assertThat(workspace.getChatThreadSummary()).isEqualTo("Résumé compact.");
        assertThat(workspace.getChatThreadStartedAt()).isEqualTo(boundary);
        assertThat(agentProvider.lastRequest.contextPolicy())
                .isEqualTo(new fr.claudegateway.agent.AgentContextPolicy(true, 700_000, 20, 100_000));
    }

    @Test
    void anOverflowCausedByRibbonsIsSummarisedThenRelaunched() {
        twoTurns();
        AtelierChatService service = service(245_000, realTrigger(500_000));
        agentProvider.enqueuePromptTooLong(1);
        agentProvider.enqueueFinal("Résumé compact.");
        agentProvider.enqueueFinal("Voilà la réponse.");

        assertThat(service.chat(userId, workspaceId, "continue").reply()).isEqualTo("Voilà la réponse.");
        assertThat(agentProvider.messageSnapshots).hasSize(3);
        // Le résumé ne reçoit jamais les rubans ; la relance garde celui du dernier tour, qui tient.
        assertThat(agentProvider.messageSnapshots.get(1)).doesNotContain("RUBAN");
        assertThat(agentProvider.messageSnapshots.get(2)).contains("RUBAN").contains("Résumé compact.");
    }

    @Test
    void whenTheKeptTurnsAloneOverflowTheRelaunchDropsTheirRibbons() {
        twoTurns();
        // Un seul tour gardé pèse ~816 000 jetons : le résumé ne suffit pas.
        AtelierChatService service = service(2_000_000, realTrigger(2_000_000));
        agentProvider.enqueuePromptTooLong(1);
        agentProvider.enqueueFinal("Résumé compact.");
        agentProvider.enqueueFinal("Voilà la réponse.");

        assertThat(service.chat(userId, workspaceId, "continue").reply()).isEqualTo("Voilà la réponse.");
        assertThat(agentProvider.messageSnapshots.get(2)).doesNotContain("RUBAN").contains("demande 1", "réponse 1");
    }
}

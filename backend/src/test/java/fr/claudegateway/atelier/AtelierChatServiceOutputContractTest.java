package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import fr.claudegateway.agent.AgentTool;
import fr.claudegateway.agent.AiAgentProvider;
import fr.claudegateway.agent.StubAiAgentProvider;
import fr.claudegateway.atelier.skills.SkillCatalogService;
import fr.claudegateway.atelier.skills.SkillEntry;
import fr.claudegateway.byok.ByokKeyService;
import fr.claudegateway.quota.QuotaService;

/**
 * F-296 / SF-296-06 — le contrat de sortie du skill chargé : relance unique sur écart, bandeau INCOMPLET si l'écart
 * persiste, report au passage suivant, rien sans contrat.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AtelierChatServiceOutputContractTest {

    @Mock private WorkspaceService workspaceService;
    @Mock private AtelierMessageRepository messageRepository;
    @Mock private ByokKeyService byokKeyService;
    @Mock private QuotaService quotaService;
    @Mock private fr.claudegateway.git.GitTokenService gitTokenService;
    @Mock private fr.claudegateway.git.GitHubClient gitHubClient;
    @Mock private fr.claudegateway.runner.exec.RunnerToolGateway runnerToolGateway;
    @Mock private fr.claudegateway.runner.channel.RunnerCallDispatcher runnerCallDispatcher;
    @Mock private fr.claudegateway.runner.exec.RunnerConfirmationGate confirmationGate;
    @Mock private fr.claudegateway.runner.audit.RunnerAuditService runnerAuditService;
    @Mock private fr.claudegateway.runner.host.RunnerHostService runnerHostService;
    @Mock private SkillCatalogService skills;
    @Mock private fr.claudegateway.atelier.skills.OutputContractGate gate;

    private StubAiAgentProvider agentProvider;
    private AtelierChatService service;
    private final UUID userId = UUID.randomUUID();
    private final UUID workspaceId = UUID.randomUUID();
    private Workspace workspace;

    @BeforeEach
    void setUp() {
        agentProvider = new StubAiAgentProvider();
        service = new AtelierChatService(workspaceService, messageRepository, (AiAgentProvider) agentProvider,
                byokKeyService, quotaService,
                new fr.claudegateway.atelier.git.GitWorkspaceService(workspaceService, gitTokenService,
                        gitHubClient, new fr.claudegateway.git.GitProperties(null, null, null, null, null, null)),
                runnerToolGateway, runnerCallDispatcher, confirmationGate, runnerAuditService,
                fr.claudegateway.runner.relay.RunnerRelayBroadcaster.disabled(),
                runnerHostService,
                new AtelierProperties(null, null, null, null, null, null, null, null, null, null, null, null, true));
        service.setSkillCatalog(skills);
        service.setOutputContractGate(gate);
        when(byokKeyService.resolveActiveApiKey(userId)).thenReturn(Optional.empty());
        when(quotaService.currentUsage(userId)).thenReturn(
                new fr.claudegateway.quota.UsageSnapshot(0L, 12_000_000L, 12_000_000L, null, null));
        when(messageRepository.findByWorkspaceIdAndUserIdOrderByCreatedAtAsc(workspaceId, userId))
                .thenReturn(List.of());
        when(messageRepository.save(any(AtelierMessage.class))).thenAnswer(invocation -> {
            AtelierMessage saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(UUID.randomUUID());
            }
            return saved;
        });
        workspace = new Workspace();
        workspace.setId(workspaceId);
        workspace.setUserId(userId);
        workspace.setSource(WorkspaceSource.ARCHIVE);
        when(workspaceService.requireOwned(userId, workspaceId)).thenReturn(workspace);
        when(workspaceService.tree(userId, workspaceId)).thenReturn(List.of());
    }

    private static final String WITH_CONTRACT = "---\nname: suivi-hebdo\nsortie:\n  pages: [Vue 360]\n---\nÉTAPES";

    private void skill(String content) {
        SkillEntry entry = new SkillEntry("suivi-hebdo", ".claude/skills/suivi-hebdo.md", "", "POSTE");
        when(skills.skillForTrigger(eq(userId), eq(workspace), eq("suivi du jour")))
                .thenReturn(Optional.of("suivi-hebdo"));
        when(skills.load(eq(userId), eq(workspace), eq("suivi-hebdo")))
                .thenReturn(Optional.of(new SkillCatalogService.LoadedSkill(entry, content)));
    }

    @Test
    void aKoRelaunchesOnceAndAConformAnswerHasNoBanner() {
        skill(WITH_CONTRACT);
        when(gate.check(any(), any(), any(), any(), any(), any()))
                .thenReturn(List.of("page « Vue 360 » non publiée pendant le tour"))
                .thenReturn(List.of());
        agentProvider.enqueueFinal("premier jet");
        agentProvider.enqueueFinal("réponse complète");

        AtelierChatService.AtelierChatResult result = service.chat(userId, workspaceId, "suivi du jour");

        assertThat(result.reply()).isEqualTo("réponse complète");
        assertThat(String.valueOf(agentProvider.lastRequest.messages()))
                .contains("[Contrôle de sortie de la gateway]").contains("page « Vue 360 » non publiée");
        org.mockito.Mockito.verify(gate, org.mockito.Mockito.times(2)).check(any(), any(), any(), any(), any(), any());
    }

    @Test
    void aPersistentKoIsBannedAndOpensTheNextPassOfTheSkill() {
        skill(WITH_CONTRACT);
        when(gate.check(any(), any(), any(), any(), any(), any()))
                .thenReturn(List.of("page « Vue 360 » non publiée pendant le tour"));
        agentProvider.enqueueFinal("premier jet");
        agentProvider.enqueueFinal("second jet");

        AtelierChatService.AtelierChatResult result = service.chat(userId, workspaceId, "suivi du jour");

        assertThat(result.reply()).startsWith("second jet").contains("**INCOMPLET — contrôle de sortie**")
                .contains("page « Vue 360 » non publiée");
        org.mockito.Mockito.verify(gate, org.mockito.Mockito.times(2)).check(any(), any(), any(), any(), any(), any());

        agentProvider.enqueueFinal("troisième");
        agentProvider.enqueueFinal("quatrième");
        service.chat(userId, workspaceId, "suivi du jour");

        assertThat(String.valueOf(agentProvider.lastRequest.messages()))
                .contains("Le passage précédent de ce skill s'est arrêté INCOMPLET");
    }

    @Test
    void aSkillWithoutContractIsNeverChecked() {
        skill("---\nname: suivi-hebdo\n---\nÉTAPES");
        agentProvider.enqueueFinal("ok");

        AtelierChatService.AtelierChatResult result = service.chat(userId, workspaceId, "suivi du jour");

        assertThat(result.reply()).isEqualTo("ok");
        org.mockito.Mockito.verifyNoInteractions(gate);
    }
}

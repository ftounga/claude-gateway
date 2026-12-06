package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import fr.claudegateway.agent.AgentContentBlock;
import fr.claudegateway.agent.AgentMessage;
import fr.claudegateway.agent.AgentTool;
import fr.claudegateway.agent.AiAgentProvider;
import fr.claudegateway.agent.StubAiAgentProvider;
import fr.claudegateway.byok.ByokKeyService;
import fr.claudegateway.quota.QuotaService;
import fr.claudegateway.runner.exec.RunnerConfirmationGate;
import fr.claudegateway.runner.exec.RunnerToolGateway;
import fr.claudegateway.teamsuia.TeamsUiaConversation;
import fr.claudegateway.teamsuia.TeamsUiaException;
import fr.claudegateway.teamsuia.TeamsUiaService;
import fr.claudegateway.teamsuia.TeamsUiaToolCatalog;

/**
 * F-283 / SF-283-05 — l'agent lit la conversation Teams ouverte : déclaré selon la capacité du poste (définition
 * fixe), lecture seule par le poste du sujet, refus lisibles.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AtelierChatServiceTeamsUiaTest {

    @Mock private WorkspaceService workspaceService;
    @Mock private AtelierMessageRepository messageRepository;
    @Mock private ByokKeyService byokKeyService;
    @Mock private QuotaService quotaService;
    @Mock private fr.claudegateway.git.GitTokenService gitTokenService;
    @Mock private fr.claudegateway.git.GitHubClient gitHubClient;
    @Mock private RunnerToolGateway runnerToolGateway;
    @Mock private fr.claudegateway.runner.channel.RunnerCallDispatcher runnerCallDispatcher;
    @Mock private RunnerConfirmationGate confirmationGate;
    @Mock private fr.claudegateway.runner.audit.RunnerAuditService runnerAuditService;
    @Mock private fr.claudegateway.runner.host.RunnerHostService runnerHostService;
    @Mock private TeamsUiaService teamsUiaService;

    private StubAiAgentProvider agentProvider;
    private AtelierChatService service;
    private Workspace workspace;

    private final UUID userId = UUID.randomUUID();
    private final UUID workspaceId = UUID.randomUUID();
    private final UUID hostId = UUID.randomUUID();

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
        service.setTeamsUiaService(teamsUiaService);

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
        workspace.setHostId(hostId);
        workspace.setProjectPath("projet");
        workspace.setSource(WorkspaceSource.LOCAL);
        workspace.setExecutionTarget(WorkspaceExecutionTarget.RUNNER);
        when(workspaceService.requireOwned(userId, workspaceId)).thenReturn(workspace);
        when(runnerHostService.declaredCapabilities(hostId)).thenReturn(Set.of("files", "bash", "teams-uia"));
    }

    private AgentContentBlock.ToolResult lastToolResult() {
        AgentContentBlock.ToolResult found = null;
        for (AgentMessage message : agentProvider.lastRequest.messages()) {
            for (AgentContentBlock block : message.content()) {
                if (block instanceof AgentContentBlock.ToolResult result) {
                    found = result;
                }
            }
        }
        assertThat(found).isNotNull();
        return found;
    }

    @Test
    @DisplayName("déclaré si le poste lit Teams, définition fixe ; absent sinon")
    void declaration() {
        List<AgentTool> tools = service.buildTools(userId, workspace);
        assertThat(tools).contains(TeamsUiaToolCatalog.tool());

        when(runnerHostService.declaredCapabilities(hostId)).thenReturn(Set.of("files", "bash", "teams-uia-off"));
        assertThat(service.buildTools(userId, workspace).stream().map(AgentTool::name))
                .doesNotContain(TeamsUiaToolCatalog.TOOL);

        when(runnerHostService.declaredCapabilities(hostId)).thenReturn(Set.of("files", "bash", "teams-uia"));
        workspace.setExecutionTarget(WorkspaceExecutionTarget.SANDBOX);
        assertThat(service.buildTools(userId, workspace).stream().map(AgentTool::name))
                .doesNotContain(TeamsUiaToolCatalog.TOOL);
    }

    @Test
    @DisplayName("« regarde ce que David vient de m'écrire » : lecture par le poste du sujet, bloc rendu au modèle")
    void readsTheOpenConversation() {
        when(teamsUiaService.read(userId, hostId, "agent")).thenReturn(new TeamsUiaConversation("David Martin",
                "Conversation | David Martin | Microsoft Teams", 120, 1900, List.of(
                        new TeamsUiaConversation.Message("m1", "David Martin", false, "10:39", null,
                                "Le ticket ER1J-588480 bloque.", List.of(), false))));
        agentProvider.enqueueToolCallWithObject(TeamsUiaToolCatalog.TOOL, "{}");
        agentProvider.enqueueFinal("David dit que le ticket bloque.");

        service.chat(userId, workspaceId, "regarde ce que David vient de m'écrire");

        assertThat(lastToolResult().isError()).isFalse();
        assertThat(lastToolResult().content()).contains("Conversation Teams « David Martin »")
                .contains("Le ticket ER1J-588480 bloque.");
        verify(teamsUiaService).read(eq(userId), eq(hostId), eq("agent"));
    }

    @Test
    @DisplayName("Teams fermé : le modèle reçoit la raison, rien d'autre n'est tenté")
    void teamsClosedIsSaid() {
        when(teamsUiaService.read(userId, hostId, "agent"))
                .thenThrow(new TeamsUiaException("teams_closed", "Teams n'est pas ouvert sur ce poste."));
        agentProvider.enqueueToolCallWithObject(TeamsUiaToolCatalog.TOOL, "{\"nombre\":5}");
        agentProvider.enqueueFinal("Teams est fermé.");

        service.chat(userId, workspaceId, "regarde Teams");

        assertThat(lastToolResult().isError()).isTrue();
        assertThat(lastToolResult().content()).contains("Teams n'est pas ouvert sur ce poste.");
        verify(teamsUiaService, never()).capture(any(), any(), any());
    }
}

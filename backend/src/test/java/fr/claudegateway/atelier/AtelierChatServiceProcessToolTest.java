package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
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
import fr.claudegateway.runner.process.ProcessToolCatalog;
import fr.claudegateway.runner.process.ProcessToolExecutor;

/**
 * Travaux de fond côté agent (F-293 / SF-293-03) : outil {@code process_status} et convention CG_PROGRESS dans la
 * description de {@code bash}, donnés seulement quand le poste annonce {@code process_progress} (propriété stable :
 * préfixe caché intact) ; l'appel est servi par la gateway, pas par le poste.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AtelierChatServiceProcessToolTest {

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
    @Mock private ProcessToolExecutor processToolExecutor;

    private StubAiAgentProvider agentProvider;
    private AtelierChatService service;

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
        service.setProcessTools(processToolExecutor);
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
    }

    private Workspace runnerWorkspace() {
        Workspace workspace = new Workspace();
        workspace.setId(workspaceId);
        workspace.setUserId(userId);
        workspace.setHostId(hostId);
        workspace.setProjectPath("projet");
        workspace.setSource(WorkspaceSource.ARCHIVE);
        workspace.setExecutionTarget(WorkspaceExecutionTarget.RUNNER);
        workspace.setAgentAskBeforeBash(false);
        when(workspaceService.requireOwned(userId, workspaceId)).thenReturn(workspace);
        return workspace;
    }

    private void capabilities(String... caps) {
        when(runnerHostService.declaredCapabilities(hostId)).thenReturn(Set.of(caps));
    }

    @Test
    void outilEtConventionSeulementAvecLaCapacite() {
        Workspace workspace = runnerWorkspace();
        capabilities("files", "bash", "bash_background", "process_progress");
        List<AgentTool> with = service.buildTools(userId, workspace);
        assertThat(with.stream().map(AgentTool::name)).contains(ProcessToolCatalog.STATUS);
        AgentTool bash = with.stream().filter(t -> t.name().equals("bash")).findFirst().orElseThrow();
        assertThat(bash.description()).contains("CG_PROGRESS_DIR").contains("run_in_background");

        capabilities("files", "bash", "bash_background");
        List<AgentTool> without = service.buildTools(userId, workspace);
        assertThat(without.stream().map(AgentTool::name)).doesNotContain(ProcessToolCatalog.STATUS);
        assertThat(without.stream().filter(t -> t.name().equals("bash")).findFirst().orElseThrow().description())
                .doesNotContain("CG_PROGRESS");
    }

    @Test
    void laDeclarationEstStableDUnTourALAutre() {
        Workspace workspace = runnerWorkspace();
        capabilities("files", "bash", "bash_background", "process_progress");
        assertThat(service.buildTools(userId, workspace)).isEqualTo(service.buildTools(userId, workspace));
    }

    @Test
    void lAppelEstServiParLaGateway() {
        runnerWorkspace();
        capabilities("files", "bash", "bash_background", "process_progress");
        when(processToolExecutor.execute(eq(userId), any(Workspace.class), any()))
                .thenReturn(new ProcessToolExecutor.Outcome("1 travail de fond (1 en cours) :\n- Audit AWS", false));
        agentProvider.enqueueToolCallWithObject(ProcessToolCatalog.STATUS, "{\"nom\":\"audit\"}");
        agentProvider.enqueueFinal("L'audit en est à 28 %.");

        service.chat(userId, workspaceId, "où en est l'audit ?");

        verify(processToolExecutor).execute(eq(userId), any(Workspace.class), any());
        String result = null;
        for (AgentMessage message : agentProvider.lastRequest.messages()) {
            for (AgentContentBlock block : message.content()) {
                if (block instanceof AgentContentBlock.ToolResult r) {
                    result = r.content();
                }
            }
        }
        assertThat(result).contains("Audit AWS");
        verify(runnerToolGateway, org.mockito.Mockito.never()).bash(any(), anyString(), anyString(), any(),
                org.mockito.ArgumentMatchers.anyLong(), any());
    }
}

package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import fr.claudegateway.agent.AiAgentProvider;
import fr.claudegateway.agent.StubAiAgentProvider;
import fr.claudegateway.agent.AgentTurnMode;
import fr.claudegateway.atelier.sujets.SubjectFolderFirstUse;
import fr.claudegateway.atelier.sujets.SubjectFolderOps;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.channel.RunnerErrorCodes;
import fr.claudegateway.runner.channel.RunnerTarget;
import fr.claudegateway.atelier.checkpoint.AtelierCheckpointRunner;
import fr.claudegateway.billing.EntitlementSpace;
import fr.claudegateway.billing.SpaceEntitlementService;
import fr.claudegateway.byok.ByokKeyService;
import fr.claudegateway.pages.PageToolCatalog;
import fr.claudegateway.pages.PageToolExecutor;
import fr.claudegateway.quota.QuotaService;
import fr.claudegateway.radar.RadarToolCatalog;
import fr.claudegateway.runner.audit.RunnerAuditService;
import fr.claudegateway.runner.channel.RunnerCallDispatcher;
import fr.claudegateway.runner.exec.RunnerConfirmationGate;
import fr.claudegateway.runner.exec.RunnerToolGateway;
import fr.claudegateway.teams.TeamsToolCatalog;

/**
 * <b>Le dossier du sujet dans la boucle</b> (F-292 / SF-292-06) : créé à la première demande, dit à l'agent dans le
 * MESSAGE du tour ; créé en cours de tour quand le poste se rallume ; jamais en mode plan ni après une disparition.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AtelierChatServiceSubjectFolderTest {

    @Mock private WorkspaceService workspaceService;
    @Mock private AtelierMessageRepository messageRepository;
    @Mock private ByokKeyService byokKeyService;
    @Mock private QuotaService quotaService;
    @Mock private RunnerToolGateway runnerToolGateway;
    @Mock private RunnerCallDispatcher runnerCallDispatcher;
    @Mock private RunnerAuditService runnerAuditService;
    @Mock private fr.claudegateway.runner.host.RunnerHostService runnerHostService;
    @Mock private fr.claudegateway.git.GitTokenService gitTokenService;
    @Mock private fr.claudegateway.git.GitHubClient gitHubClient;
    @Mock private SpaceEntitlementService entitlements;
    @Mock private PageToolExecutor pageExecutor;
    @Mock private fr.claudegateway.runner.host.RunnerHostRepository hosts;
    @Mock private fr.claudegateway.runner.audit.RunnerAuditRepository audits;
    @Mock private fr.claudegateway.atelier.promptsource.PromptSourceFileRepository sources;
    @Mock private fr.claudegateway.atelier.repoindex.RepoIndexPathRepository index;
    @Mock private fr.claudegateway.governance.GovernanceDepositedFileRepository deposited;
    @Mock private fr.claudegateway.governance.GovernanceDepositService governance;

    /** Les dossiers présents sur le poste simulé, et s'il est allumé. */
    private final java.util.Set<String> folders = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private volatile boolean online = true;

    private StubAiAgentProvider agentProvider;
    private AtelierChatService service;
    private final UUID userId = UUID.randomUUID();
    private final UUID workspaceId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        agentProvider = new StubAiAgentProvider();
        service = new AtelierChatService(workspaceService, messageRepository, (AiAgentProvider) agentProvider,
                byokKeyService, quotaService,
                new fr.claudegateway.atelier.git.GitWorkspaceService(workspaceService, gitTokenService,
                        gitHubClient, new fr.claudegateway.git.GitProperties(null, null, null, null, null, null)),
                runnerToolGateway, runnerCallDispatcher, new RunnerConfirmationGate(200L, 200L), runnerAuditService,
                fr.claudegateway.runner.relay.RunnerRelayBroadcaster.disabled(), runnerHostService,
                new AtelierProperties(null, null, null, null, null, null, null, null, null, null, null, null, true),
                AtelierCheckpointRunner.none(), ProjectRulesSource.NONE, TeamsToolCatalog.none(), null,
                RadarToolCatalog.none(), null, new PageToolCatalog(entitlements), pageExecutor);
        service.setSubjectFolderFirstUse(new SubjectFolderFirstUse(runnerToolGateway,
                new SubjectFolderOps(runnerToolGateway, runnerAuditService, hosts), runnerAuditService, audits,
                sources, index, deposited, governance));

        when(entitlements.isEntitled(userId, EntitlementSpace.FORGE)).thenReturn(true);
        when(byokKeyService.resolveActiveApiKey(userId)).thenReturn(Optional.empty());
        when(quotaService.currentUsage(userId)).thenReturn(
                new fr.claudegateway.quota.UsageSnapshot(0L, 12_000_000L, 12_000_000L, null, null));
        when(messageRepository.findByWorkspaceIdAndUserIdOrderByCreatedAtAsc(workspaceId, userId)).thenReturn(List.of());
        when(messageRepository.save(any(AtelierMessage.class))).thenAnswer(invocation -> {
            AtelierMessage saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(UUID.randomUUID());
            }
            return saved;
        });

        Workspace workspace = new Workspace();
        workspace.setId(workspaceId);
        workspace.setUserId(userId);
        workspace.setHostId(UUID.randomUUID());
        workspace.setProjectPath("projet");
        workspace.setSource(WorkspaceSource.LOCAL);
        workspace.setExecutionTarget(WorkspaceExecutionTarget.RUNNER);
        when(workspaceService.requireOwned(userId, workspaceId)).thenReturn(workspace);
        workspace.setAgentAskBeforeBash(false);
        when(runnerToolGateway.listFiles(any(), anyString())).thenAnswer(i -> answer(i.getArgument(0)));
        when(runnerToolGateway.readFile(any(), anyString(), anyString())).thenAnswer(i -> {
            RunnerCallResult folder = answer(i.getArgument(0));
            return folder.ok() ? RunnerCallResult.backendError("not_found", "Fichier introuvable.") : folder;
        });
        when(runnerToolGateway.bash(any(), anyString(), anyString(), any(), anyLong(), any())).thenAnswer(i -> {
            if (i.<String>getArgument(2).contains("mkdir -p -- 'projet'")) {
                folders.add("projet");
                return ok("CG_DONE");
            }
            return answer(i.getArgument(0));
        });
    }

    private static RunnerCallResult ok(String content) {
        return new RunnerCallResult(true, content, false, 0, 1L, null, null, null, content, false);
    }

    private RunnerCallResult answer(RunnerTarget target) {
        if (!online) {
            return RunnerCallResult.backendError(RunnerErrorCodes.RUNNER_UNAVAILABLE);
        }
        return target.safeProjectPath().isEmpty() || folders.contains(target.safeProjectPath()) ? ok("ici")
                : RunnerCallResult.backendError("not_found",
                        "Dossier de projet introuvable : " + target.safeProjectPath());
    }

    private final AtelierProgressListener listener = new AtelierProgressListener() {
        @Override
        public void onAction(AtelierStepEvent step) {
        }

        @Override
        public void onText(String text) {
        }
    };

    @Test
    @DisplayName("première demande d'un sujet préparé poste éteint : dossier créé, fait dit, outil servi")
    void createdBeforeTheFirstTool() {
        agentProvider.enqueueToolCall("bash", "command", "ls");
        agentProvider.enqueueFinal("ok");

        service.chatStreaming(userId, workspaceId, "on commence", listener);

        assertThat(folders).containsExactly("projet");
        assertThat(agentProvider.messageSnapshots.get(0)).contains("JAMAIS été créé").contains("vient de le créer");
        assertThat(agentProvider.lastRequest.system()).doesNotContain("JAMAIS été créé");
        assertThat(agentProvider.messageSnapshots.get(1)).doesNotContain("Dossier de projet introuvable");
        verify(governance).depositOnNewProjectQuietly(userId, workspaceId);
    }

    @Test
    @DisplayName("poste rallumé en cours de tour : l'outil crée le dossier, est rejoué, et porte le fait")
    void createdDuringTheTurn() {
        online = false;
        agentProvider.onTurn(() -> online = true);
        agentProvider.enqueueToolCall("bash", "command", "ls");
        agentProvider.enqueueFinal("ok");

        service.chatStreaming(userId, workspaceId, "on commence", listener);

        assertThat(agentProvider.messageSnapshots.get(0)).doesNotContain("Dossier du sujet");
        assertThat(agentProvider.messageSnapshots.get(1)).contains("vient de le créer").contains("ici");
        assertThat(folders).containsExactly("projet");
    }

    @Test
    @DisplayName("dossier déjà vu puis disparu : rien n'est créé, l'outil dit le fait exact")
    void goneIsSaidExactly() {
        when(audits.countFolderEvidence(any(), any(), any(), any(), any())).thenReturn(3L);
        agentProvider.enqueueToolCall("bash", "command", "ls");
        agentProvider.enqueueFinal("ok");

        service.chatStreaming(userId, workspaceId, "on continue", listener);

        assertThat(agentProvider.messageSnapshots.get(1)).contains("n'est PLUS à cet emplacement")
                .doesNotContain("JAMAIS été créé");
        assertThat(folders).isEmpty();
        verifyNoInteractions(governance);
    }

    @Test
    @DisplayName("mode plan : rien n'est créé, l'agent sait que le dossier n'a jamais existé")
    void planModeCreatesNothing() {
        agentProvider.enqueueToolCall("read_file", "path", "STATE.md");
        agentProvider.enqueueFinal("ok");

        service.chatStreaming(userId, workspaceId, "propose un plan", AgentTurnMode.ANSWER_PLAN, listener);

        assertThat(folders).isEmpty();
        assertThat(agentProvider.messageSnapshots.get(0)).contains("n'a JAMAIS été créé");
        assertThat(agentProvider.messageSnapshots.get(1)).doesNotContain("Dossier de projet introuvable");
        verifyNoInteractions(governance);
    }
}

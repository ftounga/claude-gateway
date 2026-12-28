package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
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
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.exec.RunnerConfirmationGate;
import fr.claudegateway.runner.exec.RunnerToolGateway;

/**
 * F-314 / SF-314-01 — le relevé daté dans la boucle : relance unique et commune avec F-304, total calculé par la
 * passerelle, bandeau si l'écart persiste, coupe-circuit. Données fictives.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AtelierChatServiceDatedCountTest {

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

    private StubAiAgentProvider agentProvider;
    private AtelierChatService service;

    private final UUID userId = UUID.randomUUID();
    private final UUID workspaceId = UUID.randomUUID();
    private final UUID hostId = UUID.randomUUID();
    private final fr.claudegateway.runner.channel.RunnerTarget runnerTarget =
            new fr.claudegateway.runner.channel.RunnerTarget(hostId, workspaceId, "projet");

    @Mock private fr.claudegateway.atelier.releve.DatedCountRepository counts;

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

        service.setMessageFactGate(new fr.claudegateway.atelier.factcheck.MessageFactGate(messageRepository, null,
                java.time.Clock.systemUTC(), true, 60, false, false));
        service.setDatedCounts(datedCounts(true));
        when(counts.save(any())).thenAnswer(i -> {
            stored.add(0, i.getArgument(0));
            return i.getArgument(0);
        });
        when(counts.findTop200ByUserIdAndHostIdAndTakenAtAfterOrderByTakenAtDesc(eq(userId), eq(hostId), any()))
                .thenAnswer(i -> List.copyOf(stored));

        when(confirmationGate.await(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            invocation.getArgument(3, Runnable.class).run();
            return new RunnerConfirmationGate.Outcome(RunnerConfirmationGate.Decision.ALLOW, null);
        });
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

    private void backgroundSupported(boolean supported) {
        when(runnerHostService.declaredCapabilities(hostId))
                .thenReturn(supported ? Set.of("files", "bash", "bash_background") : Set.of("files", "bash"));
    }


    private final java.util.List<fr.claudegateway.atelier.releve.DatedCount> stored = new java.util.ArrayList<>();

    private fr.claudegateway.atelier.releve.DatedCountService datedCounts(boolean enabled) {
        return new fr.claudegateway.atelier.releve.DatedCountService(counts, messageRepository,
                new fr.claudegateway.mcp.McpSecretFilter(),
                java.time.Clock.systemUTC(), enabled, 60, 5);
    }

    private static final String RELEVE = "{\"command\":\"./liste.sh\",\"releve\":{\"objet\":\"candidats à clore\","
            + "\"criteres\":\"date dépassée\"}}";

    private static String message(String body) {
        return "Voici :\n\n```message\nÀ : Paul\n" + body + "\n```";
    }

    private void listing(int lines) {
        String output = java.util.stream.IntStream.rangeClosed(1, lines).mapToObj(i -> "TICKET" + i)
                .collect(java.util.stream.Collectors.joining("\n"));
        when(runnerToolGateway.bash(any(), anyString(), eq("./liste.sh"), any(), anyLong(), any()))
                .thenReturn(new RunnerCallResult(true, "", false, 0, 12L, null, null, null, output, false));
    }

    private long relaunches() {
        return agentProvider.lastRequest.messages().stream()
                .filter(m -> String.valueOf(m).contains("[Contrôle des totaux de la gateway]")).count();
    }

    @Test
    void aHandCountRelaunchesThenTheRecordedTotalPassesWithoutBanner() {
        runnerWorkspace();
        backgroundSupported(false);
        listing(53);
        agentProvider.enqueueFinal(message("Il y a 75 candidats à clore."));
        agentProvider.enqueueToolCallWithObject("bash", RELEVE);
        agentProvider.enqueueFinal(message("Il y a 53 candidats à clore."));

        AtelierChatService.AtelierChatResult result = service.chat(userId, workspaceId, "préviens Paul");

        assertThat(result.reply()).isEqualTo(message("Il y a 53 candidats à clore."));
        assertThat(relaunches()).isEqualTo(1);
        assertThat(lastToolResultText()).startsWith("[Relevé enregistré] « candidats à clore » : 53, relevé le ")
                .contains("$ ./liste.sh");
        assertThat(stored).hasSize(1);
        assertThat(result.factCheck().at("/blocks/0/counts/0/status").asText()).isEqualTo("BACKED");
        assertThat(result.factCheck().at("/blocks/0/counts/0/releve/total").asInt()).isEqualTo(53);
    }

    @Test
    void anUncorrectedTotalIsMarkedAfterASingleRelaunch() {
        runnerWorkspace();
        backgroundSupported(false);
        agentProvider.enqueueFinal(message("Il y a 75 candidats à clore."));
        agentProvider.enqueueFinal(message("Il y a 75 candidats à clore."));

        AtelierChatService.AtelierChatResult result = service.chat(userId, workspaceId, "préviens Paul");

        assertThat(relaunches()).isEqualTo(1);
        assertThat(result.reply()).contains("**Total sans relevé**").contains("75 candidats");
        // La relance est commune avec celle des faits (F-304) : un seul message de contrôle.
        assertThat(agentProvider.lastRequest.messages().stream()
                .filter(m -> String.valueOf(m).contains("[Contrôle des faits de la gateway]")).count()).isEqualTo(1);
        assertThat(result.factCheck().at("/blocks/0/counts/0/status").asText()).isEqualTo("MISSING");
    }

    @Test
    void aTotalSaidByTheUserIsNeverQuestioned() {
        runnerWorkspace();
        backgroundSupported(false);
        agentProvider.enqueueFinal(message("Les 75 candidats sont prêts."));

        AtelierChatService.AtelierChatResult result =
                service.chat(userId, workspaceId, "dis à Paul que les 75 candidats sont prêts");

        assertThat(result.reply()).isEqualTo(message("Les 75 candidats sont prêts."));
        assertThat(relaunches()).isZero();
    }

    @Test
    void theSentMessagesSectionEndsTheReplyExceptInAJarvisThread() {
        Workspace workspace = runnerWorkspace();
        backgroundSupported(false);
        fr.claudegateway.atelier.releve.SentTotalsService sent =
                org.mockito.Mockito.mock(fr.claudegateway.atelier.releve.SentTotalsService.class);
        when(sent.sectionFor(eq(userId), eq(workspace), any(), eq("Voici."))).thenReturn("\n\nDéjà envoyé.");
        service.setSentTotals(sent);
        agentProvider.enqueueFinal("Voici.");
        assertThat(service.chat(userId, workspaceId, "relève").reply()).isEqualTo("Voici.\n\nDéjà envoyé.");

        org.mockito.Mockito.clearInvocations(sent);
        Workspace voice = org.mockito.Mockito.spy(workspace);
        when(voice.isJarvisThread()).thenReturn(true);
        when(workspaceService.requireOwned(userId, workspaceId)).thenReturn(voice);
        agentProvider.enqueueFinal("Voici.");
        assertThat(service.chat(userId, workspaceId, "relève").reply()).doesNotContain("Déjà envoyé");
        verify(sent, never()).sectionFor(any(), any(), any(), any());
    }

    @Test
    void theSwitchRestoresTheFormerBehaviour() {
        Workspace workspace = runnerWorkspace();
        backgroundSupported(false);
        AgentTool with = bashTool(workspace);
        assertThat(with.inputSchema().toString()).contains("releve");
        assertThat(with.description()).contains("TOTAUX D'UN MESSAGE");

        service.setDatedCounts(datedCounts(false));
        AgentTool off = bashTool(workspace);
        service.setDatedCounts(null);
        assertThat(off).isEqualTo(bashTool(workspace));
        assertThat(off.inputSchema().toString()).doesNotContain("releve");

        service.setDatedCounts(datedCounts(false));
        listing(3);
        agentProvider.enqueueToolCallWithObject("bash", RELEVE);
        agentProvider.enqueueFinal("Fait.");
        service.chat(userId, workspaceId, "liste");
        assertThat(lastToolResultText()).startsWith("$ ./liste.sh");
        assertThat(stored).isEmpty();
    }

    private AgentTool bashTool(Workspace workspace) {
        return service.buildTools(userId, workspace).stream().filter(t -> t.name().equals("bash")).findFirst().orElseThrow();
    }

    private String lastToolResultText() {
        AgentContentBlock.ToolResult found = null;
        for (AgentMessage message : agentProvider.lastRequest.messages()) {
            for (AgentContentBlock block : message.content()) {
                if (block instanceof AgentContentBlock.ToolResult result) {
                    found = result;
                }
            }
        }
        assertThat(found).as("aucun tool_result transmis au modèle").isNotNull();
        return found.content();
    }
}

package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import fr.claudegateway.agent.AgentTurnRequest;
import fr.claudegateway.agent.AiAgentProvider;
import fr.claudegateway.agent.StubAiAgentProvider;
import fr.claudegateway.byok.ByokKeyService;
import fr.claudegateway.quota.QuotaService;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.channel.RunnerTarget;

/**
 * F-301 / SF-301-01 — <b>un préfixe de consigne partagé</b> entre les terminaux d'un poste. Le bloc « Environnement »
 * (répertoire et état git du sujet) passe après les parties communes ; la consigne part en deux blocs de cache. Le
 * texte envoyé au modèle est le même, à ce paragraphe déplacé près.
 */
@ExtendWith(MockitoExtension.class)
class AtelierChatServiceSharedPrefixTest {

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

    private StubAiAgentProvider agentProvider;
    private AtelierChatService service;

    private final UUID userId = UUID.randomUUID();
    private final UUID hostId = UUID.randomUUID();
    private final UUID alarmId = UUID.randomUUID();
    private final UUID vulnId = UUID.randomUUID();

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
        subject(alarmId, "alarm4tech");
        subject(vulnId, "vulnman");
        when(runnerHostService.declaredShell(hostId)).thenReturn("bash");
        when(byokKeyService.resolveActiveApiKey(userId)).thenReturn(Optional.empty());
        lenient().when(quotaService.currentUsage(userId)).thenReturn(
                new fr.claudegateway.quota.UsageSnapshot(0L, 12_000_000L, 12_000_000L, null, null));
        lenient().when(messageRepository.findByWorkspaceIdAndUserIdOrderByCreatedAtAsc(any(), eq(userId)))
                .thenReturn(List.of());
        when(messageRepository.save(any(AtelierMessage.class))).thenAnswer(invocation -> {
            AtelierMessage saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(UUID.randomUUID());
            }
            return saved;
        });
        when(runnerToolGateway.listFiles(any(), any())).thenReturn(ok(""));
        // Chaque sujet a ses propres sources : CLAUDE.md, STATE.md, règles du sujet.
        when(runnerToolGateway.readFile(any(), any(), any())).thenAnswer(invocation -> {
            RunnerTarget target = invocation.getArgument(0);
            String path = invocation.getArgument(2);
            String subject = alarmId.equals(target.workspaceId()) ? "alarm4tech"
                    : vulnId.equals(target.workspaceId()) ? "vulnman" : "poste";
            return ok("Contenu de " + path + " pour " + subject + ".");
        });
    }

    private void subject(UUID id, String path) {
        Workspace ws = new Workspace();
        ws.setId(id);
        ws.setUserId(userId);
        ws.setName(path);
        ws.setSource(WorkspaceSource.ARCHIVE);
        ws.setExecutionTarget(WorkspaceExecutionTarget.RUNNER);
        ws.setHostId(hostId);
        ws.setProjectPath(path);
        lenient().when(workspaceService.requireOwned(userId, id)).thenReturn(ws);
    }

    private static RunnerCallResult ok(String content) {
        return new RunnerCallResult(true, content, false, null, 5L, null, null, null, "", false);
    }

    private AgentTurnRequest requestOf(UUID workspaceId) {
        agentProvider.enqueueFinal("fini");
        service.chat(userId, workspaceId, "bonjour");
        return agentProvider.lastRequest;
    }

    @Test
    @DisplayName("SF-301-01 : deux sujets du même poste ont une partie commune identique à l'octet")
    void twoSubjectsOfAHostShareTheirPrefix() {
        AgentTurnRequest alarm = requestOf(alarmId);
        AgentTurnRequest vuln = requestOf(vulnId);

        assertThat(alarm.systemCacheSplit()).isPositive();
        String alarmShared = alarm.system().substring(0, alarm.systemCacheSplit());
        String vulnShared = vuln.system().substring(0, vuln.systemCacheSplit());
        assertThat(alarmShared).isEqualTo(vulnShared);
        // Ce qui distingue les sujets est tout entier dans la partie propre au terminal.
        assertThat(alarmShared).doesNotContain(AtelierEnvironmentBlock.HEADER).doesNotContain("alarm4tech");
        String alarmOwn = alarm.system().substring(alarm.systemCacheSplit());
        assertThat(alarmOwn).startsWith(AtelierEnvironmentBlock.HEADER).contains("alarm4tech");
        assertThat(vuln.system().substring(vuln.systemCacheSplit())).contains("vulnman");
        // Le rôle reste la 1re phrase, les doctrines la suivent.
        assertThat(alarm.system()).startsWith("Tu es un assistant de développement");
        System.out.printf("SF-301-01 mesure : partie commune %d caractères, propre au terminal %d caractères%n",
                alarm.systemCacheSplit(), alarm.system().length() - alarm.systemCacheSplit());
    }

    @Test
    @DisplayName("SF-301-01 : même contenu — l'environnement remis après le rôle redonne l'ordre d'avant, même longueur")
    void theContentIsUnchangedOnlyTheEnvironmentMoved() {
        AgentTurnRequest alarm = requestOf(alarmId);
        String system = alarm.system();
        int split = alarm.systemCacheSplit();
        // L'environnement ouvre la partie propre au terminal, et n'apparaît qu'une fois.
        String env = system.substring(split, system.indexOf("\n\n", split) + 2);
        assertThat(env).startsWith(AtelierEnvironmentBlock.HEADER)
                .contains("Date du jour : " + LocalDate.now()).contains("alarm4tech");
        assertThat(system.indexOf(AtelierEnvironmentBlock.HEADER, split + 1)).isEqualTo(-1);
        // Ordre d'avant F-301 : rôle (1er paragraphe), environnement, puis le reste.
        int roleEnd = system.indexOf("\n\n") + 2;
        String withoutEnv = system.substring(0, alarm.systemCacheSplit())
                + system.substring(alarm.systemCacheSplit() + env.length());
        String before = withoutEnv.substring(0, roleEnd) + env + withoutEnv.substring(roleEnd);
        assertThat(before).hasSameSizeAs(system);
        assertThat(before.indexOf(env)).isEqualTo(roleEnd);
    }

    @Test
    @DisplayName("SF-301-01 : coupe-circuit à false — un seul bloc, comme avant")
    void theCircuitBreakerSendsASingleBlock() {
        service.setSharedSystemPrefix(false);

        AgentTurnRequest alarm = requestOf(alarmId);

        assertThat(alarm.systemCacheSplit()).isZero();
        assertThat(alarm.system()).contains(AtelierEnvironmentBlock.HEADER);
    }
}

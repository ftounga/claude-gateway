package fr.claudegateway.atelier.sujets;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.atelier.promptsource.PromptSourceFile;
import fr.claudegateway.atelier.promptsource.PromptSourceFileRepository;
import fr.claudegateway.atelier.promptsource.PromptSourceStore;
import fr.claudegateway.runner.audit.RunnerAudit;
import fr.claudegateway.runner.audit.RunnerAuditRepository;
import fr.claudegateway.runner.audit.RunnerAuditService;
import fr.claudegateway.runner.exec.RunnerTargets;
import fr.claudegateway.runner.host.RunnerHost;
import fr.claudegateway.runner.host.RunnerHostRepository;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/**
 * F-292 / SF-292-06 sur la base de test : ce qui prouve qu'un dossier a déjà été vu, et ce qui ne le prouve pas —
 * bean réel, requêtes réelles, isolation par compte, par sujet et par poste.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SubjectFolderFirstUseIntegrationTest {

    @Autowired private SubjectFolderFirstUse firstUse;
    @Autowired private UserRepository users;
    @Autowired private RunnerHostRepository hosts;
    @Autowired private WorkspaceService service;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private RunnerAuditService auditService;
    @Autowired private RunnerAuditRepository audits;
    @Autowired private PromptSourceFileRepository sources;

    private UUID alice;
    private UUID host;
    private Workspace subject;

    @BeforeEach
    void setUp() {
        alice = users.save(User.builder().email("f292-06-" + UUID.randomUUID() + "@example.com").emailVerified(true)
                .provider(AuthProvider.LOCAL).role(UserRole.USER).build()).getId();
        host = seedHost();
        // Le geste réel : le sujet est ouvert par l'API, poste éteint.
        UUID id = service.openOnHost(alice, host, "acces-outils", "Poste").getId();
        subject = workspaces.findByIdAndUserId(id, alice).orElseThrow();
    }

    private UUID seedHost() {
        return hosts.save(RunnerHost.builder().userId(alice).name("Poste " + UUID.randomUUID()).rootName("dev")
                .os("linux").shell("posix").elevated(false).lastSeenAt(OffsetDateTime.now()).build()).getId();
    }

    private void line(UUID userId, UUID workspaceId, UUID hostId, String tool, String outcome, String code) {
        audits.save(RunnerAudit.builder().userId(userId).workspaceId(workspaceId).hostId(hostId)
                .callId(UUID.randomUUID().toString()).tool(tool).outcome(outcome).errorCode(code).durationMs(1L)
                .build());
    }

    private void copy(String path) {
        sources.save(PromptSourceFile.builder().userId(alice).hostId(host).workspaceId(subject.getId()).path(path)
                .content("").digest("x").observedAt(OffsetDateTime.now()).build());
    }

    @Test
    @DisplayName("les échecs du premier tour, l'amorçage et les copies de la racine du poste ne prouvent rien")
    void noisyFirstTurnsProveNothing() {
        assertThat(firstUse.everSeen(alice, subject)).isFalse();
        line(alice, subject.getId(), host, "bash", "ERROR", "not_found");
        line(alice, subject.getId(), host, "read_file", "ERROR", "runner_unavailable");
        line(alice, subject.getId(), host, "bash", "TIMEOUT", "runner_timeout");
        line(alice, subject.getId(), host, "write_file", "DENIED", "denied");
        line(alice, subject.getId(), host, SubjectFolderOps.AUDIT_TOOL, "OK", null);
        auditService.recordBootstrap(alice, RunnerTargets.of(subject), "c", 1, 10L);
        copy(PromptSourceStore.HOST_GOVERNANCE_PATH);
        copy(PromptSourceStore.HOST_AGENTS_PATH + "/.claude/agents/relecteur.md");
        assertThat(firstUse.everSeen(alice, subject)).isFalse();
    }

    @Test
    @DisplayName("un appel abouti, ou refusé de l'intérieur du dossier, le prouve")
    void auditProves() {
        line(alice, subject.getId(), host, "read_file", "ERROR", "too_large");
        assertThat(firstUse.everSeen(alice, subject)).isTrue();
    }

    @Test
    @DisplayName("une copie d'un fichier du sujet le prouve")
    void promptSourceProves() {
        copy("STATE.md");
        assertThat(firstUse.everSeen(alice, subject)).isTrue();
    }

    @Test
    @DisplayName("le dossier constaté est retenu")
    void noteSeenIsRemembered() {
        firstUse.noteSeen(alice, subject);
        assertThat(firstUse.everSeen(alice, subject)).isTrue();
    }

    @Test
    @DisplayName("isolation : la preuve d'un autre compte, d'un autre sujet ou d'un autre poste ne compte pas")
    void isolation() {
        line(UUID.randomUUID(), subject.getId(), host, "bash", "OK", null);
        line(alice, UUID.randomUUID(), host, "bash", "OK", null);
        line(alice, subject.getId(), seedHost(), "bash", "OK", null);
        assertThat(firstUse.everSeen(alice, subject)).isFalse();
    }
}

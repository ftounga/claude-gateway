package fr.claudegateway.atelier.sujets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import fr.claudegateway.atelier.RunnerShell;
import fr.claudegateway.runner.audit.RunnerAuditService;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.channel.RunnerErrorCodes;
import fr.claudegateway.runner.channel.RunnerTarget;
import fr.claudegateway.runner.exec.RunnerToolGateway;
import fr.claudegateway.runner.host.RunnerHost;
import fr.claudegateway.runner.host.RunnerHostRepository;

/** Les dossiers des sujets sur le poste (F-292 / SF-292-01) : liste blanche, commandes par shell, issues. */
class SubjectFolderOpsTest {

    private final UUID userId = UUID.randomUUID();
    private final UUID hostId = UUID.randomUUID();
    private final RunnerTarget root = new RunnerTarget(hostId, UUID.randomUUID(), "");
    private RunnerToolGateway gateway;
    private RunnerAuditService audit;
    private RunnerHostRepository hosts;
    private SubjectFolderOps ops;

    @BeforeEach
    void setUp() {
        gateway = mock(RunnerToolGateway.class);
        audit = mock(RunnerAuditService.class);
        hosts = mock(RunnerHostRepository.class);
        ops = new SubjectFolderOps(gateway, audit, hosts);
        when(hosts.findByIdAndUserId(hostId, userId)).thenReturn(Optional.empty());
    }

    private static RunnerCallResult ok(String out) {
        return new RunnerCallResult(true, out, false, 0, 5L, null, null, null, "", false);
    }

    private void shell(String declared) {
        RunnerHost host = new RunnerHost();
        host.setShell(declared);
        when(hosts.findByIdAndUserId(hostId, userId)).thenReturn(Optional.of(host));
    }

    @Test
    @DisplayName("Liste blanche : noms simples acceptés, quotes, remontées, absolus et racine refusés")
    void whitelist() {
        assertThat(SubjectFolderOps.safePath("pentests")).contains("pentests");
        assertThat(SubjectFolderOps.safePath("pentests/opera")).contains("pentests/opera");
        assertThat(SubjectFolderOps.safePath("Données clients 2026")).contains("Données clients 2026");
        assertThat(SubjectFolderOps.safePath("a\\b")).contains("a/b");
        assertThat(SubjectFolderOps.safePath("")).isEmpty();
        assertThat(SubjectFolderOps.safePath("../x")).isEmpty();
        assertThat(SubjectFolderOps.safePath("/etc")).isEmpty();
        assertThat(SubjectFolderOps.safePath("x'; rm -rf ~; '")).isEmpty();
        assertThat(SubjectFolderOps.safePath("a\"b")).isEmpty();
        assertThat(SubjectFolderOps.safePath("a$(id)")).isEmpty();
        assertThat(SubjectFolderOps.safePath("a&b")).isEmpty();
        assertThat(SubjectFolderOps.safePath(".cache")).isEmpty();
        assertThat(SubjectFolderOps.safePath("fin.")).isEmpty();
    }

    @Test
    @DisplayName("Création : commande posix par défaut, à la racine, journalisée ; issue lue au marqueur")
    void ensureFolderPosix() {
        when(gateway.bash(eq(root), anyString(), anyString(), isNull(), anyLong(), isNull())).thenReturn(ok("CG_DONE\n"));

        assertThat(ops.ensureFolder(userId, root, "pentests")).isEqualTo(SubjectFolderOps.Outcome.DONE);

        ArgumentCaptor<String> command = ArgumentCaptor.forClass(String.class);
        verify(gateway).bash(eq(root), anyString(), command.capture(), isNull(), anyLong(), isNull());
        assertThat(command.getValue()).contains("mkdir -p -- 'pentests'").contains("[ -d 'pentests' ]");
        verify(audit).recordCall(eq(userId), eq(root), anyString(), eq("subject_folder"), eq("mkdir pentests"), any());
    }

    @Test
    @DisplayName("Création : PowerShell et cmd reçoivent leur propre syntaxe")
    void ensureFolderOtherShells() {
        assertThat(SubjectFolderOps.mkdirCommand(RunnerShell.POWERSHELL, "a/b"))
                .contains("New-Item -ItemType Directory -Force -Path 'a/b'");
        assertThat(SubjectFolderOps.mkdirCommand(RunnerShell.CMD, "a/b")).contains("mkdir \"a\\b\"");
        shell("powershell");
        when(gateway.bash(eq(root), anyString(), anyString(), isNull(), anyLong(), isNull()))
                .thenReturn(ok("CG_ALREADY"));
        assertThat(ops.ensureFolder(userId, root, "a")).isEqualTo(SubjectFolderOps.Outcome.ALREADY);
        ArgumentCaptor<String> command = ArgumentCaptor.forClass(String.class);
        verify(gateway).bash(eq(root), anyString(), command.capture(), isNull(), anyLong(), isNull());
        assertThat(command.getValue()).startsWith("if (Test-Path");
    }

    @Test
    @DisplayName("Un chemin hors liste blanche n'atteint jamais le poste")
    void invalidPathNeverSent() {
        assertThat(ops.ensureFolder(userId, root, "x'; rm -rf ~")).isEqualTo(SubjectFolderOps.Outcome.FAILED);
        assertThat(ops.move(userId, root, "a", "a/sous")).isEqualTo(SubjectFolderOps.Outcome.FAILED);
        assertThat(ops.move(userId, root, "a", "a")).isEqualTo(SubjectFolderOps.Outcome.FAILED);
        verify(gateway, never()).bash(any(), anyString(), anyString(), any(), anyLong(), any());
    }

    @Test
    @DisplayName("Déplacement : jamais d'écrasement, source absente dite, parent créé")
    void move() {
        String posix = SubjectFolderOps.moveCommand(RunnerShell.POSIX, "pentest-opera", "pentests/opera");
        assertThat(posix).contains("[ -e 'pentests/opera' ]").contains("CG_TARGET_EXISTS")
                .contains("mkdir -p -- 'pentests'").contains("mv -- 'pentest-opera' 'pentests/opera'")
                .doesNotContain("rm ");
        assertThat(SubjectFolderOps.moveCommand(RunnerShell.POWERSHELL, "a", "b"))
                .contains("Move-Item -LiteralPath 'a' -Destination 'b'").doesNotContain("New-Item");
        assertThat(SubjectFolderOps.moveCommand(RunnerShell.CMD, "a", "c/b")).contains("move \"a\" \"c\\b\"");

        when(gateway.bash(eq(root), anyString(), anyString(), isNull(), anyLong(), isNull()))
                .thenReturn(ok("CG_TARGET_EXISTS"), ok("CG_SOURCE_MISSING"), ok("CG_DONE"), ok("rien"));
        assertThat(ops.move(userId, root, "a", "b")).isEqualTo(SubjectFolderOps.Outcome.TARGET_EXISTS);
        assertThat(ops.move(userId, root, "a", "b")).isEqualTo(SubjectFolderOps.Outcome.SOURCE_MISSING);
        assertThat(ops.move(userId, root, "a", "b")).isEqualTo(SubjectFolderOps.Outcome.DONE);
        assertThat(ops.move(userId, root, "a", "b")).isEqualTo(SubjectFolderOps.Outcome.FAILED);
    }

    @Test
    @DisplayName("Poste injoignable ≠ refus ; une exception ne remonte pas")
    void unreachable() {
        when(gateway.bash(eq(root), anyString(), anyString(), isNull(), anyLong(), isNull()))
                .thenReturn(RunnerCallResult.backendError(RunnerErrorCodes.RUNNER_UNAVAILABLE),
                        RunnerCallResult.backendError(RunnerErrorCodes.UNSUPPORTED_TOOL))
                .thenThrow(new IllegalStateException("boom"));
        assertThat(ops.ensureFolder(userId, root, "a")).isEqualTo(SubjectFolderOps.Outcome.UNREACHABLE);
        assertThat(ops.ensureFolder(userId, root, "a")).isEqualTo(SubjectFolderOps.Outcome.FAILED);
        assertThat(ops.ensureFolder(userId, root, "a")).isEqualTo(SubjectFolderOps.Outcome.FAILED);
    }
}

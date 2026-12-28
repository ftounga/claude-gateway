package fr.claudegateway.runner.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.atelier.permission.AtelierPermissionService;
import fr.claudegateway.atelier.permission.PermissionEffect;
import fr.claudegateway.mcp.McpSecretFilter;
import fr.claudegateway.push.PushNotificationService;
import fr.claudegateway.runner.RunnerStatusService;
import fr.claudegateway.runner.RunnerStatusService.RunnerStatus;
import fr.claudegateway.runner.audit.RunnerAuditOutcome;
import fr.claudegateway.runner.audit.RunnerAuditService;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.exec.RunnerToolGateway;
import fr.claudegateway.runner.host.RunnerHostService;

/**
 * La file de commandes du poste (F-284 / SF-284-02) : politique, validation, répartition, issue, bornes.
 * Le dépôt est simulé en mémoire, transitions conditionnelles comprises.
 */
class HostCommandServiceTest {

    private final UUID userId = UUID.randomUUID();
    private final UUID hostId = UUID.randomUUID();
    private final Map<UUID, HostCommand> rows = new HashMap<>();

    private HostCommandRepository repository;
    private WorkspaceRepository workspaceRepository;
    private WorkspaceService workspaceService;
    private AtelierPermissionService permissionService;
    private RunnerHostService hostService;
    private RunnerStatusService statusService;
    private RunnerToolGateway gateway;
    private RunnerAuditService auditService;
    private HostCommandService service;
    private Workspace project;
    private Workspace hostTerminal;
    private Set<String> caps;
    private boolean connected;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        repository = mock(HostCommandRepository.class);
        workspaceRepository = mock(WorkspaceRepository.class);
        workspaceService = mock(WorkspaceService.class);
        permissionService = mock(AtelierPermissionService.class);
        hostService = mock(RunnerHostService.class);
        statusService = mock(RunnerStatusService.class);
        gateway = mock(RunnerToolGateway.class);
        auditService = mock(RunnerAuditService.class);
        ObjectProvider<PushNotificationService> push = mock(ObjectProvider.class);

        project = Workspace.builder().id(UUID.randomUUID()).userId(userId).name("diag").hostId(hostId)
                .projectPath("diag").executionTarget(WorkspaceExecutionTarget.RUNNER).build();
        hostTerminal = Workspace.builder().id(UUID.randomUUID()).userId(userId).name("Terminal").hostId(hostId)
                .projectPath("").executionTarget(WorkspaceExecutionTarget.RUNNER).agentAskBeforeBash(true).build();
        when(workspaceRepository.findByIdAndUserId(project.getId(), userId)).thenReturn(Optional.of(project));
        when(workspaceRepository.findByIdAndUserId(hostTerminal.getId(), userId)).thenReturn(Optional.of(hostTerminal));
        when(workspaceService.openHostTerminal(userId, hostId)).thenReturn(hostTerminal);
        when(permissionService.ruleFor(any(), any(), anyString(), anyString())).thenReturn(Optional.empty());
        caps = Set.of("files", "bash", "shell_choice", "shell_posix", "shell_powershell");
        when(hostService.declaredCapabilities(hostId)).thenAnswer(inv -> caps);
        connected = true;
        when(statusService.hostStatus(userId, hostId)).thenAnswer(inv ->
                new RunnerStatus(connected, true, null, "posix", hostId, "PC", "racine", false));

        when(repository.save(any(HostCommand.class))).thenAnswer(inv -> {
            HostCommand c = inv.getArgument(0);
            rows.put(c.getId(), c);
            return c;
        });
        when(repository.findByIdAndUserId(any(), eq(userId)))
                .thenAnswer(inv -> Optional.ofNullable(rows.get((UUID) inv.getArgument(0))));
        when(repository.findById(any())).thenAnswer(inv -> Optional.ofNullable(rows.get((UUID) inv.getArgument(0))));
        when(repository.findByIdAndUserIdAndHostId(any(), eq(userId), eq(hostId)))
                .thenAnswer(inv -> Optional.ofNullable(rows.get((UUID) inv.getArgument(0))));
        when(repository.transition(any(), eq(userId), any(), any(), any())).thenAnswer(inv -> {
            HostCommand c = rows.get((UUID) inv.getArgument(0));
            if (c == null || c.getStatus() != inv.getArgument(2)) {
                return 0;
            }
            c.setStatus(inv.getArgument(3));
            c.setDecidedAt(inv.getArgument(4));
            return 1;
        });

        service = new HostCommandService(repository, workspaceRepository, workspaceService, permissionService,
                hostService, statusService, gateway, auditService, new McpSecretFilter(), push, 600_000L, 2);
    }

    @AfterEach
    void tearDown() {
        service.shutdown();
    }

    private HostCommandService.Submission submission(UUID projectId, String command, String shell) {
        return new HostCommandService.Submission(userId, hostId, projectId, command, shell, null, null,
                HostCommandOrigin.REST, "test");
    }

    // ------------------------------------------------------------------ politique

    @Test
    void unProjetSansPorteMetLaCommandeEnFile() {
        stubRunner(new RunnerCallResult(true, "", false, 0, 12L, null, null, null, "ok\n", false));
        HostCommand c = service.submit(submission(project.getId(), "echo ok", "posix"));

        assertThat(c.getWorkspaceId()).isEqualTo(project.getId());
        assertThat(c.getShell()).isEqualTo("posix");
        assertThat(c.getStatus()).isIn(HostCommandStatus.EN_ATTENTE, HostCommandStatus.EN_COURS,
                HostCommandStatus.FAITE);
        assertThat(c.getExpiresAt()).isNotNull();
    }

    @Test
    void sansProjetLaPolitiqueEstCelleDuTerminalDuPoste() {
        HostCommand c = service.submit(submission(null, "Get-Date", "pwsh"));

        assertThat(c.getWorkspaceId()).isEqualTo(hostTerminal.getId());
        assertThat(c.getShell()).isEqualTo("powershell");
        assertThat(c.getStatus()).isEqualTo(HostCommandStatus.EN_ATTENTE_APPROBATION);
        verify(gateway, never()).bashInShell(any(), anyString(), anyString(), any(), anyLong());
    }

    @Test
    void uneRegleDenyRefuseSansRienEnvoyer() {
        when(permissionService.ruleFor(userId, project.getId(), "bash", "rm -rf x"))
                .thenReturn(Optional.of(PermissionEffect.DENY));
        HostCommand c = service.submit(submission(project.getId(), "rm -rf x", null));

        assertThat(c.getStatus()).isEqualTo(HostCommandStatus.REFUSEE);
        verify(auditService).recordDenied(eq(userId), any(), anyString(), eq(HostCommandService.AUDIT_TOOL),
                anyString(), eq(RunnerAuditOutcome.DENIED));
        verify(gateway, never()).bashInShell(any(), anyString(), anyString(), any(), anyLong());
    }

    @Test
    void uneRegleAllowLeveLaPorteDuTerminal() {
        when(permissionService.ruleFor(userId, hostTerminal.getId(), "bash", "hostname"))
                .thenReturn(Optional.of(PermissionEffect.ALLOW));
        HostCommand c = service.submit(submission(null, "hostname", null));

        assertThat(c.getStatus()).isNotEqualTo(HostCommandStatus.EN_ATTENTE_APPROBATION);
    }

    // ------------------------------------------------------------------ validation

    @Test
    void refuseCommandeVideTropLongueShellInconnuOuAbsent() {
        assertThatThrownBy(() -> service.submit(submission(project.getId(), "  ", null)))
                .isInstanceOf(HostCommandException.class);
        assertThatThrownBy(() -> service.submit(submission(project.getId(), "x".repeat(9000), null)))
                .isInstanceOf(HostCommandException.class);
        assertThatThrownBy(() -> service.submit(submission(project.getId(), "ls", "zsh")))
                .hasMessageContaining("Shell inconnu");
        assertThatThrownBy(() -> service.submit(submission(project.getId(), "dir", "cmd")))
                .hasMessageContaining("cmd n'est pas disponible").hasMessageContaining("posix, powershell");
        assertThat(rows).isEmpty();
    }

    @Test
    void refuseUnProjetDUnAutrePoste() {
        Workspace other = Workspace.builder().id(UUID.randomUUID()).userId(userId).hostId(UUID.randomUUID())
                .executionTarget(WorkspaceExecutionTarget.RUNNER).build();
        when(workspaceRepository.findByIdAndUserId(other.getId(), userId)).thenReturn(Optional.of(other));
        assertThatThrownBy(() -> service.submit(submission(other.getId(), "ls", null)))
                .hasMessageContaining("pas rattaché à ce poste");
        assertThatThrownBy(() -> service.submit(submission(UUID.randomUUID(), "ls", null)))
                .hasMessageContaining("Projet introuvable");
    }

    // ------------------------------------------------------------------ répartition

    @Test
    void unRunnerAncienLaisseLaCommandeEnAttenteAvecLeMessageDeMiseAJour() {
        caps = Set.of("files", "bash");
        HostCommand c = queued();
        service.dispatchOne(c);

        assertThat(rows.get(c.getId()).getStatus()).isEqualTo(HostCommandStatus.EN_ATTENTE);
        assertThat(rows.get(c.getId()).getNotice()).contains("Mettez à jour le runner");
        verify(gateway, never()).bashInShell(any(), anyString(), anyString(), any(), anyLong());
    }

    @Test
    void unPosteHorsLigneLaisseLaCommandeEnAttente() {
        connected = false;
        HostCommand c = queued();
        service.dispatchOne(c);

        assertThat(rows.get(c.getId()).getStatus()).isEqualTo(HostCommandStatus.EN_ATTENTE);
        assertThat(rows.get(c.getId()).getNotice()).contains("hors ligne");
    }

    @Test
    void unPosteSansBashFaitEchouerLaCommande() {
        caps = Set.of("files", "shell_choice");
        HostCommand c = queued();
        service.dispatchOne(c);

        assertThat(rows.get(c.getId()).getStatus()).isEqualTo(HostCommandStatus.ECHEC);
        assertThat(rows.get(c.getId()).getErrorMessage()).contains("--no-bash");
    }

    @Test
    void laCommandePartAuRunnerEtRevientFaiteAvecSortieCodeEtDuree() {
        stubRunner(new RunnerCallResult(true, "", false, 3, 42L, null, null, null,
                "ligne\nclé sk-ant-api03-abcDEF123456789xyz\n", false));
        HostCommand c = queued();
        service.dispatchOne(c);

        HostCommand done = await(c.getId());
        assertThat(done.getStatus()).isEqualTo(HostCommandStatus.FAITE);
        assertThat(done.getExitCode()).isEqualTo(3);
        assertThat(done.getDurationMs()).isEqualTo(42L);
        assertThat(done.getOutput()).contains("ligne").doesNotContain("sk-ant-api03")
                .contains(McpSecretFilter.MASK);
        verify(gateway).bashInShell(any(), eq("hc-" + c.getId()), eq("echo ok"), eq("posix"), anyLong());
        verify(auditService).recordCall(eq(userId), any(), eq("hc-" + c.getId()),
                eq(HostCommandService.AUDIT_TOOL), eq("[REST test] echo ok"), any());
    }

    @Test
    void unEchecDuRunnerEstRangeEnEchec() {
        stubRunner(RunnerCallResult.backendError("runner_unavailable", "Poste injoignable."));
        HostCommand c = queued();
        service.dispatchOne(c);

        HostCommand failed = await(c.getId());
        assertThat(failed.getStatus()).isEqualTo(HostCommandStatus.ECHEC);
        assertThat(failed.getErrorMessage()).isEqualTo("Poste injoignable.");
    }

    @Test
    void laPriseEstAtomique() {
        HostCommand c = queued();
        rows.get(c.getId()).setStatus(HostCommandStatus.ANNULEE);
        HostCommand stale = HostCommand.builder().id(c.getId()).userId(userId).hostId(hostId)
                .workspaceId(project.getId()).status(HostCommandStatus.EN_ATTENTE).command("echo ok")
                .shell("posix").timeoutMs(1000).build();
        service.dispatchOne(stale);

        assertThat(rows.get(c.getId()).getStatus()).isEqualTo(HostCommandStatus.ANNULEE);
        verify(gateway, never()).bashInShell(any(), anyString(), anyString(), any(), anyLong());
    }

    @Test
    void uneAttenteEchueExpireSansRienEnvoyer() {
        HostCommand c = queued();
        rows.get(c.getId()).setExpiresAt(OffsetDateTime.now().minusSeconds(1));
        service.dispatchOne(rows.get(c.getId()));

        assertThat(rows.get(c.getId()).getStatus()).isEqualTo(HostCommandStatus.EXPIREE);
        verify(auditService).recordDenied(eq(userId), any(), anyString(), anyString(), anyString(),
                eq(RunnerAuditOutcome.TIMEOUT));
    }

    @Test
    void uneExecutionSansNouvellesEstLueEnEchec() {
        HostCommand c = queued();
        HostCommand row = rows.get(c.getId());
        row.setStatus(HostCommandStatus.EN_COURS);
        row.setStartedAt(OffsetDateTime.now().minusHours(1));
        assertThat(service.find(userId, c.getId()).orElseThrow().getStatus()).isEqualTo(HostCommandStatus.ECHEC);
    }

    // ------------------------------------------------------------------ gestes humains

    @Test
    void approuverMetEnFileEtUneSecondeApprobationEstUnConflit() {
        HostCommand c = service.submit(submission(null, "Get-Date", "powershell"));
        connected = false;
        HostCommand approved = service.approve(userId, hostId, c.getId());

        assertThat(approved.getStatus()).isEqualTo(HostCommandStatus.EN_ATTENTE);
        assertThatThrownBy(() -> service.approve(userId, hostId, c.getId()))
                .isInstanceOf(HostCommandException.class).hasMessageContaining("n'attend plus");
        assertThatThrownBy(() -> service.deny(userId, hostId, c.getId())).isInstanceOf(HostCommandException.class);
    }

    @Test
    void refuserEtAnnulerNEnvoientRien() {
        HostCommand a = service.submit(submission(null, "Get-Date", null));
        assertThat(service.deny(userId, hostId, a.getId()).getStatus()).isEqualTo(HostCommandStatus.REFUSEE);
        HostCommand b = service.submit(submission(null, "Get-Date", null));
        assertThat(service.cancel(userId, hostId, b.getId()).getStatus()).isEqualTo(HostCommandStatus.ANNULEE);
        assertThatThrownBy(() -> service.cancel(userId, hostId, b.getId())).isInstanceOf(HostCommandException.class);
        verify(gateway, never()).bashInShell(any(), anyString(), anyString(), any(), anyLong());
    }

    @Test
    void uneCommandeDAutruiEstIntrouvable() {
        HostCommand c = service.submit(submission(null, "Get-Date", null));
        UUID intrus = UUID.randomUUID();
        assertThat(service.find(intrus, c.getId())).isEmpty();
        assertThatThrownBy(() -> service.approve(intrus, hostId, c.getId())).isInstanceOf(HostCommandException.class);
    }

    // ------------------------------------------------------------------ bornes

    @Test
    void laSortieEstBorneeProprementDebutEtFin() {
        String raw = "D".repeat(25_000) + "M".repeat(10_000) + "F".repeat(10_000);
        HostCommandService.Bounded b = HostCommandService.bound(raw);

        assertThat(b.cut()).isTrue();
        assertThat(b.text()).startsWith("D".repeat(20_000)).endsWith("F".repeat(10_000))
                .contains("[15000 caractères omis]");
        assertThat(HostCommandService.bound("court").cut()).isFalse();
    }

    @Test
    void unPosteSupprimeCloSaCommandeSansBloquerLaFile() {
        UUID goneHost = UUID.randomUUID();
        HostCommand orphan = queued();
        orphan.setHostId(goneHost);
        orphan.setCreatedAt(OffsetDateTime.now().minusMinutes(5));
        HostCommand next = queued();
        when(statusService.hostStatus(userId, goneHost))
                .thenThrow(new fr.claudegateway.runner.host.RunnerHostNotFoundException("Poste introuvable : " + goneHost));
        when(repository.findByStatusOrderByCreatedAtAsc(eq(HostCommandStatus.EN_ATTENTE_APPROBATION), any()))
                .thenReturn(java.util.List.of());
        when(repository.findByStatusOrderByCreatedAtAsc(eq(HostCommandStatus.EN_ATTENTE), any()))
                .thenReturn(java.util.List.of(orphan, next));
        stubRunner(new RunnerCallResult(true, "", false, 0, 5L, null, null, null, "ok\n", false));

        service.dispatch();

        assertThat(rows.get(orphan.getId()).getStatus()).isEqualTo(HostCommandStatus.ECHEC);
        assertThat(rows.get(orphan.getId()).getErrorCode()).isEqualTo("host_not_found");
        assertThat(await(next.getId()).getStatus()).isEqualTo(HostCommandStatus.FAITE);
    }

    // ------------------------------------------------------------------ outils

    private HostCommand queued() {
        HostCommand c = HostCommand.builder().id(UUID.randomUUID()).userId(userId).hostId(hostId)
                .workspaceId(project.getId()).origin(HostCommandOrigin.REST).clientLabel("test").command("echo ok")
                .shell("posix").timeoutMs(120_000).queueTimeoutMs(3_600_000).status(HostCommandStatus.EN_ATTENTE)
                .createdAt(OffsetDateTime.now()).expiresAt(OffsetDateTime.now().plusHours(1)).build();
        rows.put(c.getId(), c);
        return c;
    }

    private void stubRunner(RunnerCallResult result) {
        when(gateway.bashInShell(any(), anyString(), anyString(), any(), anyLong())).thenReturn(result);
        when(gateway.bashInShell(any(), anyString(), anyString(), isNull(), anyLong())).thenReturn(result);
    }

    private HostCommand await(UUID id) {
        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < deadline && !rows.get(id).getStatus().terminal()) {
            try {
                Thread.sleep(20);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        return rows.get(id);
    }

    @Test
    void laPremiereCommandeDunSujetPrepareEteintEstRejoueeApresLaCreationDuDossier() {
        // F-292 / SF-292-06
        var firstUse = org.mockito.Mockito.mock(fr.claudegateway.atelier.sujets.SubjectFolderFirstUse.class);
        service.setSubjectFolderFirstUse(firstUse);
        RunnerCallResult missing = RunnerCallResult.backendError("not_found", "Dossier de projet introuvable : x");
        RunnerCallResult replayed = new RunnerCallResult(true, "", false, 0, 12L, null, null, null, "ok\n", false);
        stubRunner(missing);
        when(firstUse.rescue(eq(userId), eq(project), any(), eq(missing), eq(true), any())).thenReturn(
                new fr.claudegateway.atelier.sujets.SubjectFolderFirstUse.Rescue(
                        fr.claudegateway.atelier.sujets.SubjectFolderFirstUse.State.CREATED, replayed, "note"));
        HostCommand c = queued();
        c.setStatus(HostCommandStatus.EN_COURS);

        service.run(c.getId(), userId);

        assertThat(rows.get(c.getId()).getStatus()).isEqualTo(HostCommandStatus.FAITE);
    }
}

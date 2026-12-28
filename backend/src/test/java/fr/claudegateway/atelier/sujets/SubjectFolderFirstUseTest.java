package fr.claudegateway.atelier.sujets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.promptsource.PromptSourceFileRepository;
import fr.claudegateway.atelier.repoindex.RepoIndexPathRepository;
import fr.claudegateway.governance.GovernanceDepositService;
import fr.claudegateway.governance.GovernanceDepositedFileRepository;
import fr.claudegateway.runner.audit.RunnerAuditRepository;
import fr.claudegateway.runner.audit.RunnerAuditService;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.channel.RunnerErrorCodes;
import fr.claudegateway.runner.channel.RunnerTarget;
import fr.claudegateway.runner.exec.RunnerTargets;
import fr.claudegateway.runner.exec.RunnerToolGateway;
import fr.claudegateway.runner.host.RunnerHostRepository;

/**
 * F-292 / SF-292-06 — le dossier d'un sujet préparé poste éteint. Le poste est simulé par l'ensemble de ses dossiers et
 * répond comme {@code ProjectScopes} : même code, même message.
 */
class SubjectFolderFirstUseTest {

    private static final String PATH = "acces-outils";

    private final UUID userId = UUID.randomUUID();
    private final UUID hostId = UUID.randomUUID();
    private final Set<String> folders = new HashSet<>();
    private final RunnerToolGateway gateway = mock(RunnerToolGateway.class);
    private final RunnerAuditService audit = mock(RunnerAuditService.class);
    private final RunnerAuditRepository audits = mock(RunnerAuditRepository.class);
    private final PromptSourceFileRepository sources = mock(PromptSourceFileRepository.class);
    private final RepoIndexPathRepository index = mock(RepoIndexPathRepository.class);
    private final GovernanceDepositedFileRepository deposited = mock(GovernanceDepositedFileRepository.class);
    private final GovernanceDepositService governance = mock(GovernanceDepositService.class);
    private Workspace subject;
    private SubjectFolderFirstUse firstUse;

    @BeforeEach
    void setUp() {
        SubjectFolderOps ops = new SubjectFolderOps(gateway, audit, mock(RunnerHostRepository.class));
        firstUse = new SubjectFolderFirstUse(gateway, ops, audit, audits, sources, index, deposited, governance);
        subject = Workspace.builder().id(UUID.randomUUID()).userId(userId).name(PATH).hostId(hostId)
                .projectPath(PATH).executionTarget(WorkspaceExecutionTarget.RUNNER).build();
        when(gateway.listFiles(any(), anyString())).thenAnswer(i -> answer(i.getArgument(0)));
        when(gateway.bash(any(), anyString(), anyString(), any(), anyLong(), any())).thenAnswer(i -> {
            assertThat(i.<RunnerTarget>getArgument(0).safeProjectPath()).isEmpty(); // à la racine du poste
            assertThat(i.<String>getArgument(2)).contains("mkdir").doesNotContain("rm ");
            folders.add(PATH);
            return ok("CG_DONE");
        });
    }

    private static RunnerCallResult ok(String content) {
        return new RunnerCallResult(true, content, false, 0, 1L, null, null, null, "", false);
    }

    private RunnerCallResult answer(RunnerTarget target) {
        return folders.contains(target.safeProjectPath()) ? ok("")
                : RunnerCallResult.backendError("not_found", "Dossier de projet introuvable : "
                        + target.safeProjectPath());
    }

    private SubjectFolderFirstUse.Rescue rescue(RunnerCallResult first, boolean mayCreate, AtomicInteger retries) {
        RunnerTarget target = RunnerTargets.of(subject);
        return firstUse.rescue(userId, subject, target, first, mayCreate, () -> {
            retries.incrementAndGet();
            return answer(target);
        });
    }

    private void everSeen() {
        when(audits.countFolderEvidence(any(), any(), any(), any(), any())).thenReturn(1L);
    }

    @Test
    @DisplayName("cas réel : sujet créé poste éteint → dossier créé, gouvernance rejouée pour lui seul, fait juste")
    void createdOnFirstUse() {
        SubjectFolderFirstUse.Rescue rescue = firstUse.prepare(userId, subject, true);

        assertThat(rescue.state()).isEqualTo(SubjectFolderFirstUse.State.CREATED);
        assertThat(folders).containsExactly(PATH);
        assertThat(rescue.note()).contains("JAMAIS été créé").contains("VIDE").contains("Rien n'a disparu")
                .doesNotContain("n'est PLUS");
        verify(governance, times(1)).depositOnNewProjectQuietly(userId, subject.getId());
        verify(audit).recordCall(eq(userId), any(), anyString(), eq(SubjectFolderFirstUse.SEEN_TOOL), eq(PATH), any());
    }

    @Test
    @DisplayName("poste rallumé pendant le tour : l'outil refusé est rejoué après la création")
    void toolReplayedAfterCreation() {
        AtomicInteger retries = new AtomicInteger();
        SubjectFolderFirstUse.Rescue rescue = rescue(answer(RunnerTargets.of(subject)), true, retries);

        assertThat(rescue.state()).isEqualTo(SubjectFolderFirstUse.State.CREATED);
        assertThat(rescue.result().ok()).isTrue();
        assertThat(rescue.note()).contains("vient de le créer");
    }

    @Test
    @DisplayName("dossier déjà vu puis absent : rien n'est créé, et le message ne dit pas « jamais créé »")
    void goneIsNeverRecreated() {
        everSeen();
        SubjectFolderFirstUse.Rescue rescue = rescue(answer(RunnerTargets.of(subject)), true, new AtomicInteger());

        assertThat(rescue.state()).isEqualTo(SubjectFolderFirstUse.State.GONE);
        assertThat(folders).isEmpty();
        assertThat(rescue.result().ok()).isFalse();
        assertThat(rescue.result().errorMessage()).contains("n'est PLUS à cet emplacement").contains("renommé")
                .doesNotContain("JAMAIS");
        assertThat(firstUse.userMessage(userId, subject)).contains("n'est plus à cet emplacement");
        verify(gateway, never()).bash(any(), anyString(), anyString(), any(), anyLong(), any());
        verifyNoInteractions(governance);
    }

    @Test
    @DisplayName("chacune des quatre preuves suffit à ne rien créer, sans aller-retour au poste")
    void eachEvidenceIsEnough() {
        when(sources.countSubjectCopies(userId, subject.getId(), hostId)).thenReturn(1L, 0L, 0L);
        when(index.existsByUserIdAndWorkspaceIdAndHostId(userId, subject.getId(), hostId)).thenReturn(true, false);
        when(deposited.existsByUserIdAndHostIdAndWorkspaceId(userId, hostId, subject.getId())).thenReturn(true);
        for (int i = 0; i < 3; i++) {
            assertThat(firstUse.prepare(userId, subject, true).note()).isEmpty();
        }
        everSeen();
        assertThat(firstUse.prepare(userId, subject, true).note()).isEmpty();
        verifyNoInteractions(gateway, governance);
    }

    @Test
    @DisplayName("panne de transport ou fichier absent : rien n'est créé, le résultat passe tel quel")
    void otherFailuresTouchNothing() {
        AtomicInteger retries = new AtomicInteger();
        for (RunnerCallResult failure : new RunnerCallResult[] {
                RunnerCallResult.backendError(RunnerErrorCodes.RUNNER_UNAVAILABLE),
                RunnerCallResult.backendError(RunnerErrorCodes.RUNNER_TIMEOUT),
                RunnerCallResult.backendError("not_found", "Fichier introuvable : notes.md"),
                RunnerCallResult.backendError("not_found", "Dossier de projet introuvable : autre"),
                RunnerCallResult.backendError("io_error", "Dossier de projet introuvable : " + PATH) }) {
            assertThat(rescue(failure, true, retries).result()).isSameAs(failure);
        }
        doReturn(RunnerCallResult.backendError(RunnerErrorCodes.RUNNER_UNAVAILABLE))
                .when(gateway).listFiles(any(), anyString());
        assertThat(firstUse.prepare(userId, subject, true).note()).isEmpty();
        assertThat(retries).hasValue(0);
        assertThat(folders).isEmpty();
        verifyNoInteractions(governance, audit);
    }

    @Test
    @DisplayName("le poste tombe entre le refus et la création : rien n'est créé")
    void transportLostOnRetry() {
        RunnerCallResult lost = RunnerCallResult.backendError(RunnerErrorCodes.RUNNER_TIMEOUT);
        SubjectFolderFirstUse.Rescue rescue = firstUse.rescue(userId, subject, RunnerTargets.of(subject),
                answer(RunnerTargets.of(subject)), true, () -> lost);
        assertThat(rescue.result()).isSameAs(lost);
        assertThat(folders).isEmpty();
    }

    @Test
    @DisplayName("deux outils partis ensemble : le second trouve le dossier et ne parle pas de disparition")
    void secondParallelCallFindsTheFolder() {
        RunnerCallResult missing = answer(RunnerTargets.of(subject));
        folders.add(PATH); // le premier vient de le créer…
        everSeen(); // … et de le noter
        SubjectFolderFirstUse.Rescue rescue = rescue(missing, true, new AtomicInteger());
        assertThat(rescue.result().ok()).isTrue();
        assertThat(rescue.note()).isEmpty();
    }

    @Test
    @DisplayName("sans droit d'écrire : rien n'est créé, et le message dit « jamais créé », pas « disparu »")
    void notAllowedToCreate() {
        SubjectFolderFirstUse.Rescue rescue = firstUse.prepare(userId, subject, false);
        assertThat(rescue.state()).isEqualTo(SubjectFolderFirstUse.State.NEVER_CREATED);
        assertThat(rescue.note()).contains("JAMAIS été créé").contains("sans accord").doesNotContain("PLUS");
        assertThat(folders).isEmpty();
        assertThat(firstUse.userMessage(userId, subject)).contains("pas encore été créé");
    }

    @Test
    @DisplayName("création refusée par le poste : dite, et rien n'est noté comme vu")
    void creationRefused() {
        doReturn(RunnerCallResult.backendError("denied", "non"))
                .when(gateway).bash(any(), anyString(), anyString(), any(), anyLong(), any());
        SubjectFolderFirstUse.Rescue rescue = firstUse.prepare(userId, subject, true);
        assertThat(rescue.state()).isEqualTo(SubjectFolderFirstUse.State.NEVER_CREATED);
        assertThat(rescue.note()).contains("refusé la création");
        verify(audit, never()).recordCall(any(), any(), anyString(), eq(SubjectFolderFirstUse.SEEN_TOOL), any(), any());
        verifyNoInteractions(governance);
    }

    @Test
    @DisplayName("dossier présent mais jamais noté : il est noté, sans rien dire ni créer")
    void presentFolderIsNoted() {
        folders.add(PATH);
        assertThat(firstUse.prepare(userId, subject, true).note()).isEmpty();
        verify(audit).recordCall(eq(userId), any(), anyString(), eq(SubjectFolderFirstUse.SEEN_TOOL), eq(PATH), any());
        verify(gateway, never()).bash(any(), anyString(), anyString(), any(), anyLong(), any());
    }

    @Test
    @DisplayName("isolation : le sujet d'un autre compte, un worktree ou un terminal du poste ne déclenchent rien")
    void outOfScope() {
        assertThat(firstUse.prepare(UUID.randomUUID(), subject, true).note()).isEmpty();
        subject.setTurnWorktreePath(".claude-worktrees/x");
        assertThat(firstUse.prepare(userId, subject, true).note()).isEmpty();
        subject.setTurnWorktreePath(null);
        subject.setProjectPath("");
        assertThat(firstUse.prepare(userId, subject, true).note()).isEmpty();
        verifyNoInteractions(gateway, audits, governance);
    }

    @Test
    @DisplayName("journal illisible : dans le doute, rien n'est créé")
    void unreadableEvidence() {
        when(audits.countFolderEvidence(any(), any(), any(), any(), any())).thenThrow(new IllegalStateException("x"));
        RunnerCallResult missing = answer(RunnerTargets.of(subject));
        assertThat(rescue(missing, true, new AtomicInteger()).result()).isSameAs(missing);
        assertThat(firstUse.prepare(userId, subject, true).note()).isEmpty();
        assertThat(folders).isEmpty();
    }
}

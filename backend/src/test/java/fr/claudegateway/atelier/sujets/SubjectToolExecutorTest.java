package fr.claudegateway.atelier.sujets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.atelier.live.HostTurnActivity;
import fr.claudegateway.runner.host.HostProjectExistsException;

/** Les outils de gestion des sujets (F-292 / SF-292-02) : garde, confirmation, isolation, dossier par le runner. */
class SubjectToolExecutorTest {

    private final ObjectMapper json = new ObjectMapper();
    private final UUID userId = UUID.randomUUID();
    private final UUID hostId = UUID.randomUUID();
    private WorkspaceService workspaces;
    private SubjectFolderOps folders;
    private HostTurnActivity activity;
    private SubjectToolExecutor executor;
    private Workspace terminal;
    private final List<String> asked = new ArrayList<>();

    @BeforeEach
    void setUp() {
        workspaces = mock(WorkspaceService.class);
        folders = mock(SubjectFolderOps.class);
        activity = mock(HostTurnActivity.class);
        executor = new SubjectToolExecutor(new SubjectToolCatalog(), workspaces, folders);
        executor.setActivity(activity);
        terminal = new Workspace();
        terminal.setId(UUID.randomUUID());
        terminal.setUserId(userId);
        terminal.setHostId(hostId);
        terminal.setHostTerminal(true);
        terminal.setProjectPath("");
    }

    private Workspace subject(String name, UUID host, UUID owner) {
        Workspace w = new Workspace();
        w.setId(UUID.randomUUID());
        w.setUserId(owner);
        w.setHostId(host);
        w.setName(name);
        w.setProjectPath(name);
        return w;
    }

    private ObjectNode input(String... kv) {
        ObjectNode node = json.createObjectNode();
        for (int i = 0; i < kv.length; i += 2) {
            node.put(kv[i], kv[i + 1]);
        }
        return node;
    }

    private SubjectToolExecutor.Confirmer answering(boolean allow) {
        return detail -> {
            asked.add(detail);
            return allow;
        };
    }

    @Test
    @DisplayName("Hors du terminal du poste, rien ne s'exécute")
    void onlyAtTheHostTerminal() {
        terminal.setHostTerminal(false);
        SubjectToolExecutor.Outcome out = executor.execute(userId, terminal, SubjectToolCatalog.DELETE,
                input("sujet", "x"), answering(true));
        assertThat(out.error()).isTrue();
        verify(workspaces, never()).trash(any(), any());
        assertThat(new SubjectToolCatalog().toolsFor(userId, terminal)).isEmpty();
        terminal.setHostTerminal(true);
        assertThat(new SubjectToolCatalog().toolsFor(UUID.randomUUID(), terminal)).isEmpty();
        assertThat(new SubjectToolCatalog().toolsFor(userId, terminal)).hasSize(4);
    }

    @Test
    @DisplayName("Supprimer : confirmation demandée ; refus = rien ; accord = corbeille, dossier intact")
    void deleteNeedsConfirmation() {
        Workspace aemi = subject("pentest-aemi", hostId, userId);
        when(workspaces.listByHost(userId, hostId)).thenReturn(List.of(aemi));

        SubjectToolExecutor.Outcome refused = executor.execute(userId, terminal, SubjectToolCatalog.DELETE,
                input("sujet", "pentest-aemi"), answering(false));
        assertThat(refused.error()).isTrue();
        assertThat(refused.content()).contains("non autorisée");
        verify(workspaces, never()).trash(any(), any());
        assertThat(asked).hasSize(1);
        assertThat(asked.get(0)).contains("corbeille").contains("pentest-aemi").contains("n'est pas touché");

        Workspace trashed = subject("pentest-aemi", hostId, userId);
        trashed.setArchivedAt(OffsetDateTime.now());
        when(workspaces.trash(userId, aemi.getId())).thenReturn(trashed);
        SubjectToolExecutor.Outcome done = executor.execute(userId, terminal, SubjectToolCatalog.DELETE,
                input("sujet", "PENTEST-AEMI"), answering(true));
        assertThat(done.error()).isFalse();
        assertThat(done.content()).contains("corbeille").contains("restaurer_sujet").contains("reste sur le poste");
        verify(folders, never()).move(any(), any(), anyString(), anyString());
    }

    @Test
    @DisplayName("Supprimer sans porte de confirmation = refus")
    void deleteWithoutConfirmerIsRefused() {
        Workspace aemi = subject("pentest-aemi", hostId, userId);
        when(workspaces.listByHost(userId, hostId)).thenReturn(List.of(aemi));
        assertThat(executor.execute(userId, terminal, SubjectToolCatalog.DELETE, input("sujet", "pentest-aemi"), null)
                .error()).isTrue();
        verify(workspaces, never()).trash(any(), any());
    }

    @Test
    @DisplayName("Un sujet occupé (tour vivant) ne se supprime pas")
    void busySubject() {
        Workspace aemi = subject("pentest-aemi", hostId, userId);
        when(workspaces.listByHost(userId, hostId)).thenReturn(List.of(aemi));
        when(activity.subjectBusy(userId, aemi.getId())).thenReturn(true);
        SubjectToolExecutor.Outcome out = executor.execute(userId, terminal, SubjectToolCatalog.DELETE,
                input("sujet", "pentest-aemi"), answering(true));
        assertThat(out.content()).contains("travaille en ce moment");
        assertThat(asked).isEmpty();
    }

    @Test
    @DisplayName("Isolation : un sujet d'un autre poste ou d'un autre compte n'est jamais résolu")
    void isolation() {
        Workspace elsewhere = subject("pentests", UUID.randomUUID(), userId);
        Workspace foreign = subject("pentests", hostId, UUID.randomUUID());
        when(workspaces.listByHost(userId, hostId)).thenReturn(List.of(elsewhere, foreign));
        SubjectToolExecutor.Outcome out = executor.execute(userId, terminal, SubjectToolCatalog.DELETE,
                input("sujet", "pentests"), answering(true));
        assertThat(out.error()).isTrue();
        assertThat(out.content()).contains("Aucun sujet");
        out = executor.execute(userId, terminal, SubjectToolCatalog.DELETE,
                input("sujet", foreign.getId().toString()), answering(true));
        assertThat(out.error()).isTrue();
        verify(workspaces, never()).trash(any(), any());
    }

    @Test
    @DisplayName("Restaurer : cherché dans la corbeille du poste")
    void restore() {
        Workspace aemi = subject("pentest-aemi", hostId, userId);
        aemi.setArchivedAt(OffsetDateTime.now());
        when(workspaces.trashOfHost(userId, hostId)).thenReturn(List.of(aemi));
        when(workspaces.restore(userId, aemi.getId())).thenReturn(subject("pentest-aemi", hostId, userId));
        assertThat(executor.execute(userId, terminal, SubjectToolCatalog.RESTORE, input("sujet", "pentest-aemi"), null)
                .content()).contains("restauré");
        assertThat(executor.execute(userId, terminal, SubjectToolCatalog.RESTORE, input("sujet", "autre"), null)
                .content()).contains("corbeille");
    }

    @Test
    @DisplayName("Renommer : le dossier bouge par le runner, puis le sujet suit")
    void renameMovesTheFolder() {
        Workspace opera = subject("pentest-opera", hostId, userId);
        when(workspaces.listByHost(userId, hostId)).thenReturn(List.of(opera));
        when(folders.move(eq(userId), any(), eq("pentest-opera"), eq("pentests")))
                .thenReturn(SubjectFolderOps.Outcome.DONE);
        Workspace renamed = subject("pentests", hostId, userId);
        when(workspaces.renameSubject(userId, opera.getId(), "pentests", "pentests")).thenReturn(renamed);

        SubjectToolExecutor.Outcome out = executor.execute(userId, terminal, SubjectToolCatalog.RENAME,
                input("sujet", "pentest-opera", "nom", "pentests"), null);

        assertThat(out.error()).isFalse();
        assertThat(out.content()).contains("désormais « pentests »").contains("ne sont pas réécrits");
        verify(folders).move(eq(userId), org.mockito.ArgumentMatchers.argThat(t -> hostId.equals(t.hostId())
                && "".equals(t.projectPath())), eq("pentest-opera"), eq("pentests"));
    }

    @Test
    @DisplayName("Renommer : destination existante, poste injoignable, dossier occupé → rien ne change")
    void renameRefusals() {
        Workspace opera = subject("pentest-opera", hostId, userId);
        Workspace pentests = subject("pentests", hostId, userId);
        when(workspaces.listByHost(userId, hostId)).thenReturn(List.of(opera, pentests));
        assertThat(executor.execute(userId, terminal, SubjectToolCatalog.RENAME,
                input("sujet", "pentest-opera", "nom", "pentests"), null).content()).contains("occupe déjà");
        verify(folders, never()).move(any(), any(), anyString(), anyString());

        when(folders.move(eq(userId), any(), eq("pentest-opera"), eq("pentest")))
                .thenReturn(SubjectFolderOps.Outcome.TARGET_EXISTS, SubjectFolderOps.Outcome.UNREACHABLE);
        assertThat(executor.execute(userId, terminal, SubjectToolCatalog.RENAME,
                input("sujet", "pentest-opera", "nom", "pentest"), null).content()).contains("existe déjà");
        assertThat(executor.execute(userId, terminal, SubjectToolCatalog.RENAME,
                input("sujet", "pentest-opera", "nom", "pentest"), null).content()).contains("ne répond pas");
        assertThat(executor.execute(userId, terminal, SubjectToolCatalog.RENAME,
                input("sujet", "pentest-opera", "nom", "a/b"), null).content()).contains("inexploitable");
        verify(workspaces, never()).renameSubject(any(), any(), any(), any());
    }

    @Test
    @DisplayName("Renommer : si la base refuse après le déplacement, le dossier est remis en place")
    void renameRollsTheFolderBack() {
        Workspace opera = subject("pentest-opera", hostId, userId);
        when(workspaces.listByHost(userId, hostId)).thenReturn(List.of(opera));
        when(folders.move(eq(userId), any(), anyString(), anyString())).thenReturn(SubjectFolderOps.Outcome.DONE);
        when(workspaces.renameSubject(userId, opera.getId(), "pentests", "pentests"))
                .thenThrow(new HostProjectExistsException("pentests", "pentests"));
        SubjectToolExecutor.Outcome out = executor.execute(userId, terminal, SubjectToolCatalog.RENAME,
                input("sujet", "pentest-opera", "nom", "pentests"), null);
        assertThat(out.error()).isTrue();
        verify(folders).move(eq(userId), any(), eq("pentests"), eq("pentest-opera"));
    }

    @Test
    @DisplayName("Renommer l'étiquette seule : aucun appel au poste")
    void renameLabelOnly() {
        Workspace opera = subject("pentest-opera", hostId, userId);
        when(workspaces.listByHost(userId, hostId)).thenReturn(List.of(opera));
        when(workspaces.renameSubject(userId, opera.getId(), "Pentests (Opera)", null))
                .thenReturn(subject("pentest-opera", hostId, userId));
        ObjectNode in = input("sujet", "pentest-opera", "nom", "Pentests (Opera)");
        in.put("dossier", false);
        assertThat(executor.execute(userId, terminal, SubjectToolCatalog.RENAME, in, null).error()).isFalse();
        verify(folders, never()).move(any(), any(), anyString(), anyString());
    }

    @Test
    @DisplayName("Périmètre : posé par le service, rendu au modèle")
    void scope() {
        Workspace pentests = subject("pentests", hostId, userId);
        when(workspaces.listByHost(userId, hostId)).thenReturn(List.of(pentests));
        Workspace updated = subject("pentests", hostId, userId);
        updated.setScopeDescription("tous les pentests");
        when(workspaces.setScope(userId, pentests.getId(), "tous les pentests")).thenReturn(updated);
        assertThat(executor.execute(userId, terminal, SubjectToolCatalog.SCOPE,
                input("sujet", "pentests", "perimetre", "tous les pentests"), null).content())
                .contains("tous les pentests");
    }
}

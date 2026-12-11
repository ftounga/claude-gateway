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
        assertThat(new SubjectToolCatalog().toolsFor(userId, terminal)).hasSize(6);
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
        assertThat(out.content()).contains("désormais « pentests »").contains("chantiers suivent").contains("non vérifiées");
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

    private ObjectNode mergeInput(String target, String... sourcesAndSubs) {
        ObjectNode in = json.createObjectNode();
        in.put("cible", target);
        var arr = in.putArray("sources");
        for (int i = 0; i < sourcesAndSubs.length; i += 2) {
            arr.addObject().put("sujet", sourcesAndSubs[i]).put("sous_dossier", sourcesAndSubs[i + 1]);
        }
        return in;
    }

    @Test
    @DisplayName("Fusionner : confirmation obligatoire ; refus = ni dossier ni base touchés")
    void mergeNeedsConfirmation() {
        SubjectMergeService merger = mock(SubjectMergeService.class);
        executor.setMerger(merger);
        Workspace opera = subject("pentest-opera", hostId, userId);
        Workspace pentests = subject("pentests", hostId, userId);
        when(workspaces.listByHost(userId, hostId)).thenReturn(List.of(opera, pentests));

        SubjectToolExecutor.Outcome out = executor.execute(userId, terminal, SubjectToolCatalog.MERGE,
                mergeInput("pentests", "pentest-opera", "opera"), answering(false));

        assertThat(out.error()).isTrue();
        assertThat(asked).hasSize(1);
        assertThat(asked.get(0)).contains("pentests").contains("pentests/opera").contains("Rien n'est écrasé");
        verify(folders, never()).move(any(), any(), anyString(), anyString());
        verify(merger, never()).merge(any(), any(), any());
        assertThat(executor.execute(userId, terminal, SubjectToolCatalog.MERGE,
                mergeInput("pentests", "pentest-opera", "opera"), null).error()).isTrue();
        verify(merger, never()).merge(any(), any(), any());
    }

    @Test
    @DisplayName("Fusionner pentests (cas réel) : dossiers déjà en place → rien d'écrasé, anciens signalés, base fusionnée")
    void mergePentestsRepair() {
        SubjectMergeService merger = mock(SubjectMergeService.class);
        executor.setMerger(merger);
        Workspace opera = subject("pentest-opera", hostId, userId);
        Workspace aemi = subject("pentest-aemi", hostId, userId);
        Workspace pentests = subject("pentests", hostId, userId);
        when(workspaces.listByHost(userId, hostId)).thenReturn(List.of(opera, aemi, pentests));
        when(folders.move(eq(userId), any(), anyString(), anyString())).thenReturn(SubjectFolderOps.Outcome.TARGET_EXISTS);
        when(folders.references(eq(userId), any(), eq("pentest-opera")))
                .thenReturn(java.util.Optional.of(List.of("pentests/opera/STATE.md")));
        when(folders.references(eq(userId), any(), eq("pentest-aemi"))).thenReturn(java.util.Optional.of(List.of()));
        when(merger.merge(eq(userId), any(), eq(pentests.getId()))).thenReturn(new SubjectMergeService.Merged(
                List.of(new fr.claudegateway.atelier.journey.SubjectJourneyService.Relocation(1, 3, "F001", true, 2)),
                2));

        SubjectToolExecutor.Outcome out = executor.execute(userId, terminal, SubjectToolCatalog.MERGE,
                mergeInput("pentests", "pentest-opera", "opera", "pentest-aemi", "aemi"), answering(true));

        assertThat(out.error()).isFalse();
        assertThat(out.content()).contains("Fusion faite dans « pentests »").contains("chantiers 1→3")
                .contains("TOUJOURS sur le poste").contains("pentests/opera/STATE.md")
                .contains("aucun fichier du poste ne cite plus « pentest-aemi »");
        verify(folders).move(eq(userId), any(), eq("pentest-opera"), eq("pentests/opera"));
        verify(folders).move(eq(userId), any(), eq("pentest-aemi"), eq("pentests/aemi"));
        verify(merger).merge(userId, opera.getId(), pentests.getId());
        verify(merger).merge(userId, aemi.getId(), pentests.getId());
    }

    @Test
    @DisplayName("Fusionner : poste injoignable → source non fusionnée ; échec en base → dossier remis en place")
    void mergeFailures() {
        SubjectMergeService merger = mock(SubjectMergeService.class);
        executor.setMerger(merger);
        Workspace opera = subject("pentest-opera", hostId, userId);
        Workspace aemi = subject("pentest-aemi", hostId, userId);
        Workspace pentests = subject("pentests", hostId, userId);
        when(workspaces.listByHost(userId, hostId)).thenReturn(List.of(opera, aemi, pentests));
        when(folders.move(eq(userId), any(), eq("pentest-opera"), anyString()))
                .thenReturn(SubjectFolderOps.Outcome.UNREACHABLE);
        when(folders.move(eq(userId), any(), eq("pentest-aemi"), anyString())).thenReturn(SubjectFolderOps.Outcome.DONE);
        when(merger.merge(userId, aemi.getId(), pentests.getId()))
                .thenThrow(new fr.claudegateway.atelier.InvalidArchiveException("Un chantier avance en autonomie."));

        SubjectToolExecutor.Outcome out = executor.execute(userId, terminal, SubjectToolCatalog.MERGE,
                mergeInput("pentests", "pentest-opera", "opera", "pentest-aemi", "aemi"), answering(true));

        assertThat(out.error()).isTrue();
        assertThat(out.content()).contains("Aucune fusion").contains("poste injoignable").contains("autonomie");
        verify(merger, never()).merge(userId, opera.getId(), pentests.getId());
        verify(folders).move(eq(userId), any(), eq("pentests/aemi"), eq("pentest-aemi"));
    }

    @Test
    @DisplayName("Fusionner : sujet fusionné désigné → renvoi vers sa cible ; cible citée en source → refus")
    void mergeGuards() {
        executor.setMerger(mock(SubjectMergeService.class));
        Workspace pentests = subject("pentests", hostId, userId);
        Workspace tomb = subject("pentest-opera", hostId, userId);
        tomb.setMergedIntoId(pentests.getId());
        when(workspaces.listByHost(userId, hostId)).thenReturn(List.of(pentests));
        when(workspaces.mergedOfHost(userId, hostId)).thenReturn(List.of(tomb));
        when(workspaces.findOwned(userId, pentests.getId())).thenReturn(java.util.Optional.of(pentests));
        assertThat(executor.execute(userId, terminal, SubjectToolCatalog.MERGE,
                mergeInput("pentests", "pentest-opera", "opera"), answering(true)).content())
                .contains("a été fusionné dans « pentests »");
        assertThat(executor.execute(userId, terminal, SubjectToolCatalog.MERGE,
                mergeInput("pentests", "pentests", "x"), answering(true)).content()).contains("aussi la cible");
        assertThat(asked).isEmpty();
    }

    @Test
    @DisplayName("Déplacer un chantier : sans confirmation, fichiers intacts, numéro rendu")
    void moveChantier() {
        SubjectMergeService merger = mock(SubjectMergeService.class);
        executor.setMerger(merger);
        Workspace opera = subject("pentest-opera", hostId, userId);
        Workspace pentests = subject("pentests", hostId, userId);
        when(workspaces.listByHost(userId, hostId)).thenReturn(List.of(opera, pentests));
        when(merger.moveChantier(userId, opera.getId(), 2, pentests.getId())).thenReturn(
                new fr.claudegateway.atelier.journey.SubjectJourneyService.Relocation(2, 5, "F001", true, 1));
        ObjectNode in = input("sujet", "pentest-opera", "vers", "pentests");
        in.put("chantier", 2);
        SubjectToolExecutor.Outcome out = executor.execute(userId, terminal, SubjectToolCatalog.MOVE, in, null);
        assertThat(out.error()).isFalse();
        assertThat(out.content()).contains("chantier 5").contains("n'ont pas bougé");
        verify(folders, never()).move(any(), any(), anyString(), anyString());
        assertThat(executor.execute(userId, terminal, SubjectToolCatalog.MOVE,
                input("sujet", "pentest-opera", "vers", "pentests"), null).content()).contains("numéro du chantier");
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

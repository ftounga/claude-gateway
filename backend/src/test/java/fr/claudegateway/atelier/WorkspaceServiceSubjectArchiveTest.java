package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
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

import fr.claudegateway.atelier.storage.WorkspaceStorage;
import fr.claudegateway.runner.host.HostProjectExistsException;

/** F-292 / SF-292-02 : corbeille, restauration, renommage avec dossier, périmètre — au niveau du service. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class WorkspaceServiceSubjectArchiveTest {

    @Mock private WorkspaceRepository workspaceRepository;
    @Mock private WorkspaceStorage storage;
    @Mock private AtelierMessageRepository messageRepository;

    private WorkspaceService service;
    private final UUID userId = UUID.randomUUID();
    private final UUID hostId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new WorkspaceService(workspaceRepository, storage,
                new AtelierProperties(null, null, null, null, null, null, null, null, null, null, null, null, true),
                messageRepository,
                org.mockito.Mockito.mock(fr.claudegateway.runner.audit.RunnerAuditRepository.class),
                org.mockito.Mockito.mock(org.springframework.context.ApplicationEventPublisher.class));
        when(workspaceRepository.save(any(Workspace.class))).thenAnswer(i -> i.getArgument(0));
        when(workspaceRepository.findByUserIdAndHostIdAndHostTerminalFalseAndTeamsTerminalFalse(userId, hostId))
                .thenReturn(List.of());
    }

    private Workspace subject(String path) {
        Workspace w = new Workspace();
        w.setId(UUID.randomUUID());
        w.setUserId(userId);
        w.setHostId(hostId);
        w.setName(path);
        w.setProjectPath(path);
        when(workspaceRepository.findByIdAndUserId(w.getId(), userId)).thenReturn(Optional.of(w));
        return w;
    }

    @Test
    @DisplayName("Corbeille : archived_at posé, rien d'autre ; une 2e fois = refus")
    void trash() {
        Workspace w = subject("pentest-aemi");
        Workspace trashed = service.trash(userId, w.getId());
        assertThat(trashed.getArchivedAt()).isNotNull();
        assertThat(trashed.isTrashed()).isTrue();
        verify(storage, never()).deletePrefix(any());
        verify(messageRepository, never()).deleteByWorkspaceId(any());
        assertThatThrownBy(() -> service.trash(userId, w.getId())).isInstanceOf(InvalidArchiveException.class);
    }

    @Test
    @DisplayName("Seul un sujet d'un poste va à la corbeille (pas le terminal du poste, pas un projet hébergé)")
    void onlyHostSubjects() {
        Workspace terminal = subject("");
        terminal.setHostTerminal(true);
        assertThatThrownBy(() -> service.trash(userId, terminal.getId())).isInstanceOf(InvalidArchiveException.class);
        Workspace hosted = subject("x");
        hosted.setHostId(null);
        assertThatThrownBy(() -> service.trash(userId, hosted.getId())).isInstanceOf(InvalidArchiveException.class);
    }

    @Test
    @DisplayName("Isolation : un sujet d'un autre compte est introuvable")
    void isolation() {
        UUID foreign = UUID.randomUUID();
        when(workspaceRepository.findByIdAndUserId(foreign, userId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.trash(userId, foreign)).isInstanceOf(WorkspaceNotFoundException.class);
        assertThatThrownBy(() -> service.restore(userId, foreign)).isInstanceOf(WorkspaceNotFoundException.class);
    }

    @Test
    @DisplayName("Restaurer : refusé si le dossier est repris par un sujet vivant ; sinon archived_at effacé")
    void restore() {
        Workspace w = subject("pentest-aemi");
        w.setArchivedAt(OffsetDateTime.now());
        Workspace squatter = subject("pentest-aemi");
        when(workspaceRepository.findByUserIdAndHostIdAndHostTerminalFalseAndTeamsTerminalFalse(userId, hostId))
                .thenReturn(List.of(squatter));
        assertThatThrownBy(() -> service.restore(userId, w.getId())).isInstanceOf(HostProjectExistsException.class);
        assertThat(w.getArchivedAt()).isNotNull();

        when(workspaceRepository.findByUserIdAndHostIdAndHostTerminalFalseAndTeamsTerminalFalse(userId, hostId))
                .thenReturn(List.of());
        assertThat(service.restore(userId, w.getId()).getArchivedAt()).isNull();
        assertThatThrownBy(() -> service.restore(userId, w.getId())).isInstanceOf(InvalidArchiveException.class);
    }

    @Test
    @DisplayName("Un sujet fusionné ne se restaure pas par la corbeille")
    void mergedIsNotInTheTrash() {
        Workspace w = subject("pentest-opera");
        w.setArchivedAt(OffsetDateTime.now());
        w.setMergedIntoId(UUID.randomUUID());
        assertThatThrownBy(() -> service.restore(userId, w.getId())).isInstanceOf(InvalidArchiveException.class);
    }

    @Test
    @DisplayName("Renommer avec dossier : chemin repointé, doublon refusé")
    void renameSubject() {
        Workspace w = subject("pentest-opera");
        Workspace other = subject("pentests");
        when(workspaceRepository.findByUserIdAndHostIdAndHostTerminalFalseAndTeamsTerminalFalse(userId, hostId))
                .thenReturn(List.of(w, other));
        assertThatThrownBy(() -> service.renameSubject(userId, w.getId(), "pentests", "pentests"))
                .isInstanceOf(HostProjectExistsException.class);

        Workspace renamed = service.renameSubject(userId, w.getId(), "pentests-2026", "pentests-2026");
        assertThat(renamed.getName()).isEqualTo("pentests-2026");
        assertThat(renamed.getProjectPath()).isEqualTo("pentests-2026");

        Workspace labelOnly = service.renameSubject(userId, w.getId(), "Pentests", null);
        assertThat(labelOnly.getProjectPath()).isEqualTo("pentests-2026");
    }

    @Test
    @DisplayName("Périmètre : posé, effacé par une chaîne vide, borné à 1 000")
    void scope() {
        Workspace w = subject("pentests");
        assertThat(service.setScope(userId, w.getId(), "  tous les pentests  ").getScopeDescription())
                .isEqualTo("tous les pentests");
        assertThat(service.setScope(userId, w.getId(), " ").getScopeDescription()).isNull();
        assertThatThrownBy(() -> service.setScope(userId, w.getId(), "x".repeat(1001)))
                .isInstanceOf(InvalidArchiveException.class);
    }
}

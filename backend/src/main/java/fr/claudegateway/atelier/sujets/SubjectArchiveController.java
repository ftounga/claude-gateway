package fr.claudegateway.atelier.sujets;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import fr.claudegateway.atelier.AtelierAccessService;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.auth.CurrentUser;

/**
 * <b>Ce que l'écran sait d'un sujet rangé</b> (F-292 / SF-292-04) : son devenir (vivant, à la corbeille, fusionné
 * dans…), la corbeille d'un poste, la restauration, les historiques repris par un sujet. Lecture et restauration
 * seulement : supprimer et fusionner se font au terminal du poste (confirmation explicite). Toujours {@code user_id}.
 */
@RestController
@RequestMapping("/workspaces")
public class SubjectArchiveController {

    private final WorkspaceService workspaces;
    private final CurrentUser currentUser;
    private final AtelierAccessService atelierAccess;

    public SubjectArchiveController(WorkspaceService workspaces, CurrentUser currentUser,
            AtelierAccessService atelierAccess) {
        this.workspaces = workspaces;
        this.currentUser = currentUser;
        this.atelierAccess = atelierAccess;
    }

    /** Le devenir d'un sujet. */
    public record Fate(UUID id, String name, String state, OffsetDateTime archivedAt, OffsetDateTime restoreUntil,
            UUID mergedIntoId, String mergedIntoName) {
    }

    /** Un sujet rangé (corbeille ou historique repris). */
    public record Archived(UUID id, String name, String projectPath, OffsetDateTime archivedAt,
            OffsetDateTime restoreUntil) {
    }

    /** {@code LIVE}, {@code TRASHED} ou {@code MERGED} ; 404 pour un sujet d'autrui ou effacé. */
    @GetMapping("/{id}/devenir")
    public Fate fate(@PathVariable UUID id) {
        atelierAccess.requireAccess();
        UUID userId = currentUser.requireId();
        Workspace w = workspaces.requireOwned(userId, id);
        if (w.getMergedIntoId() != null) {
            String into = workspaces.findOwned(userId, w.getMergedIntoId()).map(Workspace::getName).orElse(null);
            return new Fate(w.getId(), w.getName(), "MERGED", w.getArchivedAt(), null, w.getMergedIntoId(), into);
        }
        if (w.isTrashed()) {
            return new Fate(w.getId(), w.getName(), "TRASHED", w.getArchivedAt(), restoreUntil(w), null, null);
        }
        return new Fate(w.getId(), w.getName(), "LIVE", null, null, null, null);
    }

    /** La corbeille d'un poste, plus récents d'abord. */
    @GetMapping("/corbeille")
    public List<Archived> trash(@RequestParam("hostId") UUID hostId) {
        atelierAccess.requireAccess();
        UUID userId = currentUser.requireId();
        return workspaces.trashOfHost(userId, hostId).stream().map(SubjectArchiveController::archived).toList();
    }

    /** Sort un sujet de la corbeille ; 409 si son dossier est repris par un sujet vivant. */
    @PostMapping("/{id}/restaurer")
    public Fate restore(@PathVariable UUID id) {
        atelierAccess.requireAccess();
        UUID userId = currentUser.requireId();
        Workspace w = workspaces.restore(userId, id);
        return new Fate(w.getId(), w.getName(), "LIVE", null, null, null, null);
    }

    /** Les historiques repris par ce sujet (sujets fusionnés dedans). */
    @GetMapping("/{id}/historiques-repris")
    public List<Archived> merged(@PathVariable UUID id) {
        atelierAccess.requireAccess();
        UUID userId = currentUser.requireId();
        workspaces.requireOwned(userId, id); // 404 — d'abord
        return workspaces.mergedInto(userId, id).stream()
                .map(w -> new Archived(w.getId(), w.getName(), w.getProjectPath(), w.getArchivedAt(), null))
                .toList();
    }

    private static Archived archived(Workspace w) {
        return new Archived(w.getId(), w.getName(), w.getProjectPath(), w.getArchivedAt(), restoreUntil(w));
    }

    private static OffsetDateTime restoreUntil(Workspace w) {
        return w.getArchivedAt() == null ? null : w.getArchivedAt().plusDays(WorkspaceService.TRASH_RETENTION_DAYS);
    }
}

package fr.claudegateway.atelier.sujets;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import fr.claudegateway.atelier.InvalidArchiveException;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.atelier.autonomy.AutonomyRunStatus;
import fr.claudegateway.atelier.autonomy.ChantierAutonomyRunRepository;
import fr.claudegateway.atelier.journey.ChantierRelocationStore;
import fr.claudegateway.atelier.journey.SubjectJourneyService;

/**
 * <b>Fusionner des sujets, déplacer un chantier</b> — la partie base (F-292 / SF-292-03, décision D3). Les fichiers
 * du poste sont déplacés AVANT, par l'appelant ({@link SubjectFolderOps}).
 *
 * <p>Fusionner une source dans une cible : chacun de ses chantiers (ouverts et clos) passe à la cible sous le numéro
 * suivant de la cible, avec son plan, son historique, ses attentes ; puis ses autres attentes et ses routines ; enfin
 * la source devient une <b>pierre tombale</b> (archivée, {@code merged_into_id} = cible) : sa conversation reste sur
 * sa ligne et se lit depuis la cible. Aucune ligne ne pointe vers un identifiant disparu. Tout se fait dans une
 * transaction par source : une source échoue entière, ou passe entière.</p>
 */
@Service
public class SubjectMergeService {

    private final WorkspaceService workspaces;
    private final SubjectJourneyService journeys;
    private final ChantierRelocationStore relocation;
    private ChantierAutonomyRunRepository runs;

    public SubjectMergeService(WorkspaceService workspaces, SubjectJourneyService journeys,
            ChantierRelocationStore relocation) {
        this.workspaces = workspaces;
        this.journeys = journeys;
        this.relocation = relocation;
    }

    @Autowired(required = false)
    public void setRuns(ChantierAutonomyRunRepository runs) {
        this.runs = runs;
    }

    /** Ce qu'une source a apporté à la cible. */
    public record Merged(List<SubjectJourneyService.Relocation> chantiers, int attentes) {
    }

    /**
     * Fusionne {@code sourceId} dans {@code targetId}.
     *
     * @throws InvalidArchiveException sujets non éligibles (terminal, autre poste, archivé, même sujet), ou un
     *                                 chantier de la source tourne en autonomie
     */
    @Transactional
    public Merged merge(UUID userId, UUID sourceId, UUID targetId) {
        Workspace source = workspaces.requireOwned(userId, sourceId);
        Workspace target = workspaces.requireOwned(userId, targetId);
        requirePair(source, target);
        requireNoAutonomy(userId, sourceId, null);
        List<SubjectJourneyService.Relocation> moved = new ArrayList<>();
        int attentes = 0;
        for (int number : journeys.chantierNumbers(userId, sourceId)) {
            SubjectJourneyService.Relocation r = journeys.relocateChantier(userId, sourceId, number, targetId);
            moved.add(r);
            attentes += r.attentes();
        }
        attentes += relocation.moveRemaining(userId, sourceId, targetId);
        workspaces.markMerged(userId, sourceId, targetId);
        return new Merged(List.copyOf(moved), attentes);
    }

    /**
     * Déplace le chantier {@code number} de {@code sourceId} vers {@code targetId}. Les fichiers ne bougent pas (un
     * chantier n'a pas de dossier propre sur le poste).
     */
    @Transactional
    public SubjectJourneyService.Relocation moveChantier(UUID userId, UUID sourceId, int number, UUID targetId) {
        Workspace source = workspaces.requireOwned(userId, sourceId);
        Workspace target = workspaces.requireOwned(userId, targetId);
        requirePair(source, target);
        requireNoAutonomy(userId, sourceId, number);
        return journeys.relocateChantier(userId, sourceId, number, targetId);
    }

    private void requirePair(Workspace source, Workspace target) {
        workspaces.requireHostSubject(source);
        workspaces.requireHostSubject(target);
        if (source.getId().equals(target.getId())) {
            throw new InvalidArchiveException("La source et la cible sont le même sujet.");
        }
        if (source.isArchived() || target.isArchived()) {
            throw new InvalidArchiveException("Un sujet archivé (corbeille ou fusionné) ne se fusionne pas.");
        }
        if (!source.getHostId().equals(target.getHostId())) {
            throw new InvalidArchiveException("Les deux sujets doivent être sur le même poste.");
        }
    }

    private void requireNoAutonomy(UUID userId, UUID workspaceId, Integer number) {
        if (runs == null) {
            return;
        }
        boolean running = number == null
                ? runs.findFirstByUserIdAndWorkspaceIdAndStatusOrderByStartedAtDesc(userId, workspaceId,
                        AutonomyRunStatus.RUNNING).isPresent()
                : runs.findFirstByUserIdAndWorkspaceIdAndChantierNumberAndStatusOrderByStartedAtDesc(userId,
                        workspaceId, number, AutonomyRunStatus.RUNNING).isPresent();
        if (running) {
            throw new InvalidArchiveException("Un chantier de ce sujet avance en autonomie : arrêtez la course "
                    + "avant de le déplacer.");
        }
    }
}

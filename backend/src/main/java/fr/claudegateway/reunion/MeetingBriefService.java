package fr.claudegateway.reunion;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.atelier.routine.RoutineDtos.RoutineRequest;
import fr.claudegateway.atelier.routine.RoutineDtos.RoutineRunView;
import fr.claudegateway.atelier.routine.RoutineDtos.RoutineView;
import fr.claudegateway.atelier.routine.RoutineExceptions.RoutineException;
import fr.claudegateway.atelier.routine.RoutineExceptions.RoutineUnsupportedException;
import fr.claudegateway.atelier.routine.RoutinePlanner;
import fr.claudegateway.atelier.routine.RoutineService;
import fr.claudegateway.atelier.routine.RoutineSlots;
import fr.claudegateway.reunion.ReunionDtos.BriefStamp;
import fr.claudegateway.reunion.ReunionDtos.BriefView;
import fr.claudegateway.reunion.ReunionDtos.PrepareResult;
import fr.claudegateway.reunion.ReunionDtos.RunStamp;
import fr.claudegateway.reunion.ReunionDtos.SubjectView;
import fr.claudegateway.reunion.ReunionExceptions.InvalidReunionRequestException;

/**
 * <b>La fiche du matin</b> (F-306 / SF-306-01) : les sujets possibles, leurs fiches, et la routine « Fiche réunion »
 * qui les produit. La routine passe par {@link RoutineService} et {@link RoutinePlanner} tels quels (F-183) : mêmes
 * gardes, même plafond, même notification ; rien n'est reconstruit.
 *
 * <p><b>Isolation.</b> Tout passe par {@code user_id} ; un sujet d'un autre compte ⇒ 404.</p>
 */
@Service
public class MeetingBriefService {

    /** Heure par défaut de la fiche du matin. */
    public static final String DEFAULT_RUN_TIME = "07:30";
    /** Rythme : jours ouvrés. */
    public static final String CADENCE = "WEEKDAYS";
    /** Plafond par fiche, en dollars (≈ 2,8 €) : une coupe nette, pas le coût attendu (≈ 1,2 €). */
    public static final BigDecimal MAX_RUN_USD = new BigDecimal("3.00");
    /** Au plus ce nombre de sujets par demande. */
    public static final int MAX_SUBJECTS = 30;

    private final WorkspaceService workspaces;
    private final RoutineService routines;
    private final RoutinePlanner planner;
    private final MeetingBriefRepository briefs;
    private final Clock clock;

    public MeetingBriefService(WorkspaceService workspaces, RoutineService routines, RoutinePlanner planner,
            MeetingBriefRepository briefs, Clock clock) {
        this.workspaces = workspaces;
        this.routines = routines;
        this.planner = planner;
        this.briefs = briefs;
        this.clock = clock;
    }

    /** Les sujets sur poste du compte, non archivés, avec leur routine de fiche et leur dernière fiche. */
    @Transactional(readOnly = true)
    public List<SubjectView> subjects(UUID userId) {
        Map<UUID, MeetingBrief> latest = latestBySubject(userId);
        List<SubjectView> out = new ArrayList<>();
        for (Workspace workspace : capableSubjects(userId)) {
            Optional<RoutineView> routine = briefRoutine(userId, workspace.getId());
            MeetingBrief brief = latest.get(workspace.getId());
            out.add(new SubjectView(workspace.getId(), workspace.getName(), workspace.getHostId(),
                    routine.map(RoutineView::id).orElse(null), routine.map(RoutineView::active).orElse(false),
                    routine.map(RoutineView::runTime).orElse(null),
                    brief == null ? null : new BriefStamp(brief.getId(), brief.getProducedAt(),
                            ofToday(brief), brief.getContent().length()),
                    routine.map(RoutineView::lastRun).map(MeetingBriefService::runStamp).orElse(null)));
        }
        return out;
    }

    /** La dernière fiche de chaque sujet possible du compte, la plus récente d'abord. */
    @Transactional(readOnly = true)
    public List<BriefView> briefs(UUID userId) {
        Map<UUID, String> names = new HashMap<>();
        for (Workspace workspace : capableSubjects(userId)) {
            names.put(workspace.getId(), workspace.getName());
        }
        return latestBySubject(userId).values().stream()
                .filter(brief -> names.containsKey(brief.getWorkspaceId()))
                .sorted(Comparator.comparing(MeetingBrief::getProducedAt).reversed())
                .map(brief -> new BriefView(brief.getId(), brief.getWorkspaceId(), names.get(brief.getWorkspaceId()),
                        brief.getProducedAt(), ofToday(brief), brief.getContent()))
                .toList();
    }

    /**
     * Programme la fiche du matin : chaque sujet coché a sa routine « Fiche réunion » active à {@code runTime}
     * (consigne remise à jour), celle d'un sujet décoché passe en pause. Un budget réglé à la main dans le panneau des
     * routines est respecté. Tout ou rien.
     */
    @Transactional
    public List<SubjectView> schedule(UUID userId, List<UUID> workspaceIds, String runTime) {
        String time = runTime == null || runTime.isBlank() ? DEFAULT_RUN_TIME : runTime.strip();
        if (RoutineSlots.parseTime(time).isEmpty()) {
            throw new InvalidReunionRequestException("L'heure s'écrit HH:mm (ex. 07:30).");
        }
        Set<UUID> checked = requireIds(userId, workspaceIds);
        for (Workspace workspace : capableSubjects(userId)) {
            UUID id = workspace.getId();
            Optional<RoutineView> routine = briefRoutine(userId, id);
            if (checked.contains(id)) {
                if (routine.isPresent()) {
                    UUID routineId = acceptedId(userId, id, routine.get());
                    routines.update(userId, id, routineId, new RoutineRequest(null, MeetingBriefInstruction.TEXT,
                            CADENCE, null, time, null, null, true));
                } else {
                    routines.create(userId, id, newRoutine(time, true));
                }
            } else if (routine.isPresent() && routine.get().active()) {
                routines.update(userId, id, routine.get().id(),
                        new RoutineRequest(null, null, null, null, null, null, null, false));
            }
        }
        return subjects(userId);
    }

    /**
     * « Préparer maintenant » : la routine de chaque sujet (créée en pause si elle manque) part tout de suite, par
     * {@link RoutinePlanner#runNow} — mêmes gardes qu'à l'heure dite. Un refus est rendu pour son sujet, les autres
     * partent quand même.
     */
    public List<PrepareResult> prepare(UUID userId, List<UUID> workspaceIds) {
        Set<UUID> ids = requireIds(userId, workspaceIds);
        if (ids.isEmpty()) {
            throw new InvalidReunionRequestException("Cochez au moins un sujet.");
        }
        List<PrepareResult> out = new ArrayList<>();
        for (UUID id : ids) {
            Workspace workspace = workspaces.requireOwned(userId, id);
            try {
                planner.runNow(userId, id, preparableRoutine(userId, id));
                out.add(new PrepareResult(id, workspace.getName(), true, null, null));
            } catch (RoutineException e) {
                out.add(new PrepareResult(id, workspace.getName(), false, e.code(), e.getMessage()));
            }
        }
        return out;
    }

    /** La routine à lancer, consigne à jour ; créée en pause si elle manque : préparer ne programme jamais rien. */
    private UUID preparableRoutine(UUID userId, UUID workspaceId) {
        Optional<RoutineView> existing = briefRoutine(userId, workspaceId);
        if (existing.isEmpty()) {
            return routines.create(userId, workspaceId, newRoutine(DEFAULT_RUN_TIME, false)).id();
        }
        RoutineView routine = existing.get();
        if (routine.proposed()) {
            routines.accept(userId, workspaceId, routine.id());
        }
        if (routine.proposed() || !MeetingBriefInstruction.TEXT.equals(routine.instruction())) {
            routines.update(userId, workspaceId, routine.id(), new RoutineRequest(null, MeetingBriefInstruction.TEXT,
                    null, null, null, null, null, routine.active() && !routine.proposed()));
        }
        return routine.id();
    }

    /** Une routine de ce nom proposée par l'agent ne partirait jamais : cocher le sujet vaut acceptation. */
    private UUID acceptedId(UUID userId, UUID workspaceId, RoutineView routine) {
        return routine.proposed() ? routines.accept(userId, workspaceId, routine.id()).id() : routine.id();
    }

    private static RoutineRequest newRoutine(String runTime, boolean active) {
        return new RoutineRequest(MeetingBriefInstruction.ROUTINE_NAME, MeetingBriefInstruction.TEXT, CADENCE, null,
                runTime, null, MAX_RUN_USD, active);
    }

    private boolean ofToday(MeetingBrief brief) {
        return ReunionDay.isToday(brief.getProducedAt(), clock);
    }

    private static RunStamp runStamp(RoutineRunView run) {
        return new RunStamp(run.status(), run.startedAt(), run.finishedAt(), run.costEur());
    }

    /** Les sujets demandés, dédoublonnés : possédés (sinon 404) et capables de porter une routine (sinon 400). */
    private Set<UUID> requireIds(UUID userId, Collection<UUID> workspaceIds) {
        if (workspaceIds == null) {
            throw new InvalidReunionRequestException("La liste des sujets est obligatoire.");
        }
        Set<UUID> ids = new LinkedHashSet<>(workspaceIds);
        ids.remove(null);
        if (ids.size() > MAX_SUBJECTS) {
            throw new InvalidReunionRequestException("Au plus " + MAX_SUBJECTS + " sujets à la fois.");
        }
        for (UUID id : ids) {
            Workspace workspace = workspaces.requireOwned(userId, id);
            if (!RoutineService.isRoutineCapable(workspace) || workspace.isArchived()) {
                throw new RoutineUnsupportedException("« " + workspace.getName()
                        + " » n'est pas un sujet sur poste : sa fiche ne peut pas être préparée.");
            }
        }
        return ids;
    }

    /** Les sujets demandés, dans l'ordre : possédés (sinon 404) et sur poste (sinon 400). */
    @Transactional(readOnly = true)
    public List<SubjectView> requireSubjects(UUID userId, Collection<UUID> workspaceIds) {
        Set<UUID> ids = requireIds(userId, workspaceIds);
        Map<UUID, SubjectView> known = new HashMap<>();
        subjects(userId).forEach(subject -> known.put(subject.workspaceId(), subject));
        return ids.stream().map(known::get).filter(Objects::nonNull).toList();
    }

    private List<Workspace> capableSubjects(UUID userId) {
        return workspaces.list(userId).stream()
                .filter(RoutineService::isRoutineCapable)
                .filter(workspace -> !workspace.isArchived())
                .sorted(Comparator.comparing(w -> w.getName() == null ? "" : w.getName().toLowerCase()))
                .toList();
    }

    private Optional<RoutineView> briefRoutine(UUID userId, UUID workspaceId) {
        return routines.list(userId, workspaceId).stream()
                .filter(routine -> MeetingBriefInstruction.ROUTINE_NAME.equals(routine.name()))
                .findFirst();
    }

    private Map<UUID, MeetingBrief> latestBySubject(UUID userId) {
        Map<UUID, MeetingBrief> latest = new HashMap<>();
        for (MeetingBrief brief : briefs.findLatestOfEachSubject(userId)) {
            latest.merge(brief.getWorkspaceId(), brief,
                    (a, b) -> a.getProducedAt().isAfter(b.getProducedAt()) ? a : b);
        }
        return latest;
    }
}

package fr.claudegateway.atelier.skills;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import fr.claudegateway.atelier.SubjectSelection;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.quota.TurnCostView;

/**
 * <b>Les sujets qu'un déclencheur propose de suivre</b>, et ce qu'un suivi coûtera (F-301 / SF-301-02). Lecture seule,
 * aucun tour modèle : l'écran ouvre son sélecteur avec ce résultat avant d'envoyer la phrase.
 *
 * <p>Isolation : le terminal passe par {@code requireOwned} (404 sur celui d'un autre compte) ; les sujets se résolvent
 * parmi les terminaux du compte sur le même poste ; les coûts ne lisent que les lignes du compte.</p>
 */
@Service
public class SubjectChoiceService {

    private static final Logger log = LoggerFactory.getLogger(SubjectChoiceService.class);

    /** Longueur maximale de la phrase. */
    public static final int MAX_PHRASE_CHARS = 200;
    /** Repli sans aucun historique (mesures du 14/12 : 1,33 $ par passage, 2,96 $ l'agrégation). */
    static final BigDecimal DEFAULT_PASS_USD = new BigDecimal("1.20");
    static final BigDecimal DEFAULT_AGGREGATION_USD = new BigDecimal("3.00");

    private final WorkspaceService workspaceService;
    private final WorkspaceRepository workspaces;
    private final SkillCatalogService skills;
    private final SubjectPassCostEstimator costs;
    private final TurnCostView turnCostView;

    public SubjectChoiceService(WorkspaceService workspaceService, WorkspaceRepository workspaces,
            SkillCatalogService skills, SubjectPassCostEstimator costs, TurnCostView turnCostView) {
        this.workspaceService = workspaceService;
        this.workspaces = workspaces;
        this.skills = skills;
        this.costs = costs;
        this.turnCostView = turnCostView;
    }

    /** Un sujet proposé. {@code estimatedEur} {@code null} pour le sujet de lancement ou pour un non-administrateur. */
    public record SubjectChoiceItem(String name, boolean launch, BigDecimal estimatedEur, int measuredPasses) {
    }

    /** Les sujets d'un déclencheur ; montants {@code null} pour un non-administrateur. */
    public record SubjectChoiceView(String skill, String trigger, List<SubjectChoiceItem> subjects,
            BigDecimal aggregationEur, BigDecimal defaultPassEur) {

        static SubjectChoiceView none(String trigger) {
            return new SubjectChoiceView(null, trigger, List.of(), null, null);
        }
    }

    public SubjectChoiceView choices(UUID userId, UUID workspaceId, String phrase) {
        if (phrase == null || phrase.isBlank() || phrase.length() > MAX_PHRASE_CHARS) {
            throw new InvalidSubjectChoiceException("La phrase du déclencheur est requise (" + MAX_PHRASE_CHARS
                    + " caractères au plus).");
        }
        Workspace launch = workspaceService.requireOwned(userId, workspaceId);
        String trigger = phrase.strip();
        boolean admin = turnCostView.callerIsAdmin();
        List<String> declared;
        String skill;
        try {
            Optional<String> name = skills.skillForTrigger(userId, launch, trigger);
            if (name.isEmpty()) {
                return SubjectChoiceView.none(trigger);
            }
            Optional<SkillCatalogService.LoadedSkill> loaded = skills.load(userId, launch, name.get());
            if (loaded.isEmpty()) {
                return SubjectChoiceView.none(trigger);
            }
            skill = loaded.get().entry().name();
            declared = SkillSubjects.parse(loaded.get().content(), trigger);
        } catch (RuntimeException ex) {
            log.debug("Sujets du déclencheur non lus ({})", ex.getClass().getSimpleName());
            return SubjectChoiceView.none(trigger);
        }
        if (declared.isEmpty()) {
            return new SubjectChoiceView(skill, trigger, List.of(), null, null);
        }
        List<Workspace> candidates = launch.getHostId() == null
                ? workspaces.findByUserIdAndHostIdIsNull(userId)
                : workspaces.findByUserIdAndHostId(userId, launch.getHostId());
        List<UUID> hostIds = candidates.stream().map(Workspace::getId).toList();
        BigDecimal defaultPassUsd = admin ? Optional.ofNullable(SubjectPassCostEstimator.mean(
                costs.passCosts(userId, hostIds, 20))).orElse(DEFAULT_PASS_USD) : null;
        List<SubjectChoiceItem> items = new ArrayList<>();
        for (String subject : declared) {
            boolean isLaunch = SubjectSelection.designates(subject, launch.getName(), launch.getProjectPath());
            BigDecimal estimate = null;
            int measured = 0;
            if (admin && !isLaunch) {
                Optional<Workspace> ws = SubjectSelection.resolve(candidates, subject);
                List<BigDecimal> own = ws.map(w -> costs.passCosts(userId, w.getId(), 3)).orElse(List.of());
                measured = own.size();
                BigDecimal mean = SubjectPassCostEstimator.mean(own);
                estimate = turnCostView.toEur(mean != null ? mean : defaultPassUsd);
            }
            items.add(new SubjectChoiceItem(subject, isLaunch, estimate, measured));
        }
        BigDecimal aggregationEur = null;
        if (admin) {
            BigDecimal agg = SubjectPassCostEstimator.mean(
                    costs.aggregationCosts(userId, launch.getId(), hostIds, trigger, 5));
            aggregationEur = turnCostView.toEur(agg != null ? agg : DEFAULT_AGGREGATION_USD);
        }
        return new SubjectChoiceView(skill, trigger, items, aggregationEur,
                admin ? turnCostView.toEur(defaultPassUsd) : null);
    }
}

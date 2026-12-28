package fr.claudegateway.atelier.sujets;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import fr.claudegateway.atelier.Workspace;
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

/**
 * <b>Le dossier d'un sujet, à sa première utilisation</b> (F-292 / SF-292-06).
 *
 * <p>Un sujet se crée poste éteint : c'est une écriture en base. Son dossier, lui, n'existe pas encore ; au rallumage
 * tous les outils répondaient « Dossier de projet introuvable », et l'agent en concluait à une disparition.</p>
 *
 * <p><b>La garde</b> : le dossier n'est créé que si <b>rien</b> ne prouve qu'il a déjà été vu sur ce poste pour ce sujet
 * ({@link #everSeen}). Une seule preuve suffit à ne rien créer — le dossier a pu être renommé ou déplacé, et un dossier
 * vide à l'ancien nom ferait croire à une perte. Les deux situations ne reçoivent jamais le même message.</p>
 *
 * <p><b>Seul</b> le {@code not_found} du dossier de projet déclenche ({@link #isMissingFolder}) : ni une panne de
 * transport, ni un fichier absent. Aucune suppression, aucun écrasement. <b>Isolation</b> : le sujet est déjà vérifié
 * comme possédé, et chaque lecture porte {@code user_id}, le sujet et le poste.</p>
 */
@Component
public class SubjectFolderFirstUse {

    private static final Logger log = LoggerFactory.getLogger(SubjectFolderFirstUse.class);

    /** Le début exact du message du runner ({@code ProjectScopes.resolveFolder}), suivi du chemin relatif. */
    static final String MISSING_PREFIX = "Dossier de projet introuvable : ";
    static final String NOT_FOUND = "not_found";

    /** Ligne de journal « le dossier de ce sujet a été constaté sur le poste ». */
    static final String SEEN_TOOL = "subject_folder_seen";

    /**
     * Lignes de journal du sujet qui ne disent rien de son dossier : l'amorçage compte des lectures faites à la racine
     * du poste, et {@code subject_folder} trace la tentative de création, pas son succès.
     */
    static final List<String> SILENT_TOOLS = List.of(RunnerAuditService.TOOL_BOOTSTRAP, SubjectFolderOps.AUDIT_TOOL);

    /** Codes qui ne prouvent pas que l'appel est entré dans le dossier. */
    static final List<String> NEUTRAL_CODES = List.of(NOT_FOUND, RunnerErrorCodes.RUNNER_UNAVAILABLE,
            RunnerErrorCodes.RUNNER_NOT_ON_THIS_NODE, RunnerErrorCodes.RUNNER_PROTOCOL_ERROR,
            RunnerErrorCodes.RUNNER_TIMEOUT, RunnerErrorCodes.INVALID_INPUT, RunnerErrorCodes.UNSUPPORTED_TOOL,
            "denied", "cancelled", "path_outside_root");

    /** Ce que la passerelle a constaté ou fait du dossier. */
    public enum State {
        /** Rien à dire : dossier présent, ou rien d'établi (poste muet). */
        NOTHING,
        /** Jamais vu, créé à l'instant. */
        CREATED,
        /** Déjà vu sur ce poste, absent maintenant : rien n'a été créé. */
        GONE,
        /** Jamais vu, et pas créé (règle, mode plan, commande refusée). */
        NEVER_CREATED
    }

    /**
     * L'issue d'un appel après le traitement du dossier.
     *
     * @param result le résultat à rendre (celui de l'appel rejoué, ou l'échec avec son message exact)
     * @param note   le fait à dire à l'agent en plus du résultat, ou la chaîne vide
     */
    public record Rescue(State state, RunnerCallResult result, String note) {
    }

    private final RunnerToolGateway gateway;
    private final SubjectFolderOps folders;
    private final RunnerAuditService audit;
    private final RunnerAuditRepository audits;
    private final PromptSourceFileRepository promptSources;
    private final RepoIndexPathRepository repoIndex;
    private final GovernanceDepositedFileRepository governanceFiles;
    private final GovernanceDepositService governance;

    public SubjectFolderFirstUse(RunnerToolGateway gateway, SubjectFolderOps folders, RunnerAuditService audit,
            RunnerAuditRepository audits, PromptSourceFileRepository promptSources, RepoIndexPathRepository repoIndex,
            GovernanceDepositedFileRepository governanceFiles, GovernanceDepositService governance) {
        this.gateway = gateway;
        this.folders = folders;
        this.audit = audit;
        this.audits = audits;
        this.promptSources = promptSources;
        this.repoIndex = repoIndex;
        this.governanceFiles = governanceFiles;
        this.governance = governance;
    }

    /** Vrai si ce résultat dit, et dit seulement, que le <b>dossier du sujet</b> n'est pas sur le poste. */
    public static boolean isMissingFolder(Workspace workspace, RunnerCallResult result) {
        return result != null && !result.ok() && NOT_FOUND.equals(result.errorCode())
                && result.errorMessage() != null && !pathOf(workspace).isEmpty()
                && result.errorMessage().strip().equals(MISSING_PREFIX + pathOf(workspace));
    }

    /**
     * Avant la première utilisation (ouverture d'un tour, dépôt d'un fichier) : vérifie le dossier <b>tant que rien ne
     * prouve qu'il a été vu</b>, et le crée au besoin. Un sujet déjà vu ne coûte aucun aller-retour. Ne lève jamais.
     *
     * @param mayCreate vrai si l'écriture sur ce poste est permise sans demander
     * @return l'état du dossier, avec dans {@code note} le fait à joindre au message du tour (ou la chaîne vide)
     */
    public Rescue prepare(UUID userId, Workspace workspace, boolean mayCreate) {
        try {
            if (!isSubjectFolder(userId, workspace) || everSeen(userId, workspace)) {
                return new Rescue(State.NOTHING, null, "");
            }
            RunnerTarget target = RunnerTargets.of(workspace);
            Supplier<RunnerCallResult> list = () -> gateway.listFiles(target, UUID.randomUUID().toString());
            RunnerCallResult listed = list.get();
            if (listed != null && listed.ok()) {
                noteSeen(userId, workspace);
            }
            Rescue rescue = rescue(userId, workspace, target, listed, mayCreate, list);
            return rescue.note().isEmpty() && rescue.state() != State.NOTHING
                    ? new Rescue(rescue.state(), rescue.result(), agentBlock(rescue.result().errorMessage()))
                    : rescue;
        } catch (RuntimeException ex) {
            log.warn("Dossier du sujet non vérifié ({})", ex.getClass().getSimpleName());
            return new Rescue(State.NOTHING, null, "");
        }
    }

    /**
     * Un appel vient d'échouer : si c'est parce que le dossier du sujet manque, le crée quand il n'a <b>jamais</b> été vu
     * puis rejoue l'appel <b>une</b> fois ; sinon remplace le message par le fait exact. Tout autre résultat est rendu
     * tel quel. L'appel d'origine n'a rien exécuté : le runner refuse avant de lancer l'outil.
     *
     * @param retry rejoue le même appel
     */
    public Rescue rescue(UUID userId, Workspace workspace, RunnerTarget target, RunnerCallResult result,
            boolean mayCreate, Supplier<RunnerCallResult> retry) {
        if (!isSubjectFolder(userId, workspace) || target == null
                || !SubjectFolderOps.safePath(target.safeProjectPath()).orElse(target.safeProjectPath())
                        .equals(pathOf(workspace))
                || !isMissingFolder(workspace, result)) {
            return new Rescue(State.NOTHING, result, "");
        }
        String path = pathOf(workspace);
        // La preuve d'abord, le constat ensuite : deux appels du même tour partent ensemble, et celui qui arrive après
        // la création trouve la preuve toute fraîche. C'est le poste qui tranche, jamais la preuve seule.
        boolean seen;
        try {
            seen = everSeen(userId, workspace);
        } catch (RuntimeException ex) {
            log.warn("Passé du dossier illisible, rien n'est créé ({})", ex.getClass().getSimpleName());
            return new Rescue(State.NOTHING, result, "");
        }
        RunnerCallResult again = retry.get();
        if (!isMissingFolder(workspace, again)) {
            return new Rescue(State.NOTHING, again == null ? result : again, "");
        }
        if (seen) {
            return new Rescue(State.GONE, withMessage(again, goneForAgent(path)), "");
        }
        if (!mayCreate) {
            return new Rescue(State.NEVER_CREATED, withMessage(again, neverForAgent(path,
                    "ce tour n'a pas le droit d'écrire sur le poste sans accord ; une écriture autorisée le créera")), "");
        }
        SubjectFolderOps.Outcome outcome = folders.ensureFolder(userId,
                new RunnerTarget(workspace.getHostId(), workspace.getId(), ""), path);
        if (!outcome.inPlace()) {
            return new Rescue(State.NEVER_CREATED, withMessage(again, neverForAgent(path,
                    outcome == SubjectFolderOps.Outcome.UNREACHABLE ? "le poste n'a pas répondu à la création"
                            : "le poste a refusé la création, ou le nom ne le permet pas")), "");
        }
        noteSeen(userId, workspace);
        if (outcome == SubjectFolderOps.Outcome.DONE) {
            log.info("Dossier d'un sujet créé à sa première utilisation (workspace={})", workspace.getId());
            // Le dépôt hérité avait été abandonné faute de dossier : rejoué pour CE sujet, sans rien remplacer.
            try {
                governance.depositOnNewProjectQuietly(userId, workspace.getId());
            } catch (RuntimeException ex) {
                log.warn("Gouvernance non rejouée sur un dossier neuf ({})", ex.getClass().getSimpleName());
            }
        }
        RunnerCallResult replayed = retry.get();
        return outcome == SubjectFolderOps.Outcome.DONE
                ? new Rescue(State.CREATED, replayed == null ? again : replayed, agentBlock(createdForAgent(path)))
                : new Rescue(State.NOTHING, replayed == null ? again : replayed, "");
    }

    /** Note que le dossier de ce sujet est sur le poste : il ne sera plus jamais créé d'office. */
    public void noteSeen(UUID userId, Workspace workspace) {
        if (!isSubjectFolder(userId, workspace)) {
            return;
        }
        audit.recordCall(userId, RunnerTargets.of(workspace), UUID.randomUUID().toString(), SEEN_TOOL,
                pathOf(workspace), new RunnerCallResult(true, "", false, null, 0L, null, null, null, "", false));
    }

    /**
     * Le dossier a-t-il <b>déjà été vu</b> sur ce poste pour ce sujet ? Une base illisible lève : l'appelant ne crée
     * alors rien.
     */
    boolean everSeen(UUID userId, Workspace workspace) {
        UUID workspaceId = workspace.getId();
        UUID hostId = workspace.getHostId();
        return audits.countFolderEvidence(userId, workspaceId, hostId, SILENT_TOOLS, NEUTRAL_CODES) > 0
                || promptSources.countSubjectCopies(userId, workspaceId, hostId) > 0
                || repoIndex.existsByUserIdAndWorkspaceIdAndHostId(userId, workspaceId, hostId)
                || governanceFiles.existsByUserIdAndHostIdAndWorkspaceId(userId, hostId, workspaceId);
    }

    /** Le message d'écran quand le dossier du sujet manque (lecture : rien n'est créé). */
    public String userMessage(UUID userId, Workspace workspace) {
        String path = pathOf(workspace);
        boolean seen;
        try {
            seen = everSeen(userId, workspace);
        } catch (RuntimeException ex) {
            seen = true; // sans preuve lisible, ne rien promettre
        }
        return seen
                ? "Le dossier « " + path + " » n'est plus à cet emplacement sur le poste : il a pu être renommé, "
                        + "déplacé ou supprimé. Rien n'a été recréé."
                : "Le dossier « " + path + " » n'a pas encore été créé sur le poste : il le sera à votre premier "
                        + "message dans ce terminal.";
    }

    /** Un vrai sujet d'un poste, à son emplacement ordinaire (ni terminal du poste, ni worktree d'un chantier). */
    private static boolean isSubjectFolder(UUID userId, Workspace workspace) {
        return userId != null && workspace != null && workspace.getId() != null
                && userId.equals(workspace.getUserId()) && workspace.getHostId() != null && workspace.isRunnerTarget()
                && !workspace.isHostTerminal() && !workspace.isTeamsTerminal() && !pathOf(workspace).isEmpty()
                && (workspace.getTurnWorktreePath() == null || workspace.getTurnWorktreePath().isBlank());
    }

    private static String pathOf(Workspace workspace) {
        String raw = workspace == null || workspace.getProjectPath() == null ? "" : workspace.getProjectPath().strip();
        return SubjectFolderOps.safePath(raw).orElse(raw);
    }

    private static RunnerCallResult withMessage(RunnerCallResult result, String message) {
        return new RunnerCallResult(false, result.content(), result.truncated(), result.exitCode(),
                result.durationMs(), result.bytes(), result.errorCode(), message, result.streamed(),
                result.streamTruncated());
    }

    static String agentBlock(String fact) {
        return "--- Dossier du sujet (fait constaté par la passerelle) ---\n" + fact + "\n";
    }

    static String createdForAgent(String path) {
        return "Le dossier « " + path + " » n'avait JAMAIS été créé sur ce poste (sujet préparé poste éteint). La "
                + "passerelle vient de le créer : il est VIDE, hormis les fichiers de gouvernance du poste s'il est "
                + "gouverné. Rien n'a disparu, rien n'est à retrouver. Les étapes et la conversation du sujet vivent "
                + "dans l'application, pas dans ce dossier : ne demande pas à l'utilisateur de les recopier. Dis-lui en "
                + "une phrase que le dossier vient d'être créé.";
    }

    static String goneForAgent(String path) {
        return "Le dossier « " + path + " » n'est PLUS à cet emplacement sur le poste, alors que ce sujet y a déjà "
                + "travaillé : il a pu être renommé, déplacé ou supprimé hors de l'application. La passerelle n'a rien "
                + "créé et rien effacé. Ne le recrée pas et ne dis pas que son contenu est perdu : demande à "
                + "l'utilisateur où il est maintenant. Les étapes et la conversation du sujet vivent dans "
                + "l'application et sont intactes : ne les fais pas recopier.";
    }

    static String neverForAgent(String path, String why) {
        return "Le dossier « " + path + " » n'a JAMAIS été créé sur ce poste (sujet préparé poste éteint), et il ne l'a "
                + "pas été maintenant : " + why + ". Rien n'a disparu. Les étapes et la conversation du sujet vivent "
                + "dans l'application : ne demande pas à l'utilisateur de les recopier.";
    }
}

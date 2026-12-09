package fr.claudegateway.atelier.sujets;

import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import fr.claudegateway.atelier.RunnerShell;
import fr.claudegateway.runner.audit.RunnerAuditService;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.channel.RunnerErrorCodes;
import fr.claudegateway.runner.channel.RunnerTarget;
import fr.claudegateway.runner.exec.RunnerToolGateway;
import fr.claudegateway.runner.host.InvalidProjectPathException;
import fr.claudegateway.runner.host.RunnerHost;
import fr.claudegateway.runner.host.RunnerHostRepository;
import fr.claudegateway.runner.host.RunnerProjectPath;

/**
 * <b>Les dossiers des sujets, sur le poste</b> (F-292) — créer un dossier, le déplacer — par une commande que la
 * gateway <b>écrit elle-même</b> et fait exécuter par le runner, à la racine du poste.
 *
 * <p><b>Pourquoi une commande et pas un outil runner dédié</b> : le runner n'a ni « créer un dossier » ni
 * « déplacer » ; en ajouter un imposerait une mise à jour de chaque poste (cadrage F-292, D4). La commande est
 * écrite pour l'interpréteur que le poste a déclaré (posix, PowerShell, cmd) et ne porte que des chemins passés par
 * une <b>liste blanche stricte</b> ({@link #safePath}) : aucune valeur venue du modèle n'atteint le shell sans ce
 * filtre, et aucune ne peut fermer une quote.</p>
 *
 * <p><b>Jamais d'écrasement, jamais d'effacement</b> : une destination existante est un refus ({@link
 * Outcome#TARGET_EXISTS}), une source absente est dite ({@link Outcome#SOURCE_MISSING}). La commande ne contient
 * aucune suppression. Chaque appel est journalisé ({@code runner_audit}).</p>
 */
@Component
public class SubjectFolderOps {

    private static final Logger log = LoggerFactory.getLogger(SubjectFolderOps.class);

    /** Nom d'outil inscrit au journal d'audit. */
    static final String AUDIT_TOOL = "subject_folder";

    /** Délai d'une opération de dossier : un déplacement sur le même disque est immédiat. */
    static final long TIMEOUT_MS = 60_000L;

    /** Un segment de chemin autorisé : lettres, chiffres, espace, point, tiret, souligné — rien qui ferme une quote. */
    private static final Pattern SEGMENT = Pattern.compile("[\\p{L}\\p{N}_][\\p{L}\\p{N} ._-]{0,119}");

    private static final String DONE = "CG_DONE";
    private static final String ALREADY = "CG_ALREADY";
    private static final String TARGET_EXISTS = "CG_TARGET_EXISTS";
    private static final String SOURCE_MISSING = "CG_SOURCE_MISSING";

    /** Issue d'une opération de dossier. */
    public enum Outcome {
        /** Fait. */
        DONE,
        /** Le dossier existait déjà (création) : rien à faire. */
        ALREADY,
        /** Le dossier source n'existe pas (déplacement) : rien n'a bougé. */
        SOURCE_MISSING,
        /** La destination existe déjà (déplacement) : rien n'a été écrasé. */
        TARGET_EXISTS,
        /** Le poste ne répond pas. */
        UNREACHABLE,
        /** Refus, chemin hors liste blanche, ou issue illisible : rien n'est garanti. */
        FAILED;

        /** Vrai si le dossier voulu est en place (créé, ou déjà là). */
        public boolean inPlace() {
            return this == DONE || this == ALREADY;
        }
    }

    private final RunnerToolGateway gateway;
    private final RunnerAuditService audit;
    private final RunnerHostRepository hosts;

    public SubjectFolderOps(RunnerToolGateway gateway, RunnerAuditService audit, RunnerHostRepository hosts) {
        this.gateway = gateway;
        this.audit = audit;
        this.hosts = hosts;
    }

    /**
     * Le chemin relatif, normalisé, s'il passe la liste blanche ; vide sinon. La racine ({@code ""}) n'est jamais
     * un dossier de sujet.
     */
    public static Optional<String> safePath(String raw) {
        String path;
        try {
            path = RunnerProjectPath.normalize(raw);
        } catch (InvalidProjectPathException ex) {
            return Optional.empty();
        }
        if (path.isEmpty() || path.length() > 255) {
            return Optional.empty();
        }
        for (String segment : path.split("/")) {
            if (!SEGMENT.matcher(segment).matches() || segment.endsWith(".") || segment.endsWith(" ")) {
                return Optional.empty();
            }
        }
        return Optional.of(path);
    }

    /**
     * Crée le dossier {@code path} sous la racine du poste s'il n'existe pas.
     *
     * @param root cible <b>racine</b> du poste (projet {@code ""}), déjà possédée par l'appelant
     */
    public Outcome ensureFolder(UUID userId, RunnerTarget root, String path) {
        Optional<String> safe = safePath(path);
        if (safe.isEmpty() || root == null || root.hostId() == null) {
            return Outcome.FAILED;
        }
        RunnerShell shell = shellOf(userId, root.hostId());
        return run(userId, root, mkdirCommand(shell, safe.get()), "mkdir " + safe.get());
    }

    /**
     * Déplace le dossier {@code from} vers {@code to} (parent créé au besoin), sans jamais écraser.
     *
     * @param root cible <b>racine</b> du poste (projet {@code ""}), déjà possédée par l'appelant
     */
    public Outcome move(UUID userId, RunnerTarget root, String from, String to) {
        Optional<String> source = safePath(from);
        Optional<String> target = safePath(to);
        if (source.isEmpty() || target.isEmpty() || root == null || root.hostId() == null
                || source.get().equals(target.get()) || target.get().startsWith(source.get() + "/")) {
            return Outcome.FAILED;
        }
        RunnerShell shell = shellOf(userId, root.hostId());
        return run(userId, root, moveCommand(shell, source.get(), target.get()),
                "move " + source.get() + " -> " + target.get());
    }

    /** Au plus autant de fichiers cités dans un signalement de références. */
    static final int MAX_REFERENCES = 15;

    /**
     * Les fichiers du poste qui citent encore {@code oldName} (F-292 / SF-292-03, décision D6) — <b>signalés, jamais
     * réécrits</b>. Recherche littérale par l'outil {@code grep} du runner (pas le shell), à la racine du poste,
     * bornée par le runner lui-même. Vide si le poste ne répond pas : un signalement manqué n'est pas une erreur.
     *
     * @return les chemins relatifs (au plus {@link #MAX_REFERENCES}), ou vide si la recherche n'a pas abouti
     */
    public Optional<java.util.List<String>> references(UUID userId, RunnerTarget root, String oldName) {
        if (oldName == null || oldName.isBlank() || oldName.contains("\\E") || root == null || root.hostId() == null) {
            return Optional.empty();
        }
        com.fasterxml.jackson.databind.node.ObjectNode input =
                com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
        input.put("pattern", "\\Q" + oldName.strip() + "\\E");
        input.put("output_mode", "files_with_matches");
        String callId = UUID.randomUUID().toString();
        RunnerCallResult result;
        try {
            result = gateway.grep(root, callId, input);
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
        try {
            audit.recordCall(userId, root, callId, AUDIT_TOOL, "references " + oldName.strip(), result);
        } catch (RuntimeException ex) {
            log.debug("Recherche de références non journalisée ({})", ex.getClass().getSimpleName());
        }
        if (result == null || !result.ok()) {
            return Optional.empty();
        }
        java.util.List<String> files = new java.util.ArrayList<>();
        for (String line : (result.content() == null ? "" : result.content()).split("\n")) {
            String file = line.strip();
            if (!file.isEmpty() && files.size() < MAX_REFERENCES) {
                files.add(file);
            }
        }
        return Optional.of(java.util.List.copyOf(files));
    }

    private Outcome run(UUID userId, RunnerTarget root, String command, String auditDetail) {
        String callId = UUID.randomUUID().toString();
        RunnerCallResult result;
        try {
            result = gateway.bash(root, callId, command, null, TIMEOUT_MS, null);
        } catch (RuntimeException ex) {
            log.warn("Opération de dossier de sujet non aboutie ({})", ex.getClass().getSimpleName());
            return Outcome.FAILED;
        }
        try {
            audit.recordCall(userId, root, callId, AUDIT_TOOL, auditDetail, result);
        } catch (RuntimeException ex) {
            log.debug("Opération de dossier non journalisée ({})", ex.getClass().getSimpleName());
        }
        return outcomeOf(result);
    }

    /** L'issue lue dans la sortie de la commande ; l'absence de marqueur n'est jamais un succès. */
    static Outcome outcomeOf(RunnerCallResult result) {
        if (result == null) {
            return Outcome.FAILED;
        }
        if (!result.ok()) {
            String code = result.errorCode();
            return RunnerErrorCodes.RUNNER_UNAVAILABLE.equals(code) || RunnerErrorCodes.RUNNER_TIMEOUT.equals(code)
                    || RunnerErrorCodes.RUNNER_NOT_ON_THIS_NODE.equals(code) ? Outcome.UNREACHABLE : Outcome.FAILED;
        }
        String out = (result.content() == null ? "" : result.content()) + "\n"
                + (result.streamed() == null ? "" : result.streamed());
        if (out.contains(TARGET_EXISTS)) {
            return Outcome.TARGET_EXISTS;
        }
        if (out.contains(SOURCE_MISSING)) {
            return Outcome.SOURCE_MISSING;
        }
        if (out.contains(ALREADY)) {
            return Outcome.ALREADY;
        }
        return out.contains(DONE) ? Outcome.DONE : Outcome.FAILED;
    }

    private RunnerShell shellOf(UUID userId, UUID hostId) {
        try {
            return hosts.findByIdAndUserId(hostId, userId).map(RunnerHost::getShell)
                    .flatMap(RunnerShell::fromDeclared).orElse(RunnerShell.POSIX);
        } catch (RuntimeException ex) {
            return RunnerShell.POSIX;
        }
    }

    /** Commande de création, pour l'interpréteur du poste. */
    static String mkdirCommand(RunnerShell shell, String path) {
        return switch (shell) {
            case POWERSHELL -> "if (Test-Path -LiteralPath " + ps(path) + " -PathType Container) { '" + ALREADY
                    + "' } else { New-Item -ItemType Directory -Force -Path " + ps(path) + " | Out-Null; "
                    + "if (Test-Path -LiteralPath " + ps(path) + " -PathType Container) { '" + DONE + "' } }";
            case CMD -> "if exist " + cmd(path + "/") + " (echo " + ALREADY + ") else (mkdir " + cmd(path)
                    + " && echo " + DONE + ")";
            default -> "if [ -d " + sh(path) + " ]; then echo " + ALREADY + "; else mkdir -p -- " + sh(path)
                    + " && echo " + DONE + "; fi";
        };
    }

    /** Commande de déplacement, pour l'interpréteur du poste. */
    static String moveCommand(RunnerShell shell, String from, String to) {
        int slash = to.lastIndexOf('/');
        String parent = slash < 0 ? "" : to.substring(0, slash);
        return switch (shell) {
            case POWERSHELL -> "if (Test-Path -LiteralPath " + ps(to) + ") { '" + TARGET_EXISTS + "' } "
                    + "elseif (-not (Test-Path -LiteralPath " + ps(from) + " -PathType Container)) { '"
                    + SOURCE_MISSING + "' } else { "
                    + (parent.isEmpty() ? "" : "New-Item -ItemType Directory -Force -Path " + ps(parent)
                            + " | Out-Null; ")
                    + "Move-Item -LiteralPath " + ps(from) + " -Destination " + ps(to) + "; "
                    + "if (Test-Path -LiteralPath " + ps(to) + " -PathType Container) { '" + DONE + "' } }";
            case CMD -> "if exist " + cmd(to) + " (echo " + TARGET_EXISTS + ") else (if not exist "
                    + cmd(from + "/") + " (echo " + SOURCE_MISSING + ") else ("
                    + (parent.isEmpty() ? "" : "(if not exist " + cmd(parent + "/") + " mkdir " + cmd(parent)
                            + ") & ")
                    + "move " + cmd(from) + " " + cmd(to) + " >nul && echo " + DONE + "))";
            default -> "if [ -e " + sh(to) + " ]; then echo " + TARGET_EXISTS + "; elif [ ! -d " + sh(from)
                    + " ]; then echo " + SOURCE_MISSING + "; else "
                    + (parent.isEmpty() ? "" : "mkdir -p -- " + sh(parent) + " && ")
                    + "mv -- " + sh(from) + " " + sh(to) + " && echo " + DONE + "; fi";
        };
    }

    private static String sh(String path) {
        return "'" + path + "'";
    }

    private static String ps(String path) {
        return "'" + path + "'";
    }

    private static String cmd(String path) {
        return "\"" + path.replace('/', '\\') + "\"";
    }
}

package fr.claudegateway.runner.progress;

import java.nio.file.Path;
import java.util.regex.Pattern;

/**
 * <b>Où les process écrivent leur progression</b> (F-293 / SF-293-02) : {@code ~/.claude-gateway/progress/}, et un
 * sous-dossier par appel d'outil {@code bash} ({@code CG_PROGRESS_DIR}) — c'est ce sous-dossier qui permet à la
 * gateway de retrouver le sujet. Un script lancé à la main écrit à la racine : il est suivi, sans sujet.
 */
public final class ProgressPaths {

    /** Propriété système qui déplace la racine (tests). */
    static final String ROOT_PROPERTY = "cg.progress.root";

    private static final Pattern CALL_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private ProgressPaths() {
    }

    /** La racine des fichiers de progression du poste. */
    public static Path root() {
        String override = System.getProperty(ROOT_PROPERTY);
        if (override != null && !override.isBlank()) {
            return Path.of(override);
        }
        return Path.of(System.getProperty("user.home", "."), ".claude-gateway", "progress");
    }

    /** Vrai si cet identifiant d'appel peut nommer un sous-dossier (et voyager vers la gateway). */
    public static boolean validCallId(String callId) {
        return callId != null && CALL_ID.matcher(callId).matches();
    }

    /** Le dossier {@code CG_PROGRESS_DIR} d'un appel : son sous-dossier, ou la racine sans identifiant valide. */
    public static Path forCall(String callId) {
        return validCallId(callId) ? root().resolve(callId) : root();
    }
}

package fr.claudegateway.atelier.sujets;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;

import fr.claudegateway.agent.AgentTool;
import fr.claudegateway.atelier.Workspace;

/**
 * <b>Gérer les sujets depuis le terminal du poste</b> (F-292) : les outils et la garde qui décide s'ils sont donnés.
 *
 * <p>Déclarés <b>au seul terminal du poste</b> d'un poste réel ({@link Workspace#isHostTerminal()}) : c'est là qu'on
 * aiguille, crée ({@code create_subject}) et désormais range les sujets. Ailleurs ils n'existent pas, et l'exécuteur
 * refuse un appel malgré tout. Définitions = <b>littéraux stables</b> (cache F-134).</p>
 *
 * <p>Supprimer et fusionner passent par la porte « Autoriser / Refuser » (confirmation explicite de
 * l'utilisateur, D5) ; renommer, redéfinir le périmètre, restaurer et déplacer un chantier sont réversibles ou bénins.</p>
 */
@Component
public class SubjectToolCatalog {

    /** Mettre un sujet à la corbeille (SF-292-02). */
    public static final String DELETE = "supprimer_sujet";
    /** Sortir un sujet de la corbeille (SF-292-02). */
    public static final String RESTORE = "restaurer_sujet";
    /** Renommer un sujet et son dossier (SF-292-02). */
    public static final String RENAME = "renommer_sujet";
    /** Redéfinir le périmètre d'un sujet (SF-292-02). */
    public static final String SCOPE = "perimetre_sujet";
    /** Fusionner des sujets dans un autre (SF-292-03). */
    public static final String MERGE = "fusionner_sujets";
    /** Déplacer un chantier vers un autre sujet (SF-292-03). */
    public static final String MOVE = "deplacer_chantier";

    /** Tous les noms de ce catalogue. */
    public static final Set<String> NAMES = Set.of(DELETE, RESTORE, RENAME, SCOPE, MERGE, MOVE);

    /** Les outils soumis à la confirmation explicite de l'utilisateur (sans « toujours autoriser »). */
    public static final Set<String> CONFIRMED = Set.of(DELETE, MERGE);

    private static final Map<String, Object> SUBJECT_PROP = Map.of("type", "string",
            "description", "Le sujet visé : son nom, le nom de son dossier sous la racine du poste, ou son id.");

    static final AgentTool DELETE_TOOL = new AgentTool(DELETE,
            "Supprime un sujet de ce poste : il disparaît de la liste des sujets. Il part à la CORBEILLE, restaurable "
                    + "30 jours (restaurer_sujet) avec sa conversation, ses attentes et ses chantiers ; ensuite il est "
                    + "effacé. Son dossier sur le poste n'est JAMAIS supprimé. L'utilisateur confirme à l'écran "
                    + "(Autoriser / Refuser). Pour « supprime le sujet X » — ne passe plus un sujet en « clos » à la main "
                    + "pour le faire disparaître.",
            Map.of("type", "object", "properties", Map.of("sujet", SUBJECT_PROP), "required", List.of("sujet")));

    static final AgentTool RESTORE_TOOL = new AgentTool(RESTORE,
            "Sort un sujet de la corbeille de ce poste (supprimé il y a moins de 30 jours) : il revient dans la liste "
                    + "avec sa conversation, ses attentes et ses chantiers.",
            Map.of("type", "object", "properties", Map.of("sujet", SUBJECT_PROP), "required", List.of("sujet")));

    static final AgentTool RENAME_TOOL = new AgentTool(RENAME,
            "Renomme un sujet de ce poste (« renomme pentest-opera en pentests »). Par défaut, son DOSSIER sur le poste "
                    + "est renommé aussi (jamais d'écrasement : si un dossier du nouveau nom existe, rien ne change). "
                    + "La conversation, les attentes et les chantiers suivent. Les références à l'ancien nom dans "
                    + "d'autres fichiers ne sont pas réécrites.",
            Map.of("type", "object",
                    "properties", Map.of(
                            "sujet", SUBJECT_PROP,
                            "nom", Map.of("type", "string",
                                    "description", "Nouveau nom (simple nom de dossier : lettres, chiffres, espaces, "
                                            + "point, tiret, souligné)."),
                            "dossier", Map.of("type", "boolean",
                                    "description", "Renommer aussi le dossier sur le poste (défaut true). false = "
                                            + "l'étiquette seulement.")),
                    "required", List.of("sujet", "nom")));

    static final AgentTool SCOPE_TOOL = new AgentTool(SCOPE,
            "Redéfinit le PÉRIMÈTRE d'un sujet de ce poste, en une ou deux phrases (« pentests couvre désormais tous "
                    + "les pentests, un dossier par pentest »). Le périmètre est montré par sujets_etat et sert à "
                    + "aiguiller. Pense aussi à mettre à jour STATE.md / PLAN-ACTION.md du sujet si besoin. Vide = efface.",
            Map.of("type", "object",
                    "properties", Map.of(
                            "sujet", SUBJECT_PROP,
                            "perimetre", Map.of("type", "string",
                                    "description", "Le périmètre, 1 000 caractères au plus.")),
                    "required", List.of("sujet", "perimetre")));

    static final AgentTool MERGE_TOOL = new AgentTool(MERGE,
            "FUSIONNE un ou plusieurs sujets de ce poste dans un sujet cible (« fusionne pentest-opera et pentest-aemi "
                    + "dans pentests, sous-dossiers opera et aemi »). Le dossier de chaque source est déplacé dans le "
                    + "dossier de la cible, sous son sous-dossier (jamais d'écrasement : un sous-dossier déjà présent "
                    + "n'est pas touché et l'ancien dossier est signalé). Chantiers (renumérotés à la suite), attentes et "
                    + "routines passent à la cible ; la conversation de chaque source reste lisible depuis la cible "
                    + "(recall) ; les sources disparaissent de la liste. Les références aux anciens noms sur le poste "
                    + "sont signalées, jamais réécrites. L'utilisateur confirme à l'écran (Autoriser / Refuser).",
            Map.of("type", "object",
                    "properties", Map.of(
                            "sources", Map.of("type", "array", "minItems", 1, "maxItems", 10,
                                    "items", Map.of("type", "object",
                                            "properties", Map.of(
                                                    "sujet", SUBJECT_PROP,
                                                    "sous_dossier", Map.of("type", "string",
                                                            "description", "Nom du sous-dossier dans la cible "
                                                                    + "(défaut : le nom du dossier de la source).")),
                                            "required", List.of("sujet"))),
                            "cible", Map.of("type", "string",
                                    "description", "Le sujet qui reçoit : nom, dossier ou id."),
                            "dossiers", Map.of("type", "boolean",
                                    "description", "Déplacer aussi les dossiers sur le poste (défaut true).")),
                    "required", List.of("sources", "cible")));

    static final AgentTool MOVE_TOOL = new AgentTool(MOVE,
            "Déplace UN chantier d'un sujet vers un autre sujet de ce poste : il prend le numéro suivant de la cible ; "
                    + "son plan, son historique et ses attentes le suivent. Les fichiers du poste ne bougent pas.",
            Map.of("type", "object",
                    "properties", Map.of(
                            "sujet", SUBJECT_PROP,
                            "chantier", Map.of("type", "integer", "description", "Le numéro du chantier."),
                            "vers", Map.of("type", "string",
                                    "description", "Le sujet qui reçoit : nom, dossier ou id.")),
                    "required", List.of("sujet", "chantier", "vers")));

    /** Vrai si ce nom est un outil de ce catalogue. */
    public static boolean isSubjectTool(String name) {
        return name != null && NAMES.contains(name);
    }

    /** Vrai si cet outil exige la confirmation explicite de l'utilisateur. */
    public static boolean requiresConfirmation(String name) {
        return name != null && CONFIRMED.contains(name);
    }

    /** Vrai si les outils sont ouverts dans ce terminal : terminal du poste d'un poste réel, possédé. */
    public boolean isOpenFor(UUID userId, Workspace workspace) {
        return workspace != null && workspace.isHostTerminal() && workspace.getHostId() != null
                && userId != null && userId.equals(workspace.getUserId());
    }

    /** Les outils à déclarer dans ce terminal (vide hors du terminal du poste). */
    public List<AgentTool> toolsFor(UUID userId, Workspace workspace) {
        if (!isOpenFor(userId, workspace)) {
            return List.of();
        }
        List<AgentTool> tools = new ArrayList<>();
        tools.add(DELETE_TOOL);
        tools.add(RESTORE_TOOL);
        tools.add(RENAME_TOOL);
        tools.add(SCOPE_TOOL);
        tools.add(MERGE_TOOL);
        tools.add(MOVE_TOOL);
        return List.copyOf(tools);
    }
}

package fr.claudegateway.atelier.actions;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import fr.claudegateway.agent.AgentTool;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.billing.EntitlementSpace;
import fr.claudegateway.billing.SpaceEntitlementService;

/**
 * <b>L'outil {@code record_blocker} donné à un agent — et la garde qui décide s'il l'est</b>
 * (F-154 / SF-154-02).
 *
 * <p>Même doctrine que les autres outils de la gateway : la garde est au niveau de l'outil, donné à
 * un utilisateur qui a le <b>droit de l'espace du terminal</b> (Vigie pour un terminal Teams, Forge
 * sinon) ; {@link SpaceEntitlementService} l'ouvre d'office à l'ADMIN. Sans le droit : aucun outil,
 * aucun guide — et donc rien dans la consigne (cache de prompt, F-134).</p>
 */
@Component
public class TerminalActionToolCatalog {

    /** Le nom de l'outil d'inscription. */
    public static final String RECORD = "record_blocker";

    /** Le nom de l'outil de fermeture (F-154 / SF-154-04). */
    public static final String CLOSE = "close_blocker";

    /** Le nom de l'outil de changement d'état (F-175 / SF-175-02). */
    public static final String UPDATE = "update_blocker";

    /** Le nom de l'outil de lecture (F-175 / SF-175-08) : la liste entière, ou une attente en toutes lettres. */
    public static final String READ = "read_blockers";

    /** Le guide ajouté à la consigne quand les outils sont donnés (stable : aucun contenu volatil). */
    public static final String GUIDE = "--- Attentes de l'utilisateur ---\n"
            + "Quand tu butes sur quelque chose que TOI tu ne peux pas faire — il faut contacter "
            + "quelqu'un, obtenir un accès, une validation, une information qui n'est nulle part —, "
            + "appelle record_blocker. L'attente apparaît dans le terminal de l'utilisateur et "
            + "SURVIT au tour ; écrite seulement dans ta réponse, elle serait perdue.\n"
            + "QUAND : uniquement pour une dépendance HUMAINE qui bloque. Pas une liste de choses à "
            + "faire, pas tes propres étapes, pas ce que tu peux trouver ou essayer toi-même. Une "
            + "attente mal inscrite coûte plus cher qu'une attente manquante : elle fait douter de la "
            + "liste entière.\n"
            + "COMMENT : description à l'IMPÉRATIF et du point de vue de l'utilisateur (« Demander "
            + "l'accès VPN à Karim »), blocks = ce que ça débloque (« le déploiement du connecteur »), "
            + "person = qui est concerné, kind = MESSAGE si c'est un message à envoyer, ACTION sinon, "
            + "et key = une clé courte et STABLE du blocage (« acces-vpn-karim ») — c'est elle qui "
            + "évite dix fois la même ligne.\n"
            + "NATURE ET QUI AGIT : donne categorie (ACCES = compte, droit, jeton, VPN, flux ; VALIDATION ; "
            + "INFO ; TRANSMISSION = un fichier, un document ; INCIDENT) et qui (MOI = un geste que "
            + "l'utilisateur fait LUI-MÊME, sans attendre personne : se reconnecter en SSO, redémarrer le "
            + "runner ; CLIENT = quelqu'un chez le client ; TIERS = éditeur, fournisseur, support). Ne "
            + "confonds pas un geste à lui avec une attente envers autrui.\n"
            + "LA LISTE TE SUIT : les attentes ouvertes du poste sont jointes à chaque message, dans le "
            + "bloc « Attentes ouvertes ». REGARDE-LA AVANT D'INSCRIRE : si l'attente y est déjà, "
            + "n'en crée pas une autre ; si elle est « DEMANDÉ », la demande est partie — NE REDEMANDE "
            + "PAS, propose plutôt une relance si elle tarde. Désigne une attente par sa key, ou par son "
            + "id quand la liste n'affiche pas de key. Si la liste est coupée ou une ligne abrégée, lis la suite "
            + "avec read_blockers : ne fais jamais recopier à l'utilisateur ses étapes ou ses attentes.\n"
            + "CE QUE LE RÉSULTAT TE DIT : « inscrite » (c'est neuf), « déjà inscrite » (elle attend "
            + "déjà — n'en reparle pas), « déjà demandé » (on attend la réponse), « annulée par "
            + "l'utilisateur » (il a dit non : NE REDEMANDE PAS, contourne ou explique ce qui restera "
            + "impossible), « déjà faite ».\n"
            + "QUAND LA DEMANDE PART (tu as envoyé le message, ou l'utilisateur dit qu'il l'a envoyé), "
            + "appelle update_blocker avec status=DEMANDE, requested_to = à qui, channel = par où. "
            + "S'il dit qu'il faut la refaire, status=A_FAIRE.\n"
            + "TU CONTINUES TON TOUR : inscrire une attente n'interrompt rien et n'attend rien. Fais "
            + "ensuite tout ce qui ne dépend pas de ce blocage, puis dis clairement ce qui reste "
            + "suspendu à lui.\n"
            + "QUAND L'UTILISATEUR RÉPOND : s'il te dit que c'est fait, ou s'il te donne "
            + "l'information que l'attente demandait, appelle close_blocker. Tu ne fermes pas : tu "
            + "PROPOSES, et l'utilisateur confirme d'un geste. Ne dis jamais qu'elle est fermée.\n"
            + "SAUF S'IL TE DEMANDE EXPLICITEMENT DE LA FERMER dans son message (« tu peux la clore », « ferme "
            + "l'attente VPN ») : passe alors user_words = ses mots EXACTS de ce tour, et close_blocker la ferme "
            + "directement, comme son clic. Jamais de ta propre initiative, ni sur un accord d'un tour passé.\n"
            + "LA RAISON, C'EST SA PAROLE, pas ton résumé : recopie ce qu'il a dit (« Karim a ouvert "
            + "l'accès ce matin »). Une attente fermée sur un résumé approximatif fait croire à un "
            + "fait qui n'a pas été dit.\n"
            + "NE FERME JAMAIS SUR UNE SUPPOSITION. Seulement sur ce qu'il a effectivement dit. Dans "
            + "le doute, laisse ouvert : une attente qui reste est un rappel, une attente fermée à tort "
            + "est une information perdue.\n"
            + "S'IL DIT QUE ÇA N'AVAIT PAS LIEU D'ÊTRE, passe cancelled=true : ce n'est pas « c'est "
            + "fait », et les confondre ferait mentir l'historique.";

    private final SpaceEntitlementService entitlements;

    @Autowired
    public TerminalActionToolCatalog(SpaceEntitlementService entitlements) {
        this.entitlements = entitlements;
    }

    /** Catalogue <b>vide</b> : l'outil n'est jamais donné (formes historiques, tests). */
    public static TerminalActionToolCatalog none() {
        return new TerminalActionToolCatalog(null);
    }

    /** Vrai si ce nom d'outil est l'un de ceux des actions du terminal. */
    public static boolean isTerminalActionTool(String tool) {
        return RECORD.equals(tool) || CLOSE.equals(tool) || UPDATE.equals(tool) || READ.equals(tool);
    }

    /**
     * Vrai si l'outil est ouvert pour ce tour.
     *
     * @param userId    propriétaire du terminal (celui du tour, jamais un paramètre client)
     * @param workspace terminal du tour, déjà vérifié comme possédé
     */
    public boolean isOpenFor(UUID userId, Workspace workspace) {
        if (entitlements == null || userId == null || workspace == null) {
            return false;
        }
        EntitlementSpace space = workspace.isTeamsTerminal()
                ? EntitlementSpace.VIGIE : EntitlementSpace.FORGE;
        try {
            return entitlements.isEntitled(userId, space);
        } catch (RuntimeException e) {
            // Abonnement illisible : fermé, comme toute garde.
            return false;
        }
    }

    /**
     * Les outils à donner à l'agent pour ce tour, ou <b>la liste vide</b>.
     *
     * <p>Ils vont <b>ensemble</b> : donner de quoi inscrire sans donner de quoi fermer
     * remplirait une liste que rien ne viderait.</p>
     */
    public List<AgentTool> toolsFor(UUID userId, Workspace workspace) {
        return isOpenFor(userId, workspace)
                ? List.of(definition(), updateDefinition(), closeDefinition(), readDefinition())
                : List.of();
    }

    /** La définition de l'outil (schéma d'entrée). */
    static AgentTool definition() {
        return new AgentTool(RECORD,
                "Inscrit une ACTION QUE L'UTILISATEUR DOIT FAIRE pour débloquer le travail : "
                        + "contacter quelqu'un, obtenir un accès, une validation. Elle apparaît dans le "
                        + "menu de son terminal et survit au tour. Uniquement pour une dépendance "
                        + "humaine qui bloque — jamais pour tes propres étapes.",
                Map.of("type", "object",
                        "properties", Map.of(
                                "description", Map.of("type", "string",
                                        "description", "Ce qu'il faut faire, à l'impératif et du point de vue de "
                                                + "l'utilisateur (300 caractères au plus)."),
                                "blocks", Map.of("type", "string",
                                        "description", "Ce que ça débloque — la raison d'être de l'action "
                                                + "(200 au plus)."),
                                "person", Map.of("type", "string",
                                        "description", "Qui est concerné, tel que le fil le nomme (120 au plus)."),
                                "kind", Map.of("type", "string",
                                        "description", "MESSAGE si c'est un message à envoyer, ACTION sinon.",
                                        "enum", List.of("ACTION", "MESSAGE")),
                                "key", Map.of("type", "string",
                                        "description", "Clé courte et STABLE du blocage (« acces-vpn-karim ») : "
                                                + "elle évite d'inscrire dix fois la même action."),
                                "categorie", CATEGORIE_PROPERTY,
                                "qui", QUI_PROPERTY,
                                "due_date", DUE_PROPERTY),
                        "required", List.of("description")));
    }

    /** La nature d'une attente (F-180 / SF-180-02). */
    static final Map<String, Object> CATEGORIE_PROPERTY = Map.of("type", "string",
            "description", "La nature : ACCES (compte, droit, jeton, VPN, flux), VALIDATION, INFO, "
                    + "TRANSMISSION (fichier, document), INCIDENT.",
            "enum", List.of("ACCES", "VALIDATION", "INFO", "TRANSMISSION", "INCIDENT"));

    /** L'échéance facultative (F-180 / SF-180-06). */
    static final Map<String, Object> DUE_PROPERTY = Map.of("type", "string",
            "description", "Échéance facultative, AAAA-MM-JJ — seulement si une date a été dite (« d'ici vendredi »).");

    /** Qui doit agir (F-180 / SF-180-02). */
    static final Map<String, Object> QUI_PROPERTY = Map.of("type", "string",
            "description", "Qui doit agir : MOI (un geste que l'utilisateur fait lui-même : SSO, redémarrer "
                    + "le runner), CLIENT (quelqu'un chez le client), TIERS (éditeur, fournisseur, support).",
            "enum", List.of("MOI", "CLIENT", "TIERS"));

    /** La définition de l'outil de fermeture — une PROPOSITION (F-175 / SF-175-02). */
    static AgentTool closeDefinition() {
        return new AgentTool(CLOSE,
                "PROPOSE de fermer une attente quand L'UTILISATEUR A RÉPONDU : il dit que c'est fait, "
                        + "ou il donne l'information demandée. L'attente reste ouverte jusqu'à ce qu'il "
                        + "confirme d'un geste. Désigne-la par sa key (ou son id), et recopie SA parole "
                        + "dans reason. Ne propose jamais sur une supposition. S'il te demande explicitement de "
                        + "la fermer, user_words = ses mots exacts : elle est fermée directement.",
                Map.of("type", "object",
                        "properties", Map.of(
                                "key", Map.of("type", "string",
                                        "description", "La clé de l'attente, telle que la liste la montre."),
                                "id", Map.of("type", "string",
                                        "description", "L'identifiant de l'attente, quand la liste n'affiche "
                                                + "pas de key."),
                                "reason", Map.of("type", "string",
                                        "description", "Ce que l'utilisateur a dit, recopié — pas ton résumé "
                                                + "(300 caractères au plus)."),
                                "cancelled", Map.of("type", "boolean",
                                        "description", "Vrai s'il a dit que l'attente n'avait pas lieu d'être — "
                                                + "ce n'est pas « c'est fait »."),
                                "user_words", Map.of("type", "string",
                                        "description", "Seulement s'il te DEMANDE de la fermer : ses mots EXACTS, "
                                                + "cités tels qu'il les a écrits dans ce tour. L'attente est alors "
                                                + "fermée, sans proposition.")),
                        "required", List.of()));
    }

    /** La définition de l'outil de changement d'état (F-175 / SF-175-02). */
    static AgentTool updateDefinition() {
        return new AgentTool(UPDATE,
                "Fait passer une attente de « À faire » à « Demandé » quand la demande est partie "
                        + "(à qui, par où), ou la remet « À faire » s'il faut la refaire. Ne ferme pas : "
                        + "pour cela, close_blocker propose et l'utilisateur confirme.",
                Map.of("type", "object",
                        "properties", Map.of(
                                "key", Map.of("type", "string",
                                        "description", "La clé de l'attente, telle que la liste la montre."),
                                "id", Map.of("type", "string",
                                        "description", "L'identifiant de l'attente, quand la liste n'affiche "
                                                + "pas de key."),
                                "status", Map.of("type", "string",
                                        "description", "DEMANDE quand la demande est partie, A_FAIRE s'il "
                                                + "faut la refaire.",
                                        "enum", List.of("A_FAIRE", "DEMANDE")),
                                "requested_to", Map.of("type", "string",
                                        "description", "À qui la demande a été faite (120 au plus)."),
                                "channel", Map.of("type", "string",
                                        "description", "Par où : courriel, Teams, ticket… (60 au plus)."),
                                "categorie", CATEGORIE_PROPERTY,
                                "qui", QUI_PROPERTY,
                                "due_date", DUE_PROPERTY),
                        "required", List.of("status")));
    }

    /** La définition de l'outil de lecture (F-175 / SF-175-08) — lecture seule. */
    static AgentTool readDefinition() {
        return new AgentTool(READ,
                "Lit les attentes et étapes OUVERTES en toutes lettres : une seule (key ou id), ou toutes celles de "
                        + "ce terminal, ou de tout le poste. À utiliser quand la liste jointe au message est coupée ou "
                        + "abrégée, plutôt que de demander à l'utilisateur. Lecture seule.",
                Map.of("type", "object",
                        "properties", Map.of(
                                "key", Map.of("type", "string",
                                        "description", "La clé d'une attente, pour la lire seule."),
                                "id", Map.of("type", "string",
                                        "description", "Son identifiant, quand la liste n'affiche pas de key."),
                                "scope", Map.of("type", "string",
                                        "description", "TERMINAL (défaut) : ce terminal ; POSTE : tout le poste.",
                                        "enum", List.of("TERMINAL", "POSTE")),
                                "from", Map.of("type", "integer",
                                        "description", "Rang de la première attente à rendre (1 par défaut), pour "
                                                + "lire la page suivante.")),
                        "required", List.of()));
    }
}

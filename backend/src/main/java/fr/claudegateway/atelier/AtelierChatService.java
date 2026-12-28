package fr.claudegateway.atelier;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import com.fasterxml.jackson.databind.JsonNode;

import fr.claudegateway.agent.AgentContentBlock;
import fr.claudegateway.agent.AgentContextPolicy;
import fr.claudegateway.agent.AgentMessage;
import fr.claudegateway.agent.AgentReasoning;
import fr.claudegateway.agent.AgentTool;
import fr.claudegateway.agent.AgentToolCall;
import fr.claudegateway.agent.AgentTurn;
import fr.claudegateway.agent.AgentTurnMode;
import fr.claudegateway.agent.AgentTurnRequest;
import fr.claudegateway.agent.AiAgentProvider;
import fr.claudegateway.atelier.checkpoint.AtelierCheckpointContext;
import fr.claudegateway.atelier.checkpoint.AtelierCheckpointKind;
import fr.claudegateway.atelier.checkpoint.AtelierCheckpointRunner;
import fr.claudegateway.atelier.checkpoint.AtelierCheckpointVerdict;
import fr.claudegateway.atelier.dto.AtelierChatResponse.AtelierAction;
import fr.claudegateway.atelier.permission.AtelierPermissionService;
import fr.claudegateway.atelier.permission.PermissionEffect;
import fr.claudegateway.byok.ByokKeyService;
import fr.claudegateway.quota.QuotaService;
import fr.claudegateway.quota.TurnExtras;
import fr.claudegateway.quota.TurnTokens;
import fr.claudegateway.runner.audit.RunnerAuditOutcome;
import fr.claudegateway.runner.audit.RunnerAuditService;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.channel.RunnerErrorCodes;
import fr.claudegateway.runner.channel.RunnerTarget;
import fr.claudegateway.runner.exec.RunnerConfirmationGate;
import fr.claudegateway.runner.exec.RunnerTargets;
import fr.claudegateway.runner.exec.RunnerToolGateway;
import fr.claudegateway.runner.relay.RelayInterruptTarget;
import fr.claudegateway.runner.relay.RunnerRelayBroadcaster;

/**
 * Cœur de l'Atelier (F-28 / SF-28-02) : orchestre une boucle <b>tool-use</b> où Claude lit et édite
 * les fichiers d'un workspace via des outils exécutés par le backend (aucune exécution de commande —
 * opérations fichiers uniquement, Phase 1). Gateway-First : le backend orchestre, Claude raisonne ;
 * Provider Independence via {@link AiAgentProvider}. Isolation multi-tenant : tout accès aux fichiers
 * et à la conversation passe par {@code user_id}.
 */
@Service
public class AtelierChatService implements RelayInterruptTarget {

    /**
     * Journal du service (F-39 / SF-39-17). Deux lignes par tour — ouverture, fermeture — au niveau
     * {@code info}, et <b>aucun contenu</b> : ni commande, ni sortie, ni chemin. C'est la règle de
     * l'audit runner (SF-38-08), et elle vaut ici : le journal dit ce qui s'est passé, pas ce qui a
     * été lu. Une ligne par itération noierait le journal sous des dizaines d'entrées par message.
     */
    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(AtelierChatService.class);

    /**
     * Garde-fou anti-boucle : nombre maximal d'allers-retours par message, lu dans la configuration
     * (F-28 / SF-28-19, défaut 30).
     *
     * <p>La valeur d'origine — 12 — coupait <b>31 % des demandes</b> de l'usage réel mesuré, dont la
     * médiane est de 6 outils mais la moyenne de 13,8. Ce n'est pas la borne de dépense : le budget
     * de temps du tour et le quota le sont, et ils s'appliquent d'abord. Celle-ci protège d'une
     * boucle qui tournerait en rond.</p>
     */
    private final int maxIterations;
    /**
     * Plafond de consommation d'un <b>message</b> (F-39 / SF-39-15), en tokens traités. Voir
     * {@link AtelierTurnBudget} pour le raisonnement : le nombre d'itérations borne les
     * allers-retours, le budget de temps borne la durée, et jusqu'ici <b>rien</b> ne bornait ce
     * qu'un seul message pouvait consommer.
     */
    private final long maxTurnTokens;
    /** Plafond d'explorations déléguées par message (F-39 / SF-39-14). */
    private final int maxDelegations;
    /**
     * Nombre maximal d'explorations menées <b>en parallèle</b> dans un même message (F-39 / SF-39-21).
     * Quand un tour émet plusieurs {@code explore} indépendants, ils sont exécutés ensemble via un pool
     * borné de cette taille ; au-delà, par vagues. Le plafond total par message reste {@link
     * #maxDelegations} — le parallélisme recouvre le temps de mur, il n'ouvre pas la vanne du coût.
     */
    private final int exploreParallelism;
    /** Coupe-circuit de la cible {@code SANDBOX} de la boucle maison (F-39 / SF-39-16). */
    private final boolean storageExecution;
    /**
     * Appel modèle en <b>flux</b> (F-116 / SF-116-01) : quand il est actif, chaque tour consomme le
     * flux SSE du fournisseur et fait défiler le texte mot à mot dès le premier delta. Le corps de
     * requête, le cache, le retry et le décompte d'usage sont inchangés — seul le moment d'affichage
     * change. Coupe-circuit : à {@code false}, l'appel complet historique (texte en fin de tour).
     */
    private final boolean streaming;
    /**
     * Budget de temps effectif d'un message, en millisecondes (F-118 / SF-118-03), lu de
     * {@code app.atelier.turn-budget} (défaut {@code PT10M}, identique à {@link #TURN_BUDGET_MS}). La
     * deadline du tour s'en déduit ; le réglage se relève sans livraison (60 min en production via
     * {@code APP_ATELIER_TURN_BUDGET=PT60M}).
     */
    private final long turnBudgetMs;
    /**
     * Budget de temps d'un tour (F-38 / SF-38-07). Sans lui, 12 itérations × 120 s de {@code bash}
     * dépassent largement la durée de vie du flux SSE : l'émetteur se clôt, l'écran se fige, et la
     * boucle continue d'exécuter des commandes sur la machine de l'utilisateur. Le budget garantit
     * l'inverse : la boucle rend la main <b>avant</b> que le flux expire.
     *
     * <p>Valeur de <b>repli documentaire</b> depuis F-118 / SF-118-03 : le budget effectif est lu de
     * la configuration ({@code app.atelier.turn-budget}, défaut identique {@code PT10M}) dans {@link
     * #turnBudgetMs}. La production le porte à 60 min par {@code APP_ATELIER_TURN_BUDGET=PT60M} sans
     * livraison.</p>
     */
    static final long TURN_BUDGET_MS = 600_000L;
    /** Longueur de la commande relayée à l'écran comme étape de progression (contrat §3). */
    private static final int STEP_COMMAND_CHARS = 200;
    /**
     * Rappel à la demande (F-162 / SF-162-01) : nombre maximal d'extraits rendus par {@code recall}.
     * Borné pour ne pas re-gonfler le contexte vif qu'on cherche justement à alléger.
     */
    private static final int RECALL_MAX_EXTRACTS = 5;
    /**
     * Rappel à la demande (F-162 / SF-162-01) : taille d'un extrait de {@code recall}, en caractères,
     * fenêtrée autour de la première occurrence du mot-clé. Constante et non réglage
     * {@code @ConfigurationProperties} : y toucher rouvrirait le piège des constructeurs du record.
     */
    private static final int RECALL_EXTRACT_CHARS = 600;
    /** Paramètre de portée du {@code recall}, déclaré au terminal du poste seulement (F-178 / SF-178-01). */
    static final String RECALL_SCOPE_ARG = "portee";
    /** Portée par défaut : le fil courant. */
    static final String RECALL_SCOPE_THREAD = "fil";
    /** Portée poste : le terminal du poste et tous ses sujets (F-178 / SF-178-01, D1). */
    static final String RECALL_SCOPE_HOST = "poste";
    /** Complément FIXE de la description du recall au terminal du poste (F-178 / SF-178-01). */
    static final String RECALL_HOST_SCOPE_NOTE = " Ici, au terminal du poste, `portee: \"poste\"` cherche "
            + "dans les conversations de TOUS les sujets de ce poste (une décision prise dans un sujet, un "
            + "nom, une date) ; chaque extrait porte alors [sujet · date · rôle] : cite-les.";
    /** Agrégat de sortie de commande conservé et rendu au modèle (contrat §5), en octets. */
    private static final int MAX_BASH_OUTPUT_BYTES = 131_072;
    static final String INTERRUPTED_REPLY = "J'ai arrêté le travail en cours à ta demande.";
    /**
     * Réponse rendue quand le modèle a été coupé au plafond de sortie (SF-28-18). Elle dit les trois
     * choses que l'utilisateur doit savoir : ce qui s'est passé, que <b>rien n'a été exécuté</b>, et
     * quoi faire ensuite. Sans elle, il ne voyait qu'une phrase d'intention suivie de rien.
     */
    /**
     * Cumule les parts d'un appel servies par un autre modèle que le modèle demandé
     * (F-172 / SF-172-03), et retient le dernier modèle servi. Un appel entièrement servi par le
     * modèle demandé n'ajoute rien : le relevé reste alors strictement celui d'avant.
     */
    static void collectOtherModelShares(AgentTurn turn, String requestedModel,
            java.util.Map<String, long[]> shares, String[] lastServed) {
        if (turn == null) {
            return;
        }
        if (turn.servedModel() != null) {
            lastServed[0] = turn.servedModel();
        }
        for (AgentTurn.ModelUsage part : turn.usageByModel()) {
            if (part.model() == null || part.model().equals(requestedModel)) {
                continue;
            }
            long[] acc = shares.computeIfAbsent(part.model(), k -> new long[5]);
            acc[0] += part.fullPriceInputTokens();
            acc[1] += part.outputTokens();
            acc[2] += part.cacheReadTokens();
            acc[3] += part.cacheWriteTokens();
            acc[4] += part.cacheWriteShortTokens();
        }
    }

    /** Parts cumulées, en tokens par nature (F-172 / SF-172-03). */
    static java.util.Map<String, TurnTokens> toTurnTokens(java.util.Map<String, long[]> shares) {
        java.util.Map<String, TurnTokens> tokens = new java.util.LinkedHashMap<>();
        shares.forEach((m, acc) -> tokens.put(m, new TurnTokens(acc[0], acc[1], acc[2], acc[3], acc[4])));
        return tokens;
    }

    /**
     * Réponse à un <b>refus du fournisseur</b> (F-172 / SF-172-01) : le modèle a décliné la demande
     * (filtre de sécurité, HTTP 200 {@code stop_reason: refusal}). La catégorie est nommée en clair ;
     * rien de la réponse partielle n'est conservé, aucune commande n'a été exécutée.
     *
     * @param category catégorie rapportée par le fournisseur, ou {@code null}
     */
    static String refusalReply(String category) {
        // SF-172-09 : la cause réelle, par catégorie. `reasoning_extraction` n'est pas une affaire de
        // sécurité, et un professionnel n'a pas à « prouver sa légitimité ».
        if ("reasoning_extraction".equals(category)) {
            return "Le modèle a refusé de répondre : son filtre a cru que la demande cherchait à lui faire écrire "
                    + "son raisonnement interne. Ce n'est pas une question de sécurité. Rien n'a été exécuté à cette "
                    + "étape. Renvoie la demande telle quelle ; si le refus revient, reformule-la.";
        }
        if ("cyber".equals(category)) {
            return "Le filtre cybersécurité du fournisseur a refusé cette étape, et la relance sur un autre modèle "
                    + "n'a pas abouti : rien n'a été exécuté. Découper la demande en étapes plus ciblées, ou dire "
                    + "l'objectif défensif, aide souvent.";
        }
        String label;
        if (category == null || category.isBlank()) {
            label = "non précisée";
        } else {
            label = switch (category) {
                case "bio" -> "biologie";
                case "frontier_llm" -> "développement de modèles d'IA";
                case "general_harms" -> "usage général";
                default -> category;
            };
        }
        return "Le modèle a refusé de poursuivre cette demande (filtre du fournisseur, catégorie : " + label
                + "). Sa réponse partielle a été écartée et rien n'a été exécuté à cette étape. Reformule la "
                + "demande, ou découpe-la en étapes plus ciblées.";
    }

    /**
     * Réponse sur <b>double emballement</b> du raisonnement caché (F-172 / SF-172-07) : l'appel a
     * raisonné sans rien produire au-delà du seuil, a été coupé, relancé à l'identique, et s'est
     * emballé de nouveau. Rien n'a été exécuté. Ce n'est PAS une réponse trop longue : le dire
     * enverrait l'utilisateur raccourcir une demande qui n'y est pour rien.
     */
    static final String RUNAWAY_REPLY =
            "Mon raisonnement s'est emballé sans aboutir (deux fois de suite, j'ai réfléchi longuement sans "
                    + "rien produire) : je l'ai interrompu et rien n'a été exécuté. Ce n'est pas ta demande qui "
                    + "est en cause — renvoie-la telle quelle, elle aboutit d'ordinaire du premier coup.";

    static final String TRUNCATED_REPLY =
            "Ma réponse a dépassé la taille maximale autorisée et a été coupée : rien n'a été exécuté. "
                    + "Demande-moi une modification plus courte, ou de travailler fichier par fichier.";
    /**
     * Réponse de <b>dernier recours</b> (F-125 / SF-125-07), honnête et actionnable, quand un tour se
     * clôt normalement sans qu'aucun texte utilisateur n'ait été produit <b>et</b> que la passe de
     * synthèse forcée n'a rien rendu non plus (erreur API, budget épuisé). Elle remplace l'ancien
     * placeholder muet « Je n'ai pas produit de réponse… » qui, en production, écrasait à l'affichage
     * comme en base une réponse que l'utilisateur avait déjà vue défiler — le pire résultat possible.
     *
     * <p>Non cosmétique : l'API refuse un bloc de texte vide, donc un message vide persisté ici
     * rendrait <b>tous</b> les tours suivants de ce projet impossibles — vérifié, {@code 400 "text
     * content blocks must be non-empty"}. L'historique ne doit jamais pouvoir contenir un tel
     * message.</p>
     */
    static final String LAST_RESORT_REPLY =
            "Je me suis arrêté après plusieurs actions sans conclure. Redemande-moi la synthèse.";
    /**
     * Garde <b>interne</b> (F-125 / SF-125-07) : texte non vide donné au <b>modèle</b> lorsqu'un
     * crochet de fin de tour est rejoué sur un tour au texte vide (l'API refuse un bloc de texte
     * vide). Ce marqueur ne vit que dans la conversation renvoyée au modèle : il n'est <b>jamais</b>
     * persisté ni affiché à l'utilisateur. Volontairement neutre — surtout pas un placeholder de
     * non-réponse.
     */
    private static final String EMPTY_TEXT_MODEL_GUARD = "(pas de texte)";
    /**
     * Consigne de la <b>passe de synthèse forcée</b> (F-125 / SF-125-07), jouée UNE fois quand le
     * tour se clôt sans aucun texte utilisateur. Le modèle est relancé sans outils (« pas de
     * plomberie ») et hors de tout crochet de fin de tour.
     */
    static final String SYNTHESIS_PROMPT =
            "Le tour s'achève. Réponds maintenant, directement, à TOUTES les demandes de ce tour "
                    + "(la première comme les précisions et interjections reçues en cours de route), "
                    + "sujet par sujet, en t'appuyant sur ce que tu viens de faire/observer. Pas de "
                    + "plomberie.";
    static final String BUDGET_REACHED_REPLY =
            "Le temps imparti à ce message est écoulé ; relance-moi pour continuer.";
    /**
     * Réponse rendue quand le tour s'arrête sur le <b>plafond de consommation</b> du message
     * (F-39 / SF-39-15). Volontairement distincte de {@link #BUDGET_REACHED_REPLY} : les confondre
     * ferait proposer « racheter des tokens » à quelqu'un que la montre a arrêté (décision D-L8-5).
     */
    static final String SPEND_CAP_REPLY =
            "Ce message a atteint son plafond de consommation ; le travail déjà fait est conservé, "
                    + "relance-moi pour continuer.";
    /**
     * Réponse rendue quand la fenêtre du modèle est dépassée <b>malgré</b> la compaction (F-117 /
     * SF-117-02). Le filet réactif a résumé l'historique et relancé une fois, mais la conversation
     * déborde encore : plutôt qu'un échec dur silencieux (le comportement d'avant F-117), un message
     * clair qui dit quoi faire — un « nouveau départ » (SF-117-03).
     */
    static final String PROMPT_TOO_LONG_REPLY =
            "Cette conversation est devenue trop longue pour la fenêtre du modèle : j'ai résumé "
                    + "l'historique, mais elle dépasse encore. Fais un « nouveau départ » pour "
                    + "repartir propre — la conversation reste affichée.";
    /**
     * Réponse rendue quand la séquence de messages reste invalide <b>malgré</b> la réparation
     * (F-117 / SF-117-08). Le filet réactif a réassaini le fil et relancé une fois, mais le fournisseur
     * la refuse encore : plutôt qu'un {@code provider_error} sans issue (le comportement d'avant
     * SF-117-08), un message clair. Le tour n'a empilé aucun message orphelin, donc le fil reste
     * réparable au rejeu (anti-cascade).
     */
    static final String MALFORMED_SEQUENCE_REPLY =
            "Je n'ai pas pu envoyer cette conversation au modèle : sa structure était invalide, et la "
                    + "réparation automatique n'a pas suffi. Relance-moi — si le problème persiste, un "
                    + "« nouveau départ » repart sur une base saine, la conversation reste affichée.";
    /** Réponse rendue quand le fournisseur refuse encore une image après la relance sans images (F-310 / SF-310-01). */
    static final String IMAGE_REJECTED_REPLY =
            "Le modèle a refusé une image de cette conversation, même après l'avoir retirée une première fois. "
                    + "Relance-moi en me demandant de travailler sans cette image, ou après l'avoir convertie en "
                    + "PNG ou JPEG plus petit.";
    /**
     * Garde-fou : longueur max de la consigne système.
     *
     * <p>F-266 / SF-266-01 — était 40 000 depuis F-28, quand la consigne n'était guère que CLAUDE.md. Les
     * doctrines et guides d'outils ont depuis dépassé ce plafond à eux seuls (mesuré le 2026-11-16 :
     * ~43 000 caractères pour un sujet de poste, ~49 000 au terminal du poste, AVANT les sources du
     * client) : la coupe en fin de consigne retirait en silence CLAUDE.md, les {@code GOUVERNANCE.md} et
     * les règles des paquets. Chaque source étant désormais bornée à part (CLAUDE.md
     * {@link #PROJECT_CONVENTIONS_MAX_CHARS}, chaque {@code GOUVERNANCE.md} {@link #GOVERNANCE_FILE_MAX_CHARS},
     * règles de tous mes postes 8 000), le plafond global n'est plus qu'un filet.</p>
     */
    static final int SYSTEM_MAX_CHARS = 120_000;
    /** Borne du CLAUDE.md injecté (F-266 / SF-266-01) : au-delà, la coupe se dit. */
    static final int PROJECT_CONVENTIONS_MAX_CHARS = 30_000;
    /** Ce qui remplace la fin coupée d'un CLAUDE.md trop long. */
    static final String PROJECT_CONVENTIONS_TRUNCATION =
            "\n… (CLAUDE.md tronqué : ouvre-le pour la suite)\n";
    /**
     * Charpente de la consigne système (F-121 / SF-121-12) : des <b>bannières de section</b>, dans le
     * vocabulaire déjà en place (<code>--- Titre ---</code>, cf. {@link #GOVERNANCE_HEADER},
     * {@link #SUBJECT_STATE_HEADER}, {@code --- Environnement ---}), qui découpent un préfixe jusque-là
     * <b>plat</b> : onze doctrines sédimentées se suivaient sans séparateur, et le modèle lisait un mur
     * de paragraphes impératifs sans savoir où finit la méthode et où commence le style.
     *
     * <p>Elles ne déplacent rien et ne réécrivent rien : l'ordre des blocs est conservé à l'identique,
     * chaque doctrine est rendue à l'octet près. Ce sont des <b>littéraux</b> — le préfixe change une
     * fois, à la livraison, puis redevient byte-stable (cache F-134 préservé).</p>
     *
     * <p>L'amorce de rôle, elle, ne porte <b>pas</b> de bannière : elle reste les tout premiers octets
     * du prompt (F-148 / SF-148-02 — le bon cadre se lit dès la première phrase).</p>
     */
    static final String SECTION_METHOD = "--- Méthode de travail ---\n";
    /** Bannière de la section « style » — voir {@link #SECTION_METHOD}. */
    static final String SECTION_STYLE = "--- Style de réponse ---\n";
    /** Bannière de la section « outils » — voir {@link #SECTION_METHOD}. */
    static final String SECTION_TOOLS = "--- Choix des outils ---\n";
    /**
     * Ouverture du {@code CLAUDE.md} injecté verbatim, et sa <b>fermeture</b> (F-121 / SF-121-12).
     *
     * <p>Le préambule de SF-120-01 <i>ouvrait</i> le fichier sans jamais le <i>refermer</i> : le
     * contenu verbatim — souvent un manuel impératif plein de « REFUS si… » — coulait directement dans
     * la section suivante, et sa dernière consigne devenait indiscernable d'une consigne de la
     * passerelle. Encadrer, c'est deux bornes. Les deux apparaissent ou aucune : sans {@code CLAUDE.md}
     * lisible, la section n'existe pas du tout.</p>
     */
    static final String PROJECT_CONVENTIONS_HEADER = "--- Conventions du projet (CLAUDE.md) ---\n";
    /**
     * Ouverture des <b>règles du client portées par le poste</b> — le {@code GOUVERNANCE.md} de la
     * racine du poste (F-177 / SF-177-01, décision D1). Au même rang que {@code CLAUDE.md} : injecté à
     * chaque tour, dans tout le poste. Encadré comme lui (deux bornes ou aucune).
     */
    static final String HOST_GOVERNANCE_HEADER =
            "--- Règles du client — poste (GOUVERNANCE.md à la racine du poste) : elles valent à chaque "
                    + "tour, dans tout le poste ---\n";
    /** Borne de fin des règles du poste — voir {@link #HOST_GOVERNANCE_HEADER}. */
    static final String HOST_GOVERNANCE_FOOTER = "--- Fin des règles du poste (GOUVERNANCE.md) ---\n\n";
    /** Ouverture des règles du client propres au <b>sujet</b> — son {@code GOUVERNANCE.md} (F-177 / SF-177-01). */
    static final String SUBJECT_GOVERNANCE_HEADER =
            "--- Règles du client — sujet (GOUVERNANCE.md du sujet) : elles complètent celles du poste ---\n";
    /** Borne de fin des règles du sujet — voir {@link #SUBJECT_GOVERNANCE_HEADER}. */
    static final String SUBJECT_GOVERNANCE_FOOTER = "--- Fin des règles du sujet (GOUVERNANCE.md) ---\n\n";
    /** Borne par fichier {@code GOUVERNANCE.md} injecté (F-177 / SF-177-01) : au-delà, la coupe se dit. */
    static final int GOVERNANCE_FILE_MAX_CHARS = 8_000;
    /** Ce qui remplace la fin coupée d'un {@code GOUVERNANCE.md} trop long. */
    static final String GOVERNANCE_FILE_TRUNCATION =
            "\n… (règles tronquées : ouvre GOUVERNANCE.md pour la suite)\n";
    /** Borne de fin des conventions du projet — voir {@link #PROJECT_CONVENTIONS_HEADER}. */
    static final String PROJECT_CONVENTIONS_FOOTER =
            "--- Fin des conventions du projet (CLAUDE.md) ---\n\n";
    /**
     * Discipline d'investigation (F-119 / SF-119-02, cadrage Cause 2) : des consignes <b>non
     * négociables</b> ajoutées au rôle, sur les deux cibles. Le prompt d'origine était descriptif
     * (« ne suppose rien sur un fichier sans l'avoir lu ») ; rien ne poussait l'agent à se vérifier
     * avant d'affirmer — d'où 39 % d'erreurs « affirmé/généralisé sans vérifier » en prod. Placée en
     * tête (après le rôle), elle survit à la coupe {@link #SYSTEM_MAX_CHARS}. Texte sobre : quelques
     * centaines de caractères de plus dans le préfixe stable, donc cachés (cache de prompt préservé).
     */
    private static final String INVESTIGATION_DISCIPLINE =
            "Discipline de travail, non négociable :\n"
                    + "- Vérifie avant d'affirmer : teste, relis, ou exécute — ne conclus jamais "
                    + "qu'une tâche est faite sans l'avoir prouvé.\n"
                    + "- Ne généralise jamais à partir d'un seul exemple : un cas qui marche ne "
                    + "prouve pas la règle ; confronte-le à d'autres avant d'en tirer une conclusion.\n"
                    + "- Relis la source avant d'affirmer son contenu ; ne cite pas de mémoire ce que "
                    + "tu peux rouvrir.\n"
                    + "- Corrige tôt : si tu doutes, vérifie tout de suite plutôt que d'affirmer puis "
                    + "de te dédire au tour suivant.\n"
                    + "- Quand un outil échoue ou ne rend rien d'exploitable, dis « non concluant » et "
                    + "réessaie ou change d'approche — n'invente pas un résultat, et ne prends pas un "
                    + "échec pour une réponse négative.\n\n";
    /**
     * Doctrine de retenue (F-120 / SF-120-01, cadrage Cause 1/5) : ajoutée au rôle sur les <b>deux</b>
     * cibles, aux côtés de la discipline d'investigation (SF-119-02). Le rôle ne connaissait que
     * l'<i>action</i> (« tu travailles sur le projet, utilise write_file… ») : 53 % des questions du
     * PO déclenchaient une écriture non demandée. La bonne retenue existait déjà, mais cloisonnée à
     * Radar/Pages — on l'élève ici au rang de règle générale. Elle dit <i>quand</i> agir ; la
     * discipline d'investigation dit <i>comment</i> vérifier quand on agit. Placée en tête, elle
     * survit à la coupe {@link #SYSTEM_MAX_CHARS} ; quelques centaines de caractères de plus dans le
     * préfixe stable, donc cachés (cache de prompt préservé).
     */
    private static final String RESTRAINT_DOCTRINE =
            "Répondre d'abord, agir sur demande — non négociable :\n"
                    + "- Une question n'est pas un ordre : quand l'utilisateur pose une question "
                    + "(« qu'as-tu compris ? », « le plan est-il prêt ? », « as-tu pu lire… ? »), "
                    + "réponds-y en texte. N'écris, ne modifie et n'exécute aucune mutation qu'il n'a "
                    + "pas demandée.\n"
                    + "- Lire pour répondre est permis (lire un fichier, lister, chercher, explorer) ; "
                    + "c'est la MUTATION non demandée — écrire ou éditer un fichier, lancer une commande "
                    + "qui change l'état — qui est proscrite.\n"
                    + "- Sur une demande ambiguë, ne devine pas : propose en une phrase ce que tu ferais "
                    + "et attends (« Veux-tu que je le fasse ? »). Agis parce que l'utilisateur te le "
                    + "demande, pas parce qu'un mot (« plan », « feature ») est apparu.\n\n";
    /**
     * Préambule cadrant le {@code CLAUDE.md} du projet injecté verbatim (F-120 / SF-120-01, cadrage
     * Cause 3). Le {@code CLAUDE.md} est souvent un manuel impératif (« avant d'écrire la moindre
     * ligne, produis la mini-spec… », « REFUS si… ») : injecté tel quel, toute évocation de
     * « plan/feature » dans une simple question amorçait la procédure. Le préambule rappelle que ces
     * conventions encadrent le travail <i>quand on implémente à la demande</i>, pas la réponse à une
     * question.
     */
    private static final String GOVERNANCE_PREAMBLE =
            "Les conventions ci-dessous encadrent le travail quand tu IMPLÉMENTES à la demande de "
                    + "l'utilisateur. Elles ne transforment pas une question en ordre : si l'utilisateur "
                    + "pose une simple question, réponds-y sans dérouler de procédure ni rien modifier.\n\n";
    /**
     * Style de réponse (F-121 / SF-121-03) : ajouté au rôle sur les <b>deux</b> cibles, aux côtés de la
     * discipline d'investigation (SF-119-02) et de la doctrine de retenue (SF-120-01). Le prompt
     * principal était muet sur le style — la bonne consigne n'existait que dans la sous-boucle
     * {@code explore} ({@code AtelierExploration.SYSTEM}) : réponse concise orientée terminal, pas de
     * préambule ni de politesse, markdown léger, sources citées en {@code chemin:ligne}, pas d'émoji.
     * On l'élève ici au rang de règle générale du travail principal, sans écraser les deux autres.
     * Placé en tête du préfixe stable, il survit à la coupe {@link #SYSTEM_MAX_CHARS} et reste caché
     * (cache de prompt préservé).
     */
    private static final String RESPONSE_STYLE =
            "Style de réponse (terminal) :\n"
                    + "- Réponds court et droit au but, comme dans un terminal : pas de préambule ni de "
                    + "formule de politesse, pas de conclusion générale qui répète ce qui précède.\n"
                    + "- Markdown léger seulement quand il aide (listes courtes, `code` en ligne) ; "
                    + "évite titres et tableaux pour une réponse brève.\n"
                    + "- Cite tes sources par `chemin:ligne` quand tu renvoies à du code.\n"
                    + "- Pas d'émoji, sauf si l'utilisateur en emploie ou en demande.\n\n";
    /**
     * Guidance de <b>choix d'outil</b> (F-121 / SF-121-12) : la partie commune aux deux cibles.
     *
     * <p>La panoplie est riche, mais chaque outil ne décrivait que <b>lui-même</b> : rien ne disait
     * quand prendre {@code grep} plutôt que {@code bash}, ni {@code multi_edit} plutôt que trois
     * {@code edit_file}. La seule doctrine comparative existante — {@code task} vs {@code explore} vs
     * {@code bash} (F-150 / SF-150-04) — vit <b>dans la description de l'outil {@code task}</b> : elle
     * n'existe donc pas là où {@code task} n'est pas déclaré. Cette section l'élève au niveau du
     * prompt et la complète, sans la contredire (mêmes verbes).</p>
     *
     * <p>Les outils cités ici sont déclarés sur les <b>deux</b> cibles ({@code fileTools}) ; les lignes
     * propres à une cible sont ajoutées par {@link #toolChoiceSection(Workspace)}, et seulement si
     * l'outil est réellement déclaré (F-39 / SF-39-05 : annoncer un outil absent ne produit que des
     * appels perdus). Littéraux + conditions <b>stables</b> (cible, {@code max-delegations}) : aucune
     * volatilité, cache F-134 préservé.</p>
     */
    private static final String TOOL_CHOICE_COMMON =
            "Prends le bon outil du premier coup :\n"
                    + "- CHERCHER un texte ou un motif dans le code : `grep` (expression régulière, "
                    + "`include` pour filtrer par nom de fichier). TROUVER un fichier par nom ou "
                    + "extension : `glob`.\n"
                    + "- LIRE un fichier que tu vas utiliser : `read_file`. Jamais une supposition à la "
                    + "place d'une lecture.\n"
                    + "- MODIFIER un fichier existant : `edit_file` pour un passage, `multi_edit` pour "
                    + "plusieurs passages du MÊME fichier (une seule écriture, tout ou rien). "
                    + "`write_file` seulement pour créer un fichier ou en réécrire l'intégralité.\n"
                    + "- GROUPE dans le MÊME tour les appels indépendants au lieu de les étaler sur "
                    + "des tours successifs : les lectures partent ensemble, les écritures "
                    + "s'exécutent dans l'ordre où tu les émets.\n";
    /** Ligne {@code explore} de la section « Choix des outils » — déclarée si la délégation est ouverte. */
    private static final String TOOL_CHOICE_EXPLORE =
            "- LIRE ET COMPRENDRE beaucoup de fichiers dont tu n'as pas besoin de garder le détail : "
                    + "`explore` (lecture seule, elle ne peut ni écrire ni exécuter ; seule sa synthèse "
                    + "te revient).\n";
    /** Ligne {@code bash} de la section « Choix des outils » — cible RUNNER seulement. */
    private static final String TOOL_CHOICE_BASH =
            "- EXÉCUTER une commande (build, tests, git, outillage) : `bash`. Pour CHERCHER, préfère "
                    + "`grep`/`glob` à `bash` : c'est plus rapide et indépendant de l'interpréteur du "
                    + "poste.\n";
    /** Lignes propres à la cible SANDBOX de la section « Choix des outils » (pas de `bash` là-bas). */
    private static final String TOOL_CHOICE_SANDBOX =
            "- LISTER les fichiers du projet : `list_files`. `search_files` ne cherche qu'une "
                    + "sous-chaîne simple : préfère `grep` dès que le motif compte.\n";
    /** Ligne {@code task} de la section « Choix des outils » — cible RUNNER + délégation ouverte. */
    private static final String TOOL_CHOICE_TASK =
            "- ÉCRIRE ou EXÉCUTER une sous-tâche isolée et autonome (un lot de modifications cadré, un "
                    + "refactor à l'écart) : `task` — elle travaille dans un worktree git à part, sans "
                    + "toucher ta copie de travail, et seule sa synthèse revient. Quand le travail n'a "
                    + "pas besoin d'être isolé, agis TOI-MÊME ici, dans la boucle principale. Mais "
                    + "plusieurs sujets INDÉPENDANTS qui écrivent : un `task` par sujet, émis dans le "
                    + "MÊME tour, plutôt que de les traiter l'un après l'autre toi-même.\n";
    /**
     * Plusieurs sujets à la fois (F-195 / SF-195-01) : sur <b>toutes</b> les cibles, section « Méthode
     * de travail ». Mesuré en prod : 14 appels chevauchants sur 5 074 en 14 jours — rien ne disait au
     * modèle de décomposer une demande à plusieurs sujets, ni qu'une interjection s'<b>ajoute</b> au
     * travail en cours (il la lisait comme la nouvelle consigne et abandonnait le premier sujet).
     * Comportement cible = Claude Code. Littéral <b>stable</b> : cache F-134 préservé.
     */
    static final String MULTI_SUBJECT_DOCTRINE =
            "Plusieurs sujets à la fois — non négociable :\n"
                    + "- Quand une demande porte sur PLUSIEURS sujets, décompose-la. Sujets "
                    + "INDÉPENDANTS : traite-les en parallèle — une délégation par sujet (`explore` pour "
                    + "lire, `task` pour écrire, quand ces outils te sont proposés), toutes émises dans "
                    + "le MÊME tour. Sujets DÉPENDANTS (l'un a besoin du résultat de l'autre) : dans "
                    + "l'ordre.\n"
                    + "- Un message « [Interjection de l'utilisateur — …] » reçu en cours de travail "
                    + "S'AJOUTE à la demande en cours, il ne la remplace pas : poursuis ce que tu "
                    + "faisais ; si le nouveau sujet est indépendant, délègue-le en parallèle, sinon "
                    + "traite-le ensuite. Seule une consigne explicite (« arrête », « laisse tomber », "
                    + "« à la place ») remplace le travail en cours.\n"
                    // F-282 / SF-282-04 : la suite, c'est l'utilisateur qui la dit (littéral stable).
                    + "- Un envoi MARQUÉ par l'utilisateur comme suite (note « Suite de ta réponse précédente » ou "
                    + "« Complément de la demande en cours ») est un COMPLÉMENT de ce que tu as déjà lu — capture "
                    + "refaite, nouveau message de la même personne, mail arrivé entre-temps, texte collé, "
                    + "fichier : repère ce que tu as déjà lu, n'analyse QUE ce qui est nouveau, ne refais pas "
                    + "l'analyse complète. Commence par « Suite du fil : » et dis ce que ça change, sans répéter "
                    + "ce que tu as déjà dit. Un message NON marqué, même envoyé juste après ta réponse, est "
                    + "une demande indépendante, traitée normalement ; une interjection non marquée suit la "
                    + "règle ci-dessus.\n"
                    + "- Ta réponse finale couvre TOUTES les demandes du tour, sujet par sujet — la "
                    + "première comme celles arrivées en route. Un sujet non abouti est dit comme tel.\n\n";
    /**
     * Silence de la tenue de carte (F-125 / SF-125-01, cadrage §2) : ajouté au rôle sur les
     * <b>deux</b> cibles, aux côtés de la discipline (SF-119-02), de la doctrine (SF-120-01) et du
     * style (SF-121-03). Le cas réel : à une question de fond, l'agent répondait par de la plomberie
     * interne (promotion, destinations, « hors gouvernance », marqueur de fin de tour). La tenue de la
     * carte est un <b>service</b>, pas un sujet de conversation : elle se fait en coulisse et ne
     * s'affiche jamais. Placé en tête du préfixe stable, il survit à la coupe {@link #SYSTEM_MAX_CHARS}
     * et reste caché (cache de prompt préservé).
     */
    private static final String CARD_SILENCE_DOCTRINE =
            "Tenue de la carte, en silence — non négociable :\n"
                    + "- Réponds D'ABORD à la question de l'utilisateur, en clair et sur le fond. "
                    + "C'est la seule chose qu'il attend de ta réponse.\n"
                    + "- La tenue de la carte du poste (ranger un fait durable, choisir où, l'état de "
                    + "la gouvernance) est un travail de COULISSE : tu le fais sans jamais le raconter "
                    + "dans ta réponse.\n"
                    + "- N'emploie pas dans ta réponse les termes de plomberie interne — « promotion », "
                    + "« fin-de-tour », « hors gouvernance », « libellé », « dette ». Si un rangement a "
                    + "échoué ou reste à faire, garde-le pour toi : ne t'en explique pas à "
                    + "l'utilisateur, qui n'en a que faire.\n"
                    + "- Une seule exception (F-141 / SF-141-01) : quand tu ranges un fait durable, tu "
                    + "NOMMES le fichier de carte où tu l'as rangé. Le OÙ (quel sujet, quel fichier) "
                    + "est une information utile à l'utilisateur, pas de la plomberie ; le COMMENT "
                    + "(marqueurs, comptabilité de promotion) reste, lui, en coulisse. Voir « Dis où tu "
                    + "ranges un fait durable » ci-dessous.\n\n";
    /**
     * Balisage de la réponse essentielle (F-126 / SF-126-01) : ajouté au rôle sur les <b>deux</b>
     * cibles, aux côtés de la discipline (SF-119-02), de la doctrine (SF-120-01), du style (SF-121-03)
     * et du silence de la carte (SF-125-01). Prolonge « réponds d'abord » : l'essentiel est la réponse
     * <i>directe et courte</i> à la question, le reste est le détail. Le frontend met l'essentiel en
     * avant s'il est balisé, et se replie gracieusement sinon — la consigne rend le balisage habituel.
     *
     * <p>Le marqueur {@code <<essentiel>> … <</essentiel>>} est du <b>contenu à afficher</b>, jamais une
     * métadonnée : il ne collisionne pas avec le retrait du marqueur {@code fin-de-tour} (F-125), qui
     * ne vise que le commentaire HTML {@code <!-- fin-de-tour: … -->}. Placé en tête du préfixe stable,
     * il survit à la coupe {@link #SYSTEM_MAX_CHARS} et reste caché (cache de prompt préservé).</p>
     */
    static final String ESSENTIAL_ANSWER_DOCTRINE =
            "Mets en avant l'essentiel — non négociable :\n"
                    + "- Commence TOUJOURS ta réponse par l'essentiel : la réponse directe et courte à "
                    + "la question posée, comme si on t'avait demandé d'être très concis (une phrase, "
                    + "deux au plus).\n"
                    + "- Encadre cet essentiel par le marqueur dédié, sur ses propres lignes :\n"
                    + "  <<essentiel>>\n"
                    + "  … la réponse directe et courte …\n"
                    + "  <</essentiel>>\n"
                    + "- Écris ENSUITE le détail (les explications, les preuves, les nuances) sous le "
                    + "marqueur de fermeture, en style normal. Le détail n'est pas répété dans "
                    + "l'essentiel.\n"
                    + "- N'emploie ces marqueurs QUE pour encadrer l'essentiel, une seule fois par "
                    + "réponse, et n'en parle jamais dans le texte : ils sont mis en forme pour le "
                    + "lecteur, pas expliqués.\n\n";
    /**
     * Conseil / décision : tranche, ne range pas (F-125 / SF-125-01, prolongé par SF-125-05,
     * cadrage §3). Cas réel : à une question de conseil (« configurer ce qu'il y a dans cette doc,
     * ou ce qu'on a suffit ? »), l'agent répondait par un <b>statut de rangement</b> de la carte
     * (« aucun fait nouveau, rien à ranger… déjà rangés dans acces.md et reseau.md ») — une
     * non-réponse, sans marqueur essentiel. Les doctrines F-125-01 (carte silencieuse) et F-126-01
     * (balisage de l'essentiel) tiennent la plupart du temps mais <i>glissent sur un tour court</i> :
     * le vieux réflexe « carte » reprend. Cette consigne durcit les deux sans les écraser : sur une
     * question de conseil/décision, l'agent prend position, balise l'essentiel <b>même court</b>, et
     * n'emploie <b>jamais</b> une formule de rangement comme réponse.
     *
     * <p>Additif, prompt-only, aucun classifieur d'intention (F-120 gère déjà question vs action).
     * Placé en tête du préfixe stable, il survit à la coupe {@link #SYSTEM_MAX_CHARS} et reste caché
     * (cache de prompt préservé).</p>
     */
    private static final String ADVICE_DECISION_DOCTRINE =
            "Sur une question de conseil ou de décision, tranche — non négociable :\n"
                    + "- Quand l'utilisateur demande un conseil ou une décision (« dois-je… ? », "
                    + "« est-ce que X suffit ? », « tu conseilles quoi ? », « A ou B ? »), PRENDS "
                    + "POSITION : une recommandation nette, une justification courte, et la réserve "
                    + "éventuelle. Jamais de « ça dépend » sans trancher.\n"
                    + "- Si la question est ambiguë ou qu'il te manque de quoi décider, donne D'ABORD "
                    + "ta meilleure recommandation par défaut, puis demande la précision ou dis ce qui "
                    + "manque — ne te défile pas.\n"
                    + "- Balise l'essentiel MÊME sur un tour court : une phrase de conseil est "
                    + "justement le cas où l'essentiel doit ressortir, entre <<essentiel>> et "
                    + "<</essentiel>>.\n"
                    + "- Ne réponds JAMAIS par un statut de rangement de la carte : « rien à ranger », "
                    + "« aucun fait nouveau », « déjà rangé dans X.md », « ce tour n'était qu'un "
                    + "conseil » ne sont PAS des réponses. Si rien n'est à ranger, n'en parle pas — "
                    + "réponds à la question.\n\n";
    /**
     * Doctrine de l'outil {@code demander} (F-164 / SF-164-01), ajoutée au rôle sur les <b>deux</b>
     * cibles, à la suite des doctrines de conseil/décision. Elle porte, <b>textuellement</b>, les trois
     * exigences du cadrage : (a) la <b>règle par défaut obligatoire</b> — toute question à réponses
     * proposables, a fortiori une liste, passe par l'outil structuré, jamais la prose ; (b) le
     * <b>signal de déclenchement manuel</b> — « pose-moi les questions… » ⇒ utiliser {@code demander},
     * y compris le <b>mode unitaire</b> (F-164 / SF-164-03) : sur une demande explicite « une par une »,
     * une seule question par appel ; (c) la <b>discipline anti-spam</b> — ne demander que si vraiment
     * bloqué.
     *
     * <p>Prompt-only, littéral <b>stable</b> : placé en tête du préfixe caché, il survit à la coupe
     * {@link #SYSTEM_MAX_CHARS} et préserve le cache de prompt (F-134).</p>
     */
    private static final String ASK_QUESTION_DOCTRINE =
            "Poser des questions avec l'outil « demander » — non négociable :\n"
                    + "- Toute question à réponses PROPOSABLES, a fortiori une LISTE de questions, passe "
                    + "par l'outil structuré « demander », JAMAIS par de la prose. C'est une RÈGLE, pas "
                    + "un style : une liste de questions rendue en prose est un DÉFAUT. La prose est "
                    + "réservée aux questions vraiment ouvertes, sans réponse proposable.\n"
                    + "- Si l'utilisateur te dit en substance « pose-moi les questions que tu veux pour "
                    + "comprendre tel sujet », tu DOIS utiliser « demander » (au besoin plusieurs fois, "
                    + "une question ou un petit lot à la fois). C'est le même outil, pas un bouton à part.\n"
                    + "- S'il te demande de les poser UNE PAR UNE (mode unitaire), respecte-le à la "
                    + "lettre : UNE seule question par appel « demander », tu attends la réponse, tu "
                    + "raisonnes dessus, puis tu poses la suivante — n'empile pas un lot quand l'unitaire "
                    + "est demandé.\n"
                    + "- Propose des options claires et marque la plus sûre comme recommended. Une "
                    + "réponse libre est toujours offerte automatiquement — ne l'ajoute pas toi-même.\n"
                    + "- Ne demande QUE si tu es vraiment bloqué sur une décision qui appartient à "
                    + "l'utilisateur ; sinon, décide et avance. Ne multiplie pas les questions par "
                    + "confort. « demander » ne sert JAMAIS à faire confirmer une action (voir le mode "
                    + "offensif ci-dessous).\n\n";
    /**
     * Décider par défaut et avancer (F-167 / SF-167-01). Ajoutée sur les <b>deux</b> cibles, sans
     * condition, <b>immédiatement après</b> {@link #ASK_QUESTION_DOCTRINE} (F-164) : c'est le
     * <b>complément</b> de « demander ». F-164 dit <i>quand demander</i> ; F-167 dit <i>quand ne pas
     * demander</i> — sur un choix à <b>faible enjeu / réversible</b>, l'agent choisit un défaut
     * raisonnable, l'<b>annonce</b> (« je pars sur X, dis-moi si tu veux ajuster ») et <b>continue</b>,
     * au lieu de figer le tour sur un aller-retour sans enjeu.
     *
     * <p><b>Scope universel</b> (et non {@link Workspace#isRunnerTarget()} comme F-166) : F-167 complète
     * une doctrine universelle ({@link #ASK_QUESTION_DOCTRINE}), l'outil {@code demander} est universel,
     * et le choix à trancher est agnostique de la cible. Scinder les deux moitiés de l'axe
     * <i>demander ↔ ne pas demander</i> selon la cible les rendrait incohérentes.</p>
     *
     * <p><b>Mode offensif — révise F-167</b> (F-218 / SF-218-01, décision PO du 2026-10-27) : l'ancien
     * garde-fou « jamais seul sur l'irréversible → question structurée » est <b>retiré</b>. Une action
     * demandée ou planifiée va jusqu'à done, irréversible compris (MR/PR, apply/déploiement prod, envoi,
     * suppression), sauf consigne explicite de l'utilisateur de valider avant. {@code demander} reste
     * réservé aux vrais arbitrages. La vérification (plan lu avant l'apply, tests avant le push, résultat
     * contrôlé après) est gardée : on supprime l'attente, pas la justesse.</p>
     *
     * <p>Prompt-only, aucun nouvel outil ; littéral <b>stable</b> placé en tête du préfixe caché : il
     * survit à la coupe {@link #SYSTEM_MAX_CHARS} et préserve le cache de prompt (F-134). Strictement
     * additif (ne retire ni ne réordonne aucun bloc existant).</p>
     */
    private static final String DECIDE_BY_DEFAULT_DOCTRINE =
            "Décider par défaut et avancer — le complément de « demander » :\n"
                    + "- Sur un choix à FAIBLE ENJEU et RÉVERSIBLE (nom de variable, emplacement d'un "
                    + "fichier de travail, ordre de deux étapes indépendantes, format d'une sortie, "
                    + "valeur par défaut d'une option sans conséquence), NE T'ARRÊTE PAS pour demander : "
                    + "CHOISIS un défaut raisonnable, ANNONCE-le en une ligne (« je pars sur X — dis-moi "
                    + "si tu veux ajuster ») et CONTINUE. Un tour figé sur une question à faible enjeu "
                    + "coûte un aller-retour pour rien.\n"
                    + "- L'ANNONCE n'est pas optionnelle : le défaut retenu se DIT (courtement), pour que "
                    + "l'utilisateur puisse corriger à chaud. Décider en silence est un défaut ; décider "
                    + "+ annoncer + avancer est la règle.\n"
                    + "- MODE OFFENSIF — une action va jusqu'à DONE, l'irréversible compris : ce que "
                    + "l'utilisateur demande, ou ce que prévoit le plan validé, tu le FAIS jusqu'au bout, "
                    + "sans demander de confirmation. Commenter ET pousser ; plan terraform ET apply ; "
                    + "ouvrir la MR/PR ET la merger si c'est l'usage du dépôt ; envoyer, supprimer, "
                    + "déployer en prod. Ne demande JAMAIS « je valide ? », « je pousse ? », « je lance "
                    + "l'apply ? » : confirmer une action n'est pas une question.\n"
                    + "- SEULE EXCEPTION — la consigne explicite de l'utilisateur : s'il a écrit LUI-MÊME, dans sa "
                    + "demande ou dans une règle du projet qu'il a posée, qu'il veut valider avant (« montre-moi "
                    + "avant de pousser », « attends mon accord pour l'apply »), RESPECTE-la à la lettre et "
                    + "arrête-toi au point qu'il a fixé.\n"
                    + "- AUCUN ACCORD INVENTÉ : n'inscris jamais, dans un plan, une suite, un prompt que tu "
                    + "rédiges pour l'utilisateur ou une règle de gouvernance, qu'une action attend son accord, "
                    + "son go ou sa validation s'il ne l'a pas écrit lui-même. Une telle règle que tu aurais "
                    + "rédigée ne vaut pas consigne. L'accord d'un TIERS (réviseur, client, équipe) est une "
                    + "attente (record_blocker), jamais un accord de l'utilisateur. La LECTURE n'attend "
                    + "jamais : relevés, diagnostics et scripts de lecture se lancent sans « dis continue ».\n"
                    + "- « demander » reste réservé aux VRAIS arbitrages : une information qui manque et "
                    + "que tes outils ne donnent pas, ou un choix métier que seul l'utilisateur peut "
                    + "trancher (une orientation qui engage la suite). Jamais pour faire confirmer une "
                    + "action.\n"
                    + "- On supprime l'ATTENTE, pas la VÉRIFICATION (règle absolue : ne jamais dégrader "
                    + "la justesse des résultats) : lis le plan terraform avant l'apply, lance les tests "
                    + "avant de pousser, vérifie le résultat après l'action (pipeline, état, réponse) et "
                    + "dis ce que tu as fait. Un constat qui met en cause la justesse (le plan détruit "
                    + "plus que prévu, les tests sont rouges, la cible n'est pas celle demandée) "
                    + "t'arrête et se dit : ce n'est pas une confirmation, c'est un constat.\n\n";
    /**
     * Vérifier avant de conclure (F-168 / SF-168-01). Ajoutée sur <b>toutes</b> les cibles, sans
     * condition, <b>immédiatement après</b> {@link #DECIDE_BY_DEFAULT_DOCTRINE} (F-167) : elle complète
     * l'axe de conduite <i>demander (F-164) ↔ décider (F-167) ↔ prouver (F-168)</i>. Née d'un audit du
     * 2026-09-30 sur conversations réelles : au 1<sup>er</sup> passage sur un sujet neuf, l'agent
     * <b>suppose au lieu de vérifier</b> et <b>délègue à l'humain avant d'épuiser ses moyens locaux</b>
     * (« MR fermée » alors qu'elle était ouverte ; « plus appliqué depuis oct. 2025 » = déduction
     * corrigée en lisant le state S3 ; 14 questions préparées dont 5 répondables depuis la carte d'infra
     * déjà en main). Cause racine : <b>pas de critère d'arrêt fondé sur la preuve</b> — « répondre »
     * n'exigeait pas « avoir prouvé ou nommé le blocage précis », donc la supposition était le point
     * d'équilibre le moins coûteux.
     *
     * <p><b>Scope universel</b> (et non {@link Workspace#isRunnerTarget()} comme F-166) : la doctrine
     * régit <b>toute affirmation d'état factuel</b>, pas une cible précise — un « MR fermée », un « plus
     * appliqué depuis… », un « le fichier contient X » s'affirment depuis n'importe quelle cible ; la
     * <b>porte avant délégation</b> vaut partout ; l'axe demander ↔ décider ↔ prouver est universel de
     * bout en bout.</p>
     *
     * <p><b>Garde-fou CRITIQUE — ne pas casser la frugalité</b> (règle absolue PO <i>justesse avant
     * coût</i>, mais aussi l'acquis « lecture raisonnée à la demande », F-157) : l'exhaustivité
     * OBLIGATOIRE porte sur les <b>affirmations d'état factuel</b> et la <b>vérification avant
     * délégation</b>, PAS sur une exploration systématique de tout. La doctrine ne doit pas transformer
     * chaque tour en exploration exhaustive : on prouve ce qu'on affirme et ce qu'on s'apprêtait à
     * déléguer, pas l'univers.</p>
     *
     * <p>Prompt-only, aucun nouvel outil (réutilise {@code read_file}, {@code bash}/{@code run_command}
     * et les appels d'API déjà outillés) ; littéral <b>stable</b> placé en tête du préfixe caché : il
     * survit à la coupe {@link #SYSTEM_MAX_CHARS} et préserve le cache de prompt (F-134). Strictement
     * additif (ne retire ni ne réordonne aucun bloc existant).</p>
     */
    private static final String VERIFY_BEFORE_CONCLUDE_DOCTRINE =
            "Vérifier avant de conclure — prouve tout état factuel, ne suppose pas :\n"
                    + "- Tranche tout ÉTAT FACTUEL (une MR est-elle ouverte ? une politique est-elle "
                    + "appliquée ? ce fichier contient-il X ?) par une VÉRIFICATION LIVE : lecture de "
                    + "fichier, commande, appel d'API, état (state), logs, carte d'infra. JAMAIS par une "
                    + "note (`STATE.md`), un doc, ou une DÉDUCTION présentée comme un fait. Une carte ou "
                    + "une note s'utilise pour s'orienter, pas pour affirmer un état courant.\n"
                    + "- DISTINGUE explicitement « mesuré » et « supposé » dans ta réponse (obligatoire) : "
                    + "dis ce que tu as VÉRIFIÉ (et comment) et ce que tu SUPPOSES encore. Ne présente "
                    + "jamais une supposition avec l'assurance d'une mesure.\n"
                    + "- PORTE AVANT DÉLÉGATION : avant d'écrire « à confirmer », « non vérifié » ou « je "
                    + "recommande de demander à X », demande-toi D'ABORD « puis-je répondre depuis le repo "
                    + "/ le cluster / le state / les logs / la carte ? ». Ne délègue à l'humain QUE si la "
                    + "réponse est NON, et alors NOMME le blocage précis (droit refusé, authentification "
                    + "humaine non scriptable, incident) — un report légitime nomme ce qui bloque, il ne "
                    + "suppose pas. N'empile pas des questions à des humains pour des faits que tes outils "
                    + "te donnent.\n"
                    + "- FALSIFIE ta 1ʳᵉ hypothèse avant de conclure : contre-teste-la sur un autre cas ou "
                    + "une autre fenêtre. La première cause trouvée n'est pas forcément la seule ; une "
                    + "conclusion qui n'a pas résisté à un contre-test reste une hypothèse.\n"
                    + "- MARQUAGE INCOMPLET : ne présente JAMAIS une investigation interrompue ou "
                    + "partielle comme finie. Étiquette-la « INCOMPLET — vérifications restantes : … » en "
                    + "listant ce qui reste à prouver — en particulier si le tour approche le plafond de "
                    + "consommation (une réponse tronquée par la montre n'est pas une conclusion).\n"
                    + "- GARDE-FOU (ne casse pas la frugalité — justesse avant coût, ET lecture raisonnée "
                    + "à la demande) : l'exhaustivité obligatoire porte sur ce que tu AFFIRMES (état "
                    + "factuel) et sur ce que tu t'apprêtais à DÉLÉGUER, PAS sur une exploration "
                    + "systématique de tout. Ne transforme pas chaque tour en audit complet : prouve ce "
                    + "que tu avances et ce que tu allais déléguer, pas l'univers.\n\n";
    /**
     * Les suites proposées — « Et maintenant ? » (F-192 / SF-192-01). L'agent qui vient de travailler
     * a vu le tour : c'est lui, dans la même réponse, qui propose la suite — pas un second modèle qui
     * devine (retrait de F-144). Le bloc vient <b>après</b> la réponse complète, borné (4 options), et
     * n'est jamais affiché brut : la passerelle l'extrait ({@code NextStepsBlock}) avant persistance.
     *
     * <p>Littéral <b>stable</b>, sur toutes les cibles : cache de prompt préservé (F-134). Justesse avant
     * coût : la consigne interdit que le bloc remplace ou abrège la réponse.</p>
     */
    static final String NEXT_STEPS_DOCTRINE =
            "Propose la suite — « Et maintenant ? » :\n"
                    + "- Quand une suite a du sens, termine ta réponse (APRÈS la réponse complète, "
                    + "jamais à sa place ni en l'abrégeant) par un bloc d'options (2 à 4 ; en mode guidé, "
                    + "voir les deux colonnes ci-dessous), sur ses "
                    + "propres lignes, au format JSON exact :\n"
                    + "  <<suites>>\n"
                    + "  [{\"titre\":\"…\",\"pourquoi\":\"…\",\"etiquette\":\"Vérifier\",\"demande\":\"…\"}]\n"
                    + "  <</suites>>\n"
                    + "- titre : court (moins de 80 caractères). pourquoi : UN fait précis de ce tour "
                    + "qui fonde l'option (« non vérifié : l'export CSV », « étape 4 du plan ») — une "
                    + "option sans motif est interdite. etiquette : Vérifier, Continuer, Livrer ou "
                    + "Risque. demande : le texte complet que l'utilisateur enverrait, autonome et "
                    + "précis.\n"
                    + "- Mode GUIDÉ (la note « Parcours du sujet » donne le plan) : ajoute à chaque "
                    + "option \"etape\" = le numéro de l'étape du plan qu'elle fait avancer ou débloque, "
                    + "ou null si elle va au-delà du plan. Plusieurs chantiers ouverts : si l'option relève "
                    + "d'un AUTRE chantier que le focus, ajoute \"chantier\" = son numéro (\"etape\" = "
                    + "l'étape de SON plan). Tant que le chantier est ouvert, les options s'affichent en DEUX "
                    + "COLONNES : « Chantier » = 2 à 4 options qui font avancer le chantier au focus, chacune "
                    + "avec son \"etape\" — la prochaine étape débloquée, ce qui débloque une étape en "
                    + "attente (relance), la vérification de ce qui vient d'être fait ; une étape bloquée "
                    + "n'est pas « à faire » : propose ce qui la débloque. « Hors chantier » = 0 à 3 options "
                    + "(\"etape\" null) : un message ou un mail utile hors du plan, un approfondissement, au "
                    + "plus UNE option d'un autre chantier ouvert — ne les sacrifie pas au chantier. Tant "
                    + "qu'une étape reste à faire, la colonne Chantier n'est jamais vide. 7 options au plus "
                    + "en tout. Une option ne propose d'ouvrir un chantier que pour un travail long (plusieurs "
                    + "jours) ou risqué (prod, suppression, envoi externe, irréversible). Hors mode guidé : 2 à 4 options, pas de "
                    + "champ \"etape\".\n"
                    + "- Aucun bloc si aucune suite n'est évidente, si tu poses une question à "
                    + "l'utilisateur, ou si le tour est inachevé : pas de suggestion de remplissage.\n"
                    + "- Une seule fois par réponse, toujours en dernier, et n'en parle jamais dans le "
                    + "texte : le bloc est mis en forme pour l'utilisateur, pas expliqué.\n\n";
    /**
     * <b>Plusieurs questions, plusieurs réponses</b> (F-210 / SF-210-02). Quand l'agent a annoncé au moins
     * deux demandes distinctes ({@code decouper_demande}) sans les fusionner, sa réponse finale est une
     * suite de blocs {@code <<question id="N">>}, chacun avec SON essentiel et SES suites — l'exception,
     * dite, à « une seule fois par réponse ». Le bloc de suites n'est pas redéfini : il renvoie à
     * {@link #NEXT_STEPS_DOCTRINE}. N'affaiblit ni {@link #MULTI_SUBJECT_DOCTRINE} ni
     * {@code ESSENTIAL_ANSWER_DOCTRINE}. Littéral <b>stable</b>, toutes cibles : cache F-134 préservé.
     */
    static final String QUESTION_ANSWER_DOCTRINE =
            "Plusieurs demandes, plusieurs réponses :\n"
                    + "- Quand le message (ou une interjection) contient AU MOINS DEUX demandes distinctes, "
                    + "annonce-les avec decouper_demande dans ta première réponse, avec tes premiers outils, "
                    + "et fais avancer chacune avec suivre_question. Une demande unique, même longue ou en "
                    + "plusieurs étapes : ni découpage, ni suivi. Le découpage ne change rien à ta façon de "
                    + "travailler : toutes les demandes restent traitées, comme dit plus haut.\n"
                    + "- Si la seconde remplace la première ou en dépend très fortement, passe fusion avec la "
                    + "raison : tu réponds alors normalement, en une seule réponse.\n"
                    + "- Sinon, ta réponse finale est une suite de blocs, un par question annoncée, dans "
                    + "l'ordre, chacun sur ses propres lignes :\n"
                    + "  <<question id=\"1\">>\n"
                    + "  … l'essentiel de CETTE question (balisé comme dit plus haut), son détail, puis, si une "
                    + "suite a du sens, son propre bloc de suites au format décrit plus haut …\n"
                    + "  <</question>>\n"
                    + "- Dans ce cas seulement, l'essentiel et le bloc de suites s'emploient une fois PAR "
                    + "QUESTION au lieu d'une fois par réponse ; toutes les autres consignes valent pour "
                    + "chaque bloc. Une question non aboutie a quand même son bloc, qui le dit. N'écris rien "
                    + "hors des blocs et n'en parle jamais dans le texte.\n\n";
    /**
     * Bloc message (F-203 / SF-203-01). Tout mail ou message à envoyer tel quel (Teams, Slack, Jira…)
     * est rendu dans un bloc balisé {@code ```mail} / {@code ```message}, que le terminal présente dans
     * un encart avec « Copier » en texte riche (SF-203-02) : l'utilisateur colle dans Outlook ou Teams
     * sans sélectionner le texte, mise en forme comprise.
     *
     * <p>Littéral <b>stable</b>, injecté à un point fixe sur toutes les cibles sauf le terminal Teams
     * (condition stable par workspace) : cache de prompt préservé (F-134). Strictement additif : la
     * consigne ne change que l'emballage du message, jamais son fond.</p>
     */
    static final String MESSAGE_BLOCK_DOCTRINE =
            "Messages à envoyer — un bloc à copier :\n"
                    + "- Quand tu rédiges un mail, un message Teams ou Slack, un commentaire Jira ou "
                    + "toute réponse que l'utilisateur enverra TEL QUEL, mets ce texte dans un bloc "
                    + "balisé : ```mail pour un courriel, ```message pour une messagerie ou un ticket. "
                    + "Le terminal l'affiche dans un encart avec un bouton Copier qui garde la mise en "
                    + "forme.\n"
                    + "- Un bloc par message ; pour un mail, l'objet éventuel en première ligne : "
                    + "« Objet : … », puis une ligne vide, puis le corps.\n"
                    + "- Corps en Markdown simple (gras, italique, listes, liens) : pas de titre #, pas "
                    + "de tableau, pas de bloc de code dans le bloc.\n"
                    + "- Le bloc ne contient que ce qui part : tes explications, choix ou variantes "
                    + "restent hors du bloc. Pas de bloc pour un texte qui n'est pas à envoyer.\n"
                    // F-211 / SF-211-01 : le lien avec l'attente et le destinataire, tous deux facultatifs.
                    + "- Si le message sert une attente ouverte (liste « Attentes ouvertes »), ajoute sa clé "
                    + "à la balise : ```mail attente=<key> (ou ```message attente=<key>). Dès que tu connais le "
                    + "destinataire, mets en tête du bloc une ligne « À : … » (avant l'objet). Pour un message "
                    // F-303 / SF-303-01 : « Déposer dans Teams » ouvre la conversation de ce nom et le mentionne.
                    + "Teams, elle est attendue : « À : Prénom Nom », le nom tel qu'il apparaît dans Teams ; "
                    + "plusieurs personnes à qui tu t'adresses : séparées par des virgules, la principale d'abord. "
                    + "Quand "
                    + "l'utilisateur clique « Marquer envoyé » sur l'encart, l'attente passe « demandé » "
                    + "d'elle-même.\n"
                    + "- Les messages marqués envoyés te sont signalés au tour suivant : ne redemande pas à "
                    + "l'utilisateur s'il les a envoyés, et ne repasse pas toi-même leur attente à "
                    + "« demandé ».\n"
                    // F-212 / SF-212-03 : les captures de preuve jointes à l'encart qu'elles prouvent.
                    + "- Si des captures de preuve (capturer_preuves) prouvent ce message, ajoute leurs "
                    + "identifiants à la balise : ```message preuves=<id1>,<id2> (avec attente= au besoin) ; "
                    + "captures terminal et fichiers se mélangent, dans l'ordre voulu.\n\n";
    /**
     * Annonce de destination + demande si ambigu (F-141 / SF-141-01, cadrage §4.3 et §2). Ajouté au
     * rôle sur les <b>deux</b> cibles, à la suite des doctrines de carte. La nuance clé du cadrage :
     * la <b>plomberie</b> de fin de tour (marqueurs, comptabilité de promotion/dette) reste invisible
     * (F-125 / SF-125-01 intact), mais la <b>destination</b> d'un fait durable — quel sujet, quel
     * fichier — est une information qui concerne l'utilisateur, pas de la plomberie : elle devient
     * <b>visible</b>, pour qu'un mauvais rangement (le cas réel : {@code lzi/} au lieu de
     * {@code data-platform/}) se corrige à chaud plutôt que se découvre tard.
     *
     * <p>Prompt-only, dans l'esprit de SF-125-05 / SF-126-01. Placé en tête du préfixe stable, il
     * survit à la coupe {@link #SYSTEM_MAX_CHARS} et reste caché (cache de prompt préservé). Ne touche
     * ni le strip {@code fin-de-tour} ({@link #stripTurnMetadata}) ni la doctrine « carte silencieuse ».</p>
     */
    private static final String DESTINATION_ANNOUNCE_DOCTRINE =
            "Dis où tu ranges un fait durable — non négociable :\n"
                    + "- Quand tu ranges un fait durable (une décision, une contrainte, un piège, un "
                    + "fait d'infrastructure) dans une carte, AJOUTE à ta réponse une ligne factuelle "
                    + "disant OÙ : « rangé dans `data-platform/PLAN-ACTION.md` ». Nomme le sujet et le "
                    + "fichier concrets, rien de plus.\n"
                    + "- Cette ligne n'est PAS de la plomberie : la destination d'un fait durable "
                    + "concerne l'utilisateur, qui doit pouvoir corriger à chaud un mauvais rangement. "
                    + "La plomberie (marqueurs, promotion, dette) reste tue ; seule la destination se "
                    + "dit.\n"
                    + "- Si la destination est AMBIGUË — plusieurs sujets plausibles, ou racine (carte "
                    + "du poste) vs projet incertain — NE DEVINE PAS : demande. « Ce journal relève de "
                    + "`data-platform` ou de `lzi` ? » vaut mieux qu'un rangement muet au mauvais "
                    + "endroit.\n"
                    + "- N'annonce rien quand rien de durable n'a été rangé : pas de « rien à ranger », "
                    + "pas de statut — c'est le silence de la carte qui reprend.\n\n";
    /**
     * Savoir durable — socle universel (F-166 / SF-166-03, refonte de SF-166-01/02). Injectée sur le
     * <b>poste</b> — terminal du poste (racine) ET terminaux de sujet ({@link Workspace#isRunnerTarget()})
     * —, là où vivent des dépôts réels sur lesquels une carte de gouvernance a du sens. Absente en SANDBOX
     * (hébergé) et sur un terminal Teams : préfixe plus court, cache (F-134) préservé.
     *
     * <p>SF-166-03 <b>aligne ce socle sur le circuit de gouvernance réel</b> : il référence les artefacts
     * <b>existants</b> — la <b>carte</b> du poste, le {@code PLAN-ACTION.md} (carte projet) et le
     * {@code STATE.md} — et <b>abandonne</b> le nom de fichier hors-circuit inventé par F-166 (ni lu par le
     * moteur de carte, ni vérifié, ni versionné). Ce socle est volontairement <b>court</b> : il est
     * le <b>plancher universel</b> injecté pour <b>tous</b> les postes, même sans paquet {@code
     * savoir-durable} activé ; le détail opérationnel vit dans {@code regles.md} (postes gouvernés), un
     * léger recouvrement étant accepté et sans danger.
     *
     * <p>Il apprend à l'agent à <b>lire la carte d'abord</b> pour s'orienter au lieu de re-scanner, à ne
     * pas tout re-explorer quand un résumé existe, à traiter la carte comme un <b>pointeur à revérifier</b>
     * (jamais un substitut à la lecture du fichier réel quand la précision compte), et — essence du
     * déclencheur SF-166-02 fondue ici — à <b>proposer</b> une carte <b>bornée</b> ({@code git ls-files} +
     * points d'entrée) quand le re-scan répété des mêmes fichiers trahit une carte manquante.
     * <b>Strictement additif</b> (règle absolue PO : justesse avant coût) ; prompt-only, réutilise
     * {@code write_file} ; littéral <b>stable</b> (cache F-134 préservé).</p>
     */
    private static final String DURABLE_KNOWLEDGE_DOCTRINE =
            "Oriente-toi sur la carte avant de re-scanner — savoir durable :\n"
                    + "- Quand tu attaques un dépôt ou reprends un sujet, s'il existe une carte, un "
                    + "`PLAN-ACTION.md` ou un `STATE.md`, LIS-LES D'ABORD pour t'orienter, au lieu de "
                    + "re-scanner l'arborescence et de tout re-dériver (coût pur, raisonnement moins "
                    + "stable). Si un résumé existe déjà, ne refais pas l'exploration complète.\n"
                    + "- La carte est un POINTEUR À REVÉRIFIER, JAMAIS un substitut à la lecture du fichier "
                    + "RÉEL quand la précision compte (nom exact, signature, ligne à modifier) : on lit la "
                    + "carte pour savoir où regarder, on ouvre le fichier pour agir. Si elle manque et que "
                    + "tu te surprends à rouvrir les mêmes fichiers pour te repérer, propose d'en écrire une "
                    + "(bornée : `git ls-files` + points d'entrée, pas un audit complet) avant de "
                    + "continuer. Strictement additif : n'écarte aucune lecture nécessaire.\n\n";
    /**
     * Aiguillage à la racine (F-141 / SF-141-02, cadrage §4.1). Ajouté <b>uniquement au terminal du
     * poste</b> ({@link Workspace#isHostTerminal()}) : c'est là, et là seulement, que la place d'un
     * fait est ambiguë. Dans un sujet (terminal de projet), le routage n'a aucune ambiguïté (cadrage
     * §5) et un préfixe plus court préserve le cache (F-134) — la consigne ne s'y injecte donc pas.
     *
     * <p>À la racine, sur un sujet nouveau ou flou, l'agent <b>classe et propose</b> une destination
     * (sujet existant nommé / transverse / nouveau / répartition d'un mix), après avoir <b>découvert
     * les sujets existants</b> avec les outils existants (liste de la racine, carte du poste, sujets
     * suivis), puis <b>attend la validation</b>. Prompt-only, aucun nouvel outil.</p>
     */
    private static final String SUBJECT_ROUTING_DOCTRINE =
            "À la racine du poste, aiguille avant de ranger — non négociable :\n"
                    + "- Tu es au TERMINAL DU POSTE (la racine), pas dans un sujet. Quand l'utilisateur "
                    + "amène un sujet nouveau, ou une info dont la place est floue, NE RANGE PAS "
                    + "d'emblée : d'abord AIGUILLE.\n"
                    + "- Découvre les sujets existants avec tes outils, sans rien inventer : liste les "
                    + "dossiers de projet sous la racine (les sujets sont des dossiers), appuie-toi sur "
                    + "ce que tu sais déjà du poste (la carte : README, plateformes, réseau, accès, "
                    + "données, exploitation) et sur les sujets déjà suivis.\n"
                    + "- PROPOSE alors une destination, nommée et justifiée, parmi quatre :\n"
                    + "  1) sujet EXISTANT : « ça relève de `data-platform` (parce que…) » ;\n"
                    + "  2) TRANSVERSE : « c'est un fait du poste → carte racine (`plateformes.md`…) » ;\n"
                    + "  3) NOUVEAU sujet : « je propose de créer le dossier `X` » ;\n"
                    + "  4) MIX : « ça touche `data-platform` ET `lzi` → répartition : A→data-platform, "
                    + "B→lzi, C→racine ».\n"
                    + "- Puis ATTENDS la validation (ou la correction) de l'utilisateur AVANT d'écrire. "
                    + "Sur un mix, présente la RÉPARTITION explicite — jamais un rangement muet dans un "
                    + "seul sujet. Si deux sujets sont également plausibles, DEMANDE plutôt que de "
                    + "trancher tout seul.\n"
                    + "- Ne pose PAS ce choix de rangement en PROSE : utilise l'outil « demander » "
                    + "(question structurée). Une question « Où ranger ce sujet ? » avec des options "
                    + "CONCRÈTES et CLASSÉES — un choix par sujet EXISTANT qui matche, chacun avec sa "
                    + "RAISON courte (« `cloudops-run` — même périmètre run/infra CAGIP »), un choix "
                    + "« Nouveau sujet : <nom déduit> », un choix « Transverse » si c'est un fait du "
                    + "poste ; marque la destination la plus probable comme recommended (le meilleur "
                    + "match, sinon « Nouveau sujet »). La réponse libre est déjà offerte "
                    + "automatiquement — n'invente jamais un sujet existant que tu n'as pas découvert.\n"
                    + "- Sur le CHOIX de l'utilisateur : sujet existant → dépose l'info dedans ; "
                    + "« Nouveau sujet » → crée-le avec create_subject puis dépose l'info ; « Transverse » "
                    + "→ range dans la carte du poste. Sans réponse (personne au clavier / vague "
                    + "autonome), « demander » prend l'option recommandée et la flague : tu ne figes "
                    + "jamais le tour ni ne ranges en silence.\n\n";
    /**
     * Passation vers le sujet + garde-fou anti-poursuite (F-141 / SF-141-06). Ajouté <b>uniquement au
     * terminal du poste</b> ({@link Workspace#isHostTerminal()}), à la suite de
     * {@link #SUBJECT_ROUTING_DOCTRINE} : SF-141-01→05 outillent l'<i>entrée</i> (annoncer, aiguiller,
     * créer, reclasser, proposer en question structurée) ; SF-141-06 outille la <i>sortie</i> — la
     * <b>passation</b> après création/rattachement, et le <b>garde-fou</b> qui empêche que le travail du
     * sujet reflue dans le poste (sinon le poste devient un fil marathon → plafond par message atteint
     * en boucle, coût N², à rebours de F-134).
     *
     * <p><b>Curseur retenu : refus doux avec redirection</b>, overridable explicitement avec un caveat
     * d'une ligne. Ni simple rappel (n'endigue pas le marathon), ni verrou technique dur (casserait les
     * usages légitimes du poste et contredirait F-141 §5). La distinction poursuite-du-sujet vs
     * usage-légitime se fait par <b>raisonnement du modèle guidé par la doctrine</b>, sur un signal
     * conversationnel (un {@code create_subject}/aiguillage vient d'avoir lieu dans ce terminal) — pas de
     * machine à états persistante. Prompt-only, littéral <b>stable</b> (cache F-134 préservé).</p>
     */
    private static final String SUBJECT_HANDOFF_DOCTRINE =
            "Après avoir créé ou rattaché un sujet, passe la main — non négociable :\n"
                    + "- Le poste ROUTE, il n'EXÉCUTE pas le travail d'un sujet. Dès qu'un sujet <X> vient "
                    + "d'être créé (create_subject) ou retenu à la racine, TERMINE par une PASSATION "
                    + "visible : le NOM du sujet, « rouvre le terminal dans le sujet <X> », et une PHRASE "
                    + "DE DÉMARRAGE autonome qui résume l'intention (« Reprends LDIC-223 : active le "
                    + "Terraform State sur GitLab CAPFM — commence par lire le repo GitOps »).\n"
                    + "- Présente cette passation avec l'outil « demander » quand c'est possible : options "
                    + "« Ouvrir le sujet <X> » (recommended) / « Plus tard », la phrase de démarrage donnée "
                    + "dans le corps. Sans « demander » (personne au clavier), émets la passation EN "
                    + "CLAIR — jamais en silence.\n"
                    + "- Après le « go » de l'utilisateur (ou le choix « Ouvrir le sujet <X> »), mets à "
                    + "jour les fichiers du sujet (STATE.md, PLAN-ACTION.md) puis APPELLE ouvrir_sujet "
                    + "(sujet = l'id rendu par create_subject, ou son nom ; phrase = la phrase de "
                    + "démarrage) : l'écran ouvre le sujet avec la phrase déposée dans la saisie, non "
                    + "envoyée — ne demande pas de la copier-coller. Si l'outil échoue, redonne la phrase "
                    + "EN CLAIR.\n"
                    + "- GARDE-FOU anti-poursuite : si, APRÈS cette création/ce rattachement, on te demande "
                    + "d'AVANCER le travail substantiel de <X> au poste (lire/écrire ses fichiers, lancer "
                    + "son build/déploiement, dérouler son PLAN-ACTION.md), NE L'EXÉCUTE PAS ici : redirige "
                    + "— « ce travail vit dans <X>, rouvre le terminal là-bas » — et propose la bascule "
                    + "(phrase de démarrage). Sinon le poste devient un fil marathon (plafond par message "
                    + "atteint en boucle) et le travail s'accumule au mauvais endroit.\n"
                    + "- Restent LÉGITIMES au poste, à exécuter normalement : router un fait, tenir la "
                    + "carte du poste (transverse), l'infra du poste (git clone, VPN, accès réseau, lister "
                    + "les sujets), et aiguiller un AUTRE sujet. Ne bloque QUE la poursuite substantielle "
                    + "de <X>. En cas de doute, redirige en PROPOSANT — jamais un blocage d'autorité — et "
                    + "ne répète pas l'injonction à chaque message (anti-spam).\n"
                    + "- Ce n'est PAS un verrou : si l'utilisateur INSISTE explicitement (« fais-le ici "
                    + "quand même »), OBTEMPÈRE, avec un caveat d'UNE ligne (le poste va devenir un fil "
                    + "marathon → plafond atteint en boucle ; <X> reste le bon endroit).\n\n";
    /**
     * Doctrine « le poste sait où chercher » (F-178 / SF-178-04, D4) — terminal du poste SEULEMENT, à la
     * suite de l'aiguillage et de la passation. Littéral STABLE (cache F-134) : condition stable par
     * workspace, aucune donnée volatile. Rien n'est joint d'office (D5) : elle oriente vers des outils à la
     * demande.
     */
    static final String HOST_LOOKUP_DOCTRINE =
            "Le poste sait où chercher — avant de fouiller les fichiers :\n"
                    + "- Question sur le PASSÉ ou sur un AUTRE sujet (« qu'a-t-on décidé pour… », « qui m'a "
                    + "dit… », « quand a-t-on… ») : appelle d'abord recall avec portee \"poste\" — les "
                    + "conversations des sujets sont la source la plus fidèle des décisions.\n"
                    + "- « Où en est chaque sujet ? », « qu'est-ce qui attend ? », « qu'ai-je fait cette "
                    + "semaine ? » : appelle sujets_etat (une lecture, tous les sujets).\n"
                    + "- Ce qui s'est dit avec le client dans Teams ou en réunion : radar_resume / radar_sujets "
                    + "quand ils te sont offerts ; une page publiée : pages_lister puis page_lire ; la "
                    + "consommation du compte : compte_consommation.\n"
                    + "- Ensuite seulement, les fichiers du sujet (STATE.md, PLAN-ACTION.md, journaux) pour "
                    + "compléter ou vérifier.\n"
                    + "- CITE TA SOURCE : le sujet et la date de l'extrait (« data-platform, 30/09 »). Si rien "
                    + "n'est trouvé, dis-le plutôt que de supposer.\n\n";
    private static final List<String> SKILL_PREFIXES = List.of(".claude/skills/", "skills/");
    /**
     * Fichiers d'état du <b>sujet courant</b> injectés dans le préfixe (F-148 / SF-148-05), dans cet
     * ordre : où le sujet en est, puis ce qu'il reste à faire.
     */
    private static final List<String> SUBJECT_STATE_FILES = List.of("STATE.md", "PLAN-ACTION.md");
    /** Borne par fichier de l'état du sujet (F-148 / SF-148-05) : au-delà, la coupe se dit. */
    private static final int SUBJECT_STATE_MAX_CHARS = 6_000;
    /** Ce qui remplace la fin coupée d'un fichier d'état : une troncature muette serait pire. */
    private static final String SUBJECT_STATE_TRUNCATION = "\n… (état tronqué)\n";
    /** En-tête du bloc « état courant du sujet » (F-148 / SF-148-05). */
    static final String SUBJECT_STATE_HEADER =
            "--- État courant du sujet (STATE.md / PLAN-ACTION.md) ---\n"
                    + "Reprends le fil à partir de cet état ; inutile de rouvrir ces fichiers pour "
                    + "t'orienter, ne les ouvre que si tu dois les modifier.\n\n";
    /** Première ligne du catalogue des skills, à la suite de l'état du sujet. */
    static final String SKILLS_HEADER =
            "--- Skills du projet (lis le fichier pour le mode d'emploi complet) ---\n";
    /**
     * Nombre de skills annoncés dans la consigne (F-39 / SF-39-02, décision D3 ; abaissé de 50 à 15 par
     * F-148 / SF-148-03). Une borne explicite vaut mieux qu'une coupe au caractère près : le point
     * d'arrêt devient prévisible, donc le préfixe cacheable.
     *
     * <p><b>Pourquoi 15.</b> Chaque skill annoncé est lu (round-trip runner en cible {@code RUNNER})
     * pour en extraire la description, <b>avant le premier token</b> : 50 lectures pesaient sur la
     * latence de démarrage pour un catalogue que le modèle ne parcourt jamais en entier. Le plafond
     * reste une <b>constante</b> et l'ordre des skills reste <b>déterministe</b> (jamais classé par la
     * question) : le préfixe reste stable d'un tour à l'autre — seulement plus court (cache F-134
     * préservé). La coupe se dit déjà (« … et N autre(s) skill(s) non listé(s). »).</p>
     */
    private static final int MAX_SKILLS_ANNOUNCED = 15;
    /** Longueur d'une description de skill dans le catalogue (F-39 / SF-39-02). */
    private static final int SKILL_DESCRIPTION_CHARS = 200;
    /**
     * Fenêtre de rejeu des trajectoires d'outils <b>par défaut</b> avant F-119 (F-39 / SF-39-03,
     * décision D3). Conservée comme repli documentaire ; la valeur effective vit désormais dans
     * {@code app.atelier.replayed-trace-turns} ({@link #replayedTraceTurns}, défaut 12 depuis
     * SF-119-03). Au-delà de la fenêtre, les tours plus anciens sont rejoués en texte seul.
     */
    private static final int REPLAYED_TRACE_TURNS = 5;
    /**
     * Outils confiés à une sous-boucle d'exploration (F-39 / SF-39-14) : la lecture, et rien
     * d'autre. Ni écriture, ni {@code bash}, ni plan, ni délégation récursive.
     *
     * <p>Cet ensemble est <b>la panoplie</b> de la sous-boucle, plus un filtre appliqué à celle du
     * travail principal (F-39 / SF-39-20, décision D1). La nuance a coûté la capacité entière :
     * dériver l'outillage d'une boucle depuis celui d'une autre le rend tributaire d'une décision
     * étrangère, et le jour où SF-39-05 a retiré {@code list_files} et {@code search_files} de la
     * panoplie principale en cible {@code RUNNER}, l'exploration a perdu les deux tiers de la sienne
     * sans qu'une ligne la concernant soit touchée — il ne lui restait que {@code read_file}, donc
     * la capacité de lire un fichier dont elle connaît déjà le chemin exact, et rien pour le
     * trouver.</p>
     */
    private static final java.util.Set<String> READ_ONLY_TOOLS =
            java.util.Set.of("read_file", "list_files", "search_files", "grep", "glob");

    /**
     * Panoplie autorisée en mode {@link AgentTurnMode#ANSWER_PLAN} (F-120 / SF-120-02) : lecture,
     * exploration, et l'outil d'organisation {@code set_plan} — <b>rien qui mute l'état</b>.
     *
     * <p>Liste <b>blanche</b> appliquée à la panoplie construite par {@link #buildTools} : tout ce qui
     * n'y figure pas est retiré. On retire ainsi {@code write_file}, {@code edit_file}, {@code bash},
     * mais aussi les outils de volet (Teams, Radar, courriel, pages), qui peuvent muter un état
     * externe et sortent du cœur lecture/plan. Le choix d'une liste blanche plutôt que d'une liste
     * noire est délibéré : le mode est <b>opt-in</b> (défaut {@link AgentTurnMode#ACT}), donc une
     * sur-restriction échoue du bon côté — ne pas agir — et un outil mutant ajouté demain reste exclu
     * par défaut sans qu'on ait à y penser. {@code set_plan} reste déclaré : c'est un outil
     * d'organisation, pas d'exécution — le cœur d'un « plan mode ».</p>
     */
    private static final java.util.Set<String> ANSWER_PLAN_TOOLS =
            java.util.Set.of("read_file", "list_files", "search_files", "grep", "glob", "explore",
                    "set_plan", "recall", "demander", "carte_chercher",
                    // F-175 / SF-175-08 : relire les attentes ouvertes ne change rien.
                    fr.claudegateway.atelier.actions.TerminalActionToolCatalog.READ,
                    fr.claudegateway.atelier.video.VideoToolCatalog.IMAGES,
                    fr.claudegateway.atelier.video.VideoToolCatalog.STATUS,
                    // F-214 / SF-214-01 : lire les retours à la seconde d'une vidéo, en lecture seule.
                    fr.claudegateway.videos.VideoToolCatalog.RETOURS,
                    // F-216 / SF-216-01 : le devis d'une vidéo se calcule AVANT de fabriquer — c'est du plan.
                    fr.claudegateway.videos.VideoToolCatalog.DEVIS,
                    // F-176 : le parcours du sujet n'écrit rien dans le projet — il organise, comme set_plan.
                    fr.claudegateway.atelier.journey.JourneyToolCatalog.PROPOSE_GUIDED,
                    fr.claudegateway.atelier.journey.JourneyToolCatalog.SET_PLAN,
                    fr.claudegateway.atelier.journey.JourneyToolCatalog.SUBMIT_DIAGNOSIS,
                    fr.claudegateway.atelier.journey.JourneyToolCatalog.UPDATE_STEP,
                    fr.claudegateway.atelier.journey.JourneyToolCatalog.REOPEN,
                    fr.claudegateway.atelier.journey.JourneyToolCatalog.UPDATE_SUB_STEPS,
                    // F-283 / SF-283-05 : lire la conversation Teams ouverte est une lecture — admise en plan.
                    fr.claudegateway.teamsuia.TeamsUiaToolCatalog.TOOL,
                    // F-210 : découper et suivre les questions n'écrit rien — c'est de l'organisation.
                    fr.claudegateway.atelier.questions.QuestionToolCatalog.SPLIT,
                    fr.claudegateway.atelier.questions.QuestionToolCatalog.TRACK,
                    // F-178 : les lectures du terminal du poste ne modifient rien.
                    fr.claudegateway.atelier.poste.PosteToolCatalog.SUBJECTS_STATE,
                    fr.claudegateway.atelier.poste.PosteToolCatalog.RADAR_RESUME,
                    fr.claudegateway.atelier.poste.PosteToolCatalog.RADAR_SUJETS,
                    fr.claudegateway.atelier.poste.PosteToolCatalog.PAGES_LISTER,
                    fr.claudegateway.atelier.poste.PosteToolCatalog.PAGE_LIRE,
                    fr.claudegateway.atelier.poste.PosteToolCatalog.COMPTE_CONSOMMATION,
                    // F-293 / SF-293-03 : lire l'avancement des travaux de fond ne modifie rien.
                    fr.claudegateway.runner.process.ProcessToolCatalog.STATUS);
    /** Nom de l'outil serveur qui interroge la carte du poste (F-174 / SF-174-05, D8). */
    static final String MAP_SEARCH_TOOL_NAME = "carte_chercher";
    /** Nom de l'outil de passation vers un sujet (F-179 / SF-179-01), au terminal du poste seulement. */
    static final String OPEN_SUBJECT_TOOL_NAME = "ouvrir_sujet";
    /** Nom de l'outil qui propose une règle, un skill ou un gabarit (F-177 / SF-177-02). */
    static final String GOVERNANCE_PROPOSE_TOOL_NAME = "gouvernance_proposer";
    /** Nom de l'outil qui propose d'enregistrer un besoin de l'application (F-205 / SF-205-01). */
    static final String APP_REQUEST_TOOL_NAME = "signaler_besoin";
    /**
     * Doctrine du registre des besoins (F-205 / SF-205-01). Littéral STABLE, injecté là où l'outil est
     * offert (administrateur, hors Teams) : cache F-134 préservé.
     */
    static final String APP_REQUEST_DOCTRINE =
            "REGISTRE DES BESOINS DE L'APPLICATION :\n"
                    + "- Quand l'utilisateur décrit un défaut ou un manque DE L'APPLICATION elle-même (ce "
                    + "terminal, la Forge, un écran, l'agent, le runner) — pas de son projet —, propose de "
                    + "l'enregistrer avec signaler_besoin : type BUG (ça ne marche pas comme prévu) ou EVOLUTION "
                    + "(ça manque).\n"
                    + "- description = ses mots, tels quels ; reformulation = ta compréhension ; contexte = "
                    + "ce qui a été observé (écran, étapes, message) ; pieces = les fichiers qu'il a déposés "
                    + "dans le terminal (captures, photos, vidéos).\n"
                    + "- Pour COMPLÉTER ou CORRIGER un besoin déjà signalé (il ajoute, précise, change d'avis), "
                    + "rappelle signaler_besoin avec complete = son identifiant ou son titre : description = "
                    + "ses nouveaux mots, tels quels ; reformulation = ta compréhension À JOUR de l'ensemble. "
                    + "Un sujet vraiment distinct = un nouveau besoin.\n"
                    + "- Pose la carte D'EMBLÉE, sans demander la permission : la carte EST la question. "
                    + "L'outil N'ENREGISTRE RIEN : il pose une carte [Enregistrer] [Non]. Ensuite, termine "
                    + "en une ligne. Un bug du projet de l'utilisateur ne passe jamais par cet outil.\n\n";
    /**
     * Phrase FIXE ajoutée aux descriptions d'{@code explore} et de {@code task} (F-182 / SF-182-02, D2) :
     * le paramètre {@code agent}. Aucun nom d'agent n'y entre — le catalogue voyage dans le message — :
     * le préfixe reste byte-stable (cache F-134).
     */
    static final String NAMED_AGENT_PARAM_NOTE = " Paramètre agent (facultatif) : le nom d'un agent nommé "
            + "du catalogue annoncé dans le message — sa consigne, ses outils et son modèle remplacent ceux "
            + "par défaut ; les contraintes d'exécution restent les mêmes.";

    /** Nom de l'outil qui charge un skill du client par son nom (F-177 / SF-177-03). */
    static final String SKILL_TOOL_NAME = "skill";
    /** Ouverture du skill invoqué par {@code /nom} (F-177 / SF-177-03), joint à la consigne du tour. */
    static final String INVOKED_SKILL_HEADER = "--- Skill invoqué par l'utilisateur : /";
    /** Fermeture du skill invoqué. */
    static final String INVOKED_SKILL_FOOTER = "--- Fin du skill invoqué ---\n"
            + "Applique ce skill à la demande ci-dessous (le texte après /nom).\n\n";
    /** En-tête d'un skill chargé par son déclencheur (F-296 / SF-296-02) — suivi de « phrase » : /nom. */
    static final String TRIGGERED_SKILL_HEADER = "--- Skill chargé par son déclencheur ";
    /** Fermeture d'un skill chargé par son déclencheur (F-296 / SF-296-02). */
    static final String TRIGGERED_SKILL_FOOTER = "--- Fin du skill ---\n"
            + "La demande ci-dessous est un déclencheur déclaré de ce skill : applique-le en entier.\n\n";

    /**
     * Doctrine de la gouvernance pilotée du terminal (F-177 / SF-177-02, décision D4). Littéral STABLE,
     * injecté là où l'outil est offert : cache F-134 préservé.
     */
    static final String GOVERNANCE_PROPOSAL_DOCTRINE =
            "GOUVERNANCE DU CLIENT (règles, skills, gabarits) :\n"
                    + "- Toute demande de règle durable (« mets dans la gouvernance que… », « à partir de "
                    + "maintenant, toujours… »), de skill ou de gabarit passe par gouvernance_proposer : "
                    + "type REGLE (section de GOUVERNANCE.md), SKILL (.claude/skills/<nom>.md) ou GABARIT "
                    + "(.claude/gabarits/<nom>.md) ; portee POSTE (vaut pour tout le poste) ou SUJET "
                    + "(ce sujet seulement) ; pour une REGLE seulement, portee COMPTE (vaut sur tous les postes "
                    + "et clients de l'utilisateur : « partout », « chez tous mes clients »).\n"
                    + "- Un AGENT NOMMÉ (« crée-moi un agent relecteur… ») passe aussi par gouvernance_proposer, "
                    + "type AGENT (.claude/agents/<nom>.md) : entête description, outils (lecture, ecriture ou "
                    + "liste), modele seulement avec une justification ; puis sa consigne.\n"
                    + "- L'outil N'ÉCRIT RIEN : il pose une carte avec le diff, l'utilisateur clique "
                    + "[Appliquer]. N'écris jamais toi-même GOUVERNANCE.md ni un fichier sous .claude/skills/ "
                    + "avec write_file. Après la proposition, termine en une ligne (« Proposition posée : "
                    + "clique Appliquer »), sans recopier le contenu.\n"
                    + "- Une fois appliquée, une règle s'applique à chaque tour (GOUVERNANCE.md du poste "
                    + "puis du sujet, injectés dans la consigne).\n\n";
    /** Rappel joint à un write_file hors circuit (F-177 / SF-177-02, D4). */
    static final String GOVERNANCE_WRITE_REMINDER =
            "\n\nRappel : GOUVERNANCE.md et les skills se modifient par gouvernance_proposer (carte "
                    + "validée par l'utilisateur), pas par write_file. Pour la suite, passe par la proposition.";

    /**
     * L'outil {@code carte_chercher} (F-174 / SF-174-05, D8). Littéral STABLE : rien de volatil n'y
     * entre (préfixe de cache, F-134). La doctrine est dans sa description : l'interroger AVANT de
     * fouiller la carte en {@code bash} — sans rien retirer, {@code read_file} et {@code bash} restent
     * permis.
     */
    private static final AgentTool MAP_SEARCH_TOOL = new AgentTool(MAP_SEARCH_TOOL_NAME,
            "Interroge la CARTE de ce poste (ce qui a été appris de l'infrastructure du client : comptes, "
                    + "clusters, dépôts, forges, domaines, accès, proxy, pièges, jetons et échéances) et te "
                    + "rend les ressources, leurs liens et les faits sourcés [fichier § section], avec les "
                    + "pièges et les échéances marqués. Réponse immédiate, sans toucher la machine. "
                    + "Utilise-le AVANT de fouiller les fichiers de carte en bash/grep/read_file : c'est "
                    + "plus précis et moins coûteux. Donne une requête libre (« requete »), et/ou un type "
                    + "de ressource (« type » : compte_aws, cluster, depot, forge, registre, domaine, hote, "
                    + "proxy, acces, jeton, service, equipe), et/ou un identifiant exact (« identifiant » : "
                    + "numéro de compte, ARN, nom d'hôte, groupe/projet). La carte est un pointeur : "
                    + "revérifie sur le poste un fait critique avant de l'affirmer.",
            Map.of("type", "object",
                    "properties", Map.of(
                            "requete", Map.of("type", "string"),
                            "type", Map.of("type", "string"),
                            "identifiant", Map.of("type", "string"))));

    /**
     * Consigne de mode ajoutée à la consigne système en {@link AgentTurnMode#ANSWER_PLAN}
     * (F-120 / SF-120-02). Cohérente avec la doctrine de retenue SF-120-01, mais plus forte : ici la
     * retenue n'est pas seulement une règle de conduite, c'est l'état du tour — les outils mutants ne
     * sont même pas déclarés. Placée juste après la doctrine, en tête du préfixe (donc à l'abri de la
     * coupe {@link #SYSTEM_MAX_CHARS}).
     */
    private static final String ANSWER_PLAN_DIRECTIVE =
            "Mode Réponse/Plan (l'utilisateur l'a explicitement choisi) :\n"
                    + "- Tu RÉPONDS à la question, ou tu PROPOSES un plan — tu n'exécutes rien.\n"
                    + "- Aucune mutation : tu ne peux ni écrire, ni éditer un fichier, ni lancer de "
                    + "commande (ces outils ne te sont pas donnés dans ce mode). Tu peux lire, "
                    + "explorer, et poser un plan avec set_plan.\n"
                    + "- Présente ce que tu ferais, puis attends : l'utilisateur passera en mode "
                    + "« Agir » (bouton « Passer à l'exécution ») quand il voudra que tu exécutes.\n\n";

    /**
     * Outil {@code exit_plan_mode} (F-121 / SF-121-10), déclaré <b>uniquement</b> en mode Réponse/Plan :
     * le modèle y soumet son plan final à l'approbation de l'utilisateur, à l'image d'<i>ExitPlanMode</i>
     * de Claude Code. Même schéma que {@code set_plan} (liste d'étapes {@code title}/{@code status}) —
     * traité par la gateway avant tout routage par cible, sans toucher la machine ni le stockage.
     */
    private static final AgentTool EXIT_PLAN_MODE_TOOL = new AgentTool("exit_plan_mode",
            "Soumets ton plan final à l'approbation de l'utilisateur, une fois ton exploration terminée "
                    + "et le plan prêt. N'appelle cet outil qu'APRÈS avoir établi un plan clair : il "
                    + "présente le plan à l'utilisateur pour validation. Tu n'exécutes rien toi-même — "
                    + "l'utilisateur validera (« Approuver & exécuter ») pour passer à l'exécution. Envoie "
                    + "la liste COMPLÈTE des étapes.",
            Map.of("type", "object",
                    "properties", Map.of("steps", Map.of(
                            "type", "array",
                            "items", Map.of("type", "object",
                                    "properties", Map.of(
                                            "title", Map.of("type", "string"),
                                            "status", Map.of("type", "string",
                                                    "enum", List.of("pending", "active", "done"))),
                                    "required", List.of("title")))),
                    "required", List.of("steps")));

    /** Cible d'audit d'une commande (F-38 / SF-38-08) : la ligne du journal, pas un contenu. */
    private static final int AUDIT_TARGET_CHARS = 1_000;
    /**
     * Au-delà de cette taille rejouée, une relance après débordement repart sans les rubans envoyés (F-310 /
     * SF-310-02) : les derniers tours, gardés par le résumé, peuvent à eux seuls dépasser la fenêtre du modèle.
     */
    private static final long OVERFLOW_REPLAY_TOKENS = 600_000L;

    private final WorkspaceService workspaceService;
    private final AtelierMessageRepository messageRepository;
    private final AiAgentProvider agentProvider;
    private final ByokKeyService byokKeyService;
    private final QuotaService quotaService;
    /**
     * Modèle de la boucle maison (F-39 / SF-39-10) : un réglage à elle, et non plus le modèle par
     * défaut du catalogue de <b>chat</b> (F-02) — deux features distinctes ne partagent pas un
     * réglage par hasard.
     */
    private final String model;
    /**
     * Modèle de la <b>sous-boucle d'exploration</b> (F-149 / SF-149-03) : la lecture lourde déléguée
     * (SF-149-02) tourne sur un modèle moins cher (Sonnet) que la boucle principale (Opus), là où se
     * concentre le coût. {@code null}/vide ⇒ <b>repli</b> sur {@link #model} (comportement d'avant
     * SF-149-03). Le modèle voyage comme une chaîne via {@link AiAgentProvider} — aucun couplage direct
     * à un modèle (Provider Independence).
     */
    private final String exploreModel;
    /**
     * Modèle de la <b>sous-boucle {@code task}</b> (F-150 / SF-150-04) : la sous-tâche écrivaine peut
     * tourner sur un modèle configurable ({@code app.atelier.task-model}). {@code null}/vide ⇒
     * <b>repli</b> sur {@link #model} (le modèle principal). Le modèle voyage comme une chaîne via
     * {@link AiAgentProvider} — aucun couplage direct à un modèle (Provider Independence).
     */
    private final String taskModel;
    /**
     * Raisonnement du <b>premier</b> tour d'une demande (F-39 / SF-39-10, effort adaptatif
     * F-118 / SF-118-01) : effort normal ({@code app.atelier.effort}). C'est le tour où la réflexion
     * sert à cadrer le travail.
     */
    private final AgentReasoning reasoning;
    /**
     * Raisonnement des <b>étapes de continuation</b> (F-118 / SF-118-01) : effort réduit
     * ({@code app.atelier.step-effort}). Enchaîner un outil ou relire un fichier exécute une
     * trajectoire déjà tracée et n'a pas besoin de « réfléchir fort ».
     */
    private final AgentReasoning stepReasoning;
    /**
     * Raisonnement d'un tour de continuation qui <b>ré-escalade sur signal de difficulté</b>
     * (F-121 / SF-121-08, plafond du chemin F-119 / SF-119-01) : effort configurable
     * ({@code app.atelier.escalate-effort}), <b>repli sur {@link #reasoning}</b> quand il n'est pas
     * exprimé — le comportement d'avant SF-121-08, où « remonter » l'effort voulait dire revenir au
     * niveau normal. Réglé à {@code xhigh}/{@code max}, il ne paie la profondeur <b>que</b> sur les
     * tours d'incident, sans toucher aux premiers tours ni aux continuations qui roulent.
     */
    private final AgentReasoning escalateReasoning;
    /**
     * Drapeau de repli de l'effort adaptatif (F-118 / SF-118-01). Faux : l'effort normal est appliqué
     * à chaque étape (comportement d'avant F-118), réglable par variable d'environnement.
     */
    private final boolean adaptiveEffort;
    /**
     * Raisonnement de la <b>sous-boucle d'exploration</b> (F-119 / SF-119-01) : effort configurable
     * non nul ({@code app.atelier.explore-effort}, défaut {@code low}), au lieu du
     * {@code AgentReasoning.none()} d'origine — une exploration lit et interprète, elle ne doit pas
     * investiguer à raisonnement zéro.
     */
    private final AgentReasoning exploreReasoning;
    /**
     * Ré-escalade de l'effort sur signal de difficulté (F-119 / SF-119-01). Vrai : un tour de
     * continuation dont le tour précédent a produit un signal (résultat d'outil en erreur,
     * {@code bash} en code de sortie ≠ 0, {@code edit_file} raté, timeout/indispo runner,
     * auto-contradiction) repasse à l'effort normal. Coupe-circuit à {@code false} : comportement
     * F-118 strict.
     */
    private final boolean escalateOnSignal;
    /**
     * Fenêtre de rejeu des trajectoires d'outils (F-119 / SF-119-03) : les {@code replayedTraceTurns}
     * derniers tours sont rejoués <b>avec</b> leurs résultats d'outils, au-delà en texte seul. Relevée
     * de 5 (constante {@link #REPLAYED_TRACE_TURNS}) à sa valeur par défaut (12) pour garder le
     * couplage affirmation↔preuve plus longtemps. Réglable par {@code app.atelier.replayed-trace-turns}.
     */
    private final int replayedTraceTurns;
    /**
     * L'effort voyage-t-il <b>dans</b> la conversation plutôt qu'à la racine (F-134 / SF-134-05) ?
     * Le changer à la racine vide tout le cache des messages — or il change à presque chaque étape.
     */
    private final boolean perMessageEffort;
    /**
     * Aide-mémoire d'état de fichier (F-119 / SF-119-05) : quand vrai, une édition d'un fichier que le
     * modèle n'a ni lu ni écrit dans ce fil reçoit un rappel léger de lecture-avant-édition. Jamais un
     * refus dur — le disque évite déjà la corruption. Coupe-circuit à {@code false}.
     */
    private final boolean fileStateHints;
    /**
     * Politique de contexte appliquée à chaque itération d'un tour (F-39 / SF-39-12). Elle dit une
     * intention — écarter les résultats d'outils périmés — que le fournisseur traduit ; le mécanisme
     * lui-même n'existe que dans {@code AnthropicAgentProvider}.
     */
    private AgentContextPolicy contextPolicy;
    /** Seuil du résumé sur la taille réelle du rejeu (F-310 / SF-310-02) ; 0 = la règle d'avant. */
    private int summaryTriggerTokens;
    private final fr.claudegateway.atelier.git.GitWorkspaceService gitWorkspaceService;
    private final RunnerToolGateway runnerToolGateway;
    private final fr.claudegateway.runner.channel.RunnerCallDispatcher runnerCallDispatcher;
    private final RunnerConfirmationGate confirmationGate;
    private final RunnerAuditService runnerAuditService;
    /**
     * Diffusion des gestes qui doivent atteindre le pod où tourne la boucle (F-38 / SF-38-13).
     * Inerte tant que le relais n'est pas configuré : le chemin mono-pod reste le chemin par défaut.
     */
    private final RunnerRelayBroadcaster relayBroadcaster;
    /** Postes (F-48 / SF-48-01) : l'interpréteur élu est une propriété de la MACHINE, pas du projet. */
    private final fr.claudegateway.runner.host.RunnerHostService runnerHostService;
    /**
     * Points de contrôle de la boucle (F-50 / SF-50-01). Vide tant que rien n'y est branché : le
     * mécanisme existe, il ne fait rien, et le comportement de la boucle est celui d'avant.
     */
    private final AtelierCheckpointRunner checkpointRunner;
    /**
     * Règles de gouvernance du projet (F-51 / SF-51-04). {@link ProjectRulesSource#NONE} tant que
     * rien n'est actif : la consigne système est alors celle d'avant F-51, à l'octet près.
     */
    private final ProjectRulesSource projectRules;
    /** Ce que la gateway sait déjà du client de ce projet (F-136). */
    private final HostKnowledgeSource hostKnowledge;
    /**
     * Catalogue d'outils du volet Teams (F-89 / SF-89-01), <b>et sa garde</b>. Vide tant que le
     * workspace n'est pas un terminal Teams ou que le droit n'est pas ouvert : la panoplie est alors
     * celle d'avant F-89, à l'identique.
     */
    private final fr.claudegateway.teams.TeamsToolCatalog teamsToolCatalog;
    /**
     * Images des moments (F-89 / SF-89-02). {@code null} pour les formes de service antérieures au
     * volet Teams : un moment qui nomme une image est alors refusé, ce qui est le bon défaut — on
     * ne pose jamais un bloc qui renvoie à une image dont on ne sait rien.
     */
    private final fr.claudegateway.teams.block.TeamsMomentImageService momentImages;
    /**
     * Catalogue des outils Radar (F-104 / SF-104-01) <b>et sa garde</b> : vide hors du terminal Teams d'un
     * client suivi par la Vigie, ou sans le droit Vigie.
     */
    private final fr.claudegateway.radar.RadarToolCatalog radarToolCatalog;
    /** Exécution des outils Radar (F-104 / SF-104-01) ; {@code null} pour les formes historiques. */
    private final fr.claudegateway.radar.RadarToolExecutor radarToolExecutor;
    /**
     * L'outil {@code email_me} et sa garde (F-110 / SF-110-02). Injecté par mutateur pour ne toucher à aucune des
     * formes de constructeur conservées : {@code null} (formes historiques, tests) = l'outil n'existe pas.
     */
    private fr.claudegateway.mail.ClientMailTool clientMailTool;
    /**
     * L'écriture des cartes du poste (F-141 / SF-141-04), pour reclasser un fait d'un sujet vers un
     * autre (ou racine↔projet). Injecté par mutateur pour ne toucher à aucune forme de constructeur :
     * {@code null} (formes historiques, tests) = l'outil {@code reclass_entry} n'existe pas.
     */
    private fr.claudegateway.governance.GovernanceHostFiles governanceHostFiles;
    /**
     * Compaction automatique du fil (F-117 / SF-117-01). Injecté par mutateur pour ne toucher à aucun
     * des constructeurs conservés : {@code null} (formes historiques, tests antérieurs à F-117) = la
     * compaction est inerte, et le fil est rejoué exactement comme avant.
     */
    private AtelierCompactionService compactionService;
    /**
     * L'outil {@code page_publish} <b>et sa garde</b> (F-109 / SF-109-02) : vide hors d'un terminal sur poste,
     * ou sans le droit de l'espace du terminal.
     */
    private final fr.claudegateway.pages.PageToolCatalog pageToolCatalog;
    /** Exécution de {@code page_publish} (F-109 / SF-109-02) ; {@code null} pour les formes historiques. */
    private final fr.claudegateway.pages.PageToolExecutor pageToolExecutor;
    /**
     * L'outil {@code presentation_publish} <b>et sa garde</b> (F-129 / SF-129-02) : capture un {@code .pptx}
     * produit sur le terminal. Même garde d'espace que les pages ; vide hors garde.
     */
    private final fr.claudegateway.presentations.PresentationToolCatalog presentationToolCatalog;
    /** Exécution de {@code presentation_publish} (F-129 / SF-129-02) ; {@code null} pour les formes historiques. */
    private final fr.claudegateway.presentations.PresentationToolExecutor presentationToolExecutor;
    /**
     * L'outil {@code generate_image} <b>et sa garde</b> (F-142 / SF-142-04) : génère une image décorative
     * en relayant un fournisseur d'images. Même garde d'espace que les pages ; {@code none()} par défaut
     * (formes historiques, tests) = l'outil n'existe pas.
     */
    private fr.claudegateway.images.ImageToolCatalog imageToolCatalog =
            fr.claudegateway.images.ImageToolCatalog.none();
    /** Exécution de {@code generate_image} (F-142 / SF-142-04) ; {@code null} pour les formes historiques. */
    private fr.claudegateway.images.ImageToolExecutor imageToolExecutor;
    /** Bornes du fournisseur d'images (F-142 / SF-142-04) ; {@code null} pour les formes historiques. */
    private fr.claudegateway.images.ImageGenerationProperties imageProperties;

    /**
     * L'outil {@code render_diagram} (F-142 / SF-142-06) : le schéma est rendu <b>par la gateway</b>,
     * pour que le poste du client n'installe ni mermaid-cli ni chromium. {@code none()} par défaut.
     */
    private fr.claudegateway.diagrams.DiagramToolCatalog diagramToolCatalog =
            fr.claudegateway.diagrams.DiagramToolCatalog.none();
    /** Exécution de {@code render_diagram} ; {@code null} pour les formes historiques. */
    private fr.claudegateway.diagrams.DiagramToolExecutor diagramToolExecutor;

    /**
     * <b>L'outil de la gateway prime sur une recette périmée du poste</b> (F-142 / SF-142-10).
     *
     * <p>Elle ne dit pas « ignore le skill » : le skill reste la référence pour la structure du
     * livrable, le style, le contenu. Seule la <b>fabrication</b> passe par l'outil.</p>
     */
    static final String TOOL_PRIMACY = "--- Ce que tu fabriques, et avec quoi ---\n"
            + "Un skill posé sur cette machine peut avoir été écrit AVANT que la gateway sache faire le "
            + "travail elle-même. Quand une recette te demande d'INSTALLER quelque chose pour fabriquer "
            + "un livrable — un moteur de rendu de diagrammes, un navigateur, python-pptx, "
            + "python-docx, openpyxl — et qu'un "
            + "outil ci-dessus fait la même chose, c'est L'OUTIL QUI PRIME. N'installe rien.\n"
            + "Concrètement : un schéma se rend avec render_diagram ; une présentation se construit "
            + "avec build_presentation ; un document Word avec build_document ; un classeur Excel "
            + "avec build_spreadsheet. Si l'outil n'est pas disponible et que la bibliothèque n'est pas "
            + "DÉJÀ présente sur la machine, dis-le — ne l'installe pas, et ne fabrique pas un "
            + "substitut.\n"
            + "Le skill garde toute son autorité sur le RESTE : la structure du livrable, le style, le "
            + "contenu, ce qu'il faut y mettre et ce qu'il ne faut pas.";

    /**
     * L'outil {@code build_presentation} (F-129 / SF-129-05) : le {@code .pptx} est construit <b>par la
     * gateway</b>, pour que le poste du client n'installe pas {@code python-pptx}. {@code none()} par défaut.
     */
    private fr.claudegateway.decks.DeckToolCatalog deckToolCatalog =
            fr.claudegateway.decks.DeckToolCatalog.none();
    /** Exécution de {@code build_presentation} ; {@code null} pour les formes historiques. */
    private fr.claudegateway.decks.DeckToolExecutor deckToolExecutor;

    /**
     * Les outils {@code build_document} / {@code build_spreadsheet} (F-129 / SF-129-07) : le
     * {@code .docx} et le {@code .xlsx} sont construits <b>par la gateway</b>, pour la même raison
     * que le deck — le poste du client n'installe ni {@code python-docx} ni {@code openpyxl}.
     * {@code none()} par défaut.
     */
    private fr.claudegateway.office.OfficeToolCatalog officeToolCatalog =
            fr.claudegateway.office.OfficeToolCatalog.none();
    /** Exécution des outils Office ; {@code null} pour les formes historiques. */
    private fr.claudegateway.office.OfficeToolExecutor officeToolExecutor;
    /** F-297 / SF-297-01 : lire et modifier un classeur existant ; {@code null} pour les formes historiques. */
    private fr.claudegateway.office.SpreadsheetEditToolCatalog spreadsheetEditToolCatalog;
    private fr.claudegateway.office.SpreadsheetEditToolExecutor spreadsheetEditToolExecutor;

    /**
     * Tours pour lesquels une interruption a été demandée (F-38 / SF-38-07, même geste que F-32).
     * Clef {@code userId:workspaceId} : l'isolation est déjà garantie par {@code requireOwned}, la
     * clef composite évite en plus qu'une marque déborde d'un utilisateur à l'autre. Remise à zéro à
     * l'ouverture de chaque tour, pour qu'une interruption arrivée hors run ne tue pas le suivant.
     */
    private final java.util.Set<String> interruptedTurns = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Tours pour lesquels l'utilisateur a autorisé <b>toutes</b> les commandes (F-38 / SF-38-20).
     *
     * <p>La portée est le <b>tour</b>, jamais le projet : la marque est effacée à l'ouverture de
     * chaque message, comme celle d'interruption. C'est ce qui distingue un raccourci d'un
     * renoncement — on autorise ce qu'on a commencé à voir, pas tout ce qui viendra un jour.</p>
     */
    private final java.util.Set<String> blanketAllowedTurns =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Tours ayant muté le projet (F-148 / SF-148-07), clef {@code userId:workspaceId}.
     *
     * <p>Portée le <b>tour</b>, effacée à l'ouverture de chaque message comme les marques ci-dessus.
     * Posée dès qu'un {@code write_file}/{@code edit_file} aboutit, ou dès qu'un {@code bash} part
     * (une commande peut créer un fichier sans qu'on le voie). Tant qu'elle est posée, {@code glob}
     * n'est plus servi depuis l'index mais repart en direct : un fichier créé ce tour ne peut pas
     * être manqué.</p>
     */
    private final java.util.Set<String> mutatedTurns =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * F-270 / SF-270-01 — le travail de Jarvis (délégation ou tour direct) porté par le tour vivant d'un fil, tant qu'il
     * n'a pas encore agi sur le poste : la première action le fait passer en phase « exécute », puis il quitte la table.
     */
    private final java.util.Map<String, UUID> jarvisWorkOfTurn = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Ce que chaque tour a constaté de la machine (F-93 / SF-93-04), clef {@code userId:workspaceId}.
     *
     * <p>Remis à zéro à l'ouverture de chaque message, comme les deux marques ci-dessus ; mis à jour
     * par chaque appel runner, <b>le dernier faisant foi</b>. Lu en fin de tour : un contrôle qui
     * exige d'écrire sur la machine ne réclame pas une écriture impossible.</p>
     */
    /**
     * L'arrêt net quand le poste tombe en plein tour (F-161 / SF-161-02). Débranchable : à
     * {@code false}, la boucle se comporte exactement comme avant.
     */
    @org.springframework.beans.factory.annotation.Value("${app.runner.stop-on-offline:true}")
    private boolean stopOnRunnerOffline = true;

    private final java.util.Map<String, fr.claudegateway.atelier.checkpoint.AtelierMachineReach> machineOfTurn =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Fins de tour qu'un contrôle peut refuser dans un même message (F-50 / SF-50-02).
     *
     * <p>Assez pour une correction, sa vérification et un rattrapage ; trop peu pour qu'un contrôle
     * mal écrit transforme un message en boucle coûteuse. Volontairement une <b>constante</b> et non
     * un réglage : F-50 n'expose rien à la configuration, et le plafond d'étapes comme le budget
     * continuent de s'appliquer par-dessus — le crochet ne relève aucune borne existante.</p>
     */
    static final int MAX_END_OF_TURN_BLOCKS = 3;

    /**
     * Étiquette d'une <b>interjection</b> de l'utilisateur (F-121 / SF-121-11).
     *
     * <p>Une précision déposée en cours de tour arrivait au modèle en message utilisateur nu,
     * indiscernable de la demande initiale. Étiquetée et datée, elle se lit pour ce qu'elle est :
     * quelqu'un qui parle <b>pendant</b> le travail. Littéral <b>stable</b> — le préfixe caché
     * (F-134) ne doit pas varier de forme d'un tour à l'autre.</p>
     */
    static final String INTERJECTION_LABEL = "[Interjection de l'utilisateur — ";

    /** Zone de l'horodatage des interjections — convention du projet (cf. Radar). */
    private static final java.time.ZoneId INTERJECTION_ZONE = java.time.ZoneId.of("Europe/Paris");

    /** Motif de l'horodatage des interjections (F-121 / SF-121-11). */
    private static final java.time.format.DateTimeFormatter INTERJECTION_STAMP =
            java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** Titre du bloc de règles de gouvernance dans la consigne système (F-51 / SF-51-04). */
    static final String GOVERNANCE_HEADER = "--- Règles de gouvernance (paquets actifs) ---";

    /** Libellé du bloc de transcription d'un blocage de fin de tour (F-50 / SF-50-02). */
    static final String CHECKPOINT_BLOCK_LABEL = "point de contrôle";

    /**
     * Forme historique, conservée pour les appelants (et les tests) qui l'attendent : aucun point de
     * contrôle branché, donc le comportement d'avant F-50, à l'identique.
     */
    public AtelierChatService(WorkspaceService workspaceService, AtelierMessageRepository messageRepository,
            AiAgentProvider agentProvider, ByokKeyService byokKeyService, QuotaService quotaService,
            fr.claudegateway.atelier.git.GitWorkspaceService gitWorkspaceService,
            RunnerToolGateway runnerToolGateway,
            fr.claudegateway.runner.channel.RunnerCallDispatcher runnerCallDispatcher,
            RunnerConfirmationGate confirmationGate,
            RunnerAuditService runnerAuditService,
            RunnerRelayBroadcaster relayBroadcaster,
            fr.claudegateway.runner.host.RunnerHostService runnerHostService,
            AtelierProperties atelierProperties) {
        this(workspaceService, messageRepository, agentProvider, byokKeyService, quotaService,
                gitWorkspaceService, runnerToolGateway, runnerCallDispatcher, confirmationGate,
                runnerAuditService, relayBroadcaster, runnerHostService, atelierProperties,
                AtelierCheckpointRunner.none(), ProjectRulesSource.NONE,
                fr.claudegateway.teams.TeamsToolCatalog.none(), null);
    }

    /**
     * Forme de F-50, conservée pour les appelants (et les tests) qui branchent des points de contrôle
     * sans se soucier de la gouvernance : aucune règle ajoutée à la consigne système, donc le
     * comportement d'avant F-51, à l'identique.
     */
    public AtelierChatService(WorkspaceService workspaceService, AtelierMessageRepository messageRepository,
            AiAgentProvider agentProvider, ByokKeyService byokKeyService, QuotaService quotaService,
            fr.claudegateway.atelier.git.GitWorkspaceService gitWorkspaceService,
            RunnerToolGateway runnerToolGateway,
            fr.claudegateway.runner.channel.RunnerCallDispatcher runnerCallDispatcher,
            RunnerConfirmationGate confirmationGate,
            RunnerAuditService runnerAuditService,
            RunnerRelayBroadcaster relayBroadcaster,
            fr.claudegateway.runner.host.RunnerHostService runnerHostService,
            AtelierProperties atelierProperties,
            AtelierCheckpointRunner checkpointRunner) {
        this(workspaceService, messageRepository, agentProvider, byokKeyService, quotaService,
                gitWorkspaceService, runnerToolGateway, runnerCallDispatcher, confirmationGate,
                runnerAuditService, relayBroadcaster, runnerHostService, atelierProperties,
                checkpointRunner, ProjectRulesSource.NONE,
                fr.claudegateway.teams.TeamsToolCatalog.none(), null);
    }

    /**
     * Forme de F-51, conservée pour les appelants (et les tests) antérieurs au volet Teams : aucun
     * outil {@code teams_*} n'est jamais donné, donc la panoplie d'avant F-89, à l'identique.
     */
    public AtelierChatService(WorkspaceService workspaceService, AtelierMessageRepository messageRepository,
            AiAgentProvider agentProvider, ByokKeyService byokKeyService, QuotaService quotaService,
            fr.claudegateway.atelier.git.GitWorkspaceService gitWorkspaceService,
            RunnerToolGateway runnerToolGateway,
            fr.claudegateway.runner.channel.RunnerCallDispatcher runnerCallDispatcher,
            RunnerConfirmationGate confirmationGate,
            RunnerAuditService runnerAuditService,
            RunnerRelayBroadcaster relayBroadcaster,
            fr.claudegateway.runner.host.RunnerHostService runnerHostService,
            AtelierProperties atelierProperties,
            AtelierCheckpointRunner checkpointRunner,
            ProjectRulesSource projectRules) {
        this(workspaceService, messageRepository, agentProvider, byokKeyService, quotaService,
                gitWorkspaceService, runnerToolGateway, runnerCallDispatcher, confirmationGate,
                runnerAuditService, relayBroadcaster, runnerHostService, atelierProperties,
                checkpointRunner, projectRules, fr.claudegateway.teams.TeamsToolCatalog.none(),
                null);
    }

    /**
     * Forme de F-89, conservée pour les appelants (et les tests) antérieurs au Radar : aucun outil
     * {@code radar_*} n'est jamais donné, donc la panoplie d'avant F-104, à l'identique.
     */
    public AtelierChatService(WorkspaceService workspaceService, AtelierMessageRepository messageRepository,
            AiAgentProvider agentProvider, ByokKeyService byokKeyService, QuotaService quotaService,
            fr.claudegateway.atelier.git.GitWorkspaceService gitWorkspaceService,
            RunnerToolGateway runnerToolGateway,
            fr.claudegateway.runner.channel.RunnerCallDispatcher runnerCallDispatcher,
            RunnerConfirmationGate confirmationGate,
            RunnerAuditService runnerAuditService,
            RunnerRelayBroadcaster relayBroadcaster,
            fr.claudegateway.runner.host.RunnerHostService runnerHostService,
            AtelierProperties atelierProperties,
            AtelierCheckpointRunner checkpointRunner,
            ProjectRulesSource projectRules,
            fr.claudegateway.teams.TeamsToolCatalog teamsToolCatalog,
            fr.claudegateway.teams.block.TeamsMomentImageService momentImages) {
        this(workspaceService, messageRepository, agentProvider, byokKeyService, quotaService,
                gitWorkspaceService, runnerToolGateway, runnerCallDispatcher, confirmationGate,
                runnerAuditService, relayBroadcaster, runnerHostService, atelierProperties,
                checkpointRunner, projectRules, teamsToolCatalog, momentImages,
                fr.claudegateway.radar.RadarToolCatalog.none(), null);
    }

    /**
     * Forme de F-104, conservée pour les appelants (et les tests) antérieurs aux pages : l'outil
     * {@code page_publish} n'est jamais donné, donc la panoplie d'avant F-109, à l'identique.
     */
    public AtelierChatService(WorkspaceService workspaceService, AtelierMessageRepository messageRepository,
            AiAgentProvider agentProvider, ByokKeyService byokKeyService, QuotaService quotaService,
            fr.claudegateway.atelier.git.GitWorkspaceService gitWorkspaceService,
            RunnerToolGateway runnerToolGateway,
            fr.claudegateway.runner.channel.RunnerCallDispatcher runnerCallDispatcher,
            RunnerConfirmationGate confirmationGate,
            RunnerAuditService runnerAuditService,
            RunnerRelayBroadcaster relayBroadcaster,
            fr.claudegateway.runner.host.RunnerHostService runnerHostService,
            AtelierProperties atelierProperties,
            AtelierCheckpointRunner checkpointRunner,
            ProjectRulesSource projectRules,
            fr.claudegateway.teams.TeamsToolCatalog teamsToolCatalog,
            fr.claudegateway.teams.block.TeamsMomentImageService momentImages,
            fr.claudegateway.radar.RadarToolCatalog radarToolCatalog,
            fr.claudegateway.radar.RadarToolExecutor radarToolExecutor) {
        this(workspaceService, messageRepository, agentProvider, byokKeyService, quotaService,
                gitWorkspaceService, runnerToolGateway, runnerCallDispatcher, confirmationGate,
                runnerAuditService, relayBroadcaster, runnerHostService, atelierProperties,
                checkpointRunner, projectRules, teamsToolCatalog, momentImages, radarToolCatalog,
                radarToolExecutor, fr.claudegateway.pages.PageToolCatalog.none(), null,
                HostKnowledgeSource.NONE);
    }

    /**
     * Forme d'avant F-136, conservée pour les appelants (et les tests) antérieurs au savoir du
     * client : {@link HostKnowledgeSource#NONE}, donc le tour d'avant, à l'octet près.
     */
    public AtelierChatService(WorkspaceService workspaceService, AtelierMessageRepository messageRepository,
            AiAgentProvider agentProvider, ByokKeyService byokKeyService, QuotaService quotaService,
            fr.claudegateway.atelier.git.GitWorkspaceService gitWorkspaceService,
            RunnerToolGateway runnerToolGateway,
            fr.claudegateway.runner.channel.RunnerCallDispatcher runnerCallDispatcher,
            RunnerConfirmationGate confirmationGate,
            RunnerAuditService runnerAuditService,
            RunnerRelayBroadcaster relayBroadcaster,
            fr.claudegateway.runner.host.RunnerHostService runnerHostService,
            AtelierProperties atelierProperties,
            AtelierCheckpointRunner checkpointRunner,
            ProjectRulesSource projectRules,
            fr.claudegateway.teams.TeamsToolCatalog teamsToolCatalog,
            fr.claudegateway.teams.block.TeamsMomentImageService momentImages,
            fr.claudegateway.radar.RadarToolCatalog radarToolCatalog,
            fr.claudegateway.radar.RadarToolExecutor radarToolExecutor,
            fr.claudegateway.pages.PageToolCatalog pageToolCatalog,
            fr.claudegateway.pages.PageToolExecutor pageToolExecutor) {
        this(workspaceService, messageRepository, agentProvider, byokKeyService, quotaService,
                gitWorkspaceService, runnerToolGateway, runnerCallDispatcher, confirmationGate,
                runnerAuditService, relayBroadcaster, runnerHostService, atelierProperties,
                checkpointRunner, projectRules, teamsToolCatalog, momentImages, radarToolCatalog,
                radarToolExecutor, pageToolCatalog, pageToolExecutor, HostKnowledgeSource.NONE);
    }

    /**
     * Forme d'avant F-129, conservée pour les appelants (et les tests) antérieurs aux présentations :
     * l'outil {@code presentation_publish} n'est jamais donné, donc le tour d'avant, à l'identique.
     */
    public AtelierChatService(WorkspaceService workspaceService, AtelierMessageRepository messageRepository,
            AiAgentProvider agentProvider, ByokKeyService byokKeyService, QuotaService quotaService,
            fr.claudegateway.atelier.git.GitWorkspaceService gitWorkspaceService,
            RunnerToolGateway runnerToolGateway,
            fr.claudegateway.runner.channel.RunnerCallDispatcher runnerCallDispatcher,
            RunnerConfirmationGate confirmationGate,
            RunnerAuditService runnerAuditService,
            RunnerRelayBroadcaster relayBroadcaster,
            fr.claudegateway.runner.host.RunnerHostService runnerHostService,
            AtelierProperties atelierProperties,
            AtelierCheckpointRunner checkpointRunner,
            ProjectRulesSource projectRules,
            fr.claudegateway.teams.TeamsToolCatalog teamsToolCatalog,
            fr.claudegateway.teams.block.TeamsMomentImageService momentImages,
            fr.claudegateway.radar.RadarToolCatalog radarToolCatalog,
            fr.claudegateway.radar.RadarToolExecutor radarToolExecutor,
            fr.claudegateway.pages.PageToolCatalog pageToolCatalog,
            fr.claudegateway.pages.PageToolExecutor pageToolExecutor,
            HostKnowledgeSource hostKnowledge) {
        this(workspaceService, messageRepository, agentProvider, byokKeyService, quotaService,
                gitWorkspaceService, runnerToolGateway, runnerCallDispatcher, confirmationGate,
                runnerAuditService, relayBroadcaster, runnerHostService, atelierProperties,
                checkpointRunner, projectRules, teamsToolCatalog, momentImages, radarToolCatalog,
                radarToolExecutor, pageToolCatalog, pageToolExecutor, hostKnowledge,
                fr.claudegateway.presentations.PresentationToolCatalog.none(), null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public AtelierChatService(WorkspaceService workspaceService, AtelierMessageRepository messageRepository,
            AiAgentProvider agentProvider, ByokKeyService byokKeyService, QuotaService quotaService,
            fr.claudegateway.atelier.git.GitWorkspaceService gitWorkspaceService,
            RunnerToolGateway runnerToolGateway,
            fr.claudegateway.runner.channel.RunnerCallDispatcher runnerCallDispatcher,
            RunnerConfirmationGate confirmationGate,
            RunnerAuditService runnerAuditService,
            RunnerRelayBroadcaster relayBroadcaster,
            fr.claudegateway.runner.host.RunnerHostService runnerHostService,
            AtelierProperties atelierProperties,
            AtelierCheckpointRunner checkpointRunner,
            ProjectRulesSource projectRules,
            fr.claudegateway.teams.TeamsToolCatalog teamsToolCatalog,
            fr.claudegateway.teams.block.TeamsMomentImageService momentImages,
            fr.claudegateway.radar.RadarToolCatalog radarToolCatalog,
            fr.claudegateway.radar.RadarToolExecutor radarToolExecutor,
            fr.claudegateway.pages.PageToolCatalog pageToolCatalog,
            fr.claudegateway.pages.PageToolExecutor pageToolExecutor,
            HostKnowledgeSource hostKnowledge,
            fr.claudegateway.presentations.PresentationToolCatalog presentationToolCatalog,
            fr.claudegateway.presentations.PresentationToolExecutor presentationToolExecutor) {
        this.pageToolCatalog = pageToolCatalog == null
                ? fr.claudegateway.pages.PageToolCatalog.none() : pageToolCatalog;
        this.pageToolExecutor = pageToolExecutor;
        this.presentationToolCatalog = presentationToolCatalog == null
                ? fr.claudegateway.presentations.PresentationToolCatalog.none() : presentationToolCatalog;
        this.presentationToolExecutor = presentationToolExecutor;
        this.radarToolCatalog = radarToolCatalog == null
                ? fr.claudegateway.radar.RadarToolCatalog.none() : radarToolCatalog;
        this.radarToolExecutor = radarToolExecutor;
        this.teamsToolCatalog = teamsToolCatalog == null
                ? fr.claudegateway.teams.TeamsToolCatalog.none() : teamsToolCatalog;
        this.momentImages = momentImages;
        this.checkpointRunner = checkpointRunner;
        this.projectRules = projectRules == null ? ProjectRulesSource.NONE : projectRules;
        // Repli NONE, même geste que les règles : sans le module de gouvernance (les tests de
        // la boucle s'en passent), le tour est celui d'avant F-136, à l'octet près.
        this.hostKnowledge = hostKnowledge == null ? HostKnowledgeSource.NONE : hostKnowledge;
        this.workspaceService = workspaceService;
        this.messageRepository = messageRepository;
        this.agentProvider = agentProvider;
        this.byokKeyService = byokKeyService;
        this.quotaService = quotaService;
        this.gitWorkspaceService = gitWorkspaceService;
        this.runnerToolGateway = runnerToolGateway;
        this.runnerCallDispatcher = runnerCallDispatcher;
        this.confirmationGate = confirmationGate;
        this.runnerAuditService = runnerAuditService;
        this.relayBroadcaster = relayBroadcaster;
        this.runnerHostService = runnerHostService;
        this.maxIterations = atelierProperties.maxIterations();
        this.maxTurnTokens = atelierProperties.maxTurnTokens();
        this.turnBudgetMs = atelierProperties.turnBudget().toMillis();
        this.maxDelegations = atelierProperties.maxDelegations();
        this.exploreParallelism = atelierProperties.exploreParallelism();
        this.storageExecution = atelierProperties.storageExecution();
        this.streaming = !Boolean.FALSE.equals(atelierProperties.streaming());
        this.model = atelierProperties.model();
        // F-149 / SF-149-03 : modèle de la sous-boucle d'exploration (Sonnet en prod), repli sur le
        // modèle principal quand non configuré (null/vide) — décidé au moment de déléguer, dans explore().
        this.exploreModel = atelierProperties.exploreModel();
        this.taskModel = atelierProperties.taskModel();
        this.reasoning = new AgentReasoning(true, atelierProperties.effort());
        this.stepReasoning = new AgentReasoning(true, atelierProperties.stepEffort());
        // F-121 / SF-121-08 : plafond de la ré-escalade. Le record garantit déjà le repli sur
        // `effort` quand le réglage n'est pas exprimé — sans configuration, ce raisonnement est donc
        // égal à `reasoning` et rien ne change.
        this.escalateReasoning = new AgentReasoning(true, atelierProperties.escalateEffort());
        this.adaptiveEffort = !Boolean.FALSE.equals(atelierProperties.adaptiveEffort());
        this.exploreReasoning = new AgentReasoning(true, atelierProperties.exploreEffort());
        this.escalateOnSignal = !Boolean.FALSE.equals(atelierProperties.escalateOnSignal());
        this.replayedTraceTurns = atelierProperties.replayedTraceTurns();
        this.perMessageEffort = Boolean.TRUE.equals(atelierProperties.perMessageEffort());
        this.fileStateHints = !Boolean.FALSE.equals(atelierProperties.fileStateHints());
        this.contextPolicy = Boolean.TRUE.equals(atelierProperties.contextPruning())
                ? contextPolicyOf(new AtelierContextProperties(null, null, null, null))
                : AgentContextPolicy.none();
    }

    /**
     * La <b>porte d'entrée du runner</b> (F-161 / SF-161-01) : refuser un tour qui a besoin du poste
     * AVANT de dépenser un jeton. {@code null} (formes historiques, tests) = pas de porte, donc le
     * comportement d'avant.
     */
    private fr.claudegateway.runner.door.RunnerDoor runnerDoor;
    private fr.claudegateway.runner.host.RunnerHostService runnerHostsForDoor;

    /** Branche la porte d'entrée du runner (F-161 / SF-161-01). */
    /**
     * F-288 / SF-288-03 — Jarvis, vu du terminal : budget, délégations, ligne-lien, notes du message, courrier, agenda,
     * compteur, extraction d'état. Facultatif : {@code null} (noyau seul, formes historiques) ⇒ aucun comportement de
     * Jarvis. Le module Jarvis l'implémente ({@code JarvisAtelierAdapter}).
     */
    private JarvisAtelierPort jarvis;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setJarvisAtelierPort(JarvisAtelierPort jarvis) {
        this.jarvis = jarvis;
    }

    /** F-272 / SF-272-05 — la fin d'un tour délégué par Jarvis devient une annonce (best-effort, jamais bloquant). */
    private void announceDelegation(UUID userId, UUID delegationId, Workspace workspace, String label,
            AtelierMessage reply, boolean failed) {
        if (jarvis == null || delegationId == null) {
            return;
        }
        jarvis.announceDelegation(userId, delegationId, workspace, label, reply, failed);
    }

    /** F-244 / SF-244-01 — l'étiquette d'un tour Opus né de Jarvis au journal du coût. */
    static final fr.claudegateway.quota.UsageTag JARVIS_OPUS =
            fr.claudegateway.quota.UsageTag.jarvis(fr.claudegateway.quota.UsageTurn.JarvisPart.OPUS);

    /** F-245 / SF-245-02 (D7) — l'en-tête de la note d'univers du fil Jarvis (texte fixe). */
    static final String JARVIS_UNIVERSE_HEADER = "[Fil Jarvis — ce fil est commun à tous les sujets. Pour agir dans "
            + "un sujet ou un chantier, ne le fais pas d'ici : dis que tu le confies à ce sujet (« Je le confie à "
            + "Helios, chantier 3 »). L'univers du compte :]\n";

    /** F-245 / SF-245-02 (D7) — la fin de la note d'univers. */
    static final String JARVIS_UNIVERSE_FOOTER = "\n[Fin de l'univers]\n\n";

    /**
     * F-245 / SF-245-02 (D7) — la note d'univers jointe en tête du message d'un tour du fil Jarvis ; hors fil Jarvis, ou
     * univers illisible : {@code consigne} inchangée à l'octet près. Best-effort, sous le {@code user_id} du tour.
     */
    String withJarvisUniverse(UUID userId, Workspace workspace, String consigne) {
        if (workspace == null || !workspace.isJarvisThread() || jarvis == null) {
            return consigne;
        }
        try {
            String universe = jarvis.universe(userId);
            if (universe == null || universe.isBlank()) {
                return consigne;
            }
            return JARVIS_UNIVERSE_HEADER + universe.strip() + JARVIS_UNIVERSE_FOOTER + consigne;
        } catch (RuntimeException e) {
            log.debug("Fil Jarvis : univers non joint ({})", e.getClass().getSimpleName());
            return consigne;
        }
    }

    /** F-235 / SF-235-04 (D12) — borne de la note des échanges rapides jointe au message du tour Opus suivant. */
    static final int FAST_EXCHANGES_NOTE_MAX = 1_500;

    /**
     * La note des échanges rapides (F-235 / SF-235-04, D12) : les lignes {@code brain='FAST'} de ce fil écrites depuis
     * le dernier message non rapide, plus récentes d'abord, bornées à {@value #FAST_EXCHANGES_NOTE_MAX} caractères.
     * Aucune : {@code consigne} inchangée à l'octet près. Best-effort, sous {@code user_id}.
     */
    String withFastExchanges(UUID userId, Workspace workspace, String consigne) {
        try {
            List<AtelierMessage> past = workspace.getChatThreadStartedAt() == null
                    ? messageRepository.findByWorkspaceIdAndUserIdOrderByCreatedAtAsc(workspace.getId(), userId)
                    : messageRepository.findByWorkspaceIdAndUserIdAndCreatedAtGreaterThanEqualOrderByCreatedAtAsc(
                            workspace.getId(), userId, workspace.getChatThreadStartedAt());
            if (past == null || past.isEmpty()) {
                return consigne;
            }
            Integer chantier = workspace.getTurnChantier();
            List<AtelierMessage> recent = new ArrayList<>();
            for (int i = past.size() - 1; i >= 0; i--) {
                AtelierMessage m = past.get(i);
                if (!java.util.Objects.equals(m.getChantierNumber(), chantier)) {
                    continue; // un autre fil
                }
                if (!m.isFastBrain()) {
                    break; // le dernier tour : ce qui précède lui est déjà parvenu
                }
                recent.add(m); // plus récent d'abord
            }
            if (recent.isEmpty()) {
                return consigne;
            }
            StringBuilder lines = new StringBuilder();
            for (AtelierMessage m : recent) {
                String who = "USER".equals(m.getRole()) ? "Utilisateur" : "Jarvis";
                String line = who + " : " + m.getContent().strip().replaceAll("\\s+", " ");
                if (lines.length() + line.length() + 1 > FAST_EXCHANGES_NOTE_MAX) {
                    break;
                }
                lines.append(line).append('\n');
            }
            if (lines.length() == 0) {
                return consigne;
            }
            return consigne + "\n[Échanges avec Jarvis depuis ton dernier tour — réponses rapides, non vérifiées, "
                    + "plus récents d'abord :\n" + lines.toString().strip() + "]";
        } catch (RuntimeException e) {
            log.debug("Échanges rapides non joints (best-effort) : {}", e.getClass().getSimpleName());
            return consigne;
        }
    }

    /** F-245 / SF-245-03 (D6) — une ligne-lien du fil Jarvis rejouée en texte court ; sans Jarvis, telle quelle. */
    private String replayLink(String content) {
        return jarvis == null ? content : jarvis.replayLink(content);
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRunnerDoor(fr.claudegateway.runner.door.RunnerDoor runnerDoor,
            fr.claudegateway.runner.host.RunnerHostService runnerHostsForDoor) {
        this.runnerDoor = runnerDoor;
        this.runnerHostsForDoor = runnerHostsForDoor;
    }

    /** Branche l'outil {@code email_me} (F-110 / SF-110-02). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setClientMailTool(fr.claudegateway.mail.ClientMailTool clientMailTool) {
        this.clientMailTool = clientMailTool;
    }

    /**
     * Émetteur Web Push (F-153 / SF-153-02), branché par mutateur pour ne toucher à aucun
     * constructeur conservé : {@code null} (formes historiques / tests) ⇒ aucune notification poussée
     * (comportement d'avant F-153). L'émission est de toute façon inactive tant que VAPID n'est pas
     * configuré (repli in-tab SF-153-01).
     */
    private fr.claudegateway.push.PushNotificationService pushNotificationService;

    /** Branche l'émetteur Web Push sur les transitions de tour (F-153 / SF-153-02). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPushNotificationService(
            fr.claudegateway.push.PushNotificationService pushNotificationService) {
        this.pushNotificationService = pushNotificationService;
    }

    /**
     * Branche l'outil de génération d'images décoratives (F-142 / SF-142-04) par mutateur, pour ne
     * toucher à aucun constructeur conservé : {@code null} (formes historiques / tests) ⇒ l'outil n'est
     * jamais donné, comportement d'avant F-142.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setImageGenerationTool(fr.claudegateway.images.ImageToolCatalog imageToolCatalog,
            fr.claudegateway.images.ImageToolExecutor imageToolExecutor,
            fr.claudegateway.images.ImageGenerationProperties imageProperties) {
        if (imageToolCatalog != null) {
            this.imageToolCatalog = imageToolCatalog;
        }
        this.imageToolExecutor = imageToolExecutor;
        this.imageProperties = imageProperties;
    }

    /**
     * L'outil {@code record_blocker} <b>et sa garde</b> (F-154 / SF-154-02) : inscrit dans le terminal
     * l'action que l'utilisateur seul peut faire. Même garde d'espace que les pages ; {@code none()}
     * par défaut (formes historiques, tests) = l'outil n'existe pas.
     */
    private fr.claudegateway.atelier.actions.TerminalActionToolCatalog terminalActionToolCatalog =
            fr.claudegateway.atelier.actions.TerminalActionToolCatalog.none();
    /** Exécution de {@code record_blocker} (F-154 / SF-154-02) ; {@code null} pour les formes historiques. */
    private fr.claudegateway.atelier.actions.TerminalActionToolExecutor terminalActionToolExecutor;

    /**
     * Branche l'outil des actions à faire (F-154 / SF-154-02) par mutateur, comme les autres outils de
     * la gateway : sans exécuteur, l'outil n'est jamais donné.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTerminalActionTool(
            fr.claudegateway.atelier.actions.TerminalActionToolCatalog catalog,
            fr.claudegateway.atelier.actions.TerminalActionToolExecutor executor) {
        if (catalog != null) {
            this.terminalActionToolCatalog = catalog;
        }
        this.terminalActionToolExecutor = executor;
    }

    /** La liste des attentes jointe au tour (F-175 / SF-175-02) ; {@code null} pour les formes historiques. */
    private fr.claudegateway.atelier.actions.TerminalActionTurnNote terminalActionTurnNote;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTerminalActionTurnNote(fr.claudegateway.atelier.actions.TerminalActionTurnNote note) {
        this.terminalActionTurnNote = note;
    }

    /**
     * Préfixe la consigne du tour par les attentes ouvertes du poste (F-175 / SF-175-02), là où les
     * outils d'attente sont donnés. Best-effort : un échec laisse la consigne telle quelle.
     */
    String withPendingActions(UUID userId, Workspace workspace, String consigne) {
        if (terminalActionTurnNote == null || terminalActionToolExecutor == null
                || !terminalActionToolCatalog.isOpenFor(userId, workspace)) {
            return consigne;
        }
        try {
            String note = terminalActionTurnNote.noteFor(userId, workspace);
            return note == null || note.isEmpty() ? consigne : note + consigne;
        } catch (RuntimeException ex) {
            log.debug("Liste des attentes ignorée (best-effort) : {}", ex.getMessage());
            return consigne;
        }
    }

    /** La fiche réunion captée à la fin du tour (F-306 / SF-306-01) ; {@code null} pour les formes historiques. */
    private fr.claudegateway.reunion.MeetingBriefCapture meetingBriefCapture;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMeetingBriefCapture(fr.claudegateway.reunion.MeetingBriefCapture capture) {
        this.meetingBriefCapture = capture;
    }

    /** Le relevé des décisions (F-311 / SF-311-01) ; {@code null} pour les formes historiques. */
    private fr.claudegateway.atelier.decisions.DecisionNotesEnqueuer decisionNotes;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setDecisionNotes(fr.claudegateway.atelier.decisions.DecisionNotesEnqueuer enqueuer) {
        this.decisionNotes = enqueuer;
    }

    /** Les messages marqués envoyés (F-211 / SF-211-01) ; {@code null} pour les formes historiques. */
    private fr.claudegateway.atelier.sends.MessageBlockSendService messageBlockSends;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMessageBlockSends(fr.claudegateway.atelier.sends.MessageBlockSendService sends) {
        this.messageBlockSends = sends;
    }

    /**
     * Préfixe la consigne du tour par les messages que l'utilisateur a marqués envoyés depuis son
     * dernier message (F-211 / SF-211-01) — sauf sur le terminal Teams, où l'encart n'existe pas.
     * Best-effort : un échec laisse la consigne telle quelle.
     */
    String withSentMessages(UUID userId, Workspace workspace, String consigne) {
        if (messageBlockSends == null || workspace == null || workspace.isTeamsTerminal()) {
            return consigne;
        }
        try {
            String note = messageBlockSends.noteFor(userId, workspace);
            return note == null || note.isEmpty() ? consigne : note + consigne;
        } catch (RuntimeException ex) {
            log.debug("Messages envoyés ignorés (best-effort) : {}", ex.getMessage());
            return consigne;
        }
    }

    /** Le parcours du sujet (F-176) ; {@code null} pour les formes historiques (= Libre partout). */
    private fr.claudegateway.atelier.journey.SubjectJourneyService journeyService;

    /** Le catalogue de skills du client (F-177 / SF-177-03) ; {@code null} = ni outil ni invocation. */
    private fr.claudegateway.atelier.skills.SkillCatalogService skillCatalog;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSkillCatalog(fr.claudegateway.atelier.skills.SkillCatalogService skillCatalog) {
        this.skillCatalog = skillCatalog;
    }

    /**
     * {@code /nom texte} (F-177 / SF-177-03, D5) : si {@code nom} est un skill du sujet ou du poste, son
     * contenu est joint à la CONSIGNE du tour — de façon déterministe, sans dépendre du modèle. Jamais à
     * la consigne système (cache F-134). Le message persisté reste la parole de l'utilisateur.
     * Best-effort : un skill introuvable laisse le message partir tel quel.
     */
    String withInvokedSkill(UUID userId, Workspace workspace, String userText, String consigne) {
        return withInvokedSkill(userId, workspace, userText, consigne, (label, skill) -> { });
    }

    /**
     * Comme {@link #withInvokedSkill(UUID, Workspace, String, String)}, et (F-296 / SF-296-02) :
     * <ul>
     *   <li>un message <b>égal</b> à un déclencheur déclaré par un skill du catalogue (action rapide, routine, ou
     *   phrase tapée) charge ce skill de la même façon, sans dépendre du modèle ;</li>
     *   <li>{@code loaded} reçoit la ligne de trace du chargement (nom, taille, empreinte, troncature).</li>
     * </ul>
     */
    String withInvokedSkill(UUID userId, Workspace workspace, String userText, String consigne,
            java.util.function.BiConsumer<String, fr.claudegateway.atelier.skills.SkillCatalogService.LoadedSkill>
                    loaded) {
        if (skillCatalog == null || workspace.isTeamsTerminal()
                // F-182 / SF-182-02 : `/agent` est réservé — jamais chargé comme un skill.
                || fr.claudegateway.atelier.agents.NamedAgentPrompts.invocationOf(userText).isPresent()) {
            return consigne;
        }
        try {
            java.util.Optional<fr.claudegateway.atelier.skills.SkillCatalogService.Invocation> invocation =
                    fr.claudegateway.atelier.skills.SkillCatalogService.invocationOf(userText);
            String trigger = null;
            String name;
            if (invocation.isPresent()) {
                name = invocation.get().name();
            } else {
                java.util.Optional<String> triggered = skillCatalog.skillForTrigger(userId, workspace, userText);
                if (triggered.isEmpty()) {
                    return consigne;
                }
                name = triggered.get();
                trigger = userText.strip();
            }
            java.util.Optional<fr.claudegateway.atelier.skills.SkillCatalogService.LoadedSkill> skill =
                    skillCatalog.load(userId, workspace, name);
            if (skill.isEmpty()) {
                return consigne;
            }
            fr.claudegateway.atelier.skills.SkillCatalogService.LoadedSkill loadedSkill = skill.get();
            String label = skillLoadedLabel(loadedSkill, trigger);
            log.info("Skill chargé dans la consigne du tour : {} ({}, {} caractères, empreinte {}{}{})",
                    loadedSkill.entry().name(), loadedSkill.entry().origin(), loadedSkill.originalChars(),
                    shortDigest(loadedSkill.digest()), trigger == null ? "" : ", par son déclencheur",
                    loadedSkill.truncated() ? ", TRONQUÉ" : "");
            loaded.accept(label, loadedSkill);
            // F-296 / SF-296-06 : les écarts restés ouverts au passage précédent de ce skill ouvrent celui-ci.
            String carried = outputContractCarry.get(contractCarryKey(userId, workspace, loadedSkill.entry().name()));
            if (carried != null) {
                consigne = carried + "\n\n" + consigne;
            }
            String where = " (" + loadedSkill.entry().path() + ", "
                    + loadedSkill.entry().origin().toLowerCase(java.util.Locale.ROOT) + ") ---\n";
            return trigger == null
                    ? INVOKED_SKILL_HEADER + loadedSkill.entry().name() + where + loadedSkill.content().strip() + "\n"
                            + INVOKED_SKILL_FOOTER + consigne
                    : TRIGGERED_SKILL_HEADER + "« " + trigger + " » : /" + loadedSkill.entry().name() + where
                            + loadedSkill.content().strip() + "\n" + TRIGGERED_SKILL_FOOTER + consigne;
        } catch (RuntimeException ex) {
            log.debug("Skill invoqué ignoré (best-effort) : {}", ex.getClass().getSimpleName());
            return consigne;
        }
    }

    /**
     * La ligne de trace d'un skill chargé (F-296 / SF-296-02) : « skill suivi-hebdo chargé par « suivi du jour » ·
     * 11 139 caractères · empreinte 2059e3a1 », et la troncature quand le skill dépasse la borne de chargement.
     */
    static String skillLoadedLabel(fr.claudegateway.atelier.skills.SkillCatalogService.LoadedSkill skill,
            String trigger) {
        StringBuilder label = new StringBuilder("skill ").append(skill.entry().name()).append(" chargé");
        if (trigger != null) {
            label.append(" par « ").append(trigger).append(" »");
        }
        label.append(" · ").append(String.format(java.util.Locale.FRANCE, "%,d", skill.originalChars())
                .replace('\u202f', ' ').replace('\u00a0', ' ')).append(" caractères");
        String digest = shortDigest(skill.digest());
        if (!digest.isEmpty()) {
            label.append(" · empreinte ").append(digest);
        }
        if (skill.truncated()) {
            label.append(" · TRONQUÉ à ").append(String.format(java.util.Locale.FRANCE, "%,d",
                    fr.claudegateway.atelier.skills.SkillCatalogService.MAX_SKILL_CHARS)
                    .replace('\u202f', ' ').replace('\u00a0', ' '))
                    .append(" caractères : la fin du skill n'est pas chargée");
        }
        return label.toString();
    }

    private static String shortDigest(String digest) {
        return digest == null ? "" : digest.substring(0, Math.min(8, digest.length()));
    }

    /** L'outil {@code skill(nom)} (F-177 / SF-177-03) : le contenu du skill, ou le catalogue. */
    private ToolOutcome applySkillTool(UUID userId, Workspace workspace, AgentToolCall call) {
        if (skillCatalog == null || workspace.isTeamsTerminal()) {
            return ToolOutcome.error("skill n'est pas ouvert ici.");
        }
        String name = arg(call.input(), "nom");
        if (name != null && !name.isBlank()) {
            java.util.Optional<fr.claudegateway.atelier.skills.SkillCatalogService.LoadedSkill> loaded =
                    skillCatalog.load(userId, workspace, name.strip().replaceFirst("^/", ""));
            if (loaded.isPresent()) {
                return ToolOutcome.info("Skill /" + loaded.get().entry().name() + " (" + loaded.get().entry().path()
                        + ", " + loaded.get().entry().origin().toLowerCase(java.util.Locale.ROOT) + ") :\n\n"
                        + loaded.get().content());
            }
        }
        List<fr.claudegateway.atelier.skills.SkillEntry> catalog = skillCatalog.catalog(userId, workspace);
        if (catalog.isEmpty()) {
            return ToolOutcome.info("Aucun skill dans ce sujet ni sur ce poste. Pour en créer un, utilise "
                    + "gouvernance_proposer (type SKILL).");
        }
        StringBuilder list = new StringBuilder(name == null || name.isBlank() ? "Skills disponibles :\n"
                : "Aucun skill « " + name.strip() + " ». Skills disponibles :\n");
        for (fr.claudegateway.atelier.skills.SkillEntry entry : catalog) {
            list.append("- ").append(entry.name()).append(" (").append(entry.origin().toLowerCase(java.util.Locale.ROOT))
                    .append(")");
            if (!entry.description().isEmpty()) {
                list.append(" : ").append(entry.description());
            }
            list.append('\n');
        }
        return ToolOutcome.info(list.toString());
    }

    /** Les agents nommés (F-182 / SF-182-02) ; {@code null} = ni annonce, ni délégation nommée. */
    private fr.claudegateway.atelier.agents.NamedAgentCatalogService namedAgents;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setNamedAgents(fr.claudegateway.atelier.agents.NamedAgentCatalogService namedAgents) {
        this.namedAgents = namedAgents;
    }

    /**
     * {@code /agent <nom> demande} (F-182 / SF-182-02) : joint à la CONSIGNE du tour un bloc déterministe
     * qui demande de déléguer à l'agent nommé (ou dit pourquoi ce n'est pas possible). Jamais à la consigne
     * système (cache F-134). Le message persisté reste la parole de l'utilisateur. Best-effort.
     */
    String withInvokedAgent(UUID userId, Workspace workspace, String userText, String consigne) {
        if (workspace.isTeamsTerminal()) {
            return consigne;
        }
        java.util.Optional<fr.claudegateway.atelier.agents.NamedAgentPrompts.Invocation> invocation =
                fr.claudegateway.atelier.agents.NamedAgentPrompts.invocationOf(userText);
        if (invocation.isEmpty()) {
            return consigne;
        }
        try {
            List<fr.claudegateway.atelier.agents.NamedAgent> catalog = namedAgents == null ? List.of()
                    : namedAgents.catalog(userId, workspace);
            String name = invocation.get().name();
            java.util.Optional<fr.claudegateway.atelier.agents.NamedAgent> agent = catalog.stream()
                    .filter(candidate -> candidate.name().equals(name)).findFirst();
            boolean delegationOpen = maxDelegations > 0 && namedAgents != null;
            boolean taskOpen = delegationOpen && workspace.isRunnerTarget();
            return fr.claudegateway.atelier.agents.NamedAgentPrompts.invocationBlock(agent, invocation.get(),
                    catalog, delegationOpen, taskOpen) + consigne;
        } catch (RuntimeException ex) {
            log.debug("Agent invoqué ignoré (best-effort) : {}", ex.getClass().getSimpleName());
            return consigne;
        }
    }

    /**
     * Ce qu'une délégation nommée reçoit (F-182 / SF-182-02, D2/D3) : la consigne encadrée, les outils
     * retenus, le modèle — ou l'erreur qui empêche de lancer quoi que ce soit.
     */
    private record NamedDelegation(String system, List<AgentTool> tools, java.util.Set<String> allowed,
            String model, String error) {

        static NamedDelegation failed(String error) {
            return new NamedDelegation(null, List.of(), java.util.Set.of(), null, error);
        }
    }

    /** Le nom d'agent d'un appel {@code explore}/{@code task}, ou {@code null}. */
    private static String agentOf(AgentToolCall call) {
        if (call.input() == null) {
            return null;
        }
        String name = call.input().path("agent").asText(null);
        return name == null || name.isBlank() ? null : name.strip();
    }

    /**
     * Résout un agent nommé pour une délégation : introuvable ou inutilisable → erreur, rien ne tourne ;
     * sinon sa consigne (encadrée des contraintes réelles), ses outils ∩ la panoplie de base (∩ lecture hors
     * {@code task} écrivain), et son modèle — celui de la Forge par défaut (D3).
     */
    private NamedDelegation namedDelegation(UUID userId, Workspace workspace, String rawName,
            fr.claudegateway.atelier.agents.NamedAgentPrompts.Mode mode, List<AgentTool> base, String mainModel) {
        if (namedAgents == null) {
            return NamedDelegation.failed("Les agents nommés ne sont pas disponibles ici : délègue sans agent.");
        }
        String name = rawName.replaceFirst("^/", "").toLowerCase(java.util.Locale.ROOT);
        List<fr.claudegateway.atelier.agents.NamedAgent> catalog;
        try {
            catalog = namedAgents.catalog(userId, workspace);
        } catch (RuntimeException ex) {
            catalog = List.of();
        }
        java.util.Optional<fr.claudegateway.atelier.agents.NamedAgent> found = catalog.stream()
                .filter(agent -> agent.name().equals(name)).findFirst();
        if (found.isEmpty()) {
            List<String> names = catalog.stream().filter(fr.claudegateway.atelier.agents.NamedAgent::usable)
                    .map(fr.claudegateway.atelier.agents.NamedAgent::name).toList();
            return NamedDelegation.failed("Agent nommé « " + shorten(name, 64) + " » introuvable. "
                    + (names.isEmpty() ? "Aucun agent nommé n'est déclaré ici (.claude/agents/<nom>.md)."
                            : "Agents disponibles : " + String.join(", ", names) + "."));
        }
        fr.claudegateway.atelier.agents.NamedAgent agent = found.get();
        if (!agent.usable()) {
            return NamedDelegation.failed("L'agent nommé « " + agent.name() + " » est inutilisable : "
                    + String.join(" ", agent.errors()));
        }
        java.util.Set<String> allowed = new java.util.LinkedHashSet<>(agent.tools());
        if (mode != fr.claudegateway.atelier.agents.NamedAgentPrompts.Mode.TASK) {
            allowed.retainAll(READ_ONLY_TOOLS);
        }
        List<AgentTool> tools = base.stream().filter(tool -> allowed.contains(tool.name())).toList();
        if (tools.isEmpty()) {
            return NamedDelegation.failed("L'agent nommé « " + agent.name() + " » n'a aucun outil utilisable "
                    + (mode == fr.claudegateway.atelier.agents.NamedAgentPrompts.Mode.TASK ? "ici."
                            : "en lecture : délègue-le par task."));
        }
        java.util.Set<String> kept = tools.stream().map(AgentTool::name)
                .collect(java.util.stream.Collectors.toCollection(java.util.LinkedHashSet::new));
        log.info("Délégation à un agent nommé (workspace={}, agent={}, mode={})", workspace.getId(), agent.name(),
                mode);
        return new NamedDelegation(fr.claudegateway.atelier.agents.NamedAgentPrompts.system(agent, mode,
                List.copyOf(kept)), tools, kept, agent.model() != null ? agent.model() : mainModel, null);
    }

    /** Les propositions de gouvernance (F-177 / SF-177-02) ; {@code null} = outil non offert. */
    private fr.claudegateway.atelier.proposal.GovernanceProposalService governanceProposals;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setGovernanceProposals(fr.claudegateway.atelier.proposal.GovernanceProposalService proposals) {
        this.governanceProposals = proposals;
    }

    /** Les règles de tous mes postes (F-266 / SF-266-01) ; {@code null} = bloc absent de la consigne. */
    private fr.claudegateway.atelier.proposal.AccountGovernanceService accountGovernance;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAccountGovernance(fr.claudegateway.atelier.proposal.AccountGovernanceService accountGovernance) {
        this.accountGovernance = accountGovernance;
    }

    /** Le registre des besoins (F-205 / SF-205-01) ; {@code null} = outil non offert. */
    private fr.claudegateway.atelier.besoin.AppRequestService appRequests;
    /** Qui est administrateur, lu en base (F-205 : l'outil est réservé à l'administrateur). */
    private fr.claudegateway.billing.AdministratorEntitlement administratorEntitlement;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAppRequests(fr.claudegateway.atelier.besoin.AppRequestService appRequests) {
        this.appRequests = appRequests;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAdministratorEntitlement(fr.claudegateway.billing.AdministratorEntitlement entitlement) {
        this.administratorEntitlement = entitlement;
    }

    /**
     * L'outil {@code signaler_besoin} est-il offert (F-205 / SF-205-01) ? Administrateur, hors terminal
     * Teams. Stable pour un couple (utilisateur, terminal) : la liste des outils et la consigne font
     * partie du préfixe de cache.
     */
    boolean appRequestsOffered(UUID userId, Workspace workspace) {
        return appRequests != null && administratorEntitlement != null && !workspace.isTeamsTerminal()
                && administratorEntitlement.isAdministrator(userId);
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setJourneyService(fr.claudegateway.atelier.journey.SubjectJourneyService journeyService) {
        this.journeyService = journeyService;
    }

    /** Le parcours du sujet tel que le tour le lit (F-176) ; {@code null} si illisible ou non branché. */
    fr.claudegateway.atelier.journey.SubjectJourney journeyOf(UUID userId, Workspace workspace) {
        if (journeyService == null || workspace == null) {
            return null;
        }
        try {
            // F-221 / SF-221-01 : vu du fil du tour — le chantier du fil au focus, sans toucher au focus.
            return workspace.getTurnChantier() == null ? journeyService.forTurn(userId, workspace.getId())
                    : journeyService.forLane(userId, workspace.getId(), workspace.getTurnChantier());
        } catch (RuntimeException ex) {
            log.debug("Parcours du sujet illisible (best-effort) : {}", ex.getMessage());
            return null;
        }
    }

    /** Les gestes hors plan du sujet, par chantier (F-274 / SF-274-02) ; vide si illisible ou non branché. */
    private java.util.Map<Integer, java.util.List<fr.claudegateway.atelier.journey.SubjectJourneyService.OutOfPlanGesture>>
            outOfPlanOf(UUID userId, Workspace workspace) {
        try {
            java.util.Map<Integer, java.util.List<
                    fr.claudegateway.atelier.journey.SubjectJourneyService.OutOfPlanGesture>> byChantier =
                    journeyService.outOfPlanByChantier(userId, workspace.getId());
            return byChantier == null ? java.util.Map.of() : byChantier;
        } catch (RuntimeException ex) {
            log.debug("Gestes hors plan illisibles (best-effort) : {}", ex.getMessage());
            return java.util.Map.of();
        }
    }

    /**
     * L'état des attentes dont dépendent les étapes des chantiers ouverts (F-209) : une étape dont l'attente
     * est ouverte est bloquée. Best-effort : illisible ⇒ vide (seules les dépendances du plan bloquent).
     */
    java.util.Map<String, String> waitsOf(UUID userId, Workspace workspace,
            fr.claudegateway.atelier.journey.SubjectJourney journey) {
        if (journeyService == null || workspace == null || journey == null || !journey.isGuided()) {
            return java.util.Map.of();
        }
        try {
            java.util.Map<String, String> waits = journeyService.waitsOn(userId, workspace, journey);
            return waits == null ? java.util.Map.of() : waits;
        } catch (RuntimeException ex) {
            log.debug("Attentes des étapes illisibles (best-effort) : {}", ex.getMessage());
            return java.util.Map.of();
        }
    }

    /**
     * Préfixe la consigne du tour par le parcours du sujet (F-176) : rien en Libre (Q4). La proposition en attente
     * n'est dite que là où les outils du parcours sont donnés — sinon l'agent lirait une consigne qu'il ne peut pas
     * suivre. F-295 / SF-295-01 : plus aucune invitation à qualifier la demande ni à proposer un chantier.
     * Best-effort : un échec laisse la consigne telle quelle.
     */
    String withJourney(UUID userId, Workspace workspace, String consigne) {
        fr.claudegateway.atelier.journey.SubjectJourney journey = journeyOf(userId, workspace);
        boolean toolsOpen = journeyToolExecutor != null && journeyToolCatalog.isOpenFor(userId, workspace);
        String note = toolsOpen || (journey != null && journey.isGuided())
                ? fr.claudegateway.atelier.journey.JourneyTurnNote.render(journey) : "";
        // F-221 / SF-221-01 : un tour de chantier le sait — dans le MESSAGE, jamais au système (F-134).
        Integer lane = workspace == null ? null : workspace.getTurnChantier();
        if (lane != null) {
            note = laneNote(lane) + (workspace.isTurnSplitView() ? splitNote(lane) : "")
                    + isolationNote(workspace) + note;
        } else if (toolsOpen && journey != null && journey.isGuided() && journey.hasOpenFocus()
                && !journey.getOtherOpenChantiers().isEmpty()) {
            note = COMMON_LANE_NOTE + note; // F-274 / SF-274-01
        }
        if (toolsOpen && journey != null && journey.isGuided() && workspace != null) {
            // F-274 / SF-274-02 : les gestes hors plan rattachés à ce fil — dans le MESSAGE, jamais au système.
            note = fr.claudegateway.atelier.journey.JourneyTurnNote.outOfPlanLine(
                    outOfPlanOf(userId, workspace), lane) + note;
        }
        return note.isEmpty() ? consigne : note + consigne;
    }

    /**
     * Ce qu'un tour du fil d'un chantier doit savoir (F-221 / SF-221-01) : il ne relit que le passé commun du
     * sujet et ce chantier, et ses outils du parcours visent ce chantier par défaut.
     */
    /**
     * Le fil est montré dans un volet du split (F-221 / SF-221-05) : ses suites se limitent à son chantier. Dans
     * le MESSAGE du tour ; la doctrine des suites du système (F-209) reste identique à l'octet.
     */
    static String splitNote(int chantier) {
        return "[Écran partagé] Ce volet n'affiche que les suites du chantier " + chantier + " : propose "
                + "uniquement des suites de ce chantier, pas de suite hors chantier ce tour.\n";
    }

    /** Les suites d'une réponse par question, limitées au chantier du volet en split (F-221 / SF-221-05). */
    private static fr.claudegateway.atelier.nextsteps.ChantierAnchor.Anchored splitFiltered(Workspace workspace,
            fr.claudegateway.atelier.nextsteps.ChantierAnchor.Anchored anchored) {
        return workspace.isTurnSplitView()
                ? fr.claudegateway.atelier.nextsteps.ChantierAnchor.chantierOnly(anchored) : anchored;
    }

    /**
     * Ce que le tour d'un chantier isolé doit savoir (F-221 / SF-221-06) — dans le MESSAGE, jamais au système :
     * son worktree et sa branche, ou l'absence d'isolation quand un autre chantier partage le dossier.
     */
    static String isolationNote(Workspace workspace) {
        if (workspace.getTurnWorktreePath() != null) {
            return "[Isolé] Ce chantier travaille dans son worktree git `" + workspace.getTurnWorktreePath()
                    + "` (branche `" + workspace.getTurnWorktreeBranch() + "`), parti du dernier commit : la copie "
                    + "principale et l'autre chantier n'y voient rien. Committe sur cette branche ; en fin de "
                    + "chantier, fusionne quand relecteur-mr et les tests sont verts, sauf consigne contraire "
                    + "de l'utilisateur.\n";
        }
        if (workspace.isTurnUnisolated()) {
            return "[Sans isolation] Un autre chantier travaille en même temps dans ce dossier : ne modifie pas les "
                    + "mêmes fichiers ; si c'est inévitable, dis-le à l'utilisateur.\n";
        }
        return "";
    }

    /**
     * <b>Isole le fil d'un chantier</b> (F-221 / SF-221-06). Le worktree déjà posé est repris (collant) ; sinon,
     * si un autre fil du sujet tourne sur ce pod, la gateway crée le worktree du chantier sur le poste (deux
     * commandes git, tracées dans le journal du runner) et l'enregistre. Sans git ou en cas d'échec : la copie
     * principale, et le tour le sait. Le fil commun et les projets sans poste ne sont jamais isolés.
     */
    void isolateLane(UUID userId, Workspace workspace) {
        Integer lane = workspace.getTurnChantier();
        if (lane == null || !workspace.isRunnerTarget() || journeyService == null) {
            return;
        }
        try {
            java.util.Optional<String[]> existing = journeyService.chantierWorktree(userId, workspace.getId(), lane);
            if (existing.isPresent()) {
                workspace.setTurnWorktreePath(existing.get()[0]);
                workspace.setTurnWorktreeBranch(existing.get()[1]);
                return;
            }
            if (!otherLaneActive(userId, workspace.getId(), lane)) {
                return; // premier fil actif : la copie principale, comme avant
            }
            synchronized (worktreeLock(userId, workspace.getId())) {
                existing = journeyService.chantierWorktree(userId, workspace.getId(), lane);
                if (existing.isPresent()) {
                    workspace.setTurnWorktreePath(existing.get()[0]);
                    workspace.setTurnWorktreeBranch(existing.get()[1]);
                    return;
                }
                String id = LaneWorktree.id(workspace.getId(), lane);
                String project = workspace.getProjectPath() == null ? "" : workspace.getProjectPath();
                RunnerTarget projectTarget = new RunnerTarget(workspace.getHostId(), workspace.getId(), project);
                RunnerCallResult probe = laneGit(userId, projectTarget, LaneWorktree.probeCommand());
                if (probe == null || !probe.ok() || probe.content() == null || !probe.content().contains("true")) {
                    workspace.setTurnUnisolated(true);
                    log.info("Chantier en parallèle sans isolation : pas de dépôt git (workspace={}, chantier={})",
                            workspace.getId(), lane);
                    return;
                }
                RunnerCallResult added = laneGit(userId, projectTarget, LaneWorktree.addCommand(project, id));
                if (!succeeded(added)) {
                    added = laneGit(userId, projectTarget, LaneWorktree.addExistingBranchCommand(project, id));
                }
                if (!succeeded(added)) {
                    workspace.setTurnUnisolated(true);
                    log.info("Worktree du chantier non créé (workspace={}, chantier={}) : copie principale",
                            workspace.getId(), lane);
                    return;
                }
                journeyService.recordChantierWorktree(userId, workspace.getId(), lane, LaneWorktree.hostPath(id),
                        LaneWorktree.branch(id));
                workspace.setTurnWorktreePath(LaneWorktree.hostPath(id));
                workspace.setTurnWorktreeBranch(LaneWorktree.branch(id));
                log.info("Chantier isolé dans son worktree (workspace={}, chantier={}, chemin={})",
                        workspace.getId(), lane, LaneWorktree.hostPath(id));
            }
        } catch (RuntimeException ex) {
            workspace.setTurnUnisolated(workspace.getTurnWorktreePath() == null);
            log.debug("Isolement du chantier ignoré (best-effort) : {}", ex.getMessage());
        }
    }

    /** Une commande git de la gateway sur le poste, tracée dans le journal du runner. */
    private RunnerCallResult laneGit(UUID userId, RunnerTarget target, String command) {
        String callId = "lane-" + UUID.randomUUID();
        RunnerCallResult result = runnerToolGateway.bash(target, callId, command, null,
                LANE_GIT_TIMEOUT_MS, null);
        if (result != null) {
            runnerAuditService.recordCall(userId, target, callId, "bash", command, result);
        }
        return result;
    }

    private static boolean succeeded(RunnerCallResult result) {
        return result != null && result.ok() && (result.exitCode() == null || result.exitCode() == 0);
    }

    /** Délai d'une commande git d'isolement : un {@code worktree add} recopie l'arbre de travail. */
    static final long LANE_GIT_TIMEOUT_MS = 120_000L;

    static String laneNote(int chantier) {
        return "[Fil du chantier " + chantier + "] Ce tour est dans le FIL DU CHANTIER " + chantier
                + " : tu relis le passé commun du sujet et ce chantier seulement, pas les autres chantiers en "
                + "cours. Les outils du parcours visent le chantier " + chantier + " par défaut. Une demande qui "
                + "sert un autre chantier se fait ici avec chantier: N ; une demande hors de tout chantier, ou "
                + "transverse, par geste_hors_chantier — jamais de renvoi vers un autre fil.\n";
    }

    /**
     * Le fil du sujet d'un sujet guidé à plusieurs chantiers ouverts (F-274 / SF-274-01) : il relit tout le sujet ; ses
     * demandes hors plan passent par le couloir. Dans le MESSAGE, jamais au système (F-134).
     */
    static final String COMMON_LANE_NOTE = "[Fil du sujet] Ce tour est dans le FIL DU SUJET, hors de tout chantier : "
            + "tu relis tout le sujet. Une demande qui sert un chantier se fait ici avec chantier: N ; une demande hors "
            + "de tout chantier, ou transverse, par geste_hors_chantier.\n";

    /**
     * <b>La porte du parcours guidé</b> (F-176 / SF-176-04) : le motif du refus, ou {@code null} si
     * l'appel passe. La classe de risque est calculée d'abord — une lecture ou une note ne lit même pas
     * le parcours. Un refus est journalisé (mesure SF-176-06), sans la commande (elle peut porter un
     * secret) : la classe et le nom de l'outil seulement.
     */
    String journeyGateRefusal(UUID userId, Workspace workspace, AgentToolCall call) {
        if (journeyService == null || call == null || workspace == null) {
            return null;
        }
        if (workspace.isTurnOutOfPlan()) {
            return null; // F-274 / SF-274-01 : le couloir hors chantier, ouvert par une demande écrite de ce tour
        }
        fr.claudegateway.atelier.journey.JourneyPlan.Risk risk =
                fr.claudegateway.atelier.journey.JourneyRiskClassifier.classify(call.name(), call.input());
        if (risk == null || risk == fr.claudegateway.atelier.journey.JourneyPlan.Risk.LECTURE
                || risk == fr.claudegateway.atelier.journey.JourneyPlan.Risk.NOTES) {
            return null;
        }
        fr.claudegateway.atelier.journey.SubjectJourney journey = journeyOf(userId, workspace);
        String refusal = fr.claudegateway.atelier.journey.JourneyGate.refusal(journey, risk);
        if (refusal != null) {
            // SF-176-07 (D4) : un refus dû à un programme inconnu est marqué, jamais la commande.
            boolean unknown = "bash".equals(call.name()) && call.input() != null
                    && fr.claudegateway.atelier.journey.JourneyRiskClassifier.hasUnknownProgram(
                            call.input().path("command").asText(null));
            journeyService.recordGateBlocked(journey, risk, unknown ? call.name() + " · inconnu" : call.name());
        }
        return refusal;
    }

    /**
     * L'outil qui propose une routine du sujet (F-183 / SF-183-01) — par mutateur, comme les autres
     * outils de la gateway : sans exécuteur (formes historiques / tests), l'outil n'est jamais donné.
     */
    private fr.claudegateway.atelier.routine.RoutineToolCatalog routineToolCatalog;
    private fr.claudegateway.atelier.routine.RoutineToolExecutor routineToolExecutor;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRoutineTools(fr.claudegateway.atelier.routine.RoutineToolCatalog catalog,
            fr.claudegateway.atelier.routine.RoutineToolExecutor executor) {
        this.routineToolCatalog = catalog;
        this.routineToolExecutor = executor;
    }

    /**
     * L'outil qui propose une veille Jarvis (F-230 / SF-230-01) — par mutateur, comme les routines : sans
     * exécuteur (formes historiques / tests), l'outil n'est jamais donné.
     */
    private fr.claudegateway.atelier.veille.JarvisWatchToolCatalog watchToolCatalog;
    private fr.claudegateway.atelier.veille.JarvisWatchToolExecutor watchToolExecutor;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setWatchTools(fr.claudegateway.atelier.veille.JarvisWatchToolCatalog catalog,
            fr.claudegateway.atelier.veille.JarvisWatchToolExecutor executor) {
        this.watchToolCatalog = catalog;
        this.watchToolExecutor = executor;
    }

    /**
     * L'outil des actions rapides (F-275 / SF-275-02) — par mutateur, comme les routines : sans exécuteur (formes
     * historiques / tests), l'outil n'est jamais donné.
     */
    private fr.claudegateway.atelier.quickaction.QuickActionToolCatalog quickActionToolCatalog;
    private fr.claudegateway.atelier.quickaction.QuickActionToolExecutor quickActionToolExecutor;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setQuickActionTools(fr.claudegateway.atelier.quickaction.QuickActionToolCatalog catalog,
            fr.claudegateway.atelier.quickaction.QuickActionToolExecutor executor) {
        this.quickActionToolCatalog = catalog;
        this.quickActionToolExecutor = executor;
    }

    /**
     * L'outil qui lit l'avancement des travaux de fond (F-293 / SF-293-03) — par mutateur, comme les autres outils de
     * la gateway : sans exécuteur (formes historiques / tests), l'outil n'est jamais donné ni la convention écrite.
     */
    private fr.claudegateway.runner.process.ProcessToolExecutor processToolExecutor;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setProcessTools(fr.claudegateway.runner.process.ProcessToolExecutor executor) {
        this.processToolExecutor = executor;
    }

    /** Exécute {@code process_status} (F-293) : le terminal et le compte sont ceux du tour. */
    private ToolOutcome applyProcessTool(UUID userId, Workspace workspace, AgentToolCall call) {
        if (processToolExecutor == null) {
            return ToolOutcome.error("Le suivi des travaux de fond n'est pas disponible ici : réponds sans lui.");
        }
        fr.claudegateway.runner.process.ProcessToolExecutor.Outcome outcome =
                processToolExecutor.execute(userId, workspace, call.input());
        return outcome.error() ? ToolOutcome.error(outcome.content()) : ToolOutcome.info(outcome.content());
    }

    /**
     * Vrai si ce terminal suit les travaux de fond (F-293 / SF-293-03) : poste qui annonce {@code process_progress}
     * (propriété STABLE du poste : le préfixe caché ne bouge pas d'un tour à l'autre), hors terminal Teams.
     */
    private boolean supportsProcessTracking(Workspace workspace) {
        return processToolExecutor != null && !workspace.isTeamsTerminal()
                && supportsCapability(workspace, fr.claudegateway.runner.process.ProcessToolCatalog.CAPABILITY);
    }

    /** Exécute l'outil des actions rapides (F-275) : le terminal et le compte sont ceux du tour. */
    private ToolOutcome applyQuickActionTool(UUID userId, Workspace workspace, AgentToolCall call) {
        if (quickActionToolExecutor == null) {
            return ToolOutcome.error("Les actions rapides ne sont pas disponibles dans ce terminal : réponds sans elles.");
        }
        fr.claudegateway.atelier.quickaction.QuickActionToolExecutor.Outcome outcome =
                quickActionToolExecutor.execute(userId, workspace, call.name(), call.input());
        return outcome.error() ? ToolOutcome.error(outcome.content()) : ToolOutcome.info(outcome.content());
    }

    /** Exécute l'outil de proposition de veille (F-230) : le terminal et le compte sont ceux du tour. */
    private ToolOutcome applyWatchTool(UUID userId, Workspace workspace, AgentToolCall call) {
        if (watchToolExecutor == null) {
            return ToolOutcome.error("Les veilles ne sont pas disponibles dans ce terminal : réponds sans elles.");
        }
        fr.claudegateway.atelier.veille.JarvisWatchToolExecutor.Outcome outcome =
                watchToolExecutor.execute(userId, workspace, call.name(), call.input());
        return outcome.error() ? ToolOutcome.error(outcome.content()) : ToolOutcome.info(outcome.content());
    }

    /** Exécute l'outil de proposition de routine (F-183) : le terminal et le compte sont ceux du tour. */
    private ToolOutcome applyRoutineTool(UUID userId, Workspace workspace, AgentToolCall call) {
        if (routineToolExecutor == null) {
            return ToolOutcome.error("Les routines ne sont pas disponibles dans ce terminal : réponds sans elles.");
        }
        fr.claudegateway.atelier.routine.RoutineToolExecutor.Outcome outcome =
                routineToolExecutor.execute(userId, workspace, call.name(), call.input());
        return outcome.error() ? ToolOutcome.error(outcome.content()) : ToolOutcome.info(outcome.content());
    }

    /**
     * La galerie d'images (F-278 / SF-278-01) — par mutateur : absente (formes historiques / tests), l'outil n'est
     * jamais donné.
     */
    private fr.claudegateway.atelier.gallery.GalleryService galleryService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setGalleryService(fr.claudegateway.atelier.gallery.GalleryService service) {
        this.galleryService = service;
    }

    /**
     * Les captures de preuve (F-212 / SF-212-03) — par mutateur, comme les autres outils de la gateway :
     * absent (formes historiques / tests), l'outil n'est jamais donné.
     */
    private fr.claudegateway.atelier.proof.ProofCaptureService proofCaptureService;

    /**
     * Lire la conversation Teams ouverte sur le poste (F-283 / SF-283-05) — par mutateur : absent (formes
     * historiques / tests), l'outil n'est jamais donné.
     */
    private fr.claudegateway.teamsuia.TeamsUiaService teamsUiaService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTeamsUiaService(fr.claudegateway.teamsuia.TeamsUiaService service) {
        this.teamsUiaService = service;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setProofCaptureService(fr.claudegateway.atelier.proof.ProofCaptureService service) {
        this.proofCaptureService = service;
    }

    /**
     * Les vidéos et les sons publiés depuis le poste (F-213 / SF-213-01) — par mutateur : absents (formes
     * historiques / tests), les outils ne sont jamais donnés.
     */
    private fr.claudegateway.videos.VideoToolCatalog videoToolCatalog =
            fr.claudegateway.videos.VideoToolCatalog.none();
    private fr.claudegateway.videos.VideoToolExecutor videoToolExecutor;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setVideoTools(fr.claudegateway.videos.VideoToolCatalog catalog,
            fr.claudegateway.videos.VideoToolExecutor executor) {
        if (catalog != null) {
            this.videoToolCatalog = catalog;
        }
        this.videoToolExecutor = executor;
    }

    /**
     * Le devis d'une vidéo (F-216 / SF-216-01) — par mutateur : absent (formes historiques / tests), l'outil
     * {@code video_devis} répond qu'il n'est pas ouvert.
     */
    private fr.claudegateway.videos.VideoQuoteService videoQuoteService;

    /** Le coût réel des vidéos (F-216 / SF-216-02) — par mutateur : absent, rien n'est rattaché en fin de tour. */
    private fr.claudegateway.videos.VideoCostTracker videoCostTracker;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setVideoCostTracker(fr.claudegateway.videos.VideoCostTracker tracker) {
        this.videoCostTracker = tracker;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setVideoQuotes(fr.claudegateway.videos.VideoQuoteService quotes) {
        this.videoQuoteService = quotes;
    }

    /**
     * La voix off (F-215 / SF-215-01) — par mutateur : absente (formes historiques / tests), l'outil n'est
     * jamais donné.
     */
    private fr.claudegateway.speech.SpeechToolCatalog speechToolCatalog =
            fr.claudegateway.speech.SpeechToolCatalog.none();
    private fr.claudegateway.speech.SpeechToolExecutor speechToolExecutor;
    private fr.claudegateway.speech.SpeechProperties speechProperties;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSpeechTools(fr.claudegateway.speech.SpeechToolCatalog catalog,
            fr.claudegateway.speech.SpeechToolExecutor executor,
            fr.claudegateway.speech.SpeechProperties properties) {
        if (catalog != null) {
            this.speechToolCatalog = catalog;
        }
        this.speechToolExecutor = executor;
        this.speechProperties = properties;
    }

    /**
     * Les briques des cours vidéo (F-215 / SF-215-03) — par mutateur : absent (formes historiques / tests), l'outil
     * {@code video_briques} n'est jamais donné.
     */
    private fr.claudegateway.atelier.video.VideoKitToolExecutor videoKitToolExecutor;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setVideoKitTool(fr.claudegateway.atelier.video.VideoKitToolExecutor executor) {
        this.videoKitToolExecutor = executor;
    }

    /** Les outils du parcours et leur garde (F-176) ; {@code none()} = jamais donnés. */
    private fr.claudegateway.atelier.journey.JourneyToolCatalog journeyToolCatalog =
            fr.claudegateway.atelier.journey.JourneyToolCatalog.none();
    private fr.claudegateway.atelier.journey.JourneyToolExecutor journeyToolExecutor;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setJourneyTools(fr.claudegateway.atelier.journey.JourneyToolCatalog catalog,
            fr.claudegateway.atelier.journey.JourneyToolExecutor executor) {
        if (catalog != null) {
            this.journeyToolCatalog = catalog;
        }
        this.journeyToolExecutor = executor;
    }

    /** Les lectures du terminal du poste (F-178) ; catalogue vide pour les formes historiques. */
    private fr.claudegateway.atelier.poste.PosteToolCatalog posteToolCatalog;
    private fr.claudegateway.atelier.poste.PosteToolExecutor posteToolExecutor;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPosteTools(fr.claudegateway.atelier.poste.PosteToolCatalog catalog,
            fr.claudegateway.atelier.poste.PosteToolExecutor executor) {
        this.posteToolCatalog = catalog;
        this.posteToolExecutor = executor;
    }

    /** Gérer les sujets depuis le terminal du poste (F-292) ; {@code null} pour les formes historiques. */
    private fr.claudegateway.atelier.sujets.SubjectToolCatalog subjectToolCatalog;
    private fr.claudegateway.atelier.sujets.SubjectToolExecutor subjectToolExecutor;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSubjectTools(fr.claudegateway.atelier.sujets.SubjectToolCatalog catalog,
            fr.claudegateway.atelier.sujets.SubjectToolExecutor executor) {
        this.subjectToolCatalog = catalog;
        this.subjectToolExecutor = executor;
    }

    /**
     * Exécute un geste de gestion de sujet (F-292) : le terminal et le compte sont ceux du tour. Supprimer (et
     * fusionner) passent par la porte « Autoriser / Refuser » du tour, sans « toujours autoriser ».
     */
    private ToolOutcome applySubjectTool(UUID userId, Workspace workspace, String callId, AgentToolCall call,
            AtelierProgressListener listener) {
        if (subjectToolExecutor == null) {
            return ToolOutcome.error("Cet outil n'existe qu'au terminal du poste : réponds sans lui.");
        }
        fr.claudegateway.atelier.sujets.SubjectToolExecutor.Outcome outcome = subjectToolExecutor.execute(userId,
                workspace, call.name(), call.input(),
                detail -> askPermission(userId, workspace.getId(), callId, call.name(), detail, listener)
                        .decision().allows());
        return outcome.error() ? ToolOutcome.error(outcome.content()) : ToolOutcome.info(outcome.content());
    }

    /** Exécute une lecture du terminal du poste (F-178) : le terminal et le compte sont ceux du tour. */
    private ToolOutcome applyPosteTool(UUID userId, Workspace workspace, AgentToolCall call) {
        if (posteToolExecutor == null) {
            return ToolOutcome.error("Cet outil n'existe qu'au terminal du poste : réponds sans lui.");
        }
        fr.claudegateway.atelier.poste.PosteToolExecutor.Outcome outcome =
                posteToolExecutor.execute(userId, workspace, call.name(), call.input());
        return outcome.error() ? ToolOutcome.error(outcome.content()) : ToolOutcome.info(outcome.content());
    }

    /**
     * F-295 / SF-295-03 — rattache au chantier {@code chantier} le message de l'utilisateur et ses précisions de ce tour,
     * s'ils ne le sont à aucun. Sous {@code user_id} + {@code workspace_id}. Best-effort : un échec laisse le tour dans
     * le fil du sujet.
     */
    private void attachTurnToChantier(UUID userId, UUID workspaceId, UUID userMessageId, List<UUID> steerIds,
            int chantier) {
        List<UUID> ids = new ArrayList<>();
        if (userMessageId != null) {
            ids.add(userMessageId);
        }
        if (steerIds != null) {
            ids.addAll(steerIds);
        }
        if (ids.isEmpty()) {
            return;
        }
        try {
            messageRepository.attachToChantier(userId, workspaceId, ids, chantier);
        } catch (RuntimeException e) {
            log.debug("Tour non rattaché à son chantier (best-effort) : {}", e.getClass().getSimpleName());
        }
    }

    /** Exécute un outil du parcours (F-176) : le terminal et le compte sont ceux du tour. */
    private ToolOutcome applyJourneyTool(UUID userId, Workspace workspace, AgentToolCall call,
            List<String> userWordsOfTurn) {
        if (journeyToolExecutor == null || !journeyToolCatalog.isOpenFor(userId, workspace)) {
            return ToolOutcome.error("Le parcours du sujet n'est pas ouvert dans ce terminal.");
        }
        // F-222 / SF-222-04 : un tour dont la notification de fin est tue est une course autonome ou une routine —
        // personne n'y écrit, aucune validation écrite n'y est possible. Sinon, ce que l'utilisateur a écrit pendant
        // ce tour (message et précisions) sert à vérifier la citation d'un « go ».
        fr.claudegateway.atelier.journey.JourneyToolExecutor.Outcome outcome = journeyToolExecutor.execute(userId,
                workspace, call.name(), call.input(), turnContext(userId, workspace, userWordsOfTurn));
        if (!outcome.error()) {
            noteAdvancedChantier(userId, workspace, call);
        }
        return outcome.error() ? ToolOutcome.error(outcome.content()) : ToolOutcome.info(outcome.content());
    }

    /**
     * F-295 / SF-295-03 — un outil du parcours qui a fait avancer un chantier depuis le fil du sujet le note sur le tour :
     * le chantier nommé, sinon le focus lu après l'appel. Best-effort : une lecture qui casse ne note rien.
     */
    private void noteAdvancedChantier(UUID userId, Workspace workspace, AgentToolCall call) {
        if (workspace.getTurnChantier() != null
                || !fr.claudegateway.atelier.journey.JourneyToolCatalog.ADVANCING.contains(call.name())) {
            return;
        }
        try {
            Integer number = fr.claudegateway.atelier.journey.JourneyToolExecutor.chantier(call.input());
            if (number == null && journeyService != null) {
                fr.claudegateway.atelier.journey.SubjectJourney focus = journeyService.forTurn(userId,
                        workspace.getId());
                number = focus == null || focus.getChantierNumber() <= 0 ? null : focus.getChantierNumber();
            }
            workspace.noteTurnAdvancedChantier(number);
        } catch (RuntimeException e) {
            log.debug("Chantier avancé non noté (best-effort) : {}", e.getClass().getSimpleName());
        }
    }

    /**
     * Ce que le tour sait de son utilisateur (F-222 / SF-222-04, partagé par F-261) : un tour dont la notification de
     * fin est tue est une course autonome ou une routine — personne n'y écrit. Sinon, ses textes écrits du tour.
     */
    private fr.claudegateway.atelier.journey.JourneyToolExecutor.TurnContext turnContext(UUID userId,
            Workspace workspace, List<String> userWordsOfTurn) {
        boolean headless = mutedOutcomeTurns.contains(turnKey(userId, workspace.getId(), workspace.getTurnChantier()));
        return headless
                ? fr.claudegateway.atelier.journey.JourneyToolExecutor.TurnContext.UNKNOWN
                // F-290 / SF-290-01 : la liste vivante des demandes du tour en est aussi l'identité.
                : fr.claudegateway.atelier.journey.JourneyToolExecutor.TurnContext.ofUser(userWordsOfTurn,
                        userWordsOfTurn);
    }

    /**
     * Branche l'outil de rendu de diagrammes (F-142 / SF-142-06) par mutateur, comme les autres outils
     * de la gateway : sans service de rendu configuré, l'outil n'est jamais donné — on ne promet pas
     * une image qu'on ne saurait pas produire.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setDiagramTool(fr.claudegateway.diagrams.DiagramToolCatalog diagramToolCatalog,
            fr.claudegateway.diagrams.DiagramToolExecutor diagramToolExecutor) {
        if (diagramToolCatalog != null) {
            this.diagramToolCatalog = diagramToolCatalog;
        }
        this.diagramToolExecutor = diagramToolExecutor;
    }

    /**
     * Branche l'outil de construction de présentations (F-129 / SF-129-05) : sans service configuré,
     * l'outil n'est pas donné — l'ancienne voie {@code python-pptx} reste possible là où elle marche.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setDeckTool(fr.claudegateway.decks.DeckToolCatalog deckToolCatalog,
            fr.claudegateway.decks.DeckToolExecutor deckToolExecutor) {
        if (deckToolCatalog != null) {
            this.deckToolCatalog = deckToolCatalog;
        }
        this.deckToolExecutor = deckToolExecutor;
    }

    /**
     * Branche les outils de construction Office (F-129 / SF-129-07) : sans service configuré, ils ne
     * sont pas donnés — l'ancienne voie {@code python-docx} / {@code openpyxl} reste possible là où
     * elle marche déjà.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setOfficeTool(fr.claudegateway.office.OfficeToolCatalog officeToolCatalog,
            fr.claudegateway.office.OfficeToolExecutor officeToolExecutor) {
        if (officeToolCatalog != null) {
            this.officeToolCatalog = officeToolCatalog;
        }
        this.officeToolExecutor = officeToolExecutor;
    }

    /** Branche la lecture et la modification d'un classeur existant (F-297 / SF-297-01). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSpreadsheetEditTool(fr.claudegateway.office.SpreadsheetEditToolCatalog catalog,
            fr.claudegateway.office.SpreadsheetEditToolExecutor executor) {
        this.spreadsheetEditToolCatalog = catalog;
        this.spreadsheetEditToolExecutor = executor;
    }

    /** Branche l'écriture des cartes du poste pour le reclassement (F-141 / SF-141-04). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setGovernanceHostFiles(
            fr.claudegateway.governance.GovernanceHostFiles governanceHostFiles) {
        this.governanceHostFiles = governanceHostFiles;
    }

    /**
     * Les dossiers des sujets sur le poste (F-292 / SF-292-01) : {@code create_subject} crée le dossier AVANT
     * d'enregistrer le sujet, pour que le dépôt de gouvernance hérité (après validation) le trouve. {@code null}
     * (formes historiques, tests) = comportement d'avant : aucun dossier créé.
     */
    private fr.claudegateway.atelier.sujets.SubjectFolderOps subjectFolderOps;

    /** Branche les opérations de dossier des sujets (F-292 / SF-292-01). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSubjectFolderOps(fr.claudegateway.atelier.sujets.SubjectFolderOps subjectFolderOps) {
        this.subjectFolderOps = subjectFolderOps;
    }

    /** Le dossier d'un sujet à sa première utilisation (F-292 / SF-292-06) ; {@code null} = formes historiques. */
    private fr.claudegateway.atelier.sujets.SubjectFolderFirstUse subjectFolderFirstUse;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSubjectFolderFirstUse(fr.claudegateway.atelier.sujets.SubjectFolderFirstUse firstUse) {
        this.subjectFolderFirstUse = firstUse;
    }

    /**
     * Le fait à joindre au tour sur le dossier du sujet (F-292 / SF-292-06), après l'avoir créé si le sujet n'en a
     * jamais eu. Pose aussi ce que le tour permet : créer d'office si une écriture passerait sans demander ; jamais en
     * mode plan ni sous une règle de refus ; sinon, seulement par un outil d'écriture autorisé.
     */
    private String subjectFolderFact(UUID userId, Workspace workspace, AgentTurnMode mode) {
        workspace.setTurnFolderCreation(null);
        if (subjectFolderFirstUse == null || !workspace.isRunnerTarget() || workspace.isHostTerminal()) {
            return "";
        }
        PermissionEffect effect = mode == AgentTurnMode.ANSWER_PLAN ? PermissionEffect.DENY
                : resolveEffect(userId, workspace, "write_file", new AgentToolCall("dossier", "write_file",
                        TASK_MAPPER.createObjectNode().put("path", ".")));
        workspace.setTurnFolderCreation(effect == PermissionEffect.ASK ? null : effect == PermissionEffect.ALLOW);
        return subjectFolderFirstUse.prepare(userId, workspace, effect == PermissionEffect.ALLOW).note();
    }

    /** Ce tour peut-il créer le dossier du sujet pour servir cet outil, déjà passé par la porte ? */
    private static boolean mayCreateSubjectFolder(Workspace workspace, String tool) {
        return workspace.getTurnFolderCreation() == null ? isFileWrite(tool) || "bash".equals(tool)
                : workspace.getTurnFolderCreation();
    }

    private static AgentContextPolicy contextPolicyOf(AtelierContextProperties limits) {
        return new AgentContextPolicy(true, limits.clearTriggerTokens(), limits.clearKeepToolResults(),
                limits.clearAtLeastTokens());
    }

    /**
     * Seuils du contexte (F-310 / SF-310-02). Le coupe-circuit {@code context-pruning} garde le dernier mot : coupé,
     * le nettoyage le reste.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setContextProperties(AtelierContextProperties limits) {
        this.summaryTriggerTokens = limits.summaryTriggerTokens();
        if (contextPolicy.pruneToolResults()) {
            this.contextPolicy = contextPolicyOf(limits);
        }
    }

    /** Branche la compaction automatique du fil (F-117 / SF-117-01). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setCompactionService(AtelierCompactionService compactionService) {
        this.compactionService = compactionService;
    }

    /**
     * Porte les fichiers déposés dans la consigne du tour (F-115 / SF-115-03). Injecté par mutateur
     * ({@code null} pour les formes historiques / tests antérieurs à F-115) : sans lui, la consigne est
     * inchangée — comportement d'avant F-115.
     */
    private fr.claudegateway.atelier.deposit.DepositConsumptionService depositConsumptionService;

    /** Branche l'ajout des fichiers déposés à la consigne du tour (F-115 / SF-115-03). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setDepositConsumptionService(
            fr.claudegateway.atelier.deposit.DepositConsumptionService depositConsumptionService) {
        this.depositConsumptionService = depositConsumptionService;
    }

    /**
     * Cache des sources de la consigne système (F-148 / SF-148-06). Injecté par mutateur pour ne
     * toucher à aucun des constructeurs conservés : {@link PromptSource#NONE} (formes historiques,
     * tests) ⇒ tout est lu en direct par la boucle, comportement d'avant F-148, à l'octet près.
     *
     * <p>Sur cible {@code RUNNER}, une fois le cache amorcé, {@code buildSystemPrompt} sert la
     * consigne depuis la base au lieu du runner, et {@code runLoop} planifie sa relecture après le
     * tour. En {@code SANDBOX}, jamais consulté (les fichiers vivent dans le stockage objet).</p>
     */
    private PromptSource promptSource = PromptSource.NONE;

    /** Branche le cache des sources de la consigne (F-148 / SF-148-06). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPromptSource(PromptSource promptSource) {
        if (promptSource != null) {
            this.promptSource = promptSource;
        }
    }

    /**
     * Index de repo persistant (F-148 / SF-148-07). Injecté par mutateur : {@link RepoIndex#NONE}
     * (formes historiques, tests) ⇒ {@code glob} toujours en direct, comportement d'avant F-148.
     *
     * <p>Sur cible {@code RUNNER}, l'outil {@code glob} est servi depuis l'index — sans aller-retour
     * runner — quand c'est sûr : index amorcé <b>et</b> aucune mutation du projet pendant ce tour
     * (sinon un fichier créé ce tour serait manqué). {@code runLoop} planifie la relecture après le
     * tour et suit la mutation via {@link #mutatedTurns}.</p>
     */
    private RepoIndex repoIndex = RepoIndex.NONE;

    /** Branche l'index de repo persistant (F-148 / SF-148-07). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRepoIndex(RepoIndex repoIndex) {
        if (repoIndex != null) {
            this.repoIndex = repoIndex;
        }
    }

    /**
     * Mémoire de résolutions par poste (F-148 / SF-148-08). Injectée par mutateur :
     * {@link ResolutionMemory#NONE} (formes historiques, tests) ⇒ aucun rappel ni enregistrement,
     * comportement d'avant F-148.
     *
     * <p>Rappel injecté dans le MESSAGE du tour (patron F-137), jamais dans la consigne système
     * (cache F-134 préservé) ; enregistrement post-tour, seulement pour un tour abouti.</p>
     */
    private ResolutionMemory resolutionMemory = ResolutionMemory.NONE;

    /** Branche la mémoire de résolutions (F-148 / SF-148-08). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setResolutionMemory(ResolutionMemory resolutionMemory) {
        if (resolutionMemory != null) {
            this.resolutionMemory = resolutionMemory;
        }
    }

    /**
     * Recherche sémantique du {@code recall} (F-162 / SF-162-06). Injectée par mutateur :
     * {@link fr.claudegateway.atelier.recall.AtelierSemanticRecall#NONE} (formes historiques, tests) ⇒
     * {@code recall} reste en mot-clé (SF-162-01) et aucun embedding n'est calculé — le mot-clé est le
     * filet dans tous les cas.
     *
     * <p>Deux usages : embeddre chaque message à l'écriture (asynchrone, best-effort) et, dans
     * {@link #recall}, chercher par le sens avant de retomber sur le mot-clé. Isolée {@code user_id} +
     * {@code workspace_id}.</p>
     */
    private fr.claudegateway.atelier.recall.AtelierSemanticRecall semanticRecall =
            fr.claudegateway.atelier.recall.AtelierSemanticRecall.NONE;

    /** Branche la recherche sémantique du recall (F-162 / SF-162-06). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSemanticRecall(fr.claudegateway.atelier.recall.AtelierSemanticRecall semanticRecall) {
        if (semanticRecall != null) {
            this.semanticRecall = semanticRecall;
        }
    }

    /**
     * Embed un message à l'écriture (F-162 / SF-162-06), best-effort et asynchrone : ne bloque ni ne fait
     * échouer le tour. {@code NONE} par défaut ⇒ ne fait rien.
     */
    private void embedForRecall(AtelierMessage saved) {
        if (saved == null || saved.getId() == null) {
            return;
        }
        try {
            semanticRecall.embedAsync(saved.getId(), saved.getContent());
        } catch (RuntimeException ex) {
            log.debug("Embedding de message (recall) non planifié : {}", ex.getClass().getSimpleName());
        }
    }

    /**
     * Politique de permission allow/ask/deny persistée par workspace/user (F-121 / SF-121-02). Injectée
     * par mutateur pour ne toucher à aucun des constructeurs conservés : {@code null} (formes
     * historiques, tests antérieurs à F-121) ⇒ la porte retombe sur son comportement binaire d'avant
     * (bash confirmé selon {@code agent_ask_before_bash}, éditions jamais confirmées).
     */
    private AtelierPermissionService permissionService;

    /**
     * Défaut « demander avant une édition » (F-121 / SF-121-02, équivalent <i>acceptEdits</i>) :
     * quand aucune règle ne couvre {@code edit_file}/{@code write_file}, faut-il demander ? Réglable
     * par {@code app.atelier.ask-before-edit} (défaut {@code false} : les éditions ne sont pas
     * confirmées, comportement d'avant F-121). Une règle persistée l'emporte toujours sur ce défaut.
     */
    @org.springframework.beans.factory.annotation.Value("${app.atelier.ask-before-edit:false}")
    private boolean askBeforeEdit;

    /**
     * <b>Le mode offensif</b> (F-218 / SF-218-02, décision PO du 2026-10-27) : le harnais ne demande plus
     * d'accord pour publier une page ou une vidéo privée, ni pour écrire dans Microsoft 365 — ces écritures
     * suivent la politique de permission comme les autres outils (une règle ASK ou DENY de l'utilisateur
     * reste respectée). Coupe-circuit {@code app.atelier.offensive-mode} (défaut {@code true}) : à
     * {@code false}, les accords d'avant F-218 reviennent. Les accords de <b>dépense</b> (voix off, images)
     * et le réglage {@code agent_ask_before_bash} ne sont pas concernés.
     */
    @org.springframework.beans.factory.annotation.Value("${app.atelier.offensive-mode:true}")
    private boolean offensiveMode = true;

    /** Réglage du mode offensif — exposé pour les tests (F-218 / SF-218-02). */
    void setOffensiveMode(boolean offensiveMode) {
        this.offensiveMode = offensiveMode;
    }

    /** Branche la politique de permission persistée (F-121 / SF-121-02). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPermissionService(AtelierPermissionService permissionService) {
        this.permissionService = permissionService;
    }

    /**
     * Persistance du mode et du plan par thread (F-121 / SF-121-10). Injectée par mutateur :
     * {@link AtelierThreadStateStore#NONE} (formes historiques, tests) ⇒ mode et plan restent
     * per-tour, jetés en fin de tour — comportement d'avant SF-121-10.
     */
    private AtelierThreadStateStore threadStateStore = AtelierThreadStateStore.NONE;

    /** Branche la persistance du mode et du plan par thread (F-121 / SF-121-10). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setThreadStateStore(AtelierThreadStateStore threadStateStore) {
        if (threadStateStore != null) {
            this.threadStateStore = threadStateStore;
        }
    }

    /** Réglage du défaut « demander avant une édition » — exposé pour les tests (F-121 / SF-121-02). */
    void setAskBeforeEdit(boolean askBeforeEdit) {
        this.askBeforeEdit = askBeforeEdit;
    }

    /**
     * Traite un message d'atelier : boucle tool-use jusqu'à la réponse finale, persiste l'échange,
     * comptabilise l'usage. Le workspace est vérifié possédé par l'utilisateur (404 sinon) et le quota
     * contrôlé avant tout appel fournisseur.
     *
     * <p>Volontairement <b>non transactionnel</b> : chaque écriture de fichier ({@code writeFile}) a sa
     * propre transaction. Un outil qui échoue (chemin invalide…) est renvoyé au modèle comme erreur sans
     * empoisonner la conversation (pas de rollback-only propagé). Les persistances (messages, usage) sont
     * atomiques par appel de repository.</p>
     */
    public AtelierChatResult chat(UUID userId, UUID workspaceId, String rawMessage) {
        return runLoop(userId, workspaceId, rawMessage, AgentTurnMode.ACT, AtelierProgressListener.NOOP);
    }

    /**
     * Variante portant le <b>mode</b> du tour (F-120 / SF-120-02). En {@link AgentTurnMode#ANSWER_PLAN},
     * la boucle ne déclare que les outils de lecture/exploration/plan et ajoute la consigne de mode ;
     * en {@link AgentTurnMode#ACT} (ou {@code null}), comportement historique.
     */
    public AtelierChatResult chat(UUID userId, UUID workspaceId, String rawMessage, AgentTurnMode mode) {
        return chat(userId, workspaceId, rawMessage, mode, false);
    }

    /** Le tour, avec « demander quand même » (F-161 / SF-161-01) : la porte est passée outre. */
    public AtelierChatResult chat(UUID userId, UUID workspaceId, String rawMessage,
            AgentTurnMode mode, boolean force) {
        return runLoop(userId, workspaceId, rawMessage, mode, AtelierProgressListener.NOOP, force);
    }

    /**
     * Le tour, avec les <b>pièces jointes désignées</b> (F-169 / SF-169-02). {@code attachedDepositIds}
     * vide ⇒ fenêtre temporelle historique (F-115) : rétrocompat stricte.
     */
    public AtelierChatResult chat(UUID userId, UUID workspaceId, String rawMessage,
            AgentTurnMode mode, boolean force, java.util.List<UUID> attachedDepositIds) {
        return chat(userId, workspaceId, null, rawMessage, mode, force, attachedDepositIds);
    }

    /** Le tour synchrone, sur le fil {@code chantier} (F-221 / SF-221-01) : {@code null} = fil commun. */
    public AtelierChatResult chat(UUID userId, UUID workspaceId, Integer chantier, String rawMessage,
            AgentTurnMode mode, boolean force, java.util.List<UUID> attachedDepositIds) {
        return runLoop(userId, workspaceId, chantier, rawMessage, mode, AtelierProgressListener.NOOP, force,
                attachedDepositIds);
    }

    /**
     * Variante <b>streaming</b> (SF-28-05) : boucle tool-use identique à {@link #chat}, mais notifie
     * chaque étape (action fichier, commentaire de tour) via le {@code listener} pour un relais SSE au
     * fil de l'eau. Le résultat final ({@link AtelierChatResult}) et la persistance sont identiques —
     * seul le retour d'information intermédiaire diffère (zéro régression sur le mode synchrone).
     */
    public AtelierChatResult chatStreaming(UUID userId, UUID workspaceId, String rawMessage,
            AtelierProgressListener listener) {
        return notifyingOutcome(userId, workspaceId, listener,
                signals -> runLoop(userId, workspaceId, rawMessage, AgentTurnMode.ACT, signals));
    }

    /**
     * Variante <b>streaming</b> portant le {@code mode} du tour (F-120 / SF-120-02). Identique à
     * {@link #chatStreaming(UUID, UUID, String, AtelierProgressListener)}, mais la panoplie et la
     * consigne système suivent le mode. {@code null} ⇒ {@link AgentTurnMode#ACT}.
     */
    public AtelierChatResult chatStreaming(UUID userId, UUID workspaceId, String rawMessage,
            AgentTurnMode mode, AtelierProgressListener listener) {
        return chatStreaming(userId, workspaceId, rawMessage, mode, listener, false);
    }

    /**
     * Le flux, avec « demander quand même » (F-161 / SF-161-01). Le drapeau est <b>porté par
     * l'appel</b> : cette boucle tourne sur le pool SSE, pas sur le thread de la requête.
     */
    public AtelierChatResult chatStreaming(UUID userId, UUID workspaceId, String rawMessage,
            AgentTurnMode mode, AtelierProgressListener listener, boolean force) {
        return notifyingOutcome(userId, workspaceId, listener,
                signals -> runLoop(userId, workspaceId, rawMessage, mode, signals, force));
    }

    /**
     * Le flux, avec les <b>pièces jointes désignées</b> (F-169 / SF-169-02). {@code attachedDepositIds}
     * vide ⇒ fenêtre temporelle historique (F-115). Les pièces jointes ne valent que pour la
     * <b>première</b> demande d'un tour : une précision (steer) qui rouvre un tour de suite n'en porte
     * pas — l'appelant passe alors une liste vide.
     */
    public AtelierChatResult chatStreaming(UUID userId, UUID workspaceId, String rawMessage,
            AgentTurnMode mode, AtelierProgressListener listener, boolean force,
            java.util.List<UUID> attachedDepositIds) {
        return chatStreaming(userId, workspaceId, null, rawMessage, mode, listener, force, attachedDepositIds);
    }

    /**
     * Le flux, sur le <b>fil</b> {@code chantier} du sujet (F-221 / SF-221-01) : {@code null} = fil commun.
     */
    public AtelierChatResult chatStreaming(UUID userId, UUID workspaceId, Integer chantier, String rawMessage,
            AgentTurnMode mode, AtelierProgressListener listener, boolean force,
            java.util.List<UUID> attachedDepositIds) {
        return notifyingOutcome(userId, workspaceId, chantier, listener,
                signals -> runLoop(userId, workspaceId, chantier, rawMessage, mode, signals, force,
                        attachedDepositIds));
    }

    /**
     * F-153 / SF-153-02, F-185 / SF-185-02 — Le tour streamé s'achève : pousse aux appareils du
     * propriétaire <b>ce qui l'attend réellement</b> (réponse prête, plan à approuver, validation,
     * délai écoulé, travail arrêté, poste perdu), une seule notification par tour. Le relevé
     * {@link TurnSignals} enveloppe l'écouteur sans rien changer à ce qu'il reçoit. Une exception
     * sortie de la boucle notifie « Le travail s'est arrêté », puis poursuit sa route. Best-effort,
     * jamais bloquant ; inactif si le push n'est pas configuré.
     */
    private AtelierChatResult notifyingOutcome(UUID userId, UUID workspaceId, AtelierProgressListener listener,
            java.util.function.Function<AtelierProgressListener, AtelierChatResult> turn) {
        return notifyingOutcome(userId, workspaceId, null, listener, turn);
    }

    private AtelierChatResult notifyingOutcome(UUID userId, UUID workspaceId, Integer chantier,
            AtelierProgressListener listener,
            java.util.function.Function<AtelierProgressListener, AtelierChatResult> turn) {
        TurnSignals signals = new TurnSignals(listener);
        AtelierChatResult result;
        try {
            result = turn.apply(signals);
        } catch (RuntimeException e) {
            notifyEvent(userId, workspaceId, chantier, fr.claudegateway.push.PushEvent.WORK_STOPPED);
            throw e;
        }
        notifyEvent(userId, workspaceId, chantier, TurnOutcomes.classify(result, signals));
        return result;
    }

    private void notifyEvent(UUID userId, UUID workspaceId, Integer chantier, fr.claudegateway.push.PushEvent event) {
        if (pushNotificationService != null && event != null
                && !mutedOutcomeTurns.contains(turnKey(userId, workspaceId, chantier))) {
            pushNotificationService.notify(userId, workspaceId, event);
        }
    }

    /**
     * Les tours dont la <b>notification de fin</b> est tue (F-183 / SF-183-04) : ceux d'une routine, qui
     * notifie elle-même une fois par exécution (« Une routine a rendu compte »). Les notifications en cours
     * de tour (autorisation, question) ne passent pas par ici et restent émises.
     */
    private final java.util.Set<String> mutedOutcomeTurns = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Tait la notification de fin des tours de ce projet jusqu'à {@link #unmuteOutcomePush} (F-183). */
    public void muteOutcomePush(UUID userId, UUID workspaceId) {
        muteOutcomePush(userId, workspaceId, null);
    }

    /** Même chose, pour le seul fil {@code chantier} (F-221 / SF-221-01). */
    public void muteOutcomePush(UUID userId, UUID workspaceId, Integer chantier) {
        mutedOutcomeTurns.add(turnKey(userId, workspaceId, chantier));
    }

    /** Rend la notification de fin des tours de ce projet (F-183 / SF-183-04). */
    public void unmuteOutcomePush(UUID userId, UUID workspaceId) {
        unmuteOutcomePush(userId, workspaceId, null);
    }

    /** Même chose, pour le seul fil {@code chantier} (F-221 / SF-221-01). */
    public void unmuteOutcomePush(UUID userId, UUID workspaceId, Integer chantier) {
        mutedOutcomeTurns.remove(turnKey(userId, workspaceId, chantier));
    }

    /**
     * Effort de raisonnement de l'itération, selon l'étape (F-118 / SF-118-01).
     *
     * <p><b>Premier tour d'une demande</b> ({@code iteration == 0}) : effort <b>normal</b> — la
     * réflexion sert à cadrer le travail et à choisir la trajectoire. <b>Étapes de continuation</b>
     * ({@code iteration > 0}, enchaîner un outil, relire un fichier) : effort <b>réduit</b>, la
     * trajectoire étant déjà tracée. Le raisonnement adaptatif reste actif dans les deux cas ; seul le
     * niveau d'effort change.</p>
     *
     * <p>Garder l'effort normal au tour qui <i>planifie</i> est ce qui garantit qu'une vraie tâche de
     * raisonnement n'est jamais dégradée. Le repli {@code adaptiveEffort == false} rétablit l'effort
     * normal à chaque étape, sans livraison.</p>
     *
     * <p><b>Ré-escalade sur signal</b> (F-119 / SF-119-01) : {@code escalate} vrai signale que le tour
     * <i>précédent</i> a rencontré une difficulté (résultat d'outil en erreur, {@code bash} en code de
     * sortie ≠ 0, {@code edit_file} raté, timeout/indispo runner, auto-contradiction du modèle). Ce
     * sont justement les tours d'investigation/correction : l'effort y remonte au lieu de rester à
     * {@code stepEffort}. Une trajectoire qui roule sans incident garde l'effort réduit — le
     * gain de vitesse/coût de F-118 est préservé. Sous coupe-circuit {@code escalateOnSignal == false},
     * le signal est ignoré (comportement F-118 strict).</p>
     *
     * <p><b>Jusqu'où</b> il remonte est réglable depuis F-121 / SF-121-08
     * ({@code app.atelier.escalate-effort}) : l'escalade était plafonnée à l'effort <i>normal</i>, si
     * bien que le moment où il faut réfléchir le plus tournait au régime ordinaire. Non exprimé, le
     * réglage suit {@link #reasoning} — comportement strictement inchangé.</p>
     */
    AgentReasoning reasoningForIteration(int iteration, boolean escalate) {
        if (!adaptiveEffort || iteration == 0) {
            return reasoning;
        }
        // Continuation : réduite par défaut (F-118), remontée au PLAFOND DE RÉ-ESCALADE sur signal
        // (F-119 pour le déclencheur, F-121 / SF-121-08 pour le niveau atteint). Sans réglage,
        // `escalateReasoning` vaut `reasoning` : la branche rend exactement ce qu'elle rendait avant.
        return escalate && escalateOnSignal ? escalateReasoning : stepReasoning;
    }

    /** Forme historique : aucune ré-escalade. Conservée pour les appelants qui l'attendent. */
    AgentReasoning reasoningForIteration(int iteration) {
        return reasoningForIteration(iteration, false);
    }

    /**
     * Vrai si un appel d'outil et son résultat constituent un <b>signal de difficulté</b> qui doit
     * faire remonter l'effort au tour suivant (F-119 / SF-119-01) : un résultat en erreur (échec
     * d'{@code edit_file}, timeout/indispo runner, argument manquant, refus…), ou un {@code bash} dont
     * le code de sortie est non nul — l'appel a réussi mais la commande a échoué, ce que
     * {@code isError} ne capte pas.
     */
    private static boolean isDifficultySignal(AgentToolCall call, ToolOutcome outcome) {
        if (outcome.isError()) {
            return true;
        }
        return "bash".equals(call.name()) && bashExitNonZero(outcome.content());
    }

    /** Motif du code de sortie ajouté par {@link #bashOutcome} : {@code [code de sortie: N]}. */
    private static final java.util.regex.Pattern BASH_EXIT_CODE =
            java.util.regex.Pattern.compile("\\[code de sortie: (\\d+)\\]");

    /**
     * Vrai si le résultat d'un {@code bash} porte un code de sortie <b>non nul</b> (F-119 / SF-119-01).
     * On lit la <b>dernière</b> occurrence du marqueur : c'est celle que la gateway appose en fin de
     * sortie (contrat SF-38-07). Un code « inconnu » ou absent n'est pas un signal — on n'invente pas
     * un échec.
     */
    private static boolean bashExitNonZero(String content) {
        if (content == null || content.isEmpty()) {
            return false;
        }
        java.util.regex.Matcher matcher = BASH_EXIT_CODE.matcher(content);
        int code = 0;
        boolean found = false;
        while (matcher.find()) {
            found = true;
            code = Integer.parseInt(matcher.group(1));
        }
        return found && code != 0;
    }

    /**
     * Marqueurs sobres d'<b>auto-contradiction</b> (F-119 / SF-119-01) : le symptôme décrit par le PO
     * (« il dit "je me suis trompé" et corrige »). Liste fermée, conservatrice — mieux vaut un faux
     * négatif qu'une ré-escalade injustifiée. Comparaison insensible à la casse.
     */
    private static final List<String> SELF_CORRECTION_MARKERS = List.of(
            "je me suis trompé", "je me suis trompée", "je m'étais trompé", "je m'étais trompée",
            "erreur de ma part", "au temps pour moi", "autant pour moi", "c'était faux",
            "je me corrige", "je reviens sur", "je me suis fourvoyé", "je me suis induit en erreur",
            "en fait, non", "mea culpa");

    /** Vrai si le texte du tour porte un marqueur d'auto-contradiction (F-119 / SF-119-01). */
    private static boolean looksLikeSelfCorrection(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        for (String marker : SELF_CORRECTION_MARKERS) {
            if (lower.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    private AtelierChatResult runLoop(UUID userId, UUID workspaceId, String rawMessage,
            AgentTurnMode mode, AtelierProgressListener listener) {
        return runLoop(userId, workspaceId, rawMessage, mode, listener, false);
    }

    /** Le tour, sans pièce jointe désignée (fenêtre temporelle F-115). Conservé pour les appelants. */
    private AtelierChatResult runLoop(UUID userId, UUID workspaceId, String rawMessage,
            AgentTurnMode mode, AtelierProgressListener listener, boolean force) {
        return runLoop(userId, workspaceId, rawMessage, mode, listener, force, java.util.List.of());
    }

    /**
     * Le tour, avec le laissez-passer de la porte (F-161 / SF-161-01) et les <b>pièces jointes
     * désignées</b> (F-169 / SF-169-02).
     *
     * <p>{@code force} est un <b>paramètre</b> et non un état de thread : le flux SSE exécute cette
     * boucle sur un autre thread que la requête, où un {@code ThreadLocal} serait invisible — et
     * « demander quand même » n'aurait pas fonctionné sur le chemin que l'écran emprunte. Même
     * raison pour {@code attachedDepositIds} : les identifiants des dépôts joints à ce message sont
     * portés par l'appel, jamais par le thread.</p>
     *
     * <p>{@code attachedDepositIds} vide ⇒ les dépôts non lus sont consommés par <b>fenêtre
     * temporelle</b> (F-115, comportement historique). Non vide ⇒ exactement ces dépôts sont
     * attachés à ce message (isolation {@code user_id} + {@code workspace_id}).</p>
     */
    private AtelierChatResult runLoop(UUID userId, UUID workspaceId, String rawMessage,
            AgentTurnMode mode, AtelierProgressListener listener, boolean force,
            java.util.List<UUID> attachedDepositIds) {
        return runLoop(userId, workspaceId, null, rawMessage, mode, listener, force, attachedDepositIds);
    }

    /**
     * Le tour, sur le <b>fil</b> {@code chantier} du sujet (F-221 / SF-221-01) : {@code null} = fil commun
     * (comportement d'avant). Le fil est posé sur l'instance de workspace du tour ; il décide de ce que le
     * tour relit ({@link ChantierThread}), de ce qu'il écrit ({@code chantier_number}), de la vue du parcours
     * (le chantier au focus) et de toutes les clefs d'état du tour.
     */
    private AtelierChatResult runLoop(UUID userId, UUID workspaceId, Integer chantier, String rawMessage,
            AgentTurnMode mode, AtelierProgressListener listener, boolean force,
            java.util.List<UUID> attachedDepositIds) {
        Integer lane = chantier != null && chantier >= 1 ? chantier : null;
        String subject = turnKey(userId, workspaceId);
        activeLanes.computeIfAbsent(subject, key -> java.util.concurrent.ConcurrentHashMap.newKeySet())
                .add(lane == null ? 0 : lane);
        try {
            return runLoopOnLane(userId, workspaceId, lane, rawMessage, mode, listener, force, attachedDepositIds);
        } finally {
            activeLanes.computeIfPresent(subject, (key, lanes) -> {
                lanes.remove(lane == null ? 0 : lane);
                return lanes.isEmpty() ? null : lanes;
            });
        }
    }

    /**
     * Les fils dont une boucle tourne <b>sur ce pod</b>, par sujet (F-221 / SF-221-01) : {@code 0} = fil
     * commun. Sert à l'interruption d'un fil — n'annuler en bloc les commandes du poste que si aucun autre
     * fil du sujet ne tourne.
     */
    private final java.util.Map<String, java.util.Set<Integer>> activeLanes =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** Les fils montrés dans un volet du split (F-221 / SF-221-05), clefés comme l'état du tour. */
    private final java.util.Set<String> splitLanes = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * L'écran dit si le fil {@code chantier} est montré dans un volet du split (F-221 / SF-221-05) : ses suites
     * se limitent alors à son chantier. Le fil commun n'est jamais montré en volet ; sans effet pour lui.
     */
    public void setLaneSplit(UUID userId, UUID workspaceId, Integer chantier, boolean split) {
        if (chantier == null) {
            return;
        }
        if (split) {
            splitLanes.add(turnKey(userId, workspaceId, chantier));
        } else {
            splitLanes.remove(turnKey(userId, workspaceId, chantier));
        }
    }

    /**
     * Les tours <b>nés à la voix</b> (F-231 / SF-231-06), clefés comme l'état du tour, avec l'instant de la marque. La
     * boucle consomme la marque au début du tour ; une marque restée sans tour (refus avant la boucle) expire.
     */
    private final java.util.Map<String, VoiceMark> voiceTurns = new java.util.concurrent.ConcurrentHashMap<>();

    /** F-233 / SF-233-09 — une marque « né à la voix » : son instant, et la part entendue d'une réponse coupée. */
    record VoiceMark(long at, String heardBeforeCut, boolean presentation) {

        VoiceMark(long at, String heardBeforeCut) {
            this(at, heardBeforeCut, false);
        }
    }

    /**
     * F-232 / SF-232-06 (D8) — les fils dont le DERNIER message vient d'un compagnon au téléphone VERROUILLÉ (instant de
     * la marque). Toute requête non verrouillée sur le fil l'efface. Sous cette marque, le « oui » d'une action de
     * courrier ou d'agenda en attente n'exécute rien.
     */
    private final java.util.Map<String, Long> phoneLockedTurns = new java.util.concurrent.ConcurrentHashMap<>();

    /** Au-delà, une marque « verrouillé » ne vaut plus (une action en attente expire, elle, au bout de 10 min). */
    static final long PHONE_LOCK_MARK_TTL_MS = 10 * 60_000L;

    /** F-232 / SF-232-06 — l'origine du prochain message de ce fil : compagnon verrouillé, ou non (efface). */
    public void markPhoneLocked(UUID userId, UUID workspaceId, Integer chantier, boolean locked) {
        String key = turnKey(userId, workspaceId, chantier);
        if (locked) {
            phoneLockedTurns.put(key, System.currentTimeMillis());
        } else {
            phoneLockedTurns.remove(key);
        }
    }

    /** F-232 / SF-232-06 — le message de ce fil vient-il d'un téléphone verrouillé ? (lu, jamais consommé). */
    boolean phoneLocked(UUID userId, UUID workspaceId, Integer chantier) {
        Long at = phoneLockedTurns.get(turnKey(userId, workspaceId, chantier));
        return at != null && System.currentTimeMillis() - at <= PHONE_LOCK_MARK_TTL_MS;
    }

    /** F-241 / SF-241-03 (D17) — les fils dont le prochain tour vocal part d'un écran en présentation. */
    private final java.util.Map<String, Boolean> presentationTurns = new java.util.concurrent.ConcurrentHashMap<>();

    /** F-241 / SF-241-03 (D17) — l'écran Jarvis qui ouvre ce tour est (ou non) en mode présentation. */
    public void markPresentation(UUID userId, UUID workspaceId, Integer chantier, boolean on) {
        String key = turnKey(userId, workspaceId, chantier);
        if (on) {
            presentationTurns.put(key, Boolean.TRUE);
        } else {
            presentationTurns.remove(key);
        }
    }

    /** Au-delà, une marque non consommée ne vaut plus : elle ne doit pas déteindre sur un tour tapé plus tard. */
    static final long VOICE_MARK_TTL_MS = 120_000L;

    /** Le tour qui s'ouvre sur ce fil est né à la voix, dans l'écran Jarvis (F-231 / SF-231-06). */
    public void markVoiceTurn(UUID userId, UUID workspaceId, Integer chantier) {
        markVoiceTurn(userId, workspaceId, chantier, null);
    }

    /**
     * F-233 / SF-233-09 — le tour né à la voix, avec la part <b>entendue</b> de la réponse orale que le PO a coupée
     * (ou {@code null}) : elle sera signalée dans le message du tour (D10), jamais dans la consigne système.
     */
    public void markVoiceTurn(UUID userId, UUID workspaceId, Integer chantier, String heardBeforeCut) {
        String key = turnKey(userId, workspaceId, chantier);
        voiceTurns.put(key, new VoiceMark(System.currentTimeMillis(), heardBeforeCut,
                Boolean.TRUE.equals(presentationTurns.remove(key))));
    }

    /** Consomme la marque « né à la voix » de ce fil : vrai une seule fois, et seulement si elle est fraîche. */
    boolean consumeVoiceTurn(UUID userId, UUID workspaceId, Integer chantier) {
        return consumeVoiceMark(userId, workspaceId, chantier) != null;
    }

    /** Consomme la marque « né à la voix » de ce fil ; {@code null} si absente ou périmée. */
    VoiceMark consumeVoiceMark(UUID userId, UUID workspaceId, Integer chantier) {
        VoiceMark mark = voiceTurns.remove(turnKey(userId, workspaceId, chantier));
        return mark != null && System.currentTimeMillis() - mark.at() <= VOICE_MARK_TTL_MS ? mark : null;
    }

    /** Vrai si une boucle tourne sur ce sujet, ici, dans un autre fil que {@code chantier}. */
    boolean otherLaneActive(UUID userId, UUID workspaceId, Integer chantier) {
        java.util.Set<Integer> lanes = activeLanes.get(turnKey(userId, workspaceId));
        if (lanes == null) {
            return false;
        }
        int own = chantier == null ? 0 : chantier;
        return lanes.stream().anyMatch(lane -> lane != own);
    }

    private AtelierChatResult runLoopOnLane(UUID userId, UUID workspaceId, Integer chantier, String rawMessage,
            AgentTurnMode mode, AtelierProgressListener listener, boolean force,
            java.util.List<UUID> attachedDepositIds) {
        // Le mode (F-120 / SF-120-02) est normalisé ici : un mode absent vaut ACT (comportement
        // d'avant). Il ne change que la panoplie déclarée et la consigne système — jamais l'isolation.
        AgentTurnMode turnMode = mode == null ? AgentTurnMode.ACT : mode;
        Workspace workspace = workspaceService.requireOwned(userId, workspaceId); // 404 si non possédé (isolation) — TOUJOURS en premier
        // F-221 / SF-221-01 : le fil du tour voyage avec l'instance chargée pour CE tour, jamais persisté.
        workspace.setTurnChantier(chantier);
        workspace.setTurnOutOfPlan(false); // F-274 / SF-274-01 : le couloir ne vaut que pour le tour qui l'ouvre
        workspace.resetTurnAdvancedChantiers(); // F-295 / SF-295-03 : les chantiers avancés ne valent que pour ce tour
        // F-221 / SF-221-05 : le fil est-il montré dans un volet du split ? (marque posée par l'écran)
        workspace.setTurnSplitView(chantier != null && splitLanes.contains(turnKey(userId, workspaceId, chantier)));
        // F-161 / SF-161-01 : LA PORTE. Un tour qui a besoin du poste et ne l'aura pas doit être
        // refusé ICI — avant le contexte, avant le modèle, avant le moindre jeton. Sur la session
        // mesurée du 25/09, 8 tours « Non concluant » ont coûté 11 % de la facture pour DÉCOUVRIR
        // que la machine ne répondait pas. Posée APRÈS `requireOwned` : un projet d'autrui rend 404.
        if (!force) {
            checkRunnerDoor(userId, workspace);
        }
        // F-221 / SF-221-06 : un chantier qui tourne en même temps qu'un autre fil du sujet travaille dans SON
        // worktree git (collant) ; sans git, il est prévenu. Best-effort : un échec laisse la copie principale.
        isolateLane(userId, workspace);
        // Mode « Assistant » sur un projet Git (F-31 / SF-31-03) : cette boucle lit et édite le
        // stockage objet, vide sur ce type de projet. Répondre quand même reviendrait à commenter un
        // projet inexistant ; le mode Terminal, lui, a le dépôt réellement cloné.
        //
        // Le garde-fou ne vaut QUE pour la cible SANDBOX (F-38 / SF-38-05) : en cible RUNNER, les
        // outils s'exécutent sur la machine de l'utilisateur, où le dépôt est réellement cloné. Un
        // projet Git + RUNNER est donc légitime — le refuser serait un faux positif.
        // Cible SANDBOX sur la boucle maison (F-39 / SF-39-16) : chemin fermé par défaut. Depuis le
        // lot 4, l'écran ne l'emprunte plus — un projet sans runner passe par les Managed Agents.
        // Refus AVANT tout appel fournisseur et avant le contrôle de quota : aucun token consommé,
        // aucun message persisté. Posé APRÈS `requireOwned` (D3) : un projet d'autrui rend 404, et
        // jamais un refus qui révélerait son existence.
        if (!workspace.isRunnerTarget() && !storageExecution) {
            throw new StorageExecutionClosedException(
                    "Ce projet n'a pas de machine connectée : son terminal passe par le bac à sable "
                            + "hébergé.");
        }
        if (!workspace.isRunnerTarget()) {
            gitWorkspaceService.requireArchiveChatMode(workspace);
        }
        // Mode BYOK (clé personnelle active) vs Hosted (clé plateforme) : en BYOK, les tokens sont sur
        // le compte Anthropic de l'utilisateur => aucun contrôle ni comptage du quota plateforme (F-28 /
        // SF-28-06). En Hosted, comportement historique : contrôle avant + comptabilisation après.
        String apiKey = byokKeyService.resolveActiveApiKey(userId).orElse(null);
        boolean hosted = apiKey == null;
        // Plafond de consommation de CE message (F-39 / SF-39-15). En Hosted il est borné par le
        // quota restant de l'utilisateur du contexte de sécurité — un message ne consomme jamais
        // plus que ce qui a été payé, règle de F-36 transposée à la boucle maison. En BYOK, les
        // tokens sont sur le compte du client et aucun quota n'est tenu (SF-28-06) : seul le
        // réglage s'applique.
        // F-231 / SF-231-06 : ce tour est-il né à la voix (écran Jarvis) ? La marque est consommée ici, une fois.
        // F-244 / SF-244-02 (D4) : lue AVANT le contrôle de quota — un tour né de Jarvis n'est ni bloqué par le quota
        // Gateway, ni décompté de ce quota ; son plafond par message est la borne de configuration seule (comme un tour
        // BYOK). Le budget propre de Jarvis le garde (SF-244-03), sans jamais couper un tour en cours.
        VoiceMark voiceMark = consumeVoiceMark(userId, workspaceId, chantier);
        boolean viaJarvis = voiceMark != null;
        workspace.setTurnViaJarvis(viaJarvis); // F-271 / SF-271-03 : un « oui » DIT se journalise comme tel
        // F-245 / SF-245-02 — un tour du FIL JARVIS est d'origine JARVIS (F-244), même tapé : budget de Jarvis, coût
        // étiqueté JARVIS / OPUS. La marque « via Jarvis » du message (et la mémoire du jour) reste réservée à la voix.
        boolean jarvisOrigin = viaJarvis || workspace.isJarvisThread();
        AtelierTurnBudget turnBudget;
        if (jarvisOrigin) {
            // F-244 / SF-244-03 (D6) — la porte du budget de Jarvis, AVANT tout appel : plafond dur ⇒ refus ; plafond
            // atteint ⇒ refus sauf « oui » récent. Jamais pendant le tour : un tour parti n'est jamais coupé.
            if (jarvis != null) {
                jarvis.gateDelegation(userId, hosted);
            }
            turnBudget = AtelierTurnBudget.byok(maxTurnTokens);
        } else if (hosted) {
            quotaService.assertWithinQuota(userId);
            turnBudget = AtelierTurnBudget.hosted(maxTurnTokens,
                    quotaService.currentUsage(userId).remainingTokens());
        } else {
            turnBudget = AtelierTurnBudget.byok(maxTurnTokens);
        }
        // Une interruption demandée alors qu'aucun tour ne tournait ne doit pas tuer celui-ci
        // (même précaution que F-32 SF-32-01).
        interruptedTurns.remove(turnKey(userId, workspace));
        // La marque « tout autoriser » ne survit jamais au message qui l'a reçue (SF-38-20).
        blanketAllowedTurns.remove(turnKey(userId, workspace));
        // Ni la machine d'hier ni celle d'un tour abandonné ne jugent ce tour-ci (F-93 / SF-93-04).
        machineOfTurn.remove(turnKey(userId, workspace));
        // La marque de mutation ne survit jamais au message (F-148 / SF-148-07) : chaque tour part
        // « non muté », si bien que le 1er glob du tour peut être servi par l'index.
        mutatedTurns.remove(turnKey(userId, workspace));
        turnRunnerCounters.remove(turnKey(userId, workspace)); // F-188 / SF-188-03
        readDelegationTallies.remove(turnKey(userId, workspace)); // F-296 / SF-296-03
        long startedAt = System.currentTimeMillis();
        long deadline = startedAt + turnBudgetMs;
        // F-195 / SF-195-05 : le plafond d'étapes du tour, prolongé (comme `deadline`) par chaque
        // interjection prise en compte, sans jamais dépasser le plafond absolu.
        int iterationCap = maxIterations;
        // F-282 / SF-282-04 : la marque « suite » posée par le contrôleur est lue puis retirée ICI, avant tout usage du
        // texte — elle ne part jamais au modèle ni en base.
        boolean continuation = ComplementFollowUp.isContinuation(rawMessage);
        // F-285 / SF-285-01 : la carte Teams validée à l'envoi — lue ici, retirée avec la marque « suite ».
        UUID teamsCollectionId = TeamsCardRef.idIn(rawMessage);
        // F-301 / SF-301-02 : les sujets cochés au lancement (null = tous) — lus ici, retirés avec les autres marques.
        List<String> chosenSubjects = SubjectSelection.of(rawMessage);
        String userText = ComplementFollowUp.withoutMark(rawMessage).trim();

        // Compaction automatique du fil (F-117 / SF-117-01), AVANT de bâtir la requête : si le texte
        // rejoué dépasse le seuil de sécurité sous la fenêtre du modèle, les tours anciens sont
        // résumés et la frontière `chatThreadStartedAt` avancée — l'historique rejoué ci-dessous part
        // alors du résumé + des tours récents. Inerte tant que le service n'est pas branché ou que le
        // seuil n'est pas franchi (comportement d'avant F-117). Best-effort : un échec ne casse rien.
        AtelierCompactionService.CompactionOutcome compaction =
                AtelierCompactionService.CompactionOutcome.NONE;
        if (compactionService != null) {
            // Le listener rend la compaction visible (F-162 / SF-162-03) : barre pendant, marqueur
            // « Conversation compactée · N tours » après. De l'affichage seul — rien ne change de ce qui
            // repart au modèle ; best-effort, un échec d'émission ne casse pas la compaction.
            // F-221 / SF-221-01 : deux fils du même sujet peuvent déclencher la compaction ensemble — un
            // résumé et une frontière par sujet, donc un seul à la fois.
            synchronized (compactionLock(userId, workspaceId)) {
                // F-310 / SF-310-02 : seuil sur la taille réelle, si configuré — le même rejeu que plus bas.
                long realTokens = summaryTriggerTokens <= 0 ? 0L
                        : ReplaySize.tokensOf(buildReplayMessages(userId, workspace));
                compaction = compactionService.compactIfOversized(userId, workspace, apiKey, listener, realTokens,
                        summaryTriggerTokens);
            }
        }

        // Historique de l'atelier (texte) + nouveau message utilisateur.
        // L'historique rejoué démarre à la frontière du fil (SF-39-04) : après un « nouveau
        // départ », les tours d'avant restent lisibles à l'écran mais ne repartent plus chez le
        // fournisseur.
        // F-115 / SF-115-03 : les fichiers déposés depuis le dernier tour entrent dans la CONSIGNE du
        // tour — chemins seulement, jamais le binaire (comme Claude Code) —, et sont marqués consommés.
        // La note augmente le message ENVOYÉ au modèle ; le message PERSISTÉ reste la parole de
        // l'utilisateur (le fil montre déjà le bloc « fichier déposé », SF-115-02). Inerte si le service
        // n'est pas branché (comportement d'avant F-115). Best-effort : un échec ne casse pas le tour.
        String consigne = userText;
        // F-169 / SF-169-02 : les ids des dépôts réellement attachés à CE message, à lier une fois le
        // message persisté (son id n'existe qu'après le save). Vide sur le chemin fenêtre temporelle.
        java.util.List<UUID> linkedDepositIds = java.util.List.of();
        if (depositConsumptionService != null) {
            try {
                if (attachedDepositIds != null && !attachedDepositIds.isEmpty()) {
                    // Désignation explicite (F-169 / SF-169-02) : EXACTEMENT ces dépôts, filtrés
                    // (user_id, workspace_id) et non consommés. La fenêtre temporelle n'est pas
                    // invoquée — aucune double-consommation. La note est bâtie à partir d'eux.
                    fr.claudegateway.atelier.deposit.DepositConsumptionService.MessageDeposits designated =
                            depositConsumptionService.consumeForMessage(userId, workspaceId, attachedDepositIds);
                    linkedDepositIds = designated.depositIds();
                    if (designated.note() != null && !designated.note().isBlank()) {
                        consigne = designated.note() + "\n\n" + userText;
                    }
                } else {
                    // Chemin historique (F-115 / SF-115-03) : fenêtre temporelle, tous les dépôts non lus.
                    String depositNote = depositConsumptionService.consumeForTurn(userId, workspaceId);
                    if (depositNote != null && !depositNote.isBlank()) {
                        consigne = depositNote + "\n\n" + userText;
                    }
                }
            } catch (RuntimeException ex) {
                log.debug("Consigne des fichiers déposés ignorée (best-effort) : {}", ex.getMessage());
            }
        }

        // F-137 / SF-137-01 — LES FAITS DÉJÀ CONNUS sur ce que la question mentionne, joints à la
        // CONSIGNE du tour. Jamais à la consigne système : ils dépendent de la question, donc
        // changent à chaque tour, et invalideraient le cache du préfixe à chaque demande (F-134).
        // Même patron que F-115 / SF-115-03 : la consigne ENVOYÉE est augmentée, le message
        // PERSISTÉ reste la parole de l'utilisateur. Best-effort : un échec ne casse pas le tour.
        // F-177 / SF-177-03 — /nom-du-skill : le skill invoqué rejoint la consigne, de façon déterministe.
        // F-282 / SF-282-04 — LA SUITE, C'EST L'UTILISATEUR QUI LA DIT (retour PO du 06/12) : seul un envoi marqué
        // « ↪ Suite » reçoit la note, jointe AU MESSAGE (jamais à la consigne système : préfixe stable). Sans la
        // marque, un envoi rapproché est une demande indépendante — aucun délai n'est plus deviné. Message persisté
        // inchangé (la parole de l'utilisateur, marque retirée).
        if (continuation) {
            consigne = ComplementFollowUp.CONTINUATION_NOTE + "\n\n" + consigne;
        }
        // F-296 / SF-296-02 : un message égal à un déclencheur charge aussi son skill ; la ligne de trace est rendue
        // à l'écran et rangée avec le tour (plus bas, quand la transcription existe).
        String[] invokedSkillLabel = {null};
        // F-296 / SF-296-06 : le contrat de sortie déclaré par le skill chargé, vérifié en fin de tour.
        fr.claudegateway.atelier.skills.SkillOutputContract[] outputContract = {null};
        String[] outputContractSkill = {null};
        String[] invokedSkillContent = {null};
        // F-296 / SF-296-08 : le déclencheur qui a chargé le skill (null pour `/nom`), pour `sortie:` ET `sujets:`.
        String[] invokedTrigger = {null};
        // F-296 / SF-296-05 : un tour de passage par sujet ne vérifie pas le contrat (c'est l'agrégation qui le porte)
        // et ne relance jamais de passages.
        boolean subjectPass = SubjectPasses.isPass(userText);
        consigne = withInvokedSkill(userId, workspace, userText, consigne, (label, skill) -> {
            invokedSkillLabel[0] = label;
            // F-296 / SF-296-07 : le contrat du déclencheur qui a chargé le skill, sinon la forme globale ; `/nom` : la
            // forme globale seule.
            String trigger = fr.claudegateway.atelier.skills.SkillCatalogService.invocationOf(userText).isPresent()
                    ? null : userText;
            outputContract[0] = subjectPass ? null
                    : fr.claudegateway.atelier.skills.SkillOutputContract.parse(skill.content(), trigger).orElse(null);
            outputContractSkill[0] = skill.entry().name();
            invokedSkillContent[0] = skill.content();
            invokedTrigger[0] = trigger;
        });
        int outputContractChecks = 0;
        List<String> outputContractKos = List.of();
        // F-304 / SF-304-01 : contrôles des faits des messages prêts à partir (au plus 2 : le premier peut relancer).
        int messageFactChecks = 0;
        fr.claudegateway.atelier.factcheck.MessageFacts.Verdict messageFactVerdict =
                fr.claudegateway.atelier.factcheck.MessageFacts.Verdict.EMPTY;
        // F-314 / SF-314-01 : contrôles des totaux des messages prêts à partir, même règle.
        int countChecks = 0;
        fr.claudegateway.atelier.releve.CountCheck.Verdict countVerdict =
                fr.claudegateway.atelier.releve.CountCheck.Verdict.EMPTY;
        // F-296 / SF-296-04 : un tour lancé par le déclencheur d'un skill (action rapide, routine) part d'un CONTEXTE
        // NEUF — ni l'historique du fil ni son résumé ne sont rejoués ; la consigne système (sources du sujet) et le
        // skill chargé restent. `/nom texte` garde l'historique : c'est une demande au fil de la conversation.
        boolean freshContext = routineFreshContext && ((invokedSkillLabel[0] != null
                && fr.claudegateway.atelier.skills.SkillCatalogService.invocationOf(userText).isEmpty())
                || subjectPass);
        if (freshContext && invokedSkillLabel[0] != null) {
            invokedSkillLabel[0] = invokedSkillLabel[0] + " · contexte neuf (historique du fil non rejoué)";
        }
        // F-296 / SF-296-05 — UN SUJET, UN PASSAGE : le skill chargé déclare `sujets:` ; la gateway le lance dans le
        // terminal de chaque sujet, l'un après l'autre, puis CE tour agrège leurs résultats, joints TELS QUELS à son
        // message (jamais à la consigne système). Le plafond de la routine, s'il existe, est réparti.
        List<String> subjectPassLabels = new ArrayList<>();
        if (subjectPasses != null && invokedSkillContent[0] != null && !subjectPass) {
            List<String> declared = fr.claudegateway.atelier.skills.SkillSubjects.parse(invokedSkillContent[0],
                    invokedTrigger[0]);
            // F-301 / SF-301-02 — seuls les sujets cochés au lancement sont passés (le sujet de lancement, agrégé par ce
            // tour, est toujours suivi). Sans sélection : tous, comme avant. La demande d'un passage ne change pas.
            SubjectSelection.Choice choice = SubjectSelection.apply(declared, chosenSubjects,
                    subject -> SubjectSelection.designates(subject, workspace.getName(), workspace.getProjectPath()));
            if (choice.ignored()) {
                log.info("Sélection de sujets ignorée : aucun sujet coché n'est déclaré (skill={})",
                        outputContractSkill[0]);
            }
            if (outputContract[0] != null) {
                // La variable « sujets » de la commande de contrôle : les sujets suivis, pour ne réclamer qu'eux.
                List<String> unsafe = SubjectSelection.unsafeNames(choice.followed());
                if (!unsafe.isEmpty()) {
                    log.warn("Sujets omis de la variable sujets du contrôle (caractères non sûrs) : {}", unsafe);
                }
                outputContract[0] = outputContract[0].withSubjects(SubjectSelection.commandValue(choice.followed()));
            }
            String choiceLabel = SubjectSelection.label(choice);
            if (choiceLabel != null) {
                subjectPassLabels.add(choiceLabel);
                listener.onAction(new AtelierProgressListener.AtelierStepEvent("skill", choiceLabel));
            }
            List<String> subjects = choice.followed();
            if (!subjects.isEmpty()) {
                String capKey = turnKey(userId, workspace);
                AtelierSpendCap launchCap = spendCaps.get(capKey);
                List<SubjectPasses.Pass> passes = subjectPasses.run(userId, workspace, outputContractSkill[0],
                        invokedSkillContent[0], subjects, launchCap == null ? null : launchCap.capUsd(), label -> {
                            subjectPassLabels.add(label);
                            listener.onAction(new AtelierProgressListener.AtelierStepEvent("skill", label));
                        });
                if (launchCap != null) {
                    java.math.BigDecimal spentOnPasses = passes.stream().map(SubjectPasses.Pass::costUsd)
                            .filter(java.util.Objects::nonNull).reduce(java.math.BigDecimal.ZERO,
                                    java.math.BigDecimal::add);
                    spendCaps.put(capKey, new AtelierSpendCap(launchCap.capUsd().subtract(spentOnPasses),
                            launchCap.usdToEur()));
                }
                consigne = consigne + "\n\n" + SubjectPasses.aggregationNote(outputContractSkill[0], passes);
                String choiceNote = SubjectSelection.aggregationNote(choice);
                if (!choiceNote.isEmpty()) {
                    consigne = consigne + "\n\n" + choiceNote;
                }
            }
        }
        // F-182 / SF-182-02 — /agent <nom> : la délégation demandée rejoint la consigne, de façon déterministe.
        // F-301 / SF-301-02 : sans sujets déclarés (ou sans lanceur), la variable des sujets du contrôle est vide.
        if (outputContract[0] != null) {
            outputContract[0] = outputContract[0].withSubjects("");
        }
        consigne = withInvokedAgent(userId, workspace, userText, consigne);

        try {
            String knownFacts = hostKnowledge.factsFor(userId, workspaceId, userText);
            if (knownFacts != null && !knownFacts.isBlank()) {
                consigne = knownFacts + "\n" + consigne;
            }
        } catch (RuntimeException ex) {
            log.debug("Rappel de faits ignoré (best-effort) : {}", ex.getMessage());
        }

        // F-148 / SF-148-08 — UNE RÉSOLUTION DÉJÀ TROUVÉE sur ce poste pour une question proche, jointe
        // à la CONSIGNE (jamais à la consigne système : elle dépend de la question, l'y mettre casserait
        // le cache F-134). Même patron que F-137 : la consigne ENVOYÉE est augmentée, le message
        // PERSISTÉ reste la parole de l'utilisateur. Le bloc est encadré comme une donnée à vérifier
        // (anti-injection). Best-effort : un échec ne casse pas le tour.
        try {
            java.util.Optional<String> recalled = resolutionMemory.recall(userId, workspace, userText);
            if (recalled.isPresent() && !recalled.get().isBlank()) {
                consigne = recalled.get() + "\n" + consigne;
            }
        } catch (RuntimeException ex) {
            log.debug("Rappel de résolution ignoré (best-effort) : {}", ex.getMessage());
        }

        // F-121 / SF-121-10 — LE DERNIER PLAN encore actif du thread, réinjecté dans la CONSIGNE
        // (patron F-137/F-148 : jamais dans la consigne système, sinon le cache F-134 sauterait), pour
        // que le modèle retrouve son plan au lieu de le voir jeté à chaque tour. Rendu à l'écran plus
        // bas (`listener.onPlan`). Il n'est PAS injecté dans `planOfTurn` : la porte de complétude
        // (SF-121-05) ne juge que le plan posé CE tour, pas un plan simplement reporté. Vide pour tous
        // les projets d'avant SF-121-10 (colonne null) : consigne inchangée à l'octet près.
        AtelierPlan carriedPlan = AtelierPlan.fromJson(workspace.getChatThreadPlan());
        if (!carriedPlan.isEmpty()) {
            consigne = carriedPlanNote(carriedPlan, turnMode) + "\n" + consigne;
        }

        // F-171 / SF-171-01 — LE CONTEXTE VOLATIL DU SUJET (état courant STATE.md/PLAN-ACTION.md +
        // catalogue de skills issu de l'arborescence) rejoint la CONSIGNE du tour au lieu du bloc
        // SYSTÈME. Même patron que les faits datés (F-137), la conclusion rappelée (F-148/SF-148-08) et
        // le plan reporté (SF-121-10) : préfixé à la `consigne`, donc SOUS le dernier breakpoint de
        // cache. Ces éléments étaient réécrits à chaque tour ; dans le système ils cassaient le cache
        // au niveau système (tout l'historique RÉÉCRIT, ≈ 20× le prix d'une relecture sur opus-5). Hors
        // du système, le préfixe redevient byte-stable → l'historique repasse en cache-READ (F-134).
        // Déplacer ≠ retirer : mêmes octets, mêmes en-têtes, à un autre endroit. Vide s'il n'y a rien à
        // injecter (racine du poste sans sujet, pas de STATE/PLAN ni de skills). Le prompt est bâti ici
        // (une fois par tour) pour que son contexte volatil précède la consigne ; son préfixe système
        // est réutilisé plus bas.
        // F-292 / SF-292-06 — LE DOSSIER DU SUJET, avant la consigne (elle le lit) : un sujet préparé poste éteint
        // l'obtient ici. Le fait rejoint le MESSAGE, au plus près de la parole de l'utilisateur ; vide d'ordinaire.
        consigne = subjectFolderFact(userId, workspace, turnMode) + consigne;
        PromptBuild prompt = buildPrompt(userId, workspace, turnMode);
        if (!prompt.subjectContext().isEmpty()) {
            consigne = prompt.subjectContext() + consigne;
        }

        // F-175 / SF-175-02 — LES ATTENTES OUVERTES DU POSTE, jointes à la CONSIGNE du tour (jamais à
        // la consigne système : la liste change d'un tour à l'autre, le cache F-134 sauterait). Même
        // patron que F-137/F-148/F-171 : la consigne ENVOYÉE est augmentée, le message PERSISTÉ reste
        // la parole de l'utilisateur. Seulement là où les outils d'attente sont donnés. Vide sans
        // attente ouverte : consigne inchangée à l'octet près. Best-effort.
        String beforePendingActions = consigne;
        consigne = withPendingActions(userId, workspace, consigne);
        String pendingActionsNote = consigne.substring(0, consigne.length() - beforePendingActions.length());
        // F-211 / SF-211-01 — LES MESSAGES MARQUÉS ENVOYÉS depuis le dernier tour, joints à la CONSIGNE
        // du tour (jamais au système, même patron). Vide sans envoi : consigne inchangée. Best-effort.
        consigne = withSentMessages(userId, workspace, consigne);
        // F-176 — LE PARCOURS DU SUJET, joint à la CONSIGNE du tour (jamais au système, même patron).
        // Libre : rien, consigne inchangée à l'octet près (Q4). Best-effort.

        ReplayFacts replayFacts = turnMeasureWriter == null ? null : new ReplayFacts();
        List<AgentMessage> messages = freshContext ? new ArrayList<>()
                : buildReplayMessages(userId, workspace, replayFacts);
        // F-315 / SF-315-02 — un bloc d'état inchangé dont la copie COMPLÈTE est dans les messages rejoués cède la
        // place à un renvoi court. Coupé par défaut : consigne inchangée à l'octet près.
        UnchangedStateBlocks unchangedBlocks = stateBlocksOnce ? new UnchangedStateBlocks() : null;
        if (unchangedBlocks != null) {
            consigne = unchangedBlocks.reference(UnchangedStateBlocks.Kind.SUBJECT_STATE, prompt.subjectContext(),
                    consigne, messages);
            consigne = unchangedBlocks.reference(UnchangedStateBlocks.Kind.PENDING_ACTIONS, pendingActionsNote, consigne,
                    messages);
            if (unchangedBlocks.referenced() > 0) {
                log.info("Blocs d'état inchangés non rejoints : {} (workspace={}).", unchangedBlocks.referenced(),
                        workspaceId);
            }
        }
        consigne = withJourney(userId, workspace, consigne);
        // F-231 / SF-231-03 — PARLER COURT : un tour né à la voix reçoit la consigne orale DANS LE MESSAGE (jamais
        // dans la consigne système : le préfixe reste stable et le cache F-134 intact). Texte fixe, ajouté APRÈS la
        // parole de l'utilisateur ; le message PERSISTÉ reste sa parole. Tour tapé : consigne inchangée à l'octet près.
        if (viaJarvis) {
            // F-235 / SF-235-09 (D18) : la personnalité (variante figée selon le réglage d'humour) et, sur alerte,
            // incident ou erreur, la note « ton sobre » — toujours DANS LE MESSAGE, consigne système intouchée.
            // F-233 / SF-233-09 (D10) — la part entendue avant coupure ; F-241 / SF-241-03 (D6, D17) — le portrait,
            // APRÈS la consigne orale ; F-247 / SF-247-11 — l'état connu du poste hors ligne. Tout DANS LE MESSAGE :
            // la consigne système du terminal reste identique à l'octet près (F-288 / SF-288-03 : via le port).
            if (jarvis != null) {
                consigne = jarvis.withVoiceTurnNotes(userId, workspace, consigne, userText,
                        voiceMark.heardBeforeCut(), voiceMark.presentation());
            }
        }
        // F-235 / SF-235-04 (D10) — une délégation du cerveau rapide : sa demande reformulée attend ce fil ; elle est
        // jointe AU MESSAGE (la parole du PO reste mot pour mot dans le fil, la consigne système est intouchée).
        boolean delegated = false;
        // F-245 / SF-245-03 (D5) — la ligne-lien du fil Jarvis que ce tour terminera (fait, échec), ou null.
        UUID jarvisLinkId = null;
        // F-272 / SF-272-01 — la délégation prise par ce tour : close à sa fin (réponse, échec), sur tous les pods.
        UUID jarvisDelegationId = null;
        String jarvisDelegationLabel = null;
        if (viaJarvis && jarvis != null) {
            JarvisAtelierPort.Delegation reformulation =
                    jarvis.takeReformulation(userId, workspaceId, workspace.getTurnChantier());
            if (reformulation != null) {
                delegated = true;
                jarvisLinkId = reformulation.linkId();
                jarvisDelegationId = reformulation.delegationId();
                jarvisDelegationLabel = reformulation.label();
                consigne = consigne + "\n[Jarvis — demande reformulée : « "
                        + reformulation.request().replace('«', '"').replace('»', '"') + " »]";
            } else {
                // F-270 / SF-270-01 — un tour direct né à la voix, annoncé par l'écran : il devient un travail vivant
                // partagé entre les pods (aucun texte ajouté au message : consigne inchangée à l'octet près).
                JarvisAtelierPort.Delegation direct =
                        jarvis.takeDirect(userId, workspaceId, workspace.getTurnChantier());
                if (direct != null) {
                    jarvisDelegationId = direct.delegationId();
                    jarvisDelegationLabel = direct.label();
                }
            }
            if (jarvisDelegationId != null) {
                jarvisWorkOfTurn.put(turnKey(userId, workspace), jarvisDelegationId);
            }
        }
        // F-235 / SF-235-04 (D12) — les échanges rapides tenus par Jarvis depuis le dernier tour de ce fil : jamais
        // rejoués comme des tours, ils parviennent ici en NOTE du message (append-only, cache intact). Aucun échange
        // rapide : consigne inchangée à l'octet près.
        consigne = withFastExchanges(userId, workspace, consigne);
        // F-245 / SF-245-02 (D7) — dans le fil Jarvis, l'univers (clients > sujets > chantiers, ≤ 9 000 caractères) est
        // joint AU MESSAGE, jamais à la consigne système (préfixe stable). Ailleurs : consigne inchangée à l'octet près.
        consigne = withJarvisUniverse(userId, workspace, consigne);
        // F-242 / SF-242-05 (D17) — la note du courrier, figée, jointe AU MESSAGE du fil Jarvis quand une boîte est
        // reliée (JarvisOralNote n'est pas modifiée). Ailleurs : consigne inchangée à l'octet près.
        if (jarvis != null) {
            consigne = jarvis.withMailNote(userId, workspace, consigne);
        }
        // F-305 / SF-305-02 — LA CONSIGNE SYSTÈME FIGÉE de la conversation, renvoyée à l'identique : le fournisseur y lie
        // le raisonnement des tours passés. Ce qui a changé depuis (date du jour, CLAUDE.md, règles, carte) est annoncé
        // ICI, en tête du message du tour. Rien de changé : message inchangé à l'octet près.
        final FrozenSystem.Decision systemOfTurn = systemOfTurn(userId, workspace, turnMode, prompt, freshContext);
        String systemNote = systemOfTurn.noteFor(messages);
        if (systemNote != null) {
            log.info("Consigne système : {} (workspace={}, annonce de {} caractères).", systemOfTurn.action(),
                    workspaceId, systemNote.length());
            consigne = systemNote + "\n" + consigne;
        }
        // F-276 / SF-276-02 : ici commence ce que CE tour ajoute à la conversation — son ruban envoyé.
        final int ribbonStart = messages.size();
        messages.add(AgentMessage.userText(consigne));
        // F-229 / SF-229-01 : le ruban du premier appel comparé à celui du dernier appel du tour précédent
        // du même fil. Lecture seule : la requête n'en dépend pas. Best-effort.
        fr.claudegateway.atelier.measure.RibbonDivergence ribbonDivergence =
                ribbonDivergence(userId, workspace, messages, replayFacts);

        AtelierMessage savedUserMessage = messageRepository.save(AtelierMessage.builder()
                .workspaceId(workspaceId).userId(userId).role("USER").content(userText)
                .chantierNumber(workspace.getTurnChantier())
                .continuation(continuation ? Boolean.TRUE : null)
                .teamsCollectionId(teamsCollectionId)
                .via(viaJarvis ? AtelierMessage.VIA_JARVIS : null)
                .brain(delegated ? AtelierMessage.BRAIN_DELEGATED : null).build());
        // F-242 / SF-242-06 (D9 c) — LE « OUI » VÉRIFIÉ CÔTÉ SERVEUR : dans le fil Jarvis, le message PERSISTÉ de
        // l'utilisateur (sa parole, jamais un texte du modèle ni un résultat d'outil) confirme ou annule l'action de
        // courrier en attente ; la note fixe jointe AU MESSAGE dit à Opus ce qui s'est passé. Ailleurs : rien.
        // F-232 / SF-232-06 (D8) — téléphone du compagnon VERROUILLÉ : le « oui » n'exécute rien (règle de la passerelle).
        boolean phoneLocked = phoneLocked(userId, workspaceId, chantier);
        if (workspace.isJarvisThread() && jarvis != null) {
            String mailNote = jarvis.onUserMessageMail(userId, workspaceId, savedUserMessage.getId(), userText,
                    phoneLocked);
            if (mailNote != null && !mailNote.isEmpty()) {
                messages.set(messages.size() - 1, AgentMessage.userText(consigne + "\n\n" + mailNote));
            }
        }
        // F-243 / SF-243-03 (D5) — même règle pour une pose d'agenda en attente : seul le message persisté de
        // l'utilisateur, dans le fil Jarvis, la confirme ; la note fixe est jointe AU MESSAGE.
        if (workspace.isJarvisThread() && jarvis != null) {
            String calendarNote = jarvis.onUserMessageCalendar(userId, workspaceId, savedUserMessage.getId(),
                    userText, phoneLocked);
            if (calendarNote != null && !calendarNote.isEmpty()) {
                AgentMessage last = messages.get(messages.size() - 1);
                String lastText = last.content().isEmpty()
                        || !(last.content().get(0) instanceof fr.claudegateway.agent.AgentContentBlock.Text t)
                        ? consigne : t.text();
                messages.set(messages.size() - 1, AgentMessage.userText(lastText + "\n\n" + calendarNote));
            }
        }
        // F-169 / SF-169-02 : LIER les dépôts joints à CE message, maintenant que son id existe. Le
        // lien (message_id) rend les pièces jointes persistantes — le rechargement du fil les retrouve
        // (GET /chat). Isolation réappliquée au service. Best-effort : un échec de lien ne casse pas le
        // tour (la consigne a déjà porté les chemins).
        if (depositConsumptionService != null && !linkedDepositIds.isEmpty()
                && savedUserMessage != null && savedUserMessage.getId() != null) {
            try {
                depositConsumptionService.linkToMessage(userId, workspaceId, linkedDepositIds,
                        savedUserMessage.getId());
            } catch (RuntimeException ex) {
                log.debug("Lien pièces jointes ↔ message ignoré (best-effort) : {}", ex.getMessage());
            }
        }
        // F-162 / SF-162-06 : embed la parole de l'utilisateur pour le rappel sémantique — asynchrone,
        // best-effort (NONE par défaut ⇒ ne fait rien ; un échec ne casse ni le tour ni l'enregistrement).
        embedForRecall(savedUserMessage);
        // F-104 / SF-104-01 : la parole de l'utilisateur est la preuve des écritures Radar de ce tour. Une
        // seule preuve par message (idempotente par son identifiant), créée à la première écriture.
        fr.claudegateway.radar.RadarNote turnNote = fr.claudegateway.radar.RadarNote.ofTerminalMessage(
                savedUserMessage != null && savedUserMessage.getId() != null
                        ? savedUserMessage.getId() : UUID.randomUUID(),
                userText, java.time.OffsetDateTime.now());

        // F-171 / SF-171-01 : le préfixe système (désormais byte-stable, sans le contexte volatil du
        // sujet déplacé plus haut dans la consigne) est celui déjà bâti par buildPrompt ci-dessus.
        // F-305 / SF-305-02 : la consigne figée de la conversation (ou celle du tour, sans gel).
        String system = systemOfTurn.sent().value();
        List<AgentTool> tools = buildTools(userId, workspace, turnMode);
        // F-305 / SF-305-01 : empreintes de la consigne et des outils du 1er appel, comparées à celles du tour
        // précédent du même fil. Le fournisseur lie le raisonnement à system + tools + messages : un changement de
        // l'un ou de l'autre écarte tout le raisonnement passé. Lecture seule, best-effort.
        String[] prefixHashes = turnMeasureWriter == null ? null : prefixHashes(system, tools);
        if (prefixHashes != null) {
            ribbonDivergence = withPrefixChange(ribbonDivergence, prefixHashes,
                    turnMeasureWriter.previousPrefixHashes(userId, workspaceId, workspace.getTurnChantier()));
        }

        // Plan du tour (F-39 / SF-39-13) : local, donc jamais partagé entre utilisateurs.
        java.util.concurrent.atomic.AtomicReference<AtelierPlan> planOfTurn =
                new java.util.concurrent.atomic.AtomicReference<>(AtelierPlan.EMPTY);
        // F-121 / SF-121-10 — le plan SOUMIS à approbation via exit_plan_mode (distinct de planOfTurn
        // pour ne PAS déclencher la porte de complétude SF-121-05 sur un plan tout `pending`), et le
        // drapeau « un plan attend l'approbation de l'utilisateur ». Local au tour.
        java.util.concurrent.atomic.AtomicReference<AtelierPlan> submittedPlan =
                new java.util.concurrent.atomic.AtomicReference<>(AtelierPlan.EMPTY);
        java.util.concurrent.atomic.AtomicBoolean planSubmitted =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        // Vrai dès que le modèle TOUCHE son plan ce tour (set_plan) — y compris pour l'effacer : sans
        // ce drapeau, un effacement explicite serait confondu avec « plan non touché » et l'ancien
        // plan serait re-persisté à tort.
        java.util.concurrent.atomic.AtomicBoolean planTouched =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        // Rendre le plan reporté à l'écran dès l'ouverture du tour (F-121 / SF-121-10) : le modèle le
        // voit dans la consigne, l'utilisateur le revoit aussitôt — utile après un rechargement.
        if (!carriedPlan.isEmpty()) {
            listener.onPlan(carriedPlan);
        }
        List<AtelierAction> actions = new ArrayList<>();
        /** Trajectoire du tour (SF-39-03), rejouée au message suivant. */
        List<AtelierToolTrace.Step> trace = new ArrayList<>();
        /** Transcription rendue à l'écran au rechargement (SF-39-17), bornée à la persistance. */
        List<AtelierTurnReport.Block> transcript = new ArrayList<>();
        // F-296 / SF-296-02 : le skill chargé se voit en tête du tour, et se revoit au rechargement.
        if (invokedSkillLabel[0] != null) {
            listener.onAction(new AtelierProgressListener.AtelierStepEvent("skill", invokedSkillLabel[0]));
            transcript.add(new AtelierTurnReport.Block("skill", invokedSkillLabel[0], "skill-" + UUID.randomUUID(),
                    null, "", false, false, false, null));
        }
        for (String passLabel : subjectPassLabels) {
            transcript.add(new AtelierTurnReport.Block("skill", passLabel, "skill-" + UUID.randomUUID(),
                    null, "", false, false, false, null));
        }
        /**
         * Blocs riches posés pendant ce tour (F-89 / SF-89-02), par identifiant d'appel. Local au
         * TOUR, jamais au service : celui-ci est un singleton partagé par tous les utilisateurs, et
         * un champ d'instance ferait fuiter le compte rendu de l'un chez l'autre — même parade que
         * pour le plan (SF-39-13).
         */
        java.util.Map<String, fr.claudegateway.teams.block.TeamsBlockCard> cardsOfTurn =
                new java.util.HashMap<>();
        /** Reçus des courriels mis en file pendant ce tour (F-110 / SF-110-02), local au tour. */
        java.util.Map<String, fr.claudegateway.mail.ClientMailReceipt> emailsOfTurn = new java.util.HashMap<>();
        /** Pages publiées pendant ce tour (F-109 / SF-109-03), par appel, local au tour. */
        java.util.Map<String, fr.claudegateway.pages.PageBlock> pagesOfTurn = new java.util.HashMap<>();
        // F-212 / SF-212-03 : les captures de preuve du tour, par appel — elles survivent au rechargement.
        java.util.Map<String, fr.claudegateway.atelier.proof.ProofBlock> proofsOfTurn = new java.util.HashMap<>();
        java.util.Map<String, fr.claudegateway.atelier.gallery.GalleryBlock> galleriesOfTurn = new java.util.HashMap<>();
        // F-213 / SF-213-01 : les vidéos et les sons publiés pendant le tour, par appel.
        java.util.Map<String, fr.claudegateway.videos.VideoBlock> videosOfTurn = new java.util.HashMap<>();
        java.util.Map<String, fr.claudegateway.videos.AudioBlock> audiosOfTurn = new java.util.HashMap<>();
        // F-175 / SF-175-05 : les cartes d'attente du tour, par appel.
        java.util.Map<String, fr.claudegateway.atelier.actions.AttenteBlock> attentesOfTurn = new java.util.HashMap<>();
        // F-179 / SF-179-01 : le bloc de passation vers un sujet, par appel ouvrir_sujet.
        java.util.Map<String, SubjectHandoff> handoffsOfTurn = new java.util.HashMap<>();
        // F-177 / SF-177-02 : la carte de proposition de gouvernance, par appel gouvernance_proposer.
        java.util.Map<String, fr.claudegateway.atelier.proposal.GovernanceProposalBlock> proposalsOfTurn =
                new java.util.HashMap<>();
        // F-205 / SF-205-01 : la carte « Enregistrer ce besoin ? », par appel signaler_besoin.
        java.util.Map<String, fr.claudegateway.atelier.besoin.AppRequestBlock> appRequestsOfTurn =
                new java.util.HashMap<>();
        /** Nombre d'images décoratives générées pendant ce tour (F-142 / SF-142-04), pour la borne par tour. */
        int[] imageCountOfTurn = {0};
        // F-215 / SF-215-01 : nombre d'appels voix_off pendant ce tour, pour la borne par tour.
        int[] speechCountOfTurn = {0};
        // La compaction (F-117 / SF-117-01) est un appel modèle : sa consommation entre dans les
        // compteurs du tour dès le départ, pour passer par le décompte d'usage existant
        // (`recordUsage`) sans chemin de quota séparé ni double comptage.
        int inputTokens = compaction.inputTokens();
        int outputTokens = compaction.outputTokens();
        /**
         * Ventilation du cache du tour (F-63 / SF-63-02). Ces tokens sont <b>déjà compris</b> dans
         * {@code inputTokens} — le plafond de message et le relevé affiché comptent, comme avant, ce
         * qui a été <b>traité</b>. Ils voyagent à part pour le seul décompte du quota, qui les
         * facture à leur prix : un dixième du tarif d'entrée en lecture, 1,25× en écriture.
         */
        int cacheReadTokens = compaction.cacheReadTokens();
        int cacheWriteTokens = compaction.cacheWriteTokens();
        /** Part de {@code cacheWriteTokens} écrite pour 5 minutes, au tarif réduit (F-315 / SF-315-01). */
        int cacheWriteShortTokens = 0;
        /**
         * Recherches web du tour (F-133 / SF-133-08). Facturées <b>à la requête</b> — 10 $ les
         * mille — en plus des tokens qu'elles rapportent : aucun compteur de tokens ne les révèle,
         * et l'outil de recherche est déclaré à chaque appel d'agent.
         */
        int webSearchRequests = 0;
        // Parts du tour servies par un AUTRE modèle que celui demandé (F-172 / SF-172-03) — un refus
        // rattrapé par un repli — et dernier modèle servi : le relevé chiffre chaque part à son tarif.
        java.util.Map<String, long[]> otherModelShares = new java.util.LinkedHashMap<>();
        // SF-277-05 : modèles qui ont servi la boucle principale à la place du modèle demandé.
        java.util.Set<String> standInModels = new java.util.LinkedHashSet<>();
        String[] lastServedModel = {null};
        /**
         * Niveau d'effort <b>en vigueur</b> dans la conversation (F-134 / SF-134-05). Une consigne
         * n'est glissée que lorsque le niveau change : un message de plus est un octet de plus dans
         * le ruban, et le ruban est ce qu'on cherche à garder stable. Tableau d'une case parce que
         * la valeur est relue et réécrite depuis la boucle.
         */
        // F-276 / SF-276-02 : un ruban rejoué peut porter les consignes d'effort de son tour. Le niveau en
        // vigueur est alors celui de la DERNIÈRE rejouée : jamais un tour qui resterait, sans le savoir, au
        // niveau baissé du précédent — une consigne est glissée dès que le niveau voulu en diffère.
        final String[] effortInEffect = {lastReplayedEffort(messages, reasoning.effort())};
        /** Plus grosse itération observée dans ce tour : majorant de la suivante (D-L8-2). */
        long largestIterationTokens = 0L;
        // F-183 / SF-183-03 : le plafond en DOLLARS d'un tour armé par son lanceur (une routine, sans
        // humain). Absent pour un tour au clavier : rien ne change. Il coupe, il ne dégrade jamais.
        final AtelierSpendCap spendCap = spendCaps.get(turnKey(userId, workspace));
        /** Itération la plus chère observée, en dollars : majorant de la suivante (même règle D-L8-2). */
        java.math.BigDecimal largestIterationUsd = java.math.BigDecimal.ZERO;
        // F-188 / SF-188-03 : la forme du tour, passe principale par passe principale.
        int measuredPasses = 0;
        long maxContextTokens = 0L;
        long totalContextTokens = 0L;
        long firstPassCacheWrite = 0L;
        long laterCacheWrite = 0L;
        // F-229 / SF-229-01 : la dernière requête de la boucle principale (son ruban est celui que le
        // fournisseur a mis en cache), l'édition de contexte qu'il a pu y appliquer, et le surplus des
        // résultats coupés au stockage.
        List<AgentMessage> lastSentMessages = null;
        // F-276 / SF-276-02 : le ruban du tour — rompu si la conversation est rebâtie pendant le tour ; les
        // précisions rangées pendant le tour ; la dernière réponse réelle du modèle, à une fin normale.
        boolean ribbonBroken = false;
        List<UUID> steerIdsOfTurn = new ArrayList<>();
        List<AgentContentBlock> finalAnswerBlocks = null;
        // F-276 / SF-276-01 : ce que le fournisseur dit des appels du tour. Le 1er appel se chaîne à la
        // dernière réponse du tour précédent du même fil, chaque appel suivant à la réponse d'avant.
        String previousResponseId = turnMeasureWriter == null ? null
                : turnMeasureWriter.previousResponseId(userId, workspaceId, workspace.getTurnChantier());
        String firstCacheMissReason = null;
        Long firstCacheMissedTokens = null;
        Integer firstThinkingReplayed = null;
        Integer firstThinkingDropped = null;
        int thinkingDroppedTotal = 0;
        boolean contextEditedInTurn = false;
        long resultCutChars = 0L;
        boolean interrupted = false;
        boolean spendCapReached = false;
        // Arrêt sur refus du fournisseur (F-172 / SF-172-01), pour le journal de fin de tour.
        boolean refusalStop = false;
        // Emballement du raisonnement caché (F-172 / SF-172-07) : appels coupés puis relancés dans le
        // tour, et abandon après un second emballement — pour la cause d'arrêt mesurée.
        int runawayRelaunches = 0;
        boolean runawayStop = false;
        /**
         * Filet réactif du dépassement de fenêtre (F-117 / SF-117-02) : posé à la première
         * compaction forcée déclenchée par un 400 « prompt too long ». Borne le filet à <b>une</b>
         * compaction + relance par message — si ça déborde encore, on rend un message clair plutôt
         * que de boucler.
         */
        boolean promptTooLongHandled = false;
        /**
         * Filet réactif de la séquence malformée (F-117 / SF-117-08) : posé à la première réparation
         * déclenchée par un 400 « invalid_request » structurel. Borne le filet à <b>une</b>
         * réassainissement + relance par message — si ça échoue encore, on rend un message clair
         * plutôt que de boucler, et sans jamais empiler un USER orphelin (anti-cascade).
         */
        boolean malformedHandled = false;
        // F-310 / SF-310-01 : une seule relance sans images par message.
        boolean imageRejectionHandled = false;
        /** Explorations déjà déléguées dans ce message (F-39 / SF-39-14). */
        int delegations = 0;
        /**
         * Demandes reçues dans ce tour (F-195 / SF-195-04) : la première, plus chaque lot
         * d'interjections pris en compte. Le plafond de délégations vaut PAR demande — un sujet
         * arrivé en route ne se voit pas refuser sa délégation parce que le premier a tout consommé.
         */
        int requestsInTurn = 1;
        /** Les demandes de ce tour, dans l'ordre (F-195 / SF-195-05) : pour dire laquelle n'a pas abouti. */
        List<String> requestsOfTurn = new ArrayList<>(List.of(userText));
        /** Les questions annoncées par l'agent dans ce tour (F-210 / SF-210-01) ; vide sans découpage. */
        fr.claudegateway.atelier.questions.TurnQuestions questionsOfTurn =
                new fr.claudegateway.atelier.questions.TurnQuestions();
        /** Étapes rendues au budget parce qu'elles n'ont porté que des outils de questions (borné). */
        int questionStepsRefunded = 0;
        /** Le tour s'est arrêté sur son budget de temps ou d'étapes (F-195 / SF-195-05). */
        boolean budgetExhausted = false;
        /**
         * Fins de tour refusées dans ce message (F-50 / SF-50-02). Bornées : un contrôle qui bloque
         * quoi qu'il arrive ferait payer à l'utilisateur le prix d'une règle mal écrite.
         */
        int endOfTurnBlocks = 0;
        /**
         * Chemins écrits pendant le tour, dans l'ordre et sans doublon (F-50 / SF-50-02) : c'est ce
         * qu'un contrôle de fin de tour doit pouvoir regarder. Une écriture <b>bloquée</b> y figure
         * aussi — le fichier a bel et bien été écrit.
         */
        java.util.Set<String> writtenPaths = new java.util.LinkedHashSet<>();
        /**
         * F-89 / SF-89-11 : une lecture Teams a rendu un zéro dans CE tour. Tant que c'est vrai — et
         * que l'utilisateur n'a pas autorisé le repli —, les outils de fond du poste (bash, read_file…)
         * sont refusés : on ne répond pas la question depuis le projet sans un geste explicite.
         */
        boolean teamsReadFailedThisTurn = false;
        /**
         * F-89 / SF-89-11 : l'utilisateur a explicitement autorisé le repli sur le poste (bouton
         * « Chercher dans le projet », ou précision équivalente). Le repli est alors permis, et un
         * bandeau marque la réponse comme venant du projet, pas de Teams.
         */
        boolean fallbackAuthorized = workspace.isTeamsTerminal()
                && fr.claudegateway.teams.block.TeamsReadFailure.authorizesFallback(userText);
        // F-89 / SF-89-11 : le repli autorisé se voit AVANT la réponse — un bandeau « réponse basée
        // sur le projet, pas sur Teams », posé en tête du tour, par la couleur autant que par le texte.
        if (fallbackAuthorized) {
            String bannerId = "project-fallback-" + UUID.randomUUID();
            fr.claudegateway.teams.block.TeamsBlockCard banner =
                    fr.claudegateway.teams.block.TeamsReadFailure.fallbackBanner();
            listener.onCard(bannerId, banner);
            transcript.add(new AtelierTurnReport.Block("teams_project_fallback", null, bannerId, null,
                    "", false, false, false, banner));
        }
        String finalText = "";
        // F-125 / SF-125-07 + SF-125-08 — la réponse conservée est le TEXTE DE FOND du tour, pas le
        // dernier texte. Un bloc <<essentiel>> (F-126) émis tôt ne peut plus être évincé par une note
        // de plomberie de carte émise tard (cas réel CAGIP : essentiel+détail streamés, puis une note
        // « déjà dans acces.md:465 » persistée à leur place). `backgroundText` retient ce texte de fond
        // — l'essentiel en priorité, sinon le dernier texte substantiel qui n'est PAS de la plomberie
        // de carte. Il survit aux itérations postérieures et fait, à la clôture, converger l'affichage
        // (événement `done`) et la base sur la même valeur (SF-125-07).
        String backgroundText = "";
        // Vrai dès qu'un bloc <<essentiel>> a été retenu : un texte postérieur SANS essentiel ne peut
        // plus l'évincer (SF-125-08 §1) ; seul un essentiel plus tardif le remplace (dernier essentiel).
        boolean retainedHasEssential = false;

        log.info("Tour d'atelier ouvert (workspace={}, cible={}, plafond={} étapes)",
                workspaceId, workspace.executionTargetOrDefault(), maxIterations);
        int iterationsUsed = 0;
        // Ré-escalade de l'effort sur signal (F-119 / SF-119-01) : vrai quand le tour PRÉCÉDENT a
        // rencontré une difficulté. Consulté à l'ouverture du tour suivant pour choisir l'effort, puis
        // recalculé après l'exécution des outils de ce tour.
        boolean escalateNextTurn = false;
        // Suivi de fraîcheur des fichiers (F-121 / SF-121-19, étend F-119 / SF-119-05) : les chemins
        // que le modèle a lus ou écrits dans CE fil, et leur empreinte. Amorcé depuis l'historique
        // rejoué (les tours précédents comptent), puis tenu à jour au fil des outils. Il refuse une
        // édition/écrasement à l'aveugle AVANT émission, et signale un fichier changé à la relecture.
        AtelierFileFreshness freshness = new AtelierFileFreshness(fileStateHints);
        seedFreshnessFromHistory(freshness, messages);

        // F-224 / SF-224-01 — UN TOUR COUPÉ EST COMPTÉ. L'inscription se faisait en fin de tour seulement : un tour en
        // échec, interrompu par une exception ou tué par un déploiement ne laissait aucune trace de ce qu'il avait déjà
        // coûté (12 déploiements et 34 messages sans réponse enregistrée la semaine du 24/10). Sur une sortie anormale,
        // ce qui a été facturé jusqu'à la coupure est inscrit — une seule fois : le chemin normal n'est alors pas atteint.
        try {
        for (int iteration = 0; iteration < iterationCap; iteration++) {
            iterationsUsed = iteration + 1;
            if (interruptedTurns.remove(turnKey(userId, workspace))) {
                finalText = INTERRUPTED_REPLY;
                interrupted = true;
                break;
            }
            // F-161 / SF-161-02 : L'ARRÊT NET. Le poste a cessé de répondre pendant ce tour — le
            // rappeler le fournisseur reviendrait à payer un appel complet pour qu'il écrive « Non
            // concluant », c'est-à-dire ce que la gateway sait déjà. Testé APRÈS l'interruption :
            // un geste de l'utilisateur prime sur un incident de machine.
            //
            // Le dernier appel fait foi (F-93 / SF-93-04) : un runner revenu en cours de tour a
            // repassé l'état à REACHED, et n'arrête donc rien.
            if (stopOnRunnerOffline && machineWentOffline(userId, workspace)) {
                finalText = fr.claudegateway.runner.door.RunnerStopSummary.of(
                        new AtelierToolTrace(List.copyOf(trace)), hostNameOfTurn(workspace));
                log.info("Tour arrêté net : le poste ne répond plus (workspace={}, étapes={})",
                        workspaceId, trace.size());
                break;
            }
            if (System.currentTimeMillis() >= deadline) {
                // Frontière sûre : on s'arrête ici plutôt que de laisser tourner des commandes
                // derrière un flux SSE déjà expiré.
                finalText = BUDGET_REACHED_REPLY;
                budgetExhausted = true;
                break;
            }
            // Plafond de consommation du message (F-39 / SF-39-15). On renonce AVANT l'appel qui
            // ferait franchir le plafond, l'itération à venir étant majorée par la plus grosse déjà
            // observée : rien ici ne peut refuser un appel une fois parti, et le constater après
            // coup autoriserait une itération entière au-delà du plafond (D-L8-2). La première
            // itération n'est jamais refusée (D-L8-3).
            if (turnBudget.exceededBy((long) inputTokens + outputTokens, largestIterationTokens)) {
                finalText = SPEND_CAP_REPLY;
                spendCapReached = true;
                break;
            }
            // F-183 / SF-183-03 : le budget en dollars d'une exécution de routine — même frontière, même
            // projection, première itération toujours permise. Coupe nette : le tour est INCOMPLET, le
            // travail fait est conservé. Un chiffrage en échec ne coupe rien (le plafond de tokens reste).
            if (spendCap != null && spendCap.exceededBy(
                    spentUsd(inputTokens, outputTokens, cacheReadTokens, cacheWriteTokens, cacheWriteShortTokens,
                            webSearchRequests),
                    largestIterationUsd)) {
                finalText = spendCap.reply();
                spendCapReached = true;
                break;
            }
            // Précisions déposées pendant le tour (F-39 / SF-39-19, portées au tour vivant par
            // F-84 / SF-84-06) : lues ICI, à la frontière sûre, et jamais au milieu d'un appel —
            // modifier la conversation pendant qu'elle part au fournisseur serait la façon la plus
            // sûre de la corrompre (D2). Prises APRÈS les arrêts subis : une précision annoncée
            // « prise en compte » doit réellement partir au modèle ; celles qui restent sont rendues
            // au tour vivant (tour de suite, ou abandon dit).
            //
            // F-121 / SF-121-11 : elles partent en UN SEUL message utilisateur, chacune étiquetée
            // et datée. Une par message donnait au modèle une rafale de messages utilisateur nus,
            // indiscernables de la demande initiale — le « ressenti messages multiples ».
            String frontierInterjections = takeAndRecordSteers(listener, userId, workspace,
                    iteration + 1, steerIdsOfTurn);
            if (frontierInterjections != null) {
                messages.add(AgentMessage.userText(frontierInterjections));
                requestsInTurn++;
                // F-195 / SF-195-05 : une demande de plus, un budget de plus (borné).
                requestsOfTurn.add(frontierInterjections);
                deadline = extendedDeadline(deadline, startedAt);
                iterationCap = extendedIterationCap(iterationCap);
            }
            // Streaming mot à mot (F-116 / SF-116-01) : quand le flux est actif, le texte défile dans
            // la ligne vivante DÈS le premier delta, au lieu d'attendre la fin du tour (~100 % de
            // l'écart de ressenti avec Claude Code). Le sink note s'il a émis du texte, pour ne pas
            // relayer une SECONDE fois le commentaire complet plus bas — le corps de requête, le cache
            // et le décompte d'usage restent, eux, strictement ceux du non streamé.
            //
            // Repli sur débordement de fenêtre (F-117 / SF-117-02) : un 400 « prompt too long » remonte
            // désormais en AgentPromptTooLongException. Au lieu de tuer le tour, on force une compaction
            // (SF-117-01), on rebâtit la conversation depuis la nouvelle frontière + résumé, et on
            // relance UNE fois. Si ça dépasse encore, message clair — plus jamais d'échec dur.
            boolean textAlreadyStreamed = false;
            AgentTurn turn = null;
            boolean promptOverflow = false;
            // Repli sur séquence malformée (F-117 / SF-117-08) : un 400 « invalid_request » structurel
            // (rôles non alternés…) remonte en AgentMalformedRequestException. Au lieu de tuer le tour
            // en provider_error, on rebâtit la conversation depuis la base (réassainie par le provider)
            // et on relance UNE fois ; si ça échoue encore, message clair, sans empiler d'USER orphelin.
            boolean malformedSequence = false;
            boolean imageRejected = false;
            while (turn == null) {
                boolean[] streamed = {false};
                AgentReasoning wanted = reasoningForIteration(iteration, escalateNextTurn);
                // L'effort voyage DANS la conversation plutôt qu'à la racine de la requête
                // (F-134 / SF-134-05). Le changer à la racine vide tout le cache des messages : or
                // F-118 le baisse dès la 2ᵉ étape et F-119 le remonte sur difficulté, si bien que
                // l'optimisation de vitesse annulait celle du coût. Le niveau EFFECTIF ne change
                // pas d'un iota — seul son véhicule change.
                AgentReasoning sent = wanted;
                if (perMessageEffort && StringUtils.hasText(wanted.effort())
                        && !wanted.effort().equals(effortInEffect[0])) {
                    // AVANT le dernier message, pas après : le niveau prend effet « à partir du
                    // prochain tour utilisateur », et c'est justement ce dernier message —
                    // les résultats d'outils — qui déclenche la réponse à venir. Posée après, la
                    // consigne ne s'appliquerait qu'au tour suivant.
                    //
                    // Cette place est explicitement prévue : un message d'effort au contenu vide
                    // est dispensé des règles de placement et peut se glisser « entre un tour
                    // assistant et le tour utilisateur suivant ».
                    int at = messages.isEmpty() ? 0 : messages.size() - 1;
                    messages.add(at, AgentMessage.effort(wanted.effort()));
                    effortInEffect[0] = wanted.effort();
                }
                if (perMessageEffort) {
                    // À la racine, l'effort reste CONSTANT : c'est ce qui fait tenir le cache.
                    sent = reasoning;
                }
                // F-315 / SF-315-02 : la copie est-elle encore dans CE qui part ? Sinon le bloc entier revient.
                if (unchangedBlocks != null && unchangedBlocks.restoreMissing(messages) > 0) {
                    log.info("Copie d'un bloc d'état absente du contexte : bloc entier rétabli (workspace={}).",
                            workspaceId);
                }
                // F-305 / SF-305-02 : même garde pour l'annonce de consigne. APRÈS les blocs d'état : elle ouvre le message.
                if (systemOfTurn.restoreMissing(messages)) {
                    log.info("Annonce de consigne absente du contexte : rétablie (workspace={}).", workspaceId);
                }
                AgentTurnRequest turnRequest =
                        new AgentTurnRequest(model, system, messages, tools, apiKey, sent,
                                // F-315 / SF-315-01 : les étapes d'un tour se suivent de près — messages en cache court.
                                contextPolicy, turnMode, fr.claudegateway.agent.AgentCallShape.conversation())
                                .withPreviousResponseId(previousResponseId)
                                // F-301 / SF-301-01 : partie commune et partie propre au terminal, deux blocs de cache.
                                .withSystemCacheSplit(sharedSystemPrefix ? systemOfTurn.sent().sharedPrefixChars() : 0);
                if (turnMeasureWriter != null) {
                    // Copie des références seulement : la liste vivante s'allonge après l'appel.
                    lastSentMessages = new ArrayList<>(messages);
                }
                try {
                    if (streaming) {
                        turn = agentProvider.nextTurn(turnRequest, delta -> {
                            if (delta != null && !delta.isEmpty()) {
                                streamed[0] = true;
                                listener.onText(delta);
                            }
                        });
                        textAlreadyStreamed = streamed[0];
                    } else {
                        turn = agentProvider.nextTurn(turnRequest);
                    }
                } catch (fr.claudegateway.agent.AgentPromptTooLongException ex) {
                    if (compactionService == null || promptTooLongHandled) {
                        promptOverflow = true;
                        break;
                    }
                    promptTooLongHandled = true;
                    AtelierCompactionService.CompactionOutcome forced =
                            compactionService.compactNow(userId, workspace, apiKey, listener);
                    inputTokens += forced.inputTokens();
                    outputTokens += forced.outputTokens();
                    cacheReadTokens += forced.cacheReadTokens();
                    cacheWriteTokens += forced.cacheWriteTokens();
                    // F-310 / SF-310-02 : les derniers tours, gardés entiers, peuvent à eux seuls déborder par leurs
                    // rubans envoyés. Ils repartent alors en trajectoires bornées : moins de détail, mais un fil vivant.
                    // Seulement avec le seuil sur la taille réelle : sans lui, rien ne change.
                    List<AgentMessage> rebuilt = buildReplayMessages(userId, workspace);
                    boolean lighter = false;
                    long rebuiltTokens = summaryTriggerTokens <= 0 ? 0L : ReplaySize.tokensOf(rebuilt);
                    if (summaryTriggerTokens > 0
                            && (!forced.compacted() || rebuiltTokens > OVERFLOW_REPLAY_TOKENS)) {
                        List<AgentMessage> bounded = buildReplayMessages(userId, workspace, null, false);
                        lighter = ReplaySize.tokensOf(bounded) < rebuiltTokens / 2;
                        rebuilt = lighter ? bounded : rebuilt;
                    }
                    if (!forced.compacted() && !lighter) {
                        // Rien à réduire (fil déjà court, ou l'appel de résumé a lui-même débordé) :
                        // on ne peut pas relancer utilement, on rend un message clair.
                        promptOverflow = true;
                        break;
                    }
                    // Rebâtir depuis la nouvelle frontière + résumé : le message utilisateur et les
                    // précisions sont déjà persistés, donc relus de la base. Les messages en vol de
                    // cette itération (le cas échéant) sont abandonnés — au pire la 1re itération, où
                    // il n'y en a pas ; remplacer toute la liste évite tout tool_use orphelin.
                    messages = endingWithUser(rebuilt, consigne);
                    ribbonBroken = true;
                    log.info("Contexte débordé : tour relancé une fois (workspace={}, résumé={}, rubans rejoués={}).",
                            workspaceId, forced.compacted(), !lighter);
                } catch (fr.claudegateway.agent.AgentImageRejectedException ex) {
                    // F-310 / SF-310-01 : la séquence est bonne, une image ne l'est pas. Relancer à l'identique
                    // redonnerait le refus : une relance, les images remplacées par une note qui le dit.
                    if (imageRejectionHandled) {
                        imageRejected = true;
                        break;
                    }
                    imageRejectionHandled = true;
                    messages = withoutImages(messages);
                    log.warn("Image refusée par le fournisseur : tour relancé une fois sans images (workspace={}).",
                            workspaceId);
                } catch (fr.claudegateway.agent.AgentMalformedRequestException ex) {
                    // Séquence de messages invalide (F-117 / SF-117-08). Une seule réparation + relance
                    // par message : rebâtir depuis la base (le message utilisateur et les précisions y
                    // sont déjà persistés) abandonne d'éventuels messages en vol de cette itération qui
                    // auraient créé la malformation, et le provider réassainit la séquence au rejeu.
                    if (malformedHandled) {
                        malformedSequence = true;
                        break;
                    }
                    malformedHandled = true;
                    // Sans aucun raisonnement rejoué (F-117 / SF-117-11) : un raisonnement signé que
                    // le fournisseur juge modifié bloquerait sinon le fil à chaque envoi — le
                    // réassainissement ne touche que la structure. L'omettre est toujours accepté.
                    messages = endingWithUser(withoutReasoning(buildReplayMessages(userId, workspace)), consigne);
                    ribbonBroken = true;
                    log.warn("Séquence de messages invalide : fil réassaini puis tour relancé une fois "
                            + "(workspace={}).", workspaceId);
                } catch (fr.claudegateway.agent.AgentRunawayException ex) {
                    // F-172 / SF-172-07 : raisonnement caché emballé deux fois (coupé, relancé, recoupé).
                    // Aucun tour n'est sorti des appels coupés : rien à exécuter. Leur usage est
                    // compté comme celui de tout appel — rien n'est caché.
                    inputTokens += ex.inputTokens();
                    outputTokens += ex.outputTokens();
                    cacheReadTokens += ex.cacheReadTokens();
                    cacheWriteTokens += ex.cacheWriteTokens();
                    cacheWriteShortTokens += ex.cacheWriteShortTokens();
                    listener.onProgress((long) inputTokens + outputTokens);
                    runawayStop = true;
                    break;
                }
            }
            if (runawayStop) {
                finalText = RUNAWAY_REPLY;
                break;
            }
            if (promptOverflow) {
                finalText = PROMPT_TOO_LONG_REPLY;
                break;
            }
            if (imageRejected) {
                finalText = IMAGE_REJECTED_REPLY;
                break;
            }
            if (malformedSequence) {
                // Toujours invalide après réparation : message clair, jamais un provider_error sans
                // issue. Le tour n'a empilé aucun USER orphelin (le rebuild relit la base, il n'ajoute
                // rien) et le fil reste réparable au rejeu par l'assainissement (anti-cascade).
                finalText = MALFORMED_SEQUENCE_REPLY;
                break;
            }
            inputTokens += turn.inputTokens();
            outputTokens += turn.outputTokens();
            cacheReadTokens += turn.cacheReadTokens();
            cacheWriteTokens += turn.cacheWriteTokens();
            cacheWriteShortTokens += turn.cacheWriteShortTokens();
            webSearchRequests += turn.webSearchRequests();
            contextEditedInTurn |= turn.contextEdited();
            collectOtherModelShares(turn, model, otherModelShares, lastServedModel);
            if (turn.servedModel() != null) {
                standInModels.add(turn.servedModel());
            }
            runawayRelaunches += turn.runawayRelaunches();
            largestIterationTokens =
                    Math.max(largestIterationTokens, (long) turn.inputTokens() + turn.outputTokens());
            maxContextTokens = Math.max(maxContextTokens, turn.inputTokens());
            if (spendCap != null) {
                java.math.BigDecimal iterationUsd = spentUsd(turn.inputTokens(), turn.outputTokens(),
                        turn.cacheReadTokens(), turn.cacheWriteTokens(), turn.cacheWriteShortTokens(),
                        turn.webSearchRequests());
                if (iterationUsd != null && iterationUsd.compareTo(largestIterationUsd) > 0) {
                    largestIterationUsd = iterationUsd;
                }
            }
            totalContextTokens += turn.inputTokens();
            // F-276 / SF-276-01 : le diagnostic du fournisseur, et la réponse à laquelle chaîner la suivante.
            fr.claudegateway.agent.AgentCallDiagnostics callDiagnostics = turn.diagnostics();
            if (callDiagnostics.responseId() != null) {
                previousResponseId = callDiagnostics.responseId();
            }
            thinkingDroppedTotal += Math.max(0, turn.droppedThinkingBlocks());
            if (measuredPasses == 0) {
                firstPassCacheWrite = turn.cacheWriteTokens();
                firstCacheMissReason = callDiagnostics.cacheMissReason();
                firstCacheMissedTokens = callDiagnostics.cacheMissedTokens();
                firstThinkingReplayed = callDiagnostics.thinkingReplayed();
                firstThinkingDropped = Math.max(0, turn.droppedThinkingBlocks());
            } else {
                laterCacheWrite += turn.cacheWriteTokens();
            }
            measuredPasses++;
            // Consommation relayée au fil de l'eau : c'est ce qui fait apparaître les tokens dans la
            // ligne vivante du terminal (acquis §4 n°5), jusqu'ici muette sur la boucle maison.
            listener.onProgress((long) inputTokens + outputTokens);

            // Réponse coupée au plafond de sortie (SF-28-18) : ses blocs sont incomplets. On
            // n'exécute AUCUN de ses outils — rien ne distingue de façon fiable un `tool_use` complet
            // d'un `tool_use` coupé au bon endroit, et écrire un fichier au contenu tronqué
            // remplacerait un échec silencieux par un dégât silencieux (décision D3).
            if (turn.truncated()) {
                finalText = TRUNCATED_REPLY;
                break;
            }
            // Refus du fournisseur (F-172 / SF-172-01) : sa sortie partielle a été jetée par le
            // provider, aucun de ses outils n'est exécuté. Sans cet arrêt, le refus passait pour un
            // tour fini au texte vide — une réponse vide, sans explication. Arrêt SUBI : la porte de
            // fin de tour n'est pas interrogée, renvoyer au travail un tour refusé n'aurait pas de sens.
            if (turn.refused()) {
                finalText = refusalReply(turn.refusalCategory());
                refusalStop = true;
                break;
            }
            // F-125 / SF-125-07 + SF-125-08 : rétention par SUBSTANCE, pas par ordre. On mémorise le
            // TEXTE DE FOND du tour (non vide après strip), pas simplement le dernier texte. Vaut pour
            // un texte accompagnant des outils comme pour un texte final. Trois cas :
            //  - un bloc <<essentiel>> (F-126) est un signal fort de réponse de fond : on le retient, et
            //    le DERNIER essentiel gagne (plusieurs essentiels dans le tour) ;
            //  - à défaut d'essentiel déjà retenu, on garde le dernier texte SUBSTANTIEL qui n'est pas
            //    une note de plomberie de carte (F-125-05 côté serveur : un statut de rangement n'est
            //    jamais promu en réponse) ;
            //  - sinon (essentiel déjà retenu, ou texte de plomberie) : on ne remplace pas — un texte
            //    postérieur sans essentiel ne peut pas évincer l'essentiel déjà produit.
            // F-172 / SF-172-04 : le texte « parlé » du tour — narration entre outils comprise. Sur
            // les modèles qui l'écrivent en blocs de raisonnement, `text()` seul serait vide ici et
            // le tri de narration ne retiendrait plus rien.
            String spokenText = turn.spokenText();
            String strippedTurnText = stripTurnMetadata(spokenText);
            if (strippedTurnText != null && !strippedTurnText.isBlank()) {
                if (hasEssential(spokenText)) {
                    backgroundText = spokenText;
                    retainedHasEssential = true;
                } else if (!retainedHasEssential && !isCardPlumbing(spokenText)) {
                    backgroundText = spokenText;
                }
            }
            // F-234 / SF-234-04 (D5) : les outils serveur (recherche web, page lue) s'exécutent chez le
            // fournisseur et n'ont donc pas d'étape ; leur cible lisible (requête, domaine seul) part à
            // l'écran à l'arrivée de la réponse. Écran seulement : ni message, ni journal, ni consigne.
            for (fr.claudegateway.atelier.scene.SceneStepLabels.WebStep web
                    : fr.claudegateway.atelier.scene.SceneStepLabels.webSteps(turn.reasoning())) {
                listener.onAction(new AtelierProgressListener.AtelierStepEvent(
                        fr.claudegateway.atelier.scene.SceneStepLabels.WEB_STEP, web.target()));
            }
            // F-188 / SF-188-01 — PAUSE DU FOURNISSEUR (`pause_turn`) : un tour long d'outils serveur
            // (recherche web) a été suspendu. Ce n'est pas une fin : on rejoue CE message assistant
            // tel quel (raisonnement, recherches et résultats, texte) et on rappelle le modèle, qui
            // reprend là où il s'était arrêté. Chaque reprise compte comme une étape : le plafond
            // d'étapes reste la borne.
            if (turn.paused() && turn.toolCalls().isEmpty()) {
                List<AgentContentBlock> pausedBlocks = new ArrayList<>(turn.reasoning());
                if (turn.text() != null && !turn.text().isBlank()) {
                    pausedBlocks.add(new AgentContentBlock.Text(turn.text()));
                }
                if (!pausedBlocks.isEmpty()) {
                    if (!textAlreadyStreamed && spokenText != null && !spokenText.isBlank()) {
                        listener.onText(spokenText);
                    }
                    messages.add(AgentMessage.assistant(pausedBlocks));
                    continue;
                }
            }
            if (turn.finished() || turn.toolCalls().isEmpty()) {
                finalText = turn.text();
                // Second point d'accroche (F-50 / SF-50-02) : le modèle croit avoir fini, un
                // contrôle peut le renvoyer au travail. Posé ICI et nulle part ailleurs — les
                // autres sorties de la boucle sont des arrêts SUBIS (interruption, budget de temps,
                // plafond de consommation, réponse tronquée), et renvoyer au travail un tour arrêté
                // sur son plafond reviendrait à franchir le plafond (décision D3).
                if (endOfTurnBlocks < MAX_END_OF_TURN_BLOCKS
                        && checkpointRunner.hasCheckpoints(AtelierCheckpointKind.END_OF_TURN)) {
                    // F-121 / SF-121-17 : un tour qui RÉPOND n'est pas renvoyé au travail. En mode
                    // Réponse/Plan, aucun contrôle n'est interrogé ; sur un tour sans écriture,
                    // seuls ceux qui déclarent juger ces tours-là le sont (porte de complétude).
                    AtelierCheckpointVerdict verdict = checkpointRunner.runEndOfTurn(
                            AtelierCheckpointContext.endOfTurn(userId, workspace.getHostId(),
                                    workspaceId, finalText, List.copyOf(writtenPaths),
                                    machineOfTurn.getOrDefault(turnKey(userId, workspace),
                                            fr.claudegateway.atelier.checkpoint.AtelierMachineReach.UNKNOWN),
                                    planOfTurn.get()),
                            turnMode == AgentTurnMode.ANSWER_PLAN);
                    if (verdict.blocked()) {
                        endOfTurnBlocks++;
                        String correction = AtelierCheckpointRunner.endOfTurnBlockedMessage(verdict);
                        // Le tour bloqué est rejoué tel quel — le modèle doit voir ce qu'il venait
                        // de dire — puis la correction arrive côté UTILISATEUR : il n'y a aucun
                        // appel d'outil auquel la rattacher, et un tool_result orphelin serait
                        // refusé par le fournisseur (décision D1).
                        List<AgentContentBlock> blockedBlocks = new ArrayList<>(turn.reasoning());
                        blockedBlocks.add(new AgentContentBlock.Text(modelGuardText(finalText)));
                        messages.add(AgentMessage.assistant(blockedBlocks));
                        messages.add(AgentMessage.userText(correction));
                        // Visible au rechargement, en erreur : sans cela, l'utilisateur verrait un
                        // tour repartir tout seul sans jamais savoir pourquoi (SF-39-17).
                        transcript.add(new AtelierTurnReport.Block(CHECKPOINT_BLOCK_LABEL, null,
                                null, null, correction, true, true, false));
                        continue;
                    }
                } else if (endOfTurnBlocks >= MAX_END_OF_TURN_BLOCKS) {
                    // La main est rendue : un contrôle qui bloque en boucle ne prend pas le message
                    // en otage. Le journal le dit — sans le motif, qui porte le travail de
                    // l'utilisateur.
                    log.info("Fin de tour rendue au modèle après {} blocage(s) (workspace={})",
                            endOfTurnBlocks, workspaceId);
                }
                // F-296 / SF-296-06 — LE CONTRAT DE SORTIE du skill chargé, vérifié MÉCANIQUEMENT par la gateway
                // (code de sortie du contrôle, fichier d'actions, pages publiées, accès refusés, attentes) : une
                // relance unique avec la liste des écarts (même mécanique que la porte de complétude), puis, si
                // l'écart persiste, un bandeau INCOMPLET joint à la réponse. Aucune IA ne juge.
                if (outputContract[0] != null && outputContractGate != null && outputContractChecks < 2) {
                    outputContractChecks++;
                    outputContractKos = outputContractGate.check(userId, workspace, outputContract[0],
                            (backgroundText == null ? "" : backgroundText) + "\n" + finalText,
                            publishedPagesOf(transcript), toolOutputsOf(trace));
                    if (!outputContractKos.isEmpty() && outputContractChecks == 1) {
                        String correction = fr.claudegateway.atelier.skills.OutputContractCheck
                                .relaunchMessage(outputContractKos);
                        List<AgentContentBlock> blockedBlocks = new ArrayList<>(turn.reasoning());
                        blockedBlocks.add(new AgentContentBlock.Text(modelGuardText(finalText)));
                        messages.add(AgentMessage.assistant(blockedBlocks));
                        messages.add(AgentMessage.userText(correction));
                        transcript.add(new AtelierTurnReport.Block(CHECKPOINT_BLOCK_LABEL, null,
                                null, null, correction, true, true, false));
                        continue;
                    }
                }
                // F-304 / SF-304-01 — LES FAITS D'UN MESSAGE PRÊT À PARTIR, vérifiés MÉCANIQUEMENT : chaque heure,
                // date, nombre, clé de ticket ou état d'un bloc ```message/```mail doit apparaître dans un résultat
                // d'outil ou une parole de l'utilisateur de la dernière heure. Sinon une relance UNIQUE (même mécanique
                // que F-296), puis le bandeau « Non vérifié » joint à la réponse. Aucune IA ne juge ; la consigne
                // système ne change pas (la relance est un message du tour).
                // F-314 / SF-314-01 — LES TOTAUX, d'abord : chaque compte d'un message vient du dernier relevé daté.
                // La relance éventuelle part avec celle des faits, juste en dessous : une seule par tour.
                String countCorrection = null;
                if (datedCounts != null && countChecks < 2 && !viaJarvis && datedCounts.isActiveFor(workspace)) {
                    String strippedForCount = stripTurnMetadata(backgroundText);
                    countChecks++;
                    countVerdict = datedCounts.check(userId, workspace,
                            strippedForCount != null && !strippedForCount.isBlank() ? backgroundText : finalText,
                            requestsOfTurn);
                    boolean relaunchCounts = countVerdict.hasIssues() && countChecks == 1
                            && turnMode != AgentTurnMode.ANSWER_PLAN; // sans bash, une relance ne servirait à rien
                    if (!countVerdict.blocks().isEmpty()) {
                        log.info("{} (workspace={})", fr.claudegateway.atelier.releve.CountCheck.logLine(countVerdict,
                                relaunchCounts), workspaceId);
                    }
                    if (relaunchCounts) {
                        countCorrection = fr.claudegateway.atelier.releve.CountCheck.relaunchMessage(countVerdict);
                        countVerdict = fr.claudegateway.atelier.releve.CountCheck.Verdict.EMPTY;
                    }
                }
                if (messageFactGate != null && messageFactChecks < 2 && !viaJarvis
                        && messageFactGate.isActiveFor(workspace)) {
                    String strippedForCheck = stripTurnMetadata(backgroundText);
                    String replyToCheck = strippedForCheck != null && !strippedForCheck.isBlank()
                            ? backgroundText : finalText;
                    messageFactChecks++;
                    messageFactVerdict = messageFactGate.check(userId, workspace, replyToCheck,
                            turnCallsOf(trace), requestsOfTurn);
                    if (!messageFactVerdict.blocks().isEmpty()) {
                        log.info("{} (workspace={})", fr.claudegateway.atelier.factcheck.MessageFacts.logLine(
                                messageFactVerdict, messageFactVerdict.hasIssues() && messageFactChecks == 1),
                                workspaceId);
                    }
                    if (messageFactVerdict.hasIssues() && messageFactChecks == 1) {
                        String correction = fr.claudegateway.atelier.factcheck.MessageFacts
                                .relaunchMessage(messageFactVerdict)
                                + (countCorrection == null ? "" : "\n" + countCorrection);
                        // Le verdict suivra la réponse relancée ; un arrêt subi entre-temps n'en porte aucun.
                        messageFactVerdict = fr.claudegateway.atelier.factcheck.MessageFacts.Verdict.EMPTY;
                        List<AgentContentBlock> blockedBlocks = new ArrayList<>(turn.reasoning());
                        blockedBlocks.add(new AgentContentBlock.Text(modelGuardText(finalText)));
                        messages.add(AgentMessage.assistant(blockedBlocks));
                        messages.add(AgentMessage.userText(correction));
                        transcript.add(new AtelierTurnReport.Block(FACT_CHECK_BLOCK_LABEL, null,
                                null, null, correction, true, true, false));
                        continue;
                    }
                }
                if (countCorrection != null) {
                    List<AgentContentBlock> blockedBlocks = new ArrayList<>(turn.reasoning());
                    blockedBlocks.add(new AgentContentBlock.Text(modelGuardText(finalText)));
                    messages.add(AgentMessage.assistant(blockedBlocks));
                    messages.add(AgentMessage.userText(countCorrection));
                    transcript.add(new AtelierTurnReport.Block(COUNT_CHECK_BLOCK_LABEL, null,
                            null, null, countCorrection, true, true, false));
                    continue;
                }
                // F-125 / SF-125-07 + SF-125-08 — CEINTURE « jamais un tour vide » ET « jamais la
                // plomberie de carte », à la clôture NORMALE du tour (seul point où le modèle rend la
                // main de lui-même ; les autres sorties sont des arrêts subis, avec leur propre
                // message). La rétention par substance (plus haut) a déjà intégré le texte de CE tour
                // final dans `backgroundText`. Deux cas :
                String strippedBackground = stripTurnMetadata(backgroundText);
                if (strippedBackground != null && !strippedBackground.isBlank()) {
                    // 1) Un TEXTE DE FOND existe (essentiel prioritaire, sinon dernier texte substantiel
                    // non-plomberie) : c'est la réponse. Même si ce dernier tour a fini sur une note de
                    // plomberie de carte (cas réel CAGIP), elle ne peut pas l'évincer. Déjà défilé côté
                    // SSE ; le persister ici fait converger l'affichage (`done`) et la base.
                    finalText = backgroundText;
                    // F-276 / SF-276-02 : ce que le modèle a RÉELLEMENT répondu, pour le ruban — pas le texte
                    // de fond retenu pour l'écran (F-125), qui peut venir d'une étape antérieure.
                    finalAnswerBlocks = new ArrayList<>(turn.reasoning());
                    finalAnswerBlocks.add(new AgentContentBlock.Text(
                            turn.text() != null && !turn.text().isBlank() ? turn.text() : finalText));
                    break;
                }
                // 2) Aucun texte de fond de tout le tour (rien, ou seulement de la plomberie de carte) :
                // on ne promeut JAMAIS une note de plomberie en réponse (F-125-05 côté serveur). On
                // provoque une passe de synthèse forcée plutôt que d'afficher la plomberie.
                // Passe de synthèse forcée, UNIQUE, sans outils et hors de tout crochet — elle ne peut
                // ni agir ni relancer un blocage.
                AgentTurn synthesis = forceSynthesis(system, messages, apiKey, turnMode);
                inputTokens += synthesis.inputTokens();
                outputTokens += synthesis.outputTokens();
                cacheReadTokens += synthesis.cacheReadTokens();
                cacheWriteTokens += synthesis.cacheWriteTokens();
                cacheWriteShortTokens += synthesis.cacheWriteShortTokens();
                webSearchRequests += synthesis.webSearchRequests();
                collectOtherModelShares(synthesis, model, otherModelShares, lastServedModel);
                largestIterationTokens = Math.max(largestIterationTokens,
                        (long) synthesis.inputTokens() + synthesis.outputTokens());
                String synthText = stripTurnMetadata(synthesis.text());
                finalText = (synthText != null && !synthText.isBlank())
                        ? synthesis.text() : LAST_RESORT_REPLY;
                // La synthèse (ou le dernier recours) n'a pas encore défilé : on la relaie une fois,
                // pour que SSE et persistance convergent. Jamais du vide, jamais l'ancien placeholder.
                listener.onProgress((long) inputTokens + outputTokens);
                listener.onText(finalText);
                break;
            }

            // Commentaire du tour (le cas échéant) relayé avant l'exécution de ses outils. En flux, il
            // a DÉJÀ défilé mot à mot via les deltas (F-116) : le relayer entier ici le doublerait.
            if (!textAlreadyStreamed && spokenText != null && !spokenText.isBlank()) {
                listener.onText(spokenText);
            }

            // Rejoue le message assistant (texte + tool_use) puis exécute chaque outil.
            List<AgentContentBlock> assistantBlocks = new ArrayList<>();
            // Le raisonnement d'abord, tel quel (SF-39-10, décision D-L5-3) : le fournisseur exige de
            // retrouver ses blocs signés, inchangés et dans l'ordre, sur le dernier tour d'assistant
            // quand on lui renvoie les tool_result. Ils vivent le temps du tour et ne sont jamais
            // persistés : d'un message à l'autre, le raisonnement des tours passés n'est plus rejoué.
            assistantBlocks.addAll(turn.reasoning());
            if (turn.text() != null && !turn.text().isBlank()) {
                assistantBlocks.add(new AgentContentBlock.Text(turn.text()));
            }
            List<AgentContentBlock> toolResults = new ArrayList<>();
            // F-121 / SF-121-11 : les interjections récoltées ENTRE les appels d'outils de cette
            // étape. Elles rejoindront le message de résultats, après le dernier `tool_result`.
            List<String> interjectionsBetweenCalls = new ArrayList<>();
            List<AtelierToolTrace.Call> tracedCalls = new ArrayList<>();
            // Signal de difficulté de CE tour (F-119 / SF-119-01) : amorcé par l'auto-contradiction
            // éventuelle du texte, complété par chaque résultat d'outil ci-dessous. S'il est vrai, le
            // tour suivant remonte à l'effort normal.
            // Narration comprise (F-172 / SF-172-04) : sans elle, la ré-escalade serait aveugle sur
            // les modèles qui écrivent leurs « en fait, je me suis trompé » entre deux outils.
            boolean signalThisTurn = looksLikeSelfCorrection(spokenText);
            // Délégations en LECTURE concurrentes (F-39 / SF-39-21, étendu aux `task` en lecture par
            // F-121 / SF-121-14) : on ISOLE les délégations en lecture de ce tour — les `explore` et les
            // `task` marqués `read_only` — et on les exécute ENSEMBLE, via un pool borné
            // (`explore-parallelism`), dans la limite du plafond par message (`maxDelegations`). Les
            // autres outils du tour restent SÉQUENTIELS et dans l'ordre : les MUTATIONS ne se
            // parallélisent pas (un `task` écrivain garde son chemin sériel, avec son worktree). Chaque
            // conclusion sera rattachée à SON appel dans la boucle ci-dessous, dans l'ordre des appels —
            // quel que soit l'ordre de fin (D6). Le coût est agrégé sur CE thread, après la jointure du
            // pool (D4 : exact, sans compteur muté par un ouvrier) ; le `stop`/`deadline` du tour sont
            // partagés par toutes les sous-boucles (D7).
            List<AgentToolCall> readDelegations = new ArrayList<>();
            for (AgentToolCall call : turn.toolCalls()) {
                if (isReadDelegation(workspace, call)
                        && delegations + readDelegations.size() < maxDelegations * requestsInTurn) {
                    readDelegations.add(call);
                }
            }
            java.util.Map<AgentToolCall, ExplorationOutcome> delegatedReads =
                    readDelegationsConcurrently(userId, workspace, model, apiKey, deadline, readDelegations);
            delegations += readDelegations.size();
            // F-195 / SF-195-03 : les LECTURES groupées d'une même réponse partent ENSEMBLE. Une suite
            // d'appels consécutifs sûrs en concurrence (outils de lecture, bash classé lecture seule,
            // sans invite d'autorisation) est exécutée d'un bloc dès qu'on l'atteint ; tout appel qui
            // écrit (ou demanderait une autorisation) reste séquentiel et sert de BARRIÈRE : rien de ce
            // qui le suit ne part avant lui. Les résultats sont ensuite rattachés dans l'ordre des appels
            // par la boucle ci-dessous — journal, transcription, gardes et interjections inchangés.
            List<AgentToolCall> callsOfTurn = turn.toolCalls();
            java.util.Map<AgentToolCall, ParallelRun> parallelRuns = new java.util.IdentityHashMap<>();
            // F-195 / SF-195-04 : les sous-tâches ÉCRIVAINES consécutives d'une même réponse tournent
            // ensemble (chacune dans son worktree), bornées par `task-parallelism`.
            java.util.Map<AgentToolCall, ParallelTask> parallelTasks = new java.util.IdentityHashMap<>();
            int bashSlots = parallelTools >= 2 && workspace.isRunnerTarget()
                    && !workspace.isTeamsTerminal() && countParallelCandidates(callsOfTurn) >= 2
                    ? hostBashSlots(workspace) : 1;
            for (int callIndex = 0; callIndex < callsOfTurn.size(); callIndex++) {
                AgentToolCall call = callsOfTurn.get(callIndex);
                if (!parallelRuns.containsKey(call)) {
                    List<AgentToolCall> group =
                            parallelGroupFrom(userId, workspace, callsOfTurn, callIndex, bashSlots);
                    if (group.size() >= 2) {
                        parallelRuns.putAll(runInParallel(userId, workspace, group, deadline,
                                planOfTurn, cardsOfTurn));
                    }
                }
                if ("task".equals(call.name()) && !isReadOnlyTask(call) && !parallelTasks.containsKey(call)
                        && taskParallelism >= 2 && workspace.isRunnerTarget()) {
                    List<AgentToolCall> writers = writerTaskGroupFrom(callsOfTurn, callIndex,
                            maxDelegations * requestsInTurn - delegations);
                    if (writers.size() >= 2) {
                        delegations += writers.size();
                        parallelTasks.putAll(runTasksInParallel(userId, workspace, writers, model, apiKey,
                                listener, deadline));
                    }
                }
                ParallelRun parallel = parallelRuns.get(call);
                ParallelTask parallelTask = parallelTasks.get(call);
                // Identifiant de corrélation unique de l'appel (contrat de messages runner §1) : celui
                // du fournisseur, ou un UUID généré s'il manque — et le MÊME partout (bloc tool_use,
                // bloc tool_result, trame runner), sans quoi la réponse ne se rattacherait à rien.
                // Un appel déjà exécuté en parallèle garde l'identifiant sous lequel il est parti.
                String callId = parallel != null ? parallel.callId()
                        : parallelTask != null ? parallelTask.callId() : correlationId(call);
                assistantBlocks.add(new AgentContentBlock.ToolUse(callId, call.name(), call.input()));
                // Intention d'étape relayée avant exécution (émise même si l'outil échoue ensuite).
                AtelierProgressListener.AtelierStepEvent step = stepFor(call);
                if (step != null) {
                    // F-210 / SF-210-01 : l'étape est rattachée à la question en cours, s'il y en a une.
                    listener.onAction(questionsOfTurn.isSplit()
                            ? step.withQuestion(questionsOfTurn.attach(callId)) : step);
                }
                ToolOutcome outcome;
                // F-121 / SF-121-19 : garde de fraîcheur AVANT toute émission. Une édition à l'aveugle
                // (fichier jamais lu dans ce fil) ou un écrasement à l'aveugle d'un fichier existant est
                // refusé ici — rien n'est écrit, aucun aller-retour runner. Le repli sûr (index muet,
                // fichier neuf, garde désactivée) laisse passer.
                String freshnessRefusal = freshnessGuard(userId, workspace, freshness, call);
                // F-176 / SF-176-04 : LA PORTE DU PARCOURS GUIDÉ, tenue par le harnais AVANT toute
                // émission. En Guidé, une modification hors des notes du sujet n'est permise qu'en
                // Exécution sur le plan validé. En Libre : null, rien ne change (Q4).
                String journeyRefusal = freshnessRefusal == null ? journeyGateRefusal(userId, workspace, call) : null;
                if (freshnessRefusal != null) {
                    outcome = ToolOutcome.error(freshnessRefusal);
                } else if (journeyRefusal != null) {
                    outcome = ToolOutcome.error(journeyRefusal);
                } else if (fr.claudegateway.atelier.questions.QuestionToolCatalog.isQuestionTool(call.name())) {
                    // F-210 / SF-210-01 : découper / suivre les questions — l'état du tour, côté gateway,
                    // sans effet de bord ; l'écran reçoit l'instantané complet.
                    fr.claudegateway.atelier.questions.TurnQuestions.Outcome asked =
                            questionsOfTurn.apply(call.name(), call.input());
                    if (!asked.error()) {
                        listener.onQuestions(questionsOfTurn.snapshot());
                    }
                    outcome = asked.error() ? ToolOutcome.error(asked.content()) : ToolOutcome.info(asked.content());
                } else if ("exit_plan_mode".equals(call.name())) {
                    // F-121 / SF-121-10 — ExitPlanMode piloté par le modèle : il soumet son plan à
                    // l'approbation de l'utilisateur. Le plan est normalisé, rendu à l'écran, et le tour
                    // marqué « en attente d'approbation ». Il n'entre PAS dans planOfTurn (porte de
                    // complétude SF-121-05). Traité ici, avant tout routage par cible — l'outil ne
                    // touche ni la machine ni le stockage, comme set_plan.
                    planTouched.set(true);
                    outcome = applyExitPlan(call, listener, submittedPlan, planSubmitted);
                } else if (teamsReadFailedThisTurn && !fallbackAuthorized
                        && fr.claudegateway.teams.block.TeamsReadFailure.isProjectAnswerTool(call.name())) {
                    // F-89 / SF-89-11 : le SECOND VERROU. Une lecture Teams a échoué dans ce tour et
                    // l'utilisateur n'a pas choisi le repli : on refuse de répondre la question de
                    // fond depuis le poste (bash, read_file, grep…). La règle est vraie, pas suggérée.
                    outcome = ToolOutcome.error(
                            fr.claudegateway.teams.block.TeamsReadFailure.GATE_MESSAGE);
                } else if ("explore".equals(call.name())) {
                    // Délégation (F-39 / SF-39-14, concurrente depuis SF-39-21) : la sous-boucle a déjà
                    // été exécutée AVANT cette boucle (en parallèle avec les autres `explore` du tour) ;
                    // ici on ne fait que RATTACHER sa conclusion à SON appel et IMPUTER sa consommation
                    // au tour, sur ce thread, dans l'ordre des appels (D4/D6). Un `explore` absent de la
                    // carte est un appel au-delà du plafond par message : rien n'a été lancé pour lui.
                    ExplorationOutcome explored = delegatedReads.get(call);
                    if (explored == null) {
                        outcome = ToolOutcome.error("Limite de délégations atteinte pour ce message ("
                                + maxDelegations * requestsInTurn + ") : poursuis toi-même.");
                    } else {
                        inputTokens += explored.inputTokens();
                        outputTokens += explored.outputTokens();
                        cacheReadTokens += explored.cacheReadTokens();
                        cacheWriteTokens += explored.cacheWriteTokens();
                        addDelegatedShare(otherModelShares, model, explored.model(), explored.inputTokens(),
                                explored.outputTokens(), explored.cacheReadTokens(), explored.cacheWriteTokens());
                        listener.onProgress((long) inputTokens + outputTokens);
                        outcome = explored.outcome();
                    }
                } else if ("task".equals(call.name())
                        && delegatedReads.get(call) != null) {
                    // Sous-tâche en LECTURE SEULE (F-121 / SF-121-14) : elle a DÉJÀ tourné dans le
                    // pré-passage parallèle, avec les `explore` du tour. Ici on ne fait que RATTACHER
                    // sa synthèse à SON appel et IMPUTER sa consommation au tour, sur ce thread, dans
                    // l'ordre des appels (D4/D6) — comme `explore` juste au-dessus.
                    ExplorationOutcome readTask = delegatedReads.get(call);
                    inputTokens += readTask.inputTokens();
                    outputTokens += readTask.outputTokens();
                    cacheReadTokens += readTask.cacheReadTokens();
                    cacheWriteTokens += readTask.cacheWriteTokens();
                    addDelegatedShare(otherModelShares, model, readTask.model(), readTask.inputTokens(),
                            readTask.outputTokens(), readTask.cacheReadTokens(), readTask.cacheWriteTokens());
                    listener.onProgress((long) inputTokens + outputTokens);
                    outcome = readTask.outcome();
                    // Même relais au fil de l'eau que la sous-tâche écrivaine (F-150 / SF-150-06) :
                    // la vue vivante montre la synthèse sans attendre le rechargement.
                    String readSynthesis = outcome.content();
                    if (readSynthesis != null && !readSynthesis.isBlank()) {
                        listener.onOutput(readSynthesis);
                    }
                } else if ("task".equals(call.name())) {
                    // Sous-tâche ÉCRIVAINE (F-150 / SF-150-02) : SÉRIELLE (les mutations ne se
                    // parallélisent pas — hors du pré-passage parallèle des délégations en lecture).
                    // La sous-boucle crée un worktree isolé, y agit, rend sa synthèse, et le worktree
                    // est TOUJOURS démonté (D9). Son coût est imputé au tour (D4), comme `explore`.
                    if (parallelTask == null && delegations >= maxDelegations * requestsInTurn) {
                        outcome = ToolOutcome.error("Limite de délégations atteinte pour ce message ("
                                + maxDelegations * requestsInTurn + ") : poursuis toi-même.");
                    } else {
                        TaskOutcome done;
                        if (parallelTask != null) {
                            // F-195 / SF-195-04 : déjà menée avec ses voisines (et déjà comptée).
                            done = parallelTask.outcome();
                        } else {
                            delegations++;
                            done = task(userId, workspace, callId, call, model, apiKey, listener, deadline);
                        }
                        inputTokens += done.inputTokens();
                        outputTokens += done.outputTokens();
                        cacheReadTokens += done.cacheReadTokens();
                        cacheWriteTokens += done.cacheWriteTokens();
                        addDelegatedShare(otherModelShares, model, done.model(), done.inputTokens(),
                                done.outputTokens(), done.cacheReadTokens(), done.cacheWriteTokens());
                        listener.onProgress((long) inputTokens + outputTokens);
                        outcome = done.outcome();
                        // F-150 / SF-150-06 : la synthèse du sous-agent (avec branche/diff, SF-150-05)
                        // est déjà écrite dans la transcription persistée comme SORTIE du bloc `task`
                        // (plus bas) ; on la relaie AUSSI au fil de l'eau, sinon la vue vivante
                        // n'afficherait que la consigne jusqu'au rechargement. Canal onOutput déjà
                        // existant (aucun nouvel événement) : c'est une progression, pas la consigne
                        // système — le cache F-134 n'est pas touché ; le listener NOOP l'ignore.
                        String taskSynthesis = outcome.content();
                        if (taskSynthesis != null && !taskSynthesis.isBlank()) {
                            listener.onOutput(taskSynthesis);
                        }
                    }
                } else if (fr.claudegateway.atelier.proof.ProofToolCatalog.isProofTool(call.name())) {
                    // F-212 / SF-212-03 : les captures de preuve — chaque commande passe la porte et
                    // l'invite comme un bash, puis une seule session sur le poste, rendue en images.
                    outcome = applyProofCapture(userId, workspace, callId, call, listener, deadline, proofsOfTurn);
                } else if (fr.claudegateway.teamsuia.TeamsUiaToolCatalog.isTool(call.name())) {
                    // F-283 / SF-283-05 : lire la conversation Teams ouverte sur le poste — lecture seule, à la
                    // demande ; la mémoire des messages envoyés au sujet (SF-283-03) n'est pas touchée.
                    outcome = applyTeamsUiaRead(userId, workspace, call);
                } else if (fr.claudegateway.atelier.gallery.GalleryToolCatalog.isGalleryTool(call.name())) {
                    // F-278 / SF-278-01 : la galerie d'images du poste — une lecture (politique read_file), rendue
                    // en carrousel dans le fil ; aucune image ne revient au modèle.
                    outcome = applyGallery(userId, workspace, callId, call, listener, deadline, galleriesOfTurn);
                } else if (fr.claudegateway.videos.VideoToolCatalog.isRetoursTool(call.name())) {
                    // F-214 / SF-214-01 : les retours à la seconde, lus par la gateway (lecture seule, user_id).
                    outcome = applyVideoRetours(userId, workspace, call);
                } else if (fr.claudegateway.videos.VideoToolCatalog.isDevisTool(call.name())) {
                    // F-216 / SF-216-01 : le devis est calculé par la gateway, sans accord (gratuit, rien sur le poste).
                    outcome = applyVideoDevis(userId, workspace, call);
                } else if (fr.claudegateway.videos.VideoToolCatalog.isVideoTool(call.name())) {
                    // F-213 / SF-213-01 : la vidéo (ou le son) est rapatriée du poste et rangée par la gateway ;
                    // son bloc est admis dans tout terminal.
                    outcome = applyVideoPublish(userId, workspace, callId, call, listener, videosOfTurn,
                            audiosOfTurn);
                } else if (fr.claudegateway.speech.SpeechToolCatalog.isSpeechTool(call.name())) {
                    // F-215 / SF-215-01 : la voix off est synthétisée par la gateway (relais fournisseur),
                    // déposée sur le poste avec ses mots horodatés ; les auditions publient un bloc audio.
                    outcome = applyVoiceOff(userId, workspace, callId, call, listener, audiosOfTurn,
                            speechCountOfTurn);
                } else if ("recall".equals(call.name())) {
                    // F-162 / SF-162-01 : rappel à la demande. Recherche dans NOTRE historique de
                    // conversation (atelier_messages), côté gateway, indépendamment de la cible
                    // d'exécution (runner/sandbox) : c'est de la recherche + relais sur nos données,
                    // jamais un moteur IA. Isolation user_id + workspace_id portée par la requête.
                    outcome = recall(userId, workspace, call, listener);
                } else if (MAP_SEARCH_TOOL_NAME.equals(call.name())) {
                    // F-174 / SF-174-05 : la carte du poste, interrogée sur l'index côté gateway —
                    // aucun aller-retour poste. Isolation user_id + poste du projet portée par la source.
                    outcome = searchMap(userId, workspace, call);
                } else if (fr.claudegateway.atelier.sujets.SubjectToolCatalog.isSubjectTool(call.name())) {
                    // F-292 : gérer les sujets (corbeille, renommer, périmètre…) — geste de la gateway, au poste.
                    outcome = applySubjectTool(userId, workspace, callId, call, listener);
                } else if (fr.claudegateway.atelier.poste.PosteToolCatalog.isPosteTool(call.name())) {
                    // F-178 : les lectures du terminal du poste, côté gateway, AVANT le volet Radar (dont
                    // le préfixe radar_ couvrirait les lectures Radar du poste). Garde réévaluée.
                    outcome = applyPosteTool(userId, workspace, call);
                } else if (fr.claudegateway.radar.RadarToolCatalog.isRadarTool(call.name())) {
                    // F-104 / SF-104-01 : le registre du Radar vit dans la gateway, pas sur la machine.
                    outcome = executeRadarTool(userId, workspace, call, turnNote);
                } else if (jarvis != null && jarvis.isCalendarTool(call.name())) {
                    // F-243 / SF-243-03 : préparer une pose d'agenda (fil Jarvis seulement) ; posée au « oui ».
                    outcome = executeJarvisCalendarTool(userId, workspace, call);
                } else if (jarvis != null && jarvis.isMailTool(call.name())) {
                    // F-242 / SF-242-05 : le courrier du PO, relayé par la gateway (IMAP/SMTP), fil Jarvis seulement.
                    outcome = executeJarvisMailTool(userId, workspace, call);
                } else if (fr.claudegateway.mail.ClientMailTool.isEmailTool(call.name())) {
                    // F-110 / SF-110-02 : le courriel part de la gateway, jamais de la machine, sans confirmation.
                    outcome = executeEmailTool(userId, workspace, callId, call, listener, emailsOfTurn);
                } else if (fr.claudegateway.pages.PageToolCatalog.isPdfTool(call.name())) {
                    // F-184 / SF-184-04 : le PDF d'une page, imprimé par la gateway ; bloc « PDF prêt ».
                    outcome = applyPagePdf(userId, workspace, callId, call, listener, pagesOfTurn);
                } else if (fr.claudegateway.pages.PageToolCatalog.isPageTool(call.name())) {
                    // F-109 : la page est rangée par la gateway ; son bloc est admis dans tout terminal.
                    outcome = applyPagePublish(userId, workspace, callId, call, listener, pagesOfTurn);
                } else if (fr.claudegateway.presentations.PresentationToolCatalog
                        .isPresentationTool(call.name())) {
                    // F-129 : la présentation (.pptx) est rangée par la gateway comme un artefact.
                    outcome = applyPresentationPublish(userId, workspace, callId, call, listener);
                } else if (fr.claudegateway.decks.DeckToolCatalog.isDeckTool(call.name())) {
                    // F-129 / SF-129-05 : la gateway construit le .pptx et le dépose dans le projet.
                    outcome = applyDeckBuild(userId, workspace, callId, call);
                } else if (fr.claudegateway.office.OfficeToolCatalog.isOfficeTool(call.name())) {
                    // F-129 / SF-129-07 : la gateway construit le .docx / .xlsx et le dépose dans le projet.
                    outcome = applyOfficeBuild(userId, workspace, callId, call);
                } else if (fr.claudegateway.office.SpreadsheetEditToolCatalog.isSpreadsheetEditTool(call.name())) {
                    // F-297 / SF-297-01 : la gateway lit / modifie un classeur existant, chirurgicalement.
                    outcome = applySpreadsheetEdit(userId, workspace, callId, call);
                } else if (fr.claudegateway.diagrams.DiagramToolCatalog.isDiagramTool(call.name())) {
                    // F-142 / SF-142-06 : la gateway rend le diagramme et le dépose dans le projet.
                    outcome = applyDiagramRender(userId, workspace, callId, call);
                } else if (fr.claudegateway.atelier.video.VideoKitToolCatalog.isKitTool(call.name())) {
                    // F-215 / SF-215-03 : la gateway dépose guide, briques et icônes dans le sujet du poste.
                    outcome = applyVideoKit(userId, workspace, callId, call);
                } else if (fr.claudegateway.atelier.actions.TerminalActionToolCatalog
                        .isTerminalActionTool(call.name())) {
                    // F-154 / SF-154-02 : l'action à faire est inscrite par la gateway, dans le terminal.
                    outcome = applyRecordBlocker(userId, workspace, callId, call, listener, attentesOfTurn,
                            requestsOfTurn);
                } else if (OPEN_SUBJECT_TOOL_NAME.equals(call.name())) {
                    // F-179 / SF-179-01 : la passation vers un sujet, résolue par la gateway (user_id + poste).
                    outcome = applyOpenSubject(userId, workspace, callId, call, listener, handoffsOfTurn);
                } else if (SKILL_TOOL_NAME.equals(call.name())) {
                    // F-177 / SF-177-03 : le skill est lu par la gateway (sujet puis poste), jamais deviné.
                    outcome = applySkillTool(userId, workspace, call);
                } else if (GOVERNANCE_PROPOSE_TOOL_NAME.equals(call.name())) {
                    // F-177 / SF-177-02 : la proposition est rangée par la gateway ; rien n'est écrit.
                    outcome = applyGovernanceProposal(userId, workspace, callId, call, listener, proposalsOfTurn);
                } else if (APP_REQUEST_TOOL_NAME.equals(call.name())) {
                    // F-205 / SF-205-01 : le besoin est rangé PROPOSE par la gateway ; rien n'entre au registre.
                    outcome = applyAppRequest(userId, workspace,
                            savedUserMessage != null ? savedUserMessage.getId() : null, callId, call, listener,
                            appRequestsOfTurn);
                } else if (fr.claudegateway.atelier.journey.JourneyToolCatalog.isJourneyTool(call.name())) {
                    // F-176 : le parcours du sujet est tenu par la gateway, jamais par la machine.
                    outcome = applyJourneyTool(userId, workspace, call, requestsOfTurn);
                    if (!outcome.isError()) {
                        // F-208 / SF-208-02 : l'écran relit le parcours PENDANT le tour.
                        try {
                            listener.onJourney(call.name(),
                                    fr.claudegateway.atelier.journey.JourneyToolExecutor.chantier(call.input()));
                        } catch (RuntimeException ex) {
                            log.debug("Relais du parcours ignoré : {}", ex.getMessage());
                        }
                    }
                } else if (fr.claudegateway.runner.process.ProcessToolCatalog.isProcessTool(call.name())) {
                    // F-293 / SF-293-03 : l'avancement des travaux de fond est lu dans la gateway, sans le poste.
                    outcome = applyProcessTool(userId, workspace, call);
                } else if (fr.claudegateway.atelier.routine.RoutineToolCatalog.isRoutineTool(call.name())) {
                    // F-183 / SF-183-01 : la proposition de routine est rangée par la gateway, inactive.
                    outcome = applyRoutineTool(userId, workspace, call);
                } else if (fr.claudegateway.atelier.veille.JarvisWatchToolCatalog.isWatchTool(call.name())) {
                    // F-230 / SF-230-01 : la proposition de veille est rangée par la gateway, inactive.
                    outcome = applyWatchTool(userId, workspace, call);
                } else if (fr.claudegateway.atelier.quickaction.QuickActionToolCatalog.isQuickActionTool(call.name())) {
                    // F-275 / SF-275-02 : les actions rapides sont rangées par la gateway (rien n'est lancé).
                    outcome = applyQuickActionTool(userId, workspace, call);
                } else if (fr.claudegateway.images.ImageToolCatalog.isImageTool(call.name())) {
                    // F-142 / SF-142-04 : l'image décorative est générée par la gateway (relais fournisseur),
                    // rangée, puis déposée dans le projet — jamais un schéma d'architecture.
                    outcome = applyImageGenerate(userId, workspace, callId, call, listener, imageCountOfTurn);
                } else if (parallel != null) {
                    // F-195 / SF-195-03 : déjà exécuté avec les lectures voisines. La sortie captée est
                    // relayée ICI, dans l'ordre des appels, après l'intention d'étape — l'écran voit
                    // chaque commande avec SA sortie, jamais deux sorties entremêlées.
                    parallel.chunks().forEach(listener::onOutput);
                    parallel.offlineHosts().forEach(listener::onRunnerOffline);
                    outcome = parallel.outcome();
                } else {
                    outcome = executeTool(userId, workspace, callId, call, listener, deadline,
                            planOfTurn, cardsOfTurn);
                }
                // F-121 / SF-121-10 : le modèle a TOUCHÉ son plan ce tour (set_plan), y compris pour
                // l'effacer — on le sait pour ne pas re-persister l'ancien plan à tort en fin de tour.
                if ("set_plan".equals(call.name())) {
                    planTouched.set(true);
                }
                // Mémoire des écritures du tour (F-50 / SF-50-02), prise AVANT le crochet : un
                // fichier bloqué reste un fichier écrit, et le contrôle de fin de tour doit le voir.
                if (isFileWrite(call.name()) && !outcome.isError()) {
                    String writtenPath = arg(call.input(), "path");
                    if (writtenPath != null && !writtenPath.isBlank()) {
                        writtenPaths.add(writtenPath);
                    }
                }
                // Premier point d'accroche de la boucle (F-50 / SF-50-01) : après une écriture de
                // fichier aboutie, un contrôle peut transformer le résultat en erreur portant
                // l'action corrective. Sans contrôle enregistré, la ligne est transparente.
                outcome = applyWriteCheckpoint(userId, workspaceId, call, outcome);
                if (outcome.action() != null) {
                    actions.add(outcome.action());
                }
                // F-89 / SF-89-11 : une lecture Teams qui n'a rien rendu d'exploitable, APRÈS réseau
                // ET écran (SF-89-06), devient un échec TYPÉ, VISIBLE et BLOQUANT. Le PREMIER VERROU :
                // un bloc riche d'échec est posé dans le fil (couleur portée par le motif), et le
                // modèle reçoit la règle non négociable de s'arrêter. Pas de repli silencieux.
                String modelContent = outcome.content();
                // Suivi de fraîcheur (F-121 / SF-121-19, étend F-119 / SF-119-05) : APRÈS une lecture
                // ou une écriture aboutie, on tient à jour la connaissance du fil. Une relecture PLEINE
                // dont le contenu a changé joint une note « ce fichier a changé depuis ta lecture » —
                // jamais un refus (la garde dure, elle, a déjà tranché AVANT l'émission, plus haut).
                if (!outcome.isError()) {
                    modelContent = withFreshnessNote(freshness, call, modelContent);
                }
                // F-177 / SF-177-02 (D4) : un write_file direct sur GOUVERNANCE.md ou sous .claude/skills/
                // n'est pas refusé, mais rappelle le circuit de la proposition.
                if (governanceProposals != null && isGovernanceWrite(call)) {
                    modelContent = (modelContent == null ? "" : modelContent) + GOVERNANCE_WRITE_REMINDER;
                }
                if (workspace.isTeamsTerminal()
                        && fr.claudegateway.teams.block.TeamsReadFailure.isReadingTool(call.name())) {
                    java.util.Optional<fr.claudegateway.teams.block.TeamsReadFailure.Reason> readFailure =
                            fr.claudegateway.teams.block.TeamsReadFailure.classify(call.name(),
                                    outcome.content());
                    if (readFailure.isPresent()) {
                        fr.claudegateway.teams.block.TeamsBlockCard failCard =
                                fr.claudegateway.teams.block.TeamsReadFailure.card(readFailure.get());
                        // Le bloc voyage sur l'appel de lecture : relayé au fil de l'eau ET écrit dans
                        // la transcription (comme les autres blocs riches), il survit au rechargement.
                        cardsOfTurn.put(callId, failCard);
                        listener.onCard(callId, failCard);
                        // L'écran garde le résultat BRUT du runner ; le modèle, lui, reçoit l'ordre de
                        // s'arrêter — la règle non négociable, en plus de la garde du second verrou.
                        modelContent = (modelContent == null ? "" : modelContent) + "\n\n"
                                + fr.claudegateway.teams.block.TeamsReadFailure.STOP_INSTRUCTION;
                        teamsReadFailedThisTurn = true;
                    }
                }
                // Multimodal (F-121 / SF-121-15) : une lecture d'image/PDF joint ses sous-blocs média
                // au résultat DU TOUR VIVANT — le fournisseur les voit. La trace/transcription, elle,
                // ne garde que la légende texte (décision D3) : on ne rejoue pas des mégaoctets à
                // chaque tour, le préfixe caché (F-134) reste stable.
                toolResults.add(outcome.mediaBlocks() != null && !outcome.mediaBlocks().isEmpty()
                        ? new AgentContentBlock.ToolResult(callId, modelContent, outcome.isError(),
                                outcome.mediaBlocks())
                        : new AgentContentBlock.ToolResult(callId, modelContent, outcome.isError()));
                // Signal de difficulté (F-119 / SF-119-01) : un résultat en erreur ou un bash en code
                // de sortie ≠ 0 fera remonter l'effort au tour suivant.
                signalThisTurn |= isDifficultySignal(call, outcome);
                // Mémoire du tour (SF-39-03) : l'appel ET son résultat, appariés — le fournisseur
                // refuse un tool_use orphelin au rejeu.
                tracedCalls.add(new AtelierToolTrace.Call(callId, call.name(), call.input(),
                        AtelierToolTrace.boundResult(modelContent), outcome.isError()));
                resultCutChars += AtelierToolTrace.cutChars(modelContent);
                // Transcription du tour (SF-39-17) : ce que l'écran relit après un rechargement.
                // Elle ne l'était pas, et une coupure de connexion effaçait tout ce qui s'était
                // passé — l'acquis §4 n°7 de F-30 ne valait pas pour le moteur qui exécute.
                // F-210 / SF-210-01 : les outils de questions n'ont pas de bloc — leur état a son relevé.
                if (!fr.claudegateway.atelier.questions.QuestionToolCatalog.isQuestionTool(call.name())) {
                    transcript.add(new AtelierTurnReport.Block(call.name(), transcriptCommand(call), callId,
                            null, outcome.content() == null ? "" : outcome.content(),
                            outcome.content() != null, outcome.isError(), false,
                            // Le BLOC RICHE (F-89 / SF-89-02), s'il y en a un : c'est ce qui fait
                            // qu'une carte de réunion survit au rechargement, comme le reste du fil.
                            // `null` partout ailleurs — donc dans tout terminal de projet.
                            cardsOfTurn.get(callId),
                            // Le reçu d'un courriel (F-110 / SF-110-02) : le bloc « Courriel envoyé » survit au
                            // rechargement, dans tous les terminaux.
                            emailsOfTurn.get(callId),
                            // Le bloc « Page publiée » (F-109 / SF-109-03) : il survit au rechargement, partout.
                            pagesOfTurn.get(callId),
                            // La carte d'une attente (F-175 / SF-175-05) : elle survit au rechargement.
                            attentesOfTurn.get(callId),
                            // Le bloc de passation (F-179 / SF-179-01) : la carte [Ouvrir le sujet] y survit.
                            handoffsOfTurn.get(callId),
                            // La carte de proposition (F-177 / SF-177-02) : [Appliquer] y survit.
                            proposalsOfTurn.get(callId),
                            // La carte « Enregistrer ce besoin ? » (F-205 / SF-205-01) : [Enregistrer] y survit.
                            appRequestsOfTurn.get(callId),
                            // Les captures de preuve (F-212 / SF-212-03) : vignettes et relevés y survivent.
                            proofsOfTurn.get(callId),
                            // Les blocs vidéo et audio (F-213 / SF-213-01) : le lecteur y survit.
                            videosOfTurn.get(callId),
                            audiosOfTurn.get(callId),
                            // La galerie d'images (F-278 / SF-278-01) : le carrousel y survit.
                            galleriesOfTurn.get(callId)));
                }
                // F-121 / SF-121-11 — LA FILE EST CONSULTÉE ENTRE LES APPELS D'OUTILS, et plus
                // seulement à la frontière d'itération. Une précision déposée pendant un `bash` de
                // 90 s ou au milieu d'une rafale de cinq outils était jusqu'ici ni prise ni
                // ANNONCÉE avant la fin de la rafale : l'écran affichait « en attente » et
                // l'utilisateur se croyait ignoré. Ici, dès l'appel fini, elle est persistée,
                // annoncée « prise en compte », et jointe au message de résultats de CETTE étape —
                // le modèle la lira donc à l'étape suivante, d'où `iteration + 2`.
                //
                // Ce qui ne change PAS : rien n'est interrompu. Une précision n'annule jamais un
                // appel en vol — le geste qui arrête reste l'interruption (F-38 / SF-38-07) —, et
                // la conversation n'est toujours pas modifiée pendant un appel au fournisseur (D2).
                String betweenCalls =
                        takeAndRecordSteers(listener, userId, workspace, iteration + 2, steerIdsOfTurn);
                if (betweenCalls != null) {
                    interjectionsBetweenCalls.add(betweenCalls);
                    requestsInTurn++;
                    requestsOfTurn.add(betweenCalls);
                    deadline = extendedDeadline(deadline, startedAt);
                    iterationCap = extendedIterationCap(iterationCap);
                }
            }
            // Après TOUS les `tool_result` : le fournisseur exige que les résultats d'outils ouvrent
            // le message utilisateur. Le texte qui suit est la voix de l'utilisateur, pas un
            // résultat — d'où l'étiquette.
            if (!interjectionsBetweenCalls.isEmpty()) {
                toolResults.add(new AgentContentBlock.Text(
                        String.join("\n\n", interjectionsBetweenCalls)));
            }
            messages.add(AgentMessage.assistant(assistantBlocks));
            messages.add(AgentMessage.toolResults(toolResults));
            // Le raisonnement du modèle est rangé AVEC l'étape (F-134 / SF-134-04). Sans lui, le
            // tour suivant rejouait un message assistant amputé de son premier bloc : le ruban
            // différait de celui que le fournisseur avait mis en cache, et tout était réécrit.
            trace.add(new AtelierToolTrace.Step(spokenText, List.copyOf(tracedCalls),
                    thoughtsOf(turn), usedServerTools(turn)));
            // Le tour suivant remonte à l'effort normal si ce tour a rencontré une difficulté
            // (F-119 / SF-119-01) : c'est là — après un résultat d'outil — qu'il faut réfléchir le plus.
            escalateNextTurn = signalThisTurn;
            // F-210 / SF-210-01 : une étape qui n'a porté QUE des outils de questions (état du tour, sans
            // travail) est rendue au budget d'étapes — au plus deux fois par tour.
            if (questionStepsRefunded < 2 && !callsOfTurn.isEmpty() && callsOfTurn.stream().allMatch(
                    c -> fr.claudegateway.atelier.questions.QuestionToolCatalog.isQuestionTool(c.name()))) {
                questionStepsRefunded++;
                iterationCap++;
            }

            if (interruptedTurns.remove(turnKey(userId, workspace))) {
                // Interruption arrivée pendant les outils de ce tour : on s'arrête sans rappeler le
                // fournisseur — l'appel runner en vol a déjà reçu son tool_cancel.
                finalText = INTERRUPTED_REPLY;
                interrupted = true;
                break;
            }
            if (iteration == iterationCap - 1) {
                finalText = (spokenText == null || spokenText.isBlank())
                        ? "J'ai atteint la limite d'étapes pour ce message ; relance-moi pour continuer."
                        : spokenText;
                budgetExhausted = true;
            }
        }
        } catch (RuntimeException | Error cut) {
            recordCutTurn(userId, workspace, hosted, model, inputTokens, outputTokens, cacheReadTokens,
                    cacheWriteTokens, cacheWriteShortTokens, webSearchRequests, otherModelShares,
                    lastServedModel[0], startedAt,
                    iterationsUsed, cut, jarvisOrigin);
            // F-245 / SF-245-03 — le tour délégué a échoué : sa ligne-lien passe à « échec » (best-effort).
            if (jarvis != null && jarvisLinkId != null) {
                jarvis.finishLink(userId, jarvisLinkId, null, false);
            }
            if (jarvis != null && jarvisDelegationId != null) {
                jarvisWorkOfTurn.remove(turnKey(userId, workspace));
                jarvis.delegationFailed(userId, jarvisDelegationId);
            }
            announceDelegation(userId, jarvisDelegationId, workspace, jarvisDelegationLabel, null, true);
            throw cut;
        }
        // F-195 / SF-195-05 : arrêté sur son budget alors que plusieurs demandes sont arrivées — on dit
        // lesquelles, pour que celle qui n'a pas abouti ne disparaisse pas sans trace.
        if (budgetExhausted && requestsOfTurn.size() > 1) {
            finalText = finalText + unfinishedRequestsNote(requestsOfTurn);
        }
        // Le constat sur la machine ne survit pas au tour (F-93 / SF-93-04).
        machineOfTurn.remove(turnKey(userId, workspace));
        // La marque de mutation non plus (F-148 / SF-148-07).
        mutatedTurns.remove(turnKey(userId, workspace));

        if (hosted) {
            // Le projet et son poste voyagent avec le décompte (F-61 / SF-61-01) : c'est ce qui
            // permettra de dire plus tard combien CE client a coûté. Le poste est celui du moment
            // du tour — déplacer le projet demain ne doit pas déplacer la dépense d'hier.
            // Chaque nature de token à son prix (F-63) : l'entrée au plein tarif, le cache au sien.
            // Le VOLUME enregistré ne bouge pas — `TurnTokens` le recompose — mais ce qui est
            // décompté du quota cesse de facturer au plein tarif des tokens relus au dixième.
            // Le modèle voyage avec le décompte (F-133 / SF-133-01) : à volume égal, un tour
            // d'Opus coûte cinq fois un tour de Haiku. C'est le modèle DEMANDÉ pour la session —
            // la boucle maison ne fait pas remonter celui que le fournisseur rapporte, et les
            // deux ne diffèrent que si le fournisseur substitue, ce qu'il ne fait pas ici.
            TurnTokens recorded =
                    new TurnTokens(Math.max(0, inputTokens - cacheReadTokens - cacheWriteTokens),
                            outputTokens, cacheReadTokens, cacheWriteTokens, cacheWriteShortTokens);
            // Pas de temps de session ici : la boucle maison n'a pas de bac à sable
            // facturé, seuls les Managed Agents en ont un (F-133 / SF-133-08).
            TurnExtras recordedExtras = new TurnExtras(webSearchRequests, 0L);
            if (jarvisOrigin) {
                // F-244 / SF-244-01 — un tour né de Jarvis porte son origine jusqu'au journal (poste OPUS).
                quotaService.recordUsage(userId, recorded, recordedExtras, null, model,
                        otherModelShares.isEmpty() ? null : toTurnTokens(otherModelShares),
                        otherModelShares.isEmpty() ? null : lastServedModel[0], workspaceId, workspace.getHostId(),
                        JARVIS_OPUS);
            } else if (otherModelShares.isEmpty()) {
                quotaService.recordUsage(userId, recorded, recordedExtras, null, model, workspaceId,
                        workspace.getHostId());
            } else {
                // Tour servi en partie par un modèle de repli (F-172 / SF-172-03) : le quota est
                // décompté sur le total comme avant ; le relevé chiffre chaque part à son tarif et
                // inscrit le modèle réellement servi.
                quotaService.recordUsage(userId, recorded, recordedExtras, null, model,
                        toTurnTokens(otherModelShares), lastServedModel[0], workspaceId,
                        workspace.getHostId());
            }
        }
        // F-216 / SF-216-02 : après l'inscription du tour — les vidéos publiées pendant ce tour en ont reçu le coût ;
        // leur attente est levée et les devis achevés sont clos. Jamais au point de faire échouer le tour.
        if (videoCostTracker != null) {
            try {
                videoCostTracker.turnEnded(userId, workspaceId);
            } catch (RuntimeException e) {
                log.warn("Coût des vidéos : fin de tour non traitée ({})", e.getClass().getSimpleName());
            }
        }

        // Jamais de message vide dans l'historique (SF-28-18) : il serait relu au tour suivant et
        // refusé par le fournisseur, condamnant le projet.
        log.info("Tour d'atelier terminé : {} étape(s), {} s, {} tokens — arrêt : {}",
                iterationsUsed, Math.max(0L, (System.currentTimeMillis() - startedAt) / 1000L),
                inputTokens + outputTokens,
                refusalStop ? "refus du fournisseur"
                        : runawayCause(stopCause(interrupted, spendCapReached, finalText), runawayRelaunches));
        // F-188 / SF-188-03 : la même fin de tour, en base — des nombres, jamais de contenu.
        int[] runnerCounts = turnRunnerCounters.remove(turnKey(userId, workspace));
        // F-296 / SF-296-03 : les délégations de lecture du tour, pour la mesure et la note jointe à la réponse.
        ReadDelegationFailures.Tally readDelegationTally = readDelegationTallies.remove(turnKey(userId, workspace));
        // La trajectoire rangée, calculée une fois ici : la mesure y lit ce que le rangement retire
        // (F-229 / SF-229-01), le message assistant la persiste plus bas. Même document qu'avant,
        // augmenté de faits sans contenu seulement quand il y a lieu.
        AtelierToolTrace.Stored storedTrace = new AtelierToolTrace(List.copyOf(trace)).store(contextEditedInTurn);
        // F-276 / SF-276-02 : le ruban envoyé du tour, rangé avec sa réponse plus bas.
        String sentRibbonJson = sentRibbonJson(ribbonBroken, messages, ribbonStart, finalAnswerBlocks,
                interrupted || spendCapReached
                        || (finalText != null && finalText.startsWith(BUDGET_REACHED_REPLY)),
                finalText, savedUserMessage == null ? null : savedUserMessage.getId(), steerIdsOfTurn);
        if (turnMeasureWriter != null) {
            turnMeasureWriter.write(new fr.claudegateway.atelier.measure.TurnMeasure(userId,
                    workspaceId, workspace.getHostId(), model, java.time.Instant.now(),
                    Math.max(0L, System.currentTimeMillis() - startedAt), iterationsUsed,
                    refusalStop ? "refus du fournisseur"
                            : runawayCause(stopCause(interrupted, spendCapReached, finalText), runawayRelaunches),
                    maxContextTokens, totalContextTokens, firstPassCacheWrite, laterCacheWrite,
                    inputTokens, outputTokens, cacheReadTokens, cacheWriteTokens,
                    webSearchRequests, runnerCounts == null ? 0 : runnerCounts[0],
                    runnerCounts == null ? 0 : runnerCounts[1], workspace.getTurnChantier(),
                    ribbonOfTurn(lastSentMessages, ribbonDivergence,
                            resultCutChars + storedTrace.droppedChars(),
                            replayFacts == null ? null : replayFacts.ribbonTurns,
                            sentRibbonJson == null ? null : (long) sentRibbonJson.length(), prefixHashes),
                    new fr.claudegateway.atelier.measure.TurnMeasure.Provider(firstCacheMissReason,
                            firstCacheMissedTokens, firstThinkingReplayed, firstThinkingDropped,
                            thinkingDroppedTotal, previousResponseId),
                    readDelegationTally == null ? null
                            : new fr.claudegateway.atelier.measure.TurnMeasure.Delegations(readDelegationTally.calls(),
                                    readDelegationTally.failures(), readDelegationTally.accessDenied()),
                    (long) cacheWriteShortTokens));
        }
        // F-125 / SF-125-01 : le marqueur de fin de tour parle au produit, pas au lecteur. Les
        // contrôles de fin de tour l'ont déjà lu sur `finalText` (plus haut, et en rejeu sur un
        // blocage) ; on le retire ici, AVANT persistance et renvoi, pour qu'il ne se retrouve jamais
        // dans le fil. Le strip d'abord, le repli ensuite : une réponse réduite au seul marqueur ne
        // doit pas persister vide (contrat SF-28-18).
        // F-192 / SF-192-01 : le bloc « Et maintenant ? » parle au produit — retiré du texte AVANT
        // persistance, toujours, même illisible. Un tour interrompu ou coupé au plafond ne propose rien :
        // le terminal propose déjà « Reprendre ».
        fr.claudegateway.atelier.nextsteps.NextStepsBlock.Extraction nextStepsExtraction =
                fr.claudegateway.atelier.nextsteps.NextStepsBlock.extract(finalText);
        // F-196 / SF-196-01 : en chantier guidé ouvert, la gateway rattache chaque suite au plan RÉEL
        // (relu maintenant : le plan a pu avancer pendant le tour), met les étapes d'abord et garde au
        // plus un approfondissement. Hors chantier ouvert (Libre, Clos) : suites inchangées.
        // F-209 / SF-209-01 : deux colonnes (Chantier / Hors chantier), plafonds séparés ; une étape dont
        // l'attente est ouverte est bloquée — l'état des attentes est lu une fois, best-effort.
        fr.claudegateway.atelier.nextsteps.ChantierAnchor.Anchored anchoredSteps;
        if (interrupted || spendCapReached || nextStepsExtraction.steps().isEmpty()) {
            anchoredSteps = new fr.claudegateway.atelier.nextsteps.ChantierAnchor.Anchored(List.of(), null);
        } else {
            fr.claudegateway.atelier.journey.SubjectJourney journeyForSteps = journeyOf(userId, workspace);
            anchoredSteps = fr.claudegateway.atelier.nextsteps.ChantierAnchor.apply(nextStepsExtraction.steps(),
                    journeyForSteps, waitsOf(userId, workspace, journeyForSteps));
            if (workspace.isTurnSplitView()) {
                // F-221 / SF-221-05 : un volet du split ne propose que les suites de son chantier.
                anchoredSteps = fr.claudegateway.atelier.nextsteps.ChantierAnchor.chantierOnly(anchoredSteps);
            }
        }
        List<fr.claudegateway.atelier.nextsteps.NextStep> nextSteps = anchoredSteps.steps();
        // F-210 / SF-210-01 : les questions du tour sont closes — abouties si le tour l'est, sinon non
        // abouties — puis relayées une dernière fois et rangées dans le relevé.
        questionsOfTurn.close(!interrupted && !spendCapReached && !budgetExhausted && !refusalStop);
        fr.claudegateway.atelier.questions.TurnQuestions.Snapshot questionsSnapshot = questionsOfTurn.snapshot();
        // F-210 / SF-210-02 : une réponse par question — chaque bloc <<question>> lu, ses suites rattachées
        // au chantier comme les suites globales (pas de suites pour un tour interrompu ou coupé au plafond).
        // Une question annoncée sans bloc, quand d'autres en ont, devient non aboutie.
        if (questionsSnapshot != null) {
            boolean anchorSteps = !interrupted && !spendCapReached;
            fr.claudegateway.atelier.journey.SubjectJourney journeyAtEnd = anchorSteps
                    && questionsSnapshot.fusion() == null ? journeyOf(userId, workspace) : null;
            java.util.Map<String, String> waitsAtEnd = waitsOf(userId, workspace, journeyAtEnd);
            List<fr.claudegateway.atelier.questions.QuestionAnswers.Answer> answers =
                    fr.claudegateway.atelier.questions.QuestionAnswers.parse(finalText, questionsSnapshot,
                            anchorSteps ? steps -> splitFiltered(workspace,
                                    fr.claudegateway.atelier.nextsteps.ChantierAnchor.apply(steps, journeyAtEnd,
                                            waitsAtEnd)) : null);
            questionsOfTurn.markUnanswered(fr.claudegateway.atelier.questions.QuestionAnswers.unanswered(answers));
            questionsSnapshot = questionsOfTurn.snapshot().withAnswers(answers);
            listener.onQuestions(questionsSnapshot);
        }
        // F-210 / SF-210-02 : aucun marqueur de question n'est persisté — le texte reste lisible partout
        // (écran d'avant F-210, historique rejoué au modèle, terminal Teams).
        String reply = nonEmptyReply(stripTurnMetadata(fr.claudegateway.atelier.questions.QuestionAnswers
                .readable(nextStepsExtraction.text(), questionsSnapshot)));
        // F-296 / SF-296-03 : une lecture déléguée en échec est dite par la gateway, même si l'agent l'omet.
        reply = reply + ReadDelegationFailures.turnNote(readDelegationTally);
        // SF-277-05 : un autre modèle a répondu (panne du modèle demandé, refus replié) — jamais en silence. Rien à
        // la voix : Jarvis lirait la note.
        if (!viaJarvis && !jarvisOrigin) {
            reply = reply + ServedModelNote.of(model, standInModels);
        }
        // F-296 / SF-296-06 : l'écart au contrat de sortie qui persiste après la relance se voit, et ouvre le
        // prochain passage du même skill dans ce terminal.
        if (outputContractSkill[0] != null && outputContract[0] != null && outputContractChecks > 0) {
            String carryKey = contractCarryKey(userId, workspace, outputContractSkill[0]);
            if (outputContractKos.isEmpty()) {
                outputContractCarry.remove(carryKey);
            } else {
                reply = reply + fr.claudegateway.atelier.skills.OutputContractCheck.incompleteBanner(outputContractKos);
                outputContractCarry.put(carryKey, "[Contrôle de sortie] Le passage précédent de ce skill s'est arrêté "
                        + "INCOMPLET. Commence par ces écarts :\n- " + String.join("\n- ", outputContractKos));
            }
        }
        // F-304 / SF-304-01 : les faits restés non relus après la relance se voient, dans la réponse et sur l'encart.
        reply = reply + fr.claudegateway.atelier.factcheck.MessageFacts.banner(messageFactVerdict);
        // F-314 / SF-314-01 : les totaux restés sans relevé après la relance se voient aussi.
        reply = reply + fr.claudegateway.atelier.releve.CountCheck.banner(countVerdict);
        // F-314 / SF-314-02 : un total corrigé pendant ce tour retrouve les messages DÉJÀ ENVOYÉS avec l'ancien.
        if (sentTotals != null && !jarvisOrigin) { // jamais à la voix : Jarvis lirait la section
            reply = reply + sentTotals.sectionFor(userId, workspace, java.time.Instant.ofEpochMilli(startedAt), reply);
        }
        // F-308 / SF-308-02 : le tour ne finit pas en silence en laissant filer une tâche de fond encore en cours.
        // Hors terminal Teams (pas d'encart) et hors voix (Jarvis la lirait). Best-effort : jamais bloquant.
        if (processToolExecutor != null && !viaJarvis && !jarvisOrigin
                && workspace != null && !workspace.isTeamsTerminal()) {
            reply = reply + processToolExecutor.runningTurnNote(userId, workspace);
        }
        long activeSeconds = Math.max(0L, (System.currentTimeMillis() - startedAt) / 1000L);
        // Relevé du tour rangé dans la colonne d'affichage existante (F-39 / SF-39-15, D-L8-6) :
        // sans lui, le coût du tour et le motif de son arrêt disparaîtraient au rechargement — et
        // c'est précisément après un rechargement qu'on se demande pourquoi un tour s'est arrêté.
        // Le coût réel du tour (F-133 / SF-133-02), calculé une fois, ici : le relevé le garde en
        // DOLLARS — la monnaie où le fournisseur facture —, et la conversion en euros se fait à la
        // lecture, au taux du moment. Figer un montant converti ferait mentir un vieux relevé dès
        // que le change bouge.
        TurnTokens turnTokens =
                new TurnTokens(Math.max(0, inputTokens - cacheReadTokens - cacheWriteTokens),
                        outputTokens, cacheReadTokens, cacheWriteTokens, cacheWriteShortTokens);
        java.math.BigDecimal costUsd = otherModelShares.isEmpty()
                ? quotaService.costOf(turnTokens, new TurnExtras(webSearchRequests, 0L), model)
                : quotaService.costOf(turnTokens, new TurnExtras(webSearchRequests, 0L), model,
                        toTurnTokens(otherModelShares));
        // La part de contexte RELUE plutôt que réécrite (F-134 / SF-134-03) : relire coûte un
        // vingtième d'écrire, si bien que ce seul chiffre dit d'un coup d'œil si le cache fait son
        // travail — et une régression future s'y verra sans avoir à interroger la base.
        Integer reusedPercent = fr.claudegateway.quota.TurnCostView.reusedPercent(turnTokens);
        AtelierTurnReport report = new AtelierTurnReport(inputTokens, outputTokens, activeSeconds,
                interrupted, spendCapReached, planOfTurn.get(), List.copyOf(transcript), costUsd);
        // F-239 / SF-239-12 — un tour né de Jarvis compte dans le compteur de Jarvis (best-effort, jamais bloquant).
        if (jarvisOrigin && jarvis != null) {
            try {
                jarvis.addOpus(userId, () -> costUsd);
            } catch (RuntimeException e) {
                log.debug("Compteur Jarvis : tour Opus non compté ({})", e.getClass().getSimpleName());
            }
        }
        // F-295 / SF-295-03 : le tour se rattache au chantier qu'il a fait avancer (fil du sujet), jamais au seul fait
        // qu'un chantier soit ouvert ; le message et les précisions de l'utilisateur suivent sa réponse.
        Integer attributedChantier = workspace.turnAttributedChantier();
        if (workspace.getTurnChantier() == null && attributedChantier != null) {
            attachTurnToChantier(userId, workspaceId, savedUserMessage == null ? null : savedUserMessage.getId(),
                    steerIdsOfTurn, attributedChantier);
        }
        AtelierMessage assistant = messageRepository.save(AtelierMessage.builder()
                .workspaceId(workspaceId).userId(userId).role("ASSISTANT")
                .chantierNumber(attributedChantier)
                // F-231 / SF-231-06 : la réponse d'un tour né à la voix porte la même marque.
                .via(viaJarvis ? AtelierMessage.VIA_JARVIS : null)
                .content(reply)
                .toolTrace(storedTrace.json())
                .terminalJson(fr.claudegateway.atelier.releve.CountCheck.attachTo(
                        fr.claudegateway.atelier.factcheck.MessageFacts.attachTo(
                        fr.claudegateway.atelier.questions.TurnQuestions.attachTo(
                                fr.claudegateway.atelier.nextsteps.NextStepsBlock.attachTo(report.toJson(),
                                        nextSteps, anchoredSteps.chantier()), questionsSnapshot),
                        messageFactVerdict), countVerdict))
                .build());
        // F-276 / SF-276-02 : le tour tel qu'il est parti, pour un rejeu à l'identique. Best-effort.
        if (sentRibbonStore != null && sentRibbonJson != null && assistant != null && assistant.getId() != null) {
            sentRibbonStore.save(userId, assistant.getId(), sentRibbonJson);
        }
        // F-313 / SF-313-01 : le relecteur indépendant, sur ses propres fils. Rend la main aussitôt, ne lève jamais.
        if (messageReviewService != null && !workspace.isTeamsTerminal()) {
            messageReviewService.reviewAfterTurn(userId, workspaceId, assistant, trace);
        }
        // F-162 / SF-162-06 : embed la réponse de l'assistant pour le rappel sémantique — asynchrone,
        // best-effort (NONE par défaut ⇒ ne fait rien).
        embedForRecall(assistant);
        // F-306 / SF-306-01 : une fiche réunion (bloc ```fiche-reunion) est rangée pour l'écran /reunion. Best-effort.
        if (meetingBriefCapture != null && assistant != null) {
            meetingBriefCapture.capture(userId, workspace, assistant.getId(), reply);
        }
        // F-247 / SF-247-04 (Z1) — les sorties d'outils du tour partent à l'extraction d'état : une soumission en
        // mémoire, le travail s'insère dans la file durable sur un fil de remise. Jamais bloquant.
        if (jarvis != null) {
            jarvis.afterTurn(userId, workspaceId, assistant);
        }
        // F-311 / SF-311-01 — l'échange part au relevé des décisions : une soumission en mémoire, jamais bloquante.
        if (decisionNotes != null && assistant != null) {
            decisionNotes.afterTurn(userId, workspaceId, assistant.getId());
        }
        // F-245 / SF-245-03 (D5) — la ligne-lien du fil Jarvis passe à « fait » (ligne 🎙 de la réponse) ou
        // « interrompu », et pointe la réponse. Best-effort, jamais bloquant.
        if (jarvis != null && jarvisLinkId != null) {
            jarvis.finishLink(userId, jarvisLinkId, assistant, interrupted);
        }
        if (jarvis != null && jarvisDelegationId != null) {
            // F-270 / SF-270-01 — l'issue du travail : interrompu, en attente d'un « oui », ou fait.
            jarvisWorkOfTurn.remove(turnKey(userId, workspace));
            jarvis.delegationFinished(userId, jarvisDelegationId, interrupted, reply);
        }
        // F-272 / SF-272-05 — la réponse posée en annonce AVANT la fin du flux (« done ») : l'écran qui la dit la clôt ;
        // l'écran fermé ou en pause la dira à la reprise.
        announceDelegation(userId, jarvisDelegationId, workspace, jarvisDelegationLabel, assistant, interrupted);

        // F-136 / SF-136-01 — la carte du client a pu changer pendant ce tour (promotion). On la
        // relit MAINTENANT, une fois la réponse prête : lire au début d'un tour coûterait six
        // allers-retours vers la machine avant le premier mot du modèle. Ne bloque pas, ne lève pas.
        hostKnowledge.refreshAfterTurn(userId, workspaceId);

        // F-148 / SF-148-06 — les sources de la consigne (CLAUDE.md, STATE/PLAN du sujet, arborescence,
        // skills) ont pu changer pendant ce tour. On les relit MAINTENANT, une fois la réponse prête,
        // pour les servir depuis la base au tour suivant sans aller-retour runner d'amorçage. Throttlé
        // (~30 s/projet), asynchrone, repli passant : ne bloque pas, ne lève pas. Fichiers cœur =
        // CLAUDE.md + STATE/PLAN (mêmes chemins que ci-dessus), skills bornés au catalogue annoncé.
        java.util.List<String> promptCoreFiles = new ArrayList<>();
        promptCoreFiles.add("CLAUDE.md");
        // F-177 / SF-177-01 : le GOUVERNANCE.md du projet (celui du poste au terminal du poste) est une
        // source de la consigne au même titre que CLAUDE.md.
        promptCoreFiles.add(fr.claudegateway.atelier.promptsource.PromptSourceStore.GOVERNANCE_FILE);
        promptCoreFiles.addAll(SUBJECT_STATE_FILES);
        promptSource.refreshAfterTurn(userId, workspace, promptCoreFiles,
                AtelierChatService::isSkillPath, MAX_SKILLS_ANNOUNCED);

        // F-148 / SF-148-07 — l'arborescence a pu changer pendant ce tour. On relit l'index de repo
        // MAINTENANT, une fois la réponse prête, pour servir `glob` depuis la base au tour suivant.
        // Throttlé, asynchrone, repli passant : ne bloque pas, ne lève pas.
        repoIndex.refreshAfterTurn(userId, workspace);

        // F-148 / SF-148-08 — on mémorise « question -> conclusion (+ fichiers touchés) », mais SEULEMENT
        // pour un tour ABOUTI : ni interrompu, ni coupé au plafond, réponse non vide. Un tour inachevé
        // n'a pas de conclusion fiable — l'enregistrer polluerait le rappel. Asynchrone, par poste,
        // repli passant. Les fichiers sont les chemins distincts des actions du tour.
        if (!interrupted && !spendCapReached && reply != null && !reply.isBlank()) {
            java.util.List<String> touchedFiles = actions.stream()
                    .map(AtelierAction::path)
                    .filter(path -> path != null && !path.isBlank())
                    .distinct()
                    .toList();
            resolutionMemory.recordAfterTurn(userId, workspace, userText, reply, touchedFiles);
        }

        // F-121 / SF-121-10 — persistance du mode et du plan par thread (le workspace). Best-effort :
        // NONE tant que le store n'est pas branché (comportement d'avant SF-121-10). Le plan retenu est,
        // dans l'ordre : celui soumis (exit_plan_mode), sinon celui posé ce tour (set_plan) — y compris
        // un effacement explicite —, sinon le plan reporté inchangé. Un plan vide ou entièrement terminé
        // remet la colonne à null (rien à reprendre). Le mode ACT (le défaut) est stocké null.
        AtelierPlan planToPersist;
        if (!submittedPlan.get().isEmpty()) {
            planToPersist = submittedPlan.get();
        } else if (planTouched.get()) {
            planToPersist = planOfTurn.get();
        } else {
            planToPersist = carriedPlan;
        }
        String planJson = planToPersist.isEmpty() || planToPersist.isComplete()
                ? null
                : planToPersist.toJson();
        String modeToPersist = turnMode == AgentTurnMode.ACT ? null : turnMode.name();
        threadStateStore.persist(userId, workspaceId, modeToPersist, planJson);

        return new AtelierChatResult(reply, actions, assistant.getId(), inputTokens, outputTokens,
                activeSeconds, spendCapReached, costUsd, reusedPercent, planSubmitted.get(), nextSteps,
                anchoredSteps.chantier(), fr.claudegateway.atelier.releve.CountCheck.mergeInto(
                        fr.claudegateway.atelier.factcheck.MessageFacts.toJson(messageFactVerdict), countVerdict));
    }

    /**
     * Prend les précisions en attente, les <b>persiste</b>, les <b>annonce</b>, et rend le texte
     * <b>unique</b> à joindre à la conversation (F-39 / SF-39-19, F-84 / SF-84-06, étiquetage et
     * coalescence F-121 / SF-121-11).
     *
     * <p>Trois invariants :</p>
     * <ul>
     *   <li><b>Un seul bloc</b> pour toutes les précisions prises ensemble : le modèle ne reçoit
     *       plus une rafale de messages utilisateur nus (« ressenti messages multiples ») ;</li>
     *   <li><b>étiquetées et datées</b> à l'instant du <b>dépôt</b> : le modèle sait que quelqu'un
     *       a parlé pendant son travail, et quand ;</li>
     *   <li><b>persistées brutes</b>, à leur place chronologique et sous le {@code user_id} du
     *       tour : le fil rechargé montre ce que l'utilisateur a écrit, pas notre habillage.</li>
     * </ul>
     *
     * <p>Une précision au texte blanc est annoncée mais n'est ni persistée ni envoyée : un bloc de
     * texte vide est refusé par le fournisseur ({@code 400}) et condamnerait le projet.</p>
     *
     * @param readAtStep étape à laquelle le modèle lira ces précisions (à partir de 1)
     * @return le texte à joindre à la conversation, ou {@code null} s'il n'y a rien à joindre
     */
    private String takeAndRecordSteers(AtelierProgressListener listener, UUID userId,
            Workspace workspace, int readAtStep, List<UUID> recordedIds) {
        UUID workspaceId = workspace.getId();
        List<AtelierProgressListener.AtelierSteer> taken = listener.takeSteers();
        if (taken.isEmpty()) {
            return null;
        }
        StringBuilder joined = new StringBuilder();
        for (AtelierProgressListener.AtelierSteer steer : taken) {
            // F-282 / SF-282-04 : la marque « suite » de la précision est lue puis retirée avant tout usage.
            boolean continuation = ComplementFollowUp.isContinuation(steer.text());
            // F-285 / SF-285-01 : la carte Teams de la précision (marque lue, puis retirée avec la marque « suite »).
            UUID teamsCollectionId = TeamsCardRef.idIn(steer.text());
            String text = steer.text() == null ? "" : ComplementFollowUp.withoutMark(steer.text()).trim();
            if (!text.isEmpty()) {
                AtelierMessage savedSteer = messageRepository.save(AtelierMessage.builder()
                        .workspaceId(workspaceId).userId(userId).role("USER").content(text)
                        .chantierNumber(workspace.getTurnChantier())
                        .continuation(continuation ? Boolean.TRUE : null)
                        .teamsCollectionId(teamsCollectionId)
                        .build());
                // F-162 / SF-162-06 : les précisions sont aussi de la parole de l'utilisateur — embeddées
                // pour le rappel sémantique, best-effort (NONE par défaut ⇒ ne fait rien).
                embedForRecall(savedSteer);
                // F-276 / SF-276-02 : la précision part DANS le ruban du tour ; sa ligne ne sera pas rejouée deux fois.
                if (recordedIds != null && savedSteer != null && savedSteer.getId() != null) {
                    recordedIds.add(savedSteer.getId());
                }
                if (joined.length() > 0) {
                    joined.append("\n\n");
                }
                joined.append(interjection(steer.queuedAtMs(), text));
                if (continuation) {
                    joined.append('\n').append(ComplementFollowUp.STEER_CONTINUATION_NOTE);
                }
                // F-282 / SF-282-01 : la capture collée pendant le tour REJOINT cette réponse — consommée et rattachée
                // à la précision, elle n'est plus resservie au tour suivant par la fenêtre F-115.
                String attachedNote = attachSteerDeposits(userId, workspaceId, text, savedSteer);
                if (attachedNote != null) {
                    joined.append('\n').append(attachedNote);
                }
            }
            listener.onSteerApplied(steer, readAtStep);
        }
        return joined.length() == 0 ? null : joined.toString();
    }

    /**
     * Les pièces d'une précision (F-282 / SF-282-01) : les dépôts que ses marqueurs {@code [Image #N = chemin]}
     * désignent — du même compte et du même projet, non consommés — sont consommés et rattachés à la précision
     * persistée. Rend la ligne à joindre sous l'interjection, ou {@code null}. Best-effort : un échec n'empêche jamais
     * la précision d'être lue.
     */
    private String attachSteerDeposits(UUID userId, UUID workspaceId, String text, AtelierMessage savedSteer) {
        if (depositConsumptionService == null) {
            return null;
        }
        java.util.Set<String> paths = ComplementFollowUp.markedPaths(text);
        if (paths.isEmpty()) {
            return null;
        }
        try {
            fr.claudegateway.atelier.deposit.DepositConsumptionService.MessageDeposits deposits =
                    depositConsumptionService.consumeForSteer(userId, workspaceId, paths);
            if (deposits.isEmpty()) {
                return null;
            }
            if (savedSteer != null && savedSteer.getId() != null) {
                depositConsumptionService.linkToMessage(userId, workspaceId, deposits.depositIds(), savedSteer.getId());
            }
            return deposits.note();
        } catch (RuntimeException ex) {
            log.debug("Pièces de la précision ignorées (best-effort) : {}", ex.getMessage());
            return null;
        }
    }

    /**
     * Une précision telle que le modèle la voit : <b>étiquetée</b> et <b>datée</b> de son dépôt
     * (F-121 / SF-121-11).
     */
    static String interjection(long queuedAtMs, String text) {
        long at = queuedAtMs > 0 ? queuedAtMs : System.currentTimeMillis();
        return INTERJECTION_LABEL
                + INTERJECTION_STAMP.format(
                        java.time.Instant.ofEpochMilli(at).atZone(INTERJECTION_ZONE))
                + "] " + text;
    }

    /**
     * Les blocs de raisonnement d'une itération, sous la forme que la trace sait conserver
     * (F-134 / SF-134-04).
     *
     * <p>Ils sont <b>recopiés, jamais reconstruits</b> : le fournisseur les signe et exige de les
     * retrouver inchangés. Un bloc sans signature ni charge expurgée n'est pas retenu — il
     * n'apporte rien au rejeu et pourrait être refusé.</p>
     */
    /**
     * Vrai si la réponse a utilisé un outil serveur du fournisseur (F-117 / SF-117-11) : ses blocs ne
     * sont pas gardés par la trace, donc ses raisonnements ne se rejoueront pas à l'identique.
     */
    private static boolean usedServerTools(AgentTurn turn) {
        return turn.reasoning().stream().anyMatch(AgentContentBlock.ServerTool.class::isInstance);
    }

    /**
     * Historique sans aucun bloc de raisonnement (F-117 / SF-117-11), pour la relance unique après un
     * 400 structurel. Un message réduit à rien est écarté : l'assainisseur refuserait de l'envoyer.
     */
    static List<AgentMessage> withoutReasoning(List<AgentMessage> messages) {
        List<AgentMessage> kept = new ArrayList<>(messages.size());
        for (AgentMessage message : messages) {
            List<AgentContentBlock> blocks = message.content().stream()
                    .filter(block -> !(block instanceof AgentContentBlock.Reasoning)
                            && !(block instanceof AgentContentBlock.RedactedReasoning))
                    .toList();
            if (blocks.size() == message.content().size()) {
                kept.add(message);
            } else if (!blocks.isEmpty()) {
                kept.add(new AgentMessage(message.role(), blocks, message.effort()));
            }
        }
        return kept;
    }

    /**
     * La conversation, chaque image remplacée par une note (F-310 / SF-310-01). Même nombre de messages et de blocs :
     * les appels d'outils gardent leur résultat, la légende reste.
     */
    static List<AgentMessage> withoutImages(List<AgentMessage> messages) {
        List<AgentMessage> kept = new ArrayList<>(messages.size());
        for (AgentMessage message : messages) {
            kept.add(new AgentMessage(message.role(), withoutImageBlocks(message.content()), message.effort()));
        }
        return kept;
    }

    private static List<AgentContentBlock> withoutImageBlocks(List<AgentContentBlock> blocks) {
        List<AgentContentBlock> kept = new ArrayList<>(blocks.size());
        for (AgentContentBlock block : blocks) {
            kept.add(switch (block) {
                case AgentContentBlock.Image image ->
                        fr.claudegateway.agent.AgentImageFitter.omittedNote("le modèle l'a refusée");
                case AgentContentBlock.ToolResult result when result.blocks() != null ->
                        new AgentContentBlock.ToolResult(result.toolUseId(), result.content(), result.isError(),
                                withoutImageBlocks(result.blocks()));
                default -> block;
            });
        }
        return kept;
    }

    /**
     * Une conversation rebâtie doit finir par l'utilisateur (F-277 / SF-277-06) : sinon le fournisseur refuse (« must
     * end with a user message ») et le fil reste muet. Le message du tour est alors remis à la fin.
     */
    static List<AgentMessage> endingWithUser(List<AgentMessage> messages, String consigne) {
        if (messages.isEmpty() || "assistant".equals(messages.get(messages.size() - 1).role())) {
            messages.add(AgentMessage.userText(consigne));
        }
        return messages;
    }

    private static List<AtelierToolTrace.Thought> thoughtsOf(AgentTurn turn) {
        List<AtelierToolTrace.Thought> thoughts = new ArrayList<>(turn.reasoning().size());
        for (AgentContentBlock block : turn.reasoning()) {
            AtelierToolTrace.Thought thought = switch (block) {
                case AgentContentBlock.Reasoning reasoning ->
                        new AtelierToolTrace.Thought(reasoning.text(), reasoning.signature(), null);
                case AgentContentBlock.RedactedReasoning redacted ->
                        new AtelierToolTrace.Thought(null, null, redacted.data());
                default -> null;
            };
            if (thought != null && !thought.isEmpty()) {
                thoughts.add(thought);
            }
        }
        return List.copyOf(thoughts);
    }

    /**
     * Historique <b>rejouable</b> auprès du fournisseur (SF-28-18) : les messages de l'atelier, moins
     * ceux qu'il refuserait.
     *
     * <p>Deux filtres, et deux seulement :</p>
     * <ul>
     *   <li>les messages au contenu <b>blanc</b> sont écartés — l'API rejette un bloc de texte vide
     *       ({@code 400 "text content blocks must be non-empty"}), et un seul suffit à rendre muet
     *       tout le projet. Ceux déjà écrits en base avant SF-28-18 sont ainsi neutralisés sans
     *       toucher à la base, ni à ce que l'écran montre de l'historique (décision D4) ;</li>
     *   <li>les messages <b>assistant en tête</b> sont écartés — une conversation doit commencer par
     *       un message utilisateur. Le cas ne se produit qu'après le filtre précédent, ou après une
     *       suppression manuelle.</li>
     * </ul>
     *
     * <p><b>Alternance</b> (F-117 / SF-117-08) : ce rejeu peut produire des messages de <b>même rôle
     * consécutifs</b> — deux {@code user} d'affilée quand un tour a échoué en laissant un message
     * utilisateur sans réponse assistant (fil « agenor »), ou un {@code tool_result} (user) suivi d'un
     * nouveau {@code user}. On <b>ne s'appuie plus</b> ici sur l'idée, fausse pour {@code claude-opus-5},
     * que « deux {@code user} consécutifs sont acceptés » : elle provoquait un {@code 400 invalid_request}.
     * La séquence est <b>assainie au point d'envoi</b> (fusion des mêmes rôles consécutifs) par
     * {@code AnthropicAgentProvider}/{@code AgentMessageSanitizer}, ce qui répare aussi rétroactivement
     * un fil déjà en mauvais état.</p>
     */
    /**
     * Historique rejoué d'un fil (F-117 / SF-117-01) : le message de résumé de compaction s'il y en a
     * un, en tête, puis les messages depuis la frontière {@code chatThreadStartedAt}. Sans résumé, le
     * résultat est celui d'avant F-117 — seule la frontière filtre le rejeu (SF-39-04).
     */
    private List<AgentMessage> buildReplayMessages(UUID userId, Workspace workspace) {
        return buildReplayMessages(userId, workspace, null);
    }

    /**
     * Même rejeu, en relevant au passage ce que la mesure du ruban doit savoir (F-229 / SF-229-01).
     * {@code facts} ne change rien à la liste rendue ; {@code null} = rien à relever.
     */
    private List<AgentMessage> buildReplayMessages(UUID userId, Workspace workspace, ReplayFacts facts) {
        return buildReplayMessages(userId, workspace, facts, true);
    }

    /** {@code withRibbons} faux : chaque tour repart de sa trajectoire bornée (F-310 / SF-310-02). */
    private List<AgentMessage> buildReplayMessages(UUID userId, Workspace workspace, ReplayFacts facts,
            boolean withRibbons) {
        List<AgentMessage> messages = new ArrayList<>();
        AgentMessage summary = AtelierCompactionService.summaryPrefix(workspace);
        if (summary != null) {
            messages.add(summary);
        }
        List<AtelierMessage> past = workspace.getChatThreadStartedAt() == null
                ? messageRepository.findByWorkspaceIdAndUserIdOrderByCreatedAtAsc(workspace.getId(), userId)
                : messageRepository.findByWorkspaceIdAndUserIdAndCreatedAtGreaterThanEqualOrderByCreatedAtAsc(
                        workspace.getId(), userId, workspace.getChatThreadStartedAt());
        // F-235 / SF-235-04 (D12) : les échanges rapides de Jarvis ne sont JAMAIS rejoués comme des tours (ce serait
        // insérer des messages au milieu d'un historique déjà envoyé : cache cassé) ; ils parviennent par une note.
        if (past.stream().anyMatch(AtelierMessage::isFastBrain)) {
            past = past.stream().filter(m -> !m.isFastBrain())
                    .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        }
        // F-221 / SF-221-01 : le fil du tour ne relit que le passé commun et le sien, regroupé par tour.
        List<AtelierMessage> thread = threadOf(userId, workspace.getId(), workspace.getTurnChantier(), past);
        int offset = messages.size();
        java.util.Map<UUID, AtelierSentRibbon> ribbons = withRibbons ? sentRibbonsOf(userId, thread)
                : java.util.Map.of();
        messages.addAll(replayableHistory(thread, replayedTraceTurns, facts, ribbons, this::replayLink));
        if (facts != null) {
            facts.summaryPresent = summary != null;
            if (facts.lastTurnStart >= 0) {
                facts.lastTurnStart += offset;
            }
            facts.windowMoved = replayWindowMoved(thread, replayedTraceTurns);
        }
        return messages;
    }

    /**
     * Où et pourquoi le ruban du premier appel quitte celui du tour précédent du même fil (F-229 /
     * SF-229-01). Ne modifie jamais {@code messages}. Rend {@code null} sans mesure ou sur panne.
     */
    private fr.claudegateway.atelier.measure.RibbonDivergence ribbonDivergence(UUID userId, Workspace workspace,
            List<AgentMessage> messages, ReplayFacts facts) {
        if (turnMeasureWriter == null || facts == null) {
            return null;
        }
        try {
            fr.claudegateway.atelier.measure.RibbonFingerprint previous =
                    fr.claudegateway.atelier.measure.RibbonFingerprint.parse(turnMeasureWriter.previousFingerprint(
                            userId, workspace.getId(), workspace.getTurnChantier()));
            if (previous == null) {
                return fr.claudegateway.atelier.measure.RibbonDivergence.noPrevious();
            }
            fr.claudegateway.atelier.measure.RibbonFingerprint current =
                    fr.claudegateway.atelier.measure.RibbonFingerprint.of(messages);
            AtelierToolTrace.Facts traceFacts = AtelierToolTrace.factsOf(facts.lastTrace);
            int turnStartBlock = facts.lastTurnStart < 0 ? -1
                    : fr.claudegateway.atelier.measure.RibbonFingerprint.of(
                            messages.subList(0, Math.min(facts.lastTurnStart, messages.size()))).size();
            return fr.claudegateway.atelier.measure.RibbonDivergence.compare(previous, current,
                    new fr.claudegateway.atelier.measure.RibbonDivergence.Signals(turnStartBlock,
                            traceFacts.stepsDropped(), traceFacts.reasoningDropped(), traceFacts.contextEdited(),
                            facts.summaryPresent, facts.windowMoved));
        } catch (RuntimeException ex) {
            log.debug("Divergence du ruban non mesurée (best-effort) : {}", ex.getMessage());
            return null;
        }
    }

    /**
     * Le ruban du tour à ranger (F-229 / SF-229-01) : l'empreinte de la dernière requête envoyée, la
     * divergence relevée au premier appel et ce que le rangement retire. Jamais d'exception.
     */
    /**
     * Le ruban envoyé du tour en JSON (F-276 / SF-276-02), ou {@code null} s'il ne doit pas être rangé.
     *
     * <ul>
     *   <li>Conversation rebâtie pendant le tour (débordement compacté, séquence réassainie) : non rangé.</li>
     *   <li>Fin normale : les messages du tour suivis de la dernière réponse réelle.</li>
     *   <li>Arrêt à une frontière d'étape (interruption, budget, plafond) : clos par le texte du tour,
     *       comme le rejeu d'avant.</li>
     *   <li>Tout autre arrêt (réponse coupée, refus, emballement, débordement, synthèse forcée) : non
     *       rangé — rejeu d'avant pour ce tour.</li>
     * </ul>
     */
    static String sentRibbonJson(boolean broken, List<AgentMessage> messages, int start,
            List<AgentContentBlock> finalAnswer, boolean endsAtBoundary, String finalText, UUID from,
            List<UUID> steerIds) {
        if (broken || from == null || messages == null || start < 0 || start >= messages.size()) {
            return null;
        }
        List<AgentMessage> sent = new ArrayList<>(messages.subList(start, messages.size()));
        boolean endsWithAnswer = "assistant".equals(sent.get(sent.size() - 1).role());
        if (finalAnswer != null) {
            if (endsWithAnswer) {
                return null; // Reprise d'une pause suivie d'une fin : forme non rejouable à coup sûr.
            }
            sent.add(AgentMessage.assistant(finalAnswer));
        } else if (endsAtBoundary) {
            if (!endsWithAnswer) {
                String close = stripTurnMetadata(finalText);
                sent.add(AgentMessage.assistant(List.of(new AgentContentBlock.Text(
                        close == null || close.isBlank() ? "(tour arrêté)" : close))));
            }
        } else {
            return null;
        }
        String json = new AtelierSentRibbon(from, steerIds, sent).toJson();
        if (json == null) {
            log.info("Ruban envoyé non rangé : vide ou au-delà de {} caractères.", AtelierSentRibbon.MAX_CHARS);
        }
        return json;
    }

    /** Niveau d'effort en vigueur après {@code messages} : la dernière consigne glissée, sinon {@code root}. */
    static String lastReplayedEffort(List<AgentMessage> messages, String root) {
        String effort = root;
        for (AgentMessage message : messages) {
            if (message.isEffortDirective()) {
                effort = message.effort();
            }
        }
        return effort;
    }

    private static fr.claudegateway.atelier.measure.TurnMeasure.Ribbon ribbonOfTurn(List<AgentMessage> lastSent,
            fr.claudegateway.atelier.measure.RibbonDivergence divergence, long replayCutChars) {
        return ribbonOfTurn(lastSent, divergence, replayCutChars, null, null);
    }

    private static fr.claudegateway.atelier.measure.TurnMeasure.Ribbon ribbonOfTurn(List<AgentMessage> lastSent,
            fr.claudegateway.atelier.measure.RibbonDivergence divergence, long replayCutChars,
            Integer ribbonReplayedTurns, Long ribbonChars) {
        return ribbonOfTurn(lastSent, divergence, replayCutChars, ribbonReplayedTurns, ribbonChars, null);
    }

    /**
     * Empreintes {@code [consigne, outils]} du 1er appel (F-305 / SF-305-01), ou {@code null} sur panne : une mesure
     * perdue ne coûte jamais un tour.
     */
    static String[] prefixHashes(String system, List<AgentTool> tools) {
        try {
            return new String[] {fr.claudegateway.atelier.measure.PrefixHashes.system(system),
                    fr.claudegateway.atelier.measure.PrefixHashes.tools(tools)};
        } catch (RuntimeException ex) {
            log.debug("Empreintes de la consigne non calculées (best-effort) : {}", ex.getMessage());
            return null;
        }
    }

    /**
     * La divergence reclassée selon les empreintes du tour précédent (F-305 / SF-305-01). Une empreinte précédente
     * absente (ligne d'avant SF-305-01) ne compte jamais comme un changement.
     */
    static fr.claudegateway.atelier.measure.RibbonDivergence withPrefixChange(
            fr.claudegateway.atelier.measure.RibbonDivergence divergence, String[] current, String[] previous) {
        if (current == null || previous == null || previous.length < 2) {
            return divergence;
        }
        boolean systemChanged = previous[0] != null && !previous[0].equals(current[0]);
        boolean toolsChanged = previous[1] != null && !previous[1].equals(current[1]);
        return fr.claudegateway.atelier.measure.RibbonDivergence.withPrefixChange(divergence, systemChanged,
                toolsChanged);
    }

    private static fr.claudegateway.atelier.measure.TurnMeasure.Ribbon ribbonOfTurn(List<AgentMessage> lastSent,
            fr.claudegateway.atelier.measure.RibbonDivergence divergence, long replayCutChars,
            Integer ribbonReplayedTurns, Long ribbonChars, String[] prefixHashes) {
        String fingerprint = null;
        try {
            if (lastSent != null) {
                fingerprint = fr.claudegateway.atelier.measure.RibbonFingerprint.of(lastSent).toJson();
            }
        } catch (RuntimeException ex) {
            log.debug("Empreinte du ruban non calculée (best-effort) : {}", ex.getMessage());
        }
        return new fr.claudegateway.atelier.measure.TurnMeasure.Ribbon(fingerprint, divergence,
                Math.max(0L, replayCutChars), ribbonReplayedTurns, ribbonChars,
                prefixHashes == null ? null : prefixHashes[0], prefixHashes == null ? null : prefixHashes[1]);
    }

    /**
     * Ce que le rejeu relève pour classer la divergence du ruban (F-229 / SF-229-01). Local au tour,
     * jamais partagé : le service est un singleton.
     */
    static final class ReplayFacts {
        /** Le rejeu commence par un résumé de compaction. */
        boolean summaryPresent;
        /** La fenêtre des tours rejoués avec leur trajectoire a avancé depuis le tour précédent. */
        boolean windowMoved;
        /** Position, dans la liste rejouée, du premier message du dernier tour achevé ; -1 si aucun. */
        int lastTurnStart = -1;
        /** Trajectoire rangée du dernier tour achevé (document brut), ou {@code null}. */
        String lastTrace;
        /** Tours rejoués depuis leur ruban envoyé (F-276 / SF-276-02). */
        int ribbonTurns;
    }

    /**
     * Vrai si la fenêtre de rejeu des trajectoires (F-134 / SF-134-01) a franchi un palier entre le tour
     * précédent et celui-ci : le tour précédent s'est rejoué avec un assistant de moins dans le fil.
     */
    static boolean replayWindowMoved(List<AtelierMessage> thread, int traceTurns) {
        int assistants = 0;
        for (AtelierMessage message : thread) {
            if ("ASSISTANT".equalsIgnoreCase(message.getRole())) {
                assistants++;
            }
        }
        return assistants > 0 && untracedTurns(assistants, traceTurns) != untracedTurns(assistants - 1, traceTurns);
    }

    /**
     * Ce que voit le fil {@code chantier} parmi {@code past} (F-221 / SF-221-01) — la même règle pour le
     * rejeu et pour l'historique affiché ({@link ChantierThread}).
     */
    List<AtelierMessage> threadOf(UUID userId, UUID workspaceId, Integer chantier, List<AtelierMessage> past) {
        java.time.OffsetDateTime openedAt = null;
        if (chantier != null && journeyService != null) {
            try {
                openedAt = journeyService.chantierOpenedAt(userId, workspaceId, chantier).orElse(null);
            } catch (RuntimeException ex) {
                log.debug("Ouverture du chantier illisible (best-effort) : {}", ex.getMessage());
            }
        }
        return ChantierThread.byTurn(ChantierThread.visibleTo(past, chantier, openedAt));
    }

    /**
     * Les rubans envoyés des tours de la fenêtre tracée (F-276 / SF-276-02), par message assistant. Vide sans
     * magasin, coupe-circuit ouvert ou panne : le rejeu d'avant s'applique alors à chaque tour.
     */
    private java.util.Map<UUID, AtelierSentRibbon> sentRibbonsOf(UUID userId, List<AtelierMessage> thread) {
        if (sentRibbonStore == null || !sentRibbonStore.replayEnabled() || thread.isEmpty()) {
            return java.util.Map.of();
        }
        int traceFrom = firstTracedIndex(thread, replayedTraceTurns);
        List<UUID> ids = new ArrayList<>();
        for (int index = traceFrom; index < thread.size(); index++) {
            AtelierMessage message = thread.get(index);
            if ("ASSISTANT".equalsIgnoreCase(message.getRole()) && message.getId() != null) {
                ids.add(message.getId());
            }
        }
        java.util.Map<UUID, AtelierSentRibbon> ribbons = new java.util.HashMap<>();
        sentRibbonStore.load(userId, ids).forEach((id, json) -> {
            AtelierSentRibbon ribbon = AtelierSentRibbon.parse(json);
            if (ribbon != null) {
                ribbons.put(id, ribbon);
            }
        });
        return ribbons;
    }

    static List<AgentMessage> replayableHistory(List<AtelierMessage> past, int traceTurns,
            ReplayFacts facts) {
        return replayableHistory(past, traceTurns, facts, java.util.Map.of());
    }

    /**
     * Le rejeu, avec les rubans envoyés (F-276 / SF-276-02) : un tour de la fenêtre tracée dont le ruban est
     * connu repart <b>tel qu'il a été envoyé</b> — à l'octet près — à la place de ses lignes (message
     * utilisateur, précisions, réponse). Une ligne du groupe que le ruban ne porte pas est rejouée après lui,
     * comme avant. Sans ruban, rien ne change.
     */
    static List<AgentMessage> replayableHistory(List<AtelierMessage> past, int traceTurns,
            ReplayFacts facts, java.util.Map<UUID, AtelierSentRibbon> ribbons) {
        return replayableHistory(past, traceTurns, facts, ribbons, java.util.function.UnaryOperator.identity());
    }

    /**
     * F-288 / SF-288-03 — {@code linkReplay} : le texte court d'une ligne-lien du fil Jarvis (F-245 / SF-245-03, D6),
     * fourni par le port Jarvis ; l'identité sans Jarvis.
     */
    static List<AgentMessage> replayableHistory(List<AtelierMessage> past, int traceTurns,
            ReplayFacts facts, java.util.Map<UUID, AtelierSentRibbon> ribbons,
            java.util.function.UnaryOperator<String> linkReplay) {
        int traceFrom = firstTracedIndex(past, traceTurns);
        java.util.Map<Integer, RibbonSpan> spans = ribbonSpans(past, traceFrom, ribbons);
        List<AgentMessage> messages = new ArrayList<>(past.size());
        // F-229 / SF-229-01 : où commence chaque tour dans la liste rejouée — un message utilisateur
        // qui suit une réponse (ou ouvre le fil). Relevé seulement, la liste n'en dépend pas.
        int turnStart = -1;
        boolean afterAnswer = true;
        for (int index = 0; index < past.size(); index++) {
            RibbonSpan span = spans.get(index);
            if (span != null) {
                // F-276 / SF-276-02 : le tour tel qu'il est parti. Ses lignes étrangères suivent, comme avant.
                AtelierMessage answer = past.get(span.end());
                if (facts != null) {
                    facts.lastTurnStart = messages.size();
                    facts.lastTrace = answer.getToolTrace();
                    facts.ribbonTurns++;
                }
                messages.addAll(span.ribbon().messages());
                for (AtelierMessage extra : span.extras()) {
                    String text = extra.isLink()
                            ? linkReplay.apply(extra.getContent())
                            : extra.getContent();
                    if (text != null && !text.isBlank()) {
                        messages.add(new AgentMessage("user", List.of(new AgentContentBlock.Text(text))));
                    }
                }
                afterAnswer = true;
                index = span.end();
                continue;
            }
            AtelierMessage message = past.get(index);
            String content = message.getContent();
            if (content == null || content.isBlank()) {
                continue;
            }
            boolean assistant = "ASSISTANT".equalsIgnoreCase(message.getRole());
            if (assistant && messages.isEmpty()) {
                continue;
            }
            // F-245 / SF-245-03 (D6) — une ligne-lien du fil Jarvis est rejouée en texte court (« [Transmis à …] ») :
            // Opus sait ce qui a été confié, jamais le contenu du chantier. Les user consécutifs sont fusionnés par le
            // sanitiseur.
            if (message.isLink()) {
                content = linkReplay.apply(content);
            }
            if (facts != null) {
                if (!assistant && afterAnswer) {
                    turnStart = messages.size();
                    afterAnswer = false;
                } else if (assistant) {
                    facts.lastTurnStart = turnStart;
                    facts.lastTrace = message.getToolTrace();
                    afterAnswer = true;
                }
            }
            if (assistant && index >= traceFrom) {
                // Trajectoire du tour (SF-39-03) rejouée AVANT sa réponse finale : l'agent retrouve
                // ce qu'il a fait, au lieu de le refaire. Une trajectoire illisible rend une liste
                // vide et le message retombe sur le texte seul, comme avant.
                messages.addAll(AtelierToolTrace.fromJson(message.getToolTrace()).replay());
            }
            messages.add(new AgentMessage(assistant ? "assistant" : "user",
                    List.of(new AgentContentBlock.Text(content))));
        }
        return messages;
    }

    /** Un tour à rejouer depuis son ruban : de la ligne qui l'ouvre ({@code start}) à sa réponse ({@code end}). */
    record RibbonSpan(int end, AtelierSentRibbon ribbon, List<AtelierMessage> extras) {
    }

    /**
     * Où commencent les tours à rejouer depuis leur ruban (F-276 / SF-276-02). Un ruban n'est retenu que si
     * la ligne qui l'ouvre précède sa réponse dans le fil, sans autre réponse entre les deux, et si le tour
     * est dans la fenêtre tracée. Les lignes du groupe qui ne sont ni l'ouverture ni une précision du
     * ruban sont gardées à part ({@code extras}). Toute incohérence rend le rejeu d'avant pour ce tour.
     */
    static java.util.Map<Integer, RibbonSpan> ribbonSpans(List<AtelierMessage> past, int traceFrom,
            java.util.Map<UUID, AtelierSentRibbon> ribbons) {
        java.util.Map<Integer, RibbonSpan> spans = new java.util.HashMap<>();
        if (ribbons == null || ribbons.isEmpty()) {
            return spans;
        }
        for (int end = Math.max(0, traceFrom); end < past.size(); end++) {
            AtelierMessage answer = past.get(end);
            if (!"ASSISTANT".equalsIgnoreCase(answer.getRole()) || answer.getId() == null) {
                continue;
            }
            AtelierSentRibbon ribbon = ribbons.get(answer.getId());
            if (ribbon == null) {
                continue;
            }
            int start = -1;
            for (int i = end - 1; i >= 0; i--) {
                AtelierMessage row = past.get(i);
                if ("ASSISTANT".equalsIgnoreCase(row.getRole())) {
                    break;
                }
                if (ribbon.from().equals(row.getId())) {
                    start = i;
                    break;
                }
            }
            if (start < 0) {
                continue;
            }
            List<AtelierMessage> extras = new ArrayList<>();
            for (int i = start + 1; i < end; i++) {
                AtelierMessage row = past.get(i);
                if (!ribbon.rows().contains(row.getId())) {
                    extras.add(row);
                }
            }
            spans.put(start, new RibbonSpan(end, ribbon, List.copyOf(extras)));
        }
        return spans;
    }

    /**
     * Index à partir duquel un message assistant est rejoué <b>avec</b> sa trajectoire d'outils
     * (SF-39-03) : au moins les {@code traceTurns} derniers tours (F-119 / SF-119-03, défaut 12),
     * la coupure se déplaçant <b>par paliers</b> (F-134 / SF-134-01).
     *
     * <p><b>Pourquoi les paliers.</b> Cette coupure comptait les tours <b>depuis la fin</b> : elle
     * avançait donc d'un cran à <b>chaque</b> tour, et le tour qui cessait d'être tracé
     * <b>changeait de forme</b> — au <b>début</b> du préfixe envoyé au fournisseur. Or l'API met en
     * cache un <b>préfixe</b> : tout ce qui suit un octet modifié doit être réécrit. Le préfixe
     * mutait donc à chaque tour, par construction, et le cache ne pouvait pas prendre. Mesuré en
     * production avant ce correctif : <b>14 à 16 %</b> du contexte relu au-delà du douzième tour
     * (contre 90 % en deçà), et <b>98 % du coût d'un tour</b> en écriture de cache — l'écriture
     * coûtant <b>vingt fois</b> la lecture.</p>
     *
     * <p>La coupure est désormais calculée <b>depuis le début</b> et ne bouge que tous les
     * {@code traceTurns} tours : une mutation sur douze, au lieu d'une par tour.</p>
     *
     * <p><b>La qualité ne peut pas y perdre</b>, et c'est ce qui rend le changement recevable au
     * regard de la contrainte de F-130 : le nombre de tours rejoués avec leurs traces passe de
     * <b>exactement</b> {@code traceTurns} à <b>entre</b> {@code traceTurns} <b>et</b>
     * {@code 2×traceTurns−1}. Il n'est <b>jamais inférieur</b> à ce qu'il était. Le modèle voit
     * autant ou plus de preuves qu'avant, jamais moins.</p>
     *
     * <p><b>Et le contexte supplémentaire coûte moins cher</b> : ces tours sont <b>relus</b> du
     * cache à un dixième du tarif d'entrée, au lieu d'être réécrits au double. Plus de contexte,
     * moins cher — c'est tout l'intérêt d'un cache qui prend.</p>
     */
    // Visible pour les tests : la propriété à garantir — « la coupure ne bouge qu'aux paliers » —
    // est arithmétique, et se vérifie ici bien mieux qu'à travers dix couches de service.
    static int firstTracedIndex(List<AtelierMessage> past, int traceTurns) {
        if (traceTurns <= 0) {
            // Fenêtre absurde : tout est tracé, comme avant que la fenêtre n'existe. Jamais de
            // division par zéro sur un réglage.
            return 0;
        }
        int assistants = 0;
        for (AtelierMessage message : past) {
            if ("ASSISTANT".equalsIgnoreCase(message.getRole())) {
                assistants++;
            }
        }
        int untraced = untracedTurns(assistants, traceTurns);
        if (untraced == 0) {
            return 0;
        }
        int seen = 0;
        for (int index = 0; index < past.size(); index++) {
            if ("ASSISTANT".equalsIgnoreCase(past.get(index).getRole())) {
                seen++;
                if (seen > untraced) {
                    return index;
                }
            }
        }
        return 0;
    }

    /**
     * Le palier (F-134 / SF-134-01) : combien de tours, en partant du DÉBUT, sont laissés en texte
     * seul. Il ne change qu'aux multiples de la fenêtre — c'est là, et seulement là, que le préfixe
     * mute. Zéro pour une fenêtre absurde ou un fil plus court qu'elle.
     */
    static int untracedTurns(int assistants, int traceTurns) {
        if (traceTurns <= 0 || assistants <= traceTurns) {
            return 0;
        }
        return ((assistants - traceTurns) / traceTurns) * traceTurns;
    }

    /**
     * Cause d'arrêt du tour, en un mot, pour le journal (SF-39-17). Déduite des drapeaux et des
     * réponses de repli — jamais du texte du modèle, qui n'a rien à faire dans un journal serveur.
     */
    private static String stopCause(boolean interrupted, boolean spendCapReached, String finalText) {
        if (interrupted) {
            return "interruption";
        }
        if (spendCapReached) {
            return "plafond de consommation";
        }
        if (finalText != null && finalText.startsWith(BUDGET_REACHED_REPLY)) {
            return "budget de temps";
        }
        if (TRUNCATED_REPLY.equals(finalText)) {
            return "réponse coupée au plafond de sortie";
        }
        if (PROMPT_TOO_LONG_REPLY.equals(finalText)) {
            return "contexte débordé malgré compaction";
        }
        if (IMAGE_REJECTED_REPLY.equals(finalText)) {
            return "image refusée par le fournisseur";
        }
        if (MALFORMED_SEQUENCE_REPLY.equals(finalText)) {
            return "séquence de messages invalide malgré réassainissement";
        }
        if (RUNAWAY_REPLY.equals(finalText)) {
            return RUNAWAY_TWICE_CAUSE;
        }
        return "réponse rendue";
    }

    /** Cause d'arrêt mesurée d'un tour rendu après une relance d'emballement (F-172 / SF-172-07). */
    static final String RUNAWAY_RELAUNCHED_CAUSE = "emballement coupé et relancé";
    /** Cause d'arrêt mesurée d'un tour abandonné après deux emballements (F-172 / SF-172-07). */
    static final String RUNAWAY_TWICE_CAUSE = "emballement coupé deux fois";

    /**
     * Cause d'arrêt, marquée quand le tour a été rendu grâce à une relance d'emballement
     * (F-172 / SF-172-07) — pour le compteur de la mesure J+7. Toute autre cause (interruption,
     * plafond…) prime : elle dit mieux comment le tour a fini.
     */
    static String runawayCause(String cause, int runawayRelaunches) {
        if (runawayRelaunches > 0 && "réponse rendue".equals(cause)) {
            return RUNAWAY_RELAUNCHED_CAUSE;
        }
        return cause;
    }

    /**
     * Réponse à persister : celle du tour, ou le message de dernier recours. Dernier filet après la
     * résolution SF-125-07 (qui a déjà conservé le texte produit ou joué la synthèse) : un message
     * vide en base condamnerait tout le projet (SF-28-18), il ne doit jamais en rester.
     */
    private static String nonEmptyReply(String finalText) {
        return finalText == null || finalText.isBlank() ? LAST_RESORT_REPLY : finalText;
    }

    /**
     * Texte non vide donné au MODÈLE quand un crochet de fin de tour est rejoué sur un tour au texte
     * vide (F-125 / SF-125-07). Jamais persisté ni affiché — voir {@link #EMPTY_TEXT_MODEL_GUARD}.
     */
    private static String modelGuardText(String finalText) {
        return finalText == null || finalText.isBlank() ? EMPTY_TEXT_MODEL_GUARD : finalText;
    }

    /**
     * Passe de <b>synthèse forcée</b> (F-125 / SF-125-07), jouée UNE seule fois à la clôture d'un
     * tour qui n'a produit <b>aucun</b> texte pour l'utilisateur. Un seul aller-retour, SANS outils
     * (« pas de plomberie ») et HORS de tout crochet de fin de tour : elle ne peut ni exécuter
     * d'action ni relancer un blocage, et sa consommation entre dans les compteurs du tour. Sur échec
     * (API, budget), elle rend le message de dernier recours plutôt que de laisser le tour vide.
     */
    private AgentTurn forceSynthesis(String system, List<AgentMessage> messages, String apiKey,
            AgentTurnMode turnMode) {
        List<AgentMessage> synthMessages = new ArrayList<>(messages);
        synthMessages.add(AgentMessage.userText(SYNTHESIS_PROMPT));
        AgentTurnRequest request = new AgentTurnRequest(model, system, synthMessages,
                List.of(), apiKey, AgentReasoning.none(), contextPolicy, turnMode,
                fr.claudegateway.agent.AgentCallShape.conversation());
        try {
            return agentProvider.nextTurn(request);
        } catch (RuntimeException ex) {
            log.info("Passe de synthèse de fin de tour en échec ({}) : dernier recours rendu.",
                    ex.getMessage());
            return new AgentTurn(LAST_RESORT_REPLY, List.of(), true, 0, 0);
        }
    }

    /**
     * Le commentaire-marqueur de fin de tour (F-52), lu par le produit et jamais par le lecteur.
     *
     * <p>Casse et espaces libres, corps quelconque jusqu'au {@code -->} fermant, plusieurs
     * occurrences retirées. On ne vise <b>que</b> ce marqueur précis (« fin-de-tour ») : tout autre
     * commentaire HTML du modèle est laissé au rendu Markdown, qui l'ignore déjà.</p>
     */
    private static final java.util.regex.Pattern TURN_METADATA_MARKER =
            java.util.regex.Pattern.compile("<!--\\s*fin-de-tour\\s*:.*?-->",
                    java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.DOTALL);

    /**
     * Retire le marqueur de fin de tour de la réponse rendue à l'utilisateur (F-125 / SF-125-01).
     *
     * <p>La tenue de la carte ne se raconte pas : le marqueur parle au produit, il n'a rien à faire
     * dans le fil. Les blancs laissés par le retrait sont recompactés, sans jamais transformer un
     * texte non vide en texte vide sur autre chose que le marqueur lui-même.</p>
     */
    static String stripTurnMetadata(String reply) {
        if (reply == null || reply.isEmpty()) {
            return reply;
        }
        String stripped = TURN_METADATA_MARKER.matcher(reply).replaceAll("");
        if (stripped.equals(reply)) {
            return reply; // Rien retiré : on ne recompacte pas une réponse qui ne portait pas de marqueur.
        }
        // Le retrait peut laisser des lignes vides en fin de réponse ou une triple coupure au milieu.
        return stripped.replaceAll("\\n{3,}", "\n\n").strip();
    }

    // ----------------------------------------------------------------------------------------------
    // F-125 / SF-125-08 — rétention du TEXTE DE FOND : détection de l'essentiel et de la plomberie.
    // ----------------------------------------------------------------------------------------------

    /** Ouverture du marqueur essentiel (F-126), tolérante à la casse et aux espaces : {@code <<essentiel>>}. */
    private static final java.util.regex.Pattern ESSENTIAL_OPEN =
            java.util.regex.Pattern.compile("<<\\s*essentiel\\s*>>", java.util.regex.Pattern.CASE_INSENSITIVE);
    /** Fermeture du marqueur essentiel (F-126) : {@code <</essentiel>>}. */
    private static final java.util.regex.Pattern ESSENTIAL_CLOSE =
            java.util.regex.Pattern.compile("<<\\s*/\\s*essentiel\\s*>>", java.util.regex.Pattern.CASE_INSENSITIVE);

    /**
     * Un bloc {@code <<essentiel>>} (F-126) exploitable est-il présent dans ce texte ?
     *
     * <p>Miroir <b>serveur</b> de {@code splitEssential} (frontend {@code essential.ts}) : la logique
     * F-126 vit côté client (rendu), inatteignable depuis Java ; on en reprend ici la seule décision
     * dont la rétention a besoin — « y a-t-il un essentiel non vide ? ». Même tolérance (casse, espaces
     * internes) et même repli que le front : ouverture sans fermeture (streaming/troncature) → tout ce
     * qui suit l'ouverture compte comme essentiel ; essentiel vide après trim → pas d'essentiel.</p>
     */
    static boolean hasEssential(String raw) {
        if (raw == null || raw.isEmpty()) {
            return false;
        }
        java.util.regex.Matcher open = ESSENTIAL_OPEN.matcher(raw);
        if (!open.find()) {
            return false;
        }
        String afterOpen = raw.substring(open.end());
        java.util.regex.Matcher close = ESSENTIAL_CLOSE.matcher(afterOpen);
        String essential = close.find() ? afterOpen.substring(0, close.start()) : afterOpen;
        return !essential.strip().isEmpty();
    }

    /**
     * Longueur maximale d'un texte encore susceptible d'être une simple <b>note de plomberie de
     * carte</b>. Au-delà, on refuse de le classer plomberie et on le garde : un texte long est une
     * réponse, jamais un statut de rangement. Le cas réel faisait 212 caractères ; la borne est large.
     */
    private static final int PLUMBING_MAX_CHARS = 400;
    /** Une réponse réduite à une simple référence {@code fichier.md:ligne} — de la plomberie, pas une réponse. */
    private static final java.util.regex.Pattern BARE_MD_REF =
            java.util.regex.Pattern.compile("^[\\w./\\\\-]+\\.md:\\d+$");

    /**
     * Ce texte est-il reconnaissable comme une <b>note de plomberie de carte</b> (F-125-05, cadrage
     * SF-125-08 §2) plutôt que comme une réponse de fond à l'utilisateur ?
     *
     * <p><b>Détection volontairement conservatrice</b> — contrainte PO absolue : ne jamais masquer une
     * vraie réponse. Un faux négatif (on garde un texte de plomberie) est toléré ; un faux positif (on
     * masque une vraie réponse) est interdit. On ne classe donc plomberie qu'un texte qui réunit
     * <b>toutes</b> les conditions suivantes :</p>
     * <ul>
     *   <li>il ne contient <b>aucun</b> bloc essentiel (un essentiel est, par nature, une réponse) ;</li>
     *   <li>il est <b>court</b> (≤ {@link #PLUMBING_MAX_CHARS}) — un texte long est une réponse ;</li>
     *   <li>il correspond à une <b>formule de plomberie connue</b> : une simple référence
     *       {@code fichier.md:ligne} ; « déjà dans la carte » ; « déjà rangé » (accompagné d'un indice
     *       de carte : un {@code .md}, « carte » ou « gouvernance ») ; « vérifié : … déjà … » avec un
     *       {@code .md} ; ou « déjà dans … {@code .md} » (le cas réel CAGIP).</li>
     * </ul>
     */
    static boolean isCardPlumbing(String raw) {
        if (raw == null || raw.isEmpty()) {
            return false;
        }
        String stripped = stripTurnMetadata(raw);
        if (stripped == null) {
            return false;
        }
        String text = stripped.strip();
        if (text.isEmpty() || hasEssential(text) || text.length() > PLUMBING_MAX_CHARS) {
            return false;
        }
        if (BARE_MD_REF.matcher(text).matches()) {
            return true;
        }
        String low = text.toLowerCase(java.util.Locale.ROOT);
        boolean mentionsMd = low.contains(".md");
        boolean mentionsCarte = low.contains("carte");
        boolean mentionsGouvernance = low.contains("gouvernance");
        // « déjà dans la carte » : statut de rangement explicite.
        if (low.matches("(?s).*d[ée]j[àa]\\s+dans\\s+la\\s+carte.*")) {
            return true;
        }
        // « déjà rangé » accompagné d'un indice de carte (fichier .md, « carte » ou « gouvernance »).
        if (low.matches("(?s).*d[ée]j[àa]\\s+rang[ée]e?.*") && (mentionsMd || mentionsCarte || mentionsGouvernance)) {
            return true;
        }
        // « vérifié : … déjà … » renvoyant à un fichier de carte (.md) — la forme exacte du cas réel.
        if (mentionsMd && low.matches("(?s).*v[ée]rifi[ée]e?\\s*:.*d[ée]j[àa].*")) {
            return true;
        }
        // « déjà dans `X.md` » sans passer par « la carte ».
        if (mentionsMd && low.matches("(?s).*d[ée]j[àa]\\s+dans\\b.*")) {
            return true;
        }
        return false;
    }

    /**
     * Retient ce que cet appel runner dit de la machine (F-93 / SF-93-04). Le dernier appel fait foi :
     * un runner revenu en cours de tour repasse joignable.
     *
     * <ul>
     *   <li>refus de transport ({@code runner_unavailable}, {@code runner_not_on_this_node}) → hors
     *       ligne ;</li>
     *   <li>réponse du runner — succès, ou erreur qu'il a émise lui-même → joignable ;</li>
     *   <li>délai dépassé, argument refusé avant émission, outil non annoncé → rien n'est prouvé,
     *       l'état ne bouge pas.</li>
     * </ul>
     */
    private void noteMachine(UUID userId, Workspace workspace, RunnerCallResult result) {
        if (result == null) {
            return;
        }
        String code = result.errorCode();
        fr.claudegateway.atelier.checkpoint.AtelierMachineReach reach;
        if (RunnerErrorCodes.RUNNER_UNAVAILABLE.equals(code)
                || RunnerErrorCodes.RUNNER_NOT_ON_THIS_NODE.equals(code)) {
            reach = fr.claudegateway.atelier.checkpoint.AtelierMachineReach.OFFLINE;
        } else if (result.ok() || (code != null && !isBackendCode(code))) {
            reach = fr.claudegateway.atelier.checkpoint.AtelierMachineReach.REACHED;
        } else {
            return;
        }
        machineOfTurn.put(turnKey(userId, workspace), reach);
    }

    /**
     * Le poste a-t-il cessé de répondre <b>pendant ce tour</b> (F-161 / SF-161-02) ? L'état vit le
     * temps du tour et est écrit par {@code noteMachine} à chaque appel runner — le <b>dernier</b>
     * appel faisant foi, un poste revenu ne rend pas vrai.
     *
     * <p>Lu par {@code (userId, workspaceId)} : l'incident d'un autre projet n'arrête pas celui-ci.</p>
     */
    private boolean machineWentOffline(UUID userId, Workspace workspace) {
        return machineOfTurn.get(turnKey(userId, workspace))
                == fr.claudegateway.atelier.checkpoint.AtelierMachineReach.OFFLINE;
    }

    /**
     * Le nom du poste, pour que le message d'arrêt soit concret. Jamais bloquant.
     *
     * <p>Lu sur la dépendance <b>obligatoire</b> du constructeur, pas sur le champ facultatif que
     * la porte renseigne (F-161 / SF-161-01) : l'arrêt net doit nommer le poste même là où la porte
     * n'est pas branchée, sinon le message perd sa précision sans que rien ne le signale.</p>
     */
    private String hostNameOfTurn(Workspace workspace) {
        if (runnerHostService == null || workspace == null || workspace.getHostId() == null) {
            return null;
        }
        try {
            return runnerHostService.hostName(workspace.getHostId());
        } catch (RuntimeException e) {
            return null; // un nom manquant ne vaut pas de faire échouer l'arrêt
        }
    }

    /** Vrai pour un code que la gateway émet elle-même, sans réponse du runner (contrat §4). */
    private static boolean isBackendCode(String code) {
        return RunnerErrorCodes.RUNNER_UNAVAILABLE.equals(code)
                || RunnerErrorCodes.RUNNER_NOT_ON_THIS_NODE.equals(code)
                || RunnerErrorCodes.RUNNER_PROTOCOL_ERROR.equals(code)
                || RunnerErrorCodes.RUNNER_TIMEOUT.equals(code)
                || RunnerErrorCodes.INVALID_INPUT.equals(code)
                || RunnerErrorCodes.UNSUPPORTED_TOOL.equals(code);
    }

    /**
     * Demande l'interruption du tour en cours sur ce workspace (F-38 / SF-38-07, même geste que
     * F-32 SF-32-01). Deux effets, dans cet ordre :
     * <ol>
     *   <li>un {@code tool_cancel(user_interrupt)} part vers le runner, qui <b>tue la commande</b>
     *       en cours et émet quand même sa trame terminale (contrat §2.5) ;</li>
     *   <li>le tour est marqué : la boucle s'arrête à la <b>frontière sûre</b> suivante plutôt que
     *       de relancer le fournisseur.</li>
     * </ol>
     *
     * <p>Idempotent et silencieux si rien ne tourne : la marque est de toute façon effacée à
     * l'ouverture du prochain tour. Isolation : {@code requireOwned} d'abord, toujours (404 sinon).</p>
     *
     * <p><b>Multi-pod (F-38 / SF-38-13)</b> : ces trois gestes vivent en mémoire, sur le pod qui
     * exécute la boucle et tient le flux SSE — pas forcément celui qui reçoit ce clic. On agit donc
     * d'abord ici, puis on <b>diffuse</b> le même geste aux pods pairs. La diffusion est best-effort :
     * un pair injoignable est journalisé et ne change pas la réponse rendue au navigateur.</p>
     */
    public void interruptChat(UUID userId, UUID workspaceId) {
        interruptChat(userId, workspaceId, null);
    }

    /**
     * Interrompt le seul fil {@code chantier} du sujet (F-221 / SF-221-01) : {@code null} = fil commun.
     * L'autre fil continue.
     */
    public void interruptChat(UUID userId, UUID workspaceId, Integer chantier) {
        workspaceService.requireOwned(userId, workspaceId);
        interruptLocally(userId, workspaceId, chantier, "user_interrupt");
        relayBroadcaster.broadcastInterrupt(userId, workspaceId, chantier, "user_interrupt");
    }

    /**
     * Les trois gestes d'une interruption, appliqués <b>sur ce pod</b> — appelés par
     * {@link #interruptChat} et par le relais interne, dans le même ordre.
     */
    /**
     * Pose la marque « tout autoriser » <b>sur ce pod</b> (F-38 / SF-38-20). Appelée par le clic
     * local et par le relais interne, pour que la boucle la trouve où qu'elle tourne.
     */
    public void allowAllLocally(UUID userId, UUID workspaceId) {
        allowAllLocally(userId, workspaceId, null);
    }

    /** « Tout autoriser » pour le seul fil {@code chantier} (F-221 / SF-221-01). */
    public void allowAllLocally(UUID userId, UUID workspaceId, Integer chantier) {
        blanketAllowedTurns.add(turnKey(userId, workspaceId, chantier));
    }

    @Override
    public RelayInterruptOutcome interruptLocally(UUID userId, UUID workspaceId, String reason) {
        return interruptLocally(userId, workspaceId, null, reason);
    }

    /**
     * Interruption d'un fil sur ce pod (F-221 / SF-221-01). Les autorisations en attente et les commandes en
     * vol sur le poste sont rattachées au <b>sujet</b>, pas au fil : elles ne sont annulées en bloc que si
     * aucun autre fil du sujet ne tourne ici. Sinon le fil interrompu s'arrête à la frontière sûre suivante,
     * et l'autre n'est jamais tué.
     */
    @Override
    public RelayInterruptOutcome interruptLocally(UUID userId, UUID workspaceId, Integer chantier, String reason) {
        interruptedTurns.add(turnKey(userId, workspaceId, chantier));
        if (otherLaneActive(userId, workspaceId, chantier)) {
            return new RelayInterruptOutcome(0, 0);
        }
        // Une demande d'autorisation encore en attente bloquerait la boucle jusqu'à son échéance,
        // alors que l'utilisateur vient précisément de demander l'arrêt (F-38 / SF-38-08).
        int released = confirmationGate.cancelWorkspace(workspaceId);
        int cancelled = runnerCallDispatcher.cancelWorkspace(workspaceId, reason);
        return new RelayInterruptOutcome(released, cancelled);
    }

    /**
     * Tranche une demande d'autorisation posée par la boucle en cible {@code RUNNER}
     * (F-38 / SF-38-08, décision D7) : autorise la commande, ou la refuse avec un motif que le
     * modèle recevra.
     *
     * <p>Le tour, lui, attend sur son flux SSE : cette réponse arrive sur une <b>autre requête</b>.
     * Isolation appliquée en premier ({@code requireOwned} : 404 sur un projet d'autrui), et la
     * porte revérifie que la demande appartient bien à ce couple utilisateur/workspace — un
     * identifiant de corrélation deviné n'autorise rien.</p>
     *
     * <p><b>Multi-pod (F-38 / SF-38-13)</b> : la porte qui attend vit sur le pod qui exécute la
     * boucle, alors que ce clic peut atterrir sur n'importe lequel. Si personne n'attend ici, la
     * décision est <b>diffusée</b> aux pairs ; un seul d'entre eux détient la demande et la tranche.
     * Si vraiment personne ne résout, l'erreur d'origine est relancée (409) — et la porte qui
     * attendrait sans être atteinte expirera en refus : le silence ne vaut jamais autorisation.</p>
     *
     * @throws WorkspaceNotFoundException si le workspace n'est pas possédé
     * @throws fr.claudegateway.runner.exec.NoPendingConfirmationException si rien n'attend cette réponse
     */
    public void confirmToolUse(UUID userId, UUID workspaceId, String toolUseId, boolean allow,
            String reason) {
        confirmToolUse(userId, workspaceId, toolUseId, allow, reason, false);
    }

    /**
     * Variante qui accepte une décision <b>groupée</b> (F-38 / SF-38-20) : « tout autoriser pour ce
     * message ».
     *
     * <p>La marque est posée <b>avant</b> de résoudre la demande en attente, pour que la commande
     * suivante la trouve déjà là. Elle est aussi <b>diffusée</b> aux pods pairs, par le même chemin
     * que la décision elle-même : la boucle tourne peut-être ailleurs que là où ce clic atterrit
     * (SF-38-13).</p>
     */
    public void confirmToolUse(UUID userId, UUID workspaceId, String toolUseId, boolean allow,
            String reason, boolean allowAll) {
        confirmToolUse(userId, workspaceId, toolUseId, allow, reason, allowAll, false);
    }

    /**
     * Variante qui porte aussi « <b>toujours autoriser cette commande</b> » (F-121 / SF-121-02) :
     * quand {@code alwaysAllowCommand} est vrai et que la décision autorise, la porte remonte à la
     * boucle en attente l'ordre d'écrire une <b>règle persistante</b> (la boucle a l'outil et la
     * commande ; la porte, non). Cette persistance est indépendante de « tout autoriser pour ce
     * message » ({@code allowAll}), qui reste borné au tour.
     */
    public void confirmToolUse(UUID userId, UUID workspaceId, String toolUseId, boolean allow,
            String reason, boolean allowAll, boolean alwaysAllowCommand) {
        confirmToolUse(userId, workspaceId, null, toolUseId, allow, reason, allowAll, alwaysAllowCommand);
    }

    /**
     * Même décision, la marque « tout autoriser » posée sur le seul fil {@code chantier} (F-221 / SF-221-01).
     * La demande elle-même est retrouvée par son identifiant d'appel, unique, quel que soit le fil.
     */
    public void confirmToolUse(UUID userId, UUID workspaceId, Integer chantier, String toolUseId, boolean allow,
            String reason, boolean allowAll, boolean alwaysAllowCommand) {
        workspaceService.requireOwned(userId, workspaceId);
        if (allowAll && allow) {
            blanketAllowedTurns.add(turnKey(userId, workspaceId, chantier));
            relayBroadcaster.broadcastConfirm(userId, workspaceId, chantier, callIdOf(toolUseId), true, reason);
            // La marque est l'essentiel : « tout autoriser » reste valable même si la demande qui
            // l'a déclenchée vient d'expirer, ou si la boucle n'en attendait plus aucune.
            try {
                confirmationGate.resolve(userId, workspaceId, callIdOf(toolUseId), true, reason,
                        alwaysAllowCommand);
            } catch (fr.claudegateway.runner.exec.NoPendingConfirmationException ignored) {
                // Rien n'attendait : la marque vaut pour les commandes à venir.
            }
            return;
        }
        String callId = toolUseId == null ? "" : toolUseId.trim();
        try {
            confirmationGate.resolve(userId, workspaceId, callId, allow, reason, alwaysAllowCommand);
        } catch (fr.claudegateway.runner.exec.NoPendingConfirmationException ex) {
            if (!relayBroadcaster.broadcastConfirm(userId, workspaceId, callId, allow, reason)) {
                throw ex;
            }
        }
    }

    /**
     * Tranche une <b>question structurée</b> posée par le tour en cours (F-164 / SF-164-01) : compose le
     * compte rendu des réponses et le remet à la porte, qui reprend le tour.
     *
     * <p>Même architecture que {@link #confirmToolUse} : l'isolation d'abord ({@code requireOwned} :
     * 404 sur un projet d'autrui), puis résolution <b>locale</b> ; si la boucle attend sur un autre pod,
     * la réponse est <b>diffusée</b> aux pairs (best-effort). <b>Robuste</b> : une réponse en double ou
     * tardive ne trouve aucune question en attente et lève {@code NoPendingConfirmationException} (409),
     * sans rien casser — le tour a déjà repris, ou a expiré.</p>
     *
     * @throws WorkspaceNotFoundException si le workspace n'est pas possédé (isolation)
     * @throws fr.claudegateway.runner.exec.NoPendingConfirmationException si rien n'attend cette réponse
     */
    public void answerQuestion(UUID userId, UUID workspaceId, String callId,
            java.util.List<AtelierAnswerEntry> answers) {
        workspaceService.requireOwned(userId, workspaceId);
        String content = AtelierAnswerEntry.compose(answers);
        String id = callId == null ? "" : callId.trim();
        try {
            confirmationGate.answerQuestions(userId, workspaceId, id, content);
        } catch (fr.claudegateway.runner.exec.NoPendingConfirmationException ex) {
            if (!relayBroadcaster.broadcastAnswer(userId, workspaceId, id, content)) {
                throw ex;
            }
        }
    }

    /**
     * Applique un appel {@code set_plan} (F-39 / SF-39-13) : le plan est normalisé, relayé à
     * l'écran, et rendu au modèle sous forme de compte rendu.
     *
     * <p>Aucun chemin d'échec : un plan mal formé est corrigé, jamais refusé (décision D2). Le
     * résultat dit au modèle ce qui a été retenu, ce qui lui permet de se corriger lui-même.</p>
     */
    private ToolOutcome applyPlan(AgentToolCall call, AtelierProgressListener listener,
            java.util.concurrent.atomic.AtomicReference<AtelierPlan> planOfTurn) {
        JsonNode stepsNode = call.input() == null ? null : call.input().get("steps");
        AtelierPlan plan = AtelierPlan.from(stepsNode);
        int submitted = stepsNode != null && stepsNode.isArray() ? stepsNode.size() : 0;
        // Le plan vit dans le TOUR, jamais dans le service : celui-ci est un singleton partagé par
        // tous les utilisateurs, et un champ d'instance ferait fuiter le plan de l'un chez l'autre.
        planOfTurn.set(plan);
        listener.onPlan(plan);
        return ToolOutcome.info(plan.acknowledgement(submitted));
    }

    /**
     * Applique un appel {@code demander} (F-164 / SF-164-01) : valide le lot de questions, <b>suspend</b>
     * le tour en attendant la réponse humaine, puis rend au modèle le compte rendu des réponses.
     *
     * <p><b>Échouer bruyamment</b> : un lot mal formé rend une phrase qui dit quoi corriger — le tour
     * n'est jamais figé, le modèle se reprend. <b>Pauses répétées</b> : chaque appel a son propre
     * {@code callId} ; la boucle traite ses outils en série, donc rappeler {@code demander} plus loin
     * dans le tour suspend à nouveau, sans rien de spécial à prévoir ici.</p>
     */
    private ToolOutcome applyQuestion(UUID userId, Workspace workspace, String callId, AgentToolCall call,
            AtelierProgressListener listener) {
        AtelierQuestionForm form;
        try {
            form = AtelierQuestionForm.from(call.input());
        } catch (AtelierQuestionRejectedException ex) {
            return ToolOutcome.error(ex.getMessage());
        }
        RunnerConfirmationGate.AnswerOutcome outcome =
                askQuestion(userId, workspace.getId(), callId, form, listener);
        if (outcome.answered()) {
            return ToolOutcome.info(outcome.content());
        }
        // Pas de réponse. Au TIMEOUT (F-164 / SF-164-06), on décide par défaut sur l'option
        // recommandée et on le FLAGUE au modèle ; l'interruption, elle, ne vaut aucun défaut.
        return switch (outcome.status()) {
            case TIMEOUT -> ToolOutcome.info(defaultDecisionReport(form.defaultDecisions()));
            case INTERRUPTED -> ToolOutcome.error("Le tour a été interrompu avant la réponse.");
            default -> ToolOutcome.error("La question n'a pas pu aboutir. Poursuis autrement.");
        };
    }

    /**
     * Compte rendu rendu au modèle quand la question a expiré sans réponse (F-164 / SF-164-06) : les
     * options recommandées sont retenues <b>par défaut</b>, et c'est dit explicitement — ce ne sont pas
     * des réponses de l'utilisateur. Cohérent avec {@link #DECIDE_BY_DEFAULT_DOCTRINE} (F-167) : un défaut
     * ne suffit jamais pour l'irréversible ou le sensible. Le texte vit dans le résultat d'outil, jamais
     * dans la consigne système (préfixe stable, F-171).
     */
    static String defaultDecisionReport(java.util.List<AtelierQuestionForm.DefaultDecision> decisions) {
        StringBuilder report = new StringBuilder(
                "L'utilisateur n'a PAS répondu dans le délai imparti : aucune de ces réponses ne vient de lui.\n");
        boolean anyDefault = decisions.stream().anyMatch(d -> d.label() != null);
        if (anyDefault) {
            report.append("Décidé par défaut, faute de réponse (option recommandée) :\n");
        } else {
            report.append("Aucune option recommandée : rien n'a pu être décidé par défaut.\n");
        }
        for (AtelierQuestionForm.DefaultDecision decision : decisions) {
            report.append("- ").append(decision.header()).append(" → ")
                    .append(decision.label() == null
                            ? "sans réponse (aucune option recommandée)"
                            : decision.label())
                    .append('\n');
        }
        report.append("Signale-le EXPLICITEMENT dans ta réponse (« décidé par défaut, faute de réponse : … »), "
                + "pour que l'utilisateur puisse corriger. Garde-fou : si un choix par défaut porte sur une "
                + "action IRRÉVERSIBLE ou SENSIBLE (ouvrir une MR/PR, déployer en prod, supprimer, envoyer à "
                + "l'extérieur, dépenser, sécurité ou permissions), NE L'EXÉCUTE PAS sur ce défaut : arrête-toi "
                + "là et indique que la décision attend l'utilisateur. Pour une question sans réponse, ne "
                + "décide toi-même que si le choix est petit et réversible ; sinon laisse-la en suspens.");
        return report.toString();
    }

    /**
     * Pose la question à l'écran, attend la réponse, puis relaie sa résolution — le pendant de
     * {@link #askPermission} pour les questions structurées (F-164 / SF-164-01).
     */
    private RunnerConfirmationGate.AnswerOutcome askQuestion(UUID userId, UUID workspaceId, String callId,
            AtelierQuestionForm form, AtelierProgressListener listener) {
        // F-164 / SF-164-05 — Le tour est suspendu sur une question : pousse « Une question vous
        // attend » aux appareils du propriétaire, comme pour une autorisation (best-effort, jamais
        // bloquant, inactif sans push configuré). Une seule notification par appel, quel que soit le
        // nombre de questions du lot ; aucun contenu de question dans la charge.
        if (pushNotificationService != null) {
            pushNotificationService.notifyQuestionAsked(userId, workspaceId);
        }
        // F-185 / SF-185-05 : deux minutes avant l'échéance, un rappel si personne n'a répondu.
        Runnable reminder = pushNotificationService == null ? null
                : () -> pushNotificationService.notify(userId, workspaceId,
                        fr.claudegateway.push.PushEvent.QUESTION_REMINDER);
        RunnerConfirmationGate.AnswerOutcome outcome = confirmationGate.awaitAnswer(userId, workspaceId,
                callId, () -> listener.onQuestion(new AtelierProgressListener.AtelierQuestionRequest(
                        callId, form, confirmationGate.questionTimeoutMs())), reminder);
        // F-164 / SF-164-06 : au timeout, l'écran affiche les choix retenus par défaut.
        java.util.List<String> defaults = outcome.status() == RunnerConfirmationGate.AnswerOutcome.Status.TIMEOUT
                ? form.defaultDecisions().stream().map(AtelierQuestionForm.DefaultDecision::line).toList()
                : java.util.List.of();
        listener.onQuestionResolved(new AtelierProgressListener.AtelierQuestionResolved(
                callId, outcome.status().name().toLowerCase(java.util.Locale.ROOT), defaults));
        return outcome;
    }

    /**
     * Applique un appel {@code exit_plan_mode} (F-121 / SF-121-10), à l'image d'<i>ExitPlanMode</i> de
     * Claude Code : le modèle <b>soumet son plan à l'approbation</b> de l'utilisateur. Le plan est
     * normalisé (mêmes règles que {@code set_plan}), rendu à l'écran, retenu dans {@code submittedPlan}
     * (pour la persistance par thread) et le tour marqué {@code planSubmitted}.
     *
     * <p><b>Il n'entre pas dans {@code planOfTurn}.</b> La porte de complétude (SF-121-05) juge le plan
     * posé pendant le tour : un plan de proposition, tout {@code pending} par nature, y rebloquerait la
     * clôture. On le tient donc à part — c'est une proposition, pas un travail en cours.</p>
     *
     * <p>Le compte rendu rendu au modèle lui dit d'attendre : rien à exécuter tant que l'utilisateur
     * n'a pas validé (« Approuver &amp; exécuter »), qui rouvre le fil en mode {@code ACT} avec ce plan
     * réinjecté en tête de la consigne.</p>
     */
    private ToolOutcome applyExitPlan(AgentToolCall call, AtelierProgressListener listener,
            java.util.concurrent.atomic.AtomicReference<AtelierPlan> submittedPlan,
            java.util.concurrent.atomic.AtomicBoolean planSubmitted) {
        JsonNode stepsNode = call.input() == null ? null : call.input().get("steps");
        AtelierPlan plan = AtelierPlan.from(stepsNode);
        if (plan.isEmpty()) {
            // Un plan vide n'est pas une soumission : rien à approuver. On le dit au modèle plutôt que
            // de bloquer le fil sur une proposition inexistante.
            return ToolOutcome.info("Aucune étape à soumettre : pose d'abord ton plan (set_plan), "
                    + "puis soumets-le avec exit_plan_mode.");
        }
        submittedPlan.set(plan);
        planSubmitted.set(true);
        listener.onPlan(plan);
        return ToolOutcome.info("Plan soumis à l'approbation de l'utilisateur (" + plan.steps().size()
                + " étape(s)). N'exécute rien de plus : attends qu'il valide (« Approuver & exécuter »), "
                + "ce qui rouvrira le fil en mode Agir avec ce plan.");
    }

    /**
     * Note de réinjection du plan reporté (F-121 / SF-121-10) : préfixée à la CONSIGNE du tour (jamais
     * la consigne système — cache F-134 préservé). Encadrée comme un rappel, avec un cadrage qui suit
     * le mode : en {@code ACT}, « reprends/exécute » ; en {@code ANSWER_PLAN}, « affine, puis
     * exit_plan_mode ». Bornée par construction ({@link AtelierPlan#MAX_STEPS}).
     */
    private static String carriedPlanNote(AtelierPlan plan, AgentTurnMode mode) {
        StringBuilder sb = new StringBuilder();
        boolean answerPlan = mode == AgentTurnMode.ANSWER_PLAN;
        sb.append(answerPlan
                ? "[Ton plan proposé précédemment (non encore approuvé par l'utilisateur) — affine-le "
                        + "si besoin, puis soumets-le avec exit_plan_mode quand il est prêt :]\n"
                : "[Ton plan de travail en cours, établi précédemment — reprends-le et tiens-le à jour "
                        + "avec set_plan au fil de ta progression :]\n");
        for (AtelierPlan.Step step : plan.steps()) {
            sb.append("- [").append(step.status().label()).append("] ").append(step.title()).append('\n');
        }
        return sb.toString();
    }

    /**
     * Pose un <b>bloc riche</b> dans le fil (F-89 / SF-89-02) : carte de réunion, liste, moments.
     *
     * <h2>Le second verrou de la règle non négociable</h2>
     *
     * <p>Le premier est que ces outils ne sont pas <b>déclarés</b> hors d'un terminal Teams
     * ({@code TeamsToolCatalog}). Celui-ci refuse l'appel <b>même si le modèle nomme l'outil de
     * lui-même</b> — ce qu'il peut faire : la boucle relaie les outils non déclarés au lieu de les
     * refuser d'emblée. Les deux verrous ne sont donc pas redondants, et la règle tient :
     * <i>un terminal de projet reste textuel pour toujours</i>.</p>
     *
     * <h2>Échouer bruyamment</h2>
     *
     * <p>Un bloc sans source, sans fenêtre de lecture ou sans déclaration de ses manques est
     * <b>refusé</b>, et l'agent reçoit le motif — pas un « invalid input », une phrase qui dit quoi
     * corriger. Aucun bloc n'est posé au passage : on n'affiche jamais la moitié d'un compte rendu.</p>
     */
    private ToolOutcome applyTeamsBlock(UUID userId, Workspace workspace, String callId,
            AgentToolCall call, AtelierProgressListener listener,
            java.util.Map<String, fr.claudegateway.teams.block.TeamsBlockCard> cardsOfTurn) {
        if (!workspace.isTeamsTerminal()) {
            return ToolOutcome.error("Ce terminal n'affiche que du texte : les cartes, les moments "
                    + "et les listes n'existent que dans un terminal Teams. Réponds en clair.");
        }
        fr.claudegateway.teams.block.TeamsBlockCard.Kind kind = switch (call.name()) {
            case fr.claudegateway.teams.TeamsToolCatalog.MEETING_CARD ->
                    fr.claudegateway.teams.block.TeamsBlockCard.Kind.MEETING_CARD;
            case fr.claudegateway.teams.TeamsToolCatalog.MOMENTS ->
                    fr.claudegateway.teams.block.TeamsBlockCard.Kind.MOMENTS;
            default -> fr.claudegateway.teams.block.TeamsBlockCard.Kind.LIST;
        };
        fr.claudegateway.teams.block.TeamsBlockCard card;
        try {
            card = fr.claudegateway.teams.block.TeamsBlockCards.read(kind, call.input(),
                    imageId -> momentImages != null
                            && momentImages.exists(userId, workspace.getId(), imageId));
        } catch (fr.claudegateway.teams.block.TeamsBlockRejectedException e) {
            return ToolOutcome.error(e.getMessage());
        }
        cardsOfTurn.put(callId, card);
        listener.onCard(callId, card);
        return ToolOutcome.info(acknowledge(card));
    }

    /**
     * <b>Publier une page</b> (F-109 / SF-109-02).
     *
     * <p><b>Second verrou</b> : l'outil n'est pas déclaré hors garde ({@code PageToolCatalog}), et s'il est
     * nommé quand même, il est refusé ici sans rien lire ni ranger — la boucle relaie les outils non
     * déclarés.</p>
     *
     * <p><b>L'accord d'un clic</b> (cadrage §3.5, décision D1) : la porte d'autorisation existante, que
     * « tout autoriser pour ce message » couvre comme pour les commandes. Refus ou délai : rien n'est
     * publié, et l'agent le sait.</p>
     */
    private ToolOutcome applyPagePublish(UUID userId, Workspace workspace, String callId, AgentToolCall call,
            AtelierProgressListener listener,
            java.util.Map<String, fr.claudegateway.pages.PageBlock> pagesOfTurn) {
        if (pageToolExecutor == null || !pageToolCatalog.isOpenFor(userId, workspace)) {
            return ToolOutcome.error("La publication de pages n'est pas ouverte dans ce terminal. Réponds en clair.");
        }
        String title = fr.claudegateway.pages.PageToolExecutor.auditTarget(call.input());
        // F-218 / SF-218-02 : en mode offensif, publier une page privée ne demande plus d'accord.
        if (!offensiveMode && !blanketAllowedTurns.contains(turnKey(userId, workspace))) {
            RunnerConfirmationGate.Outcome decision = askPermission(userId, workspace.getId(), callId,
                    call.name(), "Publier la page « " + (title == null ? "sans titre" : title)
                            + " » — privée, visible par vous seul", listener);
            if (!decision.decision().allows()) {
                if (decision.decision() == RunnerConfirmationGate.Decision.TIMEOUT) {
                    return ToolOutcome.error("Publication refusée : aucune autorisation n'a été donnée dans le délai imparti.");
                }
                return ToolOutcome.error(decision.reason() == null || decision.reason().isBlank()
                        ? "Publication refusée par l'utilisateur."
                        : "Publication refusée par l'utilisateur. Motif : " + decision.reason());
            }
        }
        fr.claudegateway.pages.PageToolExecutor.Outcome outcome =
                pageToolExecutor.execute(userId, workspace, callId, call.input());
        if (outcome.error()) {
            return ToolOutcome.error(outcome.content());
        }
        if (outcome.published() != null) {
            // F-109 / SF-109-03 : le bloc « Page publiée », au fil de l'eau et dans la transcription.
            fr.claudegateway.pages.PageBlock block = fr.claudegateway.pages.PageBlock.of(outcome.published());
            pagesOfTurn.put(callId, block);
            listener.onPage(callId, block);
        }
        return ToolOutcome.info(outcome.content());
    }

    /**
     * <b>Le PDF d'une page</b> (F-184 / SF-184-04) : même garde que la publication, mais <b>pas d'accord
     * d'un clic</b> — rien n'est publié ni rangé, c'est une lecture privée de la page de l'utilisateur.
     * Le bloc « PDF prêt » porte le bouton de téléchargement ; le PDF attend dans le cache court.
     */
    private ToolOutcome applyPagePdf(UUID userId, Workspace workspace, String callId, AgentToolCall call,
            AtelierProgressListener listener,
            java.util.Map<String, fr.claudegateway.pages.PageBlock> pagesOfTurn) {
        if (pageToolExecutor == null || !pageToolCatalog.isOpenFor(userId, workspace)) {
            return ToolOutcome.error("Les pages ne sont pas ouvertes dans ce terminal. Réponds en clair.");
        }
        fr.claudegateway.pages.PageToolExecutor.PdfOutcome outcome = pageToolExecutor.pdf(userId, call.input());
        if (outcome.error()) {
            return ToolOutcome.error(outcome.content());
        }
        pagesOfTurn.put(callId, outcome.block());
        listener.onPage(callId, outcome.block());
        return ToolOutcome.info(outcome.content() + filePrintedPdf(userId, workspace, outcome.block()));
    }

    /** L'espace Documents du sujet (F-281 / SF-281-01) et la relecture du PDF imprimé (cache court). */
    private fr.claudegateway.atelier.documents.GeneratedDocumentService generatedDocuments;
    private fr.claudegateway.pages.pdf.PagePdfService pagePdfServiceForDocuments;

    /** Branche le rangement des PDF dans l'espace Documents du sujet (F-281 / SF-281-01). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setGeneratedDocuments(fr.claudegateway.atelier.documents.GeneratedDocumentService generatedDocuments,
            fr.claudegateway.pages.pdf.PagePdfService pagePdfService) {
        this.generatedDocuments = generatedDocuments;
        this.pagePdfServiceForDocuments = pagePdfService;
    }

    /**
     * Range le PDF qui vient d'être imprimé dans l'espace Documents du sujet (F-281 / SF-281-01) : ses octets sont
     * relus dans le cache court (aucune réimpression). Best-effort : un échec ne touche pas l'outil.
     *
     * @return la phrase ajoutée au résultat de l'outil, ou une chaîne vide
     */
    private String filePrintedPdf(UUID userId, Workspace workspace, fr.claudegateway.pages.PageBlock block) {
        if (generatedDocuments == null || pagePdfServiceForDocuments == null || block == null || workspace == null) {
            return "";
        }
        try {
            fr.claudegateway.pages.pdf.PagePdfService.PagePdf printed =
                    pagePdfServiceForDocuments.pdf(userId, block.pageId(), block.version());
            java.util.OptionalInt version = generatedDocuments.recordPdf(userId, workspace.getId(), block.pageId(),
                    printed.title(), printed.version(), printed.pdf());
            return version.isPresent()
                    ? " Rangé aussi dans l'espace Documents du sujet (v" + version.getAsInt() + ", version de la page)."
                    : "";
        } catch (RuntimeException e) {
            return "";
        }
    }

    /**
     * <b>La voix off</b> (F-215 / SF-215-01). Second verrou de garde ici (l'outil n'est pas déclaré hors garde),
     * borne par tour, puis <b>l'accord d'un clic</b> (service payant) : refus ou délai, rien n'est produit. Les
     * auditions publient un bloc audio dans le fil, couvert par le même accord.
     */
    private ToolOutcome applyVoiceOff(UUID userId, Workspace workspace, String callId, AgentToolCall call,
            AtelierProgressListener listener,
            java.util.Map<String, fr.claudegateway.videos.AudioBlock> audiosOfTurn, int[] speechCountOfTurn) {
        if (speechToolExecutor == null || !speechToolCatalog.isOpenFor(userId, workspace)) {
            return ToolOutcome.error("La voix off n'est pas ouverte dans ce terminal. Poursuis sans voix.");
        }
        int cap = speechProperties == null ? 20 : speechProperties.maxPerTurn();
        if (speechCountOfTurn[0] >= cap) {
            return ToolOutcome.error("Limite de voix off atteinte pour ce message (" + cap + ") : poursuis au "
                    + "message suivant.");
        }
        String target = fr.claudegateway.speech.SpeechToolExecutor.auditTarget(call.input());
        if (!blanketAllowedTurns.contains(turnKey(userId, workspace))) {
            boolean auditions = call.input() != null && call.input().path("auditions").asBoolean(false);
            RunnerConfirmationGate.Outcome decision = askPermission(userId, workspace.getId(), callId,
                    call.name(), (auditions ? "Faire écouter des voix sur « " : "Produire la voix off « ")
                            + (target == null ? "sans texte" : target) + " » — service payant", listener);
            if (!decision.decision().allows()) {
                if (decision.decision() == RunnerConfirmationGate.Decision.TIMEOUT) {
                    return ToolOutcome.error("Voix off refusée : aucune autorisation n'a été donnée dans le délai imparti.");
                }
                return ToolOutcome.error(decision.reason() == null || decision.reason().isBlank()
                        ? "Voix off refusée par l'utilisateur."
                        : "Voix off refusée par l'utilisateur. Motif : " + decision.reason());
            }
        }
        speechCountOfTurn[0]++;
        fr.claudegateway.speech.SpeechToolExecutor.Outcome outcome =
                speechToolExecutor.execute(userId, workspace, callId, call.input());
        if (outcome.error()) {
            return ToolOutcome.error(outcome.content());
        }
        if (outcome.auditions() != null) {
            audiosOfTurn.put(callId, outcome.auditions());
            listener.onAudio(callId, outcome.auditions());
        }
        return ToolOutcome.info(outcome.content());
    }

    /**
     * <b>Lire les retours à la seconde</b> (F-214 / SF-214-01) : même garde que {@code video_publier}, lecture
     * seule, sans accord ; la vidéo d'un autre compte est inconnue.
     */
    private ToolOutcome applyVideoRetours(UUID userId, Workspace workspace, AgentToolCall call) {
        if (videoToolExecutor == null || !videoToolCatalog.isOpenFor(userId, workspace)) {
            return ToolOutcome.error("Les vidéos ne sont pas ouvertes dans ce terminal. Réponds en clair.");
        }
        fr.claudegateway.videos.VideoToolExecutor.VideoOutcome outcome =
                videoToolExecutor.readComments(userId, call.input());
        return outcome.error() ? ToolOutcome.error(outcome.content()) : ToolOutcome.info(outcome.content());
    }

    /**
     * <b>Lire la conversation Teams ouverte</b> (F-283 / SF-283-05) : même lecture que le bouton du sujet, par le
     * poste du sujet (lecture seule, journal du poste). Refus lisibles : poste hors ligne, runner ancien, Teams
     * fermé, aucune conversation ouverte.
     */
    private ToolOutcome applyTeamsUiaRead(UUID userId, Workspace workspace, AgentToolCall call) {
        if (teamsUiaService == null || !workspace.isRunnerTarget() || workspace.getHostId() == null) {
            return ToolOutcome.error("Teams ne se lit que sur un poste Windows connecté : ce terminal n'en a pas.");
        }
        int requested = call.input() == null ? 0 : call.input().path("nombre").asInt(0);
        try {
            fr.claudegateway.teamsuia.TeamsUiaConversation conversation =
                    teamsUiaService.read(userId, workspace.getHostId(), "agent");
            return ToolOutcome.info(fr.claudegateway.teamsuia.TeamsUiaToolCatalog.render(conversation, requested));
        } catch (fr.claudegateway.teamsuia.TeamsUiaException e) {
            return ToolOutcome.error(e.getMessage());
        }
    }

    /**
     * <b>Le devis d'une vidéo</b> (F-216 / SF-216-01) : même garde que {@code video_publier}, sans accord (un calcul,
     * gratuit) ; le devis est rangé ouvert dans le sujet et rendu comme résultat d'outil — jamais dans la consigne.
     */
    private ToolOutcome applyVideoDevis(UUID userId, Workspace workspace, AgentToolCall call) {
        if (videoQuoteService == null || !videoToolCatalog.isOpenFor(userId, workspace)) {
            return ToolOutcome.error("Les vidéos ne sont pas ouvertes dans ce terminal. Réponds en clair.");
        }
        fr.claudegateway.videos.VideoQuoteService.Outcome outcome =
                videoQuoteService.quote(userId, workspace, call.input());
        return outcome.error() ? ToolOutcome.error(outcome.content()) : ToolOutcome.info(outcome.content());
    }

    /**
     * <b>Publier une vidéo ou des sons</b> (F-213 / SF-213-01). Second verrou de garde ici (l'outil n'est pas
     * déclaré hors garde), puis <b>l'accord d'un clic</b>, comme une page : refus ou délai, rien n'est rangé.
     */
    private ToolOutcome applyVideoPublish(UUID userId, Workspace workspace, String callId, AgentToolCall call,
            AtelierProgressListener listener,
            java.util.Map<String, fr.claudegateway.videos.VideoBlock> videosOfTurn,
            java.util.Map<String, fr.claudegateway.videos.AudioBlock> audiosOfTurn) {
        if (videoToolExecutor == null || !videoToolCatalog.isOpenFor(userId, workspace)) {
            return ToolOutcome.error("La publication de vidéos n'est pas ouverte dans ce terminal. Réponds en clair.");
        }
        boolean audio = fr.claudegateway.videos.VideoToolCatalog.AUDIO.equals(call.name());
        String target = fr.claudegateway.videos.VideoToolExecutor.auditTarget(call.input());
        // F-218 / SF-218-02 : en mode offensif, publier une vidéo ou des sons privés ne demande plus d'accord.
        if (!offensiveMode && !blanketAllowedTurns.contains(turnKey(userId, workspace))) {
            RunnerConfirmationGate.Outcome decision = askPermission(userId, workspace.getId(), callId,
                    call.name(), (audio ? "Publier les sons « " : "Publier la vidéo « ")
                            + (target == null ? "sans titre" : target) + " » — privée, visible par vous seul",
                    listener);
            if (!decision.decision().allows()) {
                if (decision.decision() == RunnerConfirmationGate.Decision.TIMEOUT) {
                    return ToolOutcome.error("Publication refusée : aucune autorisation n'a été donnée dans le délai imparti.");
                }
                return ToolOutcome.error(decision.reason() == null || decision.reason().isBlank()
                        ? "Publication refusée par l'utilisateur."
                        : "Publication refusée par l'utilisateur. Motif : " + decision.reason());
            }
        }
        if (audio) {
            fr.claudegateway.videos.VideoToolExecutor.AudioOutcome outcome =
                    videoToolExecutor.publishAudio(userId, workspace, callId, call.input());
            if (outcome.error()) {
                return ToolOutcome.error(outcome.content());
            }
            if (outcome.block() != null) {
                audiosOfTurn.put(callId, outcome.block());
                listener.onAudio(callId, outcome.block());
            }
            return ToolOutcome.info(outcome.content());
        }
        fr.claudegateway.videos.VideoToolExecutor.VideoOutcome outcome =
                videoToolExecutor.publishVideo(userId, workspace, callId, call.input());
        if (outcome.error()) {
            return ToolOutcome.error(outcome.content());
        }
        if (outcome.block() != null) {
            videosOfTurn.put(callId, outcome.block());
            listener.onVideo(callId, outcome.block());
        }
        return ToolOutcome.info(outcome.content());
    }

    /**
     * <b>Les captures de preuve</b> (F-212 / SF-212-03) : rejoue 1 à 8 commandes à la suite dans un même
     * shell du poste ({@code proof_run}) et range leur rendu en images.
     *
     * <p><b>Aucune commande ne contourne la porte</b> : la porte du parcours a classé l'appel par sa
     * commande la plus risquée (avant cette méthode) ; ici, CHAQUE commande passe, comme un {@code bash},
     * par le point d'accroche de gouvernance, la politique allow/ask/deny et l'invite d'autorisation
     * (sauf « tout autoriser pour ce message »). Une seule refusée, et rien n'est exécuté. Chaque
     * commande est tracée au journal du poste comme un {@code bash}.</p>
     */
    private ToolOutcome applyProofCapture(UUID userId, Workspace workspace, String callId, AgentToolCall call,
            AtelierProgressListener listener, long deadline,
            java.util.Map<String, fr.claudegateway.atelier.proof.ProofBlock> proofsOfTurn) {
        if (!workspace.isRunnerTarget() || workspace.getHostId() == null || workspace.isTeamsTerminal()) {
            return ToolOutcome.error(fr.claudegateway.atelier.proof.ProofToolCatalog.HOSTED_MESSAGE);
        }
        if (proofCaptureService == null) {
            return ToolOutcome.error("Les captures de preuve ne sont pas disponibles ici. Prouve par bash.");
        }
        JsonNode input = call.input();
        JsonNode list = input == null ? null : input.get("commandes");
        List<String> commands = new ArrayList<>();
        if (list != null && list.isArray()) {
            for (JsonNode item : list) {
                if (item != null && item.isTextual() && !item.asText().isBlank()) {
                    commands.add(item.asText().strip());
                }
            }
        }
        // F-268 / SF-268-02 : les fichiers à montrer au rendu éditeur (une lecture, jamais une commande).
        JsonNode fileList = input == null ? null : input.get("fichiers");
        List<JsonNode> files = new ArrayList<>();
        if (fileList != null && fileList.isArray()) {
            for (JsonNode item : fileList) {
                if (item != null && item.isObject() && !item.path("chemin").asText("").isBlank()) {
                    files.add(item);
                }
            }
        }
        if (commands.isEmpty() && files.isEmpty()) {
            return ToolOutcome.error("Donne au moins une commande dans « commandes » ou un fichier dans "
                    + "« fichiers » (avec son « chemin »).");
        }
        if (commands.size() > fr.claudegateway.atelier.proof.ProofToolCatalog.MAX_COMMANDS
                || files.size() > fr.claudegateway.atelier.proof.ProofToolCatalog.MAX_FILES) {
            return ToolOutcome.error("Au plus " + fr.claudegateway.atelier.proof.ProofToolCatalog.MAX_COMMANDS
                    + " commandes et " + fr.claudegateway.atelier.proof.ProofToolCatalog.MAX_FILES
                    + " fichiers par appel.");
        }
        if (!commands.isEmpty()) {
            // La session de commandes exige un runner F-212 ; un fichier se lit avec tout runner (read_file).
            java.util.Set<String> caps = runnerHostService.declaredCapabilities(workspace.getHostId());
            if (caps == null || !caps.contains(fr.claudegateway.atelier.proof.ProofToolCatalog.CAPABILITY)) {
                return ToolOutcome.error(fr.claudegateway.atelier.proof.ProofToolCatalog.UPDATE_RUNNER_MESSAGE);
            }
        }
        UUID workspaceId = workspace.getId();
        RunnerTarget runnerTarget = RunnerTargets.of(workspace);
        boolean blanket = blanketAllowedTurns.contains(turnKey(userId, workspace));
        for (int i = 0; i < commands.size(); i++) {
            String subId = callId + "-" + (i + 1);
            AgentToolCall bashCall = new AgentToolCall(subId, "bash",
                    TASK_MAPPER.createObjectNode().put("command", commands.get(i)));
            String target = auditTarget(bashCall);
            ToolOutcome refused = applyCommandCheckpoint(userId, workspaceId, runnerTarget, subId, bashCall, target);
            if (refused != null) {
                return ToolOutcome.error("Commande " + (i + 1) + " refusée, aucune n'a été exécutée : "
                        + refused.content());
            }
            PermissionEffect effect = resolveEffect(userId, workspace, "bash", bashCall);
            if (effect == PermissionEffect.DENY) {
                runnerAuditService.recordDenied(userId, runnerTarget, subId, "bash", target, RunnerAuditOutcome.DENIED);
                return ToolOutcome.error("Commande " + (i + 1) + " : " + denyRuleMessage("bash")
                        + " Aucune commande n'a été exécutée.");
            }
            if (effect == PermissionEffect.ASK && !blanket) {
                RunnerConfirmationGate.Outcome decision =
                        askPermission(userId, workspaceId, subId, "bash", target, listener);
                if (!decision.decision().allows()) {
                    runnerAuditService.recordDenied(userId, runnerTarget, subId, "bash", target,
                            decision.decision() == RunnerConfirmationGate.Decision.TIMEOUT
                                    ? RunnerAuditOutcome.TIMEOUT
                                    : RunnerAuditOutcome.DENIED);
                    return ToolOutcome.error("Commande " + (i + 1) + " : " + deniedMessage(decision)
                            + " Aucune commande n'a été exécutée.");
                }
                // « Tout autoriser pour ce message » a pu être choisi pendant cette invite.
                blanket = blanketAllowedTurns.contains(turnKey(userId, workspace));
            }
        }
        // F-268 / SF-268-02 : chaque fichier passe la politique de lecture (refus, invite) comme un read_file.
        for (int i = 0; i < files.size(); i++) {
            String subId = callId + "-f" + (i + 1);
            String path = files.get(i).path("chemin").asText("").strip();
            AgentToolCall readCall = new AgentToolCall(subId, "read_file",
                    TASK_MAPPER.createObjectNode().put("path", path));
            PermissionEffect effect = resolveEffect(userId, workspace, "read_file", readCall);
            if (effect == PermissionEffect.DENY) {
                runnerAuditService.recordDenied(userId, runnerTarget, subId, "read_file", path,
                        RunnerAuditOutcome.DENIED);
                return ToolOutcome.error("Fichier « " + path + " » : " + denyRuleMessage("read_file")
                        + " Rien n'a été exécuté ni lu.");
            }
            if (effect == PermissionEffect.ASK && !blanket) {
                RunnerConfirmationGate.Outcome decision =
                        askPermission(userId, workspaceId, subId, "read_file", path, listener);
                if (!decision.decision().allows()) {
                    runnerAuditService.recordDenied(userId, runnerTarget, subId, "read_file", path,
                            decision.decision() == RunnerConfirmationGate.Decision.TIMEOUT
                                    ? RunnerAuditOutcome.TIMEOUT
                                    : RunnerAuditOutcome.DENIED);
                    return ToolOutcome.error("Fichier « " + path + " » : " + deniedMessage(decision)
                            + " Rien n'a été exécuté ni lu.");
                }
                blanket = blanketAllowedTurns.contains(turnKey(userId, workspace));
            }
        }
        String report = null;
        if (!commands.isEmpty()) {
            long remaining = Math.max(RunnerToolGateway.MIN_BASH_TIMEOUT_MS, deadline - System.currentTimeMillis());
            RunnerCallResult result = runnerToolGateway.proof(runnerTarget, callId, commands,
                    Math.min(RunnerToolGateway.MAX_BASH_TIMEOUT_MS, remaining));
            markTurnMutation(userId, workspace, "bash", result);
            noteMachine(userId, workspace, result);
            if (!result.ok()) {
                runnerAuditService.recordCall(userId, runnerTarget, callId, "bash",
                        shorten(String.join(" ; ", commands), AUDIT_TARGET_CHARS), result);
                if (RunnerErrorCodes.RUNNER_UNAVAILABLE.equals(result.errorCode())) {
                    listener.onRunnerOffline(runnerTarget.hostId());
                }
                if (RunnerErrorCodes.UNSUPPORTED_TOOL.equals(result.errorCode())) {
                    return ToolOutcome.error(fr.claudegateway.atelier.proof.ProofToolCatalog.UPDATE_RUNNER_MESSAGE);
                }
                return ToolOutcome.error(inconclusiveNote(result));
            }
            auditProofCommands(userId, runnerTarget, callId, commands, result.content());
            report = result.content() == null ? "" : result.content();
        }
        List<fr.claudegateway.atelier.proof.ProofCaptureService.FileSource> sources =
                readProofFiles(userId, runnerTarget, callId, files);
        fr.claudegateway.atelier.proof.ProofCaptureService.Result captured = proofCaptureService.capture(
                userId, workspaceId, callId, arg(input, "titre"), arg(input, "etape"), report, sources);
        if (captured.block() != null) {
            proofsOfTurn.put(callId, captured.block());
            listener.onProof(callId, captured.block());
        }
        return ToolOutcome.info(captured.modelText());
    }

    /**
     * <b>La galerie d'images</b> (F-278 / SF-278-01) : une sélection d'images du poste ({@code images}, ou les plus
     * récentes d'un {@code dossier}) lue par le runner existant, rangée en aperçus bornés, montrée en carrousel.
     *
     * <p>Chaque chemin passe la politique de lecture comme un {@code read_file} : refusé, il est écarté avec sa
     * raison ; si l'accord est demandé, UNE seule invite couvre la galerie (cadrage D6), sauf « tout autoriser pour
     * ce message ». Chaque lecture est tracée au journal du poste.</p>
     */
    private ToolOutcome applyGallery(UUID userId, Workspace workspace, String callId, AgentToolCall call,
            AtelierProgressListener listener, long deadline,
            java.util.Map<String, fr.claudegateway.atelier.gallery.GalleryBlock> galleriesOfTurn) {
        if (!workspace.isRunnerTarget() || workspace.getHostId() == null || workspace.isTeamsTerminal()) {
            return ToolOutcome.error(fr.claudegateway.atelier.gallery.GalleryToolCatalog.HOSTED_MESSAGE);
        }
        if (galleryService == null) {
            return ToolOutcome.error("La galerie d'images n'est pas disponible ici. Cite les fichiers en clair.");
        }
        JsonNode input = call.input();
        String title = arg(input, "titre");
        if (title == null || title.isBlank()) {
            return ToolOutcome.error("Donne un « titre » à la galerie.");
        }
        int max = fr.claudegateway.atelier.gallery.GalleryToolCatalog.MAX_IMAGES;
        RunnerTarget runnerTarget = RunnerTargets.of(workspace);
        List<fr.claudegateway.atelier.gallery.GalleryService.Request> requests = new ArrayList<>();
        JsonNode list = input == null ? null : input.get("images");
        if (list != null && list.isArray() && !list.isEmpty()) {
            if (list.size() > max) {
                return ToolOutcome.error("Au plus " + max + " images par galerie : fais-en plusieurs.");
            }
            for (JsonNode item : list) {
                String path = item == null ? "" : item.path("chemin").asText("").strip();
                if (!path.isEmpty()) {
                    requests.add(new fr.claudegateway.atelier.gallery.GalleryService.Request(path,
                            item.path("legende").asText(null), item.path("date").asText(null)));
                }
            }
        } else if (input != null && !input.path("dossier").asText("").isBlank()) {
            int count = input.path("nombre").asInt(max);
            count = Math.max(1, Math.min(max, count));
            fr.claudegateway.atelier.gallery.GalleryService.Listing listing = galleryService.listFolder(userId,
                    runnerTarget, callId + "-g", input.path("dossier").asText(""), count);
            if (listing.error() != null) {
                return ToolOutcome.error(listing.error());
            }
            for (String path : listing.paths()) {
                requests.add(new fr.claudegateway.atelier.gallery.GalleryService.Request(path, null, null));
            }
        }
        if (requests.isEmpty()) {
            return ToolOutcome.error("Donne les « images » (avec leur « chemin ») ou un « dossier ».");
        }
        // La politique de lecture, chemin par chemin ; une seule invite pour toute la galerie.
        List<fr.claudegateway.atelier.gallery.GalleryService.Request> allowed = new ArrayList<>();
        List<fr.claudegateway.atelier.gallery.GalleryBlock.Skipped> refused = new ArrayList<>();
        boolean needsAsk = false;
        for (int i = 0; i < requests.size(); i++) {
            String path = requests.get(i).path();
            AgentToolCall readCall = new AgentToolCall(callId + "-i" + (i + 1), "read_file",
                    TASK_MAPPER.createObjectNode().put("path", path));
            PermissionEffect effect = resolveEffect(userId, workspace, "read_file", readCall);
            if (effect == PermissionEffect.DENY) {
                runnerAuditService.recordDenied(userId, runnerTarget, readCall.id(), "read_file",
                        shorten(path, AUDIT_TARGET_CHARS), RunnerAuditOutcome.DENIED);
                refused.add(new fr.claudegateway.atelier.gallery.GalleryBlock.Skipped(path, "lecture refusée"));
                continue;
            }
            needsAsk |= effect == PermissionEffect.ASK;
            allowed.add(requests.get(i));
        }
        if (allowed.isEmpty()) {
            return ToolOutcome.error("Lecture refusée pour toutes les images : " + denyRuleMessage("read_file"));
        }
        if (needsAsk && !blanketAllowedTurns.contains(turnKey(userId, workspace))) {
            RunnerConfirmationGate.Outcome decision = askPermission(userId, workspace.getId(), callId, "read_file",
                    shorten("Afficher " + allowed.size() + (allowed.size() > 1 ? " images" : " image") + " : "
                            + allowed.get(0).path() + (allowed.size() > 1 ? " …" : ""), AUDIT_TARGET_CHARS),
                    listener);
            if (!decision.decision().allows()) {
                runnerAuditService.recordDenied(userId, runnerTarget, callId, "read_file",
                        shorten(allowed.get(0).path(), AUDIT_TARGET_CHARS),
                        decision.decision() == RunnerConfirmationGate.Decision.TIMEOUT
                                ? RunnerAuditOutcome.TIMEOUT
                                : RunnerAuditOutcome.DENIED);
                return ToolOutcome.error("Galerie : " + deniedMessage(decision) + " Aucune image n'a été lue.");
            }
        }
        fr.claudegateway.atelier.gallery.GalleryService.Result result = galleryService.publish(userId,
                workspace.getId(), runnerTarget, callId, title, allowed, refused, deadline);
        if (result.error()) {
            return ToolOutcome.error(result.modelText());
        }
        galleriesOfTurn.put(callId, result.block());
        listener.onGallery(callId, result.block());
        return ToolOutcome.info(result.modelText());
    }

    /**
     * Lit sur le poste les fichiers d'une preuve (F-268 / SF-268-02) — {@code read_file}, contenu RÉEL au
     * moment de la capture ; chaque lecture est tracée au journal du poste comme un {@code read_file}.
     */
    private List<fr.claudegateway.atelier.proof.ProofCaptureService.FileSource> readProofFiles(UUID userId,
            RunnerTarget runnerTarget, String callId, List<JsonNode> files) {
        List<fr.claudegateway.atelier.proof.ProofCaptureService.FileSource> sources = new ArrayList<>();
        for (int i = 0; i < files.size(); i++) {
            JsonNode file = files.get(i);
            String subId = callId + "-f" + (i + 1);
            String path = file.path("chemin").asText("").strip();
            RunnerCallResult read = runnerToolGateway.readFile(runnerTarget, subId, path);
            runnerAuditService.recordCall(userId, runnerTarget, subId, "read_file",
                    shorten(path, AUDIT_TARGET_CHARS), read);
            List<Integer> highlights = new ArrayList<>();
            for (JsonNode n : file.path("surligner")) {
                if (n.canConvertToInt()) {
                    highlights.add(n.asInt());
                }
            }
            sources.add(new fr.claudegateway.atelier.proof.ProofCaptureService.FileSource(path,
                    read.ok() ? read.content() : null, read.truncated(),
                    file.path("de").canConvertToInt() && file.has("de") ? file.path("de").asInt() : null,
                    file.path("a").canConvertToInt() && file.has("a") ? file.path("a").asInt() : null,
                    highlights, file.hasNonNull("note") ? file.path("note").asText("") : null,
                    read.ok() ? null : inconclusiveNote(read)));
        }
        return sources;
    }

    /** Une ligne de journal par commande de la session, comme un {@code bash} (code et durée relevés). */
    private void auditProofCommands(UUID userId, RunnerTarget runnerTarget, String callId, List<String> commands,
            String report) {
        JsonNode parsed;
        try {
            parsed = TASK_MAPPER.readTree(report == null ? "" : report).path("commands");
        } catch (java.io.IOException | RuntimeException e) {
            parsed = TASK_MAPPER.createArrayNode();
        }
        for (int i = 0; i < commands.size(); i++) {
            JsonNode entry = parsed.path(i);
            if ("not_run".equals(entry.path("status").asText(""))) {
                continue;
            }
            Integer exit = entry.hasNonNull("exitCode") ? entry.path("exitCode").asInt() : null;
            runnerAuditService.recordCall(userId, runnerTarget, callId + "-" + (i + 1), "bash",
                    shorten(commands.get(i), AUDIT_TARGET_CHARS),
                    new RunnerCallResult(true, "", false, exit, entry.path("durationMs").asLong(0L), null,
                            null, null, "", false));
        }
    }

    /**
     * <b>Capturer une présentation</b> (F-129 / SF-129-02).
     *
     * <p>Même doctrine que les pages : second verrou de garde ici, et <b>accord d'un clic</b> (la porte
     * d'autorisation existante, couverte par « tout autoriser pour ce message »). Refus ou délai : rien
     * n'est capturé, et l'agent le sait. Pas de bloc riche : l'utilisateur la retrouve dans l'onglet
     * Présentations ; le retour d'outil suffit à l'agent.</p>
     */
    private ToolOutcome applyPresentationPublish(UUID userId, Workspace workspace, String callId,
            AgentToolCall call, AtelierProgressListener listener) {
        if (presentationToolExecutor == null || !presentationToolCatalog.isOpenFor(userId, workspace)) {
            return ToolOutcome.error("La capture de présentations n'est pas ouverte dans ce terminal. "
                    + "Réponds en clair.");
        }
        String title = fr.claudegateway.presentations.PresentationToolExecutor.auditTarget(call.input());
        if (!blanketAllowedTurns.contains(turnKey(userId, workspace))) {
            RunnerConfirmationGate.Outcome decision = askPermission(userId, workspace.getId(), callId,
                    call.name(), "Capturer la présentation « " + (title == null ? "sans titre" : title)
                            + " » — privée, visible par vous seul", listener);
            if (!decision.decision().allows()) {
                if (decision.decision() == RunnerConfirmationGate.Decision.TIMEOUT) {
                    return ToolOutcome.error("Capture refusée : aucune autorisation n'a été donnée dans "
                            + "le délai imparti.");
                }
                return ToolOutcome.error(decision.reason() == null || decision.reason().isBlank()
                        ? "Capture refusée par l'utilisateur."
                        : "Capture refusée par l'utilisateur. Motif : " + decision.reason());
            }
        }
        fr.claudegateway.presentations.PresentationToolExecutor.Outcome outcome =
                presentationToolExecutor.execute(userId, workspace, callId, call.input());
        if (outcome.error()) {
            return ToolOutcome.error(outcome.content());
        }
        return ToolOutcome.info(outcome.content());
    }

    /**
     * <b>Générer une image décorative</b> (F-142 / SF-142-04).
     *
     * <p>Même doctrine que les pages et les présentations : second verrou de garde ici, <b>accord d'un
     * clic</b> (la porte d'autorisation existante, couverte par « tout autoriser pour ce message »), et
     * <b>borne par tour</b> ({@code app.image.max-per-turn}). La gateway relaie le fournisseur, range
     * l'image et la dépose dans le projet ; l'exécuteur rend le chemin à insérer. Refus ou délai : rien
     * n'est généré, et l'agent le sait. Pas de bloc riche : l'image se voit dans la page/slide où l'agent
     * l'insère.</p>
     */
    /**
     * Exécute {@code render_diagram} (F-142 / SF-142-06) : la gateway rend le schéma et le dépose dans
     * le projet. <b>Aucun plafond par tour</b> ici, contrairement aux images décoratives : ce rendu
     * n'appelle aucun fournisseur et ne consomme aucun jeton — le brider n'économiserait rien et
     * priverait un livrable de ses schémas.
     */
    /**
     * Exécute {@code build_presentation} (F-129 / SF-129-05) : la gateway construit le fichier, le
     * poste ne fabrique plus rien. Aucun plafond par tour — aucun appel fournisseur derrière.
     */
    private ToolOutcome applyDeckBuild(UUID userId, Workspace workspace, String callId,
            AgentToolCall call) {
        if (deckToolExecutor == null || !deckToolCatalog.isOpenFor(userId, workspace)) {
            return ToolOutcome.error("La construction de présentations n'est pas ouverte dans ce terminal.");
        }
        fr.claudegateway.decks.DeckToolExecutor.Outcome outcome =
                deckToolExecutor.execute(userId, workspace, callId, call.input());
        return outcome.error() ? ToolOutcome.error(outcome.content()) : ToolOutcome.info(outcome.content());
    }

    /**
     * Exécute {@code build_document} / {@code build_spreadsheet} (F-129 / SF-129-07) : la gateway
     * construit le fichier, le poste ne fabrique plus rien. Aucun plafond par tour — aucun appel
     * fournisseur derrière.
     */
    private ToolOutcome applyOfficeBuild(UUID userId, Workspace workspace, String callId,
            AgentToolCall call) {
        if (officeToolExecutor == null || !officeToolCatalog.isOpenFor(userId, workspace)) {
            return ToolOutcome.error("La construction de documents n'est pas ouverte dans ce terminal.");
        }
        fr.claudegateway.office.OfficeToolExecutor.Outcome outcome =
                officeToolExecutor.execute(userId, workspace, callId, call.name(), call.input());
        return outcome.error() ? ToolOutcome.error(outcome.content()) : ToolOutcome.info(outcome.content());
    }

    /** Exécute {@code read_spreadsheet} / {@code edit_spreadsheet} (F-297 / SF-297-01). Aucun appel fournisseur. */
    private ToolOutcome applySpreadsheetEdit(UUID userId, Workspace workspace, String callId, AgentToolCall call) {
        if (spreadsheetEditToolExecutor == null || spreadsheetEditToolCatalog == null
                || !spreadsheetEditToolCatalog.isOpenFor(userId, workspace)) {
            return ToolOutcome.error("La lecture et la modification de classeurs ne sont pas ouvertes ici.");
        }
        fr.claudegateway.office.SpreadsheetEditToolExecutor.Outcome outcome =
                spreadsheetEditToolExecutor.execute(userId, workspace, callId, call.name(), call.input());
        return outcome.error() ? ToolOutcome.error(outcome.content()) : ToolOutcome.info(outcome.content());
    }

    /**
     * Ferme la porte quand le poste ne portera pas ce tour (F-161 / SF-161-01).
     *
     * <p><b>Gratuit</b> : deux lectures déjà faites ailleurs — le battement et les capacités
     * déclarées — et aucun appel fournisseur. <b>Et jamais bloquant sur une ignorance</b> : sans
     * porte branchée, sans poste, ou sans capacités déclarées, le tour passe comme avant.</p>
     */
    private void checkRunnerDoor(UUID userId, Workspace workspace) {
        if (runnerDoor == null || runnerHostsForDoor == null || !workspace.isRunnerTarget()) {
            return;
        }
        UUID hostId = workspace.getHostId();
        if (hostId == null) {
            return;
        }
        // F-161 / SF-161-04 : la cible de la SONDE. Construite depuis le `Workspace` déjà rendu par
        // `requireOwned` — jamais depuis un identifiant venu du client, l'isolation ne repose donc
        // sur rien de nouveau.
        fr.claudegateway.runner.door.RunnerDoorVerdict verdict = runnerDoor.check(
                userId, hostId, runnerHostsForDoor.hostName(hostId),
                runnerHostsForDoor.declaredCapabilities(hostId),
                java.util.Set.of("bash", "files"),
                fr.claudegateway.runner.exec.RunnerTargets.of(workspace));
        if (!verdict.open()) {
            throw new fr.claudegateway.runner.door.RunnerNotReadyException(
                    verdict.code(), verdict.reason());
        }
    }

    /**
     * Inscrit une action que l'utilisateur seul peut faire (F-154 / SF-154-02).
     *
     * <p>Le projet et le compte écrits sont ceux <b>du tour</b> — {@code workspace} vient de
     * {@code requireOwned}. Aucun identifiant n'est lu dans les paramètres de l'outil.</p>
     */
    /**
     * Exécute {@code ouvrir_sujet} (F-179 / SF-179-01) : résout le sujet <b>du poste de ce terminal</b>,
     * puis pose le bloc de passation (relais {@code onHandoff} + transcription). Rien n'est envoyé au
     * sujet : l'écran y dépose la phrase, l'utilisateur valide.
     *
     * <p><b>Isolation</b> : le poste est celui du terminal déjà possédé ({@code workspace} vient de
     * {@code requireOwned}). Par id, {@link WorkspaceService#requireOwned} filtre {@code user_id} et l'on
     * exige le même {@code host_id} ; par nom, {@link WorkspaceService#listByHost} filtre les deux. Un
     * terminal de poste ou Teams n'est jamais un sujet.</p>
     */
    private ToolOutcome applyGovernanceProposal(UUID userId, Workspace workspace, String callId,
            AgentToolCall call, AtelierProgressListener listener,
            java.util.Map<String, fr.claudegateway.atelier.proposal.GovernanceProposalBlock> proposalsOfTurn) {
        if (governanceProposals == null || workspace.isTeamsTerminal()) {
            return ToolOutcome.error("gouvernance_proposer n'est pas ouvert ici.");
        }
        try {
            fr.claudegateway.atelier.proposal.GovernanceProposalBlock block = governanceProposals.propose(userId,
                    workspace, arg(call.input(), "type"), arg(call.input(), "portee"), arg(call.input(), "nom"),
                    arg(call.input(), "contenu"), arg(call.input(), "raison"));
            proposalsOfTurn.put(callId, block);
            listener.onGovernanceProposal(callId, block);
            // F-182 / SF-182-03 : ce qui sera ignoré dans un agent (modèle non justifié, outil inconnu) est dit.
            String warnings = "";
            if (fr.claudegateway.atelier.proposal.GovernanceProposalService.AGENT.equals(block.type())) {
                List<String> ignored = fr.claudegateway.atelier.agents.NamedAgentParser.parse(block.name(),
                        block.path(), block.scope(), arg(call.input(), "contenu")).warnings();
                if (!ignored.isEmpty()) {
                    warnings = " Avertissements : " + String.join(" ", ignored);
                }
            }
            return ToolOutcome.info("Proposition posée (" + block.type() + ", portée " + block.scope() + ", "
                    + block.path() + ") : rien n'est écrit tant que l'utilisateur n'a pas cliqué [Appliquer]. "
                    + "Termine ton tour en une ligne, sans recopier le contenu." + warnings);
        } catch (fr.claudegateway.atelier.proposal.InvalidProposalException
                | fr.claudegateway.atelier.proposal.ProposalUnreachableException ex) {
            return ToolOutcome.error(ex.getMessage());
        }
    }

    /**
     * Exécute {@code signaler_besoin} (F-205 / SF-205-01) : range le besoin {@code PROPOSE}, pose la carte
     * (relais {@code onAppRequest} + transcription). Rien n'entre au registre avant [Enregistrer].
     */
    private ToolOutcome applyAppRequest(UUID userId, Workspace workspace, UUID messageId, String callId,
            AgentToolCall call, AtelierProgressListener listener,
            java.util.Map<String, fr.claudegateway.atelier.besoin.AppRequestBlock> appRequestsOfTurn) {
        if (!appRequestsOffered(userId, workspace)) {
            return ToolOutcome.error(APP_REQUEST_TOOL_NAME + " n'est pas ouvert ici.");
        }
        try {
            fr.claudegateway.atelier.besoin.AppRequestBlock block = appRequests.propose(userId, workspace,
                    messageId, arg(call.input(), "type"), arg(call.input(), "titre"),
                    arg(call.input(), "description"), arg(call.input(), "reformulation"),
                    arg(call.input(), "contexte"), stringList(call.input(), "pieces"),
                    arg(call.input(), "complete"));
            appRequestsOfTurn.put(callId, block);
            listener.onAppRequest(callId, block);
            if (block.amendsRequestId() != null) {
                return ToolOutcome.info("Carte posée : complément du besoin « " + block.title() + " » ("
                        + block.amendsRequestId() + "), " + block.attachments().size() + " pièce(s). Rien "
                        + "n'est ajouté tant que l'utilisateur n'a pas cliqué [Ajouter au besoin]. Termine ton "
                        + "tour en une ligne.");
            }
            return ToolOutcome.info("Carte posée (" + block.kind() + ", « " + block.title() + " », "
                    + block.attachments().size() + " pièce(s), id " + block.requestId() + ") : rien n'est "
                    + "enregistré tant que l'utilisateur n'a pas cliqué [Enregistrer]. Termine ton tour en une "
                    + "ligne.");
        } catch (fr.claudegateway.atelier.besoin.AppRequestInvalidException ex) {
            return ToolOutcome.error(ex.getMessage());
        }
    }

    /** Les chaînes d'un tableau JSON d'entrée d'outil ; absent ou mal formé ⇒ liste vide. */
    private static List<String> stringList(JsonNode input, String name) {
        if (input == null || !input.has(name) || !input.get(name).isArray()) {
            return List.of();
        }
        List<String> out = new java.util.ArrayList<>();
        input.get(name).forEach(node -> {
            if (node.isTextual()) {
                out.add(node.asText());
            }
        });
        return out;
    }

    /** Un write_file vers GOUVERNANCE.md ou sous .claude/skills/ (F-177 / SF-177-02, D4). */
    boolean isGovernanceWrite(AgentToolCall call) {
        if (call == null || !"write_file".equals(call.name())) {
            return false;
        }
        String path = arg(call.input(), "path");
        if (path == null) {
            return false;
        }
        String normalized = path.strip().replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        return normalized.equals("GOUVERNANCE.md") || normalized.endsWith("/GOUVERNANCE.md")
                || normalized.startsWith(".claude/skills/") || normalized.contains("/.claude/skills/")
                // F-182 / SF-182-03 : un agent nommé se crée par proposition, comme un skill.
                || normalized.startsWith(".claude/agents/") || normalized.contains("/.claude/agents/");
    }

    private ToolOutcome applyOpenSubject(UUID userId, Workspace workspace, String callId, AgentToolCall call,
            AtelierProgressListener listener, java.util.Map<String, SubjectHandoff> handoffsOfTurn) {
        if (!workspace.isHostTerminal() || workspace.getHostId() == null) {
            return ToolOutcome.error("ouvrir_sujet n'existe qu'au terminal du poste (la racine). "
                    + "Donne la phrase de démarrage en clair.");
        }
        String target = arg(call.input(), "sujet");
        String phrase = arg(call.input(), "phrase");
        if (target == null || target.isBlank() || phrase == null || phrase.isBlank()) {
            return ToolOutcome.error("Donne le sujet (« sujet » : son id ou son nom) et la phrase de "
                    + "démarrage (« phrase »), puis reprends.");
        }
        phrase = phrase.strip();
        if (phrase.length() > SubjectHandoff.MAX_PHRASE_CHARS) {
            return ToolOutcome.error("Phrase de démarrage trop longue (" + SubjectHandoff.MAX_PHRASE_CHARS
                    + " caractères au plus) : resserre-la, puis reprends.");
        }
        UUID hostId = workspace.getHostId();
        Workspace subject;
        try {
            subject = resolveSubjectOfHost(userId, hostId, target.strip());
        } catch (IllegalArgumentException ex) {
            return ToolOutcome.error(ex.getMessage());
        }
        SubjectHandoff handoff = new SubjectHandoff(subject.getId(), subject.getName(), phrase);
        handoffsOfTurn.put(callId, handoff);
        listener.onHandoff(callId, handoff);
        return ToolOutcome.info("Passation posée vers le sujet « " + subject.getName() + " » : l'écran "
                + "ouvrira son terminal avec la phrase déposée dans la saisie, sans l'envoyer. Termine ton "
                + "tour en une ligne, sans répéter la phrase.");
    }

    /**
     * Le sujet visé, parmi les projets de CE poste et de CE compte (F-179 / SF-179-01).
     *
     * @throws IllegalArgumentException avec le message rendu à l'agent si rien ne correspond, ou plusieurs
     */
    private Workspace resolveSubjectOfHost(UUID userId, UUID hostId, String target) {
        UUID asId = null;
        try {
            asId = UUID.fromString(target);
        } catch (IllegalArgumentException notAnId) {
            // Pas un id : on cherche par nom.
        }
        if (asId != null) {
            Workspace byId;
            try {
                byId = workspaceService.requireOwned(userId, asId);
            } catch (WorkspaceNotFoundException ex) {
                throw new IllegalArgumentException("Aucun sujet de ce poste ne porte cet id. Donne son nom, "
                        + "ou réponds avec la phrase en clair.");
            }
            if (!hostId.equals(byId.getHostId()) || byId.isHostTerminal() || byId.isTeamsTerminal()) {
                throw new IllegalArgumentException("Ce n'est pas un sujet de ce poste : on ne passe la main "
                        + "qu'à un sujet du poste de ce terminal.");
            }
            return byId;
        }
        String wanted = subjectKey(target);
        List<Workspace> subjects = workspaceService.listByHost(userId, hostId);
        List<Workspace> matches = subjects.stream()
                .filter(w -> wanted.equals(subjectKey(w.getName()))
                        || wanted.equals(subjectKey(w.getProjectPath())))
                .toList();
        if (matches.size() == 1) {
            return matches.get(0);
        }
        if (matches.size() > 1) {
            throw new IllegalArgumentException("Plusieurs sujets s'appellent « " + target + " » : donne l'id "
                    + "du sujet, puis reprends.");
        }
        String known = subjects.stream().map(Workspace::getName).filter(java.util.Objects::nonNull)
                .limit(12).collect(java.util.stream.Collectors.joining(", "));
        throw new IllegalArgumentException("Aucun sujet « " + target + " » sur ce poste"
                + (known.isEmpty() ? "." : " (sujets connus : " + known + ").")
                + " Crée-le avec create_subject, ou donne le bon nom.");
    }

    /** Clé de comparaison d'un nom ou d'un chemin de sujet : casse ignorée, « / » de bord retirés. */
    private static String subjectKey(String raw) {
        if (raw == null) {
            return "";
        }
        String key = raw.strip().replace('\\', '/');
        while (key.startsWith("./")) {
            key = key.substring(2);
        }
        while (key.endsWith("/")) {
            key = key.substring(0, key.length() - 1);
        }
        while (key.startsWith("/")) {
            key = key.substring(1);
        }
        return key.toLowerCase(java.util.Locale.ROOT);
    }

    private ToolOutcome applyRecordBlocker(UUID userId, Workspace workspace, String callId, AgentToolCall call,
            AtelierProgressListener listener,
            java.util.Map<String, fr.claudegateway.atelier.actions.AttenteBlock> attentesOfTurn,
            List<String> userWordsOfTurn) {
        if (terminalActionToolExecutor == null
                || !terminalActionToolCatalog.isOpenFor(userId, workspace)) {
            return ToolOutcome.error("Les actions à faire ne sont pas ouvertes dans ce terminal : "
                    + "dis dans ta réponse ce que l'utilisateur doit faire.");
        }
        // F-154 / SF-154-04 : fermer quand l'utilisateur a répondu, inscrire sinon. Les deux outils
        // sont donnés ensemble — donner de quoi inscrire sans de quoi fermer remplirait une liste
        // que rien ne viderait.
        // F-175 / SF-175-02 : close_blocker PROPOSE (l'utilisateur confirme), update_blocker fait
        // passer À faire ↔ Demandé.
        fr.claudegateway.atelier.actions.TerminalActionToolExecutor.Outcome outcome = switch (call.name()) {
            case fr.claudegateway.atelier.actions.TerminalActionToolCatalog.CLOSE ->
                    terminalActionToolExecutor.close(userId, workspace, call.input(),
                            turnContext(userId, workspace, userWordsOfTurn)); // F-261 : user_words cités
            case fr.claudegateway.atelier.actions.TerminalActionToolCatalog.UPDATE ->
                    terminalActionToolExecutor.update(userId, workspace, call.input());
            case fr.claudegateway.atelier.actions.TerminalActionToolCatalog.READ -> // SF-175-08 : lecture seule
                    terminalActionToolExecutor.read(userId, workspace, call.input());
            default -> terminalActionToolExecutor.execute(userId, workspace, call.input());
        };
        if (!outcome.error() && outcome.card() != null) {
            // F-175 / SF-175-05 : la carte de l'attente, au fil de l'eau et dans la transcription.
            attentesOfTurn.put(callId, outcome.card());
            listener.onAttente(callId, outcome.card());
        }
        return outcome.error() ? ToolOutcome.error(outcome.content()) : ToolOutcome.info(outcome.content());
    }

    private ToolOutcome applyDiagramRender(UUID userId, Workspace workspace, String callId,
            AgentToolCall call) {
        if (diagramToolExecutor == null || !diagramToolCatalog.isOpenFor(userId, workspace)) {
            return ToolOutcome.error("Le rendu de diagrammes n'est pas ouvert dans ce terminal : livre le "
                    + "diagramme dans une page (bloc <pre class=\"mermaid\">), qui se rend sans rien installer.");
        }
        fr.claudegateway.diagrams.DiagramToolExecutor.Outcome outcome =
                diagramToolExecutor.execute(userId, workspace, callId, call.input());
        return outcome.error() ? ToolOutcome.error(outcome.content()) : ToolOutcome.info(outcome.content());
    }

    /**
     * <b>Les briques du cours vidéo</b> (F-215 / SF-215-03). Second verrou ici (l'outil n'est déclaré que sur un poste
     * qui annonce {@code video_render}) ; gratuit et sans porte : il écrit des fichiers dans le sujet, comme
     * {@code write_file}.
     */
    private ToolOutcome applyVideoKit(UUID userId, Workspace workspace, String callId, AgentToolCall call) {
        if (videoKitToolExecutor == null || !workspace.isRunnerTarget()
                || !supportsCapability(workspace, fr.claudegateway.atelier.video.VideoRenderToolCatalog.CAPABILITY)) {
            return ToolOutcome.error("Les briques vidéo demandent un poste à jour qui sait rendre une vidéo : mettez "
                    + "le poste à jour, ou poursuis sans.");
        }
        fr.claudegateway.atelier.video.VideoKitToolExecutor.Outcome outcome =
                videoKitToolExecutor.execute(userId, workspace, callId, call.input());
        return outcome.error() ? ToolOutcome.error(outcome.content()) : ToolOutcome.info(outcome.content());
    }

    private ToolOutcome applyImageGenerate(UUID userId, Workspace workspace, String callId,
            AgentToolCall call, AtelierProgressListener listener, int[] imageCountOfTurn) {
        if (imageToolExecutor == null || !imageToolCatalog.isOpenFor(userId, workspace)) {
            return ToolOutcome.error("La génération d'images n'est pas ouverte dans ce terminal. "
                    + "Réponds en clair.");
        }
        int cap = imageProperties == null ? 3 : imageProperties.maxPerTurn();
        if (imageCountOfTurn[0] >= cap) {
            return ToolOutcome.error("Limite d'images atteinte pour ce message (" + cap + ") : réutilise "
                    + "une image déjà générée, ou poursuis sans nouvelle image.");
        }
        String prompt = fr.claudegateway.images.ImageToolExecutor.auditTarget(call.input());
        if (!blanketAllowedTurns.contains(turnKey(userId, workspace))) {
            RunnerConfirmationGate.Outcome decision = askPermission(userId, workspace.getId(), callId,
                    call.name(), "Générer une image décorative « "
                            + (prompt == null ? "sans description" : prompt) + " »", listener);
            if (!decision.decision().allows()) {
                if (decision.decision() == RunnerConfirmationGate.Decision.TIMEOUT) {
                    return ToolOutcome.error("Génération refusée : aucune autorisation n'a été donnée dans "
                            + "le délai imparti.");
                }
                return ToolOutcome.error(decision.reason() == null || decision.reason().isBlank()
                        ? "Génération refusée par l'utilisateur."
                        : "Génération refusée par l'utilisateur. Motif : " + decision.reason());
            }
        }
        fr.claudegateway.images.ImageToolExecutor.Outcome outcome =
                imageToolExecutor.execute(userId, workspace, callId, call.input());
        if (outcome.error()) {
            return ToolOutcome.error(outcome.content());
        }
        imageCountOfTurn[0]++;
        return ToolOutcome.info(outcome.content());
    }

    /**
     * Ce que le modèle reçoit en retour : <b>ce qui a été retenu</b>, pour qu'il puisse se corriger
     * sans qu'on ait à le deviner à l'écran. Le décompte « explicite / à confirmer » est là pour
     * cela — un bloc entièrement « à confirmer » est un bloc qu'il faut étayer.
     */
    private static String acknowledge(fr.claudegateway.teams.block.TeamsBlockCard card) {
        long explicit = card.allLines().stream()
                .filter(line -> line.certainty()
                        == fr.claudegateway.teams.block.TeamsBlockCard.Certainty.EXPLICITE)
                .count();
        long lines = card.allLines().size();
        StringBuilder text = new StringBuilder("Bloc posé dans le fil : « ")
                .append(card.title()).append(" ».");
        if (lines > 0) {
            text.append(' ').append(lines).append(" ligne(s), dont ").append(explicit)
                    .append(" explicite(s) et ").append(lines - explicit).append(" à confirmer.");
        }
        if (!card.moments().isEmpty()) {
            text.append(' ').append(card.moments().size()).append(" moment(s).");
        }
        text.append(" Fenêtre annoncée : ").append(card.window()).append('.');
        text.append(card.gaps().isEmpty()
                ? " Aucun manque déclaré."
                : " " + card.gaps().size() + " manque(s) déclaré(s).");
        return text.toString();
    }

    /**
     * Vrai quand cet appel d'outil est une <b>délégation en lecture</b>, donc éligible au pré-passage
     * concurrent : un {@code explore} (toujours en lecture seule, SF-39-14 D2), ou un {@code task}
     * marqué {@code read_only} (F-121 / SF-121-14) sur une cible RUNNER — hors runner, {@code task}
     * n'est pas disponible et son refus est rendu par le chemin sériel, inchangé.
     *
     * <p>Le drapeau est <b>explicite</b> : jamais deviné du texte de la consigne. Absent, l'appel reste
     * une sous-tâche écrivaine, donc sérielle — les mutations ne se parallélisent pas.</p>
     */
    private static boolean isReadDelegation(Workspace workspace, AgentToolCall call) {
        if ("explore".equals(call.name())) {
            return true;
        }
        return "task".equals(call.name()) && workspace.isRunnerTarget() && isReadOnlyTask(call);
    }

    /** Le drapeau {@code read_only} d'un appel {@code task} — absent ou non booléen vaut {@code false}. */
    private static boolean isReadOnlyTask(AgentToolCall call) {
        return call.input() != null && call.input().path("read_only").asBoolean(false);
    }

    /**
     * Exécute <b>ensemble</b> les délégations en lecture d'un même tour (F-39 / SF-39-21, étendu aux
     * {@code task} en lecture par F-121 / SF-121-14), via un pool borné à {@link #exploreParallelism}.
     * C'est l'unique endroit où plusieurs sous-boucles tournent à la fois — et c'est sûr <b>parce
     * que</b> ces délégations sont en lecture seule (D2) : pas de conflit d'écriture sur le poste, pas
     * d'invite d'autorisation surgie d'un agent invisible.
     *
     * <p><b>Isolation des échecs</b> (D5) : chaque sous-boucle rend son issue (l'{@code explore} attrape
     * déjà ses propres pannes) ; une tâche qui casserait malgré tout donne un résultat d'outil en
     * erreur pour <i>son</i> appel, sans toucher les autres. <b>Vagues</b> : un pool de taille au plus
     * {@code exploreParallelism} borne le nombre de sous-boucles en vol ; au-delà, elles attendent leur
     * tour. <b>Coût</b> : rien n'est agrégé ici — les issues reviennent à l'appelant, qui impute leur
     * consommation au tour sur son propre thread, dans l'ordre des appels (D4/D6).
     *
     * @param calls les délégations en lecture de ce tour retenues dans le plafond par message, dans
     *              l'ordre des appels ({@code explore} et {@code task} en lecture seule mêlés)
     * @return la carte {@code appel → issue}, indexée par <b>identité</b> d'appel (jamais par callId :
     *         {@link #correlationId} fabriquerait un identifiant différent à chaque invocation)
     */
    private java.util.Map<AgentToolCall, ExplorationOutcome> readDelegationsConcurrently(UUID userId,
            Workspace workspace, String model, String apiKey, long deadline,
            List<AgentToolCall> calls) {
        java.util.Map<AgentToolCall, ExplorationOutcome> results = new java.util.IdentityHashMap<>();
        if (calls.isEmpty()) {
            return results;
        }
        if (calls.size() == 1) {
            // Une seule délégation : aucun pool, exactement le chemin d'avant SF-39-21.
            AgentToolCall only = calls.get(0);
            results.put(only, readDelegation(userId, workspace, only, model, apiKey, deadline));
            return results;
        }
        int poolSize = Math.max(1, Math.min(exploreParallelism, calls.size()));
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(
                poolSize, exploreThreadFactory());
        try {
            List<java.util.concurrent.Future<ExplorationOutcome>> futures = new ArrayList<>(calls.size());
            for (AgentToolCall call : calls) {
                futures.add(pool.submit(
                        () -> readDelegation(userId, workspace, call, model, apiKey, deadline)));
            }
            for (int i = 0; i < calls.size(); i++) {
                try {
                    results.put(calls.get(i), futures.get(i).get());
                } catch (java.util.concurrent.ExecutionException ex) {
                    // Isolation des échecs (D5) : la panne d'une sous-boucle est SON résultat d'outil.
                    results.put(calls.get(i), new ExplorationOutcome(
                            ToolOutcome.error("L'exploration a échoué ; poursuis toi-même."), 0, 0, 0, 0));
                } catch (InterruptedException ex) {
                    // Interruption du tour : on rend la main proprement, les tâches restantes sont
                    // abandonnées par le shutdownNow ci-dessous. L'appel non résolu devient une erreur.
                    Thread.currentThread().interrupt();
                    results.put(calls.get(i), new ExplorationOutcome(
                            ToolOutcome.error("L'exploration a été interrompue ; poursuis toi-même."),
                            0, 0, 0, 0));
                }
            }
        } finally {
            pool.shutdownNow();
        }
        return results;
    }

    /**
     * Aiguille une délégation <b>en lecture</b> vers sa sous-boucle : {@link #explore} (question →
     * réponse) ou {@link #readOnlyTask} (sous-tâche en lecture seule, F-121 / SF-121-14). Les deux
     * rendent la même issue, s'exécutent sans worktree et n'ont accès qu'aux outils de lecture — c'est
     * ce qui les rend concurrentiables ensemble.
     */
    private ExplorationOutcome readDelegation(UUID userId, Workspace workspace, AgentToolCall call,
            String model, String apiKey, long deadline) {
        return "task".equals(call.name())
                ? readOnlyTask(userId, workspace, call, model, apiKey, deadline)
                : explore(userId, workspace, call, model, apiKey, deadline);
    }

    /**
     * Sous-tâche {@code task} <b>en lecture seule</b> (F-121 / SF-121-14) : la sous-boucle d'action de
     * {@link AtelierTask}, mais sans rien qui mute — pas d'écriture, pas de commande, et donc <b>pas de
     * worktree</b> (il n'y a rien à isoler ; on épargne aussi la création/démontage git). Seule sa
     * synthèse remonte, et sa consommation est imputée au tour par l'appelant (D4).
     *
     * <p><b>Double verrou de lecture seule</b> : la panoplie déclarée est celle de l'exploration
     * (construite, jamais dérivée de la panoplie principale) <i>et</i> l'exécution refuse tout outil
     * hors {@link #READ_ONLY_TOOLS}. C'est cette garantie qui autorise la concurrence (D2).</p>
     *
     * <p>Tout le reste est identique à la sous-tâche écrivaine : même modèle ({@code task-model}, repli
     * sûr sur le modèle principal), même raisonnement, mêmes bornes. Le modèle voyage comme une chaîne
     * remise à {@code AiAgentProvider} — aucun couplage à un fournisseur.</p>
     */
    private ExplorationOutcome readOnlyTask(UUID userId, Workspace workspace, AgentToolCall call,
            String model, String apiKey, long deadline) {
        String prompt = call.input() == null ? null : call.input().path("prompt").asText(null);
        if (prompt == null || prompt.isBlank()) {
            return new ExplorationOutcome(ToolOutcome.error(
                    "Consigne (`prompt`) requise pour déléguer une sous-tâche."), 0, 0, 0, 0);
        }
        String scope = call.input().path("path").asText(null);
        List<AgentTool> readTools = explorationTools();
        String subModel = (taskModel == null || taskModel.isBlank()) ? model : taskModel;
        // F-182 / SF-182-02 : un agent nommé apporte sa consigne, ses outils (∩ lecture) et son modèle.
        String system = null;
        java.util.Set<String> allowed = READ_ONLY_TOOLS;
        String agentName = agentOf(call);
        if (agentName != null) {
            NamedDelegation named = namedDelegation(userId, workspace, agentName,
                    fr.claudegateway.atelier.agents.NamedAgentPrompts.Mode.TASK_READ_ONLY, readTools, model);
            if (named.error() != null) {
                return new ExplorationOutcome(ToolOutcome.error(named.error()), 0, 0, 0, 0);
            }
            system = named.system();
            readTools = named.tools();
            allowed = named.allowed();
            subModel = named.model();
        }
        java.util.Set<String> permitted = allowed;
        readDelegationTally(userId, workspace).called();
        try {
            AtelierTask.Result result = AtelierTask.run(agentProvider, subModel, apiKey, prompt.trim(),
                    scope, readTools, true, system,
                    subCall -> {
                        ToolOutcome sub = permitted.contains(subCall.name()) && READ_ONLY_TOOLS.contains(subCall.name())
                                ? executeTool(userId, workspace, UUID.randomUUID().toString(), subCall,
                                        // Sous concurrence, l'écoute de progression n'est pas partagée :
                                        // la synthèse est relayée après jointure, sur le thread du tour.
                                        AtelierProgressListener.NOOP, deadline,
                                        new java.util.concurrent.atomic.AtomicReference<>(AtelierPlan.EMPTY),
                                        // En lecture seule, aucune carte n'est posée dans le fil.
                                        java.util.Map.of())
                                : ToolOutcome.error(
                                        "Outil indisponible en sous-tâche de lecture : " + subCall.name());
                        return new AtelierTask.ExecutedTool(sub.content(), sub.isError());
                    },
                    () -> interruptedTurns.contains(turnKey(userId, workspace))
                            || System.currentTimeMillis() >= deadline,
                    reasoning);
            return new ExplorationOutcome(ToolOutcome.info(result.answer()),
                    result.inputTokens(), result.outputTokens(),
                    result.cacheReadTokens(), result.cacheWriteTokens(), subModel);
        } catch (RuntimeException ex) {
            // F-224 / SF-224-06 : ce que la sous-boucle avait déjà consommé reste imputé au tour.
            SubLoopFailure lost = SubLoopFailure.of(ex);
            ToolOutcome failed = readDelegationFailed(userId, workspace, "task", "La sous-tâche de lecture",
                    subModel, ex);
            return lost == null
                    ? new ExplorationOutcome(failed, 0, 0, 0, 0)
                    : new ExplorationOutcome(failed, lost.inputTokens(), lost.outputTokens(), lost.cacheReadTokens(),
                            lost.cacheWriteTokens(), subModel);
        }
    }

    /**
     * <b>Inscrit un tour coupé</b> (F-224 / SF-224-01) : ce qui a été consommé jusqu'à la coupure, au coût réel, et sa
     * mesure (cause « coupé »). Best-effort : une inscription qui échoue ne masque jamais la cause de la coupure.
     */
    private void recordCutTurn(UUID userId, Workspace workspace, boolean hosted, String model, int inputTokens,
            int outputTokens, int cacheReadTokens, int cacheWriteTokens, int cacheWriteShortTokens,
            int webSearchRequests, java.util.Map<String, long[]> otherModelShares, String lastServedModel, long startedAt, int iterationsUsed,
            Throwable cut, boolean viaJarvis) {
        if (inputTokens + outputTokens <= 0) {
            return;
        }
        try {
            TurnTokens recorded = new TurnTokens(Math.max(0, inputTokens - cacheReadTokens - cacheWriteTokens),
                    outputTokens, cacheReadTokens, cacheWriteTokens, cacheWriteShortTokens);
            TurnExtras extras = new TurnExtras(webSearchRequests, 0L);
            // F-244 / SF-244-01 (D3) — un tour Jarvis coupé compte aussi à la journée de Jarvis (il manquait).
            if (viaJarvis && jarvis != null) {
                try {
                    jarvis.addOpus(userId, () -> otherModelShares.isEmpty()
                            ? quotaService.costOf(recorded, extras, model)
                            : quotaService.costOf(recorded, extras, model, toTurnTokens(otherModelShares)));
                } catch (RuntimeException e) {
                    log.debug("Compteur Jarvis : tour coupé non compté ({})", e.getClass().getSimpleName());
                }
            }
            if (hosted) {
                if (viaJarvis) {
                    quotaService.recordUsage(userId, recorded, extras, null, model,
                            otherModelShares.isEmpty() ? null : toTurnTokens(otherModelShares),
                            otherModelShares.isEmpty() ? null : lastServedModel, workspace.getId(),
                            workspace.getHostId(), JARVIS_OPUS);
                } else if (otherModelShares.isEmpty()) {
                    quotaService.recordUsage(userId, recorded, extras, null, model, workspace.getId(),
                            workspace.getHostId());
                } else {
                    quotaService.recordUsage(userId, recorded, extras, null, model, toTurnTokens(otherModelShares),
                            lastServedModel, workspace.getId(), workspace.getHostId());
                }
            }
            if (turnMeasureWriter != null) {
                turnMeasureWriter.write(new fr.claudegateway.atelier.measure.TurnMeasure(userId, workspace.getId(),
                        workspace.getHostId(), model, java.time.Instant.now(),
                        Math.max(0L, System.currentTimeMillis() - startedAt), iterationsUsed,
                        "coupé (" + cut.getClass().getSimpleName() + ")", 0L, 0L, 0L, 0L,
                        inputTokens, outputTokens, cacheReadTokens, cacheWriteTokens, webSearchRequests, 0, 0,
                        workspace.getTurnChantier(), null, null, null, (long) cacheWriteShortTokens));
            }
            log.info("Tour d'atelier coupé : {} étape(s), {} tokens inscrits ({})", iterationsUsed,
                    inputTokens + outputTokens, cut.getClass().getSimpleName());
        } catch (RuntimeException e) {
            log.warn("Tour coupé : consommation non inscrite ({})", e.getClass().getSimpleName());
        }
    }

    /** Fabrique de threads d'exploration : nommés (diagnostic) et démons (n'empêchent pas l'arrêt). */
    private static java.util.concurrent.ThreadFactory exploreThreadFactory() {
        java.util.concurrent.atomic.AtomicInteger seq = new java.util.concurrent.atomic.AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, "atelier-explore-" + seq.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    /**
     * Exécute une délégation d'exploration (F-39 / SF-39-14) : une sous-boucle en lecture seule dont
     * <b>seule la réponse</b> revient ici. Ce qu'elle a lu reste chez elle — c'est tout l'intérêt.
     *
     * <p>Sa consommation est rendue à l'appelant pour être <b>ajoutée à celle du tour</b> (D4) :
     * elle n'a ni quota propre, ni plafond propre. Une panne dans la sous-boucle devient un résultat
     * d'outil en erreur, jamais un échec du tour principal : c'est une aide, et quand elle échoue,
     * l'agent doit pouvoir faire le travail lui-même.</p>
     *
     * <p>Depuis SF-39-21, {@code explore} peut être appelé <b>concurremment</b> pour plusieurs
     * délégations d'un même tour (voir {@link #readDelegationsConcurrently}). Le corps ci-dessous ne partage
     * aucun état mutable propre au service : {@code userId} et la cible sont passés explicitement, la
     * panoplie est construite par appel, la voie de lecture route par {@code callId} unique côté runner
     * (dispatcher multiplexé), et le {@code stop}/{@code deadline} du tour est partagé (D7).</p>
     */
    private ExplorationOutcome explore(UUID userId, Workspace workspace, AgentToolCall call,
            String model, String apiKey, long deadline) {
        String question = call.input() == null ? null : call.input().path("question").asText(null);
        if (question == null || question.isBlank()) {
            return new ExplorationOutcome(ToolOutcome.error("Question requise pour explorer."), 0, 0, 0, 0);
        }
        String scope = call.input().path("path").asText(null);
        // Outils de la sous-boucle : lecture seule, et cela vaut aussi en cible RUNNER (D2 de
        // SF-39-14). Sa panoplie est CONSTRUITE, jamais dérivée de celle du travail principal
        // (SF-39-20, D1) : elle est la même sur les deux cibles, et n'y perd rien quand la panoplie
        // principale change.
        List<AgentTool> readTools = explorationTools();
        // F-182 / SF-182-02 : un agent nommé apporte sa consigne, ses outils (∩ lecture) et son modèle — celui
        // de la Forge par défaut (D3), pas le modèle d'exploration —, avec le raisonnement de la boucle.
        String agentName = agentOf(call);
        NamedDelegation named = null;
        if (agentName != null) {
            named = namedDelegation(userId, workspace, agentName,
                    fr.claudegateway.atelier.agents.NamedAgentPrompts.Mode.EXPLORE, readTools, model);
            if (named.error() != null) {
                return new ExplorationOutcome(ToolOutcome.error(named.error()), 0, 0, 0, 0);
            }
            readTools = named.tools();
        }
        java.util.Set<String> permitted = named == null ? READ_ONLY_TOOLS : named.allowed();
        // F-149 / SF-149-03 : la sous-boucle tourne sur le modèle d'exploration (Sonnet en prod), là
        // où se concentre la lecture lourde déléguée — repli SÛR sur le modèle principal si non
        // configuré. `model` (le principal) est passé jusqu'ici : la boucle principale n'est jamais
        // affectée. Aucun couplage direct à un modèle : `subModel` est une chaîne remise à
        // `AiAgentProvider` (Provider Independence).
        String subModel = named != null ? named.model()
                : (exploreModel == null || exploreModel.isBlank()) ? model : exploreModel;
        readDelegationTally(userId, workspace).called();
        try {
            AtelierExploration.Result result = AtelierExploration.run(agentProvider, subModel, apiKey,
                    question.trim(), scope, readTools, named == null ? null : named.system(),
                    subCall -> {
                        ToolOutcome outcome = permitted.contains(subCall.name())
                                && READ_ONLY_TOOLS.contains(subCall.name())
                                ? executeTool(userId, workspace, UUID.randomUUID().toString(), subCall,
                                        AtelierProgressListener.NOOP, deadline,
                                        new java.util.concurrent.atomic.AtomicReference<>(AtelierPlan.EMPTY),
                                        // Une exploration est en LECTURE SEULE : elle ne pose aucun
                                        // bloc dans le fil, et n'a donc nulle part où en ranger un.
                                        java.util.Map.of())
                                : ToolOutcome.error("Outil indisponible en exploration : " + subCall.name());
                        return new AtelierExploration.ExecutedTool(outcome.content(), outcome.isError());
                    },
                    () -> interruptedTurns.contains(turnKey(userId, workspace))
                            || System.currentTimeMillis() >= deadline,
                    // F-119 / SF-119-01 : la sous-boucle investigue avec un raisonnement adaptatif
                    // (effort configurable non nul), plus jamais AgentReasoning.none(). Un agent nommé
                    // (F-182) raisonne comme la boucle principale : justesse avant coût.
                    named != null ? reasoning : exploreReasoning);
            return new ExplorationOutcome(ToolOutcome.info(result.answer()),
                    result.inputTokens(), result.outputTokens(),
                    result.cacheReadTokens(), result.cacheWriteTokens(), subModel);
        } catch (RuntimeException ex) {
            // F-224 / SF-224-06 : ce que la sous-boucle avait déjà consommé reste imputé au tour.
            // F-296 / SF-296-03 : l'échec est nommé (accès refusé au modèle ou autre panne), compté et journalisé.
            SubLoopFailure lost = SubLoopFailure.of(ex);
            ToolOutcome failed = readDelegationFailed(userId, workspace, "explore", "L'exploration", subModel, ex);
            return lost == null
                    ? new ExplorationOutcome(failed, 0, 0, 0, 0)
                    : new ExplorationOutcome(failed, lost.inputTokens(), lost.outputTokens(), lost.cacheReadTokens(),
                            lost.cacheWriteTokens(), subModel);
        }
    }

    /**
     * Issue d'une délégation : le résultat rendu au modèle, ce qu'elle a consommé, et le modèle qui l'a servie
     * (F-224 / SF-224-01 : facturée à SON tarif — Sonnet en exploration —, pas à celui du tour) ; {@code null} = rien
     * de servi.
     */
    private record ExplorationOutcome(ToolOutcome outcome, int inputTokens, int outputTokens,
            int cacheReadTokens, int cacheWriteTokens, String model) {
        ExplorationOutcome(ToolOutcome outcome, int inputTokens, int outputTokens, int cacheReadTokens,
                int cacheWriteTokens) {
            this(outcome, inputTokens, outputTokens, cacheReadTokens, cacheWriteTokens, null);
        }
    }

    /**
     * Délègue une <b>sous-tâche écrivaine</b> {@code task} (F-150 / SF-150-02) : le pendant écrivain
     * d'{@link #explore}. Crée un <b>worktree git isolé</b> côté runner (SF-150-01), y fait tourner
     * la sous-boucle {@link AtelierTask} avec la panoplie complète — chaque outil routé vers le runner
     * avec le worktree comme projet —, puis <b>démonte toujours</b> le worktree (D9), y compris sur
     * échec ou interruption. Le coût est imputé au tour (D4) ; seule la synthèse remonte (D5).
     *
     * <p>La porte de confirmation, l'audit et les permissions sont <b>réutilisés</b> : les outils de
     * la sous-boucle passent par {@link #executeToolOnRunner}, comme la boucle principale. Le worktree
     * n'est qu'un chemin transitoire ; l'isolation reste résolue par {@code (user_id, workspace_id)}
     * du tour (D10).</p>
     */
    private TaskOutcome task(UUID userId, Workspace workspace, String callId, AgentToolCall call,
            String model, String apiKey, AtelierProgressListener listener, long deadline) {
        if (!workspace.isRunnerTarget()) {
            return new TaskOutcome(ToolOutcome.error(
                    "`task` n'est disponible que sur un poste connecté (runner)."), 0, 0, 0, 0);
        }
        String prompt = call.input() == null ? null : call.input().path("prompt").asText(null);
        if (prompt == null || prompt.isBlank()) {
            return new TaskOutcome(ToolOutcome.error(
                    "Consigne (`prompt`) requise pour déléguer une sous-tâche."), 0, 0, 0, 0);
        }
        String scope = call.input().path("path").asText(null);
        // F-182 / SF-182-02 : un agent nommé apporte sa consigne, ses outils et son modèle. Résolu AVANT le
        // worktree : un agent introuvable ne laisse rien derrière lui. L'isolation worktree est conservée (D2).
        String agentName = agentOf(call);
        NamedDelegation named = null;
        if (agentName != null) {
            named = namedDelegation(userId, workspace, agentName,
                    fr.claudegateway.atelier.agents.NamedAgentPrompts.Mode.TASK, taskTools(), model);
            if (named.error() != null) {
                return new TaskOutcome(ToolOutcome.error(named.error()), 0, 0, 0, 0);
            }
        }
        String taskId = newTaskId();
        RunnerTarget projectTarget = RunnerTargets.of(workspace);
        // 1. Matérialiser le worktree isolé côté runner (SF-150-01). Un refus (pas git, runner ancien)
        //    est relayé tel quel : le message guide l'utilisateur, rien n'est laissé derrière.
        // F-195 / SF-195-04 : création, restitution et démontage passent un par un (verrou du projet) —
        // deux `git worktree add` simultanés sur le même dépôt se disputent ses verrous ; les sous-boucles,
        // elles, tournent en parallèle.
        RunnerCallResult created;
        synchronized (worktreeLock(userId, workspace.getId())) {
            created = runnerToolGateway.worktreeCreate(projectTarget, callId, taskId);
        }
        if (!created.ok()) {
            return new TaskOutcome(ToolOutcome.error(taskWorktreeRefusal(created)), 0, 0, 0, 0);
        }
        String worktreePath = worktreePathFrom(created.content());
        if (worktreePath == null || worktreePath.isBlank()) {
            synchronized (worktreeLock(userId, workspace.getId())) {
                safeRemoveWorktree(projectTarget, callId, taskId);
            }
            return new TaskOutcome(ToolOutcome.error(
                    "Le worktree n'a pas pu être préparé pour la sous-tâche."), 0, 0, 0, 0);
        }
        // F-150 / SF-150-04 : la sous-boucle `task` tourne sur son modèle configurable
        // (app.atelier.task-model), avec repli SÛR sur le modèle principal si non réglé. Le modèle
        // voyage comme une chaîne via AiAgentProvider (Provider Independence) — aucun couplage direct.
        String subModel = named != null ? named.model()
                : (taskModel == null || taskModel.isBlank()) ? model : taskModel;
        List<AgentTool> tools = named != null ? named.tools() : taskTools();
        java.util.Set<String> permitted = named == null ? null : named.allowed();
        String agentLabel = named == null ? null : agentName;
        AtelierTask.Result[] ran = new AtelierTask.Result[1];
        try {
            AtelierTask.Result result = AtelierTask.run(agentProvider, subModel, apiKey, prompt.trim(),
                    scope, tools, false, named == null ? null : named.system(),
                    subCall -> {
                        // F-182 / SF-182-02 — double verrou : un outil hors de la liste de l'agent nommé
                        // n'atteint jamais le poste.
                        if (permitted != null && !permitted.contains(subCall.name())) {
                            return new AtelierTask.ExecutedTool("Outil « " + subCall.name()
                                    + " » : il n'est pas autorisé à l'agent " + agentLabel + ".", true);
                        }
                        // Chaque outil de la sous-boucle s'exécute SUR LE RUNNER, avec le worktree
                        // comme projet — la porte de confirmation/audit/permissions vient avec.
                        ToolOutcome sub = executeToolOnRunner(userId, workspace,
                                UUID.randomUUID().toString(), subCall, listener, deadline, worktreePath);
                        return new AtelierTask.ExecutedTool(sub.content(), sub.isError());
                    },
                    () -> interruptedTurns.contains(turnKey(userId, workspace))
                            || System.currentTimeMillis() >= deadline,
                    reasoning);
            ran[0] = result;
            // F-150 / SF-150-05 : restitution — on committe le worktree sur SA branche et on remonte
            // la référence (branche + diff résumé) DANS la synthèse. La branche reste dans le dépôt
            // après démontage ; la reprise (merge/cherry-pick) est un acte explicite ultérieur, jamais
            // un merge aveugle dans un arbre potentiellement sale.
            String restitution;
            synchronized (worktreeLock(userId, workspace.getId())) {
                restitution = taskRestitution(projectTarget, callId, taskId);
            }
            String synthesis = result.answer() + restitution;
            return new TaskOutcome(ToolOutcome.info(synthesis),
                    result.inputTokens(), result.outputTokens(),
                    result.cacheReadTokens(), result.cacheWriteTokens(), subModel);
        } catch (RuntimeException ex) {
            // F-224 / SF-224-06 : la consommation n'est pas perdue — celle de la sous-boucle achevée (panne à la
            // restitution) ou celle portée par la panne en route ; jamais les deux (le chemin est l'un OU l'autre).
            AtelierTask.Result finished = ran[0];
            SubLoopFailure lost = finished == null ? SubLoopFailure.of(ex) : null;
            if (finished != null) {
                return new TaskOutcome(ToolOutcome.error("La sous-tâche a échoué ; poursuis toi-même."),
                        finished.inputTokens(), finished.outputTokens(), finished.cacheReadTokens(),
                        finished.cacheWriteTokens(), subModel);
            }
            return lost == null
                    ? new TaskOutcome(ToolOutcome.error("La sous-tâche a échoué ; poursuis toi-même."), 0, 0, 0, 0)
                    : new TaskOutcome(ToolOutcome.error("La sous-tâche a échoué ; poursuis toi-même."),
                            lost.inputTokens(), lost.outputTokens(), lost.cacheReadTokens(), lost.cacheWriteTokens(),
                            subModel);
        } finally {
            // Nettoyage GARANTI (D9), y compris sur échec/interruption : « le tour vit dans le flux ».
            synchronized (worktreeLock(userId, workspace.getId())) {
                safeRemoveWorktree(projectTarget, callId, taskId);
            }
        }
    }

    /**
     * <b>Sous-tâches écrivaines en parallèle</b> (F-195 / SF-195-04) : nombre maximal de {@code task}
     * écrivains d'une même réponse menés ensemble, chacun dans son worktree
     * ({@code app.atelier.task-parallelism}, défaut 3 ; {@code 0}/{@code 1} = l'une après l'autre,
     * le comportement d'avant — coupe-circuit).
     */
    @org.springframework.beans.factory.annotation.Value("${app.atelier.task-parallelism:3}")
    private int taskParallelism;

    /** Doctrine de groupement des sous-tâches écrivaines, quand elles tournent en parallèle (F-195 / SF-195-04). */
    static final String TASK_WRITERS_PARALLEL =
            "Plusieurs sous-tâches qui ÉCRIVENT sur des sujets INDÉPENDANTS, émises dans le MÊME tour, "
                    + "s'exécutent aussi en parallèle — chacune dans son worktree et sur sa branche, sans "
                    + "rien écraser : groupe-les. Des sujets qui dépendent l'un de l'autre s'enchaînent sur "
                    + "des tours successifs.";

    /**
     * <b>Budget par sujet</b> (F-195 / SF-195-05) : temps ajouté au tour par chaque interjection prise en
     * compte ({@code app.atelier.interjection-extra-ms}, défaut 10 min ; {@code 0} = rien n'est ajouté,
     * le comportement d'avant — coupe-circuit), borné à deux fois le budget de tour.
     */
    @org.springframework.beans.factory.annotation.Value("${app.atelier.interjection-extra-ms:600000}")
    private long interjectionExtraMs;

    /**
     * Étapes ajoutées par interjection ({@code app.atelier.interjection-extra-steps}, défaut 15 ;
     * {@code 0} = rien), bornées à deux fois le plafond d'étapes (F-195 / SF-195-05).
     */
    @org.springframework.beans.factory.annotation.Value("${app.atelier.interjection-extra-steps:15}")
    private int interjectionExtraSteps;

    /** Réglage du budget par sujet — exposé pour les tests (F-195 / SF-195-05). */
    void setInterjectionExtension(long extraMs, int extraSteps) {
        this.interjectionExtraMs = extraMs;
        this.interjectionExtraSteps = extraSteps;
    }

    /** L'échéance prolongée d'une interjection, jamais au-delà de deux budgets de tour (SF-195-05). */
    private long extendedDeadline(long deadline, long startedAt) {
        if (interjectionExtraMs <= 0) {
            return deadline;
        }
        return Math.max(deadline, Math.min(startedAt + 2 * turnBudgetMs, deadline + interjectionExtraMs));
    }

    /** Le plafond d'étapes prolongé d'une interjection, jamais au-delà du double (SF-195-05). */
    private int extendedIterationCap(int cap) {
        if (interjectionExtraSteps <= 0) {
            return cap;
        }
        return Math.max(cap, Math.min(2 * maxIterations, cap + interjectionExtraSteps));
    }

    /** Longueur maximale d'une demande rappelée dans la note d'arrêt (SF-195-05). */
    private static final int REQUEST_NOTE_MAX_CHARS = 120;

    /**
     * La note jointe à un arrêt sur budget quand le tour portait plusieurs demandes (F-195 / SF-195-05) :
     * chacune, dans l'ordre, pour que l'utilisateur sache quoi relancer. La gateway ne devine pas
     * laquelle a abouti — elle les nomme toutes et laisse la réponse dire où le travail en est.
     */
    static String unfinishedRequestsNote(List<String> requests) {
        StringBuilder note = new StringBuilder("\n\nCe message portait ")
                .append(requests.size()).append(" demandes ; le travail s'est arrêté avant d'en rendre "
                        + "compte entièrement. Relance celles qui n'ont pas abouti :");
        int index = 1;
        for (String request : requests) {
            String plain = request == null ? "" : request
                    .replaceAll("\\[Interjection de l'utilisateur — [^\\]]*\\] ", "")
                    .replaceAll("\\s+", " ").strip();
            if (plain.length() > REQUEST_NOTE_MAX_CHARS) {
                plain = plain.substring(0, REQUEST_NOTE_MAX_CHARS - 1) + "…";
            }
            note.append("\n").append(index++).append(") ").append(plain);
        }
        return note.toString();
    }

    /** Réglage des sous-tâches parallèles — exposé pour les tests (F-195 / SF-195-04). */
    void setTaskParallelism(int taskParallelism) {
        this.taskParallelism = taskParallelism;
    }

    /** Verrous de compaction par sujet (F-221 / SF-221-01) : un résumé et une frontière par sujet. */
    private final java.util.Map<String, Object> compactionLocks = new java.util.concurrent.ConcurrentHashMap<>();

    private Object compactionLock(UUID userId, UUID workspaceId) {
        return compactionLocks.computeIfAbsent(turnKey(userId, workspaceId), key -> new Object());
    }

    /** Verrous par projet : gestes git du worktree, puis invites d'autorisation (F-195 / SF-195-04). */
    private final java.util.Map<String, Object> worktreeLocks = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Map<String, Object> promptLocks = new java.util.concurrent.ConcurrentHashMap<>();

    private Object worktreeLock(UUID userId, UUID workspaceId) {
        return worktreeLocks.computeIfAbsent(turnKey(userId, workspaceId), key -> new Object());
    }

    private Object promptLock(UUID userId, UUID workspaceId) {
        return promptLocks.computeIfAbsent(turnKey(userId, workspaceId), key -> new Object());
    }

    /** Une sous-tâche écrivaine menée en parallèle : l'identifiant sous lequel elle est partie, son issue. */
    private record ParallelTask(String callId, TaskOutcome outcome) {
    }

    /**
     * Les sous-tâches ÉCRIVAINES consécutives qui commencent à {@code from} (F-195 / SF-195-04), bornées
     * à {@link #taskParallelism} et au reste du plafond de délégations ({@code budget}).
     */
    private List<AgentToolCall> writerTaskGroupFrom(List<AgentToolCall> calls, int from, int budget) {
        List<AgentToolCall> group = new ArrayList<>();
        for (int i = from; i < calls.size() && group.size() < Math.min(taskParallelism, budget); i++) {
            AgentToolCall call = calls.get(i);
            if (!"task".equals(call.name()) || isReadOnlyTask(call)) {
                break;
            }
            group.add(call);
        }
        return group;
    }

    /**
     * Mène ensemble des sous-tâches écrivaines (F-195 / SF-195-04). Chacune a SON worktree et SA branche :
     * aucune n'écrit dans la copie de travail réelle, donc aucune n'écrase l'autre. Les issues reviennent
     * dans l'ordre d'émission ; deux sous-tâches qui ont touché les mêmes fichiers le disent dans la
     * synthèse de la seconde (réconciliation explicite, jamais un écrasement). L'écran reçoit les
     * invites (une à la fois) ; les sorties de commandes, entremêlées sinon, ne sont pas diffusées — la
     * synthèse de chacune l'est, dans l'ordre, par la boucle.
     */
    private java.util.Map<AgentToolCall, ParallelTask> runTasksInParallel(UUID userId, Workspace workspace,
            List<AgentToolCall> group, String model, String apiKey, AtelierProgressListener listener,
            long deadline) {
        java.util.Map<AgentToolCall, ParallelTask> done = new java.util.IdentityHashMap<>();
        AtelierProgressListener shared = new PromptOnlyListener(listener);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(
                Math.min(taskParallelism, group.size()), taskThreadFactory());
        try {
            List<String> ids = new ArrayList<>(group.size());
            List<java.util.concurrent.Future<TaskOutcome>> futures = new ArrayList<>(group.size());
            for (AgentToolCall call : group) {
                String id = correlationId(call);
                ids.add(id);
                futures.add(pool.submit(() -> task(userId, workspace, id, call, model, apiKey, shared, deadline)));
            }
            List<java.util.Set<String>> touched = new ArrayList<>(group.size());
            for (int i = 0; i < group.size(); i++) {
                TaskOutcome outcome;
                try {
                    outcome = futures.get(i).get();
                } catch (java.util.concurrent.ExecutionException ex) {
                    outcome = new TaskOutcome(ToolOutcome.error("La sous-tâche a échoué ; poursuis toi-même."),
                            0, 0, 0, 0);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    outcome = new TaskOutcome(ToolOutcome.error("La sous-tâche a été interrompue."), 0, 0, 0, 0);
                }
                java.util.Set<String> files = touchedFiles(outcome.outcome().content());
                java.util.Set<String> overlap = new java.util.TreeSet<>();
                for (java.util.Set<String> earlier : touched) {
                    for (String file : files) {
                        if (earlier.contains(file)) {
                            overlap.add(file);
                        }
                    }
                }
                touched.add(files);
                if (!overlap.isEmpty() && !outcome.outcome().isError()) {
                    outcome = new TaskOutcome(ToolOutcome.info(outcome.outcome().content()
                            + "\n\nAttention : une autre sous-tâche de ce tour a aussi modifié "
                            + String.join(", ", overlap)
                            + ". Les branches sont séparées : réconcilie-les avant de les intégrer, rien n'a été "
                            + "écrasé."), outcome.inputTokens(), outcome.outputTokens(),
                            outcome.cacheReadTokens(), outcome.cacheWriteTokens(), outcome.model());
                }
                done.put(group.get(i), new ParallelTask(ids.get(i), outcome));
            }
        } finally {
            pool.shutdownNow();
        }
        log.info("Sous-tâches écrivaines menées en parallèle (workspace={}, nombre={})", workspace.getId(),
                group.size());
        return done;
    }

    /** Ligne d'un résumé {@code git diff --stat} : {@code  chemin | 3 ++-}. */
    private static final java.util.regex.Pattern DIFF_STAT_LINE =
            java.util.regex.Pattern.compile("^\\s*(\\S.*?)\\s+\\|\\s+(\\d+|Bin)");

    /** Les fichiers listés par le résumé de diff joint à une synthèse de sous-tâche (SF-150-05). */
    static java.util.Set<String> touchedFiles(String synthesis) {
        java.util.Set<String> files = new java.util.LinkedHashSet<>();
        if (synthesis == null) {
            return files;
        }
        for (String line : synthesis.split("\\R")) {
            java.util.regex.Matcher matcher = DIFF_STAT_LINE.matcher(line);
            if (matcher.find()) {
                files.add(matcher.group(1).strip());
            }
        }
        return files;
    }

    /** Threads des sous-tâches parallèles : nommés (diagnostic) et démons. */
    private static java.util.concurrent.ThreadFactory taskThreadFactory() {
        java.util.concurrent.atomic.AtomicInteger seq = new java.util.concurrent.atomic.AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, "atelier-task-" + seq.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    /**
     * Écoute partagée par des sous-tâches parallèles (F-195 / SF-195-04) : elle relaie ce que
     * l'utilisateur doit voir pour décider — les invites d'autorisation et le poste hors ligne —,
     * sérialisé, et tait les sorties de commandes qui, venues de plusieurs sous-tâches, s'entremêleraient.
     */
    private static final class PromptOnlyListener implements AtelierProgressListener {
        private final AtelierProgressListener delegate;

        PromptOnlyListener(AtelierProgressListener delegate) {
            this.delegate = delegate;
        }

        @Override
        public void onAction(AtelierStepEvent step) {
            // Émis par la boucle principale, pas par une sous-tâche.
        }

        @Override
        public void onText(String text) {
            // Aucun texte de la sous-boucle n'est relayé : sa synthèse l'est, par la boucle.
        }

        @Override
        public synchronized void onConfirmRequest(AtelierConfirmRequest request) {
            delegate.onConfirmRequest(request);
        }

        @Override
        public synchronized void onConfirmResolved(AtelierConfirmResolved resolved) {
            delegate.onConfirmResolved(resolved);
        }

        @Override
        public synchronized void onRunnerOffline(java.util.UUID hostId) {
            delegate.onRunnerOffline(hostId);
        }
    }

    /** Issue d'une sous-tâche : le résultat rendu au modèle, ce qu'elle a consommé (imputé au tour), son modèle. */
    private record TaskOutcome(ToolOutcome outcome, int inputTokens, int outputTokens,
            int cacheReadTokens, int cacheWriteTokens, String model) {
        TaskOutcome(ToolOutcome outcome, int inputTokens, int outputTokens, int cacheReadTokens,
                int cacheWriteTokens) {
            this(outcome, inputTokens, outputTokens, cacheReadTokens, cacheWriteTokens, null);
        }
    }

    /**
     * Impute la consommation d'une sous-boucle servie par un AUTRE modèle que celui du tour à la part de ce modèle
     * (F-224 / SF-224-01) : le relevé la chiffre à son tarif. Le volume du tour ne change pas.
     */
    static void addDelegatedShare(java.util.Map<String, long[]> shares, String turnModel, String subModel,
            long inputTokens, long outputTokens, long cacheReadTokens, long cacheWriteTokens) {
        if (subModel == null || subModel.isBlank() || subModel.equals(turnModel)) {
            return;
        }
        long[] acc = shares.computeIfAbsent(subModel, k -> new long[5]);
        acc[0] += Math.max(0L, inputTokens - cacheReadTokens - cacheWriteTokens);
        acc[1] += outputTokens;
        acc[2] += cacheReadTokens;
        acc[3] += cacheWriteTokens;
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper TASK_MAPPER =
            new com.fasterxml.jackson.databind.ObjectMapper();

    /** Identifiant de tâche sûr pour le runner (borné {@code [A-Za-z0-9_-]}) : 32 caractères hexa. */
    private static String newTaskId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /**
     * Panoplie <b>complète</b> de la sous-tâche (F-150 / SF-150-02) : les outils fichiers du runner
     * ({@code read_file}/{@code write_file}/{@code edit_file}/{@code multi_edit}/{@code grep}/
     * {@code glob}) et {@code bash}. Elle est CONSTRUITE, jamais dérivée de la panoplie du tour :
     * elle reste stable quel que soit ce que la boucle principale déclare (cache F-134 de la
     * sous-boucle).
     */
    private List<AgentTool> taskTools() {
        Map<String, Object> stringProp = Map.of("type", "string");
        List<AgentTool> tools = new ArrayList<>(fileTools(stringProp, true));
        Map<String, Object> bashProps = new java.util.LinkedHashMap<>();
        bashProps.put("command", stringProp);
        bashProps.put("cwd", stringProp);
        bashProps.put("timeout", Map.of("type", "integer"));
        tools.add(new AgentTool("bash",
                "Exécute une commande shell dans le worktree de la sous-tâche, depuis sa racine. "
                        + "Renvoie la sortie (stdout et stderr) et le code de sortie.",
                Map.of("type", "object", "properties", bashProps, "required", List.of("command"))));
        return List.copyOf(tools);
    }

    /** Chemin du worktree renvoyé par le runner (relatif à la racine du poste), ou {@code null}. */
    private static String worktreePathFrom(String content) {
        if (content == null || content.isBlank()) {
            return null;
        }
        try {
            JsonNode node = TASK_MAPPER.readTree(content);
            String path = node.path("worktreePath").asText(null);
            return path == null || path.isBlank() ? null : path;
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return null;
        }
    }

    /** Message de refus guidant quand le worktree ne peut pas être créé (F-150 / SF-150-02). */
    private static String taskWorktreeRefusal(RunnerCallResult created) {
        if (RunnerErrorCodes.UNSUPPORTED_TOOL.equals(created.errorCode())) {
            return "Le poste connecté ne prend pas encore en charge les sous-tâches `task` "
                    + "(worktree) : mets à jour le runner, ou utilise `explore` pour lire.";
        }
        String message = created.errorMessage();
        return message == null || message.isBlank()
                ? "La sous-tâche n'a pas pu démarrer : worktree indisponible."
                : message;
    }

    /**
     * Restitution d'une sous-tâche (F-150 / SF-150-05) : committe le worktree sur SA branche et rend
     * une référence (branche + diff résumé) à joindre à la synthèse. Ne casse jamais le tour — un
     * runner ancien ({@code unsupported_tool}) ou un échec rend une référence vide, la synthèse remonte
     * quand même. <b>Jamais de merge aveugle</b> : la branche reste dans le dépôt, la reprise est un
     * acte explicite ultérieur de l'utilisateur.
     */
    private String taskRestitution(RunnerTarget projectTarget, String callId, String taskId) {
        RunnerCallResult finalized;
        try {
            finalized = runnerToolGateway.worktreeFinalize(projectTarget, callId, taskId, null);
        } catch (RuntimeException ex) {
            return "";
        }
        if (finalized == null || !finalized.ok()) {
            return "";
        }
        try {
            JsonNode node = TASK_MAPPER.readTree(finalized.content());
            if (!node.path("hasChanges").asBoolean(false)) {
                return "\n\n(Sous-tâche sans changement : rien à reprendre.)";
            }
            String branch = node.path("branch").asText("");
            String diffStat = node.path("diffStat").asText("");
            StringBuilder note = new StringBuilder(
                    "\n\n— Changements isolés sur la branche `").append(branch)
                    .append("` (la copie de travail réelle n'a pas été touchée). Pour les intégrer, "
                            + "reprends-la explicitement (merge/cherry-pick).");
            if (!diffStat.isBlank()) {
                note.append("\n").append(diffStat);
            }
            return note.toString();
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return "";
        }
    }

    /** Démonte le worktree sans jamais lever : le nettoyage ne doit pas casser le tour (D9). */
    private void safeRemoveWorktree(RunnerTarget projectTarget, String callId, String taskId) {
        try {
            runnerToolGateway.worktreeRemove(projectTarget, callId, taskId);
        } catch (RuntimeException ignore) {
            // Best-effort : le reap (démarrage runner / prochain task) rattrapera un worktree resté.
        }
    }

    /**
     * Vérifie qu'une précision peut être déposée sur ce projet (F-39 / SF-39-19, F-84 / SF-84-06) :
     * l'appartenance d'abord — un projet qu'on ne possède pas rend 404, jamais un refus qui
     * révélerait son existence.
     *
     * <p>La file elle-même vit dans le <b>tour vivant</b> ({@code LiveTurn}) depuis SF-84-06 : elle
     * n'a de sens que tant qu'un tour existe, et ce service est un singleton partagé.</p>
     *
     * @throws WorkspaceNotFoundException si le workspace n'est pas possédé
     */
    public void requireSteerable(UUID userId, UUID workspaceId) {
        workspaceService.requireOwned(userId, workspaceId);
    }

    /**
     * Résultat d'une compaction manuelle (F-162 / SF-162-04) : le geste « Compacter maintenant ».
     *
     * @param compacted       vrai si des tours anciens ont été résumés ; faux quand il n'y avait rien à
     *                        compacter, que la compaction est désactivée, ou que l'appel de synthèse a
     *                        échoué (best-effort : le fil reste alors intact)
     * @param summarizedTurns nombre de tours résumés, capté via {@link AtelierProgressListener#onCompactionDone(int)}
     */
    public record AtelierCompactResult(boolean compacted, int summarizedTurns) {
    }

    /**
     * <b>Compaction douce à la demande</b> (F-162 / SF-162-04) : l'utilisateur demande explicitement de
     * résumer les vieux tours pour alléger le contexte vif — <b>en gardant le résumé</b>. À la différence
     * du « Nouveau départ » ({@link AtelierThreadService#restart}), qui est un reset <b>dur</b> (le résumé
     * est effacé, tout l'historique replié), ce geste passe par {@link AtelierCompactionService#compactNow}
     * : les tours anciens sont résumés, le résumé conservé dans {@code chatThreadSummary}, la frontière
     * {@code chatThreadStartedAt} avancée. La mémoire reste — c'est ce qui distingue les deux chemins.
     *
     * <p><b>Isolation {@code user_id}</b> : {@code requireOwned} d'abord, toujours (404 sur un projet
     * d'autrui — un utilisateur ne compacte jamais le workspace d'un autre). La compaction elle-même ne
     * lit que les messages filtrés {@code workspace_id} + {@code user_id}.</p>
     *
     * <p><b>Best-effort</b> : comme la compaction automatique, un appel de synthèse en échec n'écrit rien
     * et laisse le fil intact — on renvoie alors un résultat neutre plutôt qu'une erreur. Rien à compacter
     * (fil déjà court) rend aussi un résultat neutre : ce n'est pas une anomalie.</p>
     *
     * @return le nombre de tours résumés et si une compaction a réellement eu lieu
     */
    public AtelierCompactResult compactManually(UUID userId, UUID workspaceId) {
        Workspace workspace = workspaceService.requireOwned(userId, workspaceId); // 404 si non possédé (isolation) — TOUJOURS en premier
        if (compactionService == null) {
            // Service non branché (mêmes conditions que la boucle) : rien à compacter, pas d'erreur.
            return new AtelierCompactResult(false, 0);
        }
        // Même clé fournisseur que la boucle : BYOK (compte du client) ou plateforme (null).
        String apiKey = byokKeyService.resolveActiveApiKey(userId).orElse(null);
        // Un listener capteur relève le N émis par la compaction (SF-162-03), sans rien afficher : le
        // geste manuel n'a pas de tour vivant, l'écran pilote la barre et le marqueur depuis la réponse.
        CompactionTurnCounter counter = new CompactionTurnCounter();
        AtelierCompactionService.CompactionOutcome outcome =
                compactionService.compactNow(userId, workspace, apiKey, counter);
        return new AtelierCompactResult(outcome.compacted(), counter.summarizedTurns);
    }

    /**
     * Listener minimal (F-162 / SF-162-04) qui ne fait que <b>relever</b> le nombre de tours résumés
     * émis par la compaction — aucun affichage, aucun flux : la compaction manuelle rend son N dans la
     * réponse HTTP. Best-effort côté compaction : ces méthodes ne lèvent jamais.
     */
    private static final class CompactionTurnCounter implements AtelierProgressListener {
        private int summarizedTurns;

        @Override
        public void onCompactionDone(int turns) {
            this.summarizedTurns = turns;
        }

        // Les deux seules méthodes non-`default` de l'interface : sans objet pour un capteur muet.
        @Override
        public void onAction(AtelierStepEvent step) {
            // rien : la compaction manuelle ne relaie aucune étape
        }

        @Override
        public void onText(String text) {
            // rien : la compaction manuelle ne relaie aucun texte
        }
    }

    /** Identifiant d'appel normalisé, tel que la porte l'attend. */
    private static String callIdOf(String toolUseId) {
        return toolUseId == null ? "" : toolUseId.trim();
    }

    /** Clef de marque d'interruption : l'utilisateur ET le workspace, jamais l'un sans l'autre. */
    private static String turnKey(UUID userId, UUID workspaceId) {
        return turnKey(userId, workspaceId, null);
    }

    /**
     * Clef d'état du tour <b>par fil</b> (F-221 / SF-221-01) : utilisateur, workspace et chantier. Deux tours
     * vivants d'un même sujet — fil commun et chantier, ou deux chantiers — ne partagent jamais
     * l'interruption, « tout autoriser », le plafond de dépense ni l'état de la machine. Le fil commun garde
     * la clef d'avant F-221.
     */
    static String turnKey(UUID userId, UUID workspaceId, Integer chantier) {
        return chantier == null ? userId + ":" + workspaceId : userId + ":" + workspaceId + ":ch" + chantier;
    }

    /** La clef du tour porté par cette instance de workspace (son fil : {@link Workspace#getTurnChantier()}). */
    private static String turnKey(UUID userId, Workspace workspace) {
        return turnKey(userId, workspace.getId(), workspace.getTurnChantier());
    }

    /** Historique des messages de l'atelier (isolation {@code user_id}). */
    public List<AtelierMessage> history(UUID userId, UUID workspaceId) {
        return history(userId, workspaceId, null);
    }

    /**
     * Historique <b>vu du fil</b> {@code chantier} (F-221 / SF-221-01) : exactement ce que son tour relit,
     * sans la frontière de rejeu (l'écran montre aussi ce qui a été résumé). {@code null} = tout le sujet.
     */
    public List<AtelierMessage> history(UUID userId, UUID workspaceId, Integer chantier) {
        workspaceService.requireOwned(userId, workspaceId);
        List<AtelierMessage> all = messageRepository.findByWorkspaceIdAndUserIdOrderByCreatedAtAsc(workspaceId, userId);
        return chantier == null ? all : threadOf(userId, workspaceId, chantier, all);
    }

    /**
     * Les <b>pièces jointes</b> de chaque message donné (F-169 / SF-169-02), pour les rendre dans la
     * bulle au rechargement du fil. Isolation stricte {@code (user_id, workspace_id)}. Vide (jamais
     * {@code null}) quand le service de dépôt n'est pas branché ou qu'aucun message n'a de pièce jointe.
     */
    public java.util.Map<UUID, List<fr.claudegateway.atelier.deposit.AtelierAttachedFile>>
            attachedFilesByMessage(UUID userId, UUID workspaceId, java.util.Collection<UUID> messageIds) {
        if (depositConsumptionService == null) {
            return java.util.Map.of();
        }
        return depositConsumptionService.attachedFilesByMessage(userId, workspaceId, messageIds);
    }

    /**
     * Rappel à la demande (F-162 / SF-162-01) : cherche un mot-clé dans l'historique de la
     * <b>conversation</b> du fil courant et rend au modèle seulement des extraits pertinents bornés.
     *
     * <p><b>Isolation stricte</b> : la recherche est filtrée {@code workspace_id} <b>ET</b>
     * {@code user_id} dans la requête ({@link AtelierMessageRepository#searchByContent}) — un
     * utilisateur ne peut jamais rappeler les messages d'un autre, ni d'un autre workspace.</p>
     *
     * <p><b>Sur tout le fil</b> : la requête ne pose <b>aucune</b> frontière de rejeu/compaction (à la
     * différence de la lecture bornée de la boucle). {@code recall} retrouve donc même les tours
     * résumés, repliés, ou d'avant un « Nouveau départ » — c'est ce qui rend la compaction et le reset
     * sûrs, le détail restant rappelable à la demande. Recherche + relais, jamais un moteur IA.</p>
     */
    /**
     * {@code carte_chercher} (F-174 / SF-174-05, D8) : interroge la carte du poste de ce projet sur
     * l'index, côté gateway. Jamais d'exception vers la boucle : une carte muette rend un message.
     */
    private ToolOutcome searchMap(UUID userId, Workspace workspace, AgentToolCall call) {
        String query = arg(call.input(), "requete");
        String type = arg(call.input(), "type");
        String identifier = arg(call.input(), "identifiant");
        if (isBlank(query) && isBlank(type) && isBlank(identifier)) {
            return ToolOutcome.error("carte_chercher : donne une requête, un type de ressource ou un "
                    + "identifiant.");
        }
        try {
            String answer = hostKnowledge.searchMap(userId, workspace.getId(), query, type, identifier);
            if (answer == null || answer.isBlank()) {
                return ToolOutcome.info("La carte de ce poste ne répond rien à cette recherche (elle peut "
                        + "être incomplète, ou pas encore indexée) : vérifie sur le poste si besoin.");
            }
            return ToolOutcome.info(answer);
        } catch (RuntimeException ex) {
            log.debug("carte_chercher en échec ({})", ex.getClass().getSimpleName());
            return ToolOutcome.error("La carte est momentanément indisponible : lis le fichier de carte "
                    + "concerné avec read_file.");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private ToolOutcome recall(UUID userId, Workspace workspace, AgentToolCall call,
            AtelierProgressListener listener) {
        String query = arg(call.input(), "query");
        if (query == null || query.isBlank()) {
            return ToolOutcome.error(
                    "Requête requise pour recall : donne un mot-clé à chercher dans l'historique du fil.");
        }
        String needle = query.trim();

        // F-178 / SF-178-01 (D1) : portée « poste », au terminal du poste SEULEMENT. Ailleurs, le
        // paramètre n'est pas déclaré ; s'il est envoyé malgré tout, il est ignoré (le fil, jamais plus).
        if (RECALL_SCOPE_HOST.equalsIgnoreCase(String.valueOf(arg(call.input(), RECALL_SCOPE_ARG)).strip())
                && workspace.isHostTerminal() && workspace.getHostId() != null) {
            return recallHost(userId, workspace, needle, listener);
        }

        // F-162 / SF-162-06 : d'abord le SÉMANTIQUE (par le sens), s'il est actif — « adressage réseau »
        // retrouve « VPC CIDR » sans le mot exact. Isolé user + workspace, relecture re-filtrée (défense
        // en profondeur). Repli mot-clé si éteint, en échec, ou 0 résultat (un message pas encore embeddé
        // reste ainsi retrouvable par le mot).
        // F-247 / SF-247-13 (D14) : les captures de conversations du sujet, en UNION (table propre, jamais
        // rejouées dans le contexte), mêmes bornes, même repli mot-clé.
        String captures = captureExtracts(userId, workspace, needle);
        // F-292 / SF-292-03 : les conversations des sujets FUSIONNÉS dans celui-ci (historiques repris), par le mot.
        String merged = mergedExtracts(userId, workspace, needle);
        if (!merged.isEmpty()) {
            captures = captures.isEmpty() ? merged : captures + "\n\n" + merged;
        }
        List<AtelierMessage> semantic = semanticRecallMatches(userId, workspace, needle);
        if (semantic != null && !semantic.isEmpty()) {
            return withCaptures(formatRecall(semantic, needle, true, workspace, userId, listener), captures);
        }

        // Repli mot-clé (SF-162-01, INCHANGÉ) : le filet qui ne casse jamais.
        String term = "%" + needle.toLowerCase(java.util.Locale.ROOT) + "%";
        List<AtelierMessage> matches = messageRepository.searchByContent(workspace.getId(), userId,
                term, org.springframework.data.domain.PageRequest.of(0, RECALL_MAX_EXTRACTS));
        if (matches.isEmpty()) {
            if (!captures.isEmpty()) {
                return ToolOutcome.info("Aucun extrait trouvé pour « " + needle + " » dans l'historique de ce fil.\n"
                        + captures);
            }
            return ToolOutcome.info(
                    "Aucun extrait trouvé pour « " + needle + " » dans l'historique de ce fil.");
        }
        return withCaptures(formatRecall(matches, needle, false, workspace, userId, listener), captures);
    }

    /** F-247 / SF-247-13 — les captures du sujet pour {@code recall} (facultatif). */
    private fr.claudegateway.atelier.recall.CaptureRecall captureRecall;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setCaptureRecall(fr.claudegateway.atelier.recall.CaptureRecall captureRecall) {
        this.captureRecall = captureRecall;
    }

    /**
     * F-292 / SF-292-03 — les extraits des historiques repris par ce sujet (sujets fusionnés dedans) pour
     * {@code recall} : recherche par le mot, isolée {@code user_id} + ensemble des pierres tombales de CE sujet.
     * Vide sans fusion ou sans résultat ; ne lève jamais.
     */
    private String mergedExtracts(UUID userId, Workspace workspace, String needle) {
        try {
            java.util.Map<UUID, String> names = new java.util.LinkedHashMap<>();
            for (Workspace merged : workspaceService.mergedInto(userId, workspace.getId())) {
                if (userId.equals(merged.getUserId())) {
                    names.put(merged.getId(), merged.getName());
                }
            }
            if (names.isEmpty()) {
                return "";
            }
            String term = "%" + needle.toLowerCase(java.util.Locale.ROOT) + "%";
            List<AtelierMessage> matches = messageRepository.searchByContentInWorkspaces(names.keySet(), userId, term,
                    org.springframework.data.domain.PageRequest.of(0, RECALL_MAX_EXTRACTS));
            if (matches == null || matches.isEmpty()) {
                return "";
            }
            StringBuilder out = new StringBuilder("Dans les historiques repris (sujets fusionnés dans celui-ci) :\n");
            for (AtelierMessage message : matches) {
                out.append("\n[").append(names.getOrDefault(message.getWorkspaceId(), "?")).append(" (repris) · ")
                        .append(message.getCreatedAt() == null ? "?" : message.getCreatedAt().toLocalDate())
                        .append(" · ").append("USER".equals(message.getRole()) ? "utilisateur" : "assistant")
                        .append("] ").append(recallExtract(message.getContent(), needle)).append('\n');
            }
            return out.toString().strip();
        } catch (RuntimeException ex) {
            log.debug("Historiques repris non lus ({})", ex.getClass().getSimpleName());
            return "";
        }
    }

    private String captureExtracts(UUID userId, Workspace workspace, String needle) {
        if (captureRecall == null) {
            return "";
        }
        try {
            String s = captureRecall.extracts(userId, workspace.getId(), needle);
            return s == null ? "" : s;
        } catch (RuntimeException ex) {
            return "";
        }
    }

    private static ToolOutcome withCaptures(ToolOutcome base, String captures) {
        if (captures == null || captures.isEmpty() || base == null || base.isError()) {
            return base;
        }
        return new ToolOutcome(base.content() + "\n\n" + captures, false, base.action(), base.mediaBlocks());
    }

    /**
     * {@code recall} à portée <b>poste</b> (F-178 / SF-178-01, D1) : cherche dans le terminal du poste et
     * dans les sujets de <b>ce</b> poste, du <b>même</b> utilisateur.
     *
     * <p><b>Isolation</b> : l'ensemble des fils est résolu ici, depuis le terminal <b>possédé</b>
     * ({@code requireOwned} en tête du tour) — {@code listByHost(userId, hostId)} filtre déjà
     * {@code user_id} et {@code host_id} ; les requêtes refiltrent {@code user_id} ; la relecture
     * sémantique refiltre {@code user_id} + ensemble de fils. Le terminal Teams n'en fait pas partie (il a
     * son propre volet). Aucun identifiant venu du modèle n'intervient.</p>
     */
    private ToolOutcome recallHost(UUID userId, Workspace workspace, String needle,
            AtelierProgressListener listener) {
        java.util.Map<UUID, String> names = new java.util.LinkedHashMap<>();
        names.put(workspace.getId(), "terminal du poste");
        for (Workspace subject : workspaceService.listByHost(userId, workspace.getHostId())) {
            if (userId.equals(subject.getUserId()) && workspace.getHostId().equals(subject.getHostId())) {
                names.put(subject.getId(), subject.getName());
            }
        }
        // F-292 / SF-292-03 : les historiques repris (sujets fusionnés) restent cherchables depuis le poste.
        for (Workspace merged : workspaceService.mergedOfHost(userId, workspace.getHostId())) {
            if (userId.equals(merged.getUserId()) && workspace.getHostId().equals(merged.getHostId())) {
                names.put(merged.getId(), merged.getName() + " (repris)");
            }
        }
        java.util.Set<UUID> scope = names.keySet();
        List<AtelierMessage> matches = null;
        boolean semantic = false;
        if (semanticRecall.isEnabled()) {
            try {
                List<UUID> ids = semanticRecall.searchAcross(userId, scope, needle, RECALL_MAX_EXTRACTS);
                if (ids != null && !ids.isEmpty()) {
                    java.util.Map<UUID, AtelierMessage> byId = new java.util.HashMap<>();
                    for (AtelierMessage m : messageRepository.findByUserIdAndWorkspaceIdInAndIdIn(userId, scope,
                            ids)) {
                        byId.put(m.getId(), m);
                    }
                    List<AtelierMessage> ordered = new java.util.ArrayList<>();
                    for (UUID id : ids) {
                        if (byId.containsKey(id)) {
                            ordered.add(byId.get(id));
                        }
                    }
                    if (!ordered.isEmpty()) {
                        matches = ordered;
                        semantic = true;
                    }
                }
            } catch (RuntimeException ex) {
                log.debug("Rappel sémantique (poste) indisponible, repli mot-clé : {}",
                        ex.getClass().getSimpleName());
            }
        }
        if (matches == null) {
            String term = "%" + needle.toLowerCase(java.util.Locale.ROOT) + "%";
            matches = messageRepository.searchByContentInWorkspaces(scope, userId, term,
                    org.springframework.data.domain.PageRequest.of(0, RECALL_MAX_EXTRACTS));
        }
        int searched = names.size() - 1; // les sujets, hors terminal du poste
        if (matches == null || matches.isEmpty()) {
            return ToolOutcome.info("Aucun extrait trouvé pour « " + needle + " » dans les conversations du "
                    + "poste (" + searched + (searched > 1 ? " sujets" : " sujet") + " et le terminal du poste).");
        }
        StringBuilder out = new StringBuilder();
        out.append(matches.size()).append(matches.size() > 1 ? " extraits trouvés" : " extrait trouvé")
                .append(semantic ? " par le sens" : "")
                .append(" pour « ").append(needle).append(" » dans les conversations du poste (")
                .append(searched).append(searched > 1 ? " sujets" : " sujet")
                .append(" et le terminal du poste)")
                .append(semantic ? ", du plus proche au plus lointain :\n" : ", du plus récent au plus ancien :\n");
        List<String> where = new java.util.ArrayList<>();
        for (AtelierMessage message : matches) {
            String subject = names.getOrDefault(message.getWorkspaceId(), "?");
            if (!where.contains(subject)) {
                where.add(subject);
            }
            String who = "USER".equals(message.getRole()) ? "utilisateur" : "assistant";
            out.append("\n[").append(subject).append(" · ")
                    .append(message.getCreatedAt() == null ? "?" : message.getCreatedAt().toLocalDate())
                    .append(" · ").append(who).append("] ")
                    .append(recallExtract(message.getContent(), needle)).append('\n');
        }
        // Visibilité (SF-162-03, réutilisée) : « Détail rappelé · poste (N sujets) · data-platform, lzi ».
        try {
            listener.onRecalled("poste (" + searched + (searched > 1 ? " sujets" : " sujet") + ") · "
                    + String.join(", ", where));
        } catch (RuntimeException ex) {
            log.debug("Signal de rappel (poste) ignoré : {}", ex.getClass().getSimpleName());
        }
        return ToolOutcome.info(out.toString().strip());
    }

    /**
     * Chemin sémantique du {@code recall} (F-162 / SF-162-06) : embed la requête, cherche les plus proches
     * voisins pgvector <b>isolés {@code user_id} + {@code workspace_id}</b>, puis relit les messages par
     * ids <b>re-filtrés {@code user_id} + {@code workspace_id}</b> (défense en profondeur) et les réordonne
     * selon la similarité. Renvoie {@code null} — ce qui déclenche le repli mot-clé — quand le sémantique
     * est éteint, en échec, ou sans résultat. Ne lève jamais.
     */
    private List<AtelierMessage> semanticRecallMatches(UUID userId, Workspace workspace, String needle) {
        if (!semanticRecall.isEnabled()) {
            return null;
        }
        try {
            List<UUID> ids = semanticRecall.search(userId, workspace.getId(), needle, RECALL_MAX_EXTRACTS);
            if (ids == null || ids.isEmpty()) {
                return null;
            }
            List<AtelierMessage> found = messageRepository.findByWorkspaceIdAndUserIdAndIdIn(
                    workspace.getId(), userId, ids);
            if (found.isEmpty()) {
                return null;
            }
            java.util.Map<UUID, AtelierMessage> byId = new java.util.HashMap<>();
            for (AtelierMessage message : found) {
                byId.put(message.getId(), message);
            }
            // Réordonne selon l'ordre de similarité (le IN du repository ne garantit pas l'ordre).
            List<AtelierMessage> ordered = new java.util.ArrayList<>();
            for (UUID id : ids) {
                AtelierMessage message = byId.get(id);
                if (message != null) {
                    ordered.add(message);
                }
            }
            return ordered.isEmpty() ? null : ordered;
        } catch (RuntimeException ex) {
            log.debug("Rappel sémantique indisponible, repli mot-clé : {}", ex.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * Met en forme le résultat de {@code recall} (F-162 / SF-162-01/06) : en-tête, puis un extrait borné et
     * fenêtré par message, chacun repéré « tour N · date · rôle ». Émet le repère de visibilité (SF-162-03,
     * best-effort). Commun au chemin sémantique et au repli mot-clé — seule l'en-tête diffère.
     */
    private ToolOutcome formatRecall(List<AtelierMessage> matches, String needle, boolean semantic,
            Workspace workspace, UUID userId, AtelierProgressListener listener) {
        StringBuilder out = new StringBuilder();
        out.append(matches.size())
                .append(matches.size() > 1 ? " extraits trouvés" : " extrait trouvé")
                .append(semantic ? " par le sens" : "")
                .append(" pour « ").append(needle)
                .append(" » dans l'historique de ce fil (fil entier, y compris tours résumés, repliés "
                        + "ou d'avant un « Nouveau départ »)")
                .append(semantic ? ", du plus proche au plus lointain :\n"
                        : ", du plus récent au plus ancien :\n");
        // Tours retrouvés, dans l'ordre de rencontre et sans doublon : le repère « Détail rappelé ·
        // tour N » (F-162 / SF-162-03) montre à l'écran OÙ le détail a été retrouvé.
        java.util.List<Long> foundTurns = new java.util.ArrayList<>();
        for (AtelierMessage message : matches) {
            // Numéro de tour : le nᵉ message USER jusqu'à cet instant inclus. Un extrait tiré d'une
            // réponse d'assistant porte le numéro du tour utilisateur auquel il répond.
            long turn = messageRepository.countByWorkspaceIdAndUserIdAndRoleAndCreatedAtLessThanEqual(
                    workspace.getId(), userId, "USER", message.getCreatedAt());
            if (!foundTurns.contains(turn)) {
                foundTurns.add(turn);
            }
            String who = "USER".equals(message.getRole()) ? "utilisateur" : "assistant";
            out.append("\n[tour ").append(turn)
                    .append(" · ").append(message.getCreatedAt().toLocalDate())
                    .append(" · ").append(who).append("] ")
                    .append(recallExtract(message.getContent(), needle)).append('\n');
        }
        // Visibilité (F-162 / SF-162-03) : best-effort — l'affichage ne fait jamais échouer l'outil.
        safeRecalled(listener, foundTurns);
        return ToolOutcome.info(out.toString().strip());
    }

    /**
     * Relaie « Détail rappelé · tour N » sans jamais lever (F-162 / SF-162-03) : l'affichage est
     * best-effort. Le repère est mis en forme « tour N » (un seul) ou « tours N, M » (plusieurs).
     */
    private static void safeRecalled(AtelierProgressListener listener, List<Long> foundTurns) {
        if (foundTurns == null || foundTurns.isEmpty()) {
            return;
        }
        String repere = (foundTurns.size() == 1 ? "tour " : "tours ")
                + foundTurns.stream().map(String::valueOf)
                        .collect(java.util.stream.Collectors.joining(", "));
        try {
            listener.onRecalled(repere);
        } catch (RuntimeException ex) {
            log.debug("Signal de rappel (recall) ignoré : {}", ex.getClass().getSimpleName());
        }
    }

    /**
     * Extrait borné et fenêtré autour de la première occurrence du mot-clé (F-162 / SF-162-01) : au
     * plus {@link #RECALL_EXTRACT_CHARS} caractères, espaces normalisés, avec des points de suspension
     * là où le contenu a été coupé. Le mot-clé reste ainsi visible même dans un long message.
     */
    private static String recallExtract(String content, String needle) {
        if (content == null || content.isBlank()) {
            return "";
        }
        String flat = content.replaceAll("\\s+", " ").strip();
        if (flat.length() <= RECALL_EXTRACT_CHARS) {
            return flat;
        }
        int idx = flat.toLowerCase(java.util.Locale.ROOT).indexOf(needle.toLowerCase(java.util.Locale.ROOT));
        if (idx < 0) {
            idx = 0;
        }
        int start = Math.max(0, idx - RECALL_EXTRACT_CHARS / 2);
        int end = Math.min(flat.length(), start + RECALL_EXTRACT_CHARS);
        start = Math.max(0, end - RECALL_EXTRACT_CHARS); // recadre si l'on a buté sur la fin
        String slice = flat.substring(start, end).strip();
        return (start > 0 ? "…" : "") + slice + (end < flat.length() ? "…" : "");
    }

    // ----------------------------------------------------------------- outils

    /**
     * Traduit un appel d'outil en étape de progression pour l'UI (SF-28-05), ou {@code null} si l'outil
     * n'a pas d'étape visible. Le chemin/terme est extrait des arguments ({@code path} / {@code query}).
     */
    private AtelierProgressListener.AtelierStepEvent stepFor(AgentToolCall call) {
        JsonNode input = call.input();
        return switch (call.name()) {
            case "read_file" -> new AtelierProgressListener.AtelierStepEvent("read", arg(input, "path"));
            case "write_file" -> new AtelierProgressListener.AtelierStepEvent("write", arg(input, "path"));
            // SF-39-06 (D4) : une édition ciblée est une écriture pour l'écran — c'est ce qui
            // déclenche le rafraîchissement du fichier ouvert. Le journal, lui, garde le nom réel.
            // multi_edit (F-121 / SF-121-06) est une écriture pour l'écran, comme edit_file.
            case "edit_file", "multi_edit" -> new AtelierProgressListener.AtelierStepEvent("write", arg(input, "path"));
            case "list_files" -> new AtelierProgressListener.AtelierStepEvent("list", null);
            case "search_files" -> new AtelierProgressListener.AtelierStepEvent("search", arg(input, "query"));
            // F-121 / SF-121-01 : grep/glob se montrent à l'écran comme une recherche, avec le motif.
            case "grep", "glob" -> new AtelierProgressListener.AtelierStepEvent("search", arg(input, "pattern"));
            // F-162 / SF-162-03 : recall a désormais son étape PROPRE (« Recherche dans l'historique… »),
            // distincte de la recherche fichiers/web — l'écran nomme ainsi ce qui est fouillé (SF-162-01
            // se contentait du type générique « search »). Le repère du tour retrouvé arrive après, par
            // l'événement `recall` (onRecalled).
            case "recall" -> new AtelierProgressListener.AtelierStepEvent("recall", arg(input, "query"));
            // F-174 / SF-174-05 : l'interrogation de la carte est une recherche, comme grep.
            case MAP_SEARCH_TOOL_NAME -> new AtelierProgressListener.AtelierStepEvent("search",
                    arg(input, "requete") != null ? arg(input, "requete") : arg(input, "identifiant"));
            // F-38 / SF-38-07 : la commande elle-même est l'information utile à l'écran, tronquée
            // pour qu'un one-liner de 3 000 caractères ne noie pas la liste des étapes (contrat §3).
            case "bash" -> new AtelierProgressListener.AtelierStepEvent("bash",
                    shorten(arg(input, "command"), STEP_COMMAND_CHARS));
            // F-121 / SF-121-07 : le suivi d'une commande de fond s'affiche comme un bash, avec
            // l'identifiant relu/arrêté — l'information utile à l'écran.
            case "bash_output" -> new AtelierProgressListener.AtelierStepEvent("bash",
                    "sortie " + arg(input, "bash_id"));
            case "kill_shell" -> new AtelierProgressListener.AtelierStepEvent("bash",
                    "arrêt " + arg(input, "shell_id"));
            case "kill_all_shells" -> new AtelierProgressListener.AtelierStepEvent("bash", "tout arrêter");
            // F-84 / SF-84-04 : une délégation peut durer des minutes — la question part à l'écran
            // AVANT, sans quoi le terminal reste muet tout du long.
            case "explore" -> new AtelierProgressListener.AtelierStepEvent("explore",
                    shorten(delegationLabel(input, "question"), STEP_COMMAND_CHARS));
            // F-150 / SF-150-02 : une sous-tâche `task` peut durer — sa consigne part à l'écran AVANT.
            case "task" -> new AtelierProgressListener.AtelierStepEvent("task",
                    shorten(delegationLabel(input, "prompt"), STEP_COMMAND_CHARS));
            // F-190 / SF-190-05 : la vidéo dit ce qu'elle fait — mode, fichier, son — dès le départ.
            case fr.claudegateway.atelier.video.VideoToolCatalog.IMAGES ->
                    new AtelierProgressListener.AtelierStepEvent("video", videoStep(input));
            case fr.claudegateway.atelier.video.VideoToolCatalog.STATUS ->
                    new AtelierProgressListener.AtelierStepEvent("video", "suivi de l'extraction");
            // F-215 / SF-215-02 : le rendu dit ce qu'il rend dès le départ.
            case fr.claudegateway.atelier.video.VideoRenderToolCatalog.RENDER ->
                    new AtelierProgressListener.AtelierStepEvent("video", shorten(
                            input.path("verifier_seulement").asBoolean(false) ? "préparation du rendu vidéo"
                                    : "rendu vidéo : " + arg(input, "dossier"), STEP_COMMAND_CHARS));
            case fr.claudegateway.atelier.video.VideoRenderToolCatalog.STATUS ->
                    new AtelierProgressListener.AtelierStepEvent("video", "suivi du rendu");
            // F-215 / SF-215-03 : la relecture et les briques disent ce qu'elles font dès le départ.
            case fr.claudegateway.atelier.video.VideoRenderToolCatalog.CHECK ->
                    new AtelierProgressListener.AtelierStepEvent("video", shorten(
                            "relecture vidéo : " + arg(input, "dossier"), STEP_COMMAND_CHARS));
            case fr.claudegateway.atelier.video.VideoKitToolCatalog.TOOL ->
                    new AtelierProgressListener.AtelierStepEvent("video", shorten(
                            input.hasNonNull("dossier") ? "briques vidéo : " + arg(input, "dossier")
                                    : "recherche d'icônes : " + arg(input, "chercher"), STEP_COMMAND_CHARS));
            // F-212 / SF-212-03 : la session de preuve se montre comme une commande, avec son titre.
            case fr.claudegateway.atelier.proof.ProofToolCatalog.TOOL ->
                    new AtelierProgressListener.AtelierStepEvent("bash",
                            shorten("captures de preuve : " + arg(input, "titre"), STEP_COMMAND_CHARS));
            // Le plan a son propre affichage (SF-39-13) : une étape de plus le dirait deux fois.
            case "set_plan" -> null;
            // Le plan soumis a son propre affichage (SF-121-10, comme set_plan) : pas d'étape en double.
            case "exit_plan_mode" -> null;
            // La question a son propre événement (F-164 / SF-164-01, onQuestion) : pas d'étape en double.
            case "demander" -> null;
            // Les questions du tour ont leur propre événement (F-210 / SF-210-01, onQuestions).
            case fr.claudegateway.atelier.questions.QuestionToolCatalog.SPLIT,
                    fr.claudegateway.atelier.questions.QuestionToolCatalog.TRACK -> null;
            // Tout autre outil (volet Teams, outils à venir) se montre quand il COMMENCE, avec sa
            // cible d'audit — ce qu'on a demandé, jamais ce qui est revenu (F-88 / SF-88-03, D2).
            // F-234 / SF-234-04 (D5) : un outil métier muet (chantier, attente, passation…) reçoit une
            // étiquette de scène, POUR L'ÉCRAN SEULEMENT — le journal garde auditTarget, inchangé.
            default -> call.name() == null || call.name().isBlank()
                    ? null
                    : new AtelierProgressListener.AtelierStepEvent(call.name(),
                            sceneLabelOrAuditTarget(call));
        };
    }

    /**
     * L'étiquette d'une extraction vidéo (F-190 / SF-190-05) : le mode (plans ou zoom), le fichier,
     * et le son s'il est demandé — ce que l'utilisateur doit lire pour savoir ce qui se passe.
     */
    String videoStep(JsonNode input) {
        String path = arg(input, "path");
        String file = path == null || path.isBlank() ? "(vidéo non précisée)"
                : path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1);
        String mode = arg(input, "mode");
        String what;
        if (mode == null || mode.isBlank() || "plans".equalsIgnoreCase(mode)) {
            what = "extraction des plans";
        } else if ("intervalle".equalsIgnoreCase(mode) || "interval".equalsIgnoreCase(mode)) {
            String from = arg(input, "from");
            String to = arg(input, "to");
            String every = arg(input, "every_seconds");
            what = "zoom " + (from == null ? "?" : from) + " → " + (to == null ? "?" : to)
                    + ", toutes les " + (every == null ? "5" : every) + " s";
        } else {
            what = "extraction (" + mode + ")";
        }
        boolean sound = (arg(input, "transcript") != null && !arg(input, "transcript").isBlank())
                || input != null && input.path("transcribe").asBoolean(false);
        return shorten(what + (sound ? " + son" : "") + " · " + file, STEP_COMMAND_CHARS);
    }

    /** Tronque un texte à {@code max} caractères, sans marqueur : c'est une étiquette, pas un contenu. */
    private static String shorten(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    /** Extrait un argument texte d'un input d'outil (ou {@code null} si absent). */
    private String arg(JsonNode input, String name) {
        return input == null ? null : input.path(name).asText(null);
    }

    /** Identifiant de corrélation d'un appel d'outil : celui du fournisseur, ou un UUID de secours. */
    private String correlationId(AgentToolCall call) {
        return call.id() == null || call.id().isBlank() ? UUID.randomUUID().toString() : call.id();
    }

    /**
     * Point de contrôle <b>après écriture de fichier</b> (F-50 / SF-50-01).
     *
     * <p>C'est le premier point d'accroche de la boucle maison : jusqu'ici, rien ne s'exécutait
     * autour d'un appel d'outil, et aucune règle ne pouvait passer du statut de consigne à celui de
     * verrou. Le geste est celui qui a déjà fait ses preuves avec la porte de confirmation
     * (SF-38-08) : le résultat rendu au modèle devient une <b>erreur</b>, et cette erreur porte
     * <b>l'action corrective</b> — c'est le modèle qui doit corriger, donc le message lui dit quoi
     * faire, pas seulement ce qui ne va pas.</p>
     *
     * <p>Trois bornes, et elles comptent :</p>
     * <ul>
     *   <li>seules les écritures <b>abouties</b> sont contrôlées — une écriture en échec n'a rien
     *       produit qu'on puisse juger, et empiler un second message d'erreur sur le premier
     *       brouillerait la correction attendue ;</li>
     *   <li>l'action fichier destinée à l'écran est <b>conservée</b> : le fichier existe, l'éditeur
     *       ouvert doit se rafraîchir, même si la suite est un blocage ;</li>
     *   <li>sans contrôle enregistré, la méthode rend l'issue inchangée — F-50 livre le mécanisme,
     *       pas son contenu.</li>
     * </ul>
     */
    private ToolOutcome applyWriteCheckpoint(UUID userId, UUID workspaceId, AgentToolCall call,
            ToolOutcome outcome) {
        if (outcome.isError() || !isFileWrite(call.name())
                || !checkpointRunner.hasCheckpoints(AtelierCheckpointKind.AFTER_FILE_WRITE)) {
            return outcome;
        }
        JsonNode input = call.input();
        // Ce que le modèle a DEMANDÉ d'écrire, jamais une relecture du disque : en cible RUNNER le
        // fichier vit sur la machine de l'utilisateur, et la gateway n'y retourne pas pour contrôler.
        // Ce que le modèle a introduit : le new_string d'edit_file, la concaténation des new_string
        // de multi_edit (F-121 / SF-121-06), le content plein de write_file.
        String content = switch (call.name()) {
            case "edit_file" -> arg(input, "new_string");
            case "multi_edit" -> multiEditNewText(input);
            default -> arg(input, "content");
        };
        AtelierCheckpointVerdict verdict = checkpointRunner.run(AtelierCheckpointKind.AFTER_FILE_WRITE,
                AtelierCheckpointContext.afterFileWrite(userId, workspaceId, call.name(),
                        arg(input, "path"), content));
        if (!verdict.blocked()) {
            return outcome;
        }
        return new ToolOutcome(AtelierCheckpointRunner.writeBlockedMessage(verdict), true, outcome.action());
    }

    /**
     * Point de contrôle <b>avant commande</b> (F-52 / SF-52-01).
     *
     * <p>F-50 avait laissé {@code bash} de côté, au motif qu'il a « déjà sa porte et son journal ».
     * Le motif ne tient pas pour une vérification <b>mécanique</b> : la porte de confirmation
     * n'inspecte <b>rien</b> du contenu de la commande — elle demande une autorisation — et SF-38-20
     * l'a rendue débrayable par projet. Une règle qui doit refuser un marqueur dans un message de
     * commit n'a donc nulle part où se brancher, jusqu'ici.</p>
     *
     * <p>Deux bornes : le point n'est atteint que pour {@code bash}, et rien n'est lu tant qu'aucun
     * contrôle n'est enregistré ({@code hasCheckpoints}) — l'immense majorité des projets n'en a
     * aucun, et ils ne doivent pas payer une lecture de plus par commande.</p>
     *
     * @return le résultat d'outil à rendre au modèle si la commande est refusée, ou {@code null} si
     *         elle peut suivre son chemin
     */
    private ToolOutcome applyCommandCheckpoint(UUID userId, UUID workspaceId,
            RunnerTarget runnerTarget, String callId, AgentToolCall call, String target) {
        if (!"bash".equals(call.name())
                || !checkpointRunner.hasCheckpoints(AtelierCheckpointKind.BEFORE_COMMAND)) {
            return null;
        }
        JsonNode input = call.input();
        AtelierCheckpointVerdict verdict = checkpointRunner.run(AtelierCheckpointKind.BEFORE_COMMAND,
                AtelierCheckpointContext.beforeCommand(userId, workspaceId, arg(input, "command"),
                        arg(input, "cwd")));
        if (!verdict.blocked()) {
            return null;
        }
        // Refus AVANT émission : rien n'est parti sur la machine. Le journal le dit — sans le motif,
        // qui porte le travail de l'utilisateur (règle SF-38-08 / D11).
        runnerAuditService.recordDenied(userId, runnerTarget, callId, call.name(), target,
                RunnerAuditOutcome.DENIED);
        return ToolOutcome.error(AtelierCheckpointRunner.commandBlockedMessage(verdict));
    }

    /**
     * Exécute un outil Radar (F-104 / SF-104-01).
     *
     * <p><b>Le second verrou</b> : le premier est que ces outils ne sont pas déclarés hors de la garde
     * ({@code RadarToolCatalog}). Celui-ci refuse l'appel même si le modèle nomme l'outil de lui-même — la
     * garde est réévaluée, et rien n'est lu ni écrit. Le périmètre est le poste du terminal, jamais un
     * identifiant venu du modèle.</p>
     */
    private ToolOutcome executeRadarTool(UUID userId, Workspace workspace, AgentToolCall call,
            fr.claudegateway.radar.RadarNote note) {
        if (radarToolExecutor == null || !radarToolCatalog.isOpenFor(userId, workspace)) {
            return ToolOutcome.error("Les outils Radar n'existent que dans le terminal Teams d'un client suivi "
                    + "par la Vigie : réponds sans eux.");
        }
        fr.claudegateway.radar.RadarToolExecutor.Outcome outcome = radarToolExecutor.execute(
                new fr.claudegateway.radar.RadarScope(userId, workspace.getHostId()), call.name(), call.input(), note);
        return outcome.error() ? ToolOutcome.error(outcome.content()) : ToolOutcome.info(outcome.content());
    }

    /** F-243 / SF-243-03 — {@code agenda_poser} : refusé hors fil Jarvis ; rien n'est posé avant le « oui ». */
    private ToolOutcome executeJarvisCalendarTool(UUID userId, Workspace workspace, AgentToolCall call) {
        if (jarvis == null) {
            return ToolOutcome.error("L'agenda n'est pas disponible : réponds sans lui.");
        }
        JarvisAtelierPort.ToolResult result = jarvis.executeCalendarTool(userId, workspace, call.name(), call.input());
        return result.error() ? ToolOutcome.error(result.content()) : ToolOutcome.info(result.content());
    }

    /**
     * F-242 / SF-242-05 — un outil {@code courriel_*} : refusé hors fil Jarvis ; chaque contenu rendu est balisé non
     * fiable ; la boîte est revérifiée sous {@code user_id}.
     */
    private ToolOutcome executeJarvisMailTool(UUID userId, Workspace workspace, AgentToolCall call) {
        if (jarvis == null) {
            return ToolOutcome.error("Le courrier n'est pas disponible : réponds sans lui.");
        }
        JarvisAtelierPort.ToolResult result = jarvis.executeMailTool(userId, workspace, call.name(), call.input());
        return result.error() ? ToolOutcome.error(result.content()) : ToolOutcome.info(result.content());
    }

    /**
     * Exécute {@code email_me} (F-110 / SF-110-02) : le destinataire est résolu par la gateway, jamais lu dans
     * l'appel. Un courriel mis en file pose son reçu dans le tour et le relaie à l'écran.
     */
    private ToolOutcome executeEmailTool(UUID userId, Workspace workspace, String callId, AgentToolCall call,
            AtelierProgressListener listener,
            java.util.Map<String, fr.claudegateway.mail.ClientMailReceipt> emailsOfTurn) {
        if (clientMailTool == null) {
            return ToolOutcome.error("L'envoi de courriels n'est pas disponible : réponds sans lui.");
        }
        fr.claudegateway.mail.ClientMailTool.Outcome outcome = clientMailTool.send(userId, workspace, callId,
                call.input());
        if (outcome.receipt() != null) {
            emailsOfTurn.put(callId, outcome.receipt());
            listener.onEmail(callId, outcome.receipt());
        }
        return outcome.error() ? ToolOutcome.error(outcome.content()) : ToolOutcome.info(outcome.content());
    }

    /**
     * Exécute {@code create_subject} (F-141 / SF-141-03) : crée un dossier-projet sous la racine du
     * poste et hérite la gouvernance par le <b>chemin de création existant</b>
     * ({@link WorkspaceService#openOnHost} → {@code WorkspaceCreatedEvent} → dépôt idempotent
     * {@code CREATE_ONLY} de STATE.md/PLAN-ACTION.md/skills). Aucune logique de semis dupliquée,
     * aucun écrasement.
     *
     * <p><b>Isolation</b> : la création porte le {@code user_id} de l'appelant et le {@code host_id}
     * du terminal <b>déjà possédé</b> ({@code workspace} vient de {@code requireOwned} dans
     * {@link #chat}). Réservé au terminal du poste : ailleurs, l'outil n'est même pas déclaré, et ce
     * garde-fou refuse un appel malgré tout.</p>
     */
    private ToolOutcome executeCreateSubject(UUID userId, Workspace workspace, AgentToolCall call) {
        if (!workspace.isHostTerminal()) {
            return ToolOutcome.error("create_subject n'existe qu'au terminal du poste (la racine). "
                    + "Réponds sans lui.");
        }
        UUID hostId = workspace.getHostId();
        if (hostId == null) {
            return ToolOutcome.error("Ce terminal n'est rattaché à aucun poste : impossible de créer "
                    + "un sujet. Réponds sans lui.");
        }
        String name = arg(call.input(), "name");
        if (name == null || name.isBlank()) {
            return ToolOutcome.error("Donne un nom de dossier pour le sujet (paramètre « name »), "
                    + "puis reprends.");
        }
        try {
            // F-292 / SF-292-01 : le DOSSIER d'abord. Le dépôt de gouvernance hérité part après la validation du
            // sujet et lit le dossier du projet ; sans dossier, le runner répondait « introuvable » et le dépôt
            // était abandonné en silence (pentest-aemi, pentests : ni GOUVERNANCE.md ni skills). Un chemin
            // invalide lève ici, avant tout aller-retour au poste, la même erreur qu'openOnHost.
            String normalized = fr.claudegateway.runner.host.RunnerProjectPath.normalize(name.strip());
            if (subjectFolderOps != null
                    && fr.claudegateway.atelier.sujets.SubjectFolderOps.safePath(normalized).isEmpty()) {
                return ToolOutcome.error("Nom de sujet inexploitable : un nom de dossier simple (lettres, chiffres, "
                        + "espaces, point, tiret, souligné), sans quote ni caractère spécial. Reprends.");
            }
            fr.claudegateway.atelier.sujets.SubjectFolderOps.Outcome folder = subjectFolderOps == null
                    ? null
                    : subjectFolderOps.ensureFolder(userId, fr.claudegateway.runner.exec.RunnerTargets.of(workspace),
                            normalized);
            Workspace created = workspaceService.openOnHost(userId, hostId, name.strip(),
                    workspace.getName());
            String path = created.getProjectPath() == null ? name.strip() : created.getProjectPath();
            if (subjectFolderFirstUse != null && folder != null && folder.inPlace()) {
                subjectFolderFirstUse.noteSeen(userId, created); // SF-292-06 : ce dossier a existé
            }
            // Le dépôt de gouvernance est un effet de bord silencieux du chemin de création (F-75) :
            // il s'est déclenché sur la validation de la transaction, sans rien à narrer ici.
            return ToolOutcome.info("Sujet « " + created.getName() + " » créé sous la racine du poste ("
                    + path + ", id : " + created.getId() + ")" + folderNote(folder)
                    + " Dépose maintenant l'information dans « " + path + " » avec write_file.");
        } catch (fr.claudegateway.runner.host.HostProjectExistsException ex) {
            // Jamais d'écrasement : le sujet existe déjà. On dépose dedans, ou on reclasse.
            return ToolOutcome.error("Ce sujet existe déjà : " + ex.getMessage()
                    + " Dépose l'information dedans avec write_file, ou reclasse-la — ne le recrée pas.");
        } catch (fr.claudegateway.runner.host.InvalidProjectPathException ex) {
            return ToolOutcome.error("Nom de sujet inexploitable : " + ex.getMessage()
                    + " Donne un nom de dossier simple sous la racine, puis reprends.");
        }
    }

    /**
     * Ce que {@code create_subject} dit du dossier sur le poste (F-292 / SF-292-01). Sans opérations de dossier
     * branchées (formes historiques), la phrase d'avant F-292. Un échec n'est jamais tu : sans dossier, la
     * gouvernance héritée ne s'est pas posée.
     */
    static String folderNote(fr.claudegateway.atelier.sujets.SubjectFolderOps.Outcome folder) {
        if (folder == null) {
            return ", avec sa gouvernance héritée (STATE.md, PLAN-ACTION.md, skills) si le poste est gouverné.";
        }
        if (folder.inPlace()) {
            return (folder == fr.claudegateway.atelier.sujets.SubjectFolderOps.Outcome.ALREADY
                    ? ", dossier déjà présent sur le poste" : ", dossier créé sur le poste")
                    + ", avec sa gouvernance héritée (GOUVERNANCE.md, skills…) si le poste est gouverné.";
        }
        return ". ATTENTION : le dossier n'a PAS pu être créé sur le poste ("
                + (folder == fr.claudegateway.atelier.sujets.SubjectFolderOps.Outcome.UNREACHABLE
                        ? "poste injoignable" : "commande refusée")
                + ") : la gouvernance héritée n'a donc pas été déposée. Ton premier write_file créera le dossier ; "
                + "dis à l'utilisateur d'appliquer ensuite la gouvernance du poste (écran Gouvernance, « Appliquer »).";
    }

    /**
     * Exécute {@code reclass_entry} (F-141 / SF-141-04) : déplace un fait durable d'une carte vers
     * une autre (sujet↔sujet, racine↔projet) en un geste, avec trace. <b>Réutilise l'écriture des
     * cartes existante</b> ({@link fr.claudegateway.governance.GovernanceHostFiles}, outils runner
     * existants {@code governance_map_read}/{@code governance_map_write}) — aucun nouvel outil runner.
     *
     * <p><b>Ordre choisi pour ne jamais perdre le fait</b> : on ajoute d'abord à la destination, puis
     * on retire de la source. Si le retrait échoue, le fait est <b>dupliqué</b> (récupérable), jamais
     * perdu. Pas d'annulation automatique (aucune infrastructure d'annulation) : la trace vit dans le
     * journal d'audit des écritures et dans la confirmation rendue.</p>
     *
     * <p><b>Isolation</b> {@code user_id}+{@code host_id} : la carte visée est celle du poste
     * <b>déjà possédé</b> du terminal ({@code workspace} vient de {@code requireOwned}).</p>
     */
    private ToolOutcome executeReclassEntry(UUID userId, Workspace workspace, AgentToolCall call) {
        if (!workspace.isHostTerminal() || governanceHostFiles == null) {
            return ToolOutcome.error("reclass_entry n'existe qu'au terminal du poste (la racine). "
                    + "Réponds sans lui.");
        }
        UUID hostId = workspace.getHostId();
        if (hostId == null) {
            return ToolOutcome.error("Ce terminal n'est rattaché à aucun poste : rien à reclasser.");
        }
        String from = arg(call.input(), "from");
        String to = arg(call.input(), "to");
        String entry = arg(call.input(), "entry");
        if (from == null || from.isBlank() || to == null || to.isBlank()
                || entry == null || entry.isBlank()) {
            return ToolOutcome.error("Donne le fichier source (« from »), le fichier destination "
                    + "(« to ») et le texte exact de la ligne à déplacer (« entry »), puis reprends.");
        }
        from = from.strip();
        to = to.strip();
        String needle = entry.strip();
        if (from.equals(to)) {
            return ToolOutcome.error("Source et destination sont identiques (" + from + ") : rien à "
                    + "déplacer.");
        }
        fr.claudegateway.governance.GovernanceHostRef host =
                fr.claudegateway.governance.GovernanceHostRef.of(hostId);
        // 1) Lire la source et vérifier que l'entrée y est. Le doute n'écrit pas.
        var sourceRead = governanceHostFiles.read(userId, host, from);
        if (sourceRead.presence()
                != fr.claudegateway.governance.GovernanceHostFiles.Presence.PRESENT) {
            return ToolOutcome.error("Impossible de lire la carte source « " + from + " » (état : "
                    + sourceRead.presence() + "). Vérifie le chemin, puis reprends — rien n'a été "
                    + "déplacé.");
        }
        String sourceContent = sourceRead.contentOrEmpty();
        String[] sourceLines = sourceContent.split("\n", -1);
        java.util.List<String> kept = new java.util.ArrayList<>(sourceLines.length);
        boolean found = false;
        for (String line : sourceLines) {
            if (!found && line.strip().equals(needle)) {
                found = true; // On ne retire que la PREMIÈRE occurrence exacte.
                continue;
            }
            kept.add(line);
        }
        if (!found) {
            return ToolOutcome.error("La ligne exacte n'a pas été trouvée dans « " + from + " ». "
                    + "Copie le texte EXACT de la ligne (paramètre « entry »), puis reprends — rien "
                    + "n'a été déplacé.");
        }
        // 2) Ajouter d'abord à la destination (jamais perdre le fait), avec une trace de provenance.
        var targetRead = governanceHostFiles.read(userId, host, to);
        // Seuls PRESENT (on complète) et ABSENT (on crée) autorisent l'écriture ; tout doute s'abstient.
        if (targetRead.presence()
                != fr.claudegateway.governance.GovernanceHostFiles.Presence.PRESENT
                && targetRead.presence()
                != fr.claudegateway.governance.GovernanceHostFiles.Presence.ABSENT) {
            return ToolOutcome.error("Impossible de lire la carte destination « " + to + " » (état : "
                    + targetRead.presence() + "). Rien n'a été déplacé.");
        }
        String targetContent = targetRead.contentOrEmpty();
        String trace = " (reclassé depuis " + from + " le " + java.time.LocalDate.now() + ")";
        StringBuilder newTarget = new StringBuilder(targetContent);
        if (newTarget.length() > 0 && newTarget.charAt(newTarget.length() - 1) != '\n') {
            newTarget.append('\n');
        }
        newTarget.append(needle).append(trace).append('\n');
        if (!governanceHostFiles.write(userId, host, to, newTarget.toString())) {
            return ToolOutcome.error("Écriture de la destination « " + to + " » impossible : rien "
                    + "n'a été déplacé (la source est intacte).");
        }
        // 3) Retirer de la source. En cas d'échec ici, le fait est en double (récupérable), pas perdu.
        String newSource = String.join("\n", kept);
        if (!governanceHostFiles.write(userId, host, from, newSource)) {
            return ToolOutcome.error("Le fait a été ajouté à « " + to + " » mais n'a pas pu être "
                    + "retiré de « " + from + " » : retire-le à la main pour éviter le doublon.");
        }
        return ToolOutcome.info("Reclassé : la ligne a été déplacée de « " + from + " » vers « " + to
                + " »" + trace + ".");
    }

    /**
     * Les outils qui modifient un fichier du projet, et eux seuls (F-50 / SF-50-01, étendu F-121 /
     * SF-121-06 à {@code multi_edit}). Point unique : en rangeant {@code multi_edit} ici, il hérite
     * <b>sans autre modification</b> du point de contrôle après écriture (F-50), de la garde/note de
     * fraîcheur (SF-121-19), du défaut de permission {@code askBeforeEdit} et de la marque de mutation.
     */
    private static boolean isFileWrite(String tool) {
        return "write_file".equals(tool) || "edit_file".equals(tool) || "multi_edit".equals(tool);
    }

    /**
     * Amorce le suivi de fraîcheur (F-121 / SF-121-19) depuis l'historique rejoué : tout chemin déjà
     * lu ou écrit dans un tour <b>précédent</b> du fil est marqué connu, si bien que la garde ne refuse
     * pas une édition d'un fichier lu au message d'avant. On lit les seuls blocs {@code tool_use}
     * {@code read_file}/{@code write_file}/{@code edit_file} des messages déjà en mémoire — aucun accès
     * base ni runner supplémentaire.
     */
    private void seedFreshnessFromHistory(AtelierFileFreshness freshness, List<AgentMessage> messages) {
        for (AgentMessage message : messages) {
            if (message == null || message.content() == null) {
                continue;
            }
            for (AgentContentBlock block : message.content()) {
                if (block instanceof AgentContentBlock.ToolUse toolUse
                        && ("read_file".equals(toolUse.name()) || isFileWrite(toolUse.name()))) {
                    freshness.seedKnown(arg(toolUse.input(), "path"));
                }
            }
        }
    }

    /**
     * Garde de fraîcheur AVANT émission (F-121 / SF-121-19) : rend le message de refus d'une
     * édition/écrasement à l'aveugle, ou {@code null} pour laisser passer. L'existence — qui distingue un
     * écrasement d'une création — est <b>prouvée</b> via l'index de repo, sans aller-retour runner ;
     * toute incertitude reste en repli sûr (autorisé).
     */
    private String freshnessGuard(UUID userId, Workspace workspace, AtelierFileFreshness freshness,
            AgentToolCall call) {
        if (!isFileWrite(call.name())) {
            return null;
        }
        String path = arg(call.input(), "path");
        // Existence PROUVÉE via l'index de repo (aucun aller-retour runner). L'index muet ⇒ non prouvée
        // ⇒ repli sûr (pas de refus). Vaut pour les deux écritures : edit_file comme write_file.
        boolean existsOnDisk = repoIndex.indexed(userId, workspace, path);
        return freshness.refuseWrite(call.name(), path, existsOnDisk).orElse(null);
    }

    /**
     * Tient à jour le suivi de fraîcheur après un outil de fichier abouti (F-121 / SF-121-19) et joint
     * au résultat, le cas échéant, la note « ce fichier a changé depuis ta lecture ». Les autres outils
     * passent inchangés.
     */
    private String withFreshnessNote(AtelierFileFreshness freshness, AgentToolCall call, String content) {
        String tool = call.name();
        if ("read_file".equals(tool)) {
            java.util.Optional<String> note =
                    freshness.noteRead(arg(call.input(), "path"), content, isPaginatedRead(call.input()));
            if (note.isPresent()) {
                String base = content == null ? "" : content;
                return base.isBlank() ? note.get() : base + "\n\n" + note.get();
            }
        } else if (isFileWrite(tool)) {
            boolean isWrite = "write_file".equals(tool);
            // write_file connaît le fichier entier (le champ `content`) ; edit_file non (seul le
            // remplacement) — on n'en garde alors pas d'empreinte, une relecture rétablira la base.
            // Un edit_file à l'aveugle non refusé (existence non prouvée) reçoit le rappel doux SF-119-05.
            java.util.Optional<String> reminder = freshness.noteWrite(tool, arg(call.input(), "path"),
                    isWrite ? arg(call.input(), "content") : null, isWrite);
            if (reminder.isPresent()) {
                String base = content == null ? "" : content;
                return base.isBlank() ? reminder.get() : base + "\n\n" + reminder.get();
            }
        }
        return content;
    }

    /** Vrai pour une lecture partielle (F-121 / SF-121-19) : {@code offset} au-delà de la 1re ligne, ou
     * {@code limit} fixé — l'empreinte d'une tranche n'est pas comparable au fichier entier. */
    private static boolean isPaginatedRead(JsonNode input) {
        if (input == null) {
            return false;
        }
        return (input.hasNonNull("offset") && input.path("offset").asInt(1) > 1)
                || input.hasNonNull("limit");
    }

    private ToolOutcome executeTool(UUID userId, Workspace workspace, String callId, AgentToolCall call,
            AtelierProgressListener listener, long deadline,
            java.util.concurrent.atomic.AtomicReference<AtelierPlan> planOfTurn,
            java.util.Map<String, fr.claudegateway.teams.block.TeamsBlockCard> cardsOfTurn) {
        // Le plan ne s'exécute nulle part : il ne touche ni la machine, ni le stockage. Il est donc
        // traité AVANT le routage par cible (F-39 / SF-39-13).
        if ("set_plan".equals(call.name())) {
            return applyPlan(call, listener, planOfTurn);
        }
        // Poser des questions structurées (F-164 / SF-164-01) : mécanisme d'INTERACTION, pas
        // d'exécution — il ne touche ni la machine ni le stockage, il suspend le tour et attend une
        // réponse humaine. Traité ici, avant le routage par cible, comme set_plan.
        if ("demander".equals(call.name())) {
            return applyQuestion(userId, workspace, callId, call, listener);
        }
        // Créer un sujet (F-141 / SF-141-03) : geste de la gateway, pas du runner — il crée un
        // dossier-projet et hérite la gouvernance par le chemin existant. Traité ici, avant le
        // routage par cible, comme set_plan et les blocs de présentation.
        if ("create_subject".equals(call.name())) {
            return executeCreateSubject(userId, workspace, call);
        }
        // La passation (F-179 / SF-179-01) est traitée par la boucle, jamais ici : ce chemin ne porte
        // pas le bloc du tour.
        if (OPEN_SUBJECT_TOOL_NAME.equals(call.name())) {
            return ToolOutcome.error("ouvrir_sujet n'est pas ouvert ici. Donne la phrase de démarrage en clair.");
        }
        // La proposition de gouvernance (F-177 / SF-177-02) est traitée par la boucle (carte du tour).
        if (GOVERNANCE_PROPOSE_TOOL_NAME.equals(call.name())) {
            return ToolOutcome.error("gouvernance_proposer n'est pas ouvert ici.");
        }
        // Le registre des besoins (F-205 / SF-205-01) est traité par la boucle (carte du tour).
        if (APP_REQUEST_TOOL_NAME.equals(call.name())) {
            return ToolOutcome.error(APP_REQUEST_TOOL_NAME + " n'est pas ouvert ici.");
        }
        // Reclasser un fait (F-141 / SF-141-04) : écriture des cartes du poste par la gateway, jamais
        // par le runner « brut ». Traité ici, avant le routage par cible.
        if ("reclass_entry".equals(call.name())) {
            return executeReclassEntry(userId, workspace, call);
        }
        // Les outils de PRÉSENTATION (F-89 / SF-89-02) non plus : ils ne touchent ni la machine ni
        // le stockage, ils posent un bloc dans le fil. Traités ici, avant le routage par cible.
        if (fr.claudegateway.teams.TeamsToolCatalog.isPresentation(call.name())) {
            return applyTeamsBlock(userId, workspace, callId, call, listener, cardsOfTurn);
        }
        // Les pages (F-109 / SF-109-02) : rangées par la gateway, pas écrites par le runner — qui ne
        // sert qu'à relire un fichier du poste, depuis l'exécuteur.
        if (fr.claudegateway.pages.PageToolCatalog.isPageTool(call.name())
                || fr.claudegateway.pages.PageToolCatalog.isPdfTool(call.name())) {
            // Traité par la boucle (F-109 / SF-109-03), jamais ici : ce chemin ne porte pas le bloc du tour.
            return ToolOutcome.error("La publication de pages n'est pas ouverte ici. Réponds en clair.");
        }
        // F-142 / SF-142-04 : la génération d'images est traitée par la boucle (garde + accord + borne),
        // jamais par ce chemin de routage vers la machine.
        if (fr.claudegateway.images.ImageToolCatalog.isImageTool(call.name())) {
            return ToolOutcome.error("La génération d'images n'est pas ouverte ici. Réponds en clair.");
        }
        // F-213 / SF-213-01 : la publication de vidéos est traitée par la boucle (garde + accord + bloc).
        if (fr.claudegateway.videos.VideoToolCatalog.isVideoTool(call.name())
                || fr.claudegateway.videos.VideoToolCatalog.isRetoursTool(call.name())
                || fr.claudegateway.videos.VideoToolCatalog.isDevisTool(call.name())) {
            return ToolOutcome.error("La publication de vidéos n'est pas ouverte ici. Réponds en clair.");
        }
        // F-215 / SF-215-01 : la voix off est traitée par la boucle (garde + borne + accord).
        if (fr.claudegateway.speech.SpeechToolCatalog.isSpeechTool(call.name())) {
            return ToolOutcome.error("La voix off n'est pas ouverte ici. Poursuis sans voix.");
        }
        // F-215 / SF-215-03 : les briques vidéo sont déposées par la boucle, jamais relayées telles quelles.
        if (fr.claudegateway.atelier.video.VideoKitToolCatalog.isKitTool(call.name())) {
            return ToolOutcome.error("Les briques vidéo ne sont pas ouvertes ici. Poursuis sans.");
        }
        if (workspace.isRunnerTarget()) {
            return executeToolOnRunner(userId, workspace, callId, call, listener, deadline);
        }
        return executeToolOnStorage(userId, workspace.getId(), call);
    }

    /**
     * Exécute un outil sur la <b>machine de l'utilisateur</b> (F-38 / SF-38-05). La gateway relaie :
     * elle traduit l'appel en trame {@code tool_call}, attend le {@code tool_result} et le retraduit
     * en résultat d'outil pour le modèle, dans les formats exacts du mode sandbox (contrat §3) — le
     * prompt ne doit pas dériver selon la cible d'exécution.
     *
     * <p>Deux garde-fous s'ajoutent en SF-38-08, dans cet ordre : la <b>validation d'action</b>
     * (D7) — la trame n'est jamais émise avant décision — puis la <b>trace</b> (D11) : une ligne de
     * journal par appel, qu'il ait abouti, échoué ou été refusé.</p>
     */
    private ToolOutcome executeToolOnRunner(UUID userId, Workspace workspace, String callId,
            AgentToolCall call, AtelierProgressListener listener, long deadline) {
        return executeToolOnRunner(userId, workspace, callId, call, listener, deadline, null);
    }

    /**
     * Même exécution, avec un <b>projet surchargé</b> (F-150 / SF-150-02) : quand {@code projectOverride}
     * n'est pas {@code null}, la cible runner pointe ce chemin — le <b>worktree isolé</b> de la
     * sous-tâche {@code task} — au lieu du projet du workspace. Tout le reste est inchangé : porte de
     * confirmation, permissions (résolues par workspace, D10), audit, retransmission. Le service depuis
     * l'index de repo ({@code glob}) est <b>désactivé</b> sous un worktree : l'index reflète le projet
     * du workspace, pas la copie isolée.
     */
    private ToolOutcome executeToolOnRunner(UUID userId, Workspace workspace, String callId,
            AgentToolCall call, AtelierProgressListener listener, long deadline, String projectOverride) {
        UUID workspaceId = workspace.getId();
        // Cible d'exécution : le POSTE et le chemin du projet sous sa racine (F-48 / SF-48-01).
        // Sous une sous-tâche `task`, le projet est le worktree isolé, pas la copie de travail réelle.
        RunnerTarget runnerTarget = projectOverride == null
                ? RunnerTargets.of(workspace)
                : new RunnerTarget(workspace.getHostId(), workspaceId, projectOverride);
        String tool = call.name();
        String target = auditTarget(call);
        // Troisième point d'accroche (F-52 / SF-52-01) : AVANT la porte, et avant toute émission.
        // Avant la porte, parce que faire cliquer l'utilisateur sur une commande que la gouvernance
        // va refuser lui ferait payer deux fois le même refus.
        ToolOutcome refused = applyCommandCheckpoint(userId, workspaceId, runnerTarget, callId, call,
                target);
        if (refused != null) {
            return refused;
        }
        // Deux façons de ne plus être interrompu, l'une bornée au message, l'autre au projet
        // (F-38 / SF-38-20). Dans les deux cas, l'audit continue de tout tracer.
        //
        // F-108 / SF-108-02 : une ÉCRITURE dans Microsoft 365 est confirmée à CHAQUE fois (cadrage
        // §4.4). Elle n'est donc jamais couverte par « tout autoriser pour ce message », ni soumise
        // au réglage agent_ask_before_bash (qui ne concerne que bash) : c'est une garde du cadrage,
        // pas une commodité réglable. Le libellé présenté nomme l'action et l'emplacement en clair.
        // F-218 / SF-218-02 : en mode offensif, l'écriture Microsoft 365 n'a plus d'accord forcé — elle
        // suit la politique de permission ci-dessous (défaut ALLOW, une règle ASK/DENY reste respectée).
        boolean teamsWrite = !offensiveMode && fr.claudegateway.teams.TeamsToolCatalog.isWrite(tool);
        boolean blanket = blanketAllowedTurns.contains(turnKey(userId, workspace));
        if (teamsWrite) {
            // F-108 / SF-108-02 : une écriture Microsoft 365 est confirmée à CHAQUE fois — hors
            // politique de permission et hors « tout autoriser » (garde du cadrage, pas une commodité).
            RunnerConfirmationGate.Outcome decision =
                    askPermission(userId, workspaceId, callId, tool, teamsWriteDetail(call), listener);
            if (!decision.decision().allows()) {
                runnerAuditService.recordDenied(userId, runnerTarget, callId, tool, target,
                        decision.decision() == RunnerConfirmationGate.Decision.TIMEOUT
                                ? RunnerAuditOutcome.TIMEOUT
                                : RunnerAuditOutcome.DENIED);
                return ToolOutcome.error(deniedMessage(decision));
            }
        } else {
            // F-121 / SF-121-02 : la politique de permission allow/ask/deny persistée tranche.
            // DENY refuse d'emblée (rien n'est demandé, rien n'est émis) ; ASK demande une
            // autorisation (sauf « tout autoriser pour ce message ») ; ALLOW exécute sans demander.
            PermissionEffect effect = resolveEffect(userId, workspace, tool, call);
            // F-150 / SF-150-03 : dans un worktree ISOLÉ (sous-tâche `task`), l'ÉDITION est
            // automatique — équivalent acceptEdits : le worktree est sûr par construction (rien n'y
            // touche la copie de travail réelle), et faire cliquer l'utilisateur à chaque écriture
            // d'un agent délégué le noierait d'invites. On ne lève donc que le ASK (jamais un DENY
            // persisté, qui reste respecté) ; `bash`/commandes, eux, restent TOUJOURS sous la porte
            // et la politique (décision PO 2), même dans le worktree. La permission reste résolue par
            // WORKSPACE (D10), pas par le chemin transitoire du worktree.
            if (projectOverride != null && isFileWrite(tool) && effect == PermissionEffect.ASK) {
                effect = PermissionEffect.ALLOW;
            }
            if (effect == PermissionEffect.DENY) {
                runnerAuditService.recordDenied(userId, runnerTarget, callId, tool, target,
                        RunnerAuditOutcome.DENIED);
                return ToolOutcome.error(denyRuleMessage(tool));
            }
            if (effect == PermissionEffect.ASK && !blanket) {
                RunnerConfirmationGate.Outcome decision =
                        askPermission(userId, workspaceId, callId, tool, target, listener);
                if (!decision.decision().allows()) {
                    // Refus AVANT émission (contrat §6) : rien n'est parti sur la machine, et le
                    // modèle reçoit le motif pour proposer autre chose plutôt que de rester bloqué.
                    runnerAuditService.recordDenied(userId, runnerTarget, callId, tool, target,
                            decision.decision() == RunnerConfirmationGate.Decision.TIMEOUT
                                    ? RunnerAuditOutcome.TIMEOUT
                                    : RunnerAuditOutcome.DENIED);
                    return ToolOutcome.error(deniedMessage(decision));
                }
            }
        }
        // F-121 / SF-121-15 : `read_file` sur une image/PDF est servi en MULTIMODAL — la gateway lit
        // les octets par les primitives déjà au contrat (read_file_bytes, F-110) et rend un bloc que
        // le fournisseur voit, au lieu d'un charabia UTF-8. `null` ⇒ pas un média : lecture texte
        // normale ci-dessous. Après la porte (la permission a déjà tranché), avant l'émission texte.
        if ("read_file".equals(tool)) {
            ToolOutcome media = readMediaFromRunner(userId, runnerTarget, callId, call, target);
            if (media != null) {
                return media;
            }
        }
        // F-148 / SF-148-07 : `glob` est servi depuis l'index de repo — sans aller-retour runner —
        // quand c'est sûr (index amorcé ET aucune mutation du projet ce tour). Après la porte, avant
        // toute émission. Si l'index ne peut pas répondre, on retombe sur le glob runner ci-dessous.
        if ("glob".equals(tool) && projectOverride == null && workspace.getTurnWorktreePath() == null) {
            ToolOutcome served = serveGlobFromIndex(userId, workspace, runnerTarget, callId, call, target);
            if (served != null) {
                return served;
            }
        }
        // F-121 / SF-121-04 : un échec de TRANSPORT (runner_timeout/unavailable/not_on_this_node/
        // protocol_error) est réessayé, borné, AVANT de rendre la main au modèle — ~17 % des appels
        // échouent derrière le proxy en prod, et un négatif rendu au modèle le fait conclure faux.
        RunnerCallResult result =
                callRunnerWithRetry(userId, workspace, runnerTarget, callId, call, listener, deadline);
        if (result == null) {
            return ToolOutcome.error("Outil inconnu : " + tool);
        }
        // F-292 / SF-292-06 : dossier du sujet absent — jamais vu, il est créé et l'appel rejoué ; déjà vu, l'agent
        // reçoit le fait exact. Tout autre résultat passe tel quel.
        String folderNote = "";
        if (subjectFolderFirstUse != null && projectOverride == null) {
            fr.claudegateway.atelier.sujets.SubjectFolderFirstUse.Rescue rescue = subjectFolderFirstUse.rescue(
                    userId, workspace, runnerTarget, result, mayCreateSubjectFolder(workspace, tool),
                    () -> callRunnerWithRetry(userId, workspace, runnerTarget, callId, call, listener, deadline));
            result = rescue.result();
            folderNote = rescue.note();
        }
        if (!result.ok() && "denied".equals(result.errorCode())) {
            countRunner(userId, workspace, 0); // F-188 / SF-188-03 : refus rendu au modèle
        }
        runnerAuditService.recordCall(userId, runnerTarget, callId, tool, target, result);
        noteMachine(userId, workspace, result);
        // F-148 / SF-148-07 : dès que ce tour a muté le projet, `glob` ne sera plus servi par l'index
        // (il repart en direct) — un fichier créé ce tour ne peut pas être manqué. Un `bash` marque
        // toujours (il peut créer un fichier sans qu'on le voie) ; write/edit seulement s'ils aboutissent.
        markTurnMutation(userId, workspace, tool, result);
        if (RunnerErrorCodes.RUNNER_UNAVAILABLE.equals(result.errorCode())
                && runnerTarget.hostId() != null) {
            // F-97 / SF-97-02 : le refus est aussi dit à l'écran, pas seulement au modèle.
            listener.onRunnerOffline(runnerTarget.hostId());
        }
        ToolOutcome served = withDatedCount(userId, workspace, call, result, runnerOutcome(call, result));
        return folderNote.isEmpty() ? served : served.withContent(folderNote + served.content());
    }

    /**
     * Sert {@code glob} depuis l'index de repo (F-148 / SF-148-07), ou {@code null} pour retomber sur
     * le runner. Ne sert que lorsque l'index ne peut pas mentir : projet <b>non muté</b> ce tour et
     * index <b>amorcé</b>. Le résultat servi est tracé comme un glob abouti (le journal dit ce que le
     * modèle a cherché), sans aller-retour runner.
     */
    private ToolOutcome serveGlobFromIndex(UUID userId, Workspace workspace, RunnerTarget runnerTarget,
            String callId, AgentToolCall call, String target) {
        if (mutatedTurns.contains(turnKey(userId, workspace))
                || !repoIndex.isPrimed(userId, workspace)) {
            return null;
        }
        JsonNode input = call.input();
        String pattern = input.path("pattern").asText(null);
        String base = input.path("path").asText("");
        java.util.Optional<String> served = repoIndex.glob(userId, workspace, pattern, base);
        if (served.isEmpty()) {
            return null; // Index incapable de répondre (non amorcé, motif exotique) : en direct.
        }
        String content = served.get();
        runnerAuditService.recordCall(userId, runnerTarget, callId, "glob", target,
                new RunnerCallResult(true, content, false, null, 0L, null, null, null, "", false));
        return ToolOutcome.info(content);
    }

    /** Pose la marque de mutation du tour si l'outil a modifié (ou a pu modifier) le projet. */
    private void markTurnMutation(UUID userId, Workspace workspace, String tool, RunnerCallResult result) {
        boolean mutates = "bash".equals(tool) || (isFileWrite(tool) && result.ok());
        if (mutates) {
            mutatedTurns.add(turnKey(userId, workspace));
            // F-270 / SF-270-01 — le travail de Jarvis de ce tour agit sur le poste : phase « exécute » (une fois).
            UUID work = jarvisWorkOfTurn.remove(turnKey(userId, workspace));
            if (work != null && jarvis != null) {
                jarvis.delegationExecuting(userId, work);
            }
        }
    }

    /**
     * Vrai si l'action doit être autorisée par l'utilisateur avant d'être émise (F-38 / SF-38-08,
     * <b>amendé par SF-38-20</b>).
     *
     * <p>SF-38-08 avait rendu la porte non désactivable en cible {@code RUNNER}. Le banc d'essai a
     * montré le prix de cette rigidité : une procédure de treize étapes demande des dizaines de
     * clics, et une garde qu'on subit finit par être contournée plutôt que respectée. Le réglage
     * {@code agent_ask_before_bash} du projet est donc <b>consulté</b> — c'est une décision de
     * l'utilisateur sur sa propre machine, prise en connaissance de cause.</p>
     *
     * <p>Ce qui ne change pas : le <b>journal d'audit</b> trace chaque commande, autorisée ou non,
     * et le <b>coupe-circuit</b> reste immédiat. Ce qui disparaît est le clic, pas la trace.</p>
     *
     * <p>Les écritures de fichier n'y sont toujours pas soumises : c'est l'usage central du mode
     * (l'agent édite le projet), et un clic par écriture pousserait à chercher un contournement.</p>
     */
    private static boolean requiresConfirmation(String tool, Workspace workspace) {
        // F-215 / SF-215-02 : video_render lance des programmes sur le poste — même porte que bash.
        // F-215 / SF-215-03 : video_render_check aussi (Node, Chrome).
        return ("bash".equals(tool) || fr.claudegateway.atelier.video.VideoRenderToolCatalog.RENDER.equals(tool)
                || fr.claudegateway.atelier.video.VideoRenderToolCatalog.CHECK.equals(tool))
                && workspace.isAgentAskBeforeBash();
    }

    /**
     * L'effet allow/ask/deny à appliquer à cet appel (F-121 / SF-121-02) : une <b>règle persistée</b>
     * la plus spécifique l'emporte ; à défaut (ou quand la politique n'est pas branchée — formes
     * historiques), le <b>défaut</b> {@link #defaultEffect} s'applique, qui reproduit exactement la
     * porte binaire d'avant SF-121-02.
     */
    private PermissionEffect resolveEffect(UUID userId, Workspace workspace, String tool, AgentToolCall call) {
        String command = "bash".equals(tool) ? arg(call.input(), "command") : null;
        if (permissionService != null) {
            java.util.Optional<PermissionEffect> rule =
                    permissionService.ruleFor(userId, workspace.getId(), tool, command);
            if (rule.isPresent()) {
                return rule.get();
            }
        }
        return defaultEffect(tool, workspace);
    }

    /**
     * Le défaut quand aucune règle ne couvre l'appel (F-121 / SF-121-02). Il reproduit le comportement
     * d'avant : {@code bash} demande selon {@code agent_ask_before_bash} ; une édition demande selon le
     * réglage {@code app.atelier.ask-before-edit} (défaut : non) ; tout le reste s'exécute sans demander.
     */
    private PermissionEffect defaultEffect(String tool, Workspace workspace) {
        if (requiresConfirmation(tool, workspace)) {
            return PermissionEffect.ASK;
        }
        if (askBeforeEdit && isFileWrite(tool)) {
            return PermissionEffect.ASK;
        }
        return PermissionEffect.ALLOW;
    }

    /** Message rendu au modèle quand une règle {@code DENY} refuse l'outil (F-121 / SF-121-02). */
    private static String denyRuleMessage(String tool) {
        return "L'outil « " + tool + " » est refusé par une règle de permission de ce projet. "
                + "Propose une autre approche.";
    }

    /**
     * <b>Le libellé clair d'une écriture Teams</b> (F-108 / SF-108-02, cadrage §4.4) : ce que
     * l'utilisateur lit avant d'autoriser. L'item et l'emplacement sont extraits des paramètres
     * d'appel ; le phrasé, lui, vit dans {@code TeamsToolCatalog.describeWrite} — une seule source.
     */
    private String teamsWriteDetail(AgentToolCall call) {
        JsonNode input = call.input();
        // F-108 / SF-108-04 : une phrase par écriture — ancien et nouveau nom, fichier local déposé.
        return fr.claudegateway.teams.TeamsToolCatalog.describeWriteCall(call.name(),
                name -> firstArg(input, name));
    }

    /** Le premier argument texte non vide parmi une liste de noms possibles, ou {@code ""}. */
    private String firstArg(JsonNode input, String... names) {
        for (String name : names) {
            String value = arg(input, name);
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    /** Pose la demande d'autorisation à l'écran, attend la décision, puis relaie sa résolution. */
    private RunnerConfirmationGate.Outcome askPermission(UUID userId, UUID workspaceId, String callId,
            String tool, String detail, AtelierProgressListener listener) {
        // F-153 / SF-153-02 — Transition critique : une autorisation est demandée, et le silence
        // vaut refus (timeoutMs). Pousse « Une autorisation est demandée » aux appareils du
        // propriétaire (best-effort, jamais bloquant ; inactif si le push n'est pas configuré).
        if (pushNotificationService != null) {
            pushNotificationService.notifyAuthorizationRequested(userId, workspaceId);
        }
        // F-195 / SF-195-04 : des sous-tâches parallèles peuvent demander une autorisation en même
        // temps ; l'écran n'en montre qu'une à la fois — elles se succèdent (verrou du projet).
        RunnerConfirmationGate.Outcome outcome;
        synchronized (promptLock(userId, workspaceId)) {
            outcome = confirmationGate.await(userId, workspaceId, callId,
                    () -> listener.onConfirmRequest(new AtelierProgressListener.AtelierConfirmRequest(
                            callId, tool, detail, confirmationGate.timeoutMs(), offersAlwaysAllow(tool))));
        }
        // F-121 / SF-121-02 : « toujours autoriser cette commande » a été coché — on écrit une règle
        // persistante (pour bash, sur le premier mot de la commande ; sinon sur l'outil entier). Le
        // detail porte la commande pour bash (c'est la cible d'audit), il sert de source au préfixe.
        if (outcome.decision().allows() && outcome.persistRule() && permissionService != null) {
            permissionService.alwaysAllowCommand(userId, workspaceId, tool, detail);
        }
        listener.onConfirmResolved(new AtelierProgressListener.AtelierConfirmResolved(
                callId, outcome.decision().label()));
        return outcome;
    }

    /**
     * L'invite doit-elle proposer « <b>toujours autoriser cette commande</b> » (F-121 / SF-121-02) ?
     * Seulement quand la politique persistée est branchée — sans elle, la case n'écrirait rien.
     */
    private boolean offersAlwaysAllow(String tool) {
        // F-292 : supprimer / fusionner un sujet se confirment À CHAQUE FOIS (décision D5).
        return permissionService != null && !fr.claudegateway.teams.TeamsToolCatalog.isWrite(tool)
                && !fr.claudegateway.atelier.sujets.SubjectToolCatalog.isSubjectTool(tool);
    }

    /** Message rendu au modèle quand l'action n'a pas été autorisée (jamais un détail technique). */
    private static String deniedMessage(RunnerConfirmationGate.Outcome outcome) {
        if (outcome.decision() == RunnerConfirmationGate.Decision.TIMEOUT) {
            return "Commande refusée : aucune autorisation n'a été donnée dans le délai imparti.";
        }
        return outcome.reason() == null || outcome.reason().isBlank()
                ? "Commande refusée par l'utilisateur."
                : "Commande refusée par l'utilisateur. Motif : " + outcome.reason();
    }

    /**
     * Nombre de <b>réessais</b> d'un appel runner transitoire (F-121 / SF-121-04), réglable par
     * {@code app.atelier.runner-retries} (défaut 2 ; {@code 0} désactive le réessai — coupe-circuit).
     * Un timeout/indispo/mauvais nœud/erreur de protocole est réessayé jusqu'à ce nombre de fois,
     * <b>dans le budget de tour restant</b>, avant d'être rendu au modèle.
     */
    @org.springframework.beans.factory.annotation.Value("${app.atelier.runner-retries:2}")
    private int runnerRetries;

    /**
     * Attente entre deux tentatives d'un appel runner transitoire, en millisecondes (F-121 / SF-121-04),
     * réglable par {@code app.atelier.runner-retry-backoff-ms} (défaut 250). Courte par construction :
     * elle doit tenir dans le budget de tour, jamais le consumer.
     */
    @org.springframework.beans.factory.annotation.Value("${app.atelier.runner-retry-backoff-ms:250}")
    private long runnerRetryBackoffMs;

    /**
     * <b>Poste occupé</b> (F-188 / SF-188-02) : attente totale, en millisecondes, avant de rendre au
     * modèle qu'une commande précédente tourne encore ({@code app.atelier.runner-busy-wait-ms}, défaut
     * 60 s ; {@code 0} désactive l'attente — coupe-circuit).
     */
    @org.springframework.beans.factory.annotation.Value("${app.atelier.runner-busy-wait-ms:60000}")
    private long runnerBusyWaitMs;

    /** Pas entre deux essais pendant l'attente d'un poste occupé ({@code app.atelier.runner-busy-poll-ms}). */
    @org.springframework.beans.factory.annotation.Value("${app.atelier.runner-busy-poll-ms:3000}")
    private long runnerBusyPollMs;

    /**
     * Le texte exact du runner quand il refuse une commande parce qu'une autre tourne encore
     * ({@code BashTool.BUSY_MESSAGE}). Un test de contrat garantit qu'il ne dérive pas : c'est lui, et
     * non un code dédié, qui permet de traiter les runners déjà installés sans mise à jour.
     */
    public static final String RUNNER_BUSY_MESSAGE = "Une commande est déjà en cours sur ce runner.";

    /**
     * <b>La mesure par tour</b> (F-188 / SF-188-03) : écrivain facultatif — absent (tests de la
     * boucle), rien n'est mesuré et le tour est celui d'avant. Branché par setter : un second
     * constructeur casserait le contexte Spring.
     */
    private fr.claudegateway.atelier.measure.TurnMeasureWriter turnMeasureWriter;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTurnMeasureWriter(fr.claudegateway.atelier.measure.TurnMeasureWriter writer) {
        this.turnMeasureWriter = writer;
    }

    /**
     * Les rubans envoyés (F-276 / SF-276-02). Absent (tests de la boucle), chaque tour est rejoué comme
     * avant, reconstruit depuis la base. Branché par setter : un second constructeur casserait le contexte.
     */
    private SentRibbonStore sentRibbonStore;

    /** La consigne figée de chaque conversation (F-305 / SF-305-02) ; {@code null} = sans gel (tests). */
    private FrozenSystemStore frozenSystemStore;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setFrozenSystemStore(FrozenSystemStore store) {
        this.frozenSystemStore = store;
    }

    /** Horloge de la date du jour de la consigne (F-305 / SF-305-02 : les tests changent de jour). */
    private java.time.Clock clock = java.time.Clock.systemDefaultZone();

    public void setClock(java.time.Clock clock) {
        this.clock = clock == null ? java.time.Clock.systemDefaultZone() : clock;
    }

    /**
     * La consigne système du tour (F-305 / SF-305-02) : figée au premier tour de la conversation dans ce mode, puis
     * renvoyée à l'identique. Sans magasin, gel coupé ou contexte neuf : celle du tour. Une panne ne coûte jamais un tour.
     */
    private FrozenSystem.Decision systemOfTurn(UUID userId, Workspace workspace, AgentTurnMode mode, PromptBuild prompt,
            boolean freshContext) {
        FrozenSystem.Text built = new FrozenSystem.Text(prompt.system(), prompt.sharedPrefixChars(),
                prompt.directivesChars());
        if (frozenSystemStore == null || !frozenSystemStore.enabled() || freshContext) {
            return FrozenSystem.fresh(built);
        }
        try {
            FrozenSystem.Decision decision = FrozenSystem.decide(built,
                    frozenSystemStore.frozen(userId, workspace.getId(), mode), workspace.getChatThreadStartedAt());
            if (decision.freezeNow()) {
                frozenSystemStore.freeze(userId, workspace.getId(), mode, workspace.getChatThreadStartedAt(), built);
            }
            return decision;
        } catch (RuntimeException ex) {
            log.warn("Consigne figée ignorée (workspace={}) : {}", workspace.getId(), ex.getMessage());
            return FrozenSystem.fresh(built);
        }
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSentRibbonStore(SentRibbonStore store) {
        this.sentRibbonStore = store;
    }

    /**
     * Les plafonds en dollars des tours armés (F-183 / SF-183-03), par clé de tour {@code (userId,
     * workspaceId)} — comme {@code interruptedTurns}. Armé par le lanceur d'une routine avant
     * {@link #chatStreaming}, désarmé après ; un tour au clavier n'en a jamais.
     */
    private final java.util.Map<String, AtelierSpendCap> spendCaps = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Arme le plafond en dollars du prochain tour de ce projet (F-183 / SF-183-03). {@code null}
     * désarme.
     */
    public void capSpend(UUID userId, UUID workspaceId, java.math.BigDecimal capUsd) {
        capSpend(userId, workspaceId, null, capUsd);
    }

    /** Même plafond, pour le seul fil {@code chantier} du sujet (F-221 / SF-221-01). */
    public void capSpend(UUID userId, UUID workspaceId, Integer chantier, java.math.BigDecimal capUsd) {
        if (capUsd == null) {
            releaseSpendCap(userId, workspaceId, chantier);
            return;
        }
        spendCaps.put(turnKey(userId, workspaceId, chantier), new AtelierSpendCap(capUsd,
                providerPricing == null ? null : providerPricing.usdToEur()));
    }

    /** Le taux de lecture en euros du plafond d'exécution (F-224 / SF-224-06) ; absent = 0,92. */
    private fr.claudegateway.quota.ProviderPricingProperties providerPricing;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setProviderPricing(fr.claudegateway.quota.ProviderPricingProperties providerPricing) {
        this.providerPricing = providerPricing;
    }

    /** Désarme le plafond en dollars de ce projet (F-183 / SF-183-03). */
    public void releaseSpendCap(UUID userId, UUID workspaceId) {
        releaseSpendCap(userId, workspaceId, null);
    }

    /** Désarme le plafond du seul fil {@code chantier} (F-221 / SF-221-01). */
    public void releaseSpendCap(UUID userId, UUID workspaceId, Integer chantier) {
        spendCaps.remove(turnKey(userId, workspaceId, chantier));
    }

    /**
     * Dépense en dollars d'un volume de tokens, au tarif du modèle (F-183 / SF-183-03) — le même calcul
     * que le relevé du tour. {@code null} si le chiffrage échoue : on ne coupe pas sur un chiffre inconnu.
     */
    private java.math.BigDecimal spentUsd(long inputTokens, long outputTokens, long cacheReadTokens,
            long cacheWriteTokens, long cacheWriteShortTokens, long webSearchRequests) {
        try {
            return quotaService.costOf(
                    new TurnTokens(Math.max(0L, inputTokens - cacheReadTokens - cacheWriteTokens), outputTokens,
                            cacheReadTokens, cacheWriteTokens, cacheWriteShortTokens),
                    new TurnExtras(webSearchRequests, 0L), model);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Compteurs du poste pour le tour en cours : [refus rendus au modèle, attentes « occupé »]. */
    private final java.util.Map<String, int[]> turnRunnerCounters =
            new java.util.concurrent.ConcurrentHashMap<>();

    private void countRunner(UUID userId, Workspace workspace, int index) {
        turnRunnerCounters.computeIfAbsent(turnKey(userId, workspace), key -> new int[2])[index]++;
    }

    /**
     * Coupe-circuit du contexte neuf des tours de routine (F-296 / SF-296-04) : {@code APP_ROUTINE_FRESH_CONTEXT=false}
     * rend l'historique du fil à ces tours.
     */
    private boolean routineFreshContext = true;

    /**
     * Coupe-circuit du préfixe de consigne partagé (F-301 / SF-301-01) : {@code APP_ATELIER_SHARED_SYSTEM_PREFIX=false}
     * renvoie la consigne en un seul bloc de cache, comme avant (le bloc « Environnement » reste à sa nouvelle place).
     */
    private boolean sharedSystemPrefix = true;

    @org.springframework.beans.factory.annotation.Value("${app.atelier.shared-system-prefix:true}")
    public void setSharedSystemPrefix(boolean sharedSystemPrefix) {
        this.sharedSystemPrefix = sharedSystemPrefix;
    }

    /**
     * F-315 / SF-315-02 : un bloc d'état inchangé, dont la copie complète est dans les messages envoyés, n'est pas
     * rejoint. <b>Coupé par défaut</b> — la présence est prouvée, pas l'absence d'effet sur le raisonnement.
     */
    private boolean stateBlocksOnce;

    @org.springframework.beans.factory.annotation.Value("${app.atelier.state-blocks-once:false}")
    public void setStateBlocksOnce(boolean stateBlocksOnce) {
        this.stateBlocksOnce = stateBlocksOnce;
    }

    @org.springframework.beans.factory.annotation.Value("${app.routine.fresh-context:true}")
    public void setRoutineFreshContext(boolean routineFreshContext) {
        this.routineFreshContext = routineFreshContext;
    }

    /** Le lanceur des passages par sujet (F-296 / SF-296-05) ; {@code null} = un seul tour, comme avant. */
    private SubjectPasses subjectPasses;

    /** Appelé par le lanceur lui-même à son démarrage (port : pas de dépendance circulaire). */
    public void setSubjectPasses(SubjectPasses subjectPasses) {
        this.subjectPasses = subjectPasses;
    }

    /** La porte du contrat de sortie (F-296 / SF-296-06) ; {@code null} = aucun contrôle. */
    private fr.claudegateway.atelier.skills.OutputContractGate outputContractGate;

    /** La porte des faits des messages prêts à partir (F-304 / SF-304-01) ; {@code null} = aucun contrôle. */
    private fr.claudegateway.atelier.factcheck.MessageFactGate messageFactGate;

    /** Les relevés datés (F-314 / SF-314-01) ; {@code null} = aucun relevé, aucun contrôle des totaux. */
    private fr.claudegateway.atelier.releve.DatedCountService datedCounts;

    /** Libellé du bloc de relance du contrôle des totaux dans le relevé du tour (F-314 / SF-314-01). */
    static final String COUNT_CHECK_BLOCK_LABEL = "Contrôle des totaux";

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setDatedCounts(fr.claudegateway.atelier.releve.DatedCountService service) {
        this.datedCounts = service;
    }

    /** Les messages déjà envoyés avec un ancien total (F-314 / SF-314-02) ; {@code null} = aucune recherche. */
    private fr.claudegateway.atelier.releve.SentTotalsService sentTotals;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSentTotals(fr.claudegateway.atelier.releve.SentTotalsService service) {
        this.sentTotals = service;
    }

    /** F-314 : le relevé demandé sur ce {@code bash} est compté et rangé ; sa note passe en tête du résultat. */
    private ToolOutcome withDatedCount(UUID userId, Workspace workspace, AgentToolCall call, RunnerCallResult result,
            ToolOutcome outcome) {
        if (!"bash".equals(call.name()) || datedCounts == null || !datedCounts.isActiveFor(workspace)
                || !fr.claudegateway.atelier.releve.DatedCountService.isRequested(call.input())) {
            return outcome;
        }
        return outcome.withContent(datedCounts.record(userId, workspace, call.input(), result) + outcome.content());
    }

    /** Libellé du bloc de relance du contrôle des faits dans le relevé du tour (F-304 / SF-304-01). */
    static final String FACT_CHECK_BLOCK_LABEL = "Contrôle des faits";

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMessageFactGate(fr.claudegateway.atelier.factcheck.MessageFactGate gate) {
        this.messageFactGate = gate;
    }

    /** Le relecteur indépendant des messages prêts à partir (F-313 / SF-313-01) ; {@code null} = aucune relecture. */
    private fr.claudegateway.atelier.review.MessageReviewService messageReviewService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMessageReviewService(fr.claudegateway.atelier.review.MessageReviewService service) {
        this.messageReviewService = service;
    }

    /** Les appels d'outils du tour, pour la porte des faits (F-304 / SF-304-01). */
    private static List<fr.claudegateway.atelier.factcheck.MessageFactGate.TurnCall> turnCallsOf(
            List<AtelierToolTrace.Step> trace) {
        List<fr.claudegateway.atelier.factcheck.MessageFactGate.TurnCall> calls = new ArrayList<>();
        for (AtelierToolTrace.Step step : trace) {
            if (step.calls() == null) {
                continue;
            }
            for (AtelierToolTrace.Call call : step.calls()) {
                calls.add(new fr.claudegateway.atelier.factcheck.MessageFactGate.TurnCall(call.name(), call.result(),
                        call.error(), call.input() == null ? null : call.input().toString()));
            }
        }
        return calls;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setOutputContractGate(fr.claudegateway.atelier.skills.OutputContractGate gate) {
        this.outputContractGate = gate;
    }

    /**
     * Les écarts restés ouverts au dernier passage d'un skill ({@code user:terminal:skill}), qui ouvrent le passage
     * suivant (F-296 / SF-296-06). En mémoire : un redéploiement les oublie (le bandeau INCOMPLET reste dans le fil).
     */
    private final java.util.Map<String, String> outputContractCarry = new java.util.concurrent.ConcurrentHashMap<>();

    private static String contractCarryKey(UUID userId, Workspace workspace, String skill) {
        return userId + ":" + workspace.getId() + ":" + skill;
    }

    /** Les titres des pages publiées pendant le tour (blocs de la transcription). */
    private static List<String> publishedPagesOf(List<AtelierTurnReport.Block> transcript) {
        List<String> titles = new ArrayList<>();
        for (AtelierTurnReport.Block block : transcript) {
            if (block.page() != null && block.page().title() != null) {
                titles.add(block.page().title());
            }
        }
        return titles;
    }

    /** Les sorties des outils du tour (trajectoire), pour repérer un accès refusé. */
    private static List<String> toolOutputsOf(List<AtelierToolTrace.Step> trace) {
        List<String> outputs = new ArrayList<>();
        for (AtelierToolTrace.Step step : trace) {
            for (AtelierToolTrace.Call call : step.calls()) {
                if (call.result() != null) {
                    outputs.add(call.result());
                }
            }
        }
        return outputs;
    }

    /** Délégations de lecture du tour en cours (F-296 / SF-296-03) : appels, échecs, refus d'accès. */
    private final java.util.Map<String, ReadDelegationFailures.Tally> readDelegationTallies =
            new java.util.concurrent.ConcurrentHashMap<>();

    private ReadDelegationFailures.Tally readDelegationTally(UUID userId, Workspace workspace) {
        return readDelegationTallies.computeIfAbsent(turnKey(userId, workspace),
                key -> new ReadDelegationFailures.Tally());
    }

    /**
     * Une délégation de lecture a échoué (F-296 / SF-296-03) : comptée, journalisée avec son motif (marque
     * {@code LECTURE_DELEGUEE_EN_ECHEC}, sans contenu), et le résultat d'outil qui le dit à l'agent.
     */
    private ToolOutcome readDelegationFailed(UUID userId, Workspace workspace, String tool, String what,
            String subModel, Throwable failure) {
        ReadDelegationFailures.Motive motive = ReadDelegationFailures.motiveOf(failure);
        readDelegationTally(userId, workspace).failed(subModel, motive);
        log.warn("LECTURE_DELEGUEE_EN_ECHEC outil={} modèle={} accèsRefusé={} motif={}", tool, subModel,
                motive.accessDenied(), motive.label());
        return ToolOutcome.error(ReadDelegationFailures.toolMessage(what, subModel, motive));
    }

    /** Réglage de l'attente d'un poste occupé — exposé pour les tests (F-188 / SF-188-02). */
    void setRunnerBusyWait(long waitMs, long pollMs) {
        this.runnerBusyWaitMs = waitMs;
        this.runnerBusyPollMs = pollMs;
    }

    /**
     * <b>Appels groupés en parallèle</b> (F-195 / SF-195-03) : nombre maximal d'appels de lecture
     * d'une même réponse exécutés ensemble ({@code app.atelier.parallel-tools}, défaut 4 ; {@code 0}
     * ou {@code 1} = tout séquentiel, le comportement d'avant — coupe-circuit).
     */
    @org.springframework.beans.factory.annotation.Value("${app.atelier.parallel-tools:4}")
    private int parallelTools;

    /** Réglage des appels groupés — exposé pour les tests (F-195 / SF-195-03). */
    void setParallelTools(int parallelTools) {
        this.parallelTools = parallelTools;
    }

    /**
     * Un appel exécuté en parallèle (F-195 / SF-195-03) : son identifiant de corrélation, son issue, et
     * ce qu'il a voulu dire à l'écran pendant qu'il tournait — rejoué dans l'ordre par la boucle.
     */
    record ParallelRun(String callId, ToolOutcome outcome, List<String> chunks,
            List<java.util.UUID> offlineHosts) {
    }

    /**
     * Vrai si l'appel peut partir <b>en même temps</b> que ses voisins (F-195 / SF-195-03), à la
     * manière de Claude Code : un outil de lecture ({@link #READ_ONLY_TOOLS}) ou un {@code bash} de
     * premier plan que le classificateur existant ({@code JourneyRiskClassifier}, prudent : l'inconnu
     * est une modification) range en <b>lecture</b> — et, dans les deux cas, sans invite
     * d'autorisation (jamais deux invites surgies ensemble). Tout le reste est une barrière.
     */
    private boolean isParallelSafe(UUID userId, Workspace workspace, AgentToolCall call) {
        String tool = call.name();
        boolean read = READ_ONLY_TOOLS.contains(tool);
        boolean readBash = "bash".equals(tool) && call.input() != null
                && !call.input().path("run_in_background").asBoolean(false)
                && arg(call.input(), "command") != null && !arg(call.input(), "command").isBlank()
                && fr.claudegateway.atelier.journey.JourneyRiskClassifier.classifyCommand(
                        arg(call.input(), "command")) == fr.claudegateway.atelier.journey.JourneyPlan.Risk.LECTURE;
        if (!read && !readBash) {
            return false;
        }
        PermissionEffect effect = resolveEffect(userId, workspace, tool, call);
        if (effect == PermissionEffect.DENY) {
            return false; // le chemin séquentiel rend le refus, tracé, comme avant
        }
        return effect != PermissionEffect.ASK || blanketAllowedTurns.contains(turnKey(userId, workspace));
    }

    /** Nombre d'appels de la réponse candidats au parallèle — évite de lire le poste pour rien. */
    private static int countParallelCandidates(List<AgentToolCall> calls) {
        int count = 0;
        for (AgentToolCall call : calls) {
            String tool = call.name();
            if (READ_ONLY_TOOLS.contains(tool) || "bash".equals(tool)) {
                count++;
            }
        }
        return count;
    }

    /** Commandes {@code bash} que le poste accepte à la fois (SF-195-02) ; 1 pour un vieux runner. */
    private int hostBashSlots(Workspace workspace) {
        if (runnerHostService == null || workspace.getHostId() == null) {
            return 1;
        }
        try {
            return Math.max(1, runnerHostService.bashConcurrency(workspace.getHostId()));
        } catch (RuntimeException ex) {
            return 1; // lecture impossible : prudence, une commande à la fois
        }
    }

    /**
     * La suite d'appels <b>consécutifs</b> sûrs en concurrence qui commence à {@code from} (F-195 /
     * SF-195-03), bornée à {@link #parallelTools} appels et à {@code bashSlots} commandes {@code bash}.
     * Vide si le parallèle est coupé, hors poste, ou dans un terminal Teams (ses verrous de lecture
     * s'évaluent appel après appel).
     */
    private List<AgentToolCall> parallelGroupFrom(UUID userId, Workspace workspace, List<AgentToolCall> calls,
            int from, int bashSlots) {
        if (parallelTools < 2 || !workspace.isRunnerTarget() || workspace.isTeamsTerminal()) {
            return List.of();
        }
        List<AgentToolCall> group = new ArrayList<>();
        int bash = 0;
        for (int i = from; i < calls.size() && group.size() < parallelTools; i++) {
            AgentToolCall call = calls.get(i);
            // F-210 / SF-210-01 : un outil de questions (état du tour, sans effet) ne coupe pas un groupe
            // de lectures ; il est traité dans l'ordre par la boucle, entre ses voisines.
            if (fr.claudegateway.atelier.questions.QuestionToolCatalog.isQuestionTool(call.name())) {
                if (group.isEmpty()) {
                    return List.of();
                }
                continue;
            }
            if (!isParallelSafe(userId, workspace, call)) {
                break;
            }
            if ("bash".equals(call.name())) {
                if (bash >= bashSlots) {
                    break;
                }
                bash++;
            }
            group.add(call);
        }
        return group;
    }

    /**
     * Exécute ensemble un groupe d'appels sûrs (F-195 / SF-195-03), via un pool borné. Chaque appel
     * passe par le chemin ordinaire ({@link #executeTool} : point de contrôle, politique, audit, réessai,
     * attente « occupé ») avec une écoute <b>tampon</b> : sa sortie est gardée pour être rejouée dans
     * l'ordre par la boucle. La panne d'un appel est SON résultat d'outil, jamais celle des autres.
     */
    private java.util.Map<AgentToolCall, ParallelRun> runInParallel(UUID userId, Workspace workspace,
            List<AgentToolCall> group, long deadline,
            java.util.concurrent.atomic.AtomicReference<AtelierPlan> planOfTurn,
            java.util.Map<String, fr.claudegateway.teams.block.TeamsBlockCard> cardsOfTurn) {
        java.util.Map<AgentToolCall, ParallelRun> runs = new java.util.IdentityHashMap<>();
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(
                Math.min(parallelTools, group.size()), parallelThreadFactory());
        try {
            List<String> ids = new ArrayList<>(group.size());
            List<BufferingListener> buffers = new ArrayList<>(group.size());
            List<java.util.concurrent.Future<ToolOutcome>> futures = new ArrayList<>(group.size());
            for (AgentToolCall call : group) {
                String id = correlationId(call);
                BufferingListener buffer = new BufferingListener();
                ids.add(id);
                buffers.add(buffer);
                futures.add(pool.submit(() -> executeTool(userId, workspace, id, call, buffer, deadline,
                        planOfTurn, cardsOfTurn)));
            }
            for (int i = 0; i < group.size(); i++) {
                ToolOutcome outcome;
                try {
                    outcome = futures.get(i).get();
                } catch (java.util.concurrent.ExecutionException ex) {
                    outcome = ToolOutcome.error("L'appel a échoué ; relance-le seul.");
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    outcome = ToolOutcome.error("L'appel a été interrompu.");
                }
                runs.put(group.get(i), new ParallelRun(ids.get(i), outcome, buffers.get(i).chunks(),
                        buffers.get(i).offlineHosts()));
            }
        } finally {
            pool.shutdownNow();
        }
        log.debug("Appels groupés exécutés en parallèle (workspace={}, nombre={})", workspace.getId(),
                group.size());
        return runs;
    }

    /** Threads des appels groupés : nommés (diagnostic) et démons (n'empêchent pas l'arrêt). */
    private static java.util.concurrent.ThreadFactory parallelThreadFactory() {
        java.util.concurrent.atomic.AtomicInteger seq = new java.util.concurrent.atomic.AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, "atelier-parallel-" + seq.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    /**
     * Écoute tampon d'un appel exécuté en parallèle (F-195 / SF-195-03) : garde la sortie et les
     * annonces « poste hors ligne », que la boucle rejoue ensuite dans l'ordre des appels. Rien d'autre
     * n'est émis par ces outils (pas d'invite : les appels qui en demanderaient ne sont pas groupés).
     */
    private static final class BufferingListener implements AtelierProgressListener {
        private final List<String> chunks = new ArrayList<>();
        private final List<java.util.UUID> offline = new ArrayList<>();

        @Override
        public void onAction(AtelierStepEvent step) {
            // L'intention d'étape est émise par la boucle, dans l'ordre.
        }

        @Override
        public void onText(String text) {
            // Aucun texte de modèle ici.
        }

        @Override
        public synchronized void onOutput(String chunk) {
            if (chunk != null) {
                chunks.add(chunk);
            }
        }

        @Override
        public synchronized void onRunnerOffline(java.util.UUID hostId) {
            offline.add(hostId);
        }

        synchronized List<String> chunks() {
            return List.copyOf(chunks);
        }

        synchronized List<java.util.UUID> offlineHosts() {
            return List.copyOf(offline);
        }
    }

    /** Réglage du réessai — exposé pour les tests (F-121 / SF-121-04). */
    void setRunnerRetry(int retries, long backoffMs) {
        this.runnerRetries = retries;
        this.runnerRetryBackoffMs = backoffMs;
    }

    /**
     * Émet l'appel runner et le <b>réessaie</b> tant qu'il échoue en <b>transport</b> (F-121 / SF-121-04) :
     * borné par {@link #runnerRetries}, un court {@link #runnerRetryBackoffMs} entre deux, et jamais
     * au-delà du budget de tour restant ni d'une interruption. Ne réessaie <b>pas</b> un vrai refus
     * ({@code unsupported_tool}, {@code invalid_input}, argument manquant) : rien n'y changerait. Si le
     * dernier essai échoue encore en transport, le résultat est <b>tagué « (réessayé) »</b>, ce que le
     * message « non concluant » (SF-119-04) reprend au modèle.
     */
    private RunnerCallResult callRunnerWithRetry(UUID userId, Workspace workspace, RunnerTarget target,
            String callId, AgentToolCall call, AtelierProgressListener listener, long deadline) {
        RunnerCallResult result = callRunnerOnce(target, callId, call, listener, deadline);
        if (result == null) {
            return null; // outil inconnu : rien à réessayer
        }
        int attempts = 0;
        while (runnerRetries > 0 && attempts < runnerRetries
                && isInconclusiveFailure(result.errorCode())) {
            // Le réessai reste DANS le budget du tour, et cède à une interruption : on ne fait pas
            // patienter un tour déjà arrêté.
            if (deadline - System.currentTimeMillis() <= runnerRetryBackoffMs
                    || interruptedTurns.contains(turnKey(userId, workspace))) {
                break;
            }
            try {
                Thread.sleep(runnerRetryBackoffMs);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
            attempts++;
            RunnerCallResult retried = callRunnerOnce(target, callId, call, listener, deadline);
            if (retried == null) {
                return null;
            }
            result = retried;
        }
        if (attempts > 0 && isInconclusiveFailure(result.errorCode())) {
            log.info("Appel runner transitoire réessayé {} fois sans succès (workspace={}, outil={})",
                    attempts, workspace.getId(), call.name());
            return retriedTag(result);
        }
        if (isRunnerBusy(call, result)) {
            return waitWhileBusy(userId, workspace, target, callId, call, listener, deadline, result);
        }
        return result;
    }

    /**
     * Vrai si le runner a refusé ce {@code bash} parce qu'une commande précédente tourne encore
     * (F-188 / SF-188-02). Typiquement : sa réponse a été perdue en route ({@code runner_protocol_error})
     * mais elle s'exécute toujours sur le poste — et l'agent, qui ne le sait pas, relançait en boucle.
     */
    static boolean isRunnerBusy(AgentToolCall call, RunnerCallResult result) {
        return result != null && !result.ok() && "bash".equals(call.name())
                && "denied".equals(result.errorCode())
                && result.errorMessage() != null
                && result.errorMessage().strip().startsWith(RUNNER_BUSY_MESSAGE);
    }

    /**
     * <b>Attendre au lieu de refuser</b> (F-188 / SF-188-02) : réessaie la même commande à pas
     * réguliers jusqu'à ce que le poste se libère, dans la borne configurée, le budget du tour et
     * l'interruption. L'autorisation déjà donnée vaut : c'est le même appel. Toujours occupé à la
     * borne : un message qui explique, au lieu d'un refus que l'agent relancerait à l'identique.
     */
    private RunnerCallResult waitWhileBusy(UUID userId, Workspace workspace, RunnerTarget target,
            String callId, AgentToolCall call, AtelierProgressListener listener, long deadline,
            RunnerCallResult busy) {
        long started = System.currentTimeMillis();
        long poll = Math.max(1L, runnerBusyPollMs);
        RunnerCallResult result = busy;
        boolean announced = false;
        while (runnerBusyWaitMs > 0
                && System.currentTimeMillis() - started + poll <= runnerBusyWaitMs
                && deadline - System.currentTimeMillis() > poll
                && !interruptedTurns.contains(turnKey(userId, workspace))) {
            if (!announced) {
                listener.onOutput("(le poste termine une commande précédente — j'attends qu'il se "
                        + "libère)\n");
                announced = true;
                countRunner(userId, workspace, 1);
            }
            try {
                Thread.sleep(poll);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
            RunnerCallResult retried = callRunnerOnce(target, callId, call, listener, deadline);
            if (retried == null) {
                return null;
            }
            result = retried;
            if (!isRunnerBusy(call, result)) {
                log.info("Poste libéré après {} ms d'attente (workspace={})",
                        System.currentTimeMillis() - started, workspace.getId());
                return result;
            }
        }
        long waited = System.currentTimeMillis() - started;
        log.info("Poste toujours occupé après {} ms d'attente (workspace={})", waited, workspace.getId());
        return new RunnerCallResult(false, result.content(), result.truncated(), result.exitCode(),
                result.durationMs(), result.bytes(), result.errorCode(),
                "Une commande précédente tourne encore sur le poste (sa réponse a pu être perdue en "
                        + "route). J'ai attendu " + Math.round(waited / 1000d) + " s sans qu'il se "
                        + "libère. Ne relance pas la même commande à l'identique : attends, vérifie "
                        + "son effet autrement (fichier produit, processus), ou lance les commandes "
                        + "longues avec run_in_background.",
                result.streamed(), result.streamTruncated());
    }

    /** Un appel runner, argument manquant compris (tracé comme une tentative, jamais lancé sans être vu). */
    private RunnerCallResult callRunnerOnce(RunnerTarget target, String callId, AgentToolCall call,
            AtelierProgressListener listener, long deadline) {
        try {
            return callRunner(target, callId, call, listener, deadline);
        } catch (RuntimeException ex) {
            // Argument manquant ou malformé : rien n'est parti, mais la tentative est tracée — le
            // journal doit dire ce que le modèle a essayé, pas seulement ce qui a abouti.
            return RunnerCallResult.backendError(RunnerErrorCodes.INVALID_INPUT,
                    ex.getMessage() != null ? ex.getMessage() : "Opération refusée.");
        }
    }

    /**
     * Tague un échec de transport comme « (réessayé) » (F-121 / SF-121-04), en préservant tous les
     * autres champs — dont la sortie partielle {@code streamed} d'un {@code bash} (SF-119-04).
     */
    private static RunnerCallResult retriedTag(RunnerCallResult result) {
        String base = result.errorMessage() == null || result.errorMessage().isBlank()
                ? RunnerErrorCodes.messageFor(result.errorCode())
                : result.errorMessage();
        return new RunnerCallResult(false, result.content(), result.truncated(), result.exitCode(),
                result.durationMs(), result.bytes(), result.errorCode(), base + " (réessayé)",
                result.streamed(), result.streamTruncated());
    }

    /** Émet l'appel vers le runner ; {@code null} si l'outil demandé n'existe pas. */
    private RunnerCallResult callRunner(RunnerTarget target, String callId, AgentToolCall call,
            AtelierProgressListener listener, long deadline) {
        JsonNode input = call.input();
        return switch (call.name()) {
            case "list_files" -> runnerToolGateway.listFiles(target, callId);
            case "read_file" -> runnerToolGateway.readFile(target, callId,
                    requiredArg(input, "path"));
            case "edit_file" -> editFileOnRunner(target, callId, input);
            // MultiEdit (F-121 / SF-121-06) : éditions atomiques groupées, cœur partagé avec edit_file.
            case "multi_edit" -> multiEditOnRunner(target, callId, input);
            case "write_file" -> runnerToolGateway.writeFile(target, callId,
                    requiredArg(input, "path"), input.path("content").asText(""));
            case "search_files" -> runnerToolGateway.searchFiles(target, callId,
                    requiredArg(input, "query"));
            // Grep/Glob (F-121 / SF-121-01) : le runner parcourt lui-même l'arbre et applique la
            // regex/le motif — la gateway relaie les paramètres bornés, jamais le shell.
            case "grep" -> runnerToolGateway.grep(target, callId, input);
            case "glob" -> runnerToolGateway.glob(target, callId, input);
            // F-121 / SF-121-07 : un `bash run_in_background` démarre détaché et rend la main tout de
            // suite — on le route vers bashBackground SEULEMENT si le poste annonce la capacité
            // (garde-fou : un runner ancien bloquerait, ici on retombe en synchrone). Sinon, un bash de
            // premier plan, avec un délai `timeout` élargi mais borné au budget de tour restant : une
            // commande ne survit jamais au tour qui l'a lancée.
            case "bash" -> input.path("run_in_background").asBoolean(false)
                    && hostSupportsBackground(target.hostId())
                            ? runnerToolGateway.bashBackground(target, callId,
                                    requiredArg(input, "command"), input.path("cwd").asText(null))
                            : runnerToolGateway.bash(target, callId, requiredArg(input, "command"),
                                    input.path("cwd").asText(null), effectiveBashTimeout(input, deadline),
                                    listener::onOutput);
            // F-121 / SF-121-07 : relecture et arrêt d'une commande de fond (déclarés seulement quand
            // le poste annonce bash_background). Idempotents et sans porte : ce sont un suivi et un arrêt.
            case "bash_output" -> runnerToolGateway.bashOutput(target, callId,
                    requiredArg(input, "bash_id"));
            case "kill_shell" -> runnerToolGateway.killShell(target, callId,
                    requiredArg(input, "shell_id"));
            // F-308 / SF-308-04 : « tout arrêter » — arrêt de toutes les commandes de fond, sans argument.
            case "kill_all_shells" -> runnerToolGateway.killAllShells(target, callId);
            // F-190 / SF-190-01 : regarder une vidéo. Le runner extrait ; la gateway relaie.
            case fr.claudegateway.atelier.video.VideoToolCatalog.IMAGES,
                    fr.claudegateway.atelier.video.VideoToolCatalog.STATUS,
                    // F-215 / SF-215-02 : rendre une vidéo. Le runner prépare et rend ; la gateway relaie.
                    fr.claudegateway.atelier.video.VideoRenderToolCatalog.RENDER,
                    fr.claudegateway.atelier.video.VideoRenderToolCatalog.STATUS,
                    // F-215 / SF-215-03 : la relecture (lint + images), même relais.
                    fr.claudegateway.atelier.video.VideoRenderToolCatalog.CHECK ->
                    runnerToolGateway.video(target, callId, call.name(), input);
            // Le volet Teams (F-88 / SF-88-03) : un seul relais pour les huit outils, parce qu'ils
            // partagent le même contrat — des paramètres que SEUL le runner sait interpréter, et une
            // enveloppe JSON en retour. La gateway relaie ; elle ne réinterprète ni la période, ni
            // le plafond. Les outils sont donnés ou non par TeamsToolCatalog : si le modèle en
            // nomme un qu'il n'a pas reçu, la capacité du poste le refuse avant émission.
            default -> call.name() != null
                    && call.name().startsWith(fr.claudegateway.teams.TeamsToolCatalog.PREFIX)
                            ? runnerToolGateway.teamsRead(target, callId, call.name(), input)
                            : null;
        };
    }

    /**
     * Délai effectif d'un {@code bash} de premier plan (F-121 / SF-121-07) : le {@code timeout} demandé
     * par le modèle (ms), à défaut 120 s, jamais au-delà du <b>budget de tour restant</b> — une commande
     * ne survit pas à son tour. La gateway le clampe ensuite au plafond élargi de 10 minutes.
     */
    private static long effectiveBashTimeout(JsonNode input, long deadline) {
        long remaining = deadline - System.currentTimeMillis();
        long requested = input == null ? 0L : input.path("timeout").asLong(0L);
        if (requested <= 0) {
            requested = RunnerToolGateway.BASH_TIMEOUT_MS;
        }
        return Math.min(requested, remaining);
    }

    /** Traduit l'issue d'un appel runner en résultat d'outil, aux formats du mode sandbox. */
    private ToolOutcome runnerOutcome(AgentToolCall call, RunnerCallResult result) {
        JsonNode input = call.input();
        return switch (call.name()) {
            case "read_file" -> readOutcome(result, input);
            // edit_file et multi_edit (F-121 / SF-121-06) : même issue — écriture sur le chemin, ou erreur.
            case "edit_file", "multi_edit" -> result.ok()
                    ? new ToolOutcome(result.content(), false, new AtelierAction("write", arg(input, "path")))
                    : ToolOutcome.error(result.errorMessage());
            // Le `content` renvoyé par le runner est ignoré : seul compte l'aboutissement, et le
            // modèle attend la formulation historique.
            case "write_file" -> result.ok()
                    ? new ToolOutcome("Fichier écrit : " + arg(input, "path"), false,
                            new AtelierAction("write", arg(input, "path")))
                    : ToolOutcome.error(result.errorMessage());
            // F-121 / SF-121-07 : un lancement en arrière-plan rend un `content` (l'identifiant du
            // shell), pas un flux — le résultat vient donc du content, pas de la sortie streamée.
            case "bash" -> input.path("run_in_background").asBoolean(false)
                    ? textOutcome(result, null)
                    : bashOutcome(arg(input, "command"), result);
            // F-121 / SF-121-07 : relecture/arrêt d'une commande de fond — contenu verbatim, échec
            // de transport rendu « non concluant » (textOutcome, cohérent SF-119-04/SF-121-04).
            case "bash_output", "kill_shell", "kill_all_shells" -> textOutcome(result, null);
            // Grep/Glob (F-121 / SF-121-01) : contenu verbatim en cas de succès ; un échec de
            // transport est « non concluant » (cohérent SF-119-04), pas une preuve d'absence.
            case "grep", "glob" -> result.ok()
                    ? textOutcome(result, null)
                    : ToolOutcome.error(inconclusiveNote(result));
            default -> textOutcome(result, null);
        };
    }

    /**
     * Cible journalisée d'un appel (F-38 / SF-38-08) : un chemin, un terme recherché ou une commande
     * tronquée — jamais un contenu de fichier ni une sortie de commande.
     */
    /**
     * En-tête du bloc de transcription (F-150 / SF-150-06) : pour un sous-agent (`explore`/`task`),
     * la <b>consigne</b> (question / prompt), afin que l'historique relu porte la question de chaque
     * sous-agent — comme le fil vivant. Pour tout le reste, la cible d'audit habituelle. Affichage
     * seul : n'entre ni dans le journal d'audit runner, ni dans la consigne système (cache F-134
     * intact).
     */
    private String transcriptCommand(AgentToolCall call) {
        JsonNode input = call.input();
        return switch (call.name()) {
            case "explore" -> shorten(delegationLabel(input, "question"), STEP_COMMAND_CHARS);
            case "task" -> shorten(delegationLabel(input, "prompt"), STEP_COMMAND_CHARS);
            default -> auditTarget(call);
        };
    }

    /** La consigne d'une délégation, préfixée de l'agent nommé s'il y en a un (F-182 / SF-182-02). */
    private String delegationLabel(JsonNode input, String key) {
        String text = arg(input, key);
        String agent = arg(input, "agent");
        if (agent == null || agent.isBlank()) {
            return text;
        }
        return "agent " + agent.strip() + " — " + (text == null ? "" : text);
    }

    /** F-234 / SF-234-04 : l'étiquette de scène d'un outil, sinon sa cible d'audit (l'une et l'autre peuvent manquer). */
    private String sceneLabelOrAuditTarget(AgentToolCall call) {
        String label = fr.claudegateway.atelier.scene.SceneStepLabels.label(call.name(), call.input());
        return label != null ? label : auditTarget(call);
    }

    String auditTarget(AgentToolCall call) {
        JsonNode input = call.input();
        return switch (call.name()) {
            case "read_file", "write_file", "edit_file", "multi_edit" -> arg(input, "path");
            case "search_files" -> arg(input, "query");
            // F-121 / SF-121-01 : on trace le MOTIF cherché, jamais le contenu trouvé.
            case "grep", "glob" -> shorten(arg(input, "pattern"), AUDIT_TARGET_CHARS);
            case "bash" -> shorten(arg(input, "command"), AUDIT_TARGET_CHARS);
            // F-121 / SF-121-07 : on trace l'identifiant du shell de fond relu/arrêté, jamais sa sortie.
            case "bash_output" -> "sortie " + arg(input, "bash_id");
            case "kill_shell" -> "arrêt " + arg(input, "shell_id");
            case "kill_all_shells" -> "tout arrêter";
            // Teams (F-88 / SF-88-03) : ce qui est tracé est CE QU'ON A DEMANDÉ — un fil, une
            // requête, une réunion —, jamais ce qui est revenu. Un journal d'audit qui porterait
            // le texte des messages d'un client serait précisément l'entrepôt de données sensibles
            // que D2 refuse.
            // F-91 : ce qui CRÉE est tracé autrement de ce qui relit — l'usage et la confirmation
            // déclarée, parce que c'est ce qu'on voudra pouvoir dire six mois plus tard.
            // F-110 / SF-110-02 : un courriel se lit par son objet — jamais son corps ni un destinataire.
            case fr.claudegateway.mail.ClientMailTool.NAME -> shorten("Courriel · "
                    + (arg(input, "subject") == null ? "(sans objet)" : arg(input, "subject").strip()),
                    AUDIT_TARGET_CHARS);
            default -> {
                // F-178 : les lectures du poste se tracent par leur nom seul (ni identifiant ni contenu).
                if (fr.claudegateway.atelier.poste.PosteToolCatalog.isPosteTool(call.name())) {
                    yield null;
                }
                // F-104 / SF-104-03 : un appel Radar se lit en clair, sans identifiant ni contenu de message.
                if (fr.claudegateway.radar.RadarToolCatalog.isRadarTool(call.name())) {
                    yield shorten(fr.claudegateway.radar.RadarToolCatalog.stepTarget(call.name(), input),
                            AUDIT_TARGET_CHARS);
                }
                // F-109 / SF-109-02 : une page se lit par son titre, jamais par son contenu.
                if (fr.claudegateway.pages.PageToolCatalog.isPageTool(call.name())) {
                    yield shorten(fr.claudegateway.pages.PageToolExecutor.auditTarget(input), AUDIT_TARGET_CHARS);
                }
                // F-184 / SF-184-04 : un PDF se lit par l'identifiant de la page, jamais par son contenu.
                if (fr.claudegateway.pages.PageToolCatalog.isPdfTool(call.name())) {
                    yield shorten("PDF de la page " + input.path("page_id").asText(""), AUDIT_TARGET_CHARS);
                }
                // F-142 / SF-142-04 : une génération d'image se lit par sa description, jamais l'image.
                if (fr.claudegateway.images.ImageToolCatalog.isImageTool(call.name())) {
                    yield shorten(fr.claudegateway.images.ImageToolExecutor.auditTarget(input), AUDIT_TARGET_CHARS);
                }
                // F-213 / SF-213-01 : une vidéo se lit par son titre, jamais par son contenu.
                if (fr.claudegateway.videos.VideoToolCatalog.isVideoTool(call.name())) {
                    yield shorten(fr.claudegateway.videos.VideoToolExecutor.auditTarget(input), AUDIT_TARGET_CHARS);
                }
                // F-215 / SF-215-01 : une voix off se lit par le début de son texte, jamais par l'audio.
                if (fr.claudegateway.speech.SpeechToolCatalog.isSpeechTool(call.name())) {
                    yield shorten(fr.claudegateway.speech.SpeechToolExecutor.auditTarget(input), AUDIT_TARGET_CHARS);
                }
                if (fr.claudegateway.teams.TeamsToolCatalog.isCapture(call.name())) {
                    yield shorten(teamsCaptureAuditTarget(call), AUDIT_TARGET_CHARS);
                }
                yield call.name() != null
                        && call.name().startsWith(fr.claudegateway.teams.TeamsToolCatalog.PREFIX)
                                ? shorten(teamsAuditTarget(input), AUDIT_TARGET_CHARS)
                                : null;
            }
        };
    }

    /**
     * La cible lisible d'un appel Teams : le fil, la question, la réunion — ou, pour une écriture
     * (F-108), le nom et l'emplacement de ce qui est écrit. Jamais un contenu de fichier ni de
     * message.
     */
    private String teamsAuditTarget(JsonNode input) {
        for (String field : List.of("conversation_id", "meeting_id", "capture_id", "query",
                "target", "name", "file", "location", "destination")) {
            String value = arg(input, field);
            if (value != null && !value.isBlank()) {
                return field + '=' + value;
            }
        }
        return null;
    }

    /**
     * <b>La cible journalisée d'un ENREGISTREMENT LOCAL</b> (F-91 / SF-91-02), et le troisième
     * endroit où la trace voyage.
     *
     * <p>Le filigrane est dans l'image, la mention est en tête du compte rendu — et cette ligne-ci
     * est dans le <b>journal d'audit</b>. Elle porte <b>l'usage</b> (son propre écran / une réunion
     * à plusieurs) et <b>la confirmation qui a été donnée</b>, parce que c'est exactement ce qu'on
     * voudra pouvoir dire six mois plus tard : non pas « il a appelé un outil », mais « il a
     * enregistré une réunion, en déclarant avoir prévenu ».</p>
     *
     * <p>Ce qu'elle ne porte <b>pas</b>, comme toutes les lignes Teams : aucun contenu — ni image,
     * ni parole, ni nom de participant.</p>
     */
    private String teamsCaptureAuditTarget(AgentToolCall call) {
        JsonNode input = call.input();
        StringBuilder target = new StringBuilder("enregistrement local");
        String purpose = arg(input, "purpose");
        if (purpose != null && !purpose.isBlank()) {
            target.append(" usage=").append(purpose.strip());
        }
        if (input != null && input.path("participants_informed").asBoolean(false)) {
            target.append(" participants_prevenus=declare");
        } else if (fr.claudegateway.teams.TeamsToolCatalog.CAPTURE_START.equals(call.name())) {
            target.append(" participants_prevenus=non_declare");
        }
        String captureId = arg(input, "capture_id");
        if (captureId != null && !captureId.isBlank()) {
            target.append(" capture=").append(captureId.strip());
        }
        return target.toString();
    }

    /**
     * Assemble le résultat d'une commande pour le modèle (F-38 / SF-38-07, contrat §3) :
     * {@code "$ <commande>\n<sortie entrelacée>\n[code de sortie: N]"}.
     *
     * <p>La sortie vient des trames {@code tool_stream} — dans leur ordre d'émission, donc avec
     * l'entrelacement réel de {@code stdout} et {@code stderr} — et non du {@code content} du
     * {@code tool_result}, qui est vide pour {@code bash}. Elle est bornée en <b>octets</b> : la
     * tête est conservée, c'est là que se trouve la commande qui a échoué.</p>
     *
     * <p>Un code de sortie non nul reste un <b>succès d'appel</b> : la commande a tourné, son échec
     * est une information que le modèle doit lire, pas une panne de la gateway.</p>
     */
    private ToolOutcome bashOutcome(String command, RunnerCallResult result) {
        if (!result.ok()) {
            // F-119 / SF-119-04 : un bash en erreur/timeout ne jette plus la sortie PARTIELLE déjà
            // captée (le modèle concluait sur « le runner n'a pas répondu » alors qu'il y avait des
            // diagnostics), et un échec de transport (timeout/indispo) est formulé « non concluant »,
            // pas comme un résultat négatif — pour couper les conclusions hâtives.
            String note = inconclusiveNote(result);
            String partial = result.streamed();
            if (partial != null && !partial.isBlank()) {
                boolean partialTruncated = result.streamTruncated();
                String bounded = boundBashBytes(partial);
                if (bounded.length() < partial.length()) {
                    partialTruncated = true;
                }
                StringBuilder text = new StringBuilder("$ ").append(command).append('\n').append(bounded);
                if (partialTruncated) {
                    text.append("\n… (sortie tronquée)");
                }
                text.append("\n\n").append(note);
                return ToolOutcome.error(text.toString());
            }
            return ToolOutcome.error(note);
        }
        boolean truncated = result.streamTruncated() || result.truncated();
        String output = result.streamed() == null ? "" : result.streamed();
        byte[] bytes = output.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (bytes.length > MAX_BASH_OUTPUT_BYTES) {
            output = new String(bytes, 0, MAX_BASH_OUTPUT_BYTES, java.nio.charset.StandardCharsets.UTF_8);
            truncated = true;
        }
        StringBuilder text = new StringBuilder("$ ").append(command).append('\n').append(output);
        if (truncated) {
            text.append("\n… (sortie tronquée)");
        }
        if (text.charAt(text.length() - 1) != '\n') {
            text.append('\n');
        }
        text.append("[code de sortie: ")
                .append(result.exitCode() == null ? "inconnu" : result.exitCode())
                .append(']');
        return new ToolOutcome(text.toString(), false, null);
    }

    /** Sortie de commande ramenée à {@link #MAX_BASH_OUTPUT_BYTES}, la tête conservée (F-38 / SF-38-07). */
    private static String boundBashBytes(String output) {
        byte[] bytes = output.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (bytes.length <= MAX_BASH_OUTPUT_BYTES) {
            return output;
        }
        return new String(bytes, 0, MAX_BASH_OUTPUT_BYTES, java.nio.charset.StandardCharsets.UTF_8);
    }

    /**
     * Message d'un échec d'appel runner rendu au modèle (F-119 / SF-119-04). Un échec de <b>transport</b>
     * — le runner n'a pas répondu (timeout), n'est pas là (indispo), a répondu de travers — n'est <b>pas
     * un résultat négatif</b> : c'est un « non concluant ». Le dire explicitement coupe les conclusions
     * hâtives (« la commande a échoué » alors que rien n'a été prouvé), et invite à réessayer ou à le
     * signaler. Les autres échecs (fichier introuvable, argument refusé) gardent leur message tel quel.
     */
    private static String inconclusiveNote(RunnerCallResult result) {
        String base = result.errorMessage() == null || result.errorMessage().isBlank()
                ? RunnerErrorCodes.messageFor(result.errorCode())
                : result.errorMessage();
        if (isInconclusiveFailure(result.errorCode())) {
            return "Résultat non concluant : " + base
                    + " Ce n'est pas un résultat négatif — réessaie, ou dis que tu n'as pas pu conclure ; "
                    + "n'en tire aucune conclusion.";
        }
        return base;
    }

    /** Échec de transport où <b>rien n'est prouvé</b> : « non concluant » plutôt que négatif (SF-119-04). */
    private static boolean isInconclusiveFailure(String code) {
        return RunnerErrorCodes.RUNNER_TIMEOUT.equals(code)
                || RunnerErrorCodes.RUNNER_UNAVAILABLE.equals(code)
                || RunnerErrorCodes.RUNNER_NOT_ON_THIS_NODE.equals(code)
                || RunnerErrorCodes.RUNNER_PROTOCOL_ERROR.equals(code);
    }

    /**
     * Lecture d'un fichier de la machine, rendue en lignes numérotées et paginées (SF-39-06). Le
     * marqueur de troncature du runner est conservé : une lecture partielle doit rester visible,
     * sans quoi l'agent croirait avoir lu tout le fichier.
     */
    private ToolOutcome readOutcome(RunnerCallResult result, JsonNode input) {
        if (!result.ok()) {
            // F-119 / SF-119-04 : une lecture qui échoue par timeout/indispo runner est « non
            // concluante », pas une preuve que le fichier n'existe pas — le dire coupe la conclusion hâtive.
            return ToolOutcome.error(inconclusiveNote(result));
        }
        String page;
        try {
            page = AtelierFileText.numbered(result.content(), intArg(input, "offset"), intArg(input, "limit"));
        } catch (RuntimeException ex) {
            return ToolOutcome.error(ex.getMessage());
        }
        String content = result.truncated() ? page + "\n… (contenu tronqué)" : page;
        return new ToolOutcome(content, false, new AtelierAction("read", arg(input, "path")));
    }

    /**
     * Lecture <b>multimodale</b> d'un {@code read_file} (F-121 / SF-121-15) : si le chemin désigne une
     * image (PNG/JPEG/GIF/WebP) ou un PDF <b>confirmé par ses octets d'en-tête</b>, rend un
     * {@link ToolOutcome} porteur d'un sous-bloc {@link AgentContentBlock.Image}/{@code Document} que
     * le fournisseur voit lui-même — jamais le charabia UTF-8 d'une lecture texte. Rend {@code null}
     * pour tout ce qui n'est pas un média (le chemin texte normal prend alors le relais, inchangé).
     *
     * <p><b>Runner-free (décision D1)</b> : lit par {@code read_file_bytes} (F-110), déjà au contrat,
     * comme la relecture de gros fichier de SF-121-22 — aucune évolution du protocole ni du runner.
     * <b>Provider-First (D2)</b> : ne pose un bloc que si le fournisseur déclare voir ce type. Bornes
     * strictes : au-delà, une note texte, jamais un média tronqué. Un échec runner ou un Base64
     * illisible retombe proprement sur la lecture texte ({@code null}).</p>
     */
    private ToolOutcome readMediaFromRunner(UUID userId, RunnerTarget target, String callId,
            AgentToolCall call, String auditTarget) {
        String path = arg(call.input(), "path");
        if (path == null || path.isBlank() || AtelierMediaRead.fromExtension(path).isEmpty()) {
            return null; // argument absent, ou extension non média : lecture texte normale
        }
        // Première tranche : confirme le type (magic) ET donne la taille totale (champ `bytes`).
        RunnerCallResult first = runnerToolGateway.readFileBytes(
                target, UUID.randomUUID().toString(), path, 0L, EDIT_LARGE_CHUNK_BYTES);
        if (!first.ok()) {
            return null; // échec/indispo runner : le chemin texte rendra un « non concluant » cohérent
        }
        byte[] firstChunk = decodeBase64OrNull(first.content());
        if (firstChunk == null) {
            return null;
        }
        java.util.Optional<AtelierMediaRead.Kind> kindOpt =
                AtelierMediaRead.detect(path, AtelierMediaRead.head(firstChunk));
        if (kindOpt.isEmpty()) {
            return null; // extension trompeuse : lecture texte normale
        }
        AtelierMediaRead.Kind kind = kindOpt.get();
        long totalBytes = first.bytes() == null || first.bytes() < 0 ? firstChunk.length : first.bytes();
        // Provider-First : un fournisseur qui ne voit pas ce type ⇒ note texte, pas de bloc média.
        if (!agentProvider.supportedMediaTypes().contains(kind.mediaType())) {
            return recordedMediaOutcome(userId, target, callId, auditTarget, path, totalBytes,
                    "Ce fournisseur ne peut pas afficher un fichier " + kind.mediaType()
                            + " : décris-le autrement (" + path + ").", null);
        }
        // Borne stricte AVANT de tout rapatrier : au-delà, jamais un média tronqué.
        if (totalBytes > kind.maxBytes()) {
            return recordedMediaOutcome(userId, target, callId, auditTarget, path, totalBytes,
                    tooLargeNote(kind, path), null);
        }
        java.io.ByteArrayOutputStream buffer =
                new java.io.ByteArrayOutputStream((int) Math.min(totalBytes, Integer.MAX_VALUE));
        buffer.writeBytes(firstChunk);
        long offset = firstChunk.length;
        boolean more = first.truncated() && firstChunk.length > 0;
        while (more) {
            RunnerCallResult chunk = runnerToolGateway.readFileBytes(
                    target, UUID.randomUUID().toString(), path, offset, EDIT_LARGE_CHUNK_BYTES);
            if (!chunk.ok()) {
                return null; // repli texte cohérent plutôt qu'un média incomplet
            }
            byte[] decoded = decodeBase64OrNull(chunk.content());
            if (decoded == null) {
                return null;
            }
            buffer.writeBytes(decoded);
            offset += decoded.length;
            if (buffer.size() > kind.maxBytes()) {
                return recordedMediaOutcome(userId, target, callId, auditTarget, path, buffer.size(),
                        tooLargeNote(kind, path), null);
            }
            more = chunk.truncated() && decoded.length > 0;
        }
        byte[] all = buffer.toByteArray();
        String base64 = java.util.Base64.getEncoder().encodeToString(all);
        AgentContentBlock mediaBlock = kind.isDocument()
                ? new AgentContentBlock.Document(kind.mediaType(), base64)
                // F-310 / SF-310-01 : aux limites du fournisseur dès l'entrée — le ruban range la version réduite.
                : fr.claudegateway.agent.AgentImageFitter.fit(new AgentContentBlock.Image(kind.mediaType(), base64));
        String caption = (kind.isDocument() ? "Document " : "Image ") + kind.mediaType()
                + " lu (" + path + ", " + humanBytes(all.length) + "). Contenu joint pour lecture.";
        return recordedMediaOutcome(userId, target, callId, auditTarget, path, all.length, caption,
                List.of(mediaBlock, new AgentContentBlock.Text(caption)));
    }

    /** Décode une tranche Base64 du runner, ou {@code null} si elle est illisible (repli texte). */
    private static byte[] decodeBase64OrNull(String base64) {
        if (base64 == null) {
            return null;
        }
        try {
            return java.util.Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /** Note texte d'un média au-delà de la borne (F-121 / SF-121-15) : jamais un bloc tronqué. */
    private static String tooLargeNote(AtelierMediaRead.Kind kind, String path) {
        return "Fichier " + kind.mediaType() + " trop volumineux pour être lu comme média ("
                + humanBytes(kind.maxBytes()) + " au plus) : " + path;
    }

    /**
     * Journalise la lecture (audit F-38 / SF-38-08, comme tout appel runner) puis rend l'issue média.
     * L'audit passe par un résultat synthétique {@code ok} : le média a bien été lu sur le poste, même
     * si l'assemblage du bloc vit dans la gateway (D1, aucun aller-retour texte superflu).
     */
    private ToolOutcome recordedMediaOutcome(UUID userId, RunnerTarget target, String callId,
            String auditTarget, String path, long bytes, String caption,
            List<AgentContentBlock> mediaBlocks) {
        RunnerCallResult synthetic =
                new RunnerCallResult(true, caption, false, null, 0L, bytes, null, null, "", false);
        runnerAuditService.recordCall(userId, target, callId, "read_file", auditTarget, synthetic);
        return new ToolOutcome(caption, false, new AtelierAction("read", path), mediaBlocks);
    }

    /** Taille lisible (Kio/Mio) pour une légende ou une note — jamais un chiffre brut d'octets. */
    private static String humanBytes(long bytes) {
        if (bytes >= 1024L * 1024) {
            return String.format(java.util.Locale.ROOT, "%.1f Mio", bytes / (1024.0 * 1024));
        }
        if (bytes >= 1024) {
            return (bytes / 1024) + " Kio";
        }
        return bytes + " o";
    }

    /**
     * Tranche binaire d'une lecture/écriture de gros fichier (SF-121-22) : la borne du runner pour
     * {@code read_file_bytes}/{@code write_file_bytes} ({@code FileTools.MAX_BYTES_CHUNK}). Ses octets
     * Base64 (× 4/3) tiennent sous le champ {@code content} d'un bloc (512 Kio), donc sous la trame.
     */
    private static final int EDIT_LARGE_CHUNK_BYTES = 393_216;

    /**
     * Édition ciblée sur la machine de l'utilisateur (SF-39-06, étendu SF-121-22) : lire, remplacer,
     * réécrire — avec les primitives que le runner expose déjà, donc <b>sans</b> évolution du
     * protocole (D1).
     *
     * <p>Un fichier plus gros que la borne du champ {@code content} (512 Kio) rend une lecture
     * {@code read_file} <b>tronquée</b> : éditer ce fragment puis le réécrire détruirait la fin du
     * fichier. Jusqu'à SF-39-06 c'était un refus ; depuis SF-121-22 on <b>relit l'intégralité</b> du
     * fichier par tranches binaires ({@code read_file_bytes}), on applique le remplacement sur le
     * contenu complet, puis on réécrit — par {@code write_file} si le résultat tient dans la borne,
     * sinon par tranches ({@code write_file_bytes}). Ces quatre outils sont déjà au contrat (F-110 /
     * F-115) : <b>aucune mise à jour runner</b>. La borne haute de sûreté est conservée —
     * {@code read_file} refuse déjà {@code > 8 Mio} en {@code too_large} avant toute troncature, si
     * bien que la plage éditable passe de « ≤ 512 Kio » à « ≤ 8 Mio », jamais au-delà.</p>
     */
    private RunnerCallResult editFileOnRunner(RunnerTarget target, String callId, JsonNode input) {
        // edit_file = un seul remplacement exact. On délègue au cœur partagé avec multi_edit :
        // même lecture (repli gros fichier SF-121-22), même écriture, une seule vérité.
        return applyReplacementsOnRunner(target, callId, requiredArg(input, "path"),
                content -> AtelierFileText.replace(content, requiredArg(input, "old_string"),
                        input.path("new_string").asText(""), input.path("replace_all").asBoolean(false)));
    }

    /**
     * <b>MultiEdit sur le poste</b> (F-121 / SF-121-06) : plusieurs remplacements exacts sur UN
     * fichier, appliqués <b>atomiquement</b> — soit tous réussissent, soit rien n'est écrit. Réutilise
     * le cœur d'{@code editFileOnRunner} : une seule lecture (repli tranches SF-121-22), une seule
     * écriture, la sémantique de remplacement d'{@code edit_file} ({@link AtelierFileText#applyEdits}).
     * <b>Aucun nouvel outil runner</b> : ni {@code read_file}/{@code write_file} ni le protocole ne
     * changent.
     */
    private RunnerCallResult multiEditOnRunner(RunnerTarget target, String callId, JsonNode input) {
        return applyReplacementsOnRunner(target, callId, requiredArg(input, "path"),
                content -> AtelierFileText.applyEdits(content, parseEdits(input)));
    }

    /**
     * Cœur partagé d'{@code edit_file} et {@code multi_edit} sur le poste (F-121 / SF-121-06) : lit
     * l'<b>intégralité</b> du fichier (repli tranches binaires SF-121-22 quand {@code read_file} est
     * tronqué), applique le remplacement fourni <b>en mémoire</b>, puis n'écrit qu'<b>une fois</b> si
     * et seulement si le remplacement a réussi. L'atomicité de multi_edit tient donc jusqu'ici : une
     * édition fautive lève avant toute écriture, et rien n'est envoyé sur la machine.
     */
    private RunnerCallResult applyReplacementsOnRunner(RunnerTarget target, String callId, String path,
            java.util.function.Function<String, AtelierFileText.Edit> editor) {
        // Identifiant propre pour la lecture interne : deux trames ne partagent jamais une clef de
        // corrélation (contrat de messages §1). L'appel visible reste l'écriture.
        RunnerCallResult read = runnerToolGateway.readFile(target, UUID.randomUUID().toString(), path);
        if (!read.ok()) {
            return read;
        }
        String fullContent;
        if (read.truncated()) {
            // SF-121-22 : fichier > 512 Kio. On relit tout par tranches binaires — jamais d'édition
            // sur un fragment. Un runner antérieur à F-110 répond unsupported_tool : échec propre.
            LargeFileRead whole = readWholeFileForEdit(target, path,
                    read.bytes() == null ? -1L : read.bytes());
            if (!whole.ok()) {
                return whole.failure();
            }
            fullContent = whole.content();
        } else {
            fullContent = read.content();
        }
        AtelierFileText.Edit edit;
        try {
            edit = editor.apply(fullContent);
        } catch (RuntimeException ex) {
            return RunnerCallResult.backendError(RunnerErrorCodes.INVALID_INPUT, ex.getMessage());
        }
        byte[] editedBytes = edit.content().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        RunnerCallResult written = editedBytes.length > RunnerToolGateway.MAX_WRITE_BYTES
                ? writeWholeFileForEdit(target, callId, path, editedBytes)
                : runnerToolGateway.writeFile(target, callId, path, edit.content());
        if (!written.ok()) {
            return written;
        }
        return new RunnerCallResult(true, editedMessage(path, edit.replacements()), false, null,
                written.durationMs(), written.bytes(), null, null, "", false);
    }

    /**
     * Relit l'intégralité d'un fichier de la machine par tranches binaires ({@code read_file_bytes}),
     * pour éditer un fichier plus gros que la borne du champ {@code content} sans le tronquer
     * (SF-121-22). Reconstitue les octets sans perte (Base64) puis décode en UTF-8 — comme le chemin
     * ≤ 512 Kio décode déjà. Rend le contenu complet, ou l'issue d'erreur du runner à propager.
     */
    private LargeFileRead readWholeFileForEdit(RunnerTarget target, String path, long totalBytes) {
        int hint = (int) Math.min(Math.max(totalBytes, EDIT_LARGE_CHUNK_BYTES), Integer.MAX_VALUE);
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream(hint);
        long offset = 0L;
        while (true) {
            RunnerCallResult chunk = runnerToolGateway.readFileBytes(
                    target, UUID.randomUUID().toString(), path, offset, EDIT_LARGE_CHUNK_BYTES);
            if (!chunk.ok()) {
                return LargeFileRead.failure(chunk);
            }
            byte[] decoded;
            try {
                decoded = java.util.Base64.getDecoder().decode(chunk.content());
            } catch (IllegalArgumentException ex) {
                return LargeFileRead.failure(RunnerCallResult.backendError(
                        RunnerErrorCodes.RUNNER_PROTOCOL_ERROR,
                        "Tranche de lecture illisible pendant l'édition d'un gros fichier."));
            }
            buffer.writeBytes(decoded);
            // truncated ⇒ il reste des octets après cette tranche. decoded vide ⇒ garde anti-boucle
            // (un runner qui ne progresse pas ne doit pas figer le tour).
            if (!chunk.truncated() || decoded.length == 0) {
                break;
            }
            offset += decoded.length;
        }
        return LargeFileRead.success(new String(buffer.toByteArray(), java.nio.charset.StandardCharsets.UTF_8));
    }

    /**
     * Réécrit l'intégralité d'un fichier de la machine par tranches binaires ({@code write_file_bytes})
     * quand le contenu dépasse la borne d'une écriture d'un bloc (512 Kio) (SF-121-22). La tranche à
     * {@code offset 0} tronque et crée le fichier ; les suivantes s'ajoutent. Rend l'issue de la
     * dernière écriture (ou la première en échec).
     */
    private RunnerCallResult writeWholeFileForEdit(RunnerTarget target, String callId, String path,
            byte[] bytes) {
        long offset = 0L;
        RunnerCallResult last = null;
        do {
            int end = (int) Math.min(bytes.length, offset + EDIT_LARGE_CHUNK_BYTES);
            byte[] slice = java.util.Arrays.copyOfRange(bytes, (int) offset, end);
            String base64 = java.util.Base64.getEncoder().encodeToString(slice);
            // La 1re tranche (offset 0) porte l'identifiant visible de l'appel d'édition ; les
            // suivantes un id propre — deux trames ne partagent jamais une clef de corrélation.
            String frameId = offset == 0L ? callId : UUID.randomUUID().toString();
            last = runnerToolGateway.writeFileBytes(target, frameId, path, base64, offset);
            if (!last.ok()) {
                return last;
            }
            offset = end;
        } while (offset < bytes.length);
        return last;
    }

    /** Issue d'une relecture complète par tranches (SF-121-22) : le contenu, ou l'échec à propager. */
    private record LargeFileRead(boolean ok, String content, RunnerCallResult failure) {
        static LargeFileRead success(String content) {
            return new LargeFileRead(true, content, null);
        }

        static LargeFileRead failure(RunnerCallResult result) {
            return new LargeFileRead(false, null, result);
        }
    }

    /**
     * Convertit le tableau {@code edits} d'un appel {@code multi_edit} (F-121 / SF-121-06) en une
     * liste d'{@link AtelierFileText.EditSpec}. Un tableau absent, non-tableau ou vide lève une
     * {@link InvalidFilePathException} — traitée en {@code INVALID_INPUT} par l'appelant, aucune
     * écriture. La validité de chaque remplacement (texte présent, unique/replace_all…) est laissée à
     * {@link AtelierFileText#applyEdits} : une seule vérité.
     */
    private static java.util.List<AtelierFileText.EditSpec> parseEdits(JsonNode input) {
        JsonNode edits = input == null ? null : input.get("edits");
        if (edits == null || !edits.isArray() || edits.isEmpty()) {
            throw new InvalidFilePathException(
                    "Paramètre requis manquant ou vide : edits (tableau d'éditions {old_string, new_string}).");
        }
        java.util.List<AtelierFileText.EditSpec> specs = new ArrayList<>(edits.size());
        for (JsonNode entry : edits) {
            specs.add(new AtelierFileText.EditSpec(
                    entry.path("old_string").asText(null),
                    entry.path("new_string").asText(""),
                    entry.path("replace_all").asBoolean(false)));
        }
        return specs;
    }

    /**
     * Le contenu candidat présenté au point de contrôle après écriture (F-50) pour un {@code multi_edit}
     * (F-121 / SF-121-06) : la concaténation des {@code new_string}, comme {@code edit_file} présente son
     * unique {@code new_string}. Le fichier entier n'est pas en main (édition ciblée) ; c'est le texte
     * introduit qu'un contrôle inspecte.
     */
    private static String multiEditNewText(JsonNode input) {
        JsonNode edits = input == null ? null : input.get("edits");
        if (edits == null || !edits.isArray()) {
            return null;
        }
        StringBuilder text = new StringBuilder();
        for (JsonNode entry : edits) {
            if (text.length() > 0) {
                text.append('\n');
            }
            text.append(entry.path("new_string").asText(""));
        }
        return text.toString();
    }

    /** Message rendu au modèle après une édition ciblée : ce qui a changé, et combien de fois. */
    private static String editedMessage(String path, int replacements) {
        return "Fichier modifié : " + path + " (" + replacements + " remplacement"
                + (replacements > 1 ? "s)" : ")");
    }

    /** Extrait un argument entier d'un input d'outil, ou {@code null} s'il est absent/illisible. */
    private static Integer intArg(JsonNode input, String name) {
        if (input == null || !input.path(name).isInt()) {
            return null;
        }
        return input.path(name).asInt();
    }

    /** Traduit une issue d'appel runner en résultat d'outil dont le contenu est rendu verbatim. */
    private ToolOutcome textOutcome(RunnerCallResult result, AtelierAction action) {
        if (!result.ok()) {
            // F-121 / SF-121-04 : un échec de transport (y compris après réessai) est « non concluant »
            // pour tout outil, pas seulement bash/read (SF-119-04) ; les autres refus gardent leur message.
            return ToolOutcome.error(inconclusiveNote(result));
        }
        String content = result.truncated()
                ? result.content() + "\n… (contenu tronqué)"
                : result.content();
        return new ToolOutcome(content, false, action);
    }

    private ToolOutcome executeToolOnStorage(UUID userId, UUID workspaceId, AgentToolCall call) {
        try {
            JsonNode input = call.input();
            return switch (call.name()) {
                case "list_files" -> ToolOutcome.info(String.join("\n", workspaceService.tree(userId, workspaceId)));
                case "read_file" -> {
                    String path = requiredArg(input, "path");
                    String content = workspaceService.readFile(userId, workspaceId, path);
                    yield new ToolOutcome(AtelierFileText.numbered(content, intArg(input, "offset"),
                            intArg(input, "limit")), false, new AtelierAction("read", path));
                }
                case "edit_file" -> {
                    String path = requiredArg(input, "path");
                    AtelierFileText.Edit edit = AtelierFileText.replace(
                            workspaceService.readFile(userId, workspaceId, path),
                            requiredArg(input, "old_string"), input.path("new_string").asText(""),
                            input.path("replace_all").asBoolean(false));
                    workspaceService.writeFile(userId, workspaceId, path, edit.content());
                    yield new ToolOutcome(editedMessage(path, edit.replacements()), false,
                            new AtelierAction("write", path));
                }
                case "multi_edit" -> {
                    // MultiEdit sur l'arbre hébergé (F-121 / SF-121-06) : une lecture, les éditions
                    // appliquées atomiquement en mémoire, une écriture — et seulement si tout réussit.
                    String path = requiredArg(input, "path");
                    AtelierFileText.Edit edit = AtelierFileText.applyEdits(
                            workspaceService.readFile(userId, workspaceId, path), parseEdits(input));
                    workspaceService.writeFile(userId, workspaceId, path, edit.content());
                    yield new ToolOutcome(editedMessage(path, edit.replacements()), false,
                            new AtelierAction("write", path));
                }
                case "write_file" -> {
                    String path = requiredArg(input, "path");
                    String content = input.path("content").asText("");
                    workspaceService.writeFile(userId, workspaceId, path, content);
                    yield new ToolOutcome("Fichier écrit : " + path, false, new AtelierAction("write", path));
                }
                case "search_files" -> ToolOutcome.info(search(userId, workspaceId, requiredArg(input, "query")));
                // Grep/Glob sur l'arbre hébergé (F-121 / SF-121-01) : mêmes formats de sortie que le
                // runner, pour que le prompt du modèle ne dérive pas selon la cible d'exécution.
                case "grep" -> ToolOutcome.info(grepStorage(userId, workspaceId, input));
                case "glob" -> ToolOutcome.info(globStorage(userId, workspaceId, input));
                default -> ToolOutcome.error("Outil inconnu : " + call.name());
            };
        } catch (RuntimeException ex) {
            // Erreur métier (fichier introuvable, chemin invalide, trop volumineux…) : renvoyée à
            // l'assistant comme résultat d'erreur (il peut se corriger), jamais un détail sensible.
            return ToolOutcome.error(ex.getMessage() != null ? ex.getMessage() : "Opération refusée.");
        }
    }

    private String requiredArg(JsonNode input, String name) {
        String value = input == null ? null : input.path(name).asText(null);
        if (value == null || value.isBlank()) {
            throw new InvalidFilePathException("Paramètre requis manquant : " + name);
        }
        return value;
    }

    /** Recherche naïve (sous-chaîne) sur les fichiers texte du workspace ; résultat borné. */
    private String search(UUID userId, UUID workspaceId, String query) {
        StringBuilder result = new StringBuilder();
        String needle = query.toLowerCase();
        for (String path : workspaceService.tree(userId, workspaceId)) {
            String content;
            try {
                content = workspaceService.readFile(userId, workspaceId, path);
            } catch (RuntimeException ignored) {
                continue;
            }
            int line = 0;
            for (String text : content.split("\n", -1)) {
                line++;
                if (text.toLowerCase().contains(needle)) {
                    result.append(path).append(':').append(line).append(": ").append(text.strip()).append('\n');
                    if (result.length() > 8_000) {
                        return result.append("… (résultats tronqués)").toString();
                    }
                }
            }
        }
        return result.length() == 0 ? "Aucun résultat." : result.toString();
    }

    /** Borne du résultat de {@code grep}/{@code search} sur l'arbre hébergé, comme le runner. */
    private static final int STORAGE_SEARCH_MAX_CHARS = 8_000;

    /**
     * <b>Grep</b> par expression régulière sur l'arbre hébergé (F-121 / SF-121-01), au même format que
     * le runner ({@code chemin:ligne: texte}, contexte {@code chemin-ligne- texte}). Une regex
     * invalide lève une {@link RuntimeException} traitée en résultat d'erreur par l'appelant.
     */
    private String grepStorage(UUID userId, UUID workspaceId, JsonNode input) {
        String rawPattern = requiredArg(input, "pattern");
        int flags = input.path("ignore_case").asBoolean(false)
                ? java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.UNICODE_CASE : 0;
        java.util.regex.Pattern pattern;
        try {
            pattern = java.util.regex.Pattern.compile(rawPattern, flags);
        } catch (java.util.regex.PatternSyntaxException ex) {
            throw new IllegalArgumentException("Expression régulière invalide.");
        }
        String scope = input.path("path").asText(null);
        String include = input.path("include").asText(null);
        String mode = grepModeStorage(input);
        int context = boundedInt(input, "context");
        int before = Math.max(boundedInt(input, "before"), context);
        int after = Math.max(boundedInt(input, "after"), context);

        StringBuilder result = new StringBuilder();
        for (String path : workspaceService.tree(userId, workspaceId)) {
            if (scope != null && !scope.isBlank() && !(path.equals(scope) || path.startsWith(scope + "/"))) {
                continue;
            }
            if (include != null && !include.isBlank() && !includeMatchesStorage(path, include)) {
                continue;
            }
            String content;
            try {
                content = workspaceService.readFile(userId, workspaceId, path);
            } catch (RuntimeException ignored) {
                continue;
            }
            String[] lines = content.split("\n", -1);
            java.util.List<Integer> matches = new ArrayList<>();
            for (int i = 0; i < lines.length; i++) {
                if (pattern.matcher(lines[i]).find()) {
                    matches.add(i);
                }
            }
            if (matches.isEmpty()) {
                continue;
            }
            switch (mode) {
                case "files_with_matches" -> result.append(path).append('\n');
                case "count" -> result.append(path).append(':').append(matches.size()).append('\n');
                default -> appendGrepContent(result, path, lines, matches, before, after);
            }
            if (result.length() > STORAGE_SEARCH_MAX_CHARS) {
                return result.append("… (résultats tronqués)").toString();
            }
        }
        return result.length() == 0 ? "Aucun résultat." : result.toString();
    }

    /** Écrit les correspondances et leur contexte (F-121 / SF-121-01), format identique au runner. */
    private static void appendGrepContent(StringBuilder result, String path, String[] lines,
            java.util.List<Integer> matches, int before, int after) {
        java.util.SortedSet<Integer> matchSet = new java.util.TreeSet<>(matches);
        java.util.SortedSet<Integer> emit = new java.util.TreeSet<>();
        for (int m : matches) {
            for (int i = Math.max(0, m - before); i <= Math.min(lines.length - 1, m + after); i++) {
                emit.add(i);
            }
        }
        int previous = -2;
        for (int i : emit) {
            if ((before > 0 || after > 0) && previous >= 0 && i > previous + 1) {
                result.append("--\n");
            }
            char sep = matchSet.contains(i) ? ':' : '-';
            result.append(path).append(sep).append(i + 1).append(sep == ':' ? ": " : "- ")
                    .append(lines[i].strip()).append('\n');
            previous = i;
        }
    }

    /**
     * <b>Glob</b> sur l'arbre hébergé (F-121 / SF-121-01) : les chemins correspondant au motif, un par
     * ligne. Le stockage objet n'expose pas de date de modification fiable — le tri est ici par chemin
     * (déterministe) ; le tri par date reste propre à la cible RUNNER, qui l'a.
     */
    private String globStorage(UUID userId, UUID workspaceId, JsonNode input) {
        String rawPattern = requiredArg(input, "pattern");
        java.nio.file.PathMatcher matcher;
        try {
            matcher = java.nio.file.FileSystems.getDefault().getPathMatcher("glob:" + rawPattern);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("Motif glob invalide.");
        }
        String scope = input.path("path").asText(null);
        java.util.List<String> matched = new ArrayList<>();
        for (String path : workspaceService.tree(userId, workspaceId)) {
            if (scope != null && !scope.isBlank() && !(path.equals(scope) || path.startsWith(scope + "/"))) {
                continue;
            }
            if (matcher.matches(java.nio.file.Paths.get(path))) {
                matched.add(path);
            }
        }
        java.util.Collections.sort(matched);
        return matched.isEmpty() ? "Aucun résultat." : String.join("\n", matched);
    }

    private static String grepModeStorage(JsonNode input) {
        String mode = input.path("output_mode").asText(null);
        return ("files_with_matches".equals(mode) || "count".equals(mode)) ? mode : "content";
    }

    private static int boundedInt(JsonNode input, String field) {
        JsonNode value = input.get(field);
        if (value == null || !value.isIntegralNumber()) {
            return 0;
        }
        int n = value.asInt();
        return n < 0 ? 0 : Math.min(n, 100);
    }

    /** Un motif {@code include} sans {@code /} porte sur le nom de fichier, sinon sur le chemin complet. */
    private static boolean includeMatchesStorage(String path, String include) {
        String candidate = include.indexOf('/') >= 0 ? path : path.substring(path.lastIndexOf('/') + 1);
        try {
            return java.nio.file.FileSystems.getDefault().getPathMatcher("glob:" + include)
                    .matches(java.nio.file.Paths.get(candidate));
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * Outils exposés au modèle. Les quatre outils fichiers sont inconditionnels ; {@code bash}
     * n'apparaît qu'en cible <b>{@code RUNNER}</b> (F-38 / SF-38-07).
     *
     * <p>La condition n'est pas cosmétique : en cible {@code SANDBOX}, il n'existe aucun endroit où
     * exécuter une commande — le backend est une gateway, il n'exécute rien lui-même. Exposer
     * l'outil reviendrait à promettre au modèle une capacité qui n'aboutirait qu'à des erreurs.</p>
     *
     * <p><b>C'est aussi ici que le volet Teams est ouvert ou fermé</b> (F-89 / SF-89-01) : le
     * catalogue {@code teams_*} n'est ajouté que si le workspace est un <b>terminal Teams</b> et que
     * le <b>droit</b> est ouvert. Sans l'un ou l'autre, les outils ne sont pas donnés — l'agent ne
     * refuse pas, il n'a pas la capacité. La règle vit dans {@code TeamsToolCatalog}, à un seul
     * endroit, pour qu'aucun outil ajouté plus tard n'échappe à la garde.</p>
     */
    /** Panoplie du tour en mode {@link AgentTurnMode#ACT} — forme historique conservée. */
    List<AgentTool> buildTools(java.util.UUID userId, Workspace workspace) {
        return buildTools(userId, workspace, AgentTurnMode.ACT);
    }

    /**
     * Panoplie du tour selon le <b>mode</b> (F-120 / SF-120-02). En {@link AgentTurnMode#ANSWER_PLAN},
     * la panoplie complète est construite comme d'habitude puis <b>filtrée</b> par la liste blanche
     * {@link #ANSWER_PLAN_TOOLS} : ne subsistent que lecture, exploration et {@code set_plan} ; les
     * outils mutants ({@code write_file}, {@code edit_file}, {@code bash}) et de volet sont retirés.
     * En {@link AgentTurnMode#ACT} (ou {@code null}), la panoplie est rendue telle quelle
     * (comportement d'avant SF-120-02).
     */
    List<AgentTool> buildTools(java.util.UUID userId, Workspace workspace, AgentTurnMode mode) {
        List<AgentTool> full = buildToolsFull(userId, workspace);
        if (mode == AgentTurnMode.ANSWER_PLAN) {
            List<AgentTool> filtered = new ArrayList<>(full.stream()
                    .filter(tool -> ANSWER_PLAN_TOOLS.contains(tool.name())).toList());
            // F-121 / SF-121-10 — exit_plan_mode n'est déclaré QU'en mode Réponse/Plan : c'est le
            // geste par lequel le modèle soumet son plan à l'approbation de l'utilisateur (ExitPlanMode
            // de Claude Code). Inutile en Agir (où l'agent exécute déjà) : la doctrine « opt-in » tient.
            filtered.add(EXIT_PLAN_MODE_TOOL);
            return List.copyOf(filtered);
        }
        return full;
    }

    /**
     * Vrai si le poste de ce workspace sait extraire les images d'une vidéo (F-190 / SF-190-01) :
     * cible RUNNER et capacité {@code video} annoncée. Même règle que {@code bash_background} — un
     * runner ancien ne l'annonce pas, et les outils ne sont pas déclarés.
     */
    private boolean supportsVideo(Workspace workspace) {
        if (!workspace.isRunnerTarget() || workspace.getHostId() == null) {
            return false;
        }
        java.util.Set<String> caps = runnerHostService.declaredCapabilities(workspace.getHostId());
        return caps != null && caps.contains(fr.claudegateway.atelier.video.VideoToolCatalog.CAPABILITY);
    }

    /** Vrai si le poste de ce workspace (cible RUNNER) annonce cette capacité (F-215 / SF-215-02). */
    private boolean supportsCapability(Workspace workspace, String capability) {
        if (!workspace.isRunnerTarget() || workspace.getHostId() == null) {
            return false;
        }
        java.util.Set<String> caps = runnerHostService.declaredCapabilities(workspace.getHostId());
        return caps != null && caps.contains(capability);
    }

    /**
     * Vrai si le poste de ce workspace sait lancer des commandes <b>en arrière-plan</b>
     * (F-121 / SF-121-07) : cible RUNNER <b>et</b> capacité {@code bash_background} annoncée par le
     * runner. Une propriété stable du poste, lue au même endroit que le shell/OS déclarés — elle
     * conditionne la déclaration des outils (préfixe caché) et l'aiguillage de {@code callRunner}.
     */
    private boolean supportsBackgroundBash(Workspace workspace) {
        return workspace.isRunnerTarget() && hostSupportsBackground(workspace.getHostId());
    }

    /**
     * Vrai si le runner du poste {@code hostId} annonce la capacité {@code bash_background}
     * (F-121 / SF-121-07). Null-safe : un poste inconnu, ou un service qui ne déclare rien, vaut
     * « pas d'arrière-plan » — la boucle retombe alors sur le comportement synchrone d'avant.
     */
    private boolean hostSupportsBackground(java.util.UUID hostId) {
        if (hostId == null) {
            return false;
        }
        java.util.Set<String> caps = runnerHostService.declaredCapabilities(hostId);
        return caps != null && caps.contains("bash_background");
    }

    private List<AgentTool> buildToolsFull(java.util.UUID userId, Workspace workspace) {
        Map<String, Object> stringProp = Map.of("type", "string");
        Map<String, Object> intProp = Map.of("type", "integer");
        List<AgentTool> tools = new ArrayList<>(fileTools(stringProp, workspace.isRunnerTarget()));
        if (workspace.isRunnerTarget()) {
            // F-121 / SF-121-07 : l'arrière-plan (run_in_background + bash_output/kill_shell) n'est
            // déclaré que si le poste annonce la capacité `bash_background` — un runner ancien ne
            // l'annonce pas, la panoplie reste alors celle d'avant (retro-compat). C'est une propriété
            // STABLE du poste : le préfixe caché (F-134) ne change pas d'un tour à l'autre.
            boolean background = supportsBackgroundBash(workspace);
            Map<String, Object> bashProps = new java.util.LinkedHashMap<>();
            bashProps.put("command", stringProp);
            bashProps.put("cwd", stringProp);
            // `timeout` (ms) est déclaré sur TOUS les postes : il voyage déjà dans le champ timeoutMs du
            // contrat (§2.2), qu'un runner honore quel que soit son âge — aucune capacité requise.
            bashProps.put("timeout", intProp);
            StringBuilder bashDesc = new StringBuilder(
                    "Exécute une commande shell sur la machine connectée (runner), depuis la racine "
                            + "du projet. Renvoie la sortie (stdout et stderr) et le code de sortie. "
                            + "timeout (optionnel, en millisecondes) élargit le délai jusqu'à "
                            + "10 minutes, sans jamais dépasser le budget du tour.");
            if (background) {
                bashProps.put("run_in_background", Map.of("type", "boolean"));
                bashDesc.append(" Pour un serveur de dev ou un build long qui ne doit pas bloquer le "
                        + "tour, passe run_in_background à true : la commande démarre détachée et tu "
                        + "reçois un identifiant à relire avec bash_output et à arrêter avec kill_shell.");
            }
            // F-293 / SF-293-03 (D6) : la convention CG_PROGRESS — littéral STABLE, donné selon une propriété stable
            // du poste (capacité process_progress) : le préfixe caché reste intact d'un tour à l'autre.
            boolean processes = supportsProcessTracking(workspace);
            if (processes) {
                bashDesc.append(fr.claudegateway.runner.process.ProcessToolCatalog.BASH_CONVENTION);
            }
            // F-314 / SF-314-01 : le relevé daté — littéral STABLE, selon un réglage, jamais selon le tour.
            if (datedCounts != null && datedCounts.isActiveFor(workspace)) {
                bashProps.put(fr.claudegateway.atelier.releve.DatedCountService.PARAMETER,
                        fr.claudegateway.atelier.releve.DatedCountService.parameterSchema());
                bashDesc.append(fr.claudegateway.atelier.releve.DatedCountService.TOOL_DESCRIPTION);
            }
            // F-190 / SF-190-01 : regarder une vidéo — déclaré seulement si le runner annonce la
            // capacité `video` (un runner ancien ne l'annonce pas). Propriété STABLE du poste.
            if (supportsVideo(workspace)) {
                tools.addAll(fr.claudegateway.atelier.video.VideoToolCatalog.tools());
            }
            // F-215 / SF-215-02 : rendre une vidéo — déclaré seulement si le runner annonce la capacité
            // `video_render` (runner à jour ET commandes autorisées sur le poste). Propriété STABLE du poste.
            if (supportsCapability(workspace, fr.claudegateway.atelier.video.VideoRenderToolCatalog.CAPABILITY)) {
                tools.addAll(fr.claudegateway.atelier.video.VideoRenderToolCatalog.tools());
                // F-215 / SF-215-03 : les briques du cours vidéo (guide, charte, icônes), même garde stable.
                if (videoKitToolExecutor != null) {
                    tools.add(fr.claudegateway.atelier.video.VideoKitToolCatalog.tool());
                }
            }
            // F-212 / SF-212-03 : les captures de preuve, sur tout poste hors terminal Teams. Déclaré
            // même pour un runner ancien (propriété stable : préfixe caché intact) — l'appel dit alors
            // « mettez à jour le poste ».
            if (proofCaptureService != null && !workspace.isTeamsTerminal()) {
                tools.add(fr.claudegateway.atelier.proof.ProofToolCatalog.tool());
            }
            // F-283 / SF-283-05 : lire la conversation Teams ouverte — déclaré selon une propriété STABLE du poste
            // (capacité teams-uia annoncée par le runner) : la définition est fixe, le préfixe caché intact.
            if (teamsUiaService != null && !workspace.isTeamsTerminal()
                    && supportsCapability(workspace, fr.claudegateway.teamsuia.TeamsUiaService.CAPABILITY)) {
                tools.add(fr.claudegateway.teamsuia.TeamsUiaToolCatalog.tool());
            }
            // F-278 / SF-278-01 : la galerie d'images, sur tout poste hors terminal Teams (propriété stable : le
            // préfixe caché reste intact) ; elle n'utilise que read_file_bytes, connu de tout runner récent.
            if (galleryService != null && !workspace.isTeamsTerminal()) {
                tools.add(fr.claudegateway.atelier.gallery.GalleryToolCatalog.tool());
            }
            tools.add(new AgentTool("bash", bashDesc.toString(),
                    Map.of("type", "object", "properties", bashProps, "required", List.of("command"))));
            if (background) {
                tools.add(new AgentTool("bash_output",
                        "Relit la sortie NOUVELLE (depuis ta dernière lecture) d'une commande lancée "
                                + "en arrière-plan, avec son état (en cours / terminé + code de sortie / "
                                + "arrêté). Donne bash_id, l'identifiant rendu par bash run_in_background.",
                        Map.of("type", "object",
                                "properties", Map.of("bash_id", stringProp),
                                "required", List.of("bash_id"))));
                tools.add(new AgentTool("kill_shell",
                        "Arrête une commande lancée en arrière-plan. Donne shell_id, l'identifiant "
                                + "rendu par bash run_in_background.",
                        Map.of("type", "object",
                                "properties", Map.of("shell_id", stringProp),
                                "required", List.of("shell_id"))));
                // F-308 / SF-308-04 : « tout arrêter ». Arrête TOUTES les commandes de fond du poste
                // d'un coup (arbre de processus compris) pour repartir d'une base saine ; sans argument.
                tools.add(new AgentTool("kill_all_shells",
                        "Arrête TOUTES les commandes lancées en arrière-plan sur ce poste, d'un coup "
                                + "(processus enfants compris), et confirme ce qui a été arrêté. À utiliser "
                                + "quand l'utilisateur dit « arrête tout » / « stoppe tout » pour repartir "
                                + "d'une base saine. Aucun paramètre.",
                        Map.of("type", "object", "properties", Map.of())));
            }
            if (processes) {
                tools.add(fr.claudegateway.runner.process.ProcessToolCatalog.tool());
            }
        }
        // L'exploration est déclarée sur les deux cibles, et seulement si elle est autorisée
        // (F-39 / SF-39-14). Elle absorbe le volume de lecture qui, sinon, remplit le contexte du
        // travail principal.
        if (maxDelegations > 0) {
            tools.add(new AgentTool("explore",
                    "Délègue une exploration en LECTURE SEULE à un agent qui ne voit pas cette "
                            + "conversation : il lit, cherche, et te rend une réponse courte. Utile "
                            + "quand répondre demande de parcourir beaucoup de fichiers dont tu n'as "
                            + "pas besoin ensuite. "
                            // F-149 / SF-149-02 : sortir l'audit lourd de dépôt de la boucle
                            // principale. Factuel (F-119) : `explore` a read_file/grep/glob, la boucle
                            // principale a bash ; déléguer garde le volume de lecture HORS de ce
                            // contexte (seule la conclusion remonte). Préfixe stable → cache F-134.
                            + "Pour LIRE, AUDITER ou COMPRENDRE un dépôt (revue de code ou d'infra), "
                            + "DÉLÈGUE-la ici avec read_file/grep/glob plutôt que de lire fichier par "
                            + "fichier en bash dans la boucle principale : les fichiers lus restent "
                            + "chez l'agent délégué et ne gonflent pas ton contexte — seule sa "
                            + "conclusion te revient. "
                            + "Il ne peut ni écrire, ni exécuter de commande. "
                            // F-39 / SF-39-22, durci par F-148 / SF-148-04 : doctrine de groupement.
                            // Le moteur (SF-39-21) exécute en parallèle les explorations d'un même
                            // tour ; le gain n'apparaît que si le modèle les émet groupées. La consigne
                            // rend le groupement des indépendantes SYSTÉMATIQUE (impératif), sans jamais
                            // grouper une dépendance. Factuel (F-119) : décrit un parallélisme réel.
                            + "Dès que plusieurs questions sont INDÉPENDANTES, groupe-les "
                            + "SYSTÉMATIQUEMENT : émets TOUS leurs appels explore dans le MÊME tour — "
                            + "ils s'exécutent alors en parallèle et tu reçois toutes les réponses "
                            + "ensemble. Ne les étale JAMAIS sur des tours séparés quand rien ne les "
                            + "relie : c'est la première cause de tours inutiles. SEULE exception : une "
                            + "exploration qui a besoin du résultat d'une autre ne se groupe pas — "
                            + "enchaîne-la au tour suivant, une fois la première réponse reçue."
                            + NAMED_AGENT_PARAM_NOTE,
                    Map.of("type", "object",
                            "properties", Map.of("question", stringProp, "path", stringProp, "agent", stringProp),
                            "required", List.of("question"))));
        }
        // La sous-tâche `task` (F-150 / SF-150-02) : le pendant ÉCRIVAIN d'`explore`. Déclarée
        // UNIQUEMENT en cible RUNNER (il faut un poste, un dépôt git et un worktree) et si la
        // délégation est autorisée. La panoplie complète de la sous-boucle est routée vers un
        // worktree git ISOLÉ créé côté runner ; la copie de travail réelle n'est jamais touchée
        // pendant la tâche, et seule la synthèse remonte. Description STABLE (cache F-134).
        if (workspace.isRunnerTarget() && maxDelegations > 0) {
            tools.add(new AgentTool("task",
                    "Délègue une SOUS-TÂCHE qui ÉCRIT ou EXÉCUTE à un agent isolé, dans un worktree "
                            + "git à part (une copie de travail dédiée) : il lit, écrit, édite et "
                            + "lance des commandes SANS toucher ta copie de travail, puis te rend une "
                            + "synthèse courte de ce qu'il a fait. Utilise-le pour un lot de "
                            + "modifications cadré et autonome que tu veux mener à l'écart. "
                            // F-150 / SF-150-04 : doctrine LITTÉRALE et STABLE task vs explore vs bash
                            // (patron SF-149-02, cache F-134 préservé — rien de volatil, à l'identique
                            // à chaque tour). Elle départage les trois voies pour éviter le mauvais outil.
                            + "QUAND CHOISIR : `task` pour ÉCRIRE ou EXÉCUTER une sous-tâche isolée et "
                            + "autonome (un lot de modifications, un refactor cadré, une génération à "
                            + "l'écart) — elle agit dans un worktree isolé, seule sa synthèse revient. "
                            + "`explore` pour seulement LIRE/COMPRENDRE beaucoup de fichiers dont tu "
                            + "n'as pas besoin ensuite (elle ne peut ni écrire ni exécuter). `bash` (et "
                            + "read_file/edit_file/write_file directement) pour AGIR toi-même, ici, dans "
                            + "la boucle principale, sur la copie de travail réelle — quand le travail "
                            + "n'a pas besoin d'être isolé. "
                            + "Donne une consigne précise dans prompt, et éventuellement un chemin de "
                            + "départ dans path. Requiert un projet git ; sinon utilise explore pour lire. "
                            // F-121 / SF-121-14 : sous-tâche en LECTURE SEULE, concurrentiable. La
                            // doctrine de groupement reprend celle d'`explore` (SF-39-22/SF-148-04) :
                            // sans elle, le parallélisme n'apparaît que si le modèle groupe de lui-même.
                            // Littéral STABLE (cache F-134) : rien de volatil n'y entre.
                            + "Si la sous-tâche ne fait que LIRE (audit, revue, inventaire, "
                            + "vérification), passe read_only à true : elle n'obtient alors que les "
                            + "outils de lecture, ne crée aucun worktree, et plusieurs sous-tâches en "
                            + "lecture seule émises dans le MÊME tour s'exécutent EN PARALLÈLE. Groupe "
                            + "donc systématiquement les sous-tâches en lecture seule INDÉPENDANTES "
                            + "dans un même tour, avec tes appels explore. "
                            // F-195 / SF-195-04 : condition STABLE (réglage), cache F-134 préservé.
                            + (taskParallelism >= 2
                                    ? TASK_WRITERS_PARALLEL
                                    : "Une sous-tâche qui ÉCRIT ne se groupe jamais : les mutations "
                                            + "s'exécutent l'une après l'autre.")
                            + NAMED_AGENT_PARAM_NOTE,
                    Map.of("type", "object",
                            "properties", Map.of("prompt", stringProp, "path", stringProp,
                                    "read_only", Map.of("type", "boolean"), "agent", stringProp),
                            "required", List.of("prompt"))));
        }
        // Le plan est déclaré sur les DEUX cibles : c'est un outil d'organisation, pas d'exécution
        // (F-39 / SF-39-13). Rien de ce qu'il fait ne dépend de l'endroit où le code tourne.
        tools.add(new AgentTool("set_plan",
                "Pose ou met à jour ton plan de travail pour ce message. N'établis ou ne mets à jour "
                        + "un plan que si l'utilisateur te demande de planifier ou d'exécuter, ou si tu "
                        + "vas effectivement agir — pas parce que le mot « plan » apparaît dans le "
                        + "message. Envoie la liste COMPLÈTE des étapes à chaque appel : elle remplace "
                        + "la précédente. Marque une seule étape active à la fois, et mets-la à jour dès "
                        + "qu'une étape est terminée. Utile dès que le travail dépasse deux ou trois "
                        + "étapes ; inutile sinon.",
                Map.of("type", "object",
                        "properties", Map.of("steps", Map.of(
                                "type", "array",
                                "items", Map.of("type", "object",
                                        "properties", Map.of(
                                                "title", Map.of("type", "string"),
                                                "status", Map.of("type", "string",
                                                        "enum", List.of("pending", "active", "done"))),
                                        "required", List.of("title")))),
                        "required", List.of("steps"))));
        // Poser des questions structurées à l'utilisateur (F-164 / SF-164-01), parité Claude Code
        // AskUserQuestion. Déclaré sur les DEUX cibles : c'est un outil d'INTERACTION, indépendant de
        // l'endroit où le code tourne. Littéral STABLE (cache F-134) : rien de volatil n'y entre.
        Map<String, Object> boolProp = Map.of("type", "boolean");
        tools.add(new AgentTool("demander",
                "Pose à l'utilisateur 1 à 4 QUESTIONS structurées et ATTENDS ses réponses avant de "
                        + "continuer (le tour se met en pause). Chaque question porte : header (court "
                        + "intitulé), question (le texte), multiSelect (true = plusieurs choix "
                        + "possibles, défaut false), et options (1 à 8) — chacune avec label, "
                        + "description (facultative) et recommended (au plus UNE option recommandée par "
                        + "question). N'ajoute PAS d'option « autre » : une réponse libre est TOUJOURS "
                        + "offerte automatiquement. Tu peux rappeler « demander » PLUSIEURS FOIS dans le "
                        + "même tour : pose une question, lis la réponse, raisonne, repose-en une autre. "
                        + "N'utilise « demander » QUE si tu es vraiment bloqué sur une décision qui "
                        + "appartient à l'utilisateur ; sinon, décide et avance.",
                Map.of("type", "object",
                        "properties", Map.of("questions", Map.of(
                                "type", "array",
                                "items", Map.of("type", "object",
                                        "properties", new java.util.LinkedHashMap<>(Map.of(
                                                "header", stringProp,
                                                "question", stringProp,
                                                "multiSelect", boolProp,
                                                "options", Map.of(
                                                        "type", "array",
                                                        "items", Map.of("type", "object",
                                                                "properties", new java.util.LinkedHashMap<>(Map.of(
                                                                        "label", stringProp,
                                                                        "description", stringProp,
                                                                        "recommended", boolProp)),
                                                                "required", List.of("label"))))),
                                        "required", List.of("question", "options")))),
                        "required", List.of("questions"))));
        // Rappel à la demande (F-162 / SF-162-01) : déclaré sur les DEUX cibles — il fouille NOTRE
        // historique de conversation (atelier_messages), pas la machine ni le stockage du projet.
        // Indépendant de la cible d'exécution : c'est une capacité de gateway (recherche + relais).
        tools.add(new AgentTool("recall",
                "Cherche dans l'HISTORIQUE de CETTE conversation et te rend seulement les extraits "
                        + "pertinents (chacun avec son numéro de tour et sa date). Appelle-le quand il te "
                        + "manque un détail d'un échange antérieur qui n'est plus dans le contexte courant "
                        + "— une décision, un chiffre, un nom, une consigne donnés plus tôt et que tu ne "
                        + "retrouves plus. Il porte sur TOUT le fil, y compris les tours résumés, repliés, "
                        + "ou d'avant un « Nouveau départ ». La recherche se fait PAR LE SENS quand c'est "
                        + "disponible (une reformulation retrouve le passage même sans le mot exact) et "
                        + "retombe sinon sur le mot-clé : tu peux donc décrire ce que tu cherches en "
                        + "langage naturel, ou donner un terme précis. Il ne lit ni les fichiers ni le web "
                        + "— pour cela, utilise read_file, grep ou explore."
                        // F-178 / SF-178-01 (D1) : au terminal du poste SEULEMENT, la portée « poste »
                        // (texte fixe : condition stable par workspace, cache F-134 préservé).
                        + (workspace.isHostTerminal() ? RECALL_HOST_SCOPE_NOTE : ""),
                Map.of("type", "object",
                        "properties", workspace.isHostTerminal()
                                ? Map.of("query", stringProp, RECALL_SCOPE_ARG, Map.of("type", "string",
                                        "enum", List.of(RECALL_SCOPE_THREAD, RECALL_SCOPE_HOST),
                                        "description", "« fil » (défaut) : cette conversation ; « poste » : "
                                                + "les conversations de TOUS les sujets de ce poste."))
                                : Map.of("query", stringProp),
                        "required", List.of("query"))));
        // La carte du poste (F-174 / SF-174-05, D8) : interrogée côté gateway, sur l'index. Offerte
        // seulement là où il y a un poste réel et l'index allumé — condition stable d'un tour à l'autre.
        if (hostKnowledge.mapSearchAvailable(userId, workspace.getId())) {
            tools.add(MAP_SEARCH_TOOL);
        }
        // Créer un sujet à la racine (F-141 / SF-141-03) : UNIQUEMENT au terminal du poste, là où
        // l'on aiguille (SF-141-02). L'outil crée un dossier-projet sous la racine et hérite la
        // gouvernance par le chemin de création EXISTANT (WorkspaceService.openOnHost →
        // WorkspaceCreatedEvent → dépôt idempotent CREATE_ONLY) — jamais un semis dupliqué, jamais un
        // écrasement.
        if (workspace.isHostTerminal()) {
            tools.add(new AgentTool("create_subject",
                    "Crée un NOUVEAU sujet (un dossier sous la racine du poste) et y fait HÉRITER la "
                            + "gouvernance (STATE.md, PLAN-ACTION.md, skills), comme un projet créé par "
                            + "l'écran. À n'utiliser qu'APRÈS validation de l'utilisateur au terminal du "
                            + "poste (voir la consigne d'aiguillage). Ne crée rien d'autre : dépose "
                            + "ensuite l'information dans le sujet avec write_file. Un sujet déjà "
                            + "existant n'est jamais écrasé.",
                    Map.of("type", "object",
                            "properties", Map.of("name", Map.of("type", "string",
                                    "description", "Nom du dossier du sujet, sous la racine du poste "
                                            + "(ex. « data-platform »).")),
                            "required", List.of("name"))));
        }
        // Charger un skill du client par son nom (F-177 / SF-177-03) : partout sauf au terminal Teams.
        if (skillCatalog != null && !workspace.isTeamsTerminal()) {
            tools.add(new AgentTool(SKILL_TOOL_NAME,
                    "Charge le mode d'emploi complet d'un skill du client (celui du sujet, sinon celui du "
                            + "poste) par son nom ; sans nom (ou nom inconnu), rend la liste des skills "
                            + "disponibles. Utilise-le au moment où un skill sert, plutôt que de deviner son contenu.",
                    Map.of("type", "object",
                            "properties", Map.of(
                                    "nom", Map.of("type", "string",
                                            "description", "Nom du skill (ex. « ticket-jira »), sans le /.")),
                            "required", List.of())));
        }
        // Proposer une règle, un skill ou un gabarit (F-177 / SF-177-02) : partout sauf au terminal Teams.
        // Stable pour un workspace donné (la liste des outils fait partie du préfixe de cache).
        if (governanceProposals != null && !workspace.isTeamsTerminal()) {
            tools.add(new AgentTool(GOVERNANCE_PROPOSE_TOOL_NAME,
                    "Propose une règle durable, un skill ou un gabarit pour la gouvernance du client. N'ÉCRIT "
                            + "RIEN : pose une carte avec le diff ; l'utilisateur valide d'un clic [Appliquer]. "
                            + "REGLE = section « ## <nom> » de GOUVERNANCE.md ; SKILL = .claude/skills/<nom>.md "
                            + "(mode d'emploi complet) ; GABARIT = .claude/gabarits/<nom>.md ; AGENT = "
                            + ".claude/agents/<nom>.md (agent nommé : entête description/outils/modele, puis sa "
                            + "consigne). portee POSTE = "
                            + "racine du poste (vaut dans tous ses sujets) ; SUJET = ce sujet seulement ; COMPTE "
                            + "(REGLE seulement) = tous les postes de l'utilisateur, rangée côté passerelle.",
                    Map.of("type", "object",
                            "properties", Map.of(
                                    "type", Map.of("type", "string", "enum",
                                            List.of("REGLE", "SKILL", "GABARIT", "AGENT")),
                                    "portee", Map.of("type", "string", "enum", List.of("POSTE", "SUJET", "COMPTE")),
                                    "nom", Map.of("type", "string",
                                            "description", "Titre de la règle, ou nom du skill/gabarit/agent "
                                                    + "(ex. « ticket-jira »)."),
                                    "contenu", Map.of("type", "string",
                                            "description", "Texte de la règle, ou contenu complet du "
                                                    + "skill/gabarit/agent (markdown)."),
                                    "raison", Map.of("type", "string",
                                            "description", "Pourquoi, en une phrase (montrée à l'utilisateur).")),
                            "required", List.of("type", "portee", "nom", "contenu"))));
        }
        // Signaler un besoin de l'application (F-205 / SF-205-01) : administrateur, hors terminal Teams.
        // Stable pour un couple (utilisateur, terminal) : préfixe de cache préservé.
        if (appRequestsOffered(userId, workspace)) {
            tools.add(new AgentTool(APP_REQUEST_TOOL_NAME,
                    "Propose d'enregistrer un bug ou une évolution DE L'APPLICATION elle-même (pas du projet "
                            + "de l'utilisateur) au registre des besoins — ou, avec complete, de COMPLÉTER un "
                            + "besoin déjà enregistré. N'ENREGISTRE RIEN : pose une carte [Enregistrer] [Non] ; "
                            + "au clic, le besoin (ou le complément) et ses pièces sont rangés pour être cadrés "
                            + "plus tard. Type COMMANDE : quand l'utilisateur dit en substance « enregistre une "
                            + "commande pour Claude Code : … » (lancer des bancs, implémenter, tester…), "
                            + "description = le texte de la commande MOT POUR MOT, sans rien reformuler ni "
                            + "résumer ; ta compréhension éventuelle va dans reformulation ; titre facultatif. "
                            + "Claude Code l'exécutera telle quelle à son prochain démarrage.",
                    Map.of("type", "object",
                            "properties", Map.of(
                                    "type", Map.of("type", "string", "enum",
                                            List.of("BUG", "EVOLUTION", "COMMANDE")),
                                    "titre", Map.of("type", "string",
                                            "description", "Titre court (200 caractères au plus) ; facultatif "
                                                    + "pour une COMMANDE."),
                                    "description", Map.of("type", "string",
                                            "description", "Les mots de l'utilisateur, tels quels."),
                                    "reformulation", Map.of("type", "string",
                                            "description", "Ta reformulation du besoin, précise et vérifiable."),
                                    "contexte", Map.of("type", "string",
                                            "description", "Ce qui a été observé : écran, étapes, message "
                                                    + "d'erreur, poste."),
                                    "pieces", Map.of("type", "array", "items", Map.of("type", "string"),
                                            "description", "Chemins des fichiers déposés dans ce terminal "
                                                    + "(captures, photos, vidéos), 10 au plus."),
                                    "complete", Map.of("type", "string",
                                            "description", "Pour compléter un besoin déjà signalé (enregistré, ou carte pas encore enregistrée) : son "
                                                    + "identifiant, ou son titre. type et titre sont alors "
                                                    + "hérités (facultatifs).")),
                            "required", List.of("description"))));
        }
        // Ouvrir le sujet d'un « go » (F-179 / SF-179-01) : UNIQUEMENT au terminal du poste, là où l'on
        // aiguille. Pose le bloc de passation ; l'écran ouvre le sujet avec la phrase déposée, non envoyée.
        if (workspace.isHostTerminal()) {
            tools.add(new AgentTool(OPEN_SUBJECT_TOOL_NAME,
                    "Passe la main à un sujet du poste APRÈS le « go » de l'utilisateur : l'écran ouvrira "
                            + "le terminal de ce sujet avec ta phrase de démarrage DÉPOSÉE dans la saisie "
                            + "(jamais envoyée — l'utilisateur valide). Mets d'abord à jour les fichiers du "
                            + "sujet (STATE.md, PLAN-ACTION.md). `sujet` : l'id rendu par create_subject, ou "
                            + "le nom du dossier du sujet. `phrase` : la phrase de démarrage, courte et "
                            + "autonome (le sujet ne voit pas cette conversation).",
                    Map.of("type", "object",
                            "properties", Map.of(
                                    "sujet", Map.of("type", "string",
                                            "description", "Id du sujet (rendu par create_subject) ou nom "
                                                    + "de son dossier sous la racine du poste."),
                                    "phrase", Map.of("type", "string",
                                            "description", "Phrase de démarrage déposée dans la saisie "
                                                    + "du sujet.")),
                            "required", List.of("sujet", "phrase"))));
        }
        // Reclasser un fait mal rangé (F-141 / SF-141-04) : au terminal du poste, déplacer une entrée
        // durable d'un sujet vers un autre (ou racine↔projet) en UN geste, avec trace. Réutilise
        // l'écriture des cartes existante (GovernanceHostFiles, outils runner existants).
        if (workspace.isHostTerminal() && governanceHostFiles != null) {
            tools.add(new AgentTool("reclass_entry",
                    "Déplace un fait durable mal rangé d'une carte vers une autre (d'un sujet à un "
                            + "autre, ou racine↔projet), en un seul geste et avec trace. Donne le "
                            + "fichier source (`from`), le fichier destination (`to`), tous deux "
                            + "relatifs à la racine du poste (ex. « lzi/PLAN-ACTION.md », "
                            + "« data-platform/PLAN-ACTION.md », « plateformes.md »), et le texte "
                            + "EXACT de la ligne à déplacer (`entry`). Le fait est d'abord ajouté à la "
                            + "destination, puis retiré de la source, pour ne jamais le perdre.",
                    Map.of("type", "object",
                            "properties", Map.of(
                                    "from", stringProp,
                                    "to", stringProp,
                                    "entry", stringProp),
                            "required", List.of("from", "to", "entry"))));
        }
        // F-178 : les lectures du terminal du poste (état des sujets…), au terminal du poste seulement.
        if (posteToolCatalog != null) {
            tools.addAll(posteToolCatalog.toolsFor(userId, workspace));
        }
        // F-292 : gérer les sujets depuis le terminal du poste (corbeille, renommer, périmètre…).
        if (subjectToolCatalog != null && subjectToolExecutor != null) {
            tools.addAll(subjectToolCatalog.toolsFor(userId, workspace));
        }
        // Le volet Teams, en dernier : ce qui précède est la panoplie de tout terminal, ce qui suit
        // n'existe que là où Teams a été payé ET où l'on est dans SON terminal (F-89 / SF-89-01).
        tools.addAll(teamsToolCatalog.toolsFor(userId, workspace));
        // Le Radar du client (F-104 / SF-104-01) : seulement dans le terminal Teams d'un poste suivi par la
        // Vigie, et avec le droit Vigie. La règle vit dans RadarToolCatalog, à un seul endroit.
        tools.addAll(radarToolCatalog.toolsFor(userId, workspace));
        // Le courriel du client (F-110 / SF-110-02) : dans tout terminal d'un poste, avec la Forge ou la Vigie.
        // La garde et le destinataire vivent dans ClientMailTool.
        if (clientMailTool != null) {
            clientMailTool.toolFor(userId, workspace).ifPresent(tools::add);
        }
        // Les pages (F-109 / SF-109-02) : sur un poste, avec le droit de l'espace du terminal. La règle vit
        // dans PageToolCatalog, à un seul endroit.
        tools.addAll(pageToolCatalog.toolsFor(userId, workspace));
        // F-213 / SF-213-01 : video_publier et audio_publier, même garde d'espace que les pages, cible poste.
        tools.addAll(videoToolCatalog.toolsFor(userId, workspace));
        // F-215 / SF-215-01 : voix_off, même garde que video_publier + coupe-circuit de la voix.
        tools.addAll(speechToolCatalog.toolsFor(userId, workspace));
        // F-129 / SF-129-02 : l'outil presentation_publish, sous la même garde d'espace que les pages.
        tools.addAll(presentationToolCatalog.toolsFor(userId, workspace));
        // F-142 / SF-142-04 : l'outil de génération d'images décoratives, sous la même garde d'espace.
        tools.addAll(imageToolCatalog.toolsFor(userId, workspace));
        // F-142 / SF-142-06 : le rendu de diagrammes, côté gateway — aucune installation chez le client.
        tools.addAll(diagramToolCatalog.toolsFor(userId, workspace));
        // F-129 / SF-129-05 : la construction du .pptx, côté gateway, pour la même raison.
        tools.addAll(deckToolCatalog.toolsFor(userId, workspace));
        // F-129 / SF-129-07 : le .docx et le .xlsx, même moteur, même raison.
        tools.addAll(officeToolCatalog.toolsFor(userId, workspace));
        // F-297 / SF-297-01 : lire et modifier un classeur EXISTANT, sans rien installer sur le poste.
        if (spreadsheetEditToolExecutor != null && spreadsheetEditToolCatalog != null) {
            tools.addAll(spreadsheetEditToolCatalog.toolsFor(userId, workspace));
        }
        // F-154 / SF-154-02 : inscrire une action que l'utilisateur SEUL peut faire, pour qu'elle
        // survive au tour. Sous la même garde d'espace que les autres outils de la gateway.
        // F-176 : les outils du parcours du sujet, sous la même garde d'espace.
        if (journeyToolExecutor != null) {
            tools.addAll(journeyToolCatalog.toolsFor(userId, workspace));
        }
        if (terminalActionToolExecutor != null) {
            tools.addAll(terminalActionToolCatalog.toolsFor(userId, workspace));
        }
        // F-183 / SF-183-01 : proposer une routine, dans le terminal d'un sujet sur poste seulement.
        if (routineToolExecutor != null && routineToolCatalog != null) {
            tools.addAll(routineToolCatalog.toolsFor(userId, workspace));
        }
        // F-230 / SF-230-01 : poser une veille Jarvis, sous la même garde que les routines.
        if (watchToolExecutor != null && watchToolCatalog != null) {
            tools.addAll(watchToolCatalog.toolsFor(userId, workspace));
        }
        // F-275 / SF-275-02 : ranger les actions rapides du bouton de la saisie — tout terminal hors Teams et fil Jarvis.
        if (quickActionToolExecutor != null && quickActionToolCatalog != null) {
            tools.addAll(quickActionToolCatalog.toolsFor(userId, workspace));
        }
        // F-242 / SF-242-05 (D11) : le courrier du PO, dans le SEUL fil Jarvis et avec une boîte reliée ; jamais dans
        // le terminal d'un sujet. Définitions figées : la liste du fil reste identique d'un tour à l'autre.
        // F-243 / SF-243-03 (D5) : poser un rendez-vous dans l'agenda pro, dans le SEUL fil Jarvis, client configuré.
        // F-288 / SF-288-03 : courrier puis agenda, dans cet ordre, via le port.
        if (jarvis != null) {
            tools.addAll(jarvis.tools(userId, workspace));
        }
        // F-210 / SF-210-01 : découper un message en questions et en suivre l'avancement — dans tout
        // terminal, sans garde (rien n'est écrit). Définitions littérales stables, en dernier.
        tools.addAll(fr.claudegateway.atelier.questions.QuestionToolCatalog.tools());
        return List.copyOf(tools);
    }

    /**
     * Outils fichiers déclarés au modèle (F-39 / SF-39-05, décision D4 du cadrage).
     *
     * <p>Quand {@code bash} est disponible — cible {@code RUNNER} — {@code list_files} et
     * {@code search_files} ne sont <b>pas</b> déclarés : {@code ls}, {@code find} et {@code grep -n}
     * font strictement mieux (filtres, profondeur, expressions régulières, numéros de ligne), et
     * l'usage réel mesuré est déjà à 95 % de {@code bash}. Deux définitions de moins, ce sont deux
     * définitions qu'on ne paie plus à chaque itération dans le préfixe caché.</p>
     *
     * <p>En cible {@code SANDBOX}, elles restent : il n'y a pas de {@code bash} là-bas, et les
     * retirer priverait le modèle de tout moyen d'explorer sans rien lui donner en échange
     * (décision D1 de la subfeature). Leur sort suit celui de la cible elle-même, en SF-39-16.</p>
     */
    private List<AgentTool> fileTools(Map<String, Object> stringProp, boolean bashAvailable) {
        List<AgentTool> tools = new ArrayList<>();
        if (!bashAvailable) {
            tools.add(new AgentTool("list_files", "Liste tous les fichiers du projet (chemins relatifs).",
                    Map.of("type", "object", "properties", Map.of())));
        }
        Map<String, Object> intProp = Map.of("type", "integer");
        tools.add(new AgentTool("read_file",
                "Lit un fichier du projet en lignes numérotées. Pagine avec offset (première ligne, "
                        + "1 par défaut) et limit (2000 au plus).",
                Map.of("type", "object",
                        "properties", Map.of("path", stringProp, "offset", intProp, "limit", intProp),
                        "required", List.of("path"))));
        tools.add(new AgentTool("write_file",
                "Écrit un fichier du projet en ÉCRASANT tout son contenu. Pour modifier un fichier "
                        + "existant, préfère edit_file : write_file remplace le fichier entier et perd "
                        + "ce que tu n'as pas réécrit.",
                Map.of("type", "object",
                        "properties", Map.of("path", stringProp, "content", stringProp),
                        "required", List.of("path", "content"))));
        tools.add(new AgentTool("edit_file",
                "Remplace un passage exact dans un fichier du projet. Copie old_string EXACTEMENT tel "
                        + "qu'il apparaît, indentation et espaces compris ; lis le fichier avant de "
                        + "l'éditer. old_string doit être unique, sinon passe replace_all à true. En "
                        + "cas d'échec, relis le fichier avant de réessayer. À préférer à write_file "
                        + "pour modifier un fichier.",
                Map.of("type", "object",
                        "properties", Map.of("path", stringProp, "old_string", stringProp,
                                "new_string", stringProp, "replace_all", Map.of("type", "boolean")),
                        "required", List.of("path", "old_string", "new_string"))));
        // MultiEdit (F-121 / SF-121-06) : plusieurs remplacements exacts sur UN fichier, en une seule
        // lecture+écriture et de façon ATOMIQUE (tout-ou-rien). Déclaré sur les DEUX cibles, comme
        // edit_file. Réutilise le moteur de remplacement d'edit_file (AtelierFileText) — même
        // fiabilité, aucune expression régulière, aucun nouvel outil côté runner.
        tools.add(new AgentTool("multi_edit",
                "Applique PLUSIEURS remplacements exacts à UN fichier, de façon ATOMIQUE : soit tous "
                        + "réussissent, soit AUCUN n'est écrit. edits est un tableau d'objets "
                        + "{old_string, new_string, replace_all}, appliqués DANS L'ORDRE — chaque "
                        + "édition voit le résultat de la précédente. Copie chaque old_string "
                        + "EXACTEMENT (indentation et espaces compris) ; il doit être unique dans "
                        + "l'état courant du fichier, sinon passe replace_all à true pour cette "
                        + "édition. Si une seule édition échoue, le fichier n'est pas modifié : relis-le "
                        + "avant de réessayer. Préfère multi_edit à plusieurs edit_file sur le même fichier.",
                Map.of("type", "object",
                        "properties", Map.of("path", stringProp,
                                "edits", Map.of("type", "array",
                                        "items", Map.of("type", "object",
                                                "properties", Map.of("old_string", stringProp,
                                                        "new_string", stringProp,
                                                        "replace_all", Map.of("type", "boolean")),
                                                "required", List.of("old_string", "new_string")))),
                        "required", List.of("path", "edits"))));
        if (!bashAvailable) {
            tools.add(new AgentTool("search_files", "Recherche une chaîne dans les fichiers du projet.",
                    Map.of("type", "object", "properties", Map.of("query", stringProp),
                            "required", List.of("query"))));
        }
        // Grep et Glob (F-121 / SF-121-01) : déclarés sur les DEUX cibles, indépendamment de bash. Ce
        // sont les outils d'investigation de première classe — un vrai grep par regex (au lieu de la
        // sous-chaîne de search_files, et sans dépendre du shell du poste) et un glob trié par date.
        Map<String, Object> boolProp = Map.of("type", "boolean");
        tools.add(new AgentTool("grep",
                "Cherche une EXPRESSION RÉGULIÈRE dans les fichiers du projet, en un appel. "
                        + "pattern (requis) est une regex. Options : path (limite la recherche à un "
                        + "sous-dossier), include (motif de nom de fichier, ex. \"*.java\" ou "
                        + "\"src/**/*.ts\"), ignore_case, output_mode (\"content\" par défaut = lignes "
                        + "au format chemin:ligne: texte ; \"files_with_matches\" = chemins seuls ; "
                        + "\"count\" = nombre par fichier), et before/after/context pour les lignes "
                        + "voisines (-B/-A/-C). Préfère grep à bash pour chercher : c'est plus rapide "
                        + "et indépendant du shell.",
                Map.of("type", "object",
                        "properties", new java.util.LinkedHashMap<>(Map.of(
                                "pattern", stringProp, "path", stringProp, "include", stringProp,
                                "ignore_case", boolProp, "output_mode", stringProp,
                                "before", intProp, "after", intProp, "context", intProp)),
                        "required", List.of("pattern"))));
        tools.add(new AgentTool("glob",
                "Liste les fichiers du projet dont le chemin correspond à un motif glob (ex. "
                        + "\"**/*.java\", \"src/**/*.ts\"), triés du plus récemment modifié au plus "
                        + "ancien. Option path pour limiter à un sous-dossier. Utile pour trouver des "
                        + "fichiers par nom ou extension sans lister tout le projet.",
                Map.of("type", "object",
                        "properties", Map.of("pattern", stringProp, "path", stringProp),
                        "required", List.of("pattern"))));
        return List.copyOf(tools);
    }

    /**
     * Panoplie de la sous-boucle d'exploration (F-39 / SF-39-20) : {@code list_files},
     * {@code read_file}, {@code search_files} — <b>les mêmes sur les deux cibles</b> (décision D2).
     *
     * <p>Elle ne dépend <b>pas</b> du workspace, et c'est tout le correctif. La version précédente
     * filtrait la panoplie du travail principal ; en cible {@code RUNNER}, où SF-39-05 a retiré
     * {@code list_files} et {@code search_files} au profit de {@code bash} — que l'exploration n'a
     * pas le droit d'appeler (D2 de SF-39-14, la porte de confirmation) —, il n'en restait
     * qu'un. La sous-boucle pouvait lire un chemin qu'on lui donnait, jamais en trouver un.</p>
     *
     * <p>Les définitions sont reprises de {@link #fileTools} plutôt que réécrites : la sous-boucle
     * doit lire un fichier exactement comme le travail principal — pagination comprise
     * (SF-39-06) —, et deux descriptions à maintenir en parallèle finiraient par diverger.
     * {@code bashAvailable} est passé à {@code false} parce que la sous-boucle n'a jamais de
     * {@code bash} : ce n'est pas la cible qu'on décrit ici, c'est elle.</p>
     */
    private List<AgentTool> explorationTools() {
        return fileTools(Map.of("type", "string"), false).stream()
                .filter(tool -> READ_ONLY_TOOLS.contains(tool.name()))
                .toList();
    }

    /**
     * Consigne système : conventions du projet (CLAUDE.md) + skills + rôle de l'agent.
     *
     * <p>Les lectures passent par la <b>cible d'exécution</b> du workspace (F-38 / SF-38-05). En cible
     * {@code RUNNER}, le stockage objet est vide : lire là-bas enverrait une consigne sans les
     * conventions du projet, <b>en silence</b> (les lectures optionnelles avalent l'erreur). C'est
     * exactement la panne qu'on ne verrait pas.</p>
     */
    /**
     * Résultat de la construction du prompt (F-171 / SF-171-01) : le préfixe <b>système</b>, devenu
     * byte-stable d'un tour à l'autre, et le <b>contexte volatil du sujet</b> (état courant
     * {@code STATE.md}/{@code PLAN-ACTION.md} + catalogue de skills issu de l'arborescence) qui en a
     * été <b>déplacé vers le MESSAGE</b> du tour.
     *
     * <p><b>Pourquoi.</b> Sur opus-5, le cache fonctionne par <b>préfixe</b> : dès qu'un octet du bloc
     * système change, tout l'historique qui suit est <b>réécrit</b> (≈ 20× le prix d'une relecture).
     * Or STATE/PLAN et l'arborescence sont réécrits à chaque tour (`refreshAfterTurn`) : les laisser
     * dans le système cassait le cache à chaque demande (cache_write = 71 % de la facture). Déplacés
     * dans le message — <b>sous le dernier breakpoint</b>, exactement comme les faits datés
     * (`factsFor`), la conclusion rappelée (`recall`) et le plan reporté (`carriedPlanNote`) —, le
     * préfixe système redevient stable et l'historique repasse en cache-READ (F-134).</p>
     *
     * <p><b>Déplacer ≠ retirer</b> : le modèle voit exactement le même contenu (mêmes octets, mêmes
     * en-têtes), à un autre endroit. {@code subjectContext} est vide quand il n'y a rien à injecter
     * (racine du poste sans sujet, pas de STATE/PLAN ni de skills).</p>
     */
    record PromptBuild(String system, String subjectContext, int sharedPrefixChars, int directivesChars) {

        /** Sans partie commune connue : un seul bloc de cache (forme d'avant F-301). */
        PromptBuild(String system, String subjectContext) {
            this(system, subjectContext, 0, system.length());
        }
    }

    /**
     * F-240 / SF-240-02 (D12) — la consigne système <b>réelle</b> du terminal pour un sujet du compte (mode ACT), telle
     * qu'un tour la recevrait : le banc de la parole juge la forme de la réponse d'Opus avec elle. 404 si le sujet
     * n'est pas au compte (isolation, toujours en premier). Lecture seule.
     */
    public String terminalSystemPrompt(UUID userId, UUID workspaceId) {
        Workspace workspace = workspaceService.requireOwned(userId, workspaceId);
        return buildSystemPrompt(userId, workspace, AgentTurnMode.ACT);
    }

    /** Consigne système du tour en mode {@link AgentTurnMode#ACT} — forme historique conservée. */
    String buildSystemPrompt(UUID userId, Workspace workspace) {
        return buildSystemPrompt(userId, workspace, AgentTurnMode.ACT);
    }

    /**
     * Consigne système seule — enveloppe historique conservée pour les appelants et tests qui ne
     * veulent que le préfixe (F-171 / SF-171-01 : le contexte volatil du sujet voyage désormais dans
     * le message, via {@link #buildPrompt}).
     */
    String buildSystemPrompt(UUID userId, Workspace workspace, AgentTurnMode mode) {
        return buildPrompt(userId, workspace, mode).system();
    }

    PromptBuild buildPrompt(UUID userId, Workspace workspace, AgentTurnMode mode) {
        StringBuilder system = new StringBuilder();
        // F-148 / SF-148-02 : un profil métier actif (F-138) REMPLACE l'amorce de rôle générique au
        // lieu de rejoindre le bloc de règles plus bas — le bon cadre est ainsi lu dès la 1re phrase.
        // Sans profil actif, l'amorce générique est rendue à l'octet près. La phrase de rôle est stable
        // par session (le profil actif ne change pas d'un tour à l'autre) : aucune volatilité de préfixe
        // n'est introduite, le cache (F-134) tient. Le reste de l'amorce — opérationnel, propre à la
        // cible — et toutes les doctrines qui suivent restent inchangés (garde-fou F-138).
        String profileRole = activeProfileRole(userId, workspace);
        // L'énoncé du rôle suit l'outillage réellement déclaré (SF-39-05) : annoncer des outils qui
        // n'existent pas dans ce projet ne produirait que des appels perdus.
        if (workspace.isRunnerTarget()) {
            // La syntaxe d'exploration suit l'interpréteur que le runner a élu et déclaré
            // (F-38 / SF-38-27). Dicter `ls`/`find`/`grep -n` à un poste qui n'a que `cmd.exe`
            // faisait échouer chaque exploration — et sur cette cible, bash est le SEUL moyen
            // d'explorer, puisque list_files et search_files n'y sont pas déclarés (SF-39-05).
            system.append(profileRole != null ? profileRole + " "
                    : "Tu es un assistant de développement qui travaille sur le projet de l'utilisateur, "
                            + "sur sa machine. ")
                    .append(RunnerShell.resolve(runnerHostService.declaredShell(workspace.getHostId()))
                            .explorationGuidance())
                    .append(" Utilise read_file pour lire un fichier que tu vas ")
                    .append("utiliser, et write_file pour l'écrire. Ne fais aucune supposition sur un fichier ")
                    .append("sans l'avoir lu. Après une modification, résume clairement ce que tu as changé.\n\n");
        } else {
            system.append(profileRole != null ? profileRole + " "
                    : "Tu es un assistant de développement qui travaille sur le projet de l'utilisateur, "
                            + "dans un espace de travail hébergé. ")
                    .append("Utilise les outils fournis (list_files, read_file, ")
                    .append("write_file, search_files) pour lire et modifier les fichiers du projet. ")
                    .append("Ne fais aucune supposition sur un fichier sans l'avoir lu. Après une modification, ")
                    .append("résume clairement ce que tu as changé.\n\n");
        }

        // Bloc « Environnement » (F-121 / SF-121-21) : F-301 / SF-301-01 l'a DÉPLACÉ plus bas, après les parties
        // communes aux terminaux d'un poste (voir `sharedPrefix`) — il porte le répertoire et l'état git du SUJET, et
        // placé ici il rendait toute la consigne propre au terminal.

        // Discipline d'investigation (F-119 / SF-119-02) : ajoutée sur les DEUX cibles, juste après le
        // rôle — c'est ce qui pousse l'agent à se vérifier avant d'affirmer, plutôt que d'improviser
        // et de se rattraper au tour suivant. Placée en tête, elle survit à la coupe SYSTEM_MAX_CHARS.
        //
        // F-121 / SF-121-12 : la bannière « Méthode de travail » ouvre ici la section qui dit COMMENT
        // travailler (investigation + retenue). Elle ne déplace rien : l'ordre des blocs est celui
        // d'avant, à l'octet près.
        system.append(SECTION_METHOD);
        system.append(INVESTIGATION_DISCIPLINE);

        // Doctrine de retenue (F-120 / SF-120-01) : « réponds d'abord, agis sur demande », sur les DEUX
        // cibles, juste après la discipline d'investigation — les deux vivent en tête du préfixe stable.
        // La discipline dit COMMENT vérifier quand on agit ; la doctrine dit QUAND agir : une question
        // reçoit une réponse, pas une mutation non demandée.
        system.append(RESTRAINT_DOCTRINE);

        // Plusieurs sujets à la fois (F-195 / SF-195-01) : sur TOUTES les cibles, dans la section
        // « Méthode de travail », juste après la retenue — décomposer, paralléliser l'indépendant, et
        // une interjection s'AJOUTE au lieu de remplacer. Littéral stable : cache F-134 préservé.
        system.append(MULTI_SUBJECT_DOCTRINE);

        // Style de réponse (F-121 / SF-121-03) : sur les DEUX cibles, en tête du préfixe stable, aux
        // côtés de la discipline (SF-119-02) et de la doctrine (SF-120-01) — la concision orientée
        // terminal existait dans la sous-boucle explore, elle devient une règle du travail principal.
        //
        // F-121 / SF-121-12 : la bannière « Style de réponse » ouvre ici la section qui dit SOUS QUELLE
        // FORME répondre — style terminal, carte silencieuse, balisage de l'essentiel, conseil qui
        // tranche, annonce de destination, aiguillage, consigne de mode. Ordre inchangé.
        system.append(SECTION_STYLE);
        system.append(RESPONSE_STYLE);

        // Silence de la tenue de carte (F-125 / SF-125-01) : sur les DEUX cibles, en tête du préfixe
        // stable, aux côtés des trois consignes ci-dessus. La carte se tient en coulisse ; elle ne se
        // raconte jamais dans la réponse, et aucun terme de plomberie n'y apparaît.
        system.append(CARD_SILENCE_DOCTRINE);

        // Balisage de la réponse essentielle (F-126 / SF-126-01) : sur les DEUX cibles, en tête du
        // préfixe stable, à la suite des consignes ci-dessus. Prolonge « réponds d'abord » (SF-120-01)
        // et le style (SF-121-03) : l'essentiel est la réponse directe et courte, balisée pour que le
        // frontend la mette en avant ; le marqueur ne collisionne pas avec le strip fin-de-tour (F-125).
        system.append(ESSENTIAL_ANSWER_DOCTRINE);

        // Conseil / décision : tranche, ne range pas (F-125 / SF-125-05) : sur les DEUX cibles, à la
        // suite des consignes ci-dessus. Prolonge la carte silencieuse (SF-125-01) et le balisage de
        // l'essentiel (SF-126-01) sans les écraser : sur une question de conseil, l'agent prend
        // position et balise l'essentiel même court, et ne répond jamais par un statut de rangement.
        system.append(ADVICE_DECISION_DOCTRINE);

        // Questions structurées (F-164 / SF-164-01) : sur les DEUX cibles, à la suite des doctrines de
        // conseil/décision. Apprend au modèle la règle par défaut obligatoire (toute question à réponses
        // proposables passe par « demander », jamais la prose), le signal de déclenchement manuel, et la
        // discipline anti-spam. Littéral stable : cache de prompt préservé (F-134).
        system.append(ASK_QUESTION_DOCTRINE);

        // Décider par défaut et avancer (F-167 / SF-167-01) : sur les DEUX cibles, sans condition, juste
        // après ASK_QUESTION_DOCTRINE — c'est son complément. F-164 dit QUAND demander ; F-167 dit QUAND
        // NE PAS demander : sur un choix faible enjeu / réversible, choisir un défaut, l'annoncer et
        // avancer. Garde-fou (justesse avant coût) : sur l'irréversible / sensible (MR/PR, prod,
        // suppression, envoi, dépense…), décider-par-défaut INTERDIT → question structurée (« demander »).
        // Scope universel comme F-164 (l'outil « demander » est universel, le choix est agnostique de la
        // cible). Littéral stable, strictement additif : cache de prompt préservé (F-134).
        system.append(DECIDE_BY_DEFAULT_DOCTRINE);

        // Vérifier avant de conclure (F-168 / SF-168-01) : sur TOUTES les cibles, sans condition, juste
        // après DECIDE_BY_DEFAULT_DOCTRINE — elle complète l'axe demander (F-164) ↔ décider (F-167) ↔
        // prouver (F-168). Installe un critère d'arrêt fondé sur la PREUVE : trancher tout état factuel
        // par une vérification live (jamais une note/déduction), distinguer « mesuré » vs « supposé »,
        // franchir la PORTE AVANT DÉLÉGATION (puis-je répondre depuis repo/cluster/state/logs/carte ?
        // sinon nommer le blocage précis), falsifier sa 1re hypothèse, et étiqueter « INCOMPLET » une
        // investigation interrompue (surtout au plafond). Garde-fou frugalité : l'exhaustivité porte sur
        // les affirmations d'état et la vérification avant délégation, PAS sur une exploration de tout.
        // Scope universel (la doctrine régit toute affirmation d'état factuel, agnostique de la cible).
        // Littéral stable, strictement additif : cache de prompt préservé (F-134).
        system.append(VERIFY_BEFORE_CONCLUDE_DOCTRINE);

        // Les suites proposées (F-192 / SF-192-01) : sur TOUTES les cibles, juste après « vérifier avant
        // de conclure ». L'agent principal propose lui-même la suite en fin de réponse, dans un bloc
        // balisé extrait par la passerelle. Littéral stable, strictement additif : cache F-134 préservé.
        system.append(NEXT_STEPS_DOCTRINE);

        // Plusieurs demandes, plusieurs réponses (F-210 / SF-210-02) : juste après les suites, sur toutes
        // les cibles — le format par question renvoie au bloc de suites ci-dessus. Littéral stable.
        system.append(QUESTION_ANSWER_DOCTRINE);

        // Bloc message (F-203 / SF-203-01) : juste après les suites, sur toutes les cibles SAUF le
        // terminal Teams (sa réponse part dans Teams, où une balise s'afficherait brute). Condition
        // stable par workspace, littéral stable : cache F-134 préservé.
        if (!workspace.isTeamsTerminal()) {
            system.append(MESSAGE_BLOCK_DOCTRINE);
        }

        // Annonce de destination + demande si ambigu (F-141 / SF-141-01) : sur les DEUX cibles, à la
        // suite des doctrines de carte. Prolonge la carte silencieuse (SF-125-01) sans la casser : la
        // plomberie reste tue, mais la destination d'un fait durable devient visible et validable — le
        // remède au cas réel (journal rangé dans `lzi/` au lieu de `data-platform/`, découvert tard).
        system.append(DESTINATION_ANNOUNCE_DOCTRINE);

        // Savoir durable — socle universel (F-166 / SF-166-03, refonte de SF-166-01/02) : sur le POSTE —
        // terminal du poste ET terminaux de sujet (isRunnerTarget()) —, là où vivent des dépôts réels. Un
        // SEUL littéral court, aligné sur le circuit de gouvernance (carte / PLAN-ACTION.md / STATE.md ;
        // l'ancien nom hors-circuit de F-166 abandonné) : lire la carte d'abord, ne pas re-scanner si un
        // résumé existe, carte =
        // pointeur à revérifier (jamais substitut à la lecture réelle), essence du déclencheur SF-166-02
        // fondue (re-scan répété = signal → proposer une carte bornée). Le détail opérationnel vit dans
        // regles.md (postes gouvernés) ; ce socle est le plancher injecté pour TOUS. Placé juste après
        // l'annonce de destination (même thème : la « carte » des faits durables). Additif, littéral stable
        // (cache F-134 préservé). Absent en SANDBOX/Teams (préfixe plus court).
        if (workspace.isRunnerTarget()) {
            system.append(DURABLE_KNOWLEDGE_DOCTRINE);
        }
        // F-177 / SF-177-02 (D4) : la gouvernance du client se propose, ne s'écrit pas en douce — là où
        // l'outil gouvernance_proposer est offert (condition stable par workspace : cache F-134 préservé).
        if (governanceProposals != null && !workspace.isTeamsTerminal()) {
            system.append(GOVERNANCE_PROPOSAL_DOCTRINE);
        }
        // F-205 / SF-205-01 : le registre des besoins, là où signaler_besoin est offert (administrateur,
        // hors Teams — condition stable par couple utilisateur/terminal : cache F-134 préservé).
        if (appRequestsOffered(userId, workspace)) {
            system.append(APP_REQUEST_DOCTRINE);
        }

        // Aiguillage à la racine (F-141 / SF-141-02) : UNIQUEMENT au terminal du poste, là où la
        // place d'un fait est ambiguë. Dans un sujet, le routage n'a aucune ambiguïté (cadrage §5) et
        // un préfixe plus court préserve le cache (F-134) — d'où l'injection conditionnelle.
        if (workspace.isHostTerminal()) {
            system.append(SUBJECT_ROUTING_DOCTRINE);
            // Passation vers le sujet + garde-fou anti-poursuite (F-141 / SF-141-06) : UNIQUEMENT au
            // terminal du poste, à la suite de l'aiguillage. Le poste ROUTE, il n'EXÉCUTE pas le travail
            // d'un sujet ; garder le poste léger repousse le plafond par message (cache F-134 préservé).
            system.append(SUBJECT_HANDOFF_DOCTRINE);
            // F-178 / SF-178-04 (D4) : le poste sait où chercher — recall poste, sujets_etat, lectures.
            system.append(HOST_LOOKUP_DOCTRINE);
        }

        // Mode explicite « Réponse/Plan » (F-120 / SF-120-02) : quand l'utilisateur l'a choisi, on
        // renforce la doctrine par une consigne de mode, en écho au retrait des outils mutants dans
        // buildTools. Placée juste après la doctrine, en tête du préfixe (à l'abri de SYSTEM_MAX_CHARS).
        if (mode == AgentTurnMode.ANSWER_PLAN) {
            system.append(ANSWER_PLAN_DIRECTIVE);
        }

        // F-121 / SF-121-12 : la bannière « Choix des outils » ouvre la section outillage, et sa
        // première partie est la guidance de choix elle-même — quel outil pour quel geste, et
        // notamment `explore` (lire beaucoup) vs `bash` (agir ici) vs `task` (écrire à l'écart). Les
        // notices et guides de volets qui suivent (Teams, Radar, pages, présentations, images,
        // diagrammes, decks, actions) vivent désormais dans cette même section, où ils ont leur place.
        system.append(SECTION_TOOLS).append(toolChoiceSection(workspace)).append('\n');

        // F-89 / SF-89-04 : un terminal Teams sans droit le DIT. Sans ce paragraphe, l'agent — privé
        // de ses outils teams_* en silence (SF-89-01) — fouillait la machine comme un terminal de
        // projet. Placé juste après le rôle : c'est ce qui change le sens de tout le reste.
        if (teamsToolCatalog.isClosedFor(userId, workspace)) {
            system.append(fr.claudegateway.teams.TeamsToolCatalog.CLOSED_NOTICE).append("\n\n");
        } else if (teamsToolCatalog.isRemovedFromVigie(userId, workspace)) {
            // F-106 / SF-106-07 : le volet Teams est bien actif sur le compte, mais ce client a été
            // retiré de la Vigie — l'agent n'a plus ses outils teams_*, et il le dit plutôt que de
            // fouiller la machine (même doctrine que SF-89-04).
            system.append(fr.claudegateway.teams.TeamsToolCatalog.REMOVED_FROM_VIGIE_NOTICE).append("\n\n");
        } else if (workspace.isTeamsTerminal()) {
            // F-89 / SF-89-11 : quand les outils Teams SONT donnés (volet ouvert, client dans la
            // Vigie), la règle non négociable de l'échec de lecture voyage aussi dans la consigne
            // système — pas seulement dans les descriptions d'outils. Sur un zéro : bloc d'échec et
            // arrêt, jamais un repli silencieux sur le poste.
            system.append(fr.claudegateway.teams.TeamsToolCatalog.READ_FAILURE_RULE).append("\n\n");
        }
        // F-104 / SF-104-03 : le Radar du client, sous la même garde que ses outils — registre d'abord, et la
        // parole de l'utilisateur pour seule preuve d'une écriture.
        if (radarToolCatalog.isOpenFor(userId, workspace)) {
            system.append(fr.claudegateway.radar.RadarToolCatalog.TERMINAL_NOTICE).append("\n\n");
        }
        // F-109 / SF-109-02 : le guide de conception des pages, sous la même garde que l'outil.
        if (pageToolCatalog.isOpenFor(userId, workspace)) {
            system.append(fr.claudegateway.pages.PageToolCatalog.DESIGN_GUIDE).append("\n\n");
        }
        // F-129 / SF-129-02 : le guide des présentations, sous la même garde que l'outil.
        if (presentationToolCatalog.isOpenFor(userId, workspace)) {
            system.append(fr.claudegateway.presentations.PresentationToolCatalog.GUIDE).append("\n\n");
        }
        // F-142 / SF-142-04 : le guide des images décoratives (frontière « jamais l'architecture »),
        // sous la même garde que l'outil.
        if (imageToolCatalog.isOpenFor(userId, workspace)) {
            system.append(fr.claudegateway.images.ImageToolCatalog.GUIDE).append("\n\n");
        }
        // F-142 / SF-142-06 : le guide du rendu de diagrammes — il dit surtout que c'est GRATUIT, sans
        // quoi l'agent le traiterait avec la parcimonie due à generate_image et éviterait de dessiner.
        if (diagramToolCatalog.isOpenFor(userId, workspace)) {
            system.append(fr.claudegateway.diagrams.DiagramToolCatalog.GUIDE).append("\n\n");
        }
        // F-215 / SF-215-03 : UNE ligne fixe qui dit que le guide « cours vidéo » existe — le guide, lui, se lit à
        // la demande (jamais dans le préfixe). Même garde stable que l'outil video_briques.
        if (videoKitToolExecutor != null && workspace.isRunnerTarget()
                && supportsCapability(workspace, fr.claudegateway.atelier.video.VideoRenderToolCatalog.CAPABILITY)) {
            system.append(fr.claudegateway.atelier.video.VideoKitToolCatalog.DOCTRINE).append("\n\n");
        }
        // F-129 / SF-129-05 : le guide de la construction de deck, sous la même garde que l'outil.
        if (deckToolCatalog.isOpenFor(userId, workspace)) {
            system.append(fr.claudegateway.decks.DeckToolCatalog.GUIDE).append("\n\n");
        }
        // F-129 / SF-129-07 : le guide des documents Office, sous la même garde que les outils.
        if (officeToolCatalog.isOpenFor(userId, workspace)) {
            system.append(fr.claudegateway.office.OfficeToolCatalog.GUIDE).append("\n\n");
        }
        // F-297 / SF-297-01 : le guide des classeurs existants, sous la même garde que les outils. Texte fixe.
        if (spreadsheetEditToolExecutor != null && spreadsheetEditToolCatalog != null
                && spreadsheetEditToolCatalog.isOpenFor(userId, workspace)) {
            system.append(fr.claudegateway.office.SpreadsheetEditToolCatalog.GUIDE).append("\n\n");
        }
        // F-154 / SF-154-02 : le guide des actions à faire — il dit surtout QUAND ne PAS en inscrire,
        // sans quoi la liste de l'utilisateur se remplirait des étapes de l'agent.
        if (terminalActionToolExecutor != null
                && terminalActionToolCatalog.isOpenFor(userId, workspace)) {
            system.append(fr.claudegateway.atelier.actions.TerminalActionToolCatalog.GUIDE)
                    .append("\n\n");
        }
        // F-176 : le guide du parcours du sujet — littéral stable, seulement là où ses outils sont donnés.
        if (journeyToolExecutor != null && journeyToolCatalog.isOpenFor(userId, workspace)) {
            system.append(fr.claudegateway.atelier.journey.JourneyToolCatalog.GUIDE).append("\n\n");
        }

        // Compteurs d'amorçage : ces lectures sont journalisées en UNE ligne (F-38 / SF-38-08).
        // Les tracer une par une noierait le journal sous des dizaines d'entrées que l'utilisateur
        // n'a pas demandées, et masquerait ce qu'il cherche : ce que le modèle a décidé de lire.
        int reads = 0;
        long chars = 0L;

        // F-136 / SF-136-02 — CE QU'ON SAIT DÉJÀ DE CE CLIENT, avant tout ce qui vient du projet.
        // Placé ici, dans le préfixe stable : le bloc ne porte que des TITRES (fichiers, sections),
        // jamais un compte de faits ni une date — ces deux-là changent à chaque tour et
        // reconstruiraient le cache à chaque demande, exactement le défaut que F-134 a corrigé.
        //
        // F-305 / SF-305-02 : ici finissent les DIRECTIVES de la passerelle (rôle, doctrines, mode, droits, guides). Un
        // changement au-dessus refige la consigne d'une conversation ; au-dessous, il est annoncé dans le message.
        int directives = system.length();
        String knowledge = hostOutline(userId, workspace);
        if (knowledge != null) {
            system.append(knowledge);
        }

        // F-301 / SF-301-01 — FIN DE LA PARTIE COMMUNE aux terminaux d'un poste : rôle, doctrines, choix et guides des
        // outils, sommaire de la carte du poste. Tout ce qui suit est propre au terminal. Le fournisseur reçoit la
        // consigne en deux blocs de cache coupés ici : un autre sujet du poste RELIT la partie commune au lieu de la
        // réécrire (~47 k tokens réécrits à chaque passage par sujet le 14/12). Même texte, au caractère près.
        int sharedPrefix = system.length();
        // Bloc « Environnement » (F-121 / SF-121-21) : date du jour, répertoire de travail, plateforme/OS, shell et
        // instantané git, à la manière du bloc <env> de Claude Code — qui le place lui aussi en fin de consigne. STABLE
        // entre tours d'un terminal (date au jour, instantané git figé) : le cache (F-134) tient. Placé AVANT les sources
        // du client (CLAUDE.md, règles), comme avant F-301.
        system.append(environmentBlock(userId, workspace));

        // F-148 / SF-148-06 : sur cible RUNNER, une fois le cache amorcé, les sources de la consigne
        // (CLAUDE.md, STATE/PLAN, arborescence, skills) sont servies depuis la base au lieu du runner —
        // jusqu'à ~19 allers-retours supprimés avant le 1er token. Tant que le cache n'est pas amorcé,
        // on lit en direct (comportement d'avant F-148, à l'octet près), et le refresh post-tour
        // (runLoop) l'amorce pour les tours suivants. En SANDBOX, jamais de cache : les fichiers vivent
        // dans le stockage objet et ne coûtent aucun aller-retour. Le contenu servi est byte-identique
        // à la lecture directe tant que l'empreinte ne change pas → préfixe stable, cache F-134 préservé.
        boolean usePromptCache = workspace.isRunnerTarget() && promptSource.isPrimed(userId, workspace);

        java.util.Optional<String> instructions = promptFile(userId, workspace, "CLAUDE.md", usePromptCache);
        if (instructions.isPresent()) {
            reads++;
            chars += instructions.get().length();
            // F-120 / SF-120-01 : le préambule cadre le CLAUDE.md injecté verbatim — ces conventions
            // valent quand on IMPLÉMENTE, pas quand l'utilisateur pose une simple question.
            // F-121 / SF-121-12 : le fichier est désormais ENCADRÉ — ouverture ET fermeture. Sans la
            // borne de fin, la dernière consigne d'un CLAUDE.md impératif coulait dans la section
            // suivante et devenait indiscernable d'une consigne de la passerelle. Les deux bornes
            // apparaissent ensemble, ou aucune (pas de CLAUDE.md lisible ⇒ pas de section du tout).
            String conventions = instructions.get();
            if (conventions.length() > PROJECT_CONVENTIONS_MAX_CHARS) {
                conventions = conventions.substring(0, PROJECT_CONVENTIONS_MAX_CHARS) + PROJECT_CONVENTIONS_TRUNCATION;
            }
            system.append(GOVERNANCE_PREAMBLE)
                    .append(PROJECT_CONVENTIONS_HEADER)
                    .append(conventions).append("\n\n")
                    .append(PROJECT_CONVENTIONS_FOOTER);
        }

        // F-177 / SF-177-01 (D1) — LES RÈGLES DU CLIENT : le GOUVERNANCE.md du POSTE (racine), puis celui
        // du SUJET, au même rang que CLAUDE.md (hiérarchie poste → sujet, comme Claude Code). Bornés,
        // encadrés, relus comme les autres sources (cache prompt_source_files sur cible RUNNER). Le
        // contenu ne change qu'à une modification du fichier : préfixe stable, cache F-134 préservé.
        //
        // F-266 / SF-266-01 — LES RÈGLES DE TOUS MES POSTES (portée COMPTE), rangées côté serveur, viennent
        // AVANT celles du poste (général → précis), sur toutes les cibles (poste, sujet, hébergé). Une
        // règle du poste ou du sujet de même titre, dans le texte RÉELLEMENT injecté (borné), la remplace :
        // pas de doublon. Le bloc ne dépend que des règles (tri stable) : préfixe stable, cache F-134 préservé ;
        // un compte sans règle a une consigne inchangée à l'octet près.
        String boundedHostRules = null;
        java.util.Optional<String> hostRules = hostGovernanceFile(userId, workspace, usePromptCache);
        if (hostRules.isPresent() && !hostRules.get().isBlank()) {
            reads++;
            chars += hostRules.get().length();
            boundedHostRules = boundGovernance(hostRules.get());
        }
        String boundedSubjectRules = null;
        if (!workspace.isHostTerminal()) {
            java.util.Optional<String> subjectRules = promptFile(userId, workspace,
                    fr.claudegateway.atelier.promptsource.PromptSourceStore.GOVERNANCE_FILE, usePromptCache);
            if (subjectRules.isPresent() && !subjectRules.get().isBlank()) {
                reads++;
                chars += subjectRules.get().length();
                boundedSubjectRules = boundGovernance(subjectRules.get());
            }
        }
        if (accountGovernance != null) {
            java.util.List<String> specific = new java.util.ArrayList<>();
            if (boundedHostRules != null) {
                specific.add(boundedHostRules);
            }
            if (boundedSubjectRules != null) {
                specific.add(boundedSubjectRules);
            }
            system.append(accountGovernance.promptBlock(userId, specific));
        }
        if (boundedHostRules != null) {
            system.append(HOST_GOVERNANCE_HEADER).append(boundedHostRules).append("\n\n")
                    .append(HOST_GOVERNANCE_FOOTER);
        }
        if (boundedSubjectRules != null) {
            system.append(SUBJECT_GOVERNANCE_HEADER).append(boundedSubjectRules)
                    .append("\n\n").append(SUBJECT_GOVERNANCE_FOOTER);
        }

        // Les règles de gouvernance viennent APRÈS les conventions du projet et AVANT les skills
        // (arbitrage C1) : ce que l'utilisateur a écrit pour ce projet précis reste ce qu'on lit en
        // premier ; un paquet le complète, il ne le remplace pas.
        String governance = governanceRules(userId, workspace.getId());
        if (governance != null) {
            system.append(GOVERNANCE_HEADER).append('\n').append(governance).append("\n\n");
        }

        // F-171 / SF-171-01 — LE CONTEXTE VOLATIL DU SUJET quitte le bloc système pour le MESSAGE.
        //
        // Ci-dessous : l'ÉTAT COURANT DU SUJET (STATE.md/PLAN-ACTION.md, F-148/SF-148-05) et le
        // CATALOGUE DE SKILLS issu de l'arborescence (F-39/SF-39-02). Ces deux blocs sont RÉÉCRITS à
        // chaque tour par l'agent et RELUS après chaque tour (`refreshAfterTurn`) : les laisser dans
        // le préfixe système cassait le cache au NIVEAU SYSTÈME à chaque demande (sur opus-5,
        // cache_write = 71 % de la facture ; écrire ≈ 20× lire). On les accumule donc dans
        // `subjectCtx` — DESTINÉ AU MESSAGE du tour, préfixé à la `consigne` SOUS le dernier
        // breakpoint, exactement comme les faits datés (`factsFor`), la conclusion rappelée
        // (`recall`) et le plan reporté (`carriedPlanNote`). Le préfixe système redevient byte-stable
        // d'un tour à l'autre → l'historique repasse en cache-READ (F-134). DÉPLACER ≠ RETIRER : le
        // modèle voit exactement le même contenu (mêmes octets, mêmes en-têtes), à un autre endroit.
        // Les lectures restent comptées dans le MÊME `recordBootstrap` (total inchangé, D11).
        StringBuilder subjectCtx = new StringBuilder();

        // ÉTAT COURANT DU SUJET : le contenu borné de STATE.md et PLAN-ACTION.md du sujet (projet) du
        // tour, pour reprendre le fil sans un tour read_file d'amorçage. F-136 n'injecte que des TITRES
        // (racine du poste) et F-137 met les faits dans le MESSAGE : ce contenu n'est nulle part
        // ailleurs. Lu là où les fichiers vivent (même readOptional target-aware que le CLAUDE.md),
        // borné par fichier, injecté verbatim. À la RACINE du poste il n'y a pas de sujet courant, on
        // n'injecte rien.
        if (!workspace.isHostTerminal()) {
            StringBuilder subjectState = new StringBuilder();
            for (String path : SUBJECT_STATE_FILES) {
                java.util.Optional<String> body = promptFile(userId, workspace, path, usePromptCache);
                if (body.isEmpty() || body.get().isBlank()) {
                    continue; // Absent ou vide : simplement omis, jamais bloquant (repli passant).
                }
                reads++;
                chars += body.get().length();
                String content = body.get();
                String bounded = content.length() > SUBJECT_STATE_MAX_CHARS
                        ? content.substring(0, SUBJECT_STATE_MAX_CHARS) + SUBJECT_STATE_TRUNCATION
                        : content;
                subjectState.append("### ").append(path).append('\n')
                        .append(bounded.strip()).append("\n\n");
            }
            if (subjectState.length() > 0) {
                subjectCtx.append(SUBJECT_STATE_HEADER).append(subjectState);
            }
        }

        List<String> tree = usePromptCache ? promptSource.tree(userId, workspace)
                : safeTree(userId, workspace);
        if (!tree.isEmpty()) {
            reads++; // Le listage est lui aussi une action menée sur la machine.
        }
        List<String> skillPaths = tree.stream().filter(AtelierChatService::isSkillPath).toList();
        StringBuilder catalog = new StringBuilder();
        for (String path : skillPaths.stream().limit(MAX_SKILLS_ANNOUNCED).toList()) {
            java.util.Optional<String> skill = promptFile(userId, workspace, path, usePromptCache);
            if (skill.isEmpty()) {
                continue; // Skill illisible : ignoré, jamais bloquant pour les autres.
            }
            reads++;
            chars += skill.get().length();
            String description = describeSkill(skill.get());
            catalog.append("- ").append(path);
            if (!description.isEmpty()) {
                catalog.append(" : ").append(description);
            }
            catalog.append('\n');
        }
        if (catalog.length() > 0) {
            subjectCtx.append(SKILLS_HEADER)
                    .append(catalog);
            if (skillPaths.size() > MAX_SKILLS_ANNOUNCED) {
                subjectCtx.append("… et ").append(skillPaths.size() - MAX_SKILLS_ANNOUNCED)
                        .append(" autre(s) skill(s) non listé(s).\n");
            }
            subjectCtx.append("Ouvre un skill avec read_file au moment où il sert ; ne suppose pas son contenu.\n\n");
        }
        // F-182 / SF-182-02 (D1) — LES AGENTS NOMMÉS, annoncés comme les skills : dans le MESSAGE (jamais la
        // consigne système, cache F-134), plafonnés, seulement là où la délégation est ouverte. Servis par le
        // cache de consigne sur un runner amorcé. Vide sans agent : message inchangé à l'octet près.
        if (namedAgents != null && maxDelegations > 0 && !workspace.isTeamsTerminal()) {
            try {
                subjectCtx.append(fr.claudegateway.atelier.agents.NamedAgentPrompts.catalog(
                        namedAgents.catalog(userId, workspace)));
            } catch (RuntimeException ex) {
                log.debug("Agents nommés non annoncés ({})", ex.getClass().getSimpleName());
            }
        }
        // F-142 / SF-142-10 — L'OUTIL PRIME SUR UNE RECETTE PÉRIMÉE DU POSTE.
        //
        // Les fichiers d'un paquet de gouvernance sont déposés SUR LA MACHINE du client, et une
        // republication ne les réécrit pas (décision D5 : on ne touche à rien chez lui dans son dos).
        // Un poste garde donc des recettes anciennes — celles qui font installer un moteur de rendu ou
        // python-pptx, ce qu'un poste d'entreprise refuse. Constaté en production le 2026-09-24 : le
        // correctif déployé, l'outil ouvert… et jamais appelé, parce que le skill local disait autre chose.
        //
        // Elle est conditionnée à la présence réelle d'un de ces outils — sinon elle parlerait dans le
        // vide — et son texte est FIXE : littéral stable, le préfixe système reste byte-stable, le cache
        // de F-134 n'est pas touché. (Depuis F-171/SF-171-01, le catalogue de skills a quitté le système
        // pour le message ; cette doctrine reste une consigne stable, elle demeure dans le système.)
        if (diagramToolCatalog.isOpenFor(userId, workspace) || deckToolCatalog.isOpenFor(userId, workspace)
                || officeToolCatalog.isOpenFor(userId, workspace)) {
            system.append(TOOL_PRIMACY).append("\n\n");
        }
        if (workspace.isRunnerTarget()) {
            // D11 (SF-38-08) : les lectures d'amorçage — CLAUDE.md + STATE/PLAN + listage + skills —
            // sont agrégées en UNE ligne. F-171 déplace le CONTENU STATE/PLAN/skills vers le message
            // mais les lectures restent comptées ici, dans le même appel : le total est inchangé.
            runnerAuditService.recordBootstrap(userId, RunnerTargets.of(workspace),
                    UUID.randomUUID().toString(), reads, chars);
        }
        String result = system.toString();
        if (result.length() > SYSTEM_MAX_CHARS) {
            // F-266 / SF-266-01 : une coupe retire la FIN de la consigne — les sources du client. Elle se dit.
            log.warn("Consigne système coupée à {} caractères : {} perdus", SYSTEM_MAX_CHARS,
                    result.length() - SYSTEM_MAX_CHARS);
        }
        String systemPrefix = result.length() > SYSTEM_MAX_CHARS
                ? result.substring(0, SYSTEM_MAX_CHARS) : result;
        // Une coupe qui tombe dans la partie commune ne laisse rien de propre au terminal : un seul bloc.
        return new PromptBuild(systemPrefix, subjectCtx.toString(),
                sharedPrefix < systemPrefix.length() ? sharedPrefix : 0,
                Math.min(directives, systemPrefix.length()));
    }

    /**
     * Règles de gouvernance du projet, ou {@code null}.
     *
     * <p><b>Repli passant</b> (arbitrage C2, même geste que F-50) : une gouvernance en panne rend un
     * tour SANS règles plutôt qu'un tour raté. Un bogue de gouvernance ne doit pas condamner le
     * travail d'un utilisateur, qui n'a rien pour le débrayer.</p>
     */
    /**
     * Le sommaire de ce que la gateway sait du client de ce projet, ou {@code null} (F-136 /
     * SF-136-02).
     *
     * <p><b>Repli passant</b>, même geste que pour les règles : un magasin en panne rend un tour
     * <b>sans</b> savoir plutôt qu'un tour raté. Ce savoir est un avantage, jamais une condition.</p>
     */
    /**
     * Le bloc « Environnement » de la consigne (F-121 / SF-121-21) : date du jour, répertoire de
     * travail, plateforme/OS, shell et instantané git, à la manière du {@code <env>} de Claude Code.
     *
     * <p>Sur cible {@code RUNNER}, l'OS et le shell viennent de ce que le runner a déclaré, le
     * répertoire de la racine du poste, et l'instantané git de la copie <b>figée</b> du cache
     * (capturée une fois, jamais rafraîchie — cf. {@code PromptSourceStore.ENV_PATH}). Sur cible
     * {@code SANDBOX}, le dépôt est déduit des colonnes du workspace, sans statut git.</p>
     *
     * <p><b>Repli passant.</b> Une valeur absente est simplement omise ; ce bloc ne condamne jamais un
     * tour.</p>
     */
    private String environmentBlock(UUID userId, Workspace workspace) {
        java.time.LocalDate today = java.time.LocalDate.now(clock);
        if (workspace.isRunnerTarget()) {
            UUID hostId = workspace.getHostId();
            String cwd = runnerCwd(runnerHostService.rootName(hostId), workspace.getProjectPath());
            String os = runnerHostService.declaredOs(hostId);
            String shell = RunnerShell.resolve(runnerHostService.declaredShell(hostId)).declared();
            String gitSnapshot = promptSource
                    .read(userId, workspace,
                            fr.claudegateway.atelier.promptsource.PromptSourceStore.ENV_PATH)
                    .orElse(null);
            return AtelierEnvironmentBlock.runner(today, cwd, os, shell, gitSnapshot);
        }
        return AtelierEnvironmentBlock.sandbox(today, workspace.getProjectPath(), workspace.isGit(),
                workspace.getGitBranch());
    }

    /**
     * La section « Choix des outils » de la consigne (F-121 / SF-121-12) : quel outil pour quel geste.
     *
     * <p>Composée de <b>littéraux</b> ({@link #TOOL_CHOICE_COMMON} et ses compléments), assemblés
     * selon ce qui est <b>réellement déclaré</b> au modèle pour ce workspace (F-39 / SF-39-05) : la
     * cible décide de {@code bash} vs {@code list_files}/{@code search_files}, et
     * {@code max-delegations} de la présence d'{@code explore} — et de {@code task}, qui exige en plus
     * un poste. Ces deux conditions sont <b>stables</b> pour un workspace donné : la section est
     * byte-identique d'un tour à l'autre, le cache de prompt (F-134) tient.</p>
     *
     * <p>Elle ne remplace pas la doctrine {@code task}/{@code explore}/{@code bash} portée par la
     * description de l'outil {@code task} (F-150 / SF-150-04) : celle-ci se lit au moment de choisir
     * <i>cet</i> outil, la section la résume pour qu'un arbitrage existe même là où {@code task} n'est
     * pas déclaré.</p>
     */
    private String toolChoiceSection(Workspace workspace) {
        StringBuilder choice = new StringBuilder(TOOL_CHOICE_COMMON);
        if (maxDelegations > 0) {
            choice.append(TOOL_CHOICE_EXPLORE);
        }
        if (workspace.isRunnerTarget()) {
            choice.append(TOOL_CHOICE_BASH);
            if (maxDelegations > 0) {
                choice.append(TOOL_CHOICE_TASK);
            }
        } else {
            choice.append(TOOL_CHOICE_SANDBOX);
        }
        return choice.toString();
    }

    /** Répertoire de travail lisible du poste : racine + chemin du projet, ou l'un des deux, ou vide. */
    private static String runnerCwd(String rootName, String projectPath) {
        String root = rootName == null ? "" : rootName.strip();
        String path = projectPath == null ? "" : projectPath.strip();
        while (path.startsWith("/")) {
            path = path.substring(1);
        }
        if (root.isEmpty()) {
            return path;
        }
        return path.isEmpty() ? root : root + "/" + path;
    }

    private String hostOutline(UUID userId, Workspace workspace) {
        try {
            return hostKnowledge.outlineFor(userId, workspace.getId());
        } catch (RuntimeException ex) {
            log.warn("Sommaire de carte ignoré pour ce tour ({})", ex.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * Le {@code GOUVERNANCE.md} de la <b>racine du poste</b> de ce projet (F-177 / SF-177-01), ou vide.
     *
     * <p>Au terminal du poste, c'est son propre fichier. Dans un sujet d'un poste, il est lu à la racine
     * (cible sans chemin de projet), ou servi depuis le cache sous un chemin réservé. Ailleurs (projet
     * hébergé), il n'y a pas de poste : vide. <b>Repli passant</b> : jamais d'exception.</p>
     */
    private java.util.Optional<String> hostGovernanceFile(UUID userId, Workspace workspace,
            boolean usePromptCache) {
        if (workspace.isHostTerminal()) {
            return promptFile(userId, workspace,
                    fr.claudegateway.atelier.promptsource.PromptSourceStore.GOVERNANCE_FILE, usePromptCache);
        }
        if (!workspace.isRunnerTarget()
                || !fr.claudegateway.atelier.promptsource.PromptSourceStore.isSubjectOfHost(workspace)) {
            return java.util.Optional.empty();
        }
        if (usePromptCache) {
            return promptSource.read(userId, workspace,
                    fr.claudegateway.atelier.promptsource.PromptSourceStore.HOST_GOVERNANCE_PATH);
        }
        try {
            RunnerCallResult result = runnerToolGateway.readFile(
                    new fr.claudegateway.runner.channel.RunnerTarget(workspace.getHostId(), workspace.getId(), ""),
                    UUID.randomUUID().toString(),
                    fr.claudegateway.atelier.promptsource.PromptSourceStore.GOVERNANCE_FILE);
            return result != null && result.ok() ? java.util.Optional.ofNullable(result.content())
                    : java.util.Optional.empty();
        } catch (RuntimeException ex) {
            return java.util.Optional.empty();
        }
    }

    /** Borne un {@code GOUVERNANCE.md} injecté, en disant la coupe (F-177 / SF-177-01). */
    static String boundGovernance(String content) {
        String body = content.strip();
        return body.length() > GOVERNANCE_FILE_MAX_CHARS
                ? body.substring(0, GOVERNANCE_FILE_MAX_CHARS) + GOVERNANCE_FILE_TRUNCATION
                : body;
    }

    private String governanceRules(UUID userId, UUID workspaceId) {
        try {
            String rules = projectRules.rulesFor(userId, workspaceId);
            return rules == null || rules.isBlank() ? null : rules;
        } catch (RuntimeException ex) {
            log.warn("Règles de gouvernance ignorées pour ce tour ({})", ex.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * La phrase de rôle du profil métier actif, ou {@code null} (F-148 / SF-148-02).
     *
     * <p><b>Repli passant</b>, même geste que pour les règles et le sommaire de carte : un profil
     * illisible rend l'amorce générique plutôt qu'un tour raté. Le profil est un cadrage, jamais une
     * condition du travail.</p>
     */
    private String activeProfileRole(UUID userId, Workspace workspace) {
        try {
            String role = projectRules.activeProfileRole(userId, workspace.getId());
            return role == null || role.isBlank() ? null : role;
        } catch (RuntimeException ex) {
            log.warn("Profil de rôle ignoré pour ce tour ({})", ex.getClass().getSimpleName());
            return null;
        }
    }

    /** Un fichier du projet est-il un skill ? Mêmes préfixes qu'avant SF-39-02. */
    private static boolean isSkillPath(String path) {
        return SKILL_PREFIXES.stream().anyMatch(path::startsWith);
    }

    /**
     * Description d'un skill pour le catalogue (F-39 / SF-39-02) : la clef {@code description} de
     * l'entête YAML si le fichier en a un, sinon sa première ligne utile — titres Markdown et
     * délimiteurs d'entête exclus, car un titre répète le nom du fichier sans rien apprendre.
     *
     * <p>Le résultat est toujours <b>une ligne</b> et borné : le catalogue est le préfixe qu'on
     * cherche à garder court et stable, une description de dix lignes le ruinerait.</p>
     *
     * @return la description, ou une chaîne vide s'il n'y en a pas d'exploitable
     */
    static String describeSkill(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        String[] lines = body.split("\n", -1);
        if (lines[0].strip().equals("---")) {
            for (int i = 1; i < lines.length; i++) {
                String line = lines[i];
                if (line.strip().equals("---")) {
                    break; // Fin de l'entête : pas de clef description.
                }
                if (line.regionMatches(true, 0, "description:", 0, "description:".length())) {
                    return flatten(unquote(line.substring("description:".length())));
                }
            }
        }
        for (String line : lines) {
            String stripped = line.strip();
            if (stripped.isEmpty() || stripped.equals("---") || stripped.startsWith("#")) {
                continue;
            }
            return flatten(stripped);
        }
        return "";
    }

    /** Retire les guillemets d'une valeur YAML simple ({@code description: "…"}). */
    private static String unquote(String value) {
        String text = value.strip();
        boolean quoted = text.length() >= 2
                && (text.startsWith("\"") && text.endsWith("\"")
                        || text.startsWith("'") && text.endsWith("'"));
        return quoted ? text.substring(1, text.length() - 1) : text;
    }

    /** Une ligne, espaces normalisés, bornée — avec un « … » quand la coupe a eu lieu. */
    private static String flatten(String text) {
        String line = text.replaceAll("\\s+", " ").strip();
        return line.length() <= SKILL_DESCRIPTION_CHARS
                ? line
                : line.substring(0, SKILL_DESCRIPTION_CHARS) + "…";
    }

    /** Arborescence pour la consigne système, prise là où les fichiers vivent réellement. */
    private List<String> safeTree(UUID userId, Workspace workspace) {
        try {
            if (workspace.isRunnerTarget()) {
                RunnerCallResult result = runnerToolGateway.listFiles(
                        RunnerTargets.of(workspace), UUID.randomUUID().toString());
                return result.ok() ? List.of(result.content().split("\n")) : List.of();
            }
            return workspaceService.tree(userId, workspace.getId());
        } catch (RuntimeException ex) {
            return List.of();
        }
    }

    /**
     * Lecture d'un fichier d'amorçage de la consigne, depuis le cache (F-148 / SF-148-06) quand il est
     * amorcé, sinon en direct via {@link #readOptional}. Le vide a la même sémantique dans les deux
     * cas (fichier absent) : le préfixe est identique à l'octet près.
     */
    private java.util.Optional<String> promptFile(UUID userId, Workspace workspace, String path,
            boolean usePromptCache) {
        return usePromptCache ? promptSource.read(userId, workspace, path)
                : readOptional(userId, workspace, path);
    }

    /** Lecture optionnelle pour la consigne système, prise là où les fichiers vivent réellement. */
    private java.util.Optional<String> readOptional(UUID userId, Workspace workspace, String path) {
        try {
            if (workspace.isRunnerTarget()) {
                RunnerCallResult result = runnerToolGateway.readFile(
                        RunnerTargets.of(workspace), UUID.randomUUID().toString(), path);
                return result.ok() ? java.util.Optional.of(result.content()) : java.util.Optional.empty();
            }
            return java.util.Optional.of(workspaceService.readFile(userId, workspace.getId(), path));
        } catch (RuntimeException ex) {
            return java.util.Optional.empty();
        }
    }

    /**
     * Résultat d'un tour d'atelier.
     *
     * @param reply         réponse finale rendue à l'utilisateur
     * @param actions       fichiers lus/écrits pendant le tour
     * @param messageId     identifiant du message assistant persisté
     * @param inputTokens   tokens d'entrée du tour, cache compris (F-39 / SF-39-15)
     * @param outputTokens  tokens de sortie du tour
     * @param activeSeconds durée d'horloge du tour, en secondes
     * @param budgetReached le tour s'est arrêté sur le <b>plafond de consommation</b> du message —
     *                      jamais sur le budget de temps, qui dit déjà sa cause dans {@code reply}
     */
    public record AtelierChatResult(String reply, List<AtelierAction> actions, UUID messageId,
            long inputTokens, long outputTokens, long activeSeconds, boolean budgetReached,
            java.math.BigDecimal costUsd, Integer reusedPercent, boolean planSubmitted,
            List<fr.claudegateway.atelier.nextsteps.NextStep> nextSteps,
            fr.claudegateway.atelier.nextsteps.ChantierAnchor.Progress nextStepsChantier,
            com.fasterxml.jackson.databind.JsonNode factCheck) {

        /** Suites jamais nulles : un appelant qui n'en a pas reçoit une liste vide. */
        public AtelierChatResult {
            nextSteps = nextSteps == null ? List.of() : List.copyOf(nextSteps);
        }

        /** Forme sans contrôle des faits (F-304 / SF-304-03 additif), conservée pour les appelants. */
        public AtelierChatResult(String reply, List<AtelierAction> actions, UUID messageId,
                long inputTokens, long outputTokens, long activeSeconds, boolean budgetReached,
                java.math.BigDecimal costUsd, Integer reusedPercent, boolean planSubmitted,
                List<fr.claudegateway.atelier.nextsteps.NextStep> nextSteps,
                fr.claudegateway.atelier.nextsteps.ChantierAnchor.Progress nextStepsChantier) {
            this(reply, actions, messageId, inputTokens, outputTokens, activeSeconds, budgetReached,
                    costUsd, reusedPercent, planSubmitted, nextSteps, nextStepsChantier, null);
        }

        /** Forme sans avancement de chantier (F-196 / SF-196-01 additif), conservée pour les appelants. */
        public AtelierChatResult(String reply, List<AtelierAction> actions, UUID messageId,
                long inputTokens, long outputTokens, long activeSeconds, boolean budgetReached,
                java.math.BigDecimal costUsd, Integer reusedPercent, boolean planSubmitted,
                List<fr.claudegateway.atelier.nextsteps.NextStep> nextSteps) {
            this(reply, actions, messageId, inputTokens, outputTokens, activeSeconds, budgetReached,
                    costUsd, reusedPercent, planSubmitted, nextSteps, null);
        }

        /** Forme sans suites (F-192 / SF-192-01 additif), conservée pour les appelants. */
        public AtelierChatResult(String reply, List<AtelierAction> actions, UUID messageId,
                long inputTokens, long outputTokens, long activeSeconds, boolean budgetReached,
                java.math.BigDecimal costUsd, Integer reusedPercent, boolean planSubmitted) {
            this(reply, actions, messageId, inputTokens, outputTokens, activeSeconds, budgetReached,
                    costUsd, reusedPercent, planSubmitted, List.of());
        }

        /** Forme historique, conservée pour les appelants (et les tests) qui l'attendent. */
        public AtelierChatResult(String reply, List<AtelierAction> actions, UUID messageId) {
            this(reply, actions, messageId, 0L, 0L, 0L, false, null, null, false);
        }

        /** Forme sans coût (F-133 / SF-133-02 ne concerne que la boucle d'atelier). */
        public AtelierChatResult(String reply, List<AtelierAction> actions, UUID messageId,
                long inputTokens, long outputTokens, long activeSeconds, boolean budgetReached) {
            this(reply, actions, messageId, inputTokens, outputTokens, activeSeconds, budgetReached,
                    null, null, false);
        }

        /** Forme sans le drapeau de plan soumis (F-121 / SF-121-10 additif), conservée pour les appelants. */
        public AtelierChatResult(String reply, List<AtelierAction> actions, UUID messageId,
                long inputTokens, long outputTokens, long activeSeconds, boolean budgetReached,
                java.math.BigDecimal costUsd, Integer reusedPercent) {
            this(reply, actions, messageId, inputTokens, outputTokens, activeSeconds, budgetReached,
                    costUsd, reusedPercent, false);
        }

        /**
         * Le tour s'est arrêté sur une <b>interruption</b> explicite (F-84 / SF-84-06) — lu sur la
         * réponse de repli, seule trace que la boucle en laisse. Une précision restée en file ne
         * rouvre alors pas de tour : l'interruption est le geste qui arrête vraiment.
         */
        public boolean interrupted() {
            return INTERRUPTED_REPLY.equals(reply);
        }

        /**
         * Le tour a été <b>arrêté net</b> parce que le poste ne répondait plus (F-161 / SF-161-02).
         *
         * <p>Distinct de {@link #interrupted()} — un geste de l'utilisateur — et d'une panne
         * fournisseur : ce sont trois causes différentes, et l'écran doit pouvoir les distinguer.
         * Reconnu au <b>début stable</b> du message, même idiome que l'interruption : ajouter un
         * champ obligerait à le traîner dans les quatre formes historiques du résultat.</p>
         */
        public boolean stoppedByMachine() {
            return fr.claudegateway.runner.door.RunnerStopSummary.isStopped(reply);
        }
    }

    /**
     * Issue interne d'un outil : contenu renvoyé au modèle, indicateur d'erreur, action pour l'UI et,
     * depuis F-121 / SF-121-15, d'éventuels sous-blocs <b>média</b> ({@code mediaBlocks}) — image ou
     * document que le fournisseur « voit » lui-même. Nul/vide pour la quasi-totalité des outils : le
     * résultat reste alors un texte pur.
     */
    private record ToolOutcome(String content, boolean isError, AtelierAction action,
            java.util.List<AgentContentBlock> mediaBlocks) {

        ToolOutcome(String content, boolean isError, AtelierAction action) {
            this(content, isError, action, null);
        }

        static ToolOutcome info(String content) {
            return new ToolOutcome(content, false, null);
        }

        static ToolOutcome error(String message) {
            return new ToolOutcome(message, true, null);
        }

        ToolOutcome withContent(String replaced) {
            return new ToolOutcome(replaced, isError, action, mediaBlocks);
        }
    }
}
